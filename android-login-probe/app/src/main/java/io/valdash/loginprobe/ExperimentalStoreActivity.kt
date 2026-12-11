package io.valdash.loginprobe

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebSettings
import android.net.http.SslError
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * EXPERIMENTAL: user-initiated, unofficial Riot Web OAuth + read-only store.
 * NOT a Riot-approved third-party client. This may fail or violate Riot's terms.
 * The user signs in ONLY on Riot's hosted WebView page. Secrets are not persisted,
 * logged, placed in Intents, or sent to GitHub/any non-Riot domain.
 */
class ExperimentalStoreActivity : Activity() {
    private val bg = Color.rgb(10, 16, 29)
    private val panel = Color.rgb(22, 32, 49)
    private val accent = Color.rgb(255, 70, 85)
    private val ink = Color.rgb(239, 244, 250)
    private val faded = Color.rgb(157, 172, 189)
    private val executor = Executors.newSingleThreadExecutor()
    private var authWeb: WebView? = null
    private lateinit var root: LinearLayout
    private lateinit var stateText: TextView
    private lateinit var results: LinearLayout
    private lateinit var reload: Button
    private lateinit var regionSpinner: Spinner
    private var nonce: String = ""
    private var authConsumed = false
    private var accessToken: String? = null
    private var entitlements: String? = null
    private var puuid: String? = null
    private var riotId: String = ""
    private var expiresAt: Long = 0L
    private var working = false
    private var lastSafeDiagnostic = "NOT_ATTEMPTED"

    private data class Offer(val id: String, val name: String, val image: String?, val vp: Int?)
    private data class Store(val offers: List<Offer>, val remaining: Int?)

    private fun d(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun panelBg(color: Int, radius: Int = 13): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = d(radius).toFloat() }

    private fun label(value: String, size: Float = 13f, color: Int = ink, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }

    private fun action(value: String, click: () -> Unit): Button =
        Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 12.5f
            setTextColor(Color.WHITE)
            background = panelBg(accent)
            setOnClickListener { click() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(d(15), d(12), d(15), d(12))
        }
        setContentView(root)
        root.addView(label("개인 상점 연동 실험", 21f, ink, true))
        root.addView(label(
            "비공식 실험입니다. Riot이 승인한 RSO 연동이 아니며 실제 조회 성공을 보장하지 않습니다.",
            12f, faded
        ).apply { setPadding(0, d(7), 0, d(12)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        regionSpinner = Spinner(this)
        val regions = arrayOf("한국 (kr)", "아시아 (ap)", "북미 (na)", "유럽 (eu)")
        regionSpinner.adapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_spinner_item, regions
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = super.getView(position, convertView, parent) as TextView
                item.setTextColor(Color.WHITE)
                item.textSize = 14f
                return item
            }
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = super.getDropDownView(position, convertView, parent) as TextView
                item.setTextColor(Color.BLACK)
                item.setBackgroundColor(Color.WHITE)
                return item
            }
        }
        regionSpinner.background = panelBg(panel)
        row.addView(regionSpinner, LinearLayout.LayoutParams(0, d(46), 1f))
        row.addView(action("연결 시작") { startWithConsent() },
            LinearLayout.LayoutParams(d(118), d(45)))
        root.addView(row)
        reload = action("상점 다시 조회") { loadStore() }.apply {
            isEnabled = false
            background = panelBg(Color.rgb(66, 76, 93))
        }
        root.addView(reload, LinearLayout.LayoutParams(-1, d(44)).apply { topMargin = d(7) })
        stateText = label("연결되지 않음 · 인증 토큰은 앱 종료 시 폐기", 12.5f, faded)
        root.addView(stateText, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = d(14)
            bottomMargin = d(8)
        })
        root.addView(action("안전한 오류 코드 복사") {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                "VAL DASH 진단", "VAL_DASH_v1.3.4: " + lastSafeDiagnostic
            ))
            android.widget.Toast.makeText(
                this, "오류 코드만 복사했습니다.", android.widget.Toast.LENGTH_SHORT
            ).show()
        }, LinearLayout.LayoutParams(-1, d(40)).apply { bottomMargin = d(10) })

        val scroll = ScrollView(this)
        results = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, d(5), 0, d(8))
        }
        scroll.addView(results)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        results.addView(label("실제 개인 상점 데이터가 아직 없습니다.", 14f, faded))
        root.addView(action("연결 해제 / 닫기") {
            clearMemory()
            finish()
        }, LinearLayout.LayoutParams(-1, d(46)))
    }

    private fun currentShard(): String = when (regionSpinner.selectedItemPosition) {
        1 -> "ap"
        2 -> "na"
        3 -> "eu"
        else -> "kr"
    }

    private fun startWithConsent() {
        AlertDialog.Builder(this)
            .setTitle("비공식 연동 실험")
            .setMessage(
                "이 기능은 Riot Games가 승인한 VAL DASH 인증 방식이 아닙니다.\n\n" +
                "Riot 웹 클라이언트의 공개 인증 흐름을 시험하며, 서비스 정책 또는 계정 제한 위험이 있습니다. " +
                "사용자가 Riot 로그인 페이지에서 직접 인증하고 인증 결과 토큰은 이 앱 메모리에서만 사용됩니다. " +
                "비밀번호·토큰·쿠키를 GitHub 또는 진단 로그로 전송하거나 저장하지 않습니다.\n\n" +
                "이 조건을 이해하고 계속할까요?"
            )
            .setNegativeButton("취소", null)
            .setPositiveButton("동의하고 시도") { _, _ -> beginOAuth() }
            .show()
    }

    private fun issueNonce(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun buildLoginUrl(): String = Uri.Builder()
        .scheme("https").authority("auth.riotgames.com").path("/authorize")
        .appendQueryParameter("client_id", "play-valorant-web-prod")
        .appendQueryParameter("redirect_uri", "https://playvalorant.com/opt_in")
        .appendQueryParameter("response_type", "token id_token")
        .appendQueryParameter("scope", "account openid")
        .appendQueryParameter("nonce", nonce)
        // ui_locales omitted: previous ko_KR is not a BCP47 language tag.
        .build().toString()

    @SuppressLint("SetJavaScriptEnabled")
    private fun beginOAuth() {
        if (working) return
        clearMemory()
        authConsumed = false
        lastSafeDiagnostic = "AUTH_PAGE_STARTED"
        nonce = issueNonce()
        results.removeAllViews()
        working = true
        stateText.text = "Riot 인증 페이지를 여는 중... (로그인은 Riot 페이지에 직접 입력)"
        val web = WebView(this)
        authWeb = web
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        // These are standard WebView options, not a modified User-Agent or CAPTCHA bypass.
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url.toString()
                if (interceptRedirect(target)) return true
                return request.url.scheme != "https"
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (interceptRedirect(url)) {
                    view.stopLoading()
                } else if (!authConsumed) {
                    stateText.text = "Riot 로그인 진행 중 · 로그인 완료 리디렉션 대기"
                }
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (interceptRedirect(url)) view.stopLoading()
            }
            override fun onReceivedHttpError(
                view: WebView, request: WebResourceRequest,
                response: android.webkit.WebResourceResponse
            ) {
                if (request.isForMainFrame && !authConsumed) {
                    stateText.text = "Riot 인증 페이지 HTTP " + response.statusCode
                }
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                stateText.text = "SSL 인증서 오류 — 연결 중단"
            }
        }
        val area = LinearLayout.LayoutParams(-1, 0, 1f)
        // Hide results while the user is signing in; the official page owns credential inputs.
        val parent = results.parent
        if (parent is ScrollView) {
            parent.visibility = View.GONE
        }
        root.addView(web, root.childCount - 1, area)
        web.loadUrl(buildLoginUrl())
    }

    /** Never navigate to /opt_in with a fragment; process the result only in memory. */
    private fun interceptRedirect(raw: String): Boolean {
        val uri = try { Uri.parse(raw) } catch (_: Exception) { return false }
        if (uri.scheme != "https" || !uri.host.equals("playvalorant.com", true)
            || uri.path != "/opt_in") return false
        if (authConsumed) return true
        val frag = uri.encodedFragment ?: ""
        val fields = frag.split("&").mapNotNull { pair ->
            val parts = pair.split("=", limit = 2)
            if (parts.size != 2) null else Uri.decode(parts[0]) to Uri.decode(parts[1])
        }.toMap()
        val token = fields["access_token"]
        if (token.isNullOrBlank() || token.length > 8192) {
            authConsumed = true
            working = false
            // OAuth error identifiers are not secrets, but arbitrary provider text/URLs may be.
            // Only render a known code, never error_description or redirect URL.
            val errorCode = fields["error"] ?: uri.getQueryParameter("error")
            val category = safeOauthError(errorCode)
            lastSafeDiagnostic = "AUTH_CALLBACK/" + category
            stateText.text = if (errorCode != null) {
                "Riot 인증 오류: " + category + "\n" + oauthErrorHint(category)
            } else {
                "인증 완료 주소 도착, 유효한 액세스 토큰 없음 (NO_ACCESS_TOKEN)"
            }
            dismissWebView()
            return true
        }
        authConsumed = true
        accessToken = token
        lastSafeDiagnostic = "TOKEN_RECEIVED"
        val seconds = fields["expires_in"]?.toLongOrNull()?.coerceIn(60, 86400) ?: 1800L
        expiresAt = System.currentTimeMillis() + seconds * 1000L
        dismissWebView()
        stateText.text = "Riot 인증 결과 수신 · 계정/Entitlements 확인 중"
        loadStore()
        return true
    }

    /** Do not expose arbitrary OAuth response fields or redirect fragments. */
    private fun safeOauthError(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return "unknown"
        return when (value) {
            "access_denied", "invalid_client", "unauthorized_client",
            "invalid_request", "invalid_scope", "login_required",
            "interaction_required", "consent_required",
            "unsupported_response_type", "temporarily_unavailable",
            "server_error" -> value
            else -> "other"
        }
    }

    private fun oauthErrorHint(category: String): String = when (category) {
        "access_denied" -> "권한 거부 또는 사용자 취소 가능성. 이것만으로 원인을 확정할 수 없습니다."
        "invalid_client", "unauthorized_client" ->
            "현재 OAuth 클라이언트의 사용 권한이 승인되지 않았을 가능성이 있습니다."
        "invalid_request", "invalid_scope", "unsupported_response_type" ->
            "OAuth 인증 요청 구성이나 허용된 범위를 확인해야 합니다."
        "login_required", "interaction_required", "consent_required" ->
            "추가 로그인 또는 사용자 승인 절차가 필요할 수 있습니다."
        "server_error", "temporarily_unavailable" ->
            "라이엇 인증 서버에서 요청을 처리하지 못했을 수 있습니다."
        else -> "오류 종류를 특정할 수 없습니다. 계정 정보가 틀렸다고 단정하지 마세요."
    }

    private fun dismissWebView() {
        val w = authWeb ?: return
        w.stopLoading()
        (w.parent as? ViewGroup)?.removeView(w)
        w.destroy()
        authWeb = null
        val scroll = results.parent as? ScrollView
        scroll?.visibility = View.VISIBLE
    }

    private class StoreFailure(val category: String, val status: Int = 0): Exception(category)

    // Validate HTTP field values locally without disclosing credentials or their contents.
    private fun validHeaderValue(value: String?): Boolean =
        !value.isNullOrBlank() && value.all { it.code in 33..126 }

    private fun getJson(
        endpoint: String, method: String = "GET",
        token: String? = null, entitlement: String? = null,
        version: String? = null
    ): JSONObject {
        val url = URL(endpoint)
        if (url.protocol != "https") throw StoreFailure("HTTPS_REQUIRED")
        val host = url.host.lowercase(Locale.ROOT)
        if (host !in setOf(
            "auth.riotgames.com", "entitlements.auth.riotgames.com",
            "valorant-api.com", "pd.kr.a.pvp.net", "pd.ap.a.pvp.net",
            "pd.na.a.pvp.net", "pd.eu.a.pvp.net"
        )) throw StoreFailure("UNEXPECTED_HOST")
        if (token != null && !validHeaderValue(token)) throw StoreFailure("LOCAL_AUTH_HEADER_INVALID")
        if (entitlement != null && !validHeaderValue(entitlement)) throw StoreFailure("LOCAL_ENTITLEMENTS_HEADER_INVALID")
        if (version != null && !validHeaderValue(version)) throw StoreFailure("LOCAL_CLIENT_VERSION_INVALID")
        val isStorefront = host.startsWith("pd.")
        if (isStorefront) {
            if (token == null || entitlement == null || version == null) {
                throw StoreFailure("LOCAL_REQUIRED_HEADER_MISSING")
            }
        }
        val conn = url.openConnection() as HttpsURLConnection
        conn.connectTimeout = 12000
        conn.readTimeout = 15000
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        conn.setRequestProperty("Accept", "application/json")
        if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token)
        if (entitlement != null) conn.setRequestProperty("X-Riot-Entitlements-JWT", entitlement)
        if (version != null) conn.setRequestProperty("X-Riot-ClientVersion", version)
        if (isStorefront) {
            // Required by the unofficial storefront schema. Identify the actual
            // Android companion platform; never claim to be a Windows Riot client.
            val platformInfo = JSONObject()
                .put("platformType", "MOBILE")
                .put("platformOS", "Android")
                .put("platformOSVersion", android.os.Build.VERSION.RELEASE ?: "Unknown")
                .put("platformChipset", "Unknown")
            val encoded = Base64.getEncoder().encodeToString(
                platformInfo.toString().toByteArray(Charsets.UTF_8)
            )
            // Only an encoding/structure check, not proof of server-side support.
            val roundTrip = JSONObject(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
            if (roundTrip.optString("platformType") != "MOBILE" ||
                roundTrip.optString("platformOS") != "Android" ||
                roundTrip.optString("platformOSVersion").isBlank()) {
                conn.disconnect()
                throw StoreFailure("LOCAL_PLATFORM_HEADER_INVALID")
            }
            conn.setRequestProperty("X-Riot-ClientPlatform", encoded)
            conn.setRequestProperty("User-Agent", "VAL-DASH/1.3.4 (Android)")
        }
        if (method == "POST") {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setFixedLengthStreamingMode(2) // UTF-8 bytes of the existing empty JSON object.
        }
        try {
            if (method == "POST") conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            if (status !in 200..299) {
                // Only a short, strictly formatted machine error code is exposed.
                // Do not collect response body, message, user ID, cookies or token.
                val errorCode = try {
                    val stream = conn.errorStream
                    if (stream == null) null else {
                        val body = stream.bufferedReader(Charsets.UTF_8).use { reader ->
                            val body = StringBuilder()
                            val chars = CharArray(512)
                            while (body.length < 2048) {
                                val len = reader.read(chars, 0, minOf(chars.size, 2048 - body.length))
                                if (len <= 0) break
                                body.append(chars, 0, len)
                            }
                            body.toString()
                        }
                        val obj = JSONObject(body)
                        val raw = obj.optString("errorCode")
                            .ifBlank { obj.optString("code") }
                        raw.takeIf { it.matches(Regex("^[A-Z][A-Z0-9_]{2,48}$")) }
                    }
                } catch (_: Exception) { null }
                val category = "HTTP_ERROR" + (errorCode?.let { "/" + it } ?: "")
                throw StoreFailure(category, status)
            }
            val response = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return JSONObject(response)
        } finally { conn.disconnect() }
    }

    private fun loadStore() {
        val token = accessToken
        if (working && !authConsumed) return
        if (token.isNullOrEmpty() || System.currentTimeMillis() >= expiresAt) {
            stateText.text = "인증 세션 없음 또는 만료. 다시 연결해 주세요."
            reload.isEnabled = false
            return
        }
        if (working && puuid != null) return
        working = true
        reload.isEnabled = false
        val shard = currentShard()
        stateText.text = "개인 상점 API 요청 중 (" + shard.uppercase(Locale.ROOT) + ")"
        executor.execute {
            var step = "ACCOUNT"
            try {
                var id = puuid
                var jwt = entitlements
                if (id == null) {
                    val user = getJson("https://auth.riotgames.com/userinfo", token = token)
                    id = user.getString("sub")
                    if (!Regex("^[0-9a-fA-F-]{36}$").matches(id)) throw StoreFailure("INVALID_ACCOUNT_ID")
                    val account = user.optJSONObject("acct")
                    riotId = (account?.optString("game_name") ?: "Riot account") +
                        (account?.optString("tag_line")?.takeIf { it.isNotBlank() }?.let { "#" + it } ?: "")
                    puuid = id
                }
                if (jwt == null) {
                    step = "ENTITLEMENT"
                    jwt = getJson(
                        "https://entitlements.auth.riotgames.com/api/token/v1",
                        method = "POST", token = token
                    ).getString("entitlements_token")
                    if (jwt.isBlank()) throw StoreFailure("NO_ENTITLEMENT")
                    entitlements = jwt
                }
                step = "CLIENT_VERSION"
                val version = getJson("https://valorant-api.com/v1/version")
                    .getJSONObject("data").getString("riotClientVersion")
                if (version.isBlank()) throw StoreFailure("NO_CLIENT_VERSION")
                // Read-only request to an unofficial VALORANT client endpoint.
                step = "STOREFRONT"
                val storefront = getJson("https://pd." + shard + ".a.pvp.net/store/v3/storefront/" + id,
                    method = "POST", token = token, entitlement = jwt, version = version)
                val layout = storefront.optJSONObject("SkinsPanelLayout")
                    ?: throw StoreFailure("STORE_FORMAT_CHANGED")
                val ids = layout.optJSONArray("SingleItemOffers")
                val detailed = layout.optJSONArray("SingleItemStoreOffers")
                val costs = mutableMapOf<String, Int>()
                if (detailed != null) for (i in 0 until detailed.length()) {
                    val entry = detailed.optJSONObject(i) ?: continue
                    val identifier = entry.optString("OfferID")
                    val vp = entry.optJSONObject("Cost")
                        ?.optInt("85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741", -1) ?: -1
                    if (identifier.isNotBlank() && vp >= 0) costs[identifier] = vp
                }
                val unique = LinkedHashSet<String>()
                if (ids != null) for (i in 0 until ids.length()) {
                    val v = ids.optString(i)
                    if (v.isNotBlank()) unique.add(v)
                }
                if (unique.isEmpty()) unique.addAll(costs.keys)
                if (unique.isEmpty()) throw StoreFailure("NO_OFFERS_IN_RESPONSE")
                val offers = unique.take(8).map { offerId ->
                    var name = "스킨 " + offerId.take(8)
                    var image: String? = null
                    try {
                        val meta = getJson("https://valorant-api.com/v1/weapons/skinlevels/" + offerId + "?language=ko-KR")
                            .optJSONObject("data")
                        name = meta?.optString("displayName")?.takeIf { it.isNotBlank() } ?: name
                        image = meta?.optString("displayIcon")?.takeIf { isAllowedMedia(it) }
                    } catch (_: Exception) {
                        // Public asset lookup can fail independently; never invent a price.
                    }
                    Offer(offerId, name, image, costs[offerId])
                }
                val remaining = layout.optInt("SingleItemOffersRemainingDurationInSeconds", -1)
                    .takeIf { it >= 0 }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    working = false
                    reload.isEnabled = true
                    lastSafeDiagnostic = "STOREFRONT/SUCCESS"
                    stateText.text = "실제 상점 응답 수신 · " + riotId +
                        " · " + offers.size + "개" +
                        (remaining?.let { " · 약 " + (it / 3600) + "시간 후 갱신" } ?: "")
                    renderStore(Store(offers, remaining))
                }
            } catch (failure: StoreFailure) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    working = false
                    reload.isEnabled = accessToken != null
                    lastSafeDiagnostic = step + "/" + failure.category +
                        (if (failure.status != 0) "/" + failure.status else "")
                    stateText.text = "연동 실패: " + step + " / " + failure.category +
                        (if (failure.status != 0) " (" + failure.status + ")" else "")
                    results.removeAllViews()
                    results.addView(label(
                        if (step == "STOREFRONT" && failure.category == "HTTP_ERROR/INVALID_HEADERS")
                            "서버가 요청 헤더를 거부했습니다. 로컬 헤더 형식 검사는 통과했으나 Android 플랫폼 또는 API 권한 지원 여부는 확인되지 않았습니다. 반복 조회로 해결된다는 보장은 없습니다."
                        else "로그인과 상점 API는 별도 권한입니다. 이 오류가 보이면 상점 조회에 성공한 것이 아닙니다.",
                        13f, faded
                    ))
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    working = false
                    reload.isEnabled = accessToken != null
                    lastSafeDiagnostic = step + "/NETWORK_OR_SCHEMA_ERROR"
                    stateText.text = "연동 실패: " + step + " / NETWORK_OR_SCHEMA_ERROR"
                    results.removeAllViews()
                }
            }
        }
    }

    private fun isAllowedMedia(src: String): Boolean = try {
        val u = URL(src)
        u.protocol == "https" && u.host == "media.valorant-api.com"
    } catch (_: Exception) { false }

    private fun renderStore(store: Store) {
        results.removeAllViews()
        for (offer in store.offers) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = panelBg(panel)
                setPadding(d(10), d(10), d(10), d(10))
            }
            val icon = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(android.R.drawable.ic_menu_gallery)
            }
            item.addView(icon, LinearLayout.LayoutParams(d(80), d(70)))
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(10), 0, 0, 0)
            }
            details.addView(label(offer.name, 13.5f, ink, true))
            details.addView(label(
                offer.vp?.let { it.toString() + " VP" } ?: "VP 가격 응답 없음",
                12.5f, if (offer.vp == null) faded else accent, offer.vp != null
            ))
            item.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            results.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(9) })
            val image = offer.image
            if (image != null) {
                executor.execute {
                    try {
                        val conn = URL(image).openConnection() as HttpsURLConnection
                        conn.connectTimeout = 9000
                        conn.readTimeout = 10000
                        conn.instanceFollowRedirects = false
                        try {
                            if (conn.responseCode == 200) {
                                val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                                if (bmp != null) runOnUiThread {
                                    if (!isFinishing && !isDestroyed) icon.setImageBitmap(bmp)
                                }
                            }
                        } finally { conn.disconnect() }
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun clearMemory() {
        accessToken = null
        entitlements = null
        puuid = null
        expiresAt = 0L
        authConsumed = false
        working = false
        lastSafeDiagnostic = "NOT_ATTEMPTED"
        dismissWebView()
    }

    override fun onDestroy() {
        clearMemory()
        executor.shutdownNow()
        super.onDestroy()
    }
}
