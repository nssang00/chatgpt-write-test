package com.example.valstore

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity

/**
 * 라이엇 로그인 페이지를 앱 안의 WebView로 열고,
 * redirect_uri(…/opt_in)로 돌아오는 순간 주소에서 토큰을 꺼내 MainActivity에 돌려준다.
 */
class LoginWebViewActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var handled = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(R.layout.activity_login)

        webView = findViewById(R.id.loginWebView)
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString()
                if (url != null && handleRedirect(url)) return true
                return false
            }

            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url != null && handleRedirect(url)) return true
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null && handleRedirect(url)) return
                super.onPageStarted(view, url, favicon)
            }
        }
        webView.webChromeClient = WebChromeClient()

        findViewById<ImageButton>(R.id.btnCloseLogin).setOnClickListener {
            finishWithCancel()
        }

        if (savedInstanceState != null && webView.restoreState(savedInstanceState) != null) {
            // The active page was restored.
        } else if (intent.getBooleanExtra(EXTRA_FRESH_LOGIN, false)) {
            CookieManager.getInstance().removeAllCookies {
                CookieManager.getInstance().flush()
                if (!isFinishing && !isDestroyed) webView.loadUrl(RiotStoreApi.LOGIN_URL)
            }
        } else {
            webView.loadUrl(RiotStoreApi.LOGIN_URL)
        }
    }

    /** 로그인 완료 주소면 결과를 담아 WebView를 닫는다. */
    private fun handleRedirect(url: String): Boolean {
        if (handled) return true
        if (!RiotStoreApi.isRedirectUrl(url)) return false
        handled = true
        CookieManager.getInstance().flush()
        val data = Intent().putExtra(EXTRA_REDIRECT_URL, url)
            .putExtra(EXTRA_EXPECTED_ACCOUNT, intent.getStringExtra(EXTRA_EXPECTED_ACCOUNT))
        setResult(RESULT_OK, data)
        finish()
        return true
    }

    private fun finishWithCancel() {
        setResult(RESULT_CANCELED)
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            finishWithCancel()
        }
    }

    companion object {
        const val EXTRA_REDIRECT_URL = "extra_redirect_url"
        const val EXTRA_EXPECTED_ACCOUNT = "extra_expected_account"
        const val EXTRA_FRESH_LOGIN = "extra_fresh_login"
    }
}

