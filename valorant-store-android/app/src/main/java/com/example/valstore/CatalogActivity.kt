package com.example.valstore

import android.os.Bundle
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.text.Editable
import android.text.TextWatcher
import androidx.appcompat.app.AppCompatActivity
import coil.load
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Public catalogue only. No account token or private API access. */
class CatalogActivity : AppCompatActivity() {
    private data class Skin(val id: String, val name: String, val weapon: String, val icon: String)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs by lazy { getSharedPreferences("public_favorites", Context.MODE_PRIVATE) }
    private val favorites = mutableSetOf<String>()
    private var skins = emptyList<Skin>()
    private var savedOnly = false
    private var weapon = "전체"
    private lateinit var query: EditText
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var adapter: SkinAdapter
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float = 15f) = TextView(this).apply {
        this.text = value; textSize = size; setTextColor(Color.WHITE)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        favorites.addAll(prefs.getStringSet("ids", emptySet()).orEmpty())
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(12))
            setBackgroundColor(Color.rgb(15, 25, 35)); fitsSystemWindows = true
        }
        setContentView(root)
        root.addView(text("VAL DASH · 스킨 도감", 23f))
        val tabs = LinearLayout(this)
        fun tab(label: String, action: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; setOnClickListener { action() }
        }
        tabs.addView(tab("상점") { finish() }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(tab("전체") { savedOnly = false; filter() }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(tab("관심") { savedOnly = true; filter() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tabs)
        query = EditText(this).apply { hint = "스킨 이름 검색"; setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY) }
        root.addView(query)
        val spinner = Spinner(this)
        root.addView(spinner)
        status = text("공개 카탈로그 불러오는 중", 13f)
        root.addView(status)
        root.addView(tab("새로고침") { load(spinner) })
        list = ListView(this)
        adapter = SkinAdapter()
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filter() }
            override fun afterTextChanged(s: Editable?) {}
        })
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                weapon = parent?.getItemAtPosition(position)?.toString() ?: "전체"; filter()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        load(spinner)
    }
    private var loading = false
    private fun load(spinner: Spinner) {
        if (loading) return
        loading = true
        status.text = "공개 카탈로그 불러오는 중"
        scope.launch {
            try {
                skins = withContext(Dispatchers.IO) {
                    val request = Request.Builder().url("https://valorant-api.com/v1/weapons?language=ko-KR")
                        .header("Accept", "application/json").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP " + response.code)
                        val data = JSONObject(response.body?.string().orEmpty()).getJSONArray("data")
                        val result = mutableListOf<Skin>()
                        for (i in 0 until data.length()) {
                            val gun = data.getJSONObject(i)
                            val name = gun.optString("displayName")
                            val entries = gun.optJSONArray("skins") ?: continue
                            for (j in 0 until entries.length()) {
                                val item = entries.getJSONObject(j)
                                val id = item.optString("uuid")
                                if (id.isBlank()) continue
                                val raw = item.optString("displayIcon")
                                val uri = android.net.Uri.parse(raw)
                                val icon = raw.takeIf { uri.scheme == "https" && uri.host == "media.valorant-api.com" }.orEmpty()
                                result.add(Skin(id, item.optString("displayName"), name, icon))
                            }
                        }
                        result.distinctBy { it.id }.sortedBy { it.name }
                    }
                }
                val choices = listOf("전체") + skins.map { it.weapon }.distinct().sorted()
                spinner.adapter = ArrayAdapter(this@CatalogActivity, android.R.layout.simple_spinner_dropdown_item, choices)
                weapon = "전체"; filter()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status.text = "공개 카탈로그 조회 실패 · 새로고침을 눌러 주세요." }
            finally { loading = false }
        }
    }
    private fun filter() {
        val q = query.text.toString().trim().lowercase(Locale.ROOT)
        adapter.items = skins.filter {
            (!savedOnly || it.id in favorites) && (weapon == "전체" || it.weapon == weapon) &&
                (q.isEmpty() || it.name.lowercase(Locale.ROOT).contains(q))
        }
        adapter.notifyDataSetChanged()
        status.text = (if (savedOnly) "관심 스킨" else "스킨") + " " + adapter.items.size + "개"
    }
    private inner class SkinAdapter : BaseAdapter() {
        var items = emptyList<Skin>()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = getItem(position)
            val row = LinearLayout(this@CatalogActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(8), dp(6), dp(8))
            }
            val image = ImageView(this@CatalogActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (item.icon.isBlank()) setImageResource(R.drawable.ic_skin_placeholder)
                else load(item.icon) { placeholder(R.drawable.ic_skin_placeholder); error(R.drawable.ic_skin_placeholder) }
            }
            row.addView(image, LinearLayout.LayoutParams(dp(90), dp(56)))
            row.addView(text(item.name + "\n" + item.weapon, 14f), LinearLayout.LayoutParams(0, -2, 1f))
            val heart = Button(this@CatalogActivity).apply {
                text = if (item.id in favorites) "♥" else "♡"
                contentDescription = "관심 스킨 변경"
                setOnClickListener {
                    if (!favorites.add(item.id)) favorites.remove(item.id)
                    prefs.edit().putStringSet("ids", favorites.toSet()).apply()
                    filter()
                }
            }
            row.addView(heart, LinearLayout.LayoutParams(dp(56), -2))
            return row
        }
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
