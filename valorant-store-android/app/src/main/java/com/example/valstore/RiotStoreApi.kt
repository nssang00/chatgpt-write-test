package com.example.valstore

import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.text.Collator
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Riot API 호출 중 발생한, 화면에 그대로 보여 줄 수 있는 오류. */
class RiotApiException(message: String, val authRejected: Boolean = false) : IOException(message)

data class RiotTokens(
    val accessToken: String,
    val idToken: String?
)

data class RiotAccount(
    val puuid: String,
    val region: String,
    val shard: String,
    val gameName: String,
    val tagLine: String
) {
    val displayName: String
        get() = if (gameName.isNotBlank() && tagLine.isNotBlank()) "$gameName#$tagLine" else "내 계정"
}

data class SkinInfo(
    val name: String,
    val iconUrl: String
)

data class DailyOffer(
    val itemId: String,
    val name: String,
    val vp: Int,
    val iconUrl: String = ""
)

data class WalletBalance(
    val vp: Int?,
    val rp: Int?
)

data class StoreSummary(
    val account: RiotAccount,
    val vp: Int?,
    val rp: Int?,
    val resetSeconds: Long,
    val offers: List<DailyOffer>,
    val walletError: String? = null,
    val extras: List<ExtraSection> = emptyList()
)

/** 로그인 직후 한 번 만들어 여러 탭(상점·보유 스킨·장착 장비·전적 정보)이 재사용하는 세션. */
data class RiotSession(
    val account: RiotAccount,
    val accessToken: String,
    val entitlementsToken: String,
    val clientVersion: String
)

data class OwnedSkin(
    val itemId: String,
    val weaponName: String,
    val name: String,
    val iconUrl: String
)

data class LoadoutSlot(
    val weaponName: String,
    val skinName: String,
    val chromaName: String,
    val iconUrl: String,
    val hasCharm: Boolean
)

data class LoadoutInfo(
    val playerCardName: String,
    val playerCardImageUrl: String,
    val accountLevel: Int?,
    val slots: List<LoadoutSlot>
)

enum class MatchResult { WIN, LOSS, DRAW, UNKNOWN }

/** 전적 목록의 한 경기. */
data class MatchRecord(
    val matchId: String,
    val startTimeMillis: Long,
    val modeLabel: String,
    val mapName: String,
    val agentName: String,
    val agentIconUrl: String,
    val kills: Int?,
    val deaths: Int?,
    val assists: Int?,
    val acs: Int?,
    val result: MatchResult,
    val scoreLabel: String,
    val isCompetitive: Boolean,
    val hasDetail: Boolean,
    val tierName: String? = null,
    val tierIconUrl: String? = null,
    val rrAfter: Int? = null,
    val rrEarned: Int? = null,
    val movementLabel: String? = null,
    val adr: Int? = null,
    val headshotPercent: Int? = null,
    val headHits: Long? = null, val bodyHits: Long? = null, val legHits: Long? = null
)

/** 전적 정보 탭 결과: 경기 목록 + 경쟁전 필터일 때의 현재 티어/RR 요약. */
data class MatchHistory(
    val matches: List<MatchRecord>,
    val competitiveOnly: Boolean,
    val currentTierName: String? = null,
    val currentTierIconUrl: String? = null,
    val currentRr: Int? = null
)

private data class AgentInfo(
    val name: String,
    val iconUrl: String
)

private data class MatchHistoryEntry(
    val matchId: String,
    val gameStartTime: Long,
    val queueId: String
)

private data class CompetitiveUpdate(
    val matchId: String,
    val mapId: String,
    val matchStartTime: Long,
    val tierBefore: Int,
    val tierAfter: Int,
    val rrAfter: Int,
    val rrEarned: Int,
    val movementRaw: String
)

private data class SkinCatalogEntry(
    val skinId: String,
    val weaponId: String,
    val weaponName: String,
    val skinName: String,
    val iconUrl: String
)

private data class ChromaCatalogEntry(
    val skinId: String,
    val name: String,
    val iconUrl: String
)

private class WeaponCatalog(
    val byLevelId: Map<String, SkinCatalogEntry>,
    val bySkinId: Map<String, SkinCatalogEntry>,
    val byChromaId: Map<String, ChromaCatalogEntry>,
    val weaponNames: Map<String, String>
)

private data class TierInfo(
    val name: String,
    val iconUrl: String
)

/**
 * 발로란트 일일 상점 조회에 필요한 Riot 내부 엔드포인트를 감싼다.
 *
 * 모든 함수는 동기(blocking)이며, 호출하는 쪽에서 Dispatchers.IO 위에서 실행해야 한다.
 */
object RiotStoreApi {

    const val LOGIN_URL =
        "https://auth.riotgames.com/authorize?client_id=play-valorant-web-prod&nonce=1&redirect_uri=https%3A%2F%2Fplayvalorant.com%2Fopt_in&response_type=token%20id_token&scope=account%20openid"

    const val VP_UUID = "85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741"
    const val RP_UUID = "e59aa87c-4cbf-517a-5983-6e81511be9b7"

    /** entitlement 타입 UUID: 보유 스킨(스킨 레벨) 목록. */
    const val SKIN_TYPE_UUID = "e7c63390-eda7-46e0-bb7a-a6abdacd2433"

    /** 전적 정보 탭이 한 번에 불러오는 최근 경기 수(match-history endIndex). */
    private const val MATCH_HISTORY_PAGE_SIZE = 12

    /** 공백 없이 직렬화한 PC 플랫폼 JSON. 이 값 자체가 서버 검증 대상이라 형식을 바꾸면 안 된다. */
    private const val CLIENT_PLATFORM_JSON =
        "{\"platformType\":\"PC\",\"platformOS\":\"Windows\",\"platformOSVersion\":\"10.0.19045.1.256.64bit\",\"platformChipset\":\"Unknown\"}"

    /** X-Riot-ClientPlatform 헤더 값: CLIENT_PLATFORM_JSON을 줄바꿈 없는 Base64로 인코딩한 문자열. */
    val CLIENT_PLATFORM_BASE64: String =
        Base64.getEncoder().encodeToString(CLIENT_PLATFORM_JSON.toByteArray(Charsets.UTF_8))

    /** OkHttp 기본 User-Agent 대신 데스크톱 브라우저 User-Agent를 사용한다. */
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private const val JSON = "application/json"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** match-details 여러 경기를 동시에 불러올 때 쓰는 고정 스레드 풀(OkHttp 호스트당 동시 요청 5에 맞춤). */
    private val detailExecutor: ExecutorService by lazy {
        Executors.newFixedThreadPool(5) { runnable ->
            Thread(runnable, "val-match-detail").apply { isDaemon = true }
        }
    }

    @Volatile
    private var skinCatalogCache: Map<String, SkinInfo>? = null

    @Volatile
    private var weaponCatalogCache: WeaponCatalog? = null

    @Volatile
    private var mapCatalogCache: Map<String, String>? = null

    @Volatile
    private var tierCatalogCache: Map<Int, TierInfo>? = null

    @Volatile
    private var playerCardCache: Map<String, Pair<String, String>> = emptyMap()

    @Volatile
    private var agentCatalogCache: Map<String, AgentInfo>? = null

    // ------------------------------------------------------------------
    // 로그인 리다이렉트 파싱 / JWT
    // ------------------------------------------------------------------

    /** 리다이렉트 URL에 access_token이 포함되어 있는지 확인한다. */
    fun isRedirectUrl(url: String): Boolean = runCatching {
        val uri = java.net.URI(url)
        uri.scheme.equals("https", true) && uri.host.equals("playvalorant.com", true) &&
            uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
            uri.path.trimEnd('/') == "/opt_in" && parseRedirectUrl(url) != null
    }.getOrDefault(false)

    /**
     * 로그인 후 돌아온 주소(…/opt_in/#access_token=...&id_token=...)에서 토큰을 꺼낸다.
     * 토큰은 fragment(# 뒤)에 오지만, query(? 뒤)에 오는 경우도 함께 처리한다.
     */
    fun parseRedirectUrl(url: String): RiotTokens? {
        val fragment = url.substringAfter('#', "")
        val query = url.substringAfter('?', "").substringBefore('#')
        val payload = fragment.ifBlank { query }
        if (payload.isBlank()) return null

        val params = HashMap<String, String>()
        for (part in payload.split('&')) {
            val index = part.indexOf('=')
            if (index <= 0) continue
            val key = part.substring(0, index)
            val rawValue = part.substring(index + 1)
            params[key] = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrDefault(rawValue)
        }

        val accessToken = params["access_token"]?.takeIf { it.isNotBlank() } ?: return null
        val idToken = params["id_token"]?.takeIf { it.isNotBlank() }
        return RiotTokens(accessToken, idToken)
    }

    /** JWT의 Payload(두 번째 조각)를 Base64URL 디코딩해 JSONObject로 돌려준다. */
    fun decodeJwtPayload(token: String): JSONObject {
        val part = token.split('.').getOrNull(1)
            ?: throw RiotApiException("토큰이 JWT 형식이 아닙니다.")
        return try {
            val bytes = Base64.getUrlDecoder().decode(part)
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw RiotApiException("토큰을 해석하지 못했습니다: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Riot 지역 코드(dat.r)를 상점 서버 shard로 바꾼다. */
    fun shardForRegion(region: String): String = when (region.uppercase()) {
        "KR" -> "kr"
        "EU", "TR", "RU", "CIS" -> "eu"
        "NA", "LATAM", "BR" -> "na"
        else -> "ap"
    }

    // ------------------------------------------------------------------
    // Riot API 단계별 호출
    // ------------------------------------------------------------------

    /** GET https://valorant-api.com/v1/version → data.riotClientVersion */
    fun fetchClientVersion(): String {
        val request = Request.Builder()
            .url("https://valorant-api.com/v1/version")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "클라이언트 버전 조회")
        val version = json.optJSONObject("data")?.optString("riotClientVersion").orEmpty()
        if (version.isBlank()) {
            throw RiotApiException("클라이언트 버전 응답에 riotClientVersion이 없습니다.")
        }
        return version
    }

    /**
     * POST https://entitlements.auth.riotgames.com/api/token/v1
     * Authorization: Bearer {accessToken}, Content-Type: application/json, body "{}"
     */
    fun fetchEntitlements(accessToken: String): String {
        val request = Request.Builder()
            .url("https://entitlements.auth.riotgames.com/api/token/v1")
            .post(emptyJsonBody())
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Type", JSON)
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "Entitlements 토큰 발급")
        val token = json.optString("entitlements_token")
        if (token.isBlank()) {
            throw RiotApiException("응답에 entitlements_token이 없습니다.")
        }
        return token
    }

    /**
     * POST https://pd.{shard}.a.pvp.net/store/v3/storefront/{puuid}
     * body "{}" + Authorization / X-Riot-Entitlements-JWT / X-Riot-ClientPlatform / X-Riot-ClientVersion
     */
    fun fetchStorefront(
        shard: String,
        puuid: String,
        accessToken: String,
        entitlementsToken: String,
        clientVersion: String
    ): JSONObject {
        val request = Request.Builder()
            .url("https://pd.$shard.a.pvp.net/store/v3/storefront/$puuid")
            .headers(riotHeaders(accessToken, entitlementsToken, clientVersion))
            .post(emptyJsonBody())
            .build()
        return execute(request, "상점 조회")
    }

    /**
     * GET https://pd.{shard}.a.pvp.net/store/v1/wallet/{puuid}
     * 상점과 동일한 헤더를 사용한다.
     */
    fun fetchWallet(
        shard: String,
        puuid: String,
        accessToken: String,
        entitlementsToken: String,
        clientVersion: String
    ): WalletBalance {
        val request = Request.Builder()
            .url("https://pd.$shard.a.pvp.net/store/v1/wallet/$puuid")
            .headers(riotHeaders(accessToken, entitlementsToken, clientVersion))
            .get()
            .build()
        val json = execute(request, "지갑 조회")
        val balances = json.optJSONObject("Balances") ?: JSONObject()
        val vp = if (balances.has(VP_UUID)) balances.optInt(VP_UUID, 0) else null
        val rp = if (balances.has(RP_UUID)) balances.optInt(RP_UUID, 0) else null
        return WalletBalance(vp = vp, rp = rp)
    }

    /** GET https://valorant-api.com/v1/weapons/skinlevels?language=ko-KR → UUID별 한국어 이름/아이콘 */
    fun fetchSkinCatalog(): Map<String, SkinInfo> {
        skinCatalogCache?.let { return it }

        val request = Request.Builder()
            .url("https://valorant-api.com/v1/weapons/skinlevels?language=ko-KR")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "스킨 목록 조회")
        val data = json.optJSONArray("data") ?: return emptyMap()

        val catalog = HashMap<String, SkinInfo>(data.length())
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val uuid = item.optString("uuid").lowercase()
            if (uuid.isBlank()) continue
            catalog[uuid] = SkinInfo(
                name = item.optString("displayName").ifBlank { uuid.take(8) },
                iconUrl = cleanIconUrl(item.optString("displayIcon"))
            )
        }
        skinCatalogCache = catalog
        return catalog
    }

    // ------------------------------------------------------------------
    // 전체 흐름
    // ------------------------------------------------------------------

    /**
     * 로그인 토큰만 가지고 클라이언트 버전 → entitlements → 상점 → 지갑 → 스킨 카탈로그 순서로
     * 오늘의 상점을 조회한다.
     *
     * 지갑/스킨 카탈로그 실패는 치명적이지 않으므로 상점 결과는 그대로 보여 주고 오류만 함께 돌려준다.
     */
    /**
     * 로그인 토큰으로 세션을 만든다: 토큰 해석 → 클라이언트 버전 조회 → Entitlements 토큰 발급.
     * 이후 모든 탭(상점·보유 스킨·장착 장비·경쟁전 전적)이 이 세션을 재사용한다.
     */
    fun createSession(tokens: RiotTokens): RiotSession {
        val account = decodeAccount(tokens)
        val clientVersion = fetchClientVersion()
        val entitlementsToken = fetchEntitlements(tokens.accessToken)
        return RiotSession(
            account = account,
            accessToken = tokens.accessToken,
            entitlementsToken = entitlementsToken,
            clientVersion = clientVersion
        )
    }

    private fun decodeAccount(tokens: RiotTokens): RiotAccount {
        val accessClaims = decodeJwtPayload(tokens.accessToken)
        val puuid = accessClaims.optString("sub").takeIf { it.isNotBlank() }
            ?: throw RiotApiException("토큰에서 PUUID(sub)를 찾지 못했습니다.")

        val region = accessClaims.optJSONObject("dat")
            ?.optString("r")
            ?.takeIf { it.isNotBlank() }
            ?: "KR"
        val shard = shardForRegion(region)

        val idClaims = tokens.idToken?.let { decodeJwtPayload(it) } ?: JSONObject()
        val acct = idClaims.optJSONObject("acct") ?: JSONObject()
        return RiotAccount(
            puuid = puuid,
            region = region.uppercase(),
            shard = shard,
            gameName = acct.optString("game_name"),
            tagLine = acct.optString("tag_line")
        )
    }

    /** 세션을 재사용해 오늘의 상점·지갑을 조회한다. */
    fun fetchStore(session: RiotSession): StoreSummary {
        val account = session.account
        val storefront = fetchStorefront(
            account.shard, account.puuid, session.accessToken, session.entitlementsToken, session.clientVersion
        )

        val walletResult = runCatching {
            fetchWallet(account.shard, account.puuid, session.accessToken, session.entitlementsToken, session.clientVersion)
        }
        val wallet = walletResult.getOrNull()
        val walletError = walletResult.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }

        val catalog = runCatching { fetchSkinCatalog() }.getOrDefault(emptyMap<String, SkinInfo>())

        val panel = storefront.optJSONObject("SkinsPanelLayout")
            ?: throw RiotApiException("상점 응답에 SkinsPanelLayout이 없습니다.")
        val resetSeconds = panel.optLong("SingleItemOffersRemainingDurationInSeconds", 0L)
        val offers = parseDailyOffers(panel, catalog)

        return StoreSummary(
            account = account,
            vp = wallet?.vp,
            rp = wallet?.rp,
            resetSeconds = resetSeconds,
            offers = offers,
            walletError = walletError,
            extras = runCatching { StoreExtras.parse(storefront) }.getOrDefault(emptyList())
        )
    }

    /**
     * 로그인 토큰만 가지고 클라이언트 버전 → entitlements → 상점 → 지갑 → 스킨 카탈로그 순서로
     * 오늘의 상점을 조회한다. (이전 버전 호환용 진입점)
     */
    fun fetchStoreSummary(tokens: RiotTokens): StoreSummary = fetchStore(createSession(tokens))

    // ------------------------------------------------------------------
    // 보유 스킨
    // ------------------------------------------------------------------

    /**
     * GET https://pd.{shard}.a.pvp.net/store/v1/entitlements/{puuid}/e7c63390-eda7-46e0-bb7a-a6abdacd2433
     * 보유 스킨(스킨 레벨 UUID)을 한국어 이름·무기명·이미지와 함께 돌려준다.
     */
    fun fetchOwnedSkins(session: RiotSession): List<OwnedSkin> {
        val ids = fetchOwnedSkinItemIds(session)
        if (ids.isEmpty()) return emptyList()

        val catalog = fetchWeaponCatalog()
        var levelFallback: Map<String, SkinInfo>? = null
        val unique = LinkedHashMap<String, OwnedSkin>()

        for (id in ids) {
            val entry = catalog.byLevelId[id] ?: catalog.bySkinId[id]
            if (entry != null) {
                if (!unique.containsKey(entry.skinId)) {
                    unique[entry.skinId] = OwnedSkin(
                        itemId = id,
                        weaponName = entry.weaponName,
                        name = entry.skinName,
                        iconUrl = entry.iconUrl
                    )
                }
                continue
            }
            if (levelFallback == null) {
                levelFallback = runCatching { fetchSkinCatalog() }.getOrDefault(emptyMap())
            }
            val info = levelFallback[id]
            val key = "item:$id"
            if (!unique.containsKey(key)) {
                unique[key] = OwnedSkin(
                    itemId = id,
                    weaponName = "기타",
                    name = info?.name ?: "알 수 없는 스킨 (${id.take(8)})",
                    iconUrl = info?.iconUrl.orEmpty()
                )
            }
        }

        val collator = Collator.getInstance(Locale.KOREAN)
        return unique.values.sortedWith { a, b ->
            val byWeapon = collator.compare(a.weaponName, b.weaponName)
            if (byWeapon != 0) byWeapon else collator.compare(a.name, b.name)
        }
    }

    private fun fetchOwnedSkinItemIds(session: RiotSession): List<String> {
        val account = session.account
        val request = Request.Builder()
            .url("https://pd.${account.shard}.a.pvp.net/store/v1/entitlements/${account.puuid}/$SKIN_TYPE_UUID")
            .headers(riotHeaders(session.accessToken, session.entitlementsToken, session.clientVersion))
            .get()
            .build()
        val json = execute(request, "보유 스킨 조회")
        val entitlements = json.optJSONArray("Entitlements") ?: return emptyList()
        val ids = ArrayList<String>(entitlements.length())
        for (i in 0 until entitlements.length()) {
            val item = entitlements.optJSONObject(i) ?: continue
            val id = item.optString("ItemID").trim().lowercase()
            if (id.isNotEmpty()) ids.add(id)
        }
        return ids
    }

    /** Additional self-account inventory; existing skin request is unchanged. */
    fun fetchOwnedCosmetics(session: RiotSession, category: OwnedCategory): List<String> {
        val account = session.account
        val request = Request.Builder()
            .url("https://pd.${account.shard}.a.pvp.net/store/v1/entitlements/${account.puuid}/${category.type}")
            .headers(riotHeaders(session.accessToken, session.entitlementsToken, session.clientVersion))
            .get().build()
        val json = execute(request, "보유 ${category.label} 조회")
        val arrays = mutableListOf<org.json.JSONArray>()
        json.optJSONArray("Entitlements")?.let { arrays.add(it) }
        json.optJSONArray("EntitlementsByTypes")?.let { groups ->
            for (i in 0 until groups.length()) groups.optJSONObject(i)?.let { group ->
                if (group.optString("ItemTypeID").equals(category.type, true))
                    group.optJSONArray("Entitlements")?.let { arrays.add(it) }
            }
            if (groups.length() == 0) return emptyList()
        }
        if (arrays.isEmpty()) throw RiotApiException("보유 항목 응답 형식을 확인할 수 없습니다.")
        return arrays.flatMap { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("ItemID") } }
            .filter(String::isNotBlank).distinct()
    }

    // ------------------------------------------------------------------
    // 장착 장비
    // ------------------------------------------------------------------

    /**
     * GET https://pd.{shard}.a.pvp.net/personalization/v3/players/{puuid}/playerloadout
     * 장착 중인 무기 스킨·변형·플레이어 카드를 한국어 정보로 돌려준다.
     * Riot이 v2를 폐기(404)했으므로 v3를 사용하고, 혹시 v3가 404면 v2로 한 번 더 시도한다.
     */
    fun fetchLoadout(session: RiotSession): LoadoutInfo {
        val json = try {
            fetchPlayerLoadout(session, "v3")
        } catch (e: RiotApiException) {
            if (e.message?.contains("HTTP 404") == true) {
                fetchPlayerLoadout(session, "v2")
            } else {
                throw e
            }
        }

        val identity = json.optJSONObject("Identity") ?: JSONObject()
        val cardId = identity.optString("PlayerCardID")
            .ifBlank { json.optJSONObject("PlayerCard")?.optString("ID").orEmpty() }
            .trim()
            .lowercase()
        val accountLevel = if (identity.has("AccountLevel")) identity.optInt("AccountLevel", 0) else 0

        val catalog = fetchWeaponCatalog()
        var levelFallback: Map<String, SkinInfo>? = null
        val slots = ArrayList<LoadoutSlot>()
        val guns = json.optJSONArray("Guns")
        if (guns != null) {
            for (i in 0 until guns.length()) {
                val gun = guns.optJSONObject(i) ?: continue
                val weaponId = gun.optString("ID").trim().lowercase()
                val skinId = gun.optString("SkinID").trim().lowercase()
                val levelId = gun.optString("SkinLevelID").trim().lowercase()
                val chromaId = gun.optString("ChromaID").trim().lowercase()

                val weaponName = catalog.weaponNames[weaponId]
                    ?: "알 수 없는 무기 (${weaponId.take(8)})"
                val entry = catalog.bySkinId[skinId] ?: catalog.byLevelId[levelId]
                val chroma = catalog.byChromaId[chromaId]

                var skinName = entry?.skinName.orEmpty()
                var iconUrl = entry?.iconUrl.orEmpty()
                if (skinName.isBlank()) {
                    if (levelFallback == null) {
                        levelFallback = runCatching { fetchSkinCatalog() }.getOrDefault(emptyMap())
                    }
                    val info = levelFallback[levelId] ?: levelFallback[skinId]
                    skinName = info?.name ?: "알 수 없는 스킨 (${levelId.take(8)})"
                    iconUrl = info?.iconUrl.orEmpty()
                }
                val chromaIcon = chroma?.iconUrl.orEmpty()
                if (chromaIcon.isNotBlank()) iconUrl = chromaIcon
                val chromaName = chroma?.name.orEmpty()
                    .takeIf { it.isNotBlank() && it != skinName && it != entry?.skinName }
                    .orEmpty()
                val hasCharm = gun.optString("CharmID").isNotBlank() || gun.optString("CharmLevelID").isNotBlank()

                slots.add(
                    LoadoutSlot(
                        weaponName = weaponName,
                        skinName = skinName,
                        chromaName = chromaName,
                        iconUrl = iconUrl,
                        hasCharm = hasCharm
                    )
                )
            }
        }

        var cardName = ""
        var cardImageUrl = ""
        if (cardId.isNotBlank()) {
            val card = runCatching { fetchPlayerCard(cardId) }.getOrNull()
            if (card != null) {
                cardName = card.first
                cardImageUrl = card.second
            }
        }

        return LoadoutInfo(
            playerCardName = cardName,
            playerCardImageUrl = cardImageUrl,
            accountLevel = accountLevel.takeIf { it > 0 },
            slots = slots
        )
    }

    private fun fetchPlayerLoadout(session: RiotSession, version: String): JSONObject {
        val account = session.account
        val request = Request.Builder()
            .url("https://pd.${account.shard}.a.pvp.net/personalization/$version/players/${account.puuid}/playerloadout")
            .headers(riotHeaders(session.accessToken, session.entitlementsToken, session.clientVersion))
            .get()
            .build()
        return execute(request, "장착 장비 조회")
    }

    private fun fetchPlayerCard(cardId: String): Pair<String, String> {
        synchronized(playerCardCache) {
            playerCardCache[cardId]?.let { return it }
        }
        val request = Request.Builder()
            .url("https://valorant-api.com/v1/playercards/$cardId?language=ko-KR")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "플레이어 카드 조회")
        val data = json.optJSONObject("data")
        val name = cleanText(data?.optString("displayName"))
        var image = cleanIconUrl(data?.optString("wideArt"))
        if (image.isEmpty()) image = cleanIconUrl(data?.optString("largeArt"))
        if (image.isEmpty()) image = cleanIconUrl(data?.optString("smallArt"))
        val result = Pair(name, image)
        synchronized(playerCardCache) { playerCardCache = playerCardCache + (cardId to result) }
        return result
    }

    // ------------------------------------------------------------------
    // 전적 정보
    // ------------------------------------------------------------------

    /**
     * 최근 전적을 불러온다.
     *
     * 1. GET match-history/v1/history/{puuid}?startIndex=0&endIndex=12 (competitiveOnly면 &queue=competitive)
     * 2. GET mmr/v1/players/{puuid}/competitiveupdates?startIndex=0&endIndex=15&queue=competitive (경쟁전 RR/티어 오버레이)
     * 3. 각 경기 GET match-details/v1/matches/{matchId}를 5개 스레드로 병렬 조회해 요원·K/D/A·ACS·승패·라운드 점수 추출
     *
     * 개별 경기 상세 조회가 실패하면 match-history/competitiveupdates 요약으로 폴백해 전체 탭이 실패하지 않게 한다.
     */
    fun fetchMatchHistory(session: RiotSession, competitiveOnly: Boolean): MatchHistory {
        val account = session.account
        val entries = fetchMatchHistoryEntries(session, competitiveOnly)

        val maps = runCatching { fetchMapCatalog() }.getOrDefault(emptyMap())
        val tiers = runCatching { fetchTierCatalog() }.getOrDefault(emptyMap())
        val agents = runCatching { fetchAgentCatalog() }.getOrDefault(emptyMap())

        // 경쟁전 경기의 티어/RR은 competitiveupdates로 오버레이한다. 실패해도 전적 목록은 그대로 보여 준다.
        val compUpdates = runCatching { fetchCompetitiveUpdatesMap(session) }.getOrDefault(emptyMap())

        val details = fetchMatchDetailsParallel(session, entries.map { it.matchId })

        val records = ArrayList<MatchRecord>(entries.size)
        for (entry in entries) {
            val idKey = entry.matchId.lowercase()
            val update = compUpdates[idKey]
            val detail = details[idKey]
            records.add(
                if (detail != null) {
                    buildRecordFromDetail(entry, detail, account.puuid, maps, tiers, agents, update)
                } else {
                    buildRecordFromSummary(entry, update, maps, tiers)
                }
            )
        }
        records.sortByDescending { it.startTimeMillis }

        val latestUpdate = compUpdates.values.maxByOrNull { it.matchStartTime }
        val currentTier = latestUpdate?.let { tiers[it.tierAfter] }
        val currentTierName = latestUpdate?.let {
            currentTier?.name ?: if (it.tierAfter == 0) "랭크 없음" else "티어 ${it.tierAfter}"
        }
        val currentTierIconUrl = if (latestUpdate != null && latestUpdate.tierAfter > 0) {
            currentTier?.iconUrl?.takeIf { it.isNotBlank() }
        } else {
            null
        }

        return MatchHistory(
            matches = records,
            competitiveOnly = competitiveOnly,
            currentTierName = currentTierName,
            currentTierIconUrl = currentTierIconUrl,
            currentRr = latestUpdate?.rrAfter
        )
    }

    private fun fetchMatchHistoryEntries(session: RiotSession, competitiveOnly: Boolean): List<MatchHistoryEntry> {
        val account = session.account
        val queuePart = if (competitiveOnly) "&queue=competitive" else ""
        val url = "https://pd.${account.shard}.a.pvp.net/match-history/v1/history/${account.puuid}" +
            "?startIndex=0&endIndex=$MATCH_HISTORY_PAGE_SIZE$queuePart"
        val request = Request.Builder()
            .url(url)
            .headers(riotHeaders(session.accessToken, session.entitlementsToken, session.clientVersion))
            .get()
            .build()
        val json = execute(request, "전적 목록 조회")
        val history = json.optJSONArray("History") ?: return emptyList()

        val entries = ArrayList<MatchHistoryEntry>(history.length())
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            val matchId = item.optString("MatchID").trim()
            if (matchId.isEmpty()) continue
            entries.add(
                MatchHistoryEntry(
                    matchId = matchId,
                    gameStartTime = item.optLong("GameStartTime", 0L),
                    queueId = optPlainString(item, "QueueID")
                )
            )
        }
        return entries
    }

    private fun fetchCompetitiveUpdatesMap(session: RiotSession): Map<String, CompetitiveUpdate> {
        val json = try {
            fetchCompetitiveUpdates(session, endIndex = 15)
        } catch (e: RiotApiException) {
            if (e.message?.contains("HTTP 404") == true) throw e
            // 서버가 endIndex 15를 거절하는 경우를 대비해 10으로 한 번 더 시도한다.
            fetchCompetitiveUpdates(session, endIndex = 10)
        }
        val matches = json.optJSONArray("Matches") ?: return emptyMap()

        val result = HashMap<String, CompetitiveUpdate>(matches.length())
        for (i in 0 until matches.length()) {
            val match = matches.optJSONObject(i) ?: continue
            val matchId = match.optString("MatchID").trim().lowercase()
            if (matchId.isEmpty()) continue
            result[matchId] = CompetitiveUpdate(
                matchId = matchId,
                mapId = match.optString("MapID").trim(),
                matchStartTime = match.optLong("MatchStartTime", 0L),
                tierBefore = match.optInt("TierBeforeUpdate", 0),
                tierAfter = match.optInt("TierAfterUpdate", 0),
                rrAfter = match.optInt("RankedRatingAfterUpdate", 0),
                rrEarned = match.optInt("RankedRatingEarned", 0),
                movementRaw = match.optString("CompetitiveMovement", "")
            )
        }
        return result
    }

    private fun fetchCompetitiveUpdates(session: RiotSession, endIndex: Int): JSONObject {
        val account = session.account
        val url = "https://pd.${account.shard}.a.pvp.net/mmr/v1/players/${account.puuid}" +
            "/competitiveupdates?startIndex=0&endIndex=$endIndex&queue=competitive"
        val request = Request.Builder()
            .url(url)
            .headers(riotHeaders(session.accessToken, session.entitlementsToken, session.clientVersion))
            .get()
            .build()
        return execute(request, "경쟁전 전적 보정 조회")
    }

    private fun fetchMatchDetailsParallel(
        session: RiotSession,
        matchIds: List<String>
    ): Map<String, JSONObject> {
        if (matchIds.isEmpty()) return emptyMap()

        val futures = matchIds.map { matchId ->
            matchId to detailExecutor.submit(Callable<Pair<String, JSONObject>?> {
                val json = runCatching { fetchMatchDetail(session, matchId) }.getOrNull()
                if (json != null) Pair(matchId, json) else null
            })
        }

        val result = HashMap<String, JSONObject>()
        for ((_, future) in futures) {
            val detail = try {
                future.get(25, TimeUnit.SECONDS)
            } catch (e: Exception) {
                future.cancel(true)
                null
            }
            if (detail != null) result[detail.first.lowercase()] = detail.second
        }
        return result
    }

    private fun fetchMatchDetail(session: RiotSession, matchId: String): JSONObject {
        val account = session.account
        val request = Request.Builder()
            .url("https://pd.${account.shard}.a.pvp.net/match-details/v1/matches/$matchId")
            .headers(riotHeaders(session.accessToken, session.entitlementsToken, session.clientVersion))
            .get()
            .build()
        return execute(request, "경기 상세 조회")
    }

    private fun buildRecordFromDetail(
        entry: MatchHistoryEntry,
        detail: JSONObject,
        puuid: String,
        maps: Map<String, String>,
        tiers: Map<Int, TierInfo>,
        agents: Map<String, AgentInfo>,
        update: CompetitiveUpdate?
    ): MatchRecord {
        val info = detail.optJSONObject("matchInfo") ?: JSONObject()
        val mapIdRaw = info.optString("mapId").trim().lowercase()
        val mapName = resolveMapName(mapIdRaw, maps)
            ?: update?.let { resolveMapName(it.mapId.lowercase(), maps) }
            ?: "알 수 없는 맵"

        val queueId = optPlainString(info, "queueID").ifBlank { entry.queueId }
        val gameMode = optPlainString(info, "gameMode")
        val isRanked = info.optBoolean("isRanked", false) || queueId.equals("competitive", true)
        val provisioningFlowId = optPlainString(info, "provisioningFlowID")
        val completionState = optPlainString(info, "completionState")
        val gameStart = info.optLong("gameStartMillis", 0L).takeIf { it > 0L } ?: entry.gameStartTime

        var agentName = ""
        var agentIconUrl = ""
        var kills: Int? = null
        var deaths: Int? = null
        var assists: Int? = null
        var acs: Int? = null
        var roundsPlayed = 0
        var playerTeamId = ""
        var playerTier = 0

        val players = detail.optJSONArray("players")
        val player = findPlayer(players, puuid)
        if (player != null) {
            playerTeamId = optPlainString(player, "teamId")
            playerTier = player.optInt("competitiveTier", 0)

            val characterId = player.optString("characterId").trim().lowercase()
            val agent = agents[characterId]
            if (agent != null) {
                agentName = agent.name
                agentIconUrl = agent.iconUrl
            }

            val stats = player.optJSONObject("stats")
            if (stats != null) {
                kills = stats.optInt("kills", 0)
                deaths = stats.optInt("deaths", 0)
                assists = stats.optInt("assists", 0)
                val rounds = stats.optInt("roundsPlayed", 0)
                roundsPlayed = rounds
                if (rounds > 0) {
                    acs = Math.round(stats.optInt("score", 0).toDouble() / rounds).toInt()
                }
            }
        }

        var result = MatchResult.UNKNOWN
        var scoreLabel = ""

        val teams = detail.optJSONArray("teams")
        var myTeam: JSONObject? = null
        var otherTeam: JSONObject? = null
        if (teams != null) {
            for (i in 0 until teams.length()) {
                val team = teams.optJSONObject(i) ?: continue
                val teamId = optPlainString(team, "teamId")
                if (playerTeamId.isNotEmpty() && teamId.equals(playerTeamId, ignoreCase = true)) {
                    myTeam = team
                } else if (teams.length() == 2) {
                    otherTeam = team
                }
            }
        }

        val modeKey = queueId.lowercase()
        val isDeathmatch = modeKey == "deathmatch" ||
            gameMode.equals("Deathmatch", true) ||
            gameMode.equals("ShootingRange", true)

        if (myTeam != null && !isDeathmatch) {
            val won = myTeam.optBoolean("won", false)
            val roundsWon = myTeam.optInt("roundsWon", 0)
            val roundsPlayed = myTeam.optInt("roundsPlayed", 0)
            val roundsLost = (roundsPlayed - roundsWon).coerceAtLeast(0)
            val points = myTeam.optInt("numPoints", 0)
            val otherPoints = otherTeam?.optInt("numPoints", 0) ?: 0

            result = when {
                completionState.equals("VoteDraw", true) -> MatchResult.DRAW
                roundsWon == roundsLost && roundsWon > 0 -> MatchResult.DRAW
                won -> MatchResult.WIN
                else -> MatchResult.LOSS
            }
            scoreLabel = when {
                roundsWon + roundsLost > 0 -> "$roundsWon : $roundsLost"
                points > 0 && otherTeam != null -> "$points : $otherPoints"
                points > 0 -> "$points"
                else -> ""
            }
        }

        val competitive = isRanked || update != null
        val updateTier = update?.let { tiers[it.tierAfter] }
        val tierName = when {
            update != null -> updateTier?.name ?: if (update.tierAfter == 0) "랭크 없음" else "티어 ${update.tierAfter}"
            competitive && playerTier > 0 -> tiers[playerTier]?.name ?: "티어 $playerTier"
            else -> null
        }
        val tierIconUrl = when {
            update != null && update.tierAfter > 0 -> updateTier?.iconUrl
            competitive && playerTier > 0 -> tiers[playerTier]?.iconUrl
            else -> null
        }?.takeIf { it.isNotBlank() }

        val combat = CombatMetricsParser.parse(detail, puuid, roundsPlayed)
        return MatchRecord(
            matchId = entry.matchId,
            startTimeMillis = gameStart,
            modeLabel = resolveModeLabel(queueId, gameMode, isRanked, provisioningFlowId),
            mapName = mapName,
            agentName = agentName,
            agentIconUrl = agentIconUrl,
            kills = kills,
            deaths = deaths,
            assists = assists,
            acs = acs,
            result = result,
            scoreLabel = scoreLabel,
            isCompetitive = competitive,
            hasDetail = true,
            tierName = tierName,
            tierIconUrl = tierIconUrl,
            rrAfter = update?.rrAfter,
            rrEarned = update?.rrEarned,
            movementLabel = update?.let { resolveMovement(it.movementRaw, it.tierBefore, it.tierAfter) },
            adr = combat.adr, headshotPercent = combat.headshotPercent,
            headHits = combat.headHits, bodyHits = combat.bodyHits, legHits = combat.legHits
        )
    }

    private fun buildRecordFromSummary(
        entry: MatchHistoryEntry,
        update: CompetitiveUpdate?,
        maps: Map<String, String>,
        tiers: Map<Int, TierInfo>
    ): MatchRecord {
        val queueId = entry.queueId
        val competitive = queueId.equals("competitive", true) || update != null
        val mapName = update?.let { resolveMapName(it.mapId.lowercase(), maps) } ?: "알 수 없는 맵"
        val tier = update?.let { tiers[it.tierAfter] }
        val tierName = update?.let {
            tier?.name ?: if (it.tierAfter == 0) "랭크 없음" else "티어 ${it.tierAfter}"
        }

        return MatchRecord(
            matchId = entry.matchId,
            startTimeMillis = entry.gameStartTime.takeIf { it > 0L } ?: update?.matchStartTime ?: 0L,
            modeLabel = resolveModeLabel(queueId, "", competitive, ""),
            mapName = mapName,
            agentName = "",
            agentIconUrl = "",
            kills = null,
            deaths = null,
            assists = null,
            acs = null,
            result = MatchResult.UNKNOWN,
            scoreLabel = "",
            isCompetitive = competitive,
            hasDetail = false,
            tierName = tierName,
            tierIconUrl = if (update != null && update.tierAfter > 0) tier?.iconUrl?.takeIf { it.isNotBlank() } else null,
            rrAfter = update?.rrAfter,
            rrEarned = update?.rrEarned,
            movementLabel = update?.let { resolveMovement(it.movementRaw, it.tierBefore, it.tierAfter) }
        )
    }

    private fun findPlayer(players: org.json.JSONArray?, puuid: String): JSONObject? {
        if (players == null) return null
        for (i in 0 until players.length()) {
            val player = players.optJSONObject(i) ?: continue
            if (player.optString("subject").equals(puuid, ignoreCase = true)) return player
        }
        return null
    }

    private fun resolveMapName(raw: String, maps: Map<String, String>): String? {
        val key = raw.trim().lowercase()
        if (key.isEmpty()) return null
        return maps[key] ?: maps[key.substringAfterLast('/')]
    }

    /** queueID / gameMode / isRanked 조합을 한국어 모드 이름으로 바꾼다. */
    private fun resolveModeLabel(
        queueId: String,
        gameMode: String,
        isRanked: Boolean,
        provisioningFlowId: String
    ): String {
        val q = queueId.trim().lowercase()
        val byQueue = when (q) {
            "competitive" -> "경쟁전"
            "unrated" -> "일반전"
            "swiftplay", "newmap" -> "신속플레이"
            "spikerush" -> "스파이크 돌격"
            "deathmatch" -> "데스매치"
            "hurm" -> "팀 데스매치"
            "ggteam" -> "에스컬레이션"
            "onefa" -> "복제"
            "premier", "premier-seasonmatch" -> "프리미어"
            "custom", "customgame" -> "사용자 설정"
            "snowball" -> "스노우볼 대전"
            "skirmish2v2" -> "난투 2v2"
            "skirmishascension1v1" -> "난투: 승천 1v1"
            "skirmishascension2v2" -> "난투: 승천 2v2"
            "abilitydraftarena" -> "건틀릿"
            "dodgeball" -> "녹아웃"
            "fortcollins" -> "리테이크"
            "valaram", "aros_replication" -> "올 랜덤 원 사이트"
            "tournamentmode" -> "토너먼트"
            "seeding" -> "시딩"
            "range" -> "사격장"
            else -> ""
        }
        if (byQueue.isNotEmpty()) return byQueue
        if (provisioningFlowId.equals("CustomGame", true)) return "사용자 설정"
        if (isRanked) return "경쟁전"

        val mode = gameMode.trim().lowercase()
        return when {
            mode.contains("deathmatch") && mode.contains("team") -> "팀 데스매치"
            mode.contains("teamdeathmatch") -> "팀 데스매치"
            mode.contains("deathmatch") -> "데스매치"
            mode.contains("escalation") || mode.contains("ggteam") -> "에스컬레이션"
            mode.contains("spikerush") || mode.contains("quickbomb") -> "스파이크 돌격"
            mode.contains("swiftplay") -> "신속플레이"
            mode.contains("replication") || mode.contains("oneforall") -> "복제"
            mode.contains("snowball") -> "스노우볼 대전"
            mode.contains("skirmish") -> "난투"
            mode.contains("bomb") || mode.contains("standard") || mode.contains("plant") -> "일반전"
            else -> if (q.isNotEmpty()) queueId else "기타"
        }
    }

    private fun resolveMovement(raw: String, tierBefore: Int, tierAfter: Int): String {
        val upper = raw.uppercase(Locale.US)
        return when {
            upper.contains("PROMOT") -> "승급"
            upper.contains("DEMOT") -> "강등"
            tierAfter > tierBefore -> "승급"
            tierAfter < tierBefore && tierBefore > 0 && tierAfter > 0 -> "강등"
            else -> "유지"
        }
    }

    /** org.json에서 JSONObject.NULL을 빈 문자열로 정리해 꺼낸다. */
    private fun optPlainString(obj: JSONObject, key: String): String {
        val value = obj.opt(key) ?: return ""
        if (value == JSONObject.NULL) return ""
        return value.toString().trim()
    }

    // ------------------------------------------------------------------
    // 카탈로그 (valorant-api.com)
    // ------------------------------------------------------------------

    /** GET https://valorant-api.com/v1/weapons?language=ko-KR → 무기·스킨·레벨·변형 매핑 */
    private fun fetchWeaponCatalog(): WeaponCatalog {
        weaponCatalogCache?.let { return it }

        val request = Request.Builder()
            .url("https://valorant-api.com/v1/weapons?language=ko-KR")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "무기·스킨 카탈로그 조회")
        val data = json.optJSONArray("data")
            ?: throw RiotApiException("무기 카탈로그 응답에 data가 없습니다.")

        val byLevel = HashMap<String, SkinCatalogEntry>()
        val bySkin = HashMap<String, SkinCatalogEntry>()
        val byChroma = HashMap<String, ChromaCatalogEntry>()
        val weaponNames = HashMap<String, String>()

        for (i in 0 until data.length()) {
            val weapon = data.optJSONObject(i) ?: continue
            val weaponId = weapon.optString("uuid").trim().lowercase()
            val weaponName = cleanText(weapon.optString("displayName")).ifBlank { "알 수 없는 무기" }
            if (weaponId.isNotBlank()) weaponNames[weaponId] = weaponName

            val skins = weapon.optJSONArray("skins") ?: continue
            for (j in 0 until skins.length()) {
                val skin = skins.optJSONObject(j) ?: continue
                val skinId = skin.optString("uuid").trim().lowercase()
                val skinName = cleanText(skin.optString("displayName")).ifBlank { "알 수 없는 스킨" }
                var icon = cleanIconUrl(skin.optString("displayIcon"))

                val levelIds = ArrayList<String>()
                val levels = skin.optJSONArray("levels")
                if (levels != null) {
                    for (k in 0 until levels.length()) {
                        val level = levels.optJSONObject(k) ?: continue
                        val levelId = level.optString("uuid").trim().lowercase()
                        if (levelId.isNotBlank()) levelIds.add(levelId)
                        if (icon.isEmpty()) icon = cleanIconUrl(level.optString("displayIcon"))
                    }
                }

                val chromas = skin.optJSONArray("chromas")
                val chromaEntries = ArrayList<Pair<String, ChromaCatalogEntry>>()
                if (chromas != null) {
                    for (k in 0 until chromas.length()) {
                        val chroma = chromas.optJSONObject(k) ?: continue
                        val chromaId = chroma.optString("uuid").trim().lowercase()
                        val chromaName = cleanText(chroma.optString("displayName"))
                        var chromaIcon = cleanIconUrl(chroma.optString("displayIcon"))
                        if (chromaIcon.isEmpty()) chromaIcon = cleanIconUrl(chroma.optString("fullRender"))
                        if (icon.isEmpty()) icon = chromaIcon
                        if (chromaId.isNotBlank()) {
                            chromaEntries.add(chromaId to ChromaCatalogEntry(skinId, chromaName, chromaIcon))
                        }
                    }
                }

                val entry = SkinCatalogEntry(skinId, weaponId, weaponName, skinName, icon)
                if (skinId.isNotBlank()) bySkin[skinId] = entry
                for (levelId in levelIds) byLevel[levelId] = entry
                for ((chromaId, chromaEntry) in chromaEntries) {
                    val finalEntry = if (chromaEntry.iconUrl.isEmpty() && icon.isNotEmpty()) {
                        chromaEntry.copy(iconUrl = icon)
                    } else {
                        chromaEntry
                    }
                    byChroma[chromaId] = finalEntry
                }
            }
        }

        val catalog = WeaponCatalog(byLevel, bySkin, byChroma, weaponNames)
        weaponCatalogCache = catalog
        return catalog
    }

    /** GET https://valorant-api.com/v1/agents?isPlayableCharacter=true&language=ko-KR → UUID별 요원 이름/아이콘 */
    private fun fetchAgentCatalog(): Map<String, AgentInfo> {
        agentCatalogCache?.let { return it }

        val request = Request.Builder()
            .url("https://valorant-api.com/v1/agents?isPlayableCharacter=true&language=ko-KR")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "요원 목록 조회")
        val data = json.optJSONArray("data") ?: return emptyMap()

        val catalog = HashMap<String, AgentInfo>(data.length())
        for (i in 0 until data.length()) {
            val agent = data.optJSONObject(i) ?: continue
            val uuid = agent.optString("uuid").trim().lowercase()
            if (uuid.isEmpty()) continue
            val name = cleanText(agent.optString("displayName")).ifBlank { "알 수 없는 요원" }
            catalog[uuid] = AgentInfo(
                name = name,
                iconUrl = cleanIconUrl(agent.optString("displayIcon"))
            )
        }
        agentCatalogCache = catalog
        return catalog
    }

    /** GET https://valorant-api.com/v1/maps?language=ko-KR → UUID/맵 경로별 한국어 맵 이름 */
    private fun fetchMapCatalog(): Map<String, String> {
        mapCatalogCache?.let { return it }

        val request = Request.Builder()
            .url("https://valorant-api.com/v1/maps?language=ko-KR")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "맵 목록 조회")
        val data = json.optJSONArray("data") ?: return emptyMap()

        val catalog = HashMap<String, String>()
        for (i in 0 until data.length()) {
            val map = data.optJSONObject(i) ?: continue
            val name = cleanText(map.optString("displayName"))
            if (name.isBlank()) continue
            val uuid = map.optString("uuid").trim().lowercase()
            val mapUrl = map.optString("mapUrl").trim().lowercase()
            val assetPath = map.optString("assetPath").trim().lowercase()
            val keys = listOf(
                uuid,
                mapUrl,
                mapUrl.substringAfterLast('/'),
                assetPath,
                assetPath.substringAfterLast('/')
            )
            for (key in keys) {
                if (key.isNotBlank()) catalog[key] = name
            }
        }
        mapCatalogCache = catalog
        return catalog
    }

    /** GET https://valorant-api.com/v1/competitivetiers?language=ko-KR → 최신 에피소드의 티어 번호별 이름/아이콘 */
    private fun fetchTierCatalog(): Map<Int, TierInfo> {
        tierCatalogCache?.let { return it }

        val request = Request.Builder()
            .url("https://valorant-api.com/v1/competitivetiers?language=ko-KR")
            .get()
            .header("Accept", JSON)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .build()
        val json = execute(request, "경쟁전 티어 목록 조회")
        val data = json.optJSONArray("data") ?: return emptyMap()
        if (data.length() == 0) return emptyMap()
        val latest = data.optJSONObject(data.length() - 1) ?: return emptyMap()
        val tiers = latest.optJSONArray("tiers") ?: return emptyMap()

        val catalog = HashMap<Int, TierInfo>()
        for (i in 0 until tiers.length()) {
            val tier = tiers.optJSONObject(i) ?: continue
            val tierNumber = tier.optInt("tier", -1)
            if (tierNumber < 0) continue
            val name = cleanText(tier.optString("tierName")).ifBlank { "티어 $tierNumber" }
            var icon = cleanIconUrl(tier.optString("largeIcon"))
            if (icon.isEmpty()) icon = cleanIconUrl(tier.optString("smallIcon"))
            catalog[tierNumber] = TierInfo(name, icon)
        }
        tierCatalogCache = catalog
        return catalog
    }

    private fun cleanText(raw: String?): String =
        raw?.replace('\r', ' ')?.replace('\n', ' ')?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

    // ------------------------------------------------------------------
    // 내부 도우미
    // ------------------------------------------------------------------

    /** 상점·지갑 요청이 공통으로 쓰는 헤더 묶음. */
    private fun riotHeaders(
        accessToken: String,
        entitlementsToken: String,
        clientVersion: String
    ): Headers = Headers.Builder()
        .add("Authorization", "Bearer $accessToken")
        .add("X-Riot-Entitlements-JWT", entitlementsToken)
        .add("X-Riot-ClientPlatform", CLIENT_PLATFORM_BASE64)
        .add("X-Riot-ClientVersion", clientVersion)
        .add("Content-Type", JSON)
        .add("Accept", JSON)
        .add("User-Agent", DESKTOP_USER_AGENT)
        .build()

    private fun emptyJsonBody() = "{}".toRequestBody(JSON.toMediaType())

    private fun execute(request: Request, step: String): JSONObject {
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = body.replace('\n', ' ').trim().take(300)
                    val suffix = if (detail.isNotBlank()) " · $detail" else ""
                    val authRejected = response.code == 401 && request.header("Authorization") != null &&
                        (request.url.host.endsWith(".a.pvp.net") || request.url.host == "entitlements.auth.riotgames.com")
                    throw RiotApiException("$step 실패 (HTTP ${response.code})$suffix", authRejected)
                }
                return if (body.isBlank()) JSONObject() else JSONObject(body)
            }
        } catch (e: RiotApiException) {
            throw e
        } catch (e: IOException) {
            throw RiotApiException("$step 네트워크 오류: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            throw RiotApiException("$step 응답 처리 오류: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** skinlevels 응답의 displayIcon은 null/빈 문자열인 레벨(주로 2레벨 이상)도 있어서 빈 값으로 정리한다. */
    private fun cleanIconUrl(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value == "null") return ""
        return if (value.startsWith("https://") || value.startsWith("http://")) value else ""
    }

    private fun parseDailyOffers(panel: JSONObject, catalog: Map<String, SkinInfo>): List<DailyOffer> {
        val offers = ArrayList<DailyOffer>()

        val storeOffers = panel.optJSONArray("SingleItemStoreOffers")
        if (storeOffers != null) {
            for (i in 0 until storeOffers.length()) {
                val offer = storeOffers.optJSONObject(i) ?: continue
                val rewards = offer.optJSONArray("Rewards")
                val itemId = if (rewards != null && rewards.length() > 0) {
                    rewards.optJSONObject(0)?.optString("ItemID").orEmpty().lowercase()
                } else {
                    ""
                }
                if (itemId.isBlank()) continue

                val cost = offer.optJSONObject("Cost")
                val vp = when {
                    cost == null -> 0
                    cost.has(VP_UUID) -> cost.optInt(VP_UUID, 0)
                    cost.length() > 0 -> cost.optInt(cost.keys().next(), 0)
                    else -> 0
                }
                offers.add(
                    DailyOffer(
                        itemId = itemId,
                        name = catalog[itemId]?.name ?: "알 수 없는 스킨 (${itemId.take(8)})",
                        vp = vp,
                        iconUrl = catalog[itemId]?.iconUrl.orEmpty()
                    )
                )
            }
        }

        // 예전/예외 응답처럼 가격 없는 UUID 목록만 오는 경우를 위한 폴백.
        if (offers.isEmpty()) {
            val ids = panel.optJSONArray("SingleItemOffers")
            if (ids != null) {
                for (i in 0 until ids.length()) {
                    val itemId = ids.optString(i).lowercase()
                    if (itemId.isBlank()) continue
                    offers.add(
                        DailyOffer(
                            itemId = itemId,
                            name = catalog[itemId]?.name ?: "알 수 없는 스킨 (${itemId.take(8)})",
                            vp = 0,
                            iconUrl = catalog[itemId]?.iconUrl.orEmpty()
                        )
                    )
                }
            }
        }

        return offers.take(4)
    }
}



