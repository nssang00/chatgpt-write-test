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
    // Owned by the UI thread. The worker updates an immutable local snapshot.
    private var accountSession: AccountSession? = null
    private var working = false
    private var lastSafeDiagnostic = "NOT_ATTEMPTED"
    private val debug = DebugTrace().apply { reset() }
    private lateinit var logStatus: TextView
    private var pendingExport: String? = null

    private data class Offer(val id: String, val name: String, val image: String?, val vp: Int?, val night: Boolean = false, val originalVp: Int? = null, val discount: Int? = null)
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
                "VAL DASH 진단", "VAL_DASH_v1.4.3: " + lastSafeDiagnostic
            ))
            android.widget.Toast.makeText(
                this, "오류 코드만 복사했습니다.", android.widget.Toast.LENGTH_SHORT
            ).show()
        }, LinearLayout.LayoutParams(-1, d(40)).apply { bottomMargin = d(10) })

        root.addView(action("종합 디버그 로그 저장") { saveDebug(manual = true) }, LinearLayout.LayoutParams(-1, d(40)))
        logStatus = label("조회 완료 또는 실패 시 Download/VALDASH에 자동 저장", 11.5f, faded)
        root.addView(logStatus)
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

    private fun saveDebug(manual: Boolean = false) {
        val text = debug.snapshot()
        val path = DebugLogExport.save(this, text)
        if (path != null) {
            logStatus.text = "로그 저장 완료: " + path
        } else {
            logStatus.text = "자동 저장 실패 또는 미지원. 로그 저장 버튼으로 위치를 선택하세요."
            if (manual) {
                pendingExport = text
                try {
                    startActivityForResult(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TITLE, DebugLogExport.filename())
                    }, 741)
                } catch (_: Exception) { pendingExport = null }
            }
        }
    }

    @Deprecated("Legacy result callback for API 26 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 741) return
        val text = pendingExport
        pendingExport = null
        val uri = data?.data
        if (resultCode != RESULT_OK || text == null || uri == null) return
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                ?: throw java.io.IOException("Cannot open destination")
            logStatus.text = "선택한 위치에 로그 저장 완료"
        } catch (_: Exception) { logStatus.text = "로그 저장 실패. 다시 시도해 주세요." }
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
        debug.reset()
        debug.record("AUTH_START selected_shard=" + currentShard() + " android_sdk=" + android.os.Build.VERSION.SDK_INT + " android_release=" + DebugTrace.safeOs(android.os.Build.VERSION.RELEASE ?: ""))
        debug.record("AUTH_CONFIGURATION existing_web_oauth response_type=token_id_token requested_scope=account_openid nonce_present=true")
        logStatus.text = "진단 수집 중..."
        regionSpinner.isEnabled = false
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
                if (request.isForMainFrame && interceptRedirect(target)) return true
                return request.url.scheme != "https"
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                debug.authPage(Uri.parse(url).host)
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
                    debug.record("AUTH_WEB_HTTP_ERROR status=" + response.statusCode)
                    stateText.text = "Riot 인증 페이지 HTTP " + response.statusCode
                    saveDebug()
                }
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                debug.record("AUTH_WEB_SSL_ERROR code=" + error.primaryError)
                stateText.text = "SSL 인증서 오류 — 연결 중단"
                saveDebug()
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
            regionSpinner.isEnabled = true
            lastSafeDiagnostic = "AUTH_CALLBACK/" + category
            stateText.text = if (errorCode != null) {
                "Riot 인증 오류: " + category + "\n" + oauthErrorHint(category)
            } else {
                "인증 완료 주소 도착, 유효한 액세스 토큰 없음 (NO_ACCESS_TOKEN)"
            }
            debug.record("AUTH_CALLBACK failure_category=" + category)
            dismissWebView()
            saveDebug()
            return true
        }
        authConsumed = true
        lastSafeDiagnostic = "TOKEN_RECEIVED"
        val seconds = fields["expires_in"]?.toLongOrNull()?.coerceIn(60, 86400) ?: 1800L
        debug.record("AUTH_CALLBACK success access_format=" + DebugTrace.tokenFormat(token) +
            " id_token_present=" + !fields["id_token"].isNullOrBlank() + " scope_field_present=" + fields.containsKey("scope") +
            " expires_in_field_present=" + fields.containsKey("expires_in") + " effective_ttl_seconds=" + seconds)
        accountSession = AccountSession(token, System.currentTimeMillis() + seconds * 1000L,
            selectedShard = currentShard())
        dismissWebView()
        stateText.text = "Riot 인증 결과 수신 · 계정/Entitlements 확인 중"
        working = false // Transfer ownership from the WebView to the single store request.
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

    private val jsonApi = RiotJsonApi(
        debug = debug,
        androidRelease = { android.os.Build.VERSION.RELEASE ?: "Unknown" }
    )

    private fun getJson(
        endpoint: String, method: String = "GET",
        token: String? = null, entitlement: String? = null,
        version: String? = null
    ): JSONObject = jsonApi.getJson(endpoint, method, token, entitlement, version)

    private fun loadStore() {
        if (working) return
        val initialSession = accountSession
        if (initialSession == null || initialSession.accessToken.isEmpty() || initialSession.isExpired(System.currentTimeMillis())) {
            clearMemory()
            lastSafeDiagnostic = "SESSION_EXPIRED_OR_MISSING"
            debug.record("SESSION_EXPIRED_OR_MISSING")
            saveDebug()
            stateText.text = "인증 세션 없음 또는 만료. 다시 연결해 주세요."
            reload.isEnabled = false
            return
        }
        val token = initialSession.accessToken
        working = true
        reload.isEnabled = false
        val shard = initialSession.selectedShard
        debug.record("STORE_START shard=" + shard + " account_cached=" + (initialSession.puuid != null) + " entitlement_cached=" + (initialSession.entitlements != null))
        stateText.text = "개인 상점 API 요청 중 (" + shard.uppercase(Locale.ROOT) + ")"
        executor.execute {
            var step = "ACCOUNT"
            var safePublicVersion = "UNAVAILABLE"
            var snapshot = initialSession
            try {
                var id = snapshot.puuid
                var jwt = snapshot.entitlements
                if (id == null) {
                    val user = getJson("https://auth.riotgames.com/userinfo", token = token)
                    id = user.getString("sub")
                    if (!Regex("^[0-9a-fA-F-]{36}$").matches(id)) throw StoreFailure("INVALID_ACCOUNT_ID")
                    val account = user.optJSONObject("acct")
                    val name = (account?.optString("game_name") ?: "Riot account") +
                        (account?.optString("tag_line")?.takeIf { it.isNotBlank() }?.let { "#" + it } ?: "")
                    // Optional account metadata only. Do not infer game shard from region.
                    val region = user.opt("region") as? String
                    snapshot = snapshot.withAccount(id, name, RouteObservation.safeRegion(region))
                    debug.record("ACCOUNT_VALID region_observation=" + (snapshot.reportedRegion ?: "NOT_PROVIDED"))
                }
                if (jwt == null) {
                    step = "ENTITLEMENT"
                    jwt = getJson(
                        "https://entitlements.auth.riotgames.com/api/token/v1",
                        method = "POST", token = token
                    ).getString("entitlements_token")
                    if (jwt.isBlank()) throw StoreFailure("NO_ENTITLEMENT")
                    snapshot = snapshot.withEntitlements(jwt)
                    debug.record("ENTITLEMENT_RECEIVED format=" + DebugTrace.tokenFormat(jwt))
                }
                step = "CLIENT_VERSION"
                val version = getJson("https://valorant-api.com/v1/version")
                    .getJSONObject("data").getString("riotClientVersion")
                if (version.isBlank()) throw StoreFailure("NO_CLIENT_VERSION")
                safePublicVersion = SafeHeaderDiagnostic.publicVersion(version)
                snapshot = snapshot.withPublicVersion(safePublicVersion)
                debug.record("CLIENT_VERSION_OBSERVED value=" + DebugTrace.safeVersion(version) + " geo_verification=NOT_PERFORMED")
                // Read-only request to an unofficial VALORANT client endpoint.
                step = "STOREFRONT"
                // Snapshot the existing values for this user-initiated request only.
                val storefront = jsonApi.storefront(shard, id, token, jwt, version)
                val layout = storefront.optJSONObject("SkinsPanelLayout")
                    ?: throw StoreFailure("STORE_FORMAT_CHANGED")
                val daily = StorePayload.daily(layout)
                if (daily.isEmpty()) throw StoreFailure("NO_OFFERS_IN_RESPONSE")
                val night = StorePayload.nightMarket(storefront)
                val catalog = skinCatalog()
                fun resolve(offer: ParsedOffer, nightMarket: Boolean): Offer {
                    val meta = catalog[offer.skinId]
                    val name = meta?.optString("displayName")?.takeIf { it.isNotBlank() } ?: "스킨 " + offer.skinId.take(8)
                    val image = meta?.optString("displayIcon")?.takeIf { isAllowedMedia(it) }
                    return Offer(offer.skinId, name, image, offer.vp, nightMarket, offer.originalVp, offer.discount)
                }
                val offers = daily.map { resolve(it, false) } + night.map { resolve(it, true) }
                val remaining = layout.optInt("SingleItemOffersRemainingDurationInSeconds", -1)
                    .takeIf { it >= 0 }
                runOnUiThread {
                    if (isFinishing || isDestroyed || accountSession !== initialSession) return@runOnUiThread
                    accountSession = snapshot
                    working = false
                    reload.isEnabled = true
                    lastSafeDiagnostic = "STOREFRONT/SUCCESS"
                    stateText.text = "실제 상점 응답 수신 · " + snapshot.riotId +
                        " · " + offers.size + "개" +
                        (remaining?.let { " · 약 " + (it / 3600) + "시간 후 갱신" } ?: "")
                    debug.record("STORE_SUCCESS offer_count=" + offers.size)
                    saveDebug()
                    renderStore(Store(offers, remaining))
                }
            } catch (failure: StoreFailure) {
                debug.failure(step, failure)
                debug.record("STORE_FAILURE stage=" + step + " status=" + failure.status + " session_ended=" + failure.endsSession())
                runOnUiThread {
                    if (isFinishing || isDestroyed || accountSession !== initialSession) return@runOnUiThread
                    working = false
                    val sessionEnded = failure.endsSession()
                    if (sessionEnded) clearMemory() else accountSession = snapshot
                    reload.isEnabled = !sessionEnded && accountSession != null
                    lastSafeDiagnostic = step + "/" + failure.category +
                        (if (failure.status != 0) "/" + failure.status else "") +
                        (if (step == "STOREFRONT" && failure.status != 0)
                            "\nERROR_BODY_SHAPE=" + failure.errorShape +
                            "\nERROR_MESSAGE_FIELD=" + (if (failure.messagePresent) "PRESENT" else "NOT_OBSERVED") else "") +
                        (if (step == "STOREFRONT" && failure.category == "HTTP_ERROR/INVALID_HEADERS")
                            "\nSERVER_NAMED_HEADERS=" + (failure.namedHeaders.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "NOT_PROVIDED") +
                            "\nPUBLIC_CLIENT_VERSION=" + safePublicVersion +
                            "\nSELECTED_SHARD=" + shard +
                            "\nUSERINFO_REGION=" + (snapshot.reportedRegion ?: "NOT_PROVIDED") +
                            "\nGEO_VERIFICATION=NOT_PERFORMED" else "")
                    stateText.text = "연동 실패: " + step + " / " + failure.category +
                        (if (failure.status != 0) " (" + failure.status + ")" else "")
                    results.removeAllViews()
                    results.addView(label(
                        if (step == "STOREFRONT" && failure.category == "HTTP_ERROR/INVALID_HEADERS")
                            "서버가 요청 헤더를 거부했습니다.\n서버가 명시한 헤더: " + (failure.namedHeaders.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "확인되지 않음") + "\n응답 분석 상태: " + failure.errorShape + "\n오류 메시지 필드: " + (if (failure.messagePresent) "있음" else "미관찰") + "\n공개 버전 API 값: " + safePublicVersion + "\n선택한 서버: " + shard + "\n계정 응답의 지역: " + (snapshot.reportedRegion ?: "미제공") + "\nGeo 서버 검증: 수행하지 않음\n서버 허용 조건은 확인되지 않았습니다. 현재 앱의 인증 세션을 종료했습니다."
                        else if (sessionEnded) "서버가 인증 또는 접근을 거부했습니다. 현재 앱의 인증 세션을 종료했습니다. 상점 조회 성공이 아닙니다."
                        else "로그인과 상점 API는 별도 권한입니다. 이 오류가 보이면 상점 조회에 성공한 것이 아닙니다.",
                        13f, faded
                    ))
                    saveDebug()
                }
            } catch (error: Exception) {
                debug.failure(step, error)
                debug.record("STORE_FAILURE stage=" + step + " category=NETWORK_OR_SCHEMA_ERROR")
                runOnUiThread {
                    if (isFinishing || isDestroyed || accountSession !== initialSession) return@runOnUiThread
                    accountSession = snapshot
                    working = false
                    reload.isEnabled = accountSession != null
                    lastSafeDiagnostic = step + "/NETWORK_OR_SCHEMA_ERROR"
                    stateText.text = "연동 실패: " + step + " / NETWORK_OR_SCHEMA_ERROR"
                    results.removeAllViews()
                    saveDebug()
                }
            }
        }
    }

    // Worker-thread only, public metadata; no account identifiers or credentials.
    private var cachedCatalog = emptyMap<String, JSONObject>()
    private var catalogAt = 0L
    private fun skinCatalog(): Map<String, JSONObject> {
        val now = android.os.SystemClock.elapsedRealtime()
        if (cachedCatalog.isNotEmpty() && now - catalogAt < 86400000L) return cachedCatalog
        try {
            val arr = getJson("https://valorant-api.com/v1/weapons/skinlevels?language=ko-KR").getJSONArray("data")
            val fresh = mutableMapOf<String, JSONObject>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = item.optString("uuid").lowercase(Locale.ROOT)
                if (key.isNotBlank()) fresh[key] = item
            }
            if (fresh.isNotEmpty()) { cachedCatalog = fresh; catalogAt = now }
        } catch (_: Exception) { /* keep last known public metadata */ }
        return cachedCatalog
    }

    private fun isAllowedMedia(src: String): Boolean = try {
        val u = URL(src)
        u.protocol == "https" && u.host == "media.valorant-api.com"
    } catch (_: Exception) { false }

    private fun renderStore(store: Store) {
        results.removeAllViews()
        var lastNight: Boolean? = null
        for (offer in store.offers) {
            if (lastNight != offer.night) {
                results.addView(label(if (offer.night) "야시장" else "일일 상점", 16f, ink, true))
                lastNight = offer.night
            }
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
            if (offer.night && offer.originalVp != null) details.addView(label("정가 " + offer.originalVp + " VP" + (offer.discount?.let { " · 할인 " + it + "%" } ?: ""), 11f, faded))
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
        accountSession = null
        if (::regionSpinner.isInitialized) regionSpinner.isEnabled = true
        nonce = ""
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
