package com.example.valstore

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import coil.load
import kotlinx.coroutines.*

class CatalogActivity : AppCompatActivity() {
    private lateinit var grid: GridView
    private lateinit var query: EditText
    private lateinit var category: Spinner
    private lateinit var weapon: Spinner
    private lateinit var tier: Spinner
    private lateinit var onlyFavorites: CheckBox
    private lateinit var status: TextView
    private var all = emptyList<CatalogItem>()
    private var visible = emptyList<CatalogItem>()
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs by lazy { getSharedPreferences("catalog_" + (intent.getStringExtra("scope") ?: "guest"), MODE_PRIVATE) }
    private var favorites = mutableSetOf<String>()
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(label: String, size: Float = 14f) = TextView(this).apply {
        text = label; textSize = size; setTextColor(getColor(R.color.valorant_offwhite))
    }
    private fun spinner() = Spinner(this)
    private fun populate(view: Spinner, labels: List<String>) {
        view.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
    }
    private fun listen(view: Spinner, onSelect: () -> Unit) {
        view.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) { onSelect() }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        favorites = prefs.getStringSet("favorites", emptySet()).orEmpty().toMutableSet()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)); fitsSystemWindows = true; setBackgroundColor(getColor(R.color.valorant_dark)) }
        val top = LinearLayout(this)
        top.addView(Button(this).apply { text = "뒤로"; setOnClickListener { finish() } })
        top.addView(text("스킨 · 아이템 도감", 21f), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(Button(this).apply { text = "갱신"; setOnClickListener { load(true) } })
        root.addView(top)
        category = spinner(); populate(category, PublicCatalog.categories.keys.toList()); root.addView(category)
        query = EditText(this).apply { hint = "이름 검색"; isSingleLine = true }; root.addView(query)
        val filters = LinearLayout(this)
        weapon = spinner(); tier = spinner()
        filters.addView(weapon, LinearLayout.LayoutParams(0, -2, 1f)); filters.addView(tier, LinearLayout.LayoutParams(0, -2, 1f)); root.addView(filters)
        onlyFavorites = CheckBox(this).apply { text = "즐겨찾기만" }; root.addView(onlyFavorites)
        status = text(""); root.addView(status)
        grid = GridView(this).apply { numColumns = 2; horizontalSpacing = dp(8); verticalSpacing = dp(8); stretchMode = GridView.STRETCH_COLUMN_WIDTH }
        root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f)); setContentView(root)
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = visible[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val item = visible[position]
                return LinearLayout(this@CatalogActivity).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)); setBackgroundResource(R.drawable.bg_offer_card)
                    addView(ImageView(this@CatalogActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = item.name; load(item.image.ifBlank { null }) }, LinearLayout.LayoutParams(-1, dp(100)))
                    addView(text((if (item.id in favorites) "★ " else "") + item.name).apply { maxLines = 2; minLines = 2 })
                    addView(text(listOf(item.weapon, item.tier).filter(String::isNotBlank).joinToString(" · "), 11f))
                }
            }
        }
        grid.setOnItemClickListener { _, _, position, _ -> detail(visible[position]) }
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { filter() }
        })
        onlyFavorites.setOnCheckedChangeListener { _, _ -> filter() }
        listen(weapon) { filter() }; listen(tier) { filter() }; listen(category) { load(false) }
    }
    private fun load(refresh: Boolean) {
        job?.cancel()
        val selected = category.selectedItem?.toString() ?: return
        all = emptyList(); filter(); status.text = "불러오는 중…"
        job = scope.launch {
            try {
                all = withContext(Dispatchers.IO) { PublicCatalog.load(selected, refresh) }
                populate(weapon, listOf("모든 무기") + all.map { it.weapon }.filter(String::isNotBlank).distinct().sorted())
                populate(tier, listOf("모든 등급") + all.map { it.tier }.filter(String::isNotBlank).distinct().sorted())
                filter()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status.text = "도감 조회 실패 · 갱신으로 다시 시도하세요." }
        }
    }
    private fun filter() {
        val q = query.text.toString().trim()
        visible = all.filter { item ->
            (q.isBlank() || item.name.contains(q, true) || item.weapon.contains(q, true)) &&
                (weapon.selectedItemPosition <= 0 || weapon.selectedItem == item.weapon) &&
                (tier.selectedItemPosition <= 0 || tier.selectedItem == item.tier) &&
                (!onlyFavorites.isChecked || item.id in favorites)
        }
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
        status.text = "${visible.size}개 / ${all.size}개"
    }
    private fun detail(item: CatalogItem) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        fun preview(name: String, image: String, video: String) {
            body.addView(text(name))
            if (image.isNotBlank()) body.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; load(image); contentDescription = name }, LinearLayout.LayoutParams(-1, dp(120)))
            if (video.isNotBlank()) body.addView(Button(this).apply { text = "영상 보기"; setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(video))) }.onFailure { Toast.makeText(this@CatalogActivity, "재생 앱을 찾을 수 없습니다.", Toast.LENGTH_SHORT).show() }
            } })
        }
        preview(listOf(item.weapon, item.tier).filter(String::isNotBlank).joinToString(" · "), item.image, "")
        item.variants.forEach { preview(it.name, it.image, it.video) }
        AlertDialog.Builder(this).setTitle(item.name).setView(ScrollView(this).apply { addView(body) })
            .setNeutralButton(if (item.id in favorites) "즐겨찾기 해제" else "즐겨찾기 추가") { _, _ ->
                if (!favorites.add(item.id)) favorites.remove(item.id)
                prefs.edit().putStringSet("favorites", favorites.toSet()).apply(); filter()
            }.setPositiveButton("닫기", null).show()
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
