package com.example.valstore

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

enum class DashboardTab(val label: String) { STORE("상점"), OWNED("보유"), LOADOUT("장착"), MATCHES("전적"), CATALOG("도감"), SETTINGS("설정"), HISTORY("달력") }
data class DisplayItem(val name: String, val image: String = "", val subtitle: String = "")
data class ShopSnapshot(val time: Long, val items: List<String>, val offers: List<DailyOffer> = emptyList())
data class ResultPanel(val title: String, val items: List<DisplayItem> = emptyList(), val busy: Boolean = false, val error: String? = null)

class DashboardModel(app: Application) : AndroidViewModel(app) {
    var tab by mutableStateOf(DashboardTab.STORE)
        private set
    var session by mutableStateOf<RiotSession?>(null)
        private set
    var loginBusy by mutableStateOf(false)
        private set
    var loginError by mutableStateOf<String?>(null)
        private set
    var store by mutableStateOf<StoreSummary?>(null)
        private set
    var resetAt by mutableLongStateOf(0)
        private set
    var owned by mutableStateOf<List<OwnedSkin>?>(null)
        private set
    var loadout by mutableStateOf<LoadoutInfo?>(null)
        private set
    var competitive by mutableStateOf(false)
        private set
    private val matches = mutableStateMapOf<Boolean, MatchHistory>()
    val history: MatchHistory? get() = matches[competitive]
    val loading = mutableStateMapOf<String, Boolean>()
    val errors = mutableStateMapOf<String, String>()
    var catalogCategory by mutableStateOf("스킨")
        private set
    var catalog by mutableStateOf<List<CatalogItem>?>(null)
        private set
    var favorites by mutableStateOf<Set<String>>(emptySet())
        private set
    var panel by mutableStateOf<ResultPanel?>(null)
        private set
    var shopHistory by mutableStateOf<List<ShopSnapshot>?>(null)
        private set
    var preferences by mutableStateOf<PreferenceReport?>(null)
        private set
    private val jobs = mutableMapOf<String, Job>()
    private var panelJob: Job? = null
    private var generation = 0
    private val context = app.applicationContext
    init { restoreFavorites() }

    fun key(tab: DashboardTab = this.tab): String = if (tab == DashboardTab.MATCHES) "matches:$competitive" else tab.name
    fun select(tab: DashboardTab) { this.tab = tab; load() }
    fun selectCompetitive(value: Boolean) { competitive = value; load() }
    fun selectCatalogCategory(category: String) {
        if (category == catalogCategory) return
        jobs.remove(DashboardTab.CATALOG.name)?.cancel()
        loading.remove(DashboardTab.CATALOG.name)
        catalogCategory = category
        catalog = null
        load()
    }
    fun authenticate(url: String) {
        val tokens = RiotStoreApi.parseRedirectUrl(url)
        if (tokens == null) { loginError = "로그인 응답을 확인할 수 없습니다."; return }
        if (loginBusy) return
        loginBusy = true; loginError = null
        viewModelScope.launch {
            try {
                val active = withContext(Dispatchers.IO) { RiotStoreApi.createSession(tokens) }
                clearAccount()
                session = active
                restoreFavorites()
                load()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { loginError = e.message ?: "로그인 실패" }
            finally { loginBusy = false }
        }
    }
    fun loginCancelled() { loginError = null }
    fun logout(done: () -> Unit = {}) {
        if (loginBusy) return
        clearAccount()
        session = null; loginError = null
        restoreFavorites()
        loginBusy = true
        android.webkit.CookieManager.getInstance().removeAllCookies {
            android.webkit.CookieManager.getInstance().flush()
            loginBusy = false; done()
        }
    }
    private fun clearAccount() {
        generation++
        jobs.values.forEach { it.cancel() }; jobs.clear()
        panelJob?.cancel(); panel = null; shopHistory = null
        loading.clear(); errors.clear()
        preferences = null; store = null; resetAt = 0; owned = null; loadout = null; matches.clear(); competitive = false
        // Catalog is public; reload if its request was cancelled.
    }
    fun load(force: Boolean = false, selected: DashboardTab = tab) {
        val active = session
        if (selected != DashboardTab.CATALOG && active == null) return
        if (selected == DashboardTab.HISTORY) { readHistory(); return }
        val key = key(selected)
        if (loading[key] == true) return
        val cat = catalogCategory
        val comp = competitive
        if (!force && when (selected) {
                DashboardTab.STORE -> store != null
                DashboardTab.OWNED -> owned != null
                DashboardTab.LOADOUT -> loadout != null
                DashboardTab.MATCHES -> matches[comp] != null
                DashboardTab.CATALOG -> catalog != null
                DashboardTab.SETTINGS -> preferences != null
                DashboardTab.HISTORY -> shopHistory != null
            }) return
        errors.remove(key); loading[key] = true
        val gen = generation
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                when (selected) {
                    DashboardTab.STORE -> {
                        val value = withContext(Dispatchers.IO) { RiotStoreApi.fetchStore(requireNotNull(active)) }
                        if (gen == generation) {
                            store = value
                            resetAt = SystemClock.elapsedRealtime() + value.resetSeconds.coerceAtLeast(0) * 1000L
                            runCatching { saveHistory(value) }
                        }
                    }
                    DashboardTab.OWNED -> {
                        val value = withContext(Dispatchers.IO) { RiotStoreApi.fetchOwnedSkins(requireNotNull(active)) }
                        if (gen == generation) owned = value
                    }
                    DashboardTab.LOADOUT -> {
                        val value = withContext(Dispatchers.IO) { RiotStoreApi.fetchLoadout(requireNotNull(active)) }
                        if (gen == generation) loadout = value
                    }
                    DashboardTab.MATCHES -> {
                        val value = withContext(Dispatchers.IO) { RiotStoreApi.fetchMatchHistory(requireNotNull(active), comp) }
                        if (gen == generation) matches[comp] = value
                    }
                    DashboardTab.HISTORY -> readHistory()
                    DashboardTab.SETTINGS -> {
                        val value = withContext(Dispatchers.IO) { GamePreferences.fetch(requireNotNull(active)) }
                        if (gen == generation) preferences = value
                    }
                    DashboardTab.CATALOG -> {
                        val value = withContext(Dispatchers.IO) { PublicCatalog.load(cat, force) }
                        if (gen == generation && cat == catalogCategory) catalog = value
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (gen == generation && jobs[key] == self) errors[key] = e.message ?: "조회 실패" }
            finally { if (jobs[key] == self) { jobs.remove(key); loading.remove(key) } }
        }
        jobs[key] = job; job.start()
    }

    private fun accountKey(): String = session?.account?.puuid?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
    } ?: "guest"
    private fun shopPrefs() = context.getSharedPreferences("shop_" + accountKey(), Context.MODE_PRIVATE)
    private fun favoritePrefs() = context.getSharedPreferences("catalog_" + accountKey(), Context.MODE_PRIVATE)
    private fun restoreFavorites() { favorites = favoritePrefs().getStringSet("favorites", emptySet()).orEmpty().toSet() }
    fun favorite(id: String) {
        favorites = if (id in favorites) favorites - id else favorites + id
        favoritePrefs().edit().putStringSet("favorites", favorites).apply()
    }
    fun clearHistory() { shopPrefs().edit().clear().apply(); shopHistory = emptyList() }
    private fun saveHistory(summary: StoreSummary) {
        if (summary.offers.isEmpty()) return
        val old = runCatching { JSONArray(shopPrefs().getString("snapshots", "[]")) }.getOrDefault(JSONArray())
        val signature = summary.offers.map { it.itemId }.sorted().joinToString(",") +
            ":" + ((System.currentTimeMillis() / 1000 + summary.resetSeconds + 300) / 600)
        val last = old.optJSONObject(0)
        val now = System.currentTimeMillis()
        if (last != null && last.optString("signature") == signature &&
            shopDate(last.optLong("time")) == shopDate(now)) { readHistory(); return }
        val current = JSONObject().put("signature", signature).put("time", now)
            .put("items", JSONArray(summary.offers.map { "${it.name} · ${it.vp} VP" }))
            .put("offers", JSONArray(summary.offers.map { JSONObject().put("id", it.itemId).put("name", it.name).put("vp", it.vp).put("image", it.iconUrl) }))
        val result = JSONArray().put(current)
        for (i in 0 until minOf(old.length(), 364)) result.put(old.get(i))
        shopPrefs().edit().putString("snapshots", result.toString()).apply()
        readHistory()
    }
    fun showHistory() { select(DashboardTab.HISTORY) }
    fun recordToday() { load(true, DashboardTab.STORE) }
    private fun readHistory() {
        val data = runCatching { JSONArray(shopPrefs().getString("snapshots", "[]")) }.getOrDefault(JSONArray())
        shopHistory = (0 until data.length()).mapNotNull { data.optJSONObject(it) }.map { entry ->
            val items = entry.optJSONArray("items") ?: JSONArray()
            val offers = entry.optJSONArray("offers") ?: JSONArray()
            ShopSnapshot(entry.optLong("time"), (0 until items.length()).map { items.optString(it) },
                (0 until offers.length()).mapNotNull { offers.optJSONObject(it) }.map {
                    DailyOffer(it.optString("id"), it.optString("name"), it.optInt("vp"), it.optString("image"))
                })
        }
    }
    fun closePanel() { panelJob?.cancel(); panel = null }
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
    private fun openPanel(title: String, block: () -> List<DisplayItem>) {
        panelJob?.cancel()
        panel = ResultPanel(title, busy = true)
        val gen = generation
        panelJob = viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) { block() }
                if (gen == generation) panel = ResultPanel(title, items)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (gen == generation) panel = ResultPanel(title, error = e.message ?: "조회 실패") }
        }
    }
    fun showExtras(section: ExtraSection) {
        if (!section.included || section.offers.isEmpty()) { panel = ResultPanel(section.title); return }
        openPanel(section.title) {
            val catalogs = section.offers.map { it.category }.distinct().associateWith { runCatching { metadata(it) }.getOrDefault(emptyMap()) }
            section.offers.map { offer ->
                val item = catalogs[offer.category]?.get(offer.id.lowercase())
                DisplayItem(item?.name ?: offer.id, item?.image.orEmpty(), offer.cost + (offer.discount?.let { " · 할인 $it%" } ?: ""))
            }
        }
    }
    fun showCosmetics(cat: OwnedCategory) {
        val active = session ?: return
        openPanel("보유 ${cat.label}") {
            val ids = RiotStoreApi.fetchOwnedCosmetics(active, cat)
            val lookup = runCatching { metadata(cat.catalog) }.getOrDefault(emptyMap())
            ids.map { id -> lookup[id.lowercase()]?.let { DisplayItem(it.name, it.image) } ?: DisplayItem(id) }.distinct().sortedBy { it.name }
        }
    }
}



internal fun shopDate(time: Long): java.time.LocalDate = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.of("Asia/Seoul")).toLocalDate()
