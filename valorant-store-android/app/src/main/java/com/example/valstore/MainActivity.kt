package com.example.valstore

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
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
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var btnLogin: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvAccount: TextView
    private lateinit var tvVp: TextView
    private lateinit var tvRp: TextView
    private lateinit var tvReset: TextView
    private lateinit var offersContainer: LinearLayout
    private lateinit var tvEmptyOffers: TextView
    private lateinit var tvError: TextView

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var countdownJob: Job? = null
    private var loading = false

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val url = result.data?.getStringExtra(LoginWebViewActivity.EXTRA_REDIRECT_URL)
            when {
                result.resultCode == RESULT_OK && !url.isNullOrBlank() -> handleRedirectUrl(url)
                result.resultCode == RESULT_OK -> showError("로그인 결과에서 리다이렉트 주소를 받지 못했습니다.")
                else -> tvStatus.text = "로그인이 취소되었습니다."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        btnLogin.setOnClickListener { openRiotLogin() }
        findViewById<Button>(R.id.btnCatalog).setOnClickListener { startActivity(Intent(this, CatalogActivity::class.java)) }
    }

    private fun bindViews() {
        btnLogin = findViewById(R.id.btnLogin)
        tvStatus = findViewById(R.id.tvStatus)
        tvAccount = findViewById(R.id.tvAccount)
        tvVp = findViewById(R.id.tvVp)
        tvRp = findViewById(R.id.tvRp)
        tvReset = findViewById(R.id.tvReset)
        offersContainer = findViewById(R.id.offersContainer)
        tvEmptyOffers = findViewById(R.id.tvEmptyOffers)
        tvError = findViewById(R.id.tvError)
    }

    private fun openRiotLogin() {
        if (loading) return
        loginLauncher.launch(Intent(this, LoginWebViewActivity::class.java))
    }

    private fun handleRedirectUrl(url: String) {
        val tokens = RiotStoreApi.parseRedirectUrl(url)
        if (tokens == null) {
            showError("로그인 응답에서 access_token을 찾지 못했습니다. 다시 시도해 주세요.")
            return
        }
        loadStore(tokens)
    }

    private fun loadStore(tokens: RiotTokens) {
        if (loading) return
        setLoading(true)
        hideError()
        countdownJob?.cancel()
        offersContainer.removeAllViews()
        tvEmptyOffers.visibility = View.GONE
        tvReset.text = getString(R.string.reset_placeholder)
        tvStatus.text = "상점 정보를 불러오는 중..."

        mainScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    RiotStoreApi.fetchStoreSummary(tokens)
                }
                bindSummary(summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvStatus.text = "조회에 실패했습니다. 아래 오류 메시지를 확인해 주세요."
                showError("상점 조회 실패: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                setLoading(false)
            }
        }
    }

    private fun bindSummary(summary: StoreSummary) {
        tvAccount.text = "계정: ${summary.account.displayName}"
        tvVp.text = "VP: ${formatNumber(summary.vp)}"
        tvRp.text = "RP: ${formatNumber(summary.rp)}"
        tvStatus.text = "${summary.account.region} 서버 (${summary.account.shard}) · 오늘의 상점을 불러왔습니다."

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

                val iconUrl = offer.iconUrl.trim()
                if (iconUrl.isEmpty()) {
                    iconView.setImageResource(R.drawable.ic_skin_placeholder)
                    iconView.contentDescription = getString(R.string.offer_icon_placeholder_desc)
                } else {
                    iconView.contentDescription = getString(R.string.offer_icon_desc, offer.name)
                    iconView.load(iconUrl) {
                        crossfade(true)
                        placeholder(R.drawable.ic_skin_placeholder)
                        error(R.drawable.ic_skin_placeholder)
                        fallback(R.drawable.ic_skin_placeholder)
                    }
                }
                offersContainer.addView(row)
            }
        }

        startCountdown(summary.resetSeconds)

        if (summary.walletError != null) {
            showError("상점은 불러왔지만 지갑 잔액 조회에 실패했습니다: ${summary.walletError}")
        }
    }

    private fun startCountdown(remainingSeconds: Long) {
        countdownJob?.cancel()
        if (remainingSeconds <= 0L) {
            tvReset.text = "초기화까지: 정보 없음"
            return
        }
        val endAt = SystemClock.elapsedRealtime() + remainingSeconds * 1000L
        countdownJob = mainScope.launch {
            while (isActive) {
                val remain = (endAt - SystemClock.elapsedRealtime()) / 1000L
                if (remain <= 0L) {
                    tvReset.text = "초기화까지: 곧 초기화"
                    break
                }
                tvReset.text = "초기화까지: ${formatDuration(remain)}"
                delay(1000L)
            }
        }
    }

    private fun setLoading(value: Boolean) {
        loading = value
        btnLogin.isEnabled = !value
        btnLogin.text = getString(if (value) R.string.btn_loading else R.string.btn_login)
    }

    private fun showError(message: String) {
        tvError.text = message
        tvError.visibility = View.VISIBLE
    }

    private fun hideError() {
        tvError.visibility = View.GONE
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        countdownJob?.cancel()
        mainScope.cancel()
        super.onDestroy()
    }
}
