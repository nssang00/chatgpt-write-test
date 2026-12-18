package io.valdash.loginprobe

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONObject
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Public skin catalogue and local favourites; not a personal VALORANT storefront.
 * No Riot session/cookie/token transfer or internal game API calls.
 */
class CatalogActivity : Activity() {
    private data class Skin(val id: String, val name: String, val imageUrl: String?)
    private enum class Tab { CATALOG, SAVED, STORE }

    private val bg = Color.rgb(10, 16, 29)
    private val panel = Color.rgb(22, 32, 49)
    private val panelSoft = Color.rgb(29, 40, 57)
    private val text = Color.rgb(239, 244, 250)
    private val muted = Color.rgb(156, 171, 189)
    private val accent = Color.rgb(255, 70, 85)
    private val border = Color.rgb(49, 64, 83)

    private val work = Executors.newFixedThreadPool(4)
    private val memory = object : LruCache<String, Bitmap>(6 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val saved = mutableSetOf<String>()
    private val all = mutableListOf<Skin>()
    private val visible = mutableListOf<Skin>()
    private lateinit var adapter: SkinAdapter
    private lateinit var list: ListView
    private lateinit var search: EditText
    private lateinit var counter: TextView
    private lateinit var summary: TextView
    private lateinit var empty: TextView
    private lateinit var retry: Button
    private lateinit var storePanel: LinearLayout
    private lateinit var headerPanel: LinearLayout
    private lateinit var tabs: List<Button>
    private var active = Tab.CATALOG
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        saved.addAll(getSharedPreferences("skin_selection", MODE_PRIVATE)
            .getStringSet("selected", emptySet()) ?: emptySet())
        buildScreen()
        loadCatalogue()
    }

    private fun shape(color: Int, r: Int = 14, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = d(r).toFloat()
            if (stroke != null) setStroke(d(1), stroke)
        }

    private fun t(value: String, size: Float, color: Int = text, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = true
        }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(d(16), d(10), d(16), d(8))
        }
        setContentView(root)

        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(t("VAL DASH", 22f, text, true))
        brand.addView(t("SKIN COMPANION", 10f, muted))
        top.addView(brand, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(Button(this).apply {
            text = "Riot 계정"
            textSize = 11f
            isAllCaps = false
            setTextColor(this@CatalogActivity.text)
            background = shape(panelSoft, 12, border)
            setOnClickListener { startActivity(Intent(this@CatalogActivity, MainActivity::class.java)) }
        }, LinearLayout.LayoutParams(d(112), d(44)))
        root.addView(top)

        headerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(panel, 16, border)
            setPadding(d(14), d(12), d(14), d(12))
        }
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        line.addView(t("오늘의 상점", 15f, text, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(t("연동 대기", 11f, accent, true).apply {
            background = shape(Color.rgb(64, 35, 46), 8)
            setPadding(d(8), d(4), d(8), d(4))
        })
        headerPanel.addView(line)
        headerPanel.addView(t(
            "실제 상점 4개와 VP 가격은 아직 표시할 수 없어요. 계정 관리 사이트 로그인과 상점 API 권한은 별개입니다.",
            12f, muted
        ).apply { setPadding(0, d(7), 0, 0) })
        root.addView(headerPanel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(10) })

        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, d(14), 0, d(10))
        }
        tabs = listOf("도감", "관심 스킨", "내 상점").mapIndexed { i, title ->
            Button(this).apply {
                text = title
                textSize = 11.5f
                isAllCaps = false
                setOnClickListener { setTab(Tab.values()[i]) }
                tabRow.addView(this, LinearLayout.LayoutParams(0, d(41), 1f).apply {
                    if (i > 0) leftMargin = d(6)
                })
            }
        }
        root.addView(tabRow)

        search = EditText(this).apply {
            hint = "스킨 이름 검색"
            setSingleLine(true)
            textSize = 14f
            setTextColor(this@CatalogActivity.text)
            setHintTextColor(muted)
            background = shape(panelSoft, 12, border)
            setPadding(d(13), 0, d(12), 0)
        }
        root.addView(search, LinearLayout.LayoutParams(-1, d(46)))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val countRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, d(9), 0, d(5))
        }
        counter = t("도감을 불러오는 중...", 12f, muted)
        countRow.addView(counter, LinearLayout.LayoutParams(0, -2, 1f))
        retry = Button(this).apply {
            text = "새로고침"
            textSize = 11f
            isAllCaps = false
            setTextColor(this@CatalogActivity.text)
            background = shape(panelSoft, 10)
            setOnClickListener { loadCatalogue() }
        }
        countRow.addView(retry, LinearLayout.LayoutParams(d(82), d(36)))
        root.addView(countRow)

        val body = android.widget.FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        adapter = SkinAdapter()
        list = ListView(this).apply {
            adapter = this@CatalogActivity.adapter
            divider = null
            dividerHeight = d(7)
            setBackgroundColor(bg)
            clipToPadding = false
            setPadding(0, d(4), 0, d(6))
            cacheColorHint = bg
        }
        body.addView(list, android.widget.FrameLayout.LayoutParams(-1, -1))

        empty = t("스킨을 불러오는 중...", 13f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(d(22), d(20), d(22), d(20))
        }
        body.addView(empty, android.widget.FrameLayout.LayoutParams(-1, -1))
        list.emptyView = empty

        storePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            background = shape(panel, 16, border)
            setPadding(d(17), d(18), d(17), d(18))
        }
        val statusLine = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        statusLine.addView(t("내 일일 상점", 17f, text, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        statusLine.addView(t("미연동", 10.5f, accent, true).apply {
            background = shape(Color.rgb(64, 35, 46), 8)
            setPadding(d(9), d(4), d(9), d(4))
        })
        storePanel.addView(statusLine)
        storePanel.addView(t("아직 개인 상점 데이터를 조회할 수 없습니다.", 13f, text, true).apply {
            setPadding(0, d(14), 0, d(7))
        })
        storePanel.addView(t(
            "Riot 계정 페이지 로그인과 VALORANT 상점 API 접근 권한은 별개예요. 현재 앱에는 상점 데이터를 받을 수 있는 승인된 연동 수단이 없습니다.",
            12f, muted
        ))
        storePanel.addView(t(
            "• 실제 오늘의 스킨 4개: 확인 불가\n• VP 가격 · 남은 시간: 확인 불가\n• 임의의 상점 정보는 표시하지 않음",
            11.5f, muted
        ).apply {
            setPadding(0, d(15), 0, d(16))
            setLineSpacing(d(2).toFloat(), 1f)
        })
        storePanel.addView(Button(this).apply {
            text = "비공식 개인 상점 연동 실험"
            isAllCaps = false
            textSize = 12.5f
            setTextColor(Color.WHITE)
            background = shape(accent, 12)
            setOnClickListener {
                startActivity(Intent(this@CatalogActivity, ExperimentalStoreActivity::class.java))
            }
        }, LinearLayout.LayoutParams(-1, d(45)).apply { bottomMargin = d(10) })
        storePanel.addView(Button(this).apply {
            text = "공개 스킨 도감 보기"
            isAllCaps = false
            textSize = 12.5f
            setTextColor(Color.WHITE)
            background = shape(accent, 12)
            setOnClickListener { setTab(Tab.CATALOG) }
        }, LinearLayout.LayoutParams(-1, d(45)))
        storePanel.addView(t(
            "공개 도감은 내 계정 상점과 관계없는 스킨 정보입니다.",
            10f, muted
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, d(11), 0, 0)
        })
        body.addView(storePanel,
            android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        summary = t("공개 스킨 데이터: valorant-api.com  ·  내 기기에만 저장", 10.5f, muted)
        summary.gravity = Gravity.CENTER
        root.addView(summary, LinearLayout.LayoutParams(-1, d(30)))

        setTab(Tab.CATALOG)
    }

    private fun setTab(tab: Tab) {
        active = tab
        for ((index, button) in tabs.withIndex()) {
            val selected = index == tab.ordinal
            button.background = shape(if (selected) accent else panelSoft, 11,
                if (selected) null else border)
            button.setTextColor(if (selected) Color.WHITE else muted)
        }
        val isStore = tab == Tab.STORE
        headerPanel.visibility = if (isStore) View.GONE else View.VISIBLE
        summary.visibility = if (isStore) View.GONE else View.VISIBLE
        search.visibility = if (isStore) View.GONE else View.VISIBLE
        counter.visibility = if (isStore) View.GONE else View.VISIBLE
        retry.visibility = if (isStore) View.GONE else View.VISIBLE
        list.visibility = if (isStore) View.GONE else View.VISIBLE
        empty.visibility = if (isStore) View.GONE else View.VISIBLE
        storePanel.visibility = if (isStore) View.VISIBLE else View.GONE
        if (!isStore) updateList() else summary.text = "실제 상점 조회: 미지원 · 사용자의 로그인 세션을 전송하지 않음"
        if (isStore) (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(search.windowToken, 0)
    }

    private fun loadCatalogue() {
        if (loading) return
        loading = true
        if (::counter.isInitialized) counter.text = "공개 스킨 데이터를 불러오는 중..."
        if (::retry.isInitialized) retry.isEnabled = false
        work.execute {
            var errorMessage: String? = null
            var parsed: List<Skin> = emptyList()
            try {
                val connection = URL("https://valorant-api.com/v1/weapons/skins?language=ko-KR")
                    .openConnection() as HttpsURLConnection
                connection.connectTimeout = 12000
                connection.readTimeout = 20000
                connection.instanceFollowRedirects = false
                try {
                    if (connection.responseCode != 200) error("HTTP " + connection.responseCode)
                    val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val arr = JSONObject(payload).getJSONArray("data")
                    val result = ArrayList<Skin>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("uuid")
                        val name = o.optString("displayName")
                        if (id.isBlank() || name.isBlank()) continue
                        var img = o.optString("displayIcon")
                        if (img.isBlank() || img == "null") {
                            img = o.optJSONArray("chromas")?.optJSONObject(0)
                                ?.optString("displayIcon") ?: ""
                        }
                        result.add(Skin(id, name, img.takeIf { isTrustedImage(it) }))
                    }
                    parsed = result.sortedBy { it.name.lowercase(Locale.ROOT) }
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                errorMessage = e.javaClass.simpleName
            }
            val result = parsed
            val error = errorMessage
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                retry.isEnabled = true
                if (error != null) {
                    if (all.isEmpty()) empty.text = "공개 도감 연결에 실패했어요.\n네트워크를 확인하고 새로고침을 눌러주세요."
                    counter.text = "데이터 로드 실패 (" + error + ")"
                } else {
                    all.clear()
                    all.addAll(result)
                    updateList()
                }
            }
        }
    }

    private fun updateList() {
        if (!::adapter.isInitialized || !::counter.isInitialized) return
        if (active == Tab.STORE) return
        val term = if (::search.isInitialized) search.text.toString().trim() else ""
        visible.clear()
        visible.addAll(all.asSequence()
            .filter { active != Tab.SAVED || saved.contains(it.id) }
            .filter { term.isEmpty() || it.name.contains(term, ignoreCase = true) }
            .toList())
        adapter.notifyDataSetChanged()
        counter.text = if (active == Tab.SAVED)
            "관심 스킨 " + visible.size + "개  ·  전체 저장 " + saved.size + "개"
        else
            "공개 스킨 " + all.size + "개  ·  검색 결과 " + visible.size + "개"
        if (::empty.isInitialized) empty.text = when {
            loading -> "공개 스킨 데이터를 불러오는 중..."
            all.isEmpty() -> "공개 스킨 데이터가 아직 없습니다."
            active == Tab.SAVED -> "저장한 스킨이 없습니다.\n도감에서 마음에 드는 스킨을 저장해 보세요."
            else -> "검색 결과가 없습니다."
        }
        if (::summary.isInitialized) summary.text =
            "공개 도감 · Riot 계정별 상점 아님 · 관심 스킨 " + saved.size + "개"
    }

    private inner class Holder(
        val title: TextView, val subtitle: TextView,
        val image: ImageView, val action: Button
    )

    private inner class SkinAdapter : BaseAdapter() {
        override fun getCount(): Int = visible.size
        override fun getItem(position: Int): Any = visible[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view: View
            val h: Holder
            if (convertView == null) {
                val row = LinearLayout(this@CatalogActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = shape(panel, 14, border)
                    setPadding(d(9), d(8), d(8), d(8))
                    minimumHeight = d(84)
                }
                val image = ImageView(this@CatalogActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(d(3), d(4), d(3), d(4))
                    background = shape(panelSoft, 10)
                }
                row.addView(image, LinearLayout.LayoutParams(d(72), d(64)))
                val texts = LinearLayout(this@CatalogActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(d(10), 0, d(4), 0)
                }
                val name = t("", 14f, text, true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                texts.addView(name)
                val sub = t("공개 스킨 · 가격 미제공", 10.5f, muted).apply {
                    setPadding(0, d(4), 0, 0)
                }
                texts.addView(sub)
                row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                val button = Button(this@CatalogActivity).apply {
                    textSize = 11f
                    isAllCaps = false
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                }
                row.addView(button, LinearLayout.LayoutParams(d(67), d(38)))
                h = Holder(name, sub, image, button)
                row.tag = h
                view = row
            } else {
                view = convertView
                h = view.tag as Holder
            }

            val item = visible[position]
            h.title.text = item.name
            val isSaved = saved.contains(item.id)
            h.action.text = if (isSaved) "저장됨" else "＋ 저장"
            h.action.setTextColor(if (isSaved) Color.WHITE else text)
            h.action.background = shape(if (isSaved) accent else panelSoft, 10)
            h.action.setOnClickListener {
                if (!saved.add(item.id)) saved.remove(item.id)
                getSharedPreferences("skin_selection", MODE_PRIVATE).edit()
                    .putStringSet("selected", saved.toSet()).apply()
                updateList()
            }
            h.image.tag = item.imageUrl
            h.image.setImageDrawable(null)
            val url = item.imageUrl
            if (url != null) {
                val cached = memory.get(url)
                if (cached != null) {
                    h.image.setImageBitmap(cached)
                } else {
                    h.image.setImageResource(android.R.drawable.ic_menu_gallery)
                    fetchImage(url, h.image)
                }
            } else {
                h.image.setImageResource(android.R.drawable.ic_menu_gallery)
            }
            return view
        }
    }

    private fun isTrustedImage(source: String): Boolean = try {
        val u = URL(source)
        u.protocol == "https" && u.host.equals("media.valorant-api.com", ignoreCase = true)
    } catch (_: Exception) { false }

    private fun fetchImage(url: String, image: ImageView) {
        work.execute {
            if (!isTrustedImage(url)) return@execute
            var bitmap: Bitmap? = null
            try {
                val conn = URL(url).openConnection() as HttpsURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 11000
                conn.instanceFollowRedirects = false
                try {
                    if (conn.responseCode == 200) {
                        val options = BitmapFactory.Options().apply { inSampleSize = 2 }
                        bitmap = conn.inputStream.use { BitmapFactory.decodeStream(it, null, options) }
                    }
                } finally { conn.disconnect() }
            } catch (_: Exception) {
                // Keep a neutral placeholder if the artwork is missing or unavailable.
            }
            val got = bitmap
            if (got != null) {
                synchronized(memory) { memory.put(url, got) }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && image.tag == url) image.setImageBitmap(got)
                }
            }
        }
    }

    private fun d(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        work.shutdownNow()
        super.onDestroy()
    }
}
