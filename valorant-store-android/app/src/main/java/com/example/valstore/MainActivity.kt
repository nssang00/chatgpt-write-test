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
import android.widget.ListView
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
    private lateinit var lvOwnedSkins: ListView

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

    // 경쟁전 전적 탭
    private lateinit var scrollComp: ScrollView
    private lateinit var btnRefreshComp: Button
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
    private var compMatches: List<CompetitiveMatch>? = null
    private var ownedAdapter: OwnedSkinAdapter? = null

    private val matchDateFormatter = SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA)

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
        tvCompStatus = findViewById(R.id.tvCompStatus)
        tvCompSummary = findViewById(R.id.tvCompSummary)
        compContainer = findViewById(R.id.compContainer)
        tvCompEmpty = findViewById(R.id.tvCompEmpty)
        tvCompError = findViewById(R.id.tvCompError)
    }

    private fun setupListeners() {
        btnLogin.setOnClickListener { openRiotLogin() }
        tabViews.forEachIndexed { index, tab ->
            tab.setOnClickListener { selectTab(index) }
        }
        btnRefreshStore.setOnClickListener { refreshTab(TAB_STORE) }
        btnRefreshOwned.setOnClickListener { refreshTab(TAB_OWNED) }
        btnRefreshLoadout.setOnClickListener { refreshTab(TAB_LOADOUT) }
        btnRefreshComp.setOnClickListener { refreshTab(TAB_COMP) }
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
        compMatches = null
        ownedAdapter = null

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

        when (index) {
            TAB_STORE -> scrollStore.scrollTo(0, 0)
            TAB_LOADOUT -> scrollLoadout.scrollTo(0, 0)
            TAB_COMP -> scrollComp.scrollTo(0, 0)
        }

        if (!loginInProgress) ensureTabDataLoaded(index)
    }

    private fun ensureTabDataLoaded(index: Int, force: Boolean = false) {
        val activeSession = session ?: return
        when (index) {
            TAB_STORE -> if (force || storeSummary == null) loadStore(activeSession, force)
            TAB_OWNED -> if (force || ownedSkins == null) loadOwnedSkins(activeSession, force)
            TAB_LOADOUT -> if (force || loadoutInfo == null) loadLoadout(activeSession, force)
            TAB_COMP -> if (force || compMatches == null) loadCompetitive(activeSession, force)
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
        offersContainer.removeAllViews()
        tvEmptyOffers.visibility = View.GONE
        countdownJob?.cancel()
        tvReset.text = getString(R.string.reset_placeholder)

        val generation = sessionGeneration
        tabJobs[TAB_STORE] = mainScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) { RiotStoreApi.fetchStore(activeSession) }
                if (generation != sessionGeneration) return@launch
                storeSummary = summary
                bindStore(summary)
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
            summary.offers.forEachIndexed { index, offer ->
                val row = inflater.inflate(R.layout.item_offer, offersContainer, false)
                val indexView = row.findViewById<TextView>(R.id.tvOfferIndex)
                val nameView = row.findViewById<TextView>(R.id.tvOfferName)
                val priceView = row.findViewById<TextView>(R.id.tvOfferPrice)
                val iconView = row.findViewById<ImageView>(R.id.ivSkinIcon)

                indexView.text = getString(R.string.offer_index_format, index + 1)
                nameView.text = offer.name
                priceView.text = getString(R.string.offer_price_format, formatNumber(offer.vp))

                loadSkinIcon(iconView, offer.iconUrl, offer.name)
                offersContainer.addView(row)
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
    // 경쟁전 전적
    // ------------------------------------------------------------------

    private fun loadCompetitive(activeSession: RiotSession, force: Boolean) {
        if (TAB_COMP in loadingTabs) return
        if (!force && compMatches != null) return
        loadingTabs.add(TAB_COMP)
        updateRefreshButtons()
        hideError(tvCompError)
        tvCompStatus.visibility = View.VISIBLE
        tvCompStatus.text = getString(R.string.status_loading_comp)

        val generation = sessionGeneration
        tabJobs[TAB_COMP] = mainScope.launch {
            try {
                val matches = withContext(Dispatchers.IO) { RiotStoreApi.fetchCompetitiveHistory(activeSession) }
                if (generation != sessionGeneration) return@launch
                compMatches = matches
                bindCompetitive(matches)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != sessionGeneration) return@launch
                tvCompStatus.text = getString(R.string.status_load_failed)
                showError(tvCompError, getString(R.string.error_comp_prefix, e.message ?: e.javaClass.simpleName))
            } finally {
                if (generation == sessionGeneration) {
                    loadingTabs.remove(TAB_COMP)
                    tabJobs.remove(TAB_COMP)
                    updateRefreshButtons()
                }
            }
        }
    }

    private fun bindCompetitive(matches: List<CompetitiveMatch>) {
        tvCompStatus.visibility = View.GONE
        compContainer.removeAllViews()
        if (matches.isEmpty()) {
            tvCompSummary.visibility = View.GONE
            tvCompEmpty.visibility = View.VISIBLE
            return
        }
        tvCompEmpty.visibility = View.GONE

        val latest = matches.first()
        tvCompSummary.visibility = View.VISIBLE
        tvCompSummary.text = getString(
            R.string.comp_summary_format,
            matches.size,
            latest.tierName,
            formatNumber(latest.rrAfter)
        )

        val inflater = LayoutInflater.from(this)
        val winColor = getColor(R.color.valorant_win)
        val lossColor = getColor(R.color.valorant_loss)
        val mutedColor = getColor(R.color.valorant_muted)

        for (match in matches) {
            val row = inflater.inflate(R.layout.item_comp_match, compContainer, false)
            val iconView = row.findViewById<ImageView>(R.id.ivCompTierIcon)
            val mapView = row.findViewById<TextView>(R.id.tvCompMap)
            val tierView = row.findViewById<TextView>(R.id.tvCompTier)
            val dateView = row.findViewById<TextView>(R.id.tvCompDate)
            val rrView = row.findViewById<TextView>(R.id.tvCompRr)
            val earnedView = row.findViewById<TextView>(R.id.tvCompEarned)
            val movementView = row.findViewById<TextView>(R.id.tvCompMovement)

            mapView.text = match.mapName
            tierView.text = match.tierName
            dateView.text = formatMatchDate(match.startTimeMillis)
            rrView.text = getString(R.string.comp_rr_format, formatNumber(match.rrAfter))

            val earned = match.rrEarned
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

            movementView.text = match.movementLabel
            movementView.setTextColor(
                when (match.movementLabel) {
                    getString(R.string.movement_promoted) -> winColor
                    getString(R.string.movement_demoted) -> lossColor
                    else -> mutedColor
                }
            )

            val iconUrl = match.tierIconUrl.trim()
            if (iconUrl.isEmpty()) {
                iconView.visibility = View.GONE
            } else {
                iconView.visibility = View.VISIBLE
                iconView.contentDescription = match.tierName
                iconView.load(iconUrl) {
                    crossfade(true)
                }
            }
            compContainer.addView(row)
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
        tabJobs.values.forEach { it.cancel() }
        mainScope.cancel()
        super.onDestroy()
    }
}
