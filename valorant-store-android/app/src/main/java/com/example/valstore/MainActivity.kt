package com.example.valstore

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import coil.load
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private val bg = Color.rgb(12, 19, 29)
    private val surface = Color.rgb(25, 37, 52)
    private val ink = Color.rgb(238, 243, 250)
    private val muted = Color.rgb(172, 187, 205)
    private val accent = Color.rgb(255, 92, 113)
    private val gold = Color.rgb(255, 216, 140)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val local by lazy { LocalProfile(this) }
    private var summary: StoreSummary? = null
    private var accountData: AccountData? = null
    private var accountMetadata = AccountMetadata()
    private var accountJob: Job? = null
    private var accountLoading = false
    private var accountError = ""
    private var matchFilter = "전체"
    private val accountPrefs by lazy { getSharedPreferences("account_options", MODE_PRIVATE) }
    private val autoAccount get() = accountPrefs.getBoolean("read_account_details", false)
    private var endAt = 0L
    private var loadedAt = 0L
    private var pending = false
    private var error = ""
    private var tab = 0
    private var category = "스킨"
    private var catalog = emptyList<CatalogItem>()
    private var catalogCategory = ""
    private var catalogJob: Job? = null
    private var catalogError = ""
    private var query = ""
    private var weapon = "전체 무기"
    private var tier = "전체 등급"
    private var collectionMode = "관심"
    private var limit = 36
    private lateinit var body: LinearLayout
    private lateinit var nav: LinearLayout
    private var timer: TextView? = null
    private var results: LinearLayout? = null
    private val profileKey get() = local.key(summary?.account)
    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val url = result.data?.getStringExtra(LoginWebViewActivity.EXTRA_REDIRECT_URL)
        result.data?.removeExtra(LoginWebViewActivity.EXTRA_REDIRECT_URL)
        if (result.resultCode == RESULT_OK && url != null && DashboardRules.validCallback(url)) {
            val tokens = RiotStoreApi.parseRedirectUrl(url)
            if (tokens != null) loadStore(tokens) else finishLogin("로그인 결과가 올바르지 않습니다.")
        } else finishLogin(if (result.resultCode == RESULT_CANCELED) "로그인이 취소되었습니다." else "올바르지 않은 로그인 응답입니다.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = column().apply { setBackgroundColor(bg); fitsSystemWindows = true }
        val head = row().apply { setPadding(dp(18), dp(12), dp(18), dp(8)) }
        head.addView(label("VAL DASH", 24f, accent, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(label("2.6.0", 12f, muted))
        root.addView(head)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        body = column().apply { setPadding(dp(16), dp(6), dp(16), dp(18)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        nav = row().apply { setBackgroundColor(surface); setPadding(dp(3), dp(5), dp(3), dp(5)) }
        root.addView(nav)
        setContentView(root)
        selectTab(0)
        scope.launch {
            while (isActive) { updateTimer(); delay(1000) }
        }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun label(s: String, size: Float = 14f, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(3), 0, dp(3))
    }
    private fun rounded(color: Int, border: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(14).toFloat()
        if (border != 0) setStroke(dp(1), border)
    }
    private fun card(border: Int = 0) = column().apply {
        background = rounded(surface, border); setPadding(dp(12), dp(10), dp(12), dp(10))
    }
    private fun LinearLayout.block(v: View) {
        addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
    private fun button(s: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 14f; minHeight = dp(44); setTextColor(if (primary) bg else ink)
        backgroundTintList = ColorStateList.valueOf(if (primary) accent else Color.rgb(48, 64, 82))
        setOnClickListener { action() }
    }
    private fun title(s: String) { body.block(label(s, 22f, ink, true)) }
    private fun caption(s: String) { body.block(label(s, 13f, muted)) }
    private fun selectTab(index: Int) {
        tab = index; limit = 36; render()
        if (tab == 2 || tab == 3) ensureCatalog()
    }
    private fun render() {
        timer = null; results = null; body.removeAllViews(); nav.removeAllViews()
        listOf("홈", "상점", "도감", "컬렉션", "계정").forEachIndexed { i, name ->
            nav.addView(label(name, 13f, if (tab == i) accent else muted, tab == i).apply {
                gravity = Gravity.CENTER; minHeight = dp(48); isClickable = true; isFocusable = true
                setOnClickListener { selectTab(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        when (tab) {
            0 -> home()
            1 -> store()
            2, 3 -> catalogPage()
            4 -> accountPage()
        }
    }
    private fun home() {
        title("내 대시보드")
        val account = card()
        account.addView(label(summary?.account?.displayName ?: "라이엇 계정을 연결하세요", 19f, ink, true))
        account.addView(label(summary?.let { "${it.account.region} · 마지막 조회 ${DateFormat.getDateTimeInstance().format(Date(loadedAt))}" }
            ?: "도감과 로컬 컬렉션은 로그인 없이 이용할 수 있습니다.", 13f, muted))
        account.block(button(if (pending) "연결 중…" else if (summary == null) "라이엇 로그인" else "계정 관리", true) {
            if (summary == null) startLogin(false) else selectTab(4)
        }.apply { isEnabled = !pending })
        body.block(account)
        balance()
        status()
        title("오늘의 상점")
        timer = label("", 15f, accent, true).also { body.block(it) }
        updateTimer()
        offerCards()
        body.block(button("스킨 도감 보기") { selectTab(2) })
    }
    private fun balance() {
        val line = row()
        val values = listOf("VP" to format(summary?.vp), "RP" to format(summary?.rp),
            "관심" to local.favorites(profileKey).size.toString())
        values.forEachIndexed { i, (name, value) ->
            val cell = card()
            cell.addView(label(name, 13f, muted)); cell.addView(label(value, 20f, if (i == 0) gold else ink, true))
            line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
        body.block(line)
    }
    private fun status() {
        if (pending) caption("계정 정보를 불러오고 있습니다…")
        if (error.isNotBlank()) body.block(label(error, 14f, accent))
        if (summary?.walletError != null) caption("지갑 잔액을 불러오지 못했습니다.")
    }
    private fun store() {
        title("일일 상점")
        balance(); status()
        timer = label("", 16f, accent, true).also { body.block(it) }; updateTimer()
        body.block(button(if (summary == null) "라이엇 로그인" else "다시 조회", true) { startLogin(false) }.apply { isEnabled = !pending })
        offerCards()
        caption("야시장·한정 번들·액세서리의 실시간 계정 조회는 지원하지 않습니다. 공개 도감에서 항목을 확인할 수 있습니다.")
        body.block(button("번들 도감") { category = "번들"; query = ""; selectTab(2) })
    }
    private fun offerCards() {
        val offers = summary?.offers.orEmpty()
        if (offers.isEmpty()) { caption(if (summary == null) "로그인 후 오늘의 상품을 확인하세요." else "표시할 상품이 없습니다."); return }
        if (endAt <= SystemClock.elapsedRealtime()) caption("마지막 조회 정보입니다. 만료 후 다시 조회하세요.")
        offers.chunked(2).forEach { pair ->
            val line = row().apply { gravity = Gravity.TOP }
            pair.forEachIndexed { i, offer ->
                val c = card()
                c.addView(image(offer.iconUrl, 88))
                c.addView(label(offer.name, 14f, ink, true))
                c.addView(label(if (offer.vp > 0) "${format(offer.vp)} VP" else "가격 미확인", 15f, gold, true))
                c.addView(label(summary?.vp?.let { if (offer.vp <= 0) " " else if (it >= offer.vp) "보유 VP로 구매 가능" else "${format(offer.vp - it)} VP 부족" } ?: "", 11f, muted))
                c.block(button("도감에서 보기") { category = "스킨"; query = offer.name; weapon = "전체 무기"; tier = "전체 등급"; selectTab(2) })
                line.addView(c, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
            }
            if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            body.block(line)
        }
    }
    private fun image(url: String, height: Int) = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(height)); scaleType = ImageView.ScaleType.FIT_CENTER
        val safe = PublicCatalog.media(url)
        if (safe.isBlank()) setImageResource(R.drawable.ic_skin_placeholder)
        else load(safe) { placeholder(R.drawable.ic_skin_placeholder); error(R.drawable.ic_skin_placeholder) }
    }
    private fun updateTimer() {
        val remain = ((endAt - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
        timer?.text = if (summary == null || endAt == 0L) "갱신 시간 미확인" else if (remain == 0L) "갱신 시간 경과 · 다시 조회" else
            String.format(Locale.US, "갱신까지 %02d:%02d:%02d", remain / 3600, remain / 60 % 60, remain % 60)
    }
    private fun startLogin(switch: Boolean) {
        if (pending) return
        if (!accountPrefs.contains("read_account_details")) {
            AlertDialog.Builder(this).setTitle("계정 상세 정보 조회")
                .setMessage("로그인한 본인 계정의 보유 아이템, 장착 장비와 최근 전체·경쟁전 기록을 자동 조회할까요? 비공식 읽기 전용 기능이며 서버에서 거부할 수 있습니다. 토큰은 저장하지 않습니다.")
                .setNegativeButton("상점만 조회") { _, _ ->
                    accountPrefs.edit().putBoolean("read_account_details", false).apply(); startLogin(switch)
                }.setPositiveButton("동의 · 자동 조회") { _, _ ->
                    accountPrefs.edit().putBoolean("read_account_details", true).apply(); startLogin(switch)
                }.show()
            return
        }
        clearAccountData()
        pending = true; error = ""
        if (switch) { summary = null; endAt = 0L; loadedAt = 0L }
        render()
        if (switch) clearCookies { if (!isFinishing && !isDestroyed) launchLogin() } else launchLogin()
    }
    private fun launchLogin() {
        try { login.launch(Intent(this, LoginWebViewActivity::class.java)) }
        catch (_: Exception) { finishLogin("로그인 화면을 열 수 없습니다.") }
    }
    private fun clearCookies(done: () -> Unit) {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush(); done()
        }
    }
    private fun finishLogin(message: String) { pending = false; error = message; render() }
    private fun loadStore(tokens: RiotTokens) {
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { RiotStoreApi.fetchStoreSummary(tokens) }
                summary = result; loadedAt = System.currentTimeMillis()
                endAt = if (result.resetSeconds > 0) SystemClock.elapsedRealtime() + result.resetSeconds * 1000L else 0
                pending = false; error = ""; render()
                if (autoAccount) loadAccountDetails(tokens, result.account)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { finishLogin("계정·상점 조회 실패. 네트워크 또는 로그인 상태를 확인하세요. 이전 조회 데이터는 갱신되지 않았습니다.") }
        }
    }
    private fun clearAccountData() {
        accountJob?.cancel(); accountJob = null; accountData = null
        accountMetadata = AccountMetadata(); accountLoading = false; accountError = ""
    }
    private fun loadAccountDetails(tokens: RiotTokens, account: RiotAccount) {
        clearAccountData(); accountLoading = true
        if (tab == 4) render()
        accountJob = scope.launch {
            val job = coroutineContext[Job]!!
            try {
                val result = withContext(Dispatchers.IO) { RiotStoreApi.fetchAccountData(tokens, account) { job.isActive } }
                if (summary?.account?.puuid != account.puuid || !autoAccount) return@launch
                accountData = result
                if (tab == 4) render()
                val names = withContext(Dispatchers.IO) { PublicCatalog.accountMetadata() }
                if (summary?.account?.puuid == account.puuid && autoAccount) accountMetadata = names
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { accountError = "계정 상세 조회 실패 · 로그인 상태 또는 서버 지원 여부를 확인하세요." }
            finally {
                if (job.isActive) {
                    accountLoading = false
                    if (tab == 4) render()
                }
            }
        }
    }
    private fun format(n: Int?) = n?.let { String.format(Locale.US, "%,d", it) } ?: "—"
    private fun ensureCatalog(refresh: Boolean = false) {
        if (!refresh && catalogCategory == category) { fillResults(); return }
        if (!refresh && catalogJob?.isActive == true) return
        catalogJob?.cancel(); catalogError = ""; val requested = category
        showResultsMessage("도감 불러오는 중…")
        catalogJob = scope.launch {
            try {
                val data = withContext(Dispatchers.IO) { PublicCatalog.load(requested, refresh) }
                if (category != requested) return@launch
                catalog = data; catalogCategory = requested
                if (tab == 2 || tab == 3) render()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { catalogError = "도감 조회 실패 · 새로고침을 눌러 주세요."; showResultsMessage(catalogError) }
        }
    }
    private fun spinner(options: List<String>, selected: String, handler: (String) -> Unit): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
        setSelection(options.indexOf(selected).coerceAtLeast(0))
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                handler(options[position])
            }
        }
    }
    private fun catalogPage() {
        title(if (tab == 2) "스킨 · 아이템 도감" else "내 로컬 컬렉션")
        if (tab == 3) {
            caption("직접 저장한 컬렉션 · 실제 게임 인벤토리와 연동되지 않습니다.")
            val modes = row()
            listOf("관심", "보유 기록", "장비 구성").forEach { mode ->
                modes.addView(button(mode, mode == collectionMode) { collectionMode = mode; limit = 36; render(); ensureCatalog() },
                    LinearLayout.LayoutParams(0, -2, 1f))
            }; body.block(modes)
        }
        body.block(spinner(PublicCatalog.categories.keys.toList(), category) {
            if (it != category) { category = it; weapon = "전체 무기"; tier = "전체 등급"; limit = 36
                catalogJob?.cancel(); catalogJob = null; render(); ensureCatalog() }
        })
        val search = EditText(this).apply {
            setSingleLine(); hint = "이름 검색"; setTextColor(ink); setHintTextColor(muted); setText(query)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString().orEmpty(); limit = 36; fillResults()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        body.block(search)
        if (category == "스킨" && catalogCategory == category) {
            val weapons = listOf("전체 무기") + catalog.map { it.weapon }.filter { it.isNotBlank() }.distinct().sorted()
            val tiers = listOf("전체 등급") + catalog.map { it.tier }.filter { it.isNotBlank() }.distinct().sorted()
            body.block(spinner(weapons, weapon) { if (it != weapon) { weapon = it; limit = 36; fillResults() } })
            body.block(spinner(tiers, tier) { if (it != tier) { tier = it; limit = 36; fillResults() } })
        }
        body.block(button("도감 새로고침") { ensureCatalog(true) })
        results = column().also { body.addView(it) }
        fillResults()
    }
    private fun showResultsMessage(message: String) { results?.let { it.removeAllViews(); it.addView(label(message, 14f, muted)) } }
    private fun gearSlot(item: CatalogItem) = item.weapon.ifBlank { item.category }
    private fun fillResults() {
        val target = results ?: return
        if (catalogCategory != category) { showResultsMessage(catalogError.ifBlank { "도감 불러오는 중…" }); return }
        val key = profileKey
        val favorites = local.favorites(key)
        val owned = local.owned(key)
        val filtered = catalog.filter {
            (query.isBlank() || it.name.contains(query.trim(), ignoreCase = true)) &&
            (category != "스킨" || weapon == "전체 무기" || it.weapon == weapon) &&
            (category != "스킨" || tier == "전체 등급" || it.tier == tier) &&
            (tab != 3 || when (collectionMode) {
                "보유 기록" -> it.id in owned
                "장비 구성" -> local.loadout(key, gearSlot(it)) == it.id
                else -> it.id in favorites
            })
        }
        target.removeAllViews(); target.block(label(if (catalogError.isNotBlank()) catalogError else "${filtered.size}개 · ${keyLabel()}", 13f, muted))
        if (filtered.isEmpty()) target.block(label("조건에 맞는 항목이 없습니다.", 14f, muted))
        filtered.take(limit).chunked(2).forEach { pair ->
            val line = row().apply { gravity = Gravity.TOP }
            pair.forEachIndexed { i, item ->
                val border = runCatching { Color.parseColor("#" + item.tierColor.take(6)) }.getOrDefault(0)
                val cell = card(border)
                cell.addView(label(item.tier.ifBlank { item.weapon.ifBlank { item.category } }, 11f, muted))
                cell.addView(image(item.image, 80))
                cell.addView(label(item.name, 14f, ink, true))
                val actions = row()
                actions.addView(button("상세") { details(item) }, LinearLayout.LayoutParams(0, -2, 1f))
                actions.addView(button(if (item.id in favorites) "♥" else "♡") {
                    local.toggleFavorite(key, item.id); fillResults()
                }.apply { contentDescription = "관심 스킨 변경" }, LinearLayout.LayoutParams(dp(52), -2))
                cell.addView(actions)
                line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
            }
            if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            target.block(line)
        }
        if (filtered.size > limit) target.block(button("더 보기 · ${filtered.size - limit}개") { limit += 36; fillResults() })
    }
    private fun keyLabel() = summary?.account?.displayName ?: "게스트"
    private fun details(item: CatalogItem) {
        val key = profileKey
        val content = column().apply { setPadding(dp(16), dp(4), dp(16), dp(12)) }
        content.addView(image(item.image, 130))
        content.addView(label(item.tier.ifBlank { item.category }, 14f, muted))
        val favorite = button(if (item.id in local.favorites(key)) "관심 해제" else "관심 추가") {}
        favorite.setOnClickListener { local.toggleFavorite(key, item.id); favorite.text = if (item.id in local.favorites(key)) "관심 해제" else "관심 추가"; fillResults() }
        content.block(favorite)
        val owned = button(if (item.id in local.owned(key)) "보유 기록 삭제" else "보유 기록 추가") {}
        owned.setOnClickListener { local.toggleOwned(key, item.id); owned.text = if (item.id in local.owned(key)) "보유 기록 삭제" else "보유 기록 추가"; fillResults() }
        content.block(owned)
        val equip = button(if (local.loadout(key, gearSlot(item)) == item.id) "장비 구성에서 제거" else "내 장비 구성에 추가") {}
        equip.setOnClickListener {
            val current = local.loadout(key, gearSlot(item))
            local.equip(key, gearSlot(item), if (current == item.id) "" else item.id)
            equip.text = if (local.loadout(key, gearSlot(item)) == item.id) "장비 구성에서 제거" else "내 장비 구성에 추가"; fillResults()
        }
        content.block(equip); content.addView(label("보유·장비 정보는 로컬 기록이며 게임에 적용되지 않습니다.", 12f, muted))
        item.variants.forEach { variant ->
            val c = card(); c.addView(label(variant.name, 14f, ink, true))
            if (variant.image.isNotBlank()) c.addView(image(variant.image, 92))
            if (variant.video.isNotBlank()) c.block(button("미리보기 영상 열기") {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(variant.video))) }
                catch (_: Exception) { Toast.makeText(this, "동영상을 열 앱이 없습니다.", Toast.LENGTH_SHORT).show() }
            })
            content.block(c)
        }
        AlertDialog.Builder(this).setTitle(item.name).setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("닫기", null).show()
    }
    private fun accountPage() {
        title("계정 관리")
        val c = card(); c.addView(label(keyLabel(), 20f, ink, true))
        c.addView(label(summary?.let { "${it.account.region} · 현재 세션의 조회 결과" } ?: "게스트 · 로그인하지 않음", 13f, muted))
        c.block(button(if (summary == null) "라이엇 로그인" else "다른 계정으로 로그인", true) { startLogin(summary != null) }.apply { isEnabled = !pending })
        if (summary != null) c.block(button("로그아웃 · 로그인 쿠키 삭제") {
            clearAccountData(); pending = true; summary = null; loadedAt = 0; endAt = 0; error = ""; render()
            clearCookies { if (!isDestroyed) { pending = false; render() } }
        }.apply { isEnabled = !pending })
        body.block(c); status(); balance()
        caption("계정별 관심·보유·장비·전적 기록은 기기 내부에 분리 저장합니다. 비밀번호와 토큰은 별도로 저장하지 않습니다.")
        serverAccountCard()
        profileCard()
        vpCalculator()
        body.block(button("이 프로필의 로컬 기록 삭제") {
            val key = profileKey
            AlertDialog.Builder(this).setTitle("로컬 기록 삭제").setMessage("관심 스킨, 보유 기록, 장비 구성과 직접 기록한 전적을 삭제합니다. Riot 계정에는 영향이 없습니다.")
                .setNegativeButton("취소", null).setPositiveButton("삭제") { _, _ -> local.clear(key); render() }.show()
        })
        caption("비공식 팬 프로젝트 · Riot Games와 제휴하지 않습니다. 비공식 계정 조회는 서버 변경 또는 접근 거부로 실패할 수 있습니다. 게임 설정을 변경하지 않습니다.")
    }
    private fun serverAccountCard() {
        title("실제 계정 데이터")
        val c = card()
        c.addView(label(if (autoAccount) "로그인 후 자동 조회: 켜짐" else "로그인 후 자동 조회: 꺼짐", 15f, ink, true))
        c.block(button(if (autoAccount) "자동 조회 끄기" else "자동 조회 켜기", !autoAccount) {
            if (autoAccount) {
                accountPrefs.edit().putBoolean("read_account_details", false).apply()
                clearAccountData(); render()
            } else {
                AlertDialog.Builder(this).setTitle("계정 상세 자동 조회")
                    .setMessage("본인 계정의 보유 아이템, 장착 장비, 최근 전체·경쟁전 기록을 조회합니다. 서버의 비공식 읽기 전용 기능으로, 조회 실패 시 상점 기능은 유지됩니다.")
                    .setNegativeButton("취소", null).setPositiveButton("동의") { _, _ ->
                        accountPrefs.edit().putBoolean("read_account_details", true).apply()
                        startLogin(false)
                    }.show()
            }
        }.apply { isEnabled = !pending })
        if (summary != null && autoAccount) c.block(button("계정 데이터 다시 조회") { startLogin(false) }.apply { isEnabled = !pending && !accountLoading })
        if (accountLoading) c.addView(label("계정 데이터 또는 공개 아이템 정보 조회 중…", 13f, muted))
        if (accountError.isNotBlank()) c.addView(label(accountError, 13f, accent))
        val data = accountData
        if (data == null) {
            c.addView(label(if (summary == null) "로그인 후 확인할 수 있습니다." else "조회된 데이터가 없습니다.", 13f, muted))
            body.block(c); return
        }
        data.owned.forEach { (category, field) ->
            val ids = field.value
            if (ids == null) c.addView(label("$category · 조회 실패 (${field.error ?: "정보 없음"})", 13f, accent))
            else c.block(button("$category · 보유 항목 ID ${ids.size}개") { showOwned(category, ids) })
        }
        val gear = data.gear.value
        if (gear != null) {
            c.addView(label("계정 레벨: ${gear.level?.toString() ?: "—"}", 16f, gold, true))
            c.addView(label("카드: ${accountMetadata.name(gear.card)}", 13f))
            c.addView(label("칭호: ${accountMetadata.name(gear.title)}", 13f))
            c.block(button("현재 장착 장비 보기") { showGear(gear) })
        } else c.addView(label("장착 장비 · 조회 실패 (${data.gear.error ?: "정보 없음"})", 13f, accent))
        val ranked = data.ranked.value
        c.addView(label("최근 전적", 20f, ink, true))
        ranked?.firstOrNull { it.rr != null || it.tier != null }?.let {
            c.addView(label("최근 RR 확인 경기 · ${accountMetadata.tier(it.tier)} · ${it.rr?.toString() ?: "—"} RR", 15f, gold, true))
        }
        val filters = row()
        listOf("전체", "경쟁전").forEach { filter ->
            filters.addView(button(filter, matchFilter == filter) { matchFilter = filter; render() },
                LinearLayout.LayoutParams(0, -2, 1f))
        }
        c.block(filters)
        val selected = if (matchFilter == "경쟁전") data.ranked else data.allMatches
        val rows = selected.value
        if (rows == null) {
            c.addView(label("$matchFilter 전적 조회 실패 (${selected.error ?: "정보 없음"})", 13f, accent))
        } else {
            c.addView(label("최근 $matchFilter ${rows.size}경기", 14f, muted, true))
            val completed = rows.filter { it.result == "승리" || it.result == "패배" }
            if (completed.isNotEmpty()) {
                val wins = completed.count { it.result == "승리" }
                c.addView(label("승패 확인 ${completed.size}경기 · ${wins}승 ${completed.size-wins}패 · 승률 " +
                    String.format(Locale.US, "%.1f%%", wins * 100.0 / completed.size), 14f))
            }
            val kdRows = rows.filter { it.kills != null && it.deaths != null }
            val ds = kdRows.sumOf { it.deaths ?: 0 }
            if (ds > 0) c.addView(label("상세 확인 ${kdRows.size}경기 · K/D " +
                String.format(Locale.US, "%.2f", kdRows.sumOf { it.kills ?: 0 }.toDouble() / ds), 14f))
            rows.forEach { match ->
                val statusColor = when (match.result) {
                    "승리" -> Color.rgb(110, 215, 175)
                    "패배" -> accent
                    "무승부" -> gold
                    else -> muted
                }
                val line = card(statusColor)
                val map = accountMetadata.maps[match.mapId.lowercase()] ?: "맵 미확인"
                val agent = accountMetadata.agents[match.agent.lowercase()] ?: "요원 미확인"
                val score = if (match.ownRounds != null && match.opponentRounds != null)
                    "${match.ownRounds} : ${match.opponentRounds}" else "—"
                val top = row()
                top.addView(label("${queueName(match.queue)} · $map", 15f, ink, true),
                    LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(label(match.result ?: "결과 미확인", 14f, statusColor, true))
                line.addView(top)
                line.addView(label(score, 25f, statusColor, true))
                line.addView(label("$agent · K / D / A   ${match.kills ?: "—"} / ${match.deaths ?: "—"} / ${match.assists ?: "—"}", 14f))
                if (match.queue.equals("competitive", true)) {
                    val rr = match.delta?.let { if (it >= 0) "+$it" else it.toString() } ?: "—"
                    line.addView(label("${accountMetadata.tier(match.tier)} · $rr RR · 종료 시 ${match.rr ?: "—"} RR", 13f, gold))
                }
                line.addView(label(match.start?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "시간 미확인", 12f, muted))
                match.detailError?.let { line.addView(label("상세 조회 실패: $it", 12f, accent)) }
                c.block(line)
            }
            if (rows.isEmpty()) c.addView(label("최근 경기 기록 없음", 13f, muted))
        }
        data.detailNote?.let { c.addView(label(it, 13f, accent)) }
        c.addView(label("스코어는 내 팀 : 상대 팀 순서입니다. 팀 스코어가 없는 모드는 — 표시합니다. 승률은 승패 확인 경기만 계산합니다.", 12f, muted))
        c.addView(label("조회 결과는 이번 로그인 세션의 스냅샷입니다. 로컬 기록과 분리되며 실제 장착을 변경하지 않습니다.", 12f, muted))
        body.block(c)
    }
    private fun queueName(queue: String): String = when (queue.lowercase()) {
        "competitive" -> "경쟁전"
        "unrated" -> "일반전"
        "swiftplay" -> "신속플레이"
        "spikerush" -> "스파이크 돌격"
        "deathmatch" -> "데스매치"
        "hurm", "teamdeathmatch" -> "팀 데스매치"
        "escalation", "ggteam" -> "격화"
        "premier" -> "프리미어"
        "" -> "기타 모드"
        else -> queue
    }
    private fun showOwned(category: String, ids: Set<String>) {
        val root = column().apply { setPadding(dp(12), dp(4), dp(12), dp(8)) }
        val list = ListView(this)
        val search = input("이름 검색")
        val entries = ids.map { id -> accountMetadata.item(id) }.sortedBy { it.name }
        val adapter = object : ArrayAdapter<SkinInfo>(this, android.R.layout.simple_list_item_1, entries.toMutableList()) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val info = getItem(position) ?: return View(this@MainActivity)
                return row().apply {
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    addView(image(info.iconUrl, 55), LinearLayout.LayoutParams(dp(90), dp(55)))
                    addView(label(info.name, 14f), LinearLayout.LayoutParams(0, -2, 1f))
                }
            }
        }
        list.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.clear(); adapter.addAll(entries.filter { it.name.contains(s.toString(), true) }); adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        root.addView(search)
        root.addView(label("스킨 레벨과 크로마는 각각의 보유 ID 단위로 표시합니다.", 12f, muted))
        root.addView(list, LinearLayout.LayoutParams(-1, dp(340)))
        AlertDialog.Builder(this).setTitle("$category · ${ids.size}개").setView(root).setPositiveButton("닫기", null).show()
    }
    private fun showGear(gear: EquippedGear) {
        val root = column().apply { setPadding(dp(12), dp(4), dp(12), dp(8)) }
        fun itemRow(title: String, id: String, description: String = "") {
            val cell = card()
            val info = accountMetadata.item(id)
            cell.addView(label(title, 14f, muted))
            if (info.iconUrl.isNotBlank()) cell.addView(image(info.iconUrl, 78))
            cell.addView(label(if (id.isBlank()) "—" else info.name, 15f, ink, true))
            if (description.isNotBlank()) cell.addView(label(description, 12f, muted))
            root.block(cell)
        }
        gear.guns.forEach { gun ->
            itemRow(accountMetadata.weapons[gun.weaponId.lowercase()] ?: "무기",
                gun.skinId.ifBlank { gun.levelId }, "크로마: ${accountMetadata.name(gun.chromaId)} · 장식: ${accountMetadata.name(gun.buddyId)}")
        }
        gear.sprays.forEachIndexed { i, id -> itemRow("스프레이 ${i+1}", id) }
        itemRow("플레이어 카드", gear.card); itemRow("칭호", gear.title)
        AlertDialog.Builder(this).setTitle("현재 장착 장비").setView(ScrollView(this).apply { addView(root) })
            .setPositiveButton("닫기", null).show()
    }
    private fun input(hint: String, value: String = "", number: Boolean = false) = EditText(this).apply {
        this.hint = hint; setText(value); setSingleLine(); setTextColor(ink); setHintTextColor(muted)
        if (number) inputType = InputType.TYPE_CLASS_NUMBER
    }
    private fun profileCard() {
        val key = profileKey; val profile = local.profile(key); val matches = local.matches(key)
        title("내 플레이 기록")
        caption("직접 입력 · Riot 서버에서 가져온 전적이 아닙니다.")
        val c = card()
        c.addView(label("티어: ${profile.optString("rank", "미입력")} · RR: ${profile.optString("rr", "—")} · 레벨: ${profile.optString("level", "—")}", 15f, ink, true))
        c.block(button("티어 · RR · 레벨 입력") {
            val form = column().apply { setPadding(dp(18), dp(3), dp(18), dp(6)) }
            val rank = input("티어", profile.optString("rank"))
            val rr = input("RR", profile.optString("rr"), true)
            val level = input("계정 레벨", profile.optString("level"), true)
            form.addView(rank); form.addView(rr); form.addView(level)
            AlertDialog.Builder(this).setTitle("직접 입력").setView(form).setNegativeButton("취소", null)
                .setPositiveButton("저장") { _, _ ->
                    local.saveProfile(key, rank.text.toString().trim().take(40), rr.text.toString().take(7), level.text.toString().take(7)); render()
                }.show()
        })
        val wins = matches.count { it.optBoolean("win") }
        val kills = matches.sumOf { it.optInt("k") }; val deaths = matches.sumOf { it.optInt("d") }
        c.addView(label("${matches.size}경기 · ${wins}승 ${matches.size - wins}패", 15f))
        c.addView(label("승률 ${if (matches.isEmpty()) "—" else String.format(Locale.US, "%.1f%%", DashboardRules.winRate(wins, matches.size)!!)}   K/D ${if (deaths == 0) "—" else String.format(Locale.US, "%.2f", DashboardRules.kd(kills, deaths)!!)}", 18f, gold, true))
        c.block(button("경기 기록 추가") { addMatch(key) })
        matches.take(10).forEachIndexed { i, m ->
            val line = row()
            line.addView(label("${if (m.optBoolean("win")) "승" else "패"} · ${m.optInt("k")}/${m.optInt("d")}/${m.optInt("a")} · ${DateFormat.getDateInstance().format(Date(m.optLong("time")))}",
                13f, if (m.optBoolean("win")) Color.rgb(117, 220, 179) else muted), LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(button("삭제") { local.removeMatch(key, i); render() }); c.addView(line)
        }
        if (matches.size > 10) c.addView(label("최근 10경기 표시 · 최대 200경기 저장", 12f, muted))
        body.block(c)
    }
    private fun addMatch(key: String) {
        val form = column().apply { setPadding(dp(18), dp(3), dp(18), dp(6)) }
        val won = CheckBox(this).apply { text = "승리 (해제 = 패배)"; setTextColor(ink) }
        val kills = input("킬", number = true); val deaths = input("데스", number = true); val assists = input("어시스트", number = true)
        form.addView(won); form.addView(kills); form.addView(deaths); form.addView(assists)
        val dialog = AlertDialog.Builder(this).setTitle("경기 기록").setView(form).setNegativeButton("취소", null)
            .setPositiveButton("저장", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val numbers = listOf(kills, deaths, assists).map { it.text.toString().toIntOrNull() }
            if (numbers.any { it == null || it !in 0..999 }) {
                Toast.makeText(this, "킬·데스·어시스트를 0~999로 입력하세요.", Toast.LENGTH_SHORT).show()
            } else { local.addMatch(key, won.isChecked, numbers[0]!!, numbers[1]!!, numbers[2]!!); dialog.dismiss(); render() }
        } }; dialog.show()
    }
    private fun vpCalculator() {
        title("VP 예산 계산")
        val c = card()
        val balance = input("보유 VP", summary?.vp?.toString().orEmpty(), true)
        val target = input("목표 VP", number = true)
        val output = label("보유 VP와 목표 비용을 입력하세요.", 15f, gold)
        c.addView(balance); c.addView(target)
        c.block(button("필요 VP 계산") {
            val b = balance.text.toString().toLongOrNull(); val t = target.text.toString().toLongOrNull()
            output.text = if (b == null || t == null || b < 0 || t < 0) "0 이상의 유효한 수치를 입력하세요."
                else DashboardRules.vpBudget(b, t).let { "부족 VP: ${it.first} · 구매 후 남는 VP: ${it.second}" }
        }); c.addView(output)
        c.addView(label("충전 상품 가격은 반영하지 않는 단순 예산 계산입니다.", 12f, muted)); body.block(c)
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
