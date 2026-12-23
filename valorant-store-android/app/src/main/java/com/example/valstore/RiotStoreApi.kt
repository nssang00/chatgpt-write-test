package com.example.valstore

import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Riot API 호출 중 발생한, 화면에 그대로 보여 줄 수 있는 오류. */
class RiotApiException(message: String) : IOException(message)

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
    val walletError: String? = null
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

    @Volatile
    private var skinCatalogCache: Map<String, SkinInfo>? = null

    // ------------------------------------------------------------------
    // 로그인 리다이렉트 파싱 / JWT
    // ------------------------------------------------------------------

    /** 리다이렉트 URL에 access_token이 포함되어 있는지 확인한다. */
    fun isRedirectUrl(url: String): Boolean = url.contains("access_token=")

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
    fun fetchStoreSummary(tokens: RiotTokens): StoreSummary {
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
        val account = RiotAccount(
            puuid = puuid,
            region = region.uppercase(),
            shard = shard,
            gameName = acct.optString("game_name"),
            tagLine = acct.optString("tag_line")
        )

        val clientVersion = fetchClientVersion()
        val entitlementsToken = fetchEntitlements(tokens.accessToken)
        val storefront = fetchStorefront(shard, puuid, tokens.accessToken, entitlementsToken, clientVersion)

        val walletResult = runCatching {
            fetchWallet(shard, puuid, tokens.accessToken, entitlementsToken, clientVersion)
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
            walletError = walletError
        )
    }

    /** Read-only, current account only. No retry, redirects, or fallback client identity. */
    fun fetchAccountData(tokens: RiotTokens, account: RiotAccount, active: () -> Boolean): AccountData {
        val uid = decodeJwtPayload(tokens.accessToken).optString("sub")
        require(uid == account.puuid && runCatching { java.util.UUID.fromString(uid).toString().equals(uid, true) }.getOrDefault(false))
        require(account.shard in setOf("kr", "na", "eu", "ap"))
        val version = fetchClientVersion()
        val entitlement = fetchEntitlements(tokens.accessToken)
        val headers = riotHeaders(tokens.accessToken, entitlement, version)
        val reader = client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        var blocked: String? = null
        fun get(path: String): JSONObject {
            if (!active()) throw RiotApiException("조회 취소")
            blocked?.let { throw RiotApiException(it) }
            val request = Request.Builder().url("https://pd.${account.shard}.a.pvp.net/$path").headers(headers).get().build()
            return reader.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val error = "HTTP ${response.code}"
                    if (response.code in listOf(401, 403, 429)) blocked = error
                    throw RiotApiException(error)
                }
                JSONObject(response.body?.string().orEmpty())
            }
        }
        fun <T> field(action: () -> T): AccountField<T> = try {
            AccountField(value = action())
        } catch (e: Exception) {
            AccountField(error = if (e is RiotApiException) e.message else "응답 또는 연결 오류")
        }
        val categories = linkedMapOf(
            "스킨" to "e7c63390-eda7-46e0-bb7a-a6abdacd2433",
            "크로마" to "3ad1b2b2-acdb-4524-852f-954a76ddae0a",
            "장식" to "dd3bf334-87f3-40bd-b043-682a57a8dc3a",
            "카드" to "3f296c07-64c3-494c-923b-fe692a4fa1bd",
            "스프레이" to "d5f120f8-ff8c-4aac-92ea-f2b5acbe9475",
            "칭호" to "de7caa6b-adf7-4588-bbd1-143831e786c6"
        )
        val owned = categories.mapValues { (_, id) ->
            field { AccountParser.owned(get("store/v1/entitlements/$uid/$id"), id) }
        }
        val gear = field { AccountParser.gear(get("personalization/v3/players/$uid/playerloadout"), uid) }
        val updates = field { AccountParser.ranked(get("mmr/v1/players/$uid/competitiveupdates?queue=competitive"), uid) }
        val all = field { AccountParser.history(get("match-history/v1/history/$uid?startIndex=0&endIndex=10"), uid) }
        val competitive = field { AccountParser.history(get("match-history/v1/history/$uid?startIndex=0&endIndex=10&queue=competitive"), uid, "competitive") }
        val rrRows = updates.value.orEmpty()
        val allRows = all.value?.let { AccountParser.mergeRanked(it, rrRows) }
        val rankedRows = competitive.value?.let { AccountParser.mergeRanked(it, rrRows) } ?: updates.value
        val details = mutableMapOf<String, RankedMatch>()
        // Bound to at most 20 distinct historical games. Do not fetch twice if a game appears in both lists.
        (allRows.orEmpty() + rankedRows.orEmpty()).distinctBy { it.id.lowercase() }.take(20).forEach { match ->
            val key = match.id.lowercase()
            // The competitive list can have richer RR information than an all-queue row; merge that below.
            details[key] = if (!active() || blocked != null) match.copy(detailError = blocked ?: "조회 취소")
            else if (!runCatching { java.util.UUID.fromString(match.id).toString().equals(match.id, true) }.getOrDefault(false)) {
                match.copy(detailError = "경기 ID 확인 실패")
            } else try {
                AccountParser.detail(match, get("match-details/v1/matches/${match.id}"), uid)
            } catch (e: Exception) {
                match.copy(detailError = if (e is RiotApiException) e.message else "경기 응답 형식 또는 연결 오류")
            }
        }
        fun mergeDetails(rows: List<RankedMatch>?): List<RankedMatch>? = rows?.map { match ->
            details[match.id.lowercase()]?.copy(tier = match.tier, rr = match.rr, delta = match.delta) ?: match
        }
        val note = buildList {
            if (updates.error != null) add("RR 조회 실패: ${updates.error}")
            if (competitive.error != null && updates.value != null) add("경쟁전 목록 조회 실패 · RR 기록으로 대체")
        }.joinToString(" · ").ifBlank { null }
        return AccountData(
            owned = owned, gear = gear,
            ranked = AccountField(mergeDetails(rankedRows), if (rankedRows == null) competitive.error ?: updates.error else null),
            detailNote = note,
            allMatches = AccountField(mergeDetails(allRows), all.error)
        )
    }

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
                    throw RiotApiException("$step 실패 (HTTP ${response.code})$suffix")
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

