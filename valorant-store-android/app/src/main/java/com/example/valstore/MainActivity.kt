package com.example.valstore

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.GridView
import android.widget.Toast
import android.webkit.CookieManager
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAB_STORE = 0
        private const val TAB_OWNED = 1
        private const val TAB_LOADOUT = 2
        private const val TAB_COMP = 3
    }

    // 헤더 / 탭
    private lateinit var tvAccount: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnLogin: Button
    private lateinit var tvGlobalError: TextView
    private lateinit var tabViews: List<TextView>

    // 오늘의 상점 탭
    private lateinit var scrollStore: ScrollView
    private lateinit var tvVp: TextView
    private lateinit var tvRp: TextView
    private lateinit var tvReset: TextView
    private lateinit var btnRefreshStore: Button
    private lateinit var tvStoreStatus: TextView
    private lateinit var offersContainer: LinearLayout
    private lateinit var tvEmptyOffers: TextView
    private lateinit var tvStoreError: TextView

    // 보유 스킨 탭
    private lateinit var ownedRoot: View
    private lateinit var tvOwnedCount: TextView
    private lateinit var btnRefreshOwned: Button
    private lateinit var etOwnedSearch: EditText
    private lateinit var tvOwnedStatus: TextView
    private lateinit var tvOwnedError: TextView
    private lateinit var tvOwnedEmpty: TextView
    private lateinit var lvOwnedSkins: GridView

    // 장착 장비 탭
    private lateinit var scrollLoadout: ScrollView
    private lateinit var btnRefreshLoadout: Button
    private lateinit var tvLoadoutStatus: TextView
    private lateinit var playerCardPanel: View
    private lateinit var ivPlayerCard: ImageView
    private lateinit var tvPlayerCardName: TextView
    private lateinit var tvAccountLevel: TextView
    private lateinit var loadoutContainer: LinearLayout
    private lateinit var tvLoadoutEmpty: TextView
    private lateinit var tvLoadoutError: TextView

    // 전적 정보 탭
    private lateinit var scrollComp: ScrollView
    private lateinit var btnRefreshComp: Button
    private lateinit var tvFilterAll: TextView
    private lateinit var tvFilterComp: TextView
    private lateinit var tvCompStatus: TextView
    private lateinit var tvCompSummary: TextView
    private lateinit var compContainer: LinearLayout
    private lateinit var tvCompEmpty: TextView
    private lateinit var tvCompError: TextView

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var countdownJob: Job? = null
    private val tabJobs = mutableMapOf<Int, Job>()
    private val loadingTabs = mutableSetOf<Int>()
    private var loginInProgress = false
    private var currentTab = TAB_STORE
    private var sessionGeneration = 0

    private var session: RiotSession? = null
    private var storeSummary: StoreSummary? = null
    private var ownedSkins: List<OwnedSkin>? = null
    private var loadoutInfo: LoadoutInfo? = null
    private var matchHistory: MatchHistory? = null
    private val matchCache = mutableMapOf<Boolean, MatchHistory>()
    private var extrasJob: Job? = null
    private var matchFilterCompetitive = false
    private var compRequestSeq = 0
    private var ownedAdapter: OwnedSkinAdapter? = null

    private val matchDateFormatter = SimpleDateFormat("MM.dd HH:mm", Locale.KOREA)

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val url = result.data?.getStringExtra(LoginWebViewActivity.EXTRA_REDIRECT_URL)
            when {
                result.resultCode == RESULT_OK && !url.isNullOrBlank() -> handleRedirectUrl(url)
                result.resultCode == RESULT_OK -> showError(
                    tvGlobalError,
                    getString(R.string.error_login_prefix, "로그인 결과에서 리다이렉트 주소를 받지 못했습니다.")
                )
                else -> tvStatus.text = getString(R.string.status_login_cancelled)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        setupListeners()
        selectTab(TAB_STORE)
        updateHeaderState()
    }

    private fun bindViews() {
        tvAccount = findViewById(R.id.tvAccount)
        tvStatus = findViewById(R.id.tvStatus)
        btnLogin = findViewById(R.id.btnLogin)
        tvGlobalError = findViewById(R.id.tvGlobalError)
        tabViews = listOf(
            findViewById(R.id.tabStore),
            findViewById(R.id.tabOwned),
            findViewById(R.id.tabLoadout),
            findViewById(R.id.tabComp)
        )

        scrollStore = findViewById(R.id.scrollStore)
        tvVp = findViewById(R.id.tvVp)
        tvRp = findViewById(R.id.tvRp)
        tvReset = findViewById(R.id.tvReset)
        btnRefreshStore = findViewById(R.id.btnRefreshStore)
        tvStoreStatus = findViewById(R.id.tvStoreStatus)
        offersContainer = findViewById(R.id.offersContainer)
        tvEmptyOffers = findViewById(R.id.tvEmptyOffers)
        tvStoreError = findViewById(R.id.tvStoreError)

        ownedRoot = findViewById(R.id.ownedRoot)
        tvOwnedCount = findViewById(R.id.tvOwnedCount)
        btnRefreshOwned = findViewById(R.id.btnRefreshOwned)
        etOwnedSearch = findViewById(R.id.etOwnedSearch)
        tvOwnedStatus = findViewById(R.id.tvOwnedStatus)
        tvOwnedError = findViewById(R.id.tvOwnedError)
        tvOwnedEmpty = findViewById(R.id.tvOwnedEmpty)
        lvOwnedSkins = findViewById(R.id.lvOwnedSkins)

        scrollLoadout = findViewById(R.id.scrollLoadout)
        btnRefreshLoadout = findViewById(R.id.btnRefreshLoadout)
        tvLoadoutStatus = findViewById(R.id.tvLoadoutStatus)
        playerCardPanel = findViewById(R.id.playerCardPanel)
        ivPlayerCard = findViewById(R.id.ivPlayerCard)
        tvPlayerCardName = findViewById(R.id.tvPlayerCardName)
        tvAccountLevel = findViewById(R.id.tvAccountLevel)
        loadoutContainer = findViewById(R.id.loadoutContainer)
        tvLoadoutEmpty = findViewById(R.id.tvLoadoutEmpty)
        tvLoadoutError = findViewById(R.id.tvLoadoutError)

        scrollComp = findViewById(R.id.scrollComp)
        btnRefreshComp = findViewById(R.id.btnRefreshComp)
        tvFilterAll = findViewById(R.id.tvFilterAll)
        tvFilterComp = findViewById(R.id.tvFilterCompetitive)
        tvCompStatus = findViewById(R.id.tvCompStatus)
        tvCompSummary = findViewById(R.id.tvCompSummary)
        compContainer = findViewById(R.id.compContainer)
        tvCompEmpty = findViewById(R.id.tvCompEmpty)
        tvCompError = findViewById(R.id.tvCompError)
    }

    private fun setupListeners() {
        btnLogin.setOnClickListener { if (session == null) openRiotLogin() else accountMenu() }
        findViewById<View>(R.id.tabCatalog).setOnClickListener {
            startActivity(Intent(this, CatalogActivity::class.java).putExtra("scope", accountKey()))
        }
        findViewById<View>(R.id.btnExtras).setOnClickListener { showExtras() }
        findViewById<View>(R.id.btnBudget).setOnClickListener { budgetDialog() }
        findViewById<View>(R.id.btnHistory).setOnClickListener { historyDialog() }
        findViewById<View>(R.id.btnCosmetics).setOnClickListener { cosmeticsDialog() }
        findViewById<View>(R.id.btnAnalyze).setOnClickListener { analyzeDialog() }
        tabViews.forEachIndexed { index, tab ->
            tab.setOnClickListener { selectTab(index) }
        }
        btnRefreshStore.setOnClickListener { refreshTab(TAB_STORE) }
        btnRefreshOwned.setOnClickListener { refreshTab(TAB_OWNED) }
        btnRefreshLoadout.setOnClickListener { refreshTab(TAB_LOADOUT) }
        btnRefreshComp.setOnClickListener { refreshTab(TAB_COMP) }
        tvFilterAll.setOnClickListener { selectMatchFilter(competitive = false) }
        tvFilterComp.setOnClickListener { selectMatchFilter(competitive = true) }
        etOwnedSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                applyOwnedFilter(s?.toString().orEmpty())
            }
        })
    }

    // ------------------------------------------------------------------
    // 로그인 / 세션
    // ------------------------------------------------------------------

    private fun openRiotLogin() {
        if (loginInProgress) return
        loginLauncher.launch(Intent(this, LoginWebViewActivity::class.java))
    }

    private fun handleRedirectUrl(url: String) {
        val tokens = RiotStoreApi.parseRedirectUrl(url)
        if (tokens == null) {
            showError(
                tvGlobalError,
                getString(R.string.error_login_prefix, "로그인 응답에서 access_token을 찾지 못했습니다.")
            )
            return
        }
        startLoginSession(tokens)
    }

    private fun startLoginSession(tokens: RiotTokens) {
        if (loginInProgress) return
        loginInProgress = true
        hideError(tvGlobalError)
        tvStatus.text = getString(R.string.status_logging_in)
        updateRefreshButtons()

        mainScope.launch {
            try {
                val newSession = withContext(Dispatchers.IO) { RiotStoreApi.createSession(tokens) }
                applySession(newSession)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvStatus.text = getString(R.string.status_login_failed)
                showError(tvGlobalError, getString(R.string.error_login_prefix, e.message ?: e.javaClass.simpleName))
            } finally {
                loginInProgress = false
                updateHeaderState()
            }
        }
    }

    private fun applySession(newSession: RiotSession) {
        session = newSession
        resetTabData()
        tvAccount.text = getString(R.string.account_format, newSession.account.displayName)
        tvStatus.text = getString(R.string.status_connected, newSession.account.region, newSession.account.shard)
        hideError(tvGlobalError)
        updateRefreshButtons()
        ensureTabDataLoaded(currentTab, force = true)
    }

    private fun resetTabData() {
        sessionGeneration++
        tabJobs.values.forEach { it.cancel() }
        tabJobs.clear()
        loadingTabs.clear()
        countdownJob?.cancel()

        storeSummary = null
        ownedSkins = null
        loadoutInfo = null
        matchHistory = null
        matchCache.clear()
        extrasJob?.cancel()
        matchFilterCompetitive = false
        compRequestSeq++
        ownedAdapter = null
        updateMatchFilterStyles()

        offersContainer.removeAllViews()
        lvOwnedSkins.adapter = null
        lvOwnedSkins.visibility = View.GONE
        loadoutContainer.removeAllViews()
        compContainer.removeAllViews()
        playerCardPanel.visibility = View.GONE
        ivPlayerCard.setImageDrawable(null)
        tvPlayerCardName.text = ""
        tvAccountLevel.text = ""

        tvVp.text = getString(R.string.vp_placeholder)
        tvRp.text = getString(R.string.rp_placeholder)
        tvReset.text = getString(R.string.reset_placeholder)
        tvOwnedCount.text = getString(R.string.title_owned)
        etOwnedSearch.setText("")

        tvStoreStatus.visibility = View.VISIBLE
        tvStoreStatus.text = getString(R.string.status_loading_store)
        tvOwnedStatus.visibility = View.VISIBLE
        tvOwnedStatus.text = getString(R.string.status_loading_owned)
        tvLoadoutStatus.visibility = View.VISIBLE
        tvLoadoutStatus.text = getString(R.string.status_loading_loadout)
        tvCompStatus.visibility = View.VISIBLE
        tvCompStatus.text = getString(R.string.status_loading_comp)

        tvEmptyOffers.visibility = View.GONE
        tvOwnedEmpty.visibility = View.GONE
        tvLoadoutEmpty.visibility = View.GONE
        tvCompEmpty.visibility = View.GONE
        tvCompSummary.visibility = View.GONE
        hideError(tvStoreError)
        hideError(tvOwnedError)
        hideError(tvLoadoutError)
        hideError(tvCompError)
    }

    // ------------------------------------------------------------------
    // 탭 전환 / 지연 로딩
    // ------------------------------------------------------------------

    private fun selectTab(index: Int) {
        if (index !in tabViews.indices) return
        currentTab = index

        scrollStore.visibility = if (index == TAB_STORE) View.VISIBLE else View.GONE
        ownedRoot.visibility = if (index == TAB_OWNED) View.VISIBLE else View.GONE
        scrollLoadout.visibility = if (index == TAB_LOADOUT) View.VISIBLE else View.GONE
        scrollComp.visibility = if (index == TAB_COMP) View.VISIBLE else View.GONE

        for (i in tabViews.indices) {
            val tab = tabViews[i]
            val selected = i == index
            tab.isSelected = selected
            tab.setTextColor(getColor(if (selected) R.color.valorant_offwhite else R.color.valorant_muted))
            tab.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            tab.setBackgroundResource(if (selected) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected)
        }

        if (!loginInProgress) ensureTabDataLoaded(index)
    }

    private fun ensureTabDataLoaded(index: Int, force: Boolean = false) {
        val activeSession = session ?: return
        when (index) {
            TAB_STORE -> if (force || storeSummary == null) loadStore(activeSession, force)
            TAB_OWNED -> if (force || ownedSkins == null) loadOwnedSkins(activeSession, force)
            TAB_LOADOUT -> if (force || loadoutInfo == null) loadLoadout(activeSession, force)
            TAB_COMP -> if (force || matchHistory == null) loadMatchHistory(activeSession, force)
        }
    }

    private fun refreshTab(index: Int) {
        if (loginInProgress) return
        val activeSession = session
        if (activeSession == null) {
            tvStatus.text = getString(R.string.status_need_login)
            return
        }
        ensureTabDataLoaded(index, force = true)
    }

    // ------------------------------------------------------------------
    // 오늘의 상점
    // ------------------------------------------------------------------

    private fun loadStore(activeSession: RiotSession, force: Boolean) {
        if (TAB_STORE in loadingTabs) return
        if (!force && storeSummary != null) return
        loadingTabs.add(TAB_STORE)
        updateRefreshButtons()
        hideError(tvStoreError)
        tvStoreStatus.visibility = View.VISIBLE
        tvStoreStatus.text = getString(R.string.status_loading_store)
        if (storeSummary == null) {
            offersContainer.removeAllViews()
            tvEmptyOffers.visibility = View.GONE
            countdownJob?.cancel()
            tvReset.text = getString(R.string.reset_placeholder)
        }

        val generation = sessionGeneration
        tabJobs[TAB_STORE] = mainScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) { RiotStoreApi.fetchStore(activeSession) }
                if (generation != sessionGeneration) return@launch
                storeSummary = summary
                bindStore(summary)
                runCatching { saveHistory(summary) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != sessionGeneration) return@launch
                tvStoreStatus.text = getString(R.string.status_load_failed)
                showError(tvStoreError, getString(R.string.error_store_prefix, e.message ?: e.javaClass.simpleName))
            } finally {
                if (generation == sessionGeneration) {
                    loadingTabs.remove(TAB_STORE)
                    tabJobs.remove(TAB_STORE)
                    updateRefreshButtons()
                }
            }
        }
    }

    private fun bindStore(summary: StoreSummary) {
        tvAccount.text = getString(R.string.account_format, summary.account.displayName)
        tvVp.text = getString(R.string.vp_format, formatNumber(summary.vp))
        tvRp.text = getString(R.string.rp_format, formatNumber(summary.rp))
        tvStoreStatus.visibility = View.VISIBLE
        tvStoreStatus.text = getString(
            R.string.status_store_loaded,
            summary.account.region,
            summary.account.shard
        )

        offersContainer.removeAllViews()
        if (summary.offers.isEmpty()) {
            tvEmptyOffers.visibility = View.VISIBLE
        } else {
            tvEmptyOffers.visibility = View.GONE
            val inflater = LayoutInflater.from(this)
            var pair = LinearLayout(this)
            summary.offers.forEachIndexed { index, offer ->
                if (index % 2 == 0) {
                    pair = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    offersContainer.addView(pair)
                }
                val row = inflater.inflate(R.layout.item_offer, offersContainer, false)
                val indexView = row.findViewById<TextView>(R.id.tvOfferIndex)
                val nameView = row.findViewById<TextView>(R.id.tvOfferName)
                val priceView = row.findViewById<TextView>(R.id.tvOfferPrice)
                val iconView = row.findViewById<ImageView>(R.id.ivSkinIcon)

                indexView.text = getString(R.string.offer_index_format, index + 1)
                nameView.text = offer.name
                priceView.text = getString(R.string.offer_price_format, formatNumber(offer.vp))

                loadSkinIcon(iconView, offer.iconUrl, offer.name)
                pair.addView(row, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    setMargins(dp(3), dp(5), dp(3), dp(5))
                })
                row.setOnClickListener {
                    AlertDialog.Builder(this).setTitle(offer.name)
                        .setMessage("${formatNumber(offer.vp)} VP" + (summary.vp?.let { "\n부족 VP: ${formatNumber((offer.vp - it).coerceAtLeast(0))}" } ?: ""))
                        .setPositiveButton("닫기", null).show()
                }
            }
        }

        startCountdown(summary.resetSeconds)

        if (summary.walletError != null) {
            showError(tvStoreError, getString(R.string.error_wallet_prefix, summary.walletError))
        }
    }

    private fun startCountdown(remainingSeconds: Long) {
        countdownJob?.cancel()
        if (remainingSeconds <= 0L) {
            tvReset.text = getString(R.string.reset_unknown)
            return
        }
        val endAt = SystemClock.elapsedRealtime() + remainingSeconds * 1000L
        countdownJob = mainScope.launch {
            while (isActive) {
                val remain = (endAt - SystemClock.elapsedRealtime()) / 1000L
                if (remain <= 0L) {
                    tvReset.text = getString(R.string.reset_soon)
                    break
                }
                tvReset.text = getString(R.string.reset_format, formatDuration(remain))
                delay(1000L)
            }
        }
    }

    // ------------------------------------------------------------------
    // 보유 스킨
    // ------------------------------------------------------------------

    private fun loadOwnedSkins(activeSession: RiotSession, force: Boolean) {
        if (TAB_OWNED in loadingTabs) return
        if (!force && ownedSkins != null) return
        loadingTabs.add(TAB_OWNED)
        updateRefreshButtons()
        hideError(tvOwnedError)
        tvOwnedStatus.visibility = View.VISIBLE
        tvOwnedStatus.text = getString(R.string.status_loading_owned)

        val generation = sessionGeneration
        tabJobs[TAB_OWNED] = mainScope.launch {
            try {
                val skins = withContext(Dispatchers.IO) { RiotStoreApi.fetchOwnedSkins(activeSession) }
                if (generation != sessionGeneration) return@launch
                ownedSkins = skins
                bindOwnedSkins(skins)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != sessionGeneration) return@launch
                tvOwnedStatus.text = getString(R.string.status_load_failed)
                showError(tvOwnedError, getString(R.string.error_owned_prefix, e.message ?: e.javaClass.simpleName))
            } finally {
                if (generation == sessionGeneration) {
                    loadingTabs.remove(TAB_OWNED)
                    tabJobs.remove(TAB_OWNED)
                    updateRefreshButtons()
                }
            }
        }
    }

    private fun bindOwnedSkins(skins: List<OwnedSkin>) {
        tvOwnedStatus.visibility = View.GONE
        if (skins.isEmpty()) {
            tvOwnedCount.text = getString(R.string.owned_count_format, 0)
            tvOwnedEmpty.text = getString(R.string.owned_empty)
            tvOwnedEmpty.visibility = View.VISIBLE
            lvOwnedSkins.visibility = View.GONE
            ownedAdapter = null
            lvOwnedSkins.adapter = null
            return
        }
        val adapter = OwnedSkinAdapter(skins)
        ownedAdapter = adapter
        lvOwnedSkins.adapter = adapter
        lvOwnedSkins.visibility = View.VISIBLE
        tvOwnedEmpty.visibility = View.GONE
        applyOwnedFilter(etOwnedSearch.text?.toString().orEmpty())
    }

    private fun applyOwnedFilter(rawQuery: String) {
        val adapter = ownedAdapter ?: return
        val all = ownedSkins ?: return
        if (all.isEmpty()) return

        val query = rawQuery.trim()
        val filtered = if (query.isEmpty()) {
            all
        } else {
            all.filter {
                it.name.contains(query, ignoreCase = true) || it.weaponName.contains(query, ignoreCase = true)
            }
        }
        adapter.submit(filtered)

        if (query.isEmpty()) {
            tvOwnedCount.text = getString(R.string.owned_count_format, all.size)
        } else {
            tvOwnedCount.text = getString(R.string.owned_count_filtered_format, filtered.size, all.size)
        }

        if (filtered.isEmpty()) {
            tvOwnedEmpty.text = getString(R.string.owned_search_empty)
            tvOwnedEmpty.visibility = View.VISIBLE
            lvOwnedSkins.visibility = View.GONE
        } else {
            tvOwnedEmpty.visibility = View.GONE
            lvOwnedSkins.visibility = View.VISIBLE
        }
    }

    private inner class OwnedSkinAdapter(private var items: List<OwnedSkin>) : BaseAdapter() {
        fun submit(newItems: List<OwnedSkin>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView
                ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_owned_skin, parent, false)
            val skin = items[position]
            val weaponView = view.findViewById<TextView>(R.id.tvOwnedSkinWeapon)
            val nameView = view.findViewById<TextView>(R.id.tvOwnedSkinName)
            val iconView = view.findViewById<ImageView>(R.id.ivOwnedSkinIcon)

            weaponView.text = skin.weaponName
            nameView.text = skin.name
            loadSkinIcon(iconView, skin.iconUrl, skin.name)
            return view
        }
    }

    // ------------------------------------------------------------------
    // 장착 장비
    // ------------------------------------------------------------------

    private fun loadLoadout(activeSession: RiotSession, force: Boolean) {
        if (TAB_LOADOUT in loadingTabs) return
        if (!force && loadoutInfo != null) return
        loadingTabs.add(TAB_LOADOUT)
        updateRefreshButtons()
        hideError(tvLoadoutError)
        tvLoadoutStatus.visibility = View.VISIBLE
        tvLoadoutStatus.text = getString(R.string.status_loading_loadout)

        val generation = sessionGeneration
        tabJobs[TAB_LOADOUT] = mainScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { RiotStoreApi.fetchLoadout(activeSession) }
                if (generation != sessionGeneration) return@launch
                loadoutInfo = info
                bindLoadout(info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != sessionGeneration) return@launch
                tvLoadoutStatus.text = getString(R.string.status_load_failed)
                showError(tvLoadoutError, getString(R.string.error_loadout_prefix, e.message ?: e.javaClass.simpleName))
            } finally {
                if (generation == sessionGeneration) {
                    loadingTabs.remove(TAB_LOADOUT)
                    tabJobs.remove(TAB_LOADOUT)
                    updateRefreshButtons()
                }
            }
        }
    }

    private fun bindLoadout(info: LoadoutInfo) {
        tvLoadoutStatus.visibility = View.GONE

        val hasCard = info.playerCardName.isNotBlank() || info.playerCardImageUrl.isNotBlank()
        if (hasCard) {
            playerCardPanel.visibility = View.VISIBLE
            tvPlayerCardName.text = info.playerCardName.ifBlank { getString(R.string.player_card_unknown) }
            tvAccountLevel.text = info.accountLevel?.let { getString(R.string.account_level_format, it) }.orEmpty()
            val cardUrl = info.playerCardImageUrl.trim()
            if (cardUrl.isEmpty()) {
                ivPlayerCard.setImageResource(R.drawable.ic_skin_placeholder)
            } else {
                ivPlayerCard.contentDescription = info.playerCardName
                ivPlayerCard.load(cardUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_skin_placeholder)
                    error(R.drawable.ic_skin_placeholder)
                    fallback(R.drawable.ic_skin_placeholder)
                }
            }
        } else {
            playerCardPanel.visibility = View.GONE
        }

        loadoutContainer.removeAllViews()
        if (info.slots.isEmpty()) {
            tvLoadoutEmpty.visibility = View.VISIBLE
            return
        }
        tvLoadoutEmpty.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        for (slot in info.slots) {
            val row = inflater.inflate(R.layout.item_loadout, loadoutContainer, false)
            val iconView = row.findViewById<ImageView>(R.id.ivLoadoutIcon)
            val weaponView = row.findViewById<TextView>(R.id.tvLoadoutWeapon)
            val skinView = row.findViewById<TextView>(R.id.tvLoadoutSkin)
            val extraView = row.findViewById<TextView>(R.id.tvLoadoutExtra)

            weaponView.text = slot.weaponName
            skinView.text = slot.skinName

            val extras = ArrayList<String>(2)
            if (slot.chromaName.isNotBlank()) extras.add(slot.chromaName)
            if (slot.hasCharm) extras.add(getString(R.string.loadout_charm_label))
            if (extras.isEmpty()) {
                extraView.visibility = View.GONE
            } else {
                extraView.visibility = View.VISIBLE
                extraView.text = extras.joinToString(" · ")
            }

            loadSkinIcon(iconView, slot.iconUrl, slot.skinName)
            loadoutContainer.addView(row)
        }
    }

    // ------------------------------------------------------------------
    // 전적 정보
    // ------------------------------------------------------------------

    private fun selectMatchFilter(competitive: Boolean) {
        if (matchFilterCompetitive == competitive) {
            updateMatchFilterStyles()
            if (matchHistory != null) return
        }
        matchFilterCompetitive = competitive
        updateMatchFilterStyles()

        val activeSession = session ?: return
        if (loginInProgress) return
        tabJobs[TAB_COMP]?.cancel()
        tabJobs.remove(TAB_COMP)
        loadingTabs.remove(TAB_COMP)
        compRequestSeq++
        matchHistory = matchCache[competitive]
        val cached = matchHistory
        if (cached != null) { bindMatchHistory(cached); updateRefreshButtons() }
        else loadMatchHistory(activeSession, force = true)
    }

    private fun updateMatchFilterStyles() {
        val states = listOf(
            tvFilterAll to !matchFilterCompetitive,
            tvFilterComp to matchFilterCompetitive
        )
        for ((view, selected) in states) {
            view.isSelected = selected
            view.setTextColor(getColor(if (selected) R.color.valorant_offwhite else R.color.valorant_muted))
            view.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            view.setBackgroundResource(
                if (selected) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected
            )
        }
    }

    private fun loadMatchHistory(activeSession: RiotSession, force: Boolean) {
        if (!force && matchHistory != null) return
        val competitiveOnly = matchFilterCompetitive
        val seq = ++compRequestSeq
        loadingTabs.add(TAB_COMP)
        updateRefreshButtons()
        hideError(tvCompError)
        tvCompStatus.visibility = View.VISIBLE
        tvCompStatus.text = getString(R.string.status_loading_comp)
        if (matchHistory == null) {
            tvCompSummary.visibility = View.GONE
            tvCompEmpty.visibility = View.GONE
            compContainer.removeAllViews()
        }

        val generation = sessionGeneration
        tabJobs[TAB_COMP] = mainScope.launch {
            try {
                val history = withContext(Dispatchers.IO) {
                    RiotStoreApi.fetchMatchHistory(activeSession, competitiveOnly)
                }
                if (generation != sessionGeneration || seq != compRequestSeq) return@launch
                matchHistory = history
                matchCache[competitiveOnly] = history
                bindMatchHistory(history)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != sessionGeneration || seq != compRequestSeq) return@launch
                tvCompStatus.text = getString(R.string.status_load_failed)
                showError(tvCompError, getString(R.string.error_comp_prefix, e.message ?: e.javaClass.simpleName))
            } finally {
                if (seq == compRequestSeq) {
                    loadingTabs.remove(TAB_COMP)
                    tabJobs.remove(TAB_COMP)
                    updateRefreshButtons()
                }
            }
        }
    }

    private fun bindMatchHistory(history: MatchHistory) {
        tvCompStatus.visibility = View.GONE
        compContainer.removeAllViews()

        val matches = history.matches
        if (matches.isEmpty()) {
            tvCompSummary.visibility = View.GONE
            tvCompEmpty.text = getString(
                if (history.competitiveOnly) R.string.comp_empty_competitive else R.string.comp_empty
            )
            tvCompEmpty.visibility = View.VISIBLE
            return
        }
        tvCompEmpty.visibility = View.GONE

        // 요약: 최근 N경기 · W승 L패 · 승률 P%
        val wins = matches.count { it.result == MatchResult.WIN }
        val losses = matches.count { it.result == MatchResult.LOSS }
        val draws = matches.count { it.result == MatchResult.DRAW }
        val decided = wins + losses
        val summaryParts = ArrayList<String>()
        summaryParts.add(getString(R.string.match_summary_count, matches.size))
        if (decided > 0) {
            var record = getString(R.string.match_summary_record, wins, losses)
            if (draws > 0) record += " " + getString(R.string.match_summary_draw, draws)
            val winRate = Math.round(wins * 100.0 / decided).toInt()
            record += " · " + getString(R.string.match_summary_winrate, winRate)
            summaryParts.add(record)
        }
        if (history.competitiveOnly) {
            val tierName = history.currentTierName
            if (!tierName.isNullOrBlank()) {
                var rank = tierName
                val rr = history.currentRr
                if (rr != null) rank += " · " + getString(R.string.match_summary_rr, formatNumber(rr))
                summaryParts.add(rank)
            }
        }
        tvCompSummary.visibility = View.VISIBLE
        tvCompSummary.text = summaryParts.joinToString(" · ")

        val inflater = LayoutInflater.from(this)
        val winColor = getColor(R.color.valorant_win)
        val lossColor = getColor(R.color.valorant_loss)
        val mutedColor = getColor(R.color.valorant_muted)

        for (match in matches) {
            val row = inflater.inflate(R.layout.item_comp_match, compContainer, false)
            val agentIcon = row.findViewById<ImageView>(R.id.ivMatchAgent)
            val agentNameView = row.findViewById<TextView>(R.id.tvMatchAgent)
            val mapView = row.findViewById<TextView>(R.id.tvMatchMap)
            val modeView = row.findViewById<TextView>(R.id.tvMatchMode)
            val outcomeView = row.findViewById<TextView>(R.id.tvMatchOutcome)
            val scoreView = row.findViewById<TextView>(R.id.tvMatchScore)
            val dateView = row.findViewById<TextView>(R.id.tvMatchDate)
            val kdaView = row.findViewById<TextView>(R.id.tvMatchKda)
            val acsView = row.findViewById<TextView>(R.id.tvMatchAcs)
            val rightColumn = row.findViewById<LinearLayout>(R.id.matchRightColumn)
            val tierIcon = row.findViewById<ImageView>(R.id.ivMatchTierIcon)
            val tierNameView = row.findViewById<TextView>(R.id.tvMatchTierName)
            val earnedView = row.findViewById<TextView>(R.id.tvMatchEarned)
            val movementView = row.findViewById<TextView>(R.id.tvMatchMovement)

            mapView.text = match.mapName
            modeView.text = match.modeLabel
            dateView.text = formatMatchDate(match.startTimeMillis)

            when (match.result) {
                MatchResult.WIN -> {
                    outcomeView.visibility = View.VISIBLE
                    outcomeView.text = getString(R.string.match_win)
                    outcomeView.setTextColor(winColor)
                }
                MatchResult.LOSS -> {
                    outcomeView.visibility = View.VISIBLE
                    outcomeView.text = getString(R.string.match_loss)
                    outcomeView.setTextColor(lossColor)
                }
                MatchResult.DRAW -> {
                    outcomeView.visibility = View.VISIBLE
                    outcomeView.text = getString(R.string.match_draw)
                    outcomeView.setTextColor(mutedColor)
                }
                MatchResult.UNKNOWN -> outcomeView.visibility = View.GONE
            }

            if (match.scoreLabel.isBlank()) {
                scoreView.visibility = View.GONE
            } else {
                scoreView.visibility = View.VISIBLE
                scoreView.text = match.scoreLabel
            }

            agentNameView.text = match.agentName
            loadAgentIcon(agentIcon, match.agentIconUrl, match.agentName)

            val kills = match.kills
            if (kills != null) {
                kdaView.visibility = View.VISIBLE
                kdaView.text = getString(
                    R.string.match_kda_format,
                    kills,
                    match.deaths ?: 0,
                    match.assists ?: 0
                )
            } else {
                kdaView.visibility = View.GONE
            }

            val acs = match.acs
            if (acs != null) {
                acsView.visibility = View.VISIBLE
                acsView.text = getString(R.string.match_acs_format, acs)
            } else {
                acsView.visibility = View.GONE
            }

            val hasRankInfo =
                !match.tierName.isNullOrBlank() || match.rrEarned != null || match.rrAfter != null
            if (!hasRankInfo) {
                rightColumn.visibility = View.GONE
            } else {
                rightColumn.visibility = View.VISIBLE

                val tierText = buildString {
                    if (!match.tierName.isNullOrBlank()) append(match.tierName)
                    if (match.rrAfter != null) {
                        if (isNotEmpty()) append(" · ")
                        append(getString(R.string.comp_rr_format, formatNumber(match.rrAfter)))
                    }
                }
                if (tierText.isBlank()) {
                    tierNameView.visibility = View.GONE
                } else {
                    tierNameView.visibility = View.VISIBLE
                    tierNameView.text = tierText
                }

                val tierIconUrl = match.tierIconUrl.orEmpty().trim()
                if (tierIconUrl.isEmpty()) {
                    tierIcon.visibility = View.GONE
                } else {
                    tierIcon.visibility = View.VISIBLE
                    tierIcon.contentDescription = match.tierName
                    tierIcon.load(tierIconUrl) { crossfade(true) }
                }

                val earned = match.rrEarned
                if (earned == null) {
                    earnedView.visibility = View.GONE
                } else {
                    earnedView.visibility = View.VISIBLE
                    earnedView.text = when {
                        earned > 0 -> getString(R.string.comp_earned_plus, earned)
                        earned < 0 -> getString(R.string.comp_earned_minus, earned)
                        else -> getString(R.string.comp_earned_zero)
                    }
                    earnedView.setTextColor(
                        when {
                            earned > 0 -> winColor
                            earned < 0 -> lossColor
                            else -> mutedColor
                        }
                    )
                }

                val movement = match.movementLabel
                if (movement.isNullOrBlank()) {
                    movementView.visibility = View.GONE
                } else {
                    movementView.visibility = View.VISIBLE
                    movementView.text = movement
                    movementView.setTextColor(
                        when (movement) {
                            getString(R.string.movement_promoted) -> winColor
                            getString(R.string.movement_demoted) -> lossColor
                            else -> mutedColor
                        }
                    )
                }
            }

            compContainer.addView(row)
        }
    }

    private fun loadAgentIcon(iconView: ImageView, rawUrl: String, name: String) {
        val iconUrl = rawUrl.trim()
        if (iconUrl.isEmpty()) {
            iconView.setImageResource(R.drawable.ic_skin_placeholder)
            iconView.contentDescription = getString(R.string.offer_icon_placeholder_desc)
        } else {
            iconView.contentDescription = name
            iconView.load(iconUrl) {
                crossfade(true)
                placeholder(R.drawable.ic_skin_placeholder)
                error(R.drawable.ic_skin_placeholder)
                fallback(R.drawable.ic_skin_placeholder)
            }
        }
    }

    private fun formatMatchDate(millis: Long): String {
        if (millis <= 0L) return "-"
        return matchDateFormatter.format(Date(millis))
    }

    // ------------------------------------------------------------------
    // 공통 UI 도우미
    // ------------------------------------------------------------------

    private fun loadSkinIcon(iconView: ImageView, rawUrl: String, name: String) {
        val iconUrl = rawUrl.trim()
        if (iconUrl.isEmpty()) {
            iconView.setImageResource(R.drawable.ic_skin_placeholder)
            iconView.contentDescription = getString(R.string.offer_icon_placeholder_desc)
        } else {
            iconView.contentDescription = getString(R.string.offer_icon_desc, name)
            iconView.load(iconUrl) {
                crossfade(true)
                placeholder(R.drawable.ic_skin_placeholder)
                error(R.drawable.ic_skin_placeholder)
                fallback(R.drawable.ic_skin_placeholder)
            }
        }
    }

    private fun updateHeaderState() {
        updateRefreshButtons()
    }

    private fun updateRefreshButtons() {
        btnRefreshStore.isEnabled = !loginInProgress && TAB_STORE !in loadingTabs
        btnRefreshOwned.isEnabled = !loginInProgress && TAB_OWNED !in loadingTabs
        btnRefreshLoadout.isEnabled = !loginInProgress && TAB_LOADOUT !in loadingTabs
        btnRefreshComp.isEnabled = !loginInProgress && TAB_COMP !in loadingTabs
        btnLogin.isEnabled = !loginInProgress
        btnLogin.text = getString(
            when {
                loginInProgress -> R.string.btn_logging_in
                session != null -> R.string.btn_relogin
                else -> R.string.btn_login
            }
        )
        if (!loginInProgress && session != null) btnLogin.text = "계정"
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private fun accountKey(): String = session?.account?.puuid?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
    } ?: "guest"
    private fun historyPrefs() = getSharedPreferences("shop_" + accountKey(), MODE_PRIVATE)
    private fun note(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun accountMenu() {
        AlertDialog.Builder(this).setTitle(session?.account?.displayName ?: "계정")
            .setItems(arrayOf("다른 계정으로 로그인", "로컬 상점 기록 삭제", "로그아웃")) { _, choice ->
                when (choice) {
                    0 -> signOut { openRiotLogin() }
                    1 -> historyPrefs().edit().clear().apply().also { note("기록 삭제됨") }
                    2 -> signOut {}
                }
            }.setNegativeButton("닫기", null).show()
    }
    private fun signOut(done: () -> Unit) {
        session = null
        resetTabData()
        tvAccount.text = getString(R.string.account_placeholder)
        tvStatus.text = getString(R.string.status_idle)
        tvStoreStatus.text = getString(R.string.status_store_logged_out)
        tvOwnedStatus.text = getString(R.string.status_owned_logged_out)
        tvLoadoutStatus.text = getString(R.string.status_loadout_logged_out)
        tvCompStatus.text = getString(R.string.status_comp_logged_out)
        hideError(tvGlobalError)
        loginInProgress = true; updateRefreshButtons()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            loginInProgress = false; updateRefreshButtons()
            if (!isFinishing && !isDestroyed) done()
        }
    }
    private fun saveHistory(summary: StoreSummary) {
        if (summary.offers.isEmpty()) return
        val prefs = historyPrefs()
        val old = runCatching { JSONArray(prefs.getString("snapshots", "[]")) }.getOrDefault(JSONArray())
        val signature = summary.offers.map { it.itemId }.sorted().joinToString(",") +
            ":" + ((System.currentTimeMillis() / 1000 + summary.resetSeconds + 300) / 600)
        if (old.optJSONObject(0)?.optString("signature") == signature) return
        val current = JSONObject().put("signature", signature).put("time", System.currentTimeMillis())
            .put("items", JSONArray(summary.offers.map { "${it.name} · ${formatNumber(it.vp)} VP" }))
        val result = JSONArray().put(current)
        for (i in 0 until minOf(old.length(), 29)) result.put(old.get(i))
        prefs.edit().putString("snapshots", result.toString()).apply()
    }
    private fun historyDialog() {
        if (session == null) { note("먼저 로그인하세요."); return }
        val list = runCatching { JSONArray(historyPrefs().getString("snapshots", "[]")) }.getOrDefault(JSONArray())
        val entries = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { entry ->
            val items = entry.optJSONArray("items") ?: JSONArray()
            formatMatchDate(entry.optLong("time")) + "\n" + (0 until items.length()).joinToString("\n") { items.optString(it) }
        }
        AlertDialog.Builder(this).setTitle("최근 상점 기록 (이 기기)")
            .setItems(entries.ifEmpty { listOf("아직 조회 기록이 없습니다.") }.toTypedArray(), null)
            .setPositiveButton("닫기", null).show()
    }
    private fun budgetDialog() {
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun number(hintText: String, value: Int?) = EditText(this).apply {
            hint = hintText; inputType = android.text.InputType.TYPE_CLASS_NUMBER
            value?.let { setText(it.toString()) }; fields.addView(this)
        }
        val balance = number("현재 VP", storeSummary?.vp)
        val target = number("목표 VP", null)
        val result = TextView(this).apply { fields.addView(this) }
        val dialog = AlertDialog.Builder(this).setTitle("VP 예산 계산").setView(fields)
            .setPositiveButton("계산", null).setNegativeButton("닫기", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val b = balance.text.toString().toLongOrNull()
            val t = target.text.toString().toLongOrNull()
            result.text = if (b == null || t == null || b < 0 || t < 0) "숫자를 입력하세요." else "부족 VP: ${(t-b).coerceAtLeast(0)}"
        } }; dialog.show()
    }
    private fun resultDialog(title: String, lines: List<Pair<String, String>>) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        lines.forEach { (label, image) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
            if (image.isNotBlank()) row.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; load(image); contentDescription = label }, LinearLayout.LayoutParams(dp(78), dp(65)))
            row.addView(TextView(this).apply { text = label; textSize = 14f; setPadding(dp(6),0,0,0) }, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(row)
        }
        AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(body) }).setPositiveButton("닫기", null).show()
    }
    private fun metadata(category: String): Map<String, CatalogItem> {
        val cat = if (category == "크로마") "스킨" else category
        if (cat !in PublicCatalog.categories) return emptyMap()
        val result = mutableMapOf<String, CatalogItem>()
        PublicCatalog.load(cat).forEach { item ->
            (listOf(item.id) + item.levelIds).forEach { result[it.lowercase()] = item }
            item.variants.forEach { v -> if (v.id.isNotBlank()) result[v.id.lowercase()] = item.copy(name = v.name, image = v.image.ifBlank { item.image }) }
        }
        return result
    }
    private fun showExtras() {
        val summary = storeSummary ?: run { note("상점을 먼저 조회하세요."); return }
        if (summary.extras.isEmpty()) { note("추가 상점 응답을 확인할 수 없습니다."); return }
        val generation = sessionGeneration
        AlertDialog.Builder(this).setTitle("추가 상점").setItems(summary.extras.map { it.title }.toTypedArray()) { _, idx ->
            val section = summary.extras[idx]
            if (!section.included || section.offers.isEmpty()) {
                resultDialog(section.title, listOf("현재 서버에서 제공된 상품이 없습니다." to "")); return@setItems
            }
            extrasJob?.cancel()
            note("상품 정보를 불러오는 중…")
            extrasJob = mainScope.launch {
                val lines = withContext(Dispatchers.IO) {
                    val catalogs = section.offers.map { it.category }.distinct().associateWith { runCatching { metadata(it) }.getOrDefault(emptyMap()) }
                    section.offers.map { offer ->
                        val item = catalogs[offer.category]?.get(offer.id.lowercase())
                        val name = item?.name ?: offer.id
                        (name + "\n" + offer.cost + (offer.discount?.let { " · 할인 $it%" } ?: "")) to item?.image.orEmpty()
                    }
                }
                if (generation == sessionGeneration) resultDialog(section.title, listOfNotNull(section.remaining?.let { "조회 시점 남은 시간: ${formatDuration(it)}" to "" }) + lines)
            }
        }.setNegativeButton("닫기", null).show()
    }
    private fun cosmeticsDialog() {
        val active = session ?: run { note("먼저 로그인하세요."); return }
        val categories = OwnedCategory.entries.filter { it != OwnedCategory.SKIN }
        val generation = sessionGeneration
        AlertDialog.Builder(this).setTitle("보유 아이템").setItems(categories.map { it.label }.toTypedArray()) { _, index ->
            val cat = categories[index]
            extrasJob?.cancel(); note("보유 ${cat.label} 조회 중…")
            extrasJob = mainScope.launch {
                try {
                    val lines = withContext(Dispatchers.IO) {
                        val ids = RiotStoreApi.fetchOwnedCosmetics(active, cat)
                        val lookup = runCatching { metadata(cat.catalog) }.getOrDefault(emptyMap())
                        ids.map { id -> lookup[id.lowercase()]?.let { it.name to it.image } ?: (id to "") }.distinct().sortedBy { it.first }
                    }
                    if (generation == sessionGeneration) resultDialog("보유 ${cat.label} · ${lines.size}개", lines.ifEmpty { listOf("보유 항목 없음" to "") })
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (generation == sessionGeneration) resultDialog("조회 실패", listOf((e.message ?: "서버 응답 오류") to "")) }
            }
        }.setNegativeButton("닫기", null).show()
    }
    private fun analyzeDialog() {
        val history = matchHistory ?: run { note("전적을 먼저 조회하세요."); return }
        val matches = history.matches
        fun stats(group: List<MatchRecord>): String {
            val wins = group.count { it.result == MatchResult.WIN }
            val decided = group.count { it.result == MatchResult.WIN || it.result == MatchResult.LOSS }
            val kd = group.filter { it.kills != null && it.deaths != null }
            val deaths = kd.sumOf { it.deaths ?: 0 }
            val acs = group.mapNotNull { it.acs }
            return "${group.size}경기 · 승률 " + (if (decided > 0) "${wins * 100 / decided}%" else "-") +
                " · K/D " + (if (deaths > 0) String.format(Locale.US, "%.2f", kd.sumOf { it.kills ?: 0 }.toDouble()/deaths) else "-") +
                " · ACS " + (if (acs.isNotEmpty()) acs.average().toInt().toString() else "-")
        }
        val lines = mutableListOf("최근 조회 ${matches.size}경기 (상세 데이터가 없는 경기는 일부 지표 제외)\n${stats(matches)}" to "")
        val rr = matches.filter { it.isCompetitive && it.rrEarned != null }.sortedBy { it.startTimeMillis }
        if (rr.isNotEmpty()) {
            lines.add(("RR 변화 (오래된 경기 → 최근 경기)\n" + rr.joinToString("\n") { m ->
                val delta = m.rrEarned ?: 0
                "${formatMatchDate(m.startTimeMillis)}  ${if (delta >= 0) "+" else ""}$delta  ${if (delta < 0) "−" else "+"}" + "▰".repeat((kotlin.math.abs(delta.toLong()) / 5).toInt().coerceIn(0, 12))
            } + "\n합계: ${rr.sumOf { it.rrEarned ?: 0 }} RR") to "")
        }
        lines.add("요원별" to "")
        matches.filter { it.agentName.isNotBlank() && it.hasDetail }.groupBy { it.agentName }.toList().sortedByDescending { it.second.size }
            .forEach { (name, group) -> lines.add("$name\n${stats(group)}" to group.first().agentIconUrl) }
        lines.add("맵별" to "")
        matches.filter { it.mapName.isNotBlank() }.groupBy { it.mapName }.toList().sortedByDescending { it.second.size }
            .forEach { (name, group) -> lines.add("$name\n${stats(group)}" to "") }
        resultDialog("전적 분석 · " + if (history.competitiveOnly) "경쟁전" else "전체", lines)
    }

    private fun showError(view: TextView, message: String) {
        view.text = message
        view.visibility = View.VISIBLE
    }

    private fun hideError(view: TextView) {
        view.visibility = View.GONE
    }

    private fun formatNumber(value: Int?): String =
        if (value == null) "-" else String.format(Locale.US, "%,d", value)

    private fun formatDuration(totalSeconds: Long): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d시간 %02d분 %02d초", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d분 %02d초", minutes, seconds)
        }
    }

    override fun onDestroy() {
        countdownJob?.cancel()
        extrasJob?.cancel()
        tabJobs.values.forEach { it.cancel() }
        mainScope.cancel()
        super.onDestroy()
    }
}

