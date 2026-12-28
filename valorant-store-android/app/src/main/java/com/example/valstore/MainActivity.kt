package com.example.valstore

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Coral = Color(0xFFFF6373)
private val Mint = Color(0xFF76DEB2)
private val Muted = Color(0xFFA7B2C6)
private val Back = Color(0xFF0B111C)
private val Panel = Color(0xFF162131)
private val PanelHigh = Color(0xFF202E41)
private val TextMain = Color(0xFFF0F4FA)
private val palette = darkColorScheme(
    primary = Coral, onPrimary = Color(0xFF271017), primaryContainer = Color(0xFF512B39),
    onPrimaryContainer = Color(0xFFFFD9DD), secondary = Mint,
    background = Back, onBackground = TextMain, surface = Panel, onSurface = TextMain,
    surfaceVariant = PanelHigh, onSurfaceVariant = Muted, outline = Color(0xFF455369),
    error = Color(0xFFFF9A9F)
)

class MainActivity : ComponentActivity() {
    private lateinit var model: DashboardModel
    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val url = result.data?.getStringExtra(LoginWebViewActivity.EXTRA_REDIRECT_URL)
        if (result.resultCode == RESULT_OK && !url.isNullOrBlank()) model.authenticate(url, result.data?.getStringExtra(LoginWebViewActivity.EXTRA_EXPECTED_ACCOUNT))
        else model.loginCancelled()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = ViewModelProvider(this)[DashboardModel::class.java]
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            MaterialTheme(colorScheme = palette) {
                Dashboard(model) { expected ->
                    model.prepareLogin(expected)?.let { fresh ->
                        loginLauncher.launch(Intent(this, LoginWebViewActivity::class.java)
                            .putExtra(LoginWebViewActivity.EXTRA_EXPECTED_ACCOUNT, expected)
                            .putExtra(LoginWebViewActivity.EXTRA_FRESH_LOGIN, fresh))
                    }
                }
            }
        }
    }
}

@Composable
private fun Dashboard(vm: DashboardModel, login: (String?) -> Unit) {
    var accountManager by rememberSaveable { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder()
    val session = vm.session
    if (accountManager) {
        AccountManagement(vm, onBack = { accountManager = false }, login = login,
            onSelected = { accountManager = false })
        return
    }
    val icons = listOf(Icons.Default.Home, Icons.Default.Favorite, Icons.Default.Build, Icons.Default.List, Icons.Default.Search, Icons.Default.Settings, Icons.Default.DateRange)
    Scaffold(
        containerColor = Back,
        topBar = {
            Surface(color = Back) {
                Column(Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("VAL DASH", color = Coral, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                            Text(vm.selectedProfile?.account?.displayName ?: "내 발로란트 계정", color = TextMain, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            session?.let { Text("${it.account.region.uppercase()} · ${it.account.shard.uppercase()}", color = Muted, style = MaterialTheme.typography.labelSmall) }
                        }
                        IconButton(onClick = { vm.load(true) }, enabled = !vm.loginBusy && vm.loading[vm.key()] != true && (session != null || vm.tab == DashboardTab.CATALOG)) {
                            Icon(Icons.Default.Refresh, "현재 화면 새로고침")
                        }
                        FilledTonalButton(onClick = { accountManager = true }) {
                            Icon(Icons.Default.Person, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("계정" + if (vm.accounts.isEmpty()) "" else " ${vm.accounts.size}")
                        }
                    }
                    if (vm.loginBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                    vm.loginError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                DashboardTab.entries.forEachIndexed { i, tab ->
                    NavigationBarItem(selected = vm.tab == tab, onClick = { vm.select(tab) },
                        icon = { Icon(icons[i], contentDescription = tab.label) }, label = { Text(tab.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Coral, selectedTextColor = Coral, indicatorColor = PanelHigh, unselectedIconColor = Muted, unselectedTextColor = Muted))
                }
            }
        }
    ) { inset ->
        Column(Modifier.fillMaxSize().padding(inset)) {
            if (vm.loading[vm.key()] == true) LinearProgressIndicator(Modifier.fillMaxWidth())
            vm.errors[vm.key()]?.let { error ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF402632))) {
                    Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (session == null && vm.tab != DashboardTab.CATALOG) {
                Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.Person, null, tint = Coral, modifier = Modifier.size(48.dp))
                        Text("라이엇 계정 연결", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("상점, 보유 아이템, 장착 장비와 전적을 확인할 수 있습니다.", color = Muted)
                        Button(onClick = {
                            if (vm.vaultUnavailable || vm.accounts.isNotEmpty()) accountManager = true
                            else login(null)
                        }, enabled = !vm.loginBusy) {
                            Text(if (vm.accounts.isNotEmpty() || vm.vaultUnavailable) "계정 관리" else "라이엇 계정 로그인")
                        }
                        TextButton(onClick = { vm.select(DashboardTab.CATALOG) }) { Text("로그인 없이 도감 보기") }
                    }
                }
            } else holder.SaveableStateProvider((vm.selectedAccountId ?: "guest") + ":" + vm.tab.name) {
                when (vm.tab) {
                    DashboardTab.STORE -> StoreScreen(vm)
                    DashboardTab.OWNED -> OwnedScreen(vm)
                    DashboardTab.LOADOUT -> LoadoutScreen(vm)
                    DashboardTab.MATCHES -> MatchScreen(vm)
                    DashboardTab.CATALOG -> CatalogScreen(vm)
                    DashboardTab.SETTINGS -> GameSettingsScreen(vm)
                    DashboardTab.HISTORY -> ShopCalendarScreen(vm)
                }
            }
        }
    }
    vm.panel?.let { ResultDialog(it, vm::closePanel) }
}

@Composable
private fun AccountManagement(vm: DashboardModel, onBack: () -> Unit, login: (String?) -> Unit, onSelected: () -> Unit) {
    BackHandler(onBack = onBack)
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    Scaffold(
        containerColor = Back,
        topBar = {
            Row(Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "뒤로") }
                Column(Modifier.weight(1f)) {
                    Text("계정 관리", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("라이엇 계정 ${vm.accounts.size}개", color = Muted, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = { login(null) }, enabled = !vm.loginBusy && !vm.vaultUnavailable) {
                    Icon(Icons.Default.Add, "계정 추가", tint = Coral)
                }
            }
        }
    ) { inset ->
        LazyColumn(Modifier.fillMaxSize().padding(inset), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.loginBusy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            vm.loginError?.let { error ->
                item { Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            }
            if (vm.vaultUnavailable) item {
                Button(onClick = { confirm = "reset" to "" }, enabled = !vm.loginBusy) { Text("계정 저장소 초기화") }
            } else {
                if (vm.accounts.isEmpty()) item { EmptyState("등록된 계정이 없습니다.") }
                items(vm.accounts, key = { it.account.puuid }) { profile ->
                    val id = profile.account.puuid
                    val current = vm.selectedAccountId == id
                    val connected = vm.session?.account?.puuid == id
                    val primary = vm.primaryAccountId == id
                    Card(colors = CardDefaults.cardColors(containerColor = if (current) PanelHigh else Panel),
                        border = if (current) BorderStroke(1.dp, Coral) else null) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(if (current) Color(0xFF512B39) else PanelHigh),
                                    contentAlignment = Alignment.Center) {
                                    val card = if (connected) vm.loadout?.playerCardImageUrl.orEmpty() else ""
                                    if (card.isNotBlank()) AsyncImage(model = card, contentDescription = "플레이어 카드",
                                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    else Icon(Icons.Default.Person, null, tint = if (current) Coral else Muted, modifier = Modifier.size(28.dp))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(profile.account.displayName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                    Text("${profile.account.region} · " + if (primary) "주 계정" else "등록 계정", color = Muted, style = MaterialTheme.typography.labelMedium)
                                    if (connected) vm.loadout?.accountLevel?.let { Text("LV. $it", color = Muted, style = MaterialTheme.typography.labelMedium) }
                                    Text(when { connected -> "연결됨"; profile.canReconnect -> "전환 가능"; else -> "재로그인 필요" },
                                        color = if (connected) Mint else Muted, style = MaterialTheme.typography.labelMedium)
                                }
                                if (connected) Icon(Icons.Default.CheckCircle, "현재 계정", tint = Mint)
                                var expanded by remember { mutableStateOf(false) }
                                Box {
                                    IconButton(onClick = { expanded = true }, enabled = !vm.loginBusy) { Icon(Icons.Default.MoreVert, "계정 옵션") }
                                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                        if (!primary) DropdownMenuItem(text = { Text("주 계정으로 지정") }, onClick = { expanded = false; vm.setPrimary(id) })
                                        DropdownMenuItem(text = { Text("다시 로그인") }, onClick = { expanded = false; login(id) })
                                        if (profile.canReconnect || connected) DropdownMenuItem(text = { Text("로그아웃") }, onClick = { expanded = false; confirm = "logout" to id })
                                        DropdownMenuItem(text = { Text("계정 제거") }, onClick = { expanded = false; confirm = "remove" to id })
                                    }
                                }
                            }
                            if (connected) {
                                FilledTonalButton(onClick = onSelected, modifier = Modifier.fillMaxWidth()) { Text("현재 계정 계속 사용") }
                            } else {
                                Button(onClick = {
                                    if (profile.canReconnect) { vm.activateAccount(id); onSelected() } else login(id)
                                }, enabled = !vm.loginBusy, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (profile.canReconnect) "이 계정으로 전환" else "다시 로그인")
                                }
                            }
                        }
                    }
                }
                item {
                    OutlinedButton(onClick = { login(null) }, enabled = !vm.loginBusy, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("계정 추가")
                    }
                }
                if (vm.selectedAccountId != null) item {
                    TextButton(onClick = { confirm = "history" to "" }, enabled = !vm.loginBusy) { Text("선택한 계정의 로컬 상점 기록 삭제") }
                }
                item {
                    Text("인증 정보는 이 기기의 암호화 저장소에 보관됩니다. 유효기간이 끝나면 라이엇 로그인이 필요합니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    confirm?.let { (action, id) ->
        val title = when (action) { "reset" -> "계정 저장소 초기화"; "remove" -> "계정 제거"; "history" -> "상점 기록 삭제"; else -> "로그아웃" }
        val message = when(action) {
            "reset" -> "기기에 저장된 모든 계정 연결을 삭제합니다. 상점 기록과 즐겨찾기는 유지됩니다."
            "remove" -> "등록 계정과 인증 정보를 삭제합니다. 상점 기록과 즐겨찾기는 유지됩니다."
            "history" -> "선택한 계정의 로컬 상점 기록을 삭제합니다."
            else -> "이 계정의 인증 정보를 삭제합니다. 다른 등록 계정은 유지됩니다."
        }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(title) }, text = { Text(message) },
            confirmButton = { TextButton(onClick = {
                confirm = null
                when(action) { "reset" -> vm.resetVault(); "history" -> vm.clearHistory(); else -> vm.disconnect(id, action == "remove") }
            }) { Text("확인") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("취소") } })
    }
}

@Composable private fun SectionTitle(title: String, detail: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        detail?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium) }
    }
}
@Composable private fun EmptyState(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Text(text, color = Muted) }
}
@Composable private fun Artwork(url: String, name: String, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(PanelHigh), contentAlignment = Alignment.Center) {
        if (url.isBlank()) Icon(Icons.Default.Info, null, tint = Muted, modifier = Modifier.size(26.dp))
        else AsyncImage(model = url, contentDescription = name, modifier = Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
    }
}
@Composable private fun ItemCard(name: String, image: String, sub: String, accent: Color = Muted, onClick: (() -> Unit)? = null) {
    val modifier = Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
    Card(modifier, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Artwork(image, name, Modifier.fillMaxWidth().aspectRatio(1.75f))
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
            Text(sub, color = accent, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun Stat(label: String, value: String, modifier: Modifier = Modifier, tint: Color = TextMain) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = PanelHigh)) {
        Column(Modifier.padding(14.dp)) {
            Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
            Text(value, color = tint, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable private fun StoreScreen(vm: DashboardModel) {
    var budget by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<DailyOffer?>(null) }
    val data = vm.store
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(vm.resetAt) { while (true) { now = SystemClock.elapsedRealtime(); delay(1000) } }
    val remaining = ((vm.resetAt - now) / 1000L).coerceAtLeast(0)
    LazyVerticalGrid(columns = GridCells.Adaptive(155.dp), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("오늘의 상점", if (data == null) null else "갱신까지 ${duration(remaining)}")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Stat("VALORANT POINTS", num(data?.vp), Modifier.weight(1f), Coral)
                    Stat("RADIANITE", num(data?.rp), Modifier.weight(1f), Mint)
                }
                data?.walletError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { budget = true }, modifier = Modifier.weight(1f)) { Text("VP 계산") }
                    OutlinedButton(onClick = vm::showHistory, modifier = Modifier.weight(1f)) { Text("상점 기록") }
                }
            }
        }
        if (data == null) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(if (vm.loading[vm.key()] == true) "상점 조회 중…" else "새로고침하여 상점을 조회하세요.") }
        else {
            if (data.offers.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState("표시할 상품이 없습니다.") }
            items(data.offers, key = { it.itemId }) { offer -> ItemCard(offer.name, offer.iconUrl, "${num(offer.vp)} VP", Coral) { selected = offer } }
            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("추가 상점") }
            data.extras.forEach { section ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Card(onClick = { vm.showExtras(section) }, colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(section.title, fontWeight = FontWeight.SemiBold)
                                Text(if (section.offers.isEmpty()) "현재 제공된 상품 없음" else "${section.offers.size}개 상품", color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            section.remaining?.let { Text(duration(it), color = Muted, style = MaterialTheme.typography.labelSmall) }
                            Icon(Icons.Default.KeyboardArrowRight, null, tint = Muted)
                        }
                    }
                }
            }
        }
    }
    if (budget) {
        var balance by remember { mutableStateOf(data?.vp?.toString().orEmpty()) }
        var target by remember { mutableStateOf("") }
        val b = balance.toLongOrNull(); val t = target.toLongOrNull()
        AlertDialog(onDismissRequest = { budget = false }, title = { Text("VP 예산 계산") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(balance, { balance = it.filter(Char::isDigit).take(12) }, label = { Text("현재 VP") }, singleLine = true)
                OutlinedTextField(target, { target = it.filter(Char::isDigit).take(12) }, label = { Text("목표 VP") }, singleLine = true)
                Text(if (b != null && t != null) "부족 VP: ${(t-b).coerceAtLeast(0)}" else "현재 VP와 목표 VP를 입력하세요.", color = Coral)
            } }, confirmButton = { TextButton(onClick = { budget = false }) { Text("닫기") } })
    }
    selected?.let { offer ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(offer.name) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Artwork(offer.iconUrl, offer.name, Modifier.fillMaxWidth().aspectRatio(1.8f))
                Text("${num(offer.vp)} VP", style = MaterialTheme.typography.headlineSmall, color = Coral)
                data?.vp?.let { Text("부족 VP: ${num((offer.vp-it).coerceAtLeast(0))}") }
            }
        }, confirmButton = { TextButton(onClick = { selected = null }) { Text("닫기") } })
    }
}

@Composable private fun ChoiceMenu(label: String, choices: List<String>, current: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(if (current.isBlank()) label else current, maxLines = 1, overflow = TextOverflow.Ellipsis); Icon(Icons.Default.ArrowDropDown, null) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice -> DropdownMenuItem(text = { Text(choice) }, onClick = { open = false; onSelect(choice) }) }
        }
    }
}

@Composable private fun OwnedScreen(vm: DashboardModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var weapon by rememberSaveable { mutableStateOf("전체 무기") }
    var chosen by remember { mutableStateOf<OwnedSkin?>(null) }
    val data = vm.owned.orEmpty()
    val weapons = listOf("전체 무기") + data.map { it.weaponName }.filter(String::isNotBlank).distinct().sorted()
    val effectiveWeapon = weapon.takeIf { it in weapons } ?: "전체 무기"
    val list = remember(data, query, effectiveWeapon) { data.filter { (effectiveWeapon == "전체 무기" || it.weaponName == effectiveWeapon) && (it.name.contains(query, true) || it.weaponName.contains(query, true)) } }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("보유 컬렉션", "${list.size} / ${data.size}")
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("스킨 검색") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                ChoiceMenu("무기", weapons, effectiveWeapon) { weapon = it }
                ChoiceMenu("보유 아이템", OwnedCategory.entries.filter { it != OwnedCategory.SKIN }.map { it.label }, "") { label -> vm.showCosmetics(OwnedCategory.entries.first { it.label == label }) }
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(155.dp), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
            if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(if (vm.loading[vm.key()] == true) "보유 스킨 조회 중…" else "표시할 스킨이 없습니다.") }
            items(list, key = { it.itemId }) { skin -> ItemCard(skin.name, skin.iconUrl, skin.weaponName) { chosen = skin } }
        }
    }
    chosen?.let { skin ->
        AlertDialog(onDismissRequest = { chosen = null }, title = { Text(skin.name) }, text = { Column {
            Artwork(skin.iconUrl, skin.name, Modifier.fillMaxWidth().aspectRatio(1.7f)); Text(skin.weaponName, color = Muted)
        } }, confirmButton = { TextButton(onClick = { chosen = null }) { Text("닫기") } })
    }
}

@Composable private fun LoadoutScreen(vm: DashboardModel) {
    val data = vm.loadout
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SectionTitle("현재 장착 장비", data?.accountLevel?.let { "LV. $it" }) }
        if (data == null) item { EmptyState(if (vm.loading[vm.key()] == true) "장착 장비 조회 중…" else "장착 장비를 조회하세요.") }
        else {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Artwork(data.playerCardImageUrl, data.playerCardName, Modifier.width(110.dp).height(76.dp))
                        Column(Modifier.weight(1f)) { Text("플레이어 카드", color = Muted, style = MaterialTheme.typography.labelSmall); Text(data.playerCardName.ifBlank { "-" }, fontWeight = FontWeight.Bold) }
                    }
                }
            }
            items(data.slots) { slot ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(slot.iconUrl, slot.skinName, Modifier.width(112.dp).height(74.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(slot.weaponName, color = Muted, style = MaterialTheme.typography.labelSmall)
                            Text(slot.skinName, fontWeight = FontWeight.SemiBold)
                            Text(listOf(slot.chromaName, if (slot.hasCharm) "장식 장착" else "").filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun MatchScreen(vm: DashboardModel) {
    var analyze by remember { mutableStateOf(false) }
    val history = vm.history
    val matches = history?.matches.orEmpty()
    val stats = matchStats(matches)
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SectionTitle("경기 기록", "${matches.size}경기") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !vm.competitive, onClick = { vm.selectCompetitive(false) }, label = { Text("전체") })
                FilterChip(selected = vm.competitive, onClick = { vm.selectCompetitive(true) }, label = { Text("경쟁전") })
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { analyze = true }, enabled = matches.isNotEmpty()) { Text("전적 분석") }
            }
        }
        if (history != null && history.competitiveOnly) item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Artwork(history.currentTierIconUrl.orEmpty(), history.currentTierName.orEmpty(), Modifier.size(60.dp))
                    Column(Modifier.weight(1f)) {
                        Text(history.currentTierName ?: "현재 티어 미제공", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                        Text(history.currentRr?.let { "$it RR" } ?: "RR 미제공", color = Coral)
                    }
                }
            }
        }
        if (matches.isNotEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("승률", stats.winRate, Modifier.weight(1f), Mint)
                    Stat("K/D", stats.kd, Modifier.weight(1f))
                    Stat("ACS", stats.acs, Modifier.weight(1f))
                }
            }
            val rr = matches.filter { it.isCompetitive && it.rrEarned != null }.sortedBy { it.startTimeMillis }
            if (rr.isNotEmpty()) item { RrChart(rr) }
            items(matches, key = { it.matchId }) { match -> MatchCard(match) }
        } else item { EmptyState(if (vm.loading[vm.key()] == true) "경기 조회 중…" else "표시할 경기가 없습니다.") }
    }
    if (analyze) {
        val rows = buildList {
            add(DisplayItem("최근 ${matches.size}경기", subtitle = stats.label))
            add(DisplayItem("요원별", subtitle = "상세 데이터가 있는 경기 기준"))
            matches.filter { it.hasDetail && it.agentName.isNotBlank() }.groupBy { it.agentName }.entries.sortedByDescending { it.value.size }.forEach { (name, values) ->
                add(DisplayItem(name, values.first().agentIconUrl, matchStats(values).label))
            }
            add(DisplayItem("맵별"))
            matches.filter { it.mapName.isNotBlank() }.groupBy { it.mapName }.entries.sortedByDescending { it.value.size }.forEach { (name, values) ->
                add(DisplayItem(name, subtitle = matchStats(values).label))
            }
        }
        ResultDialog(ResultPanel("전적 분석", rows)) { analyze = false }
    }
}
@Composable private fun RrChart(matches: List<MatchRecord>) {
    val deltas = matches.mapNotNull { it.rrEarned }; val max = deltas.maxOfOrNull { kotlin.math.abs(it.toLong()) }?.coerceAtLeast(1) ?: 1L
    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("최근 RR 변화", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${signed(deltas.sum())} RR", color = if (deltas.sum() >= 0) Mint else Coral)
            }
            Canvas(Modifier.fillMaxWidth().height(84.dp)) {
                val half = size.height / 2
                val interval = size.width / deltas.size.coerceAtLeast(1)
                drawLine(Muted.copy(alpha = .5f), Offset(0f, half), Offset(size.width, half))
                deltas.forEachIndexed { i, delta ->
                    val h = (delta.toDouble() / max * (half - 3)).toFloat()
                    val x = interval * (i + .5f)
                    drawLine(if (delta >= 0) Mint else Coral, Offset(x, half), Offset(x, half-h), strokeWidth = (interval * .5f).coerceAtMost(12.dp.toPx()), cap = StrokeCap.Round)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("이전 경기", color = Muted, style = MaterialTheme.typography.labelSmall)
                Text("최근 경기", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
@Composable private fun MatchCard(match: MatchRecord) {
    val color = when(match.result) { MatchResult.WIN -> Mint; MatchResult.LOSS -> Coral; else -> Muted }
    val outcome = when(match.result) { MatchResult.WIN -> "승리"; MatchResult.LOSS -> "패배"; MatchResult.DRAW -> "무승부"; else -> "미확인" }
    var expanded by rememberSaveable(match.matchId) { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Artwork(match.agentIconUrl, match.agentName, Modifier.size(64.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(match.modeLabel, color = Muted, style = MaterialTheme.typography.labelMedium)
                    Text(match.mapName.ifBlank { "-" }, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                    Text(match.agentName.ifBlank { "-" } + " · " + date(match.startTimeMillis), color = Muted, style = MaterialTheme.typography.labelSmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(outcome, color = color, fontWeight = FontWeight.Bold)
                    Text(match.scoreLabel.ifBlank { "-" }, color = color, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    match.rrEarned?.let { Text("${signed(it)} RR", color = if (it >= 0) Mint else Coral, style = MaterialTheme.typography.labelSmall) }
                }
            }
            HorizontalDivider(color = PanelHigh)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("K / D / A", color = Muted, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.weight(1f))
                Text("${num(match.kills)} / ${num(match.deaths)} / ${num(match.assists)}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MatchMetric("ACS", num(match.acs), Modifier.weight(1f), Color(0xFF8DC0FF))
                MatchMetric("ADR", num(match.adr), Modifier.weight(1f), Color(0xFFC7ACFF))
                MatchMetric("헤드샷", match.headshotPercent?.let { "$it%" } ?: "—", Modifier.weight(1f), Color(0xFFFFCA70))
            }
            if (match.tierName != null) Text(match.tierName + (match.rrAfter?.let { " · $it RR" } ?: ""), color = Muted, style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { expanded = !expanded }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (expanded) "명중 상세 닫기" else "명중 상세 보기", color = Muted, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, if (expanded) "접기" else "펼치기", tint = Muted)
            }
            if (expanded) {
                val head = match.headHits; val body = match.bodyHits; val leg = match.legHits
                val kda = if (match.kills != null && match.assists != null && match.deaths != null && match.deaths > 0)
                    String.format(Locale.US, "%.2f", (match.kills + match.assists).toDouble()/match.deaths) else "-"
                Text("KDA $kda  ·  (킬+어시스트)/데스", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (head != null && body != null && leg != null) {
                    val total = head + body + leg
                    if (total > 0) {
                        Row(Modifier.fillMaxWidth().height(9.dp).clip(RoundedCornerShape(8.dp))) {
                            if (head > 0) Box(Modifier.weight(head.toFloat()).fillMaxHeight().background(Color(0xFFFFCA70)))
                            if (body > 0) Box(Modifier.weight(body.toFloat()).fillMaxHeight().background(Color(0xFF8DC0FF)))
                            if (leg > 0) Box(Modifier.weight(leg.toFloat()).fillMaxHeight().background(Color(0xFF9DA9BD)))
                        }
                        listOf(Triple("머리", head, Color(0xFFFFCA70)), Triple("몸", body, Color(0xFF8DC0FF)), Triple("다리", leg, Muted)).forEach { (label, count, tint) ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(9.dp).background(tint, RoundedCornerShape(2.dp)))
                                Text(label, Modifier.padding(start = 8.dp).weight(1f), color = Muted)
                                Text("$count 회", color = TextMain)
                                Text("  ${kotlin.math.round(100.0 * count / total).toInt()}%", color = tint, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    } else Text("기록된 명중이 없습니다.", color = Muted)
                } else Text("서버에서 완전한 명중 데이터를 제공하지 않았습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text("헤드샷 비율은 전체 명중 중 머리 명중 비율입니다.", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable private fun MatchMetric(label: String, value: String, modifier: Modifier, tint: Color) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(PanelHigh).padding(horizontal = 10.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Text(value, color = tint, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable private fun CatalogScreen(vm: DashboardModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var weapon by rememberSaveable { mutableStateOf("전체 무기") }
    var tier by rememberSaveable { mutableStateOf("전체 등급") }
    var favoriteOnly by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<CatalogItem?>(null) }
    val catalogItems = vm.catalog.orEmpty()
    val weapons = listOf("전체 무기") + catalogItems.map { it.weapon }.filter(String::isNotBlank).distinct().sorted()
    val tiers = listOf("전체 등급") + catalogItems.map { it.tier }.filter(String::isNotBlank).distinct().sorted()
    val activeWeapon = weapon.takeIf { it in weapons } ?: "전체 무기"
    val activeTier = tier.takeIf { it in tiers } ?: "전체 등급"
    val favorites = vm.favorites
    val visible = remember(catalogItems, query, activeWeapon, activeTier, favoriteOnly, favorites) {
        catalogItems.filter { (it.name.contains(query, true) || it.weapon.contains(query, true)) &&
            (activeWeapon == "전체 무기" || activeWeapon == it.weapon) && (activeTier == "전체 등급" || activeTier == it.tier) && (!favoriteOnly || it.id in favorites) }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("아이템 도감", "${visible.size}개")
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), leadingIcon = { Icon(Icons.Default.Search, null) }, label = { Text("이름 검색") }, singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PublicCatalog.categories.keys.forEach { cat -> FilterChip(selected = cat == vm.catalogCategory, onClick = {
                    weapon = "전체 무기"; tier = "전체 등급"; vm.selectCatalogCategory(cat)
                }, label = { Text(cat) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (vm.catalogCategory == "스킨") {
                    ChoiceMenu("무기", weapons, activeWeapon) { weapon = it }
                    ChoiceMenu("등급", tiers, activeTier) { tier = it }
                }
                FilterChip(selected = favoriteOnly, onClick = { favoriteOnly = !favoriteOnly }, label = { Text("즐겨찾기") })
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(155.dp), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
            if (visible.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(if (vm.loading[vm.key()] == true) "도감 조회 중…" else "검색 결과가 없습니다.") }
            items(visible, key = { it.id }) { item ->
                Box {
                    ItemCard(item.name, item.image, listOf(item.weapon, item.tier).filter(String::isNotBlank).joinToString(" · ").ifBlank { item.category }) { detail = item }
                    IconButton(onClick = { vm.favorite(item.id) }, modifier = Modifier.align(Alignment.TopEnd).padding(3.dp)) {
                        Icon(if (item.id in favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (item.id in favorites) "즐겨찾기 해제" else "즐겨찾기 추가", tint = if (item.id in favorites) Coral else TextMain)
                    }
                }
            }
        }
    }
    detail?.let { item -> CatalogDetail(item, item.id in favorites, { vm.favorite(item.id) }) { detail = null } }
}
@Composable private fun CatalogDetail(item: CatalogItem, favorite: Boolean, toggle: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var videoError by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text(item.name) }, text = {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 440.dp)) {
            item {
                Artwork(item.image, item.name, Modifier.fillMaxWidth().aspectRatio(1.65f))
                Text(listOf(item.weapon, item.tier).filter(String::isNotBlank).joinToString(" · "), color = Muted)
            }
            items(item.variants) { variant ->
                Text(variant.name, fontWeight = FontWeight.SemiBold)
                if (variant.image.isNotBlank()) Artwork(variant.image, variant.name, Modifier.fillMaxWidth().aspectRatio(1.8f))
                if (variant.video.isNotBlank()) OutlinedButton(onClick = {
                    val url = PublicCatalog.media(variant.video)
                    videoError = url.isBlank() || runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isFailure
                }) { Text("영상 보기") }
            }
            if (videoError) item { Text("영상 재생 앱을 찾을 수 없습니다.", color = Coral) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("닫기") } },
        dismissButton = { TextButton(onClick = toggle) { Text(if (favorite) "즐겨찾기 해제" else "즐겨찾기 추가") } })
}
@Composable private fun ResultDialog(panel: ResultPanel, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(panel.title) }, text = {
        LazyColumn(modifier = Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (panel.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("불러오는 중…", color = Muted) }
            panel.error?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
            if (!panel.busy && panel.error == null && panel.items.isEmpty()) item { Text("표시할 항목이 없습니다.", color = Muted) }
            items(panel.items) { info ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (info.image.isNotBlank()) Artwork(info.image, info.name, Modifier.size(70.dp))
                    Column(Modifier.weight(1f)) { Text(info.name, fontWeight = FontWeight.SemiBold); if (info.subtitle.isNotBlank()) Text(info.subtitle, color = Muted, style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider(Modifier.padding(top = 10.dp), color = PanelHigh)
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("닫기") } })
}

internal fun date(millis: Long): String = if (millis <= 0) "-" else SimpleDateFormat("MM.dd HH:mm", Locale.KOREA).format(Date(millis))
internal fun num(value: Int?): String = value?.let { String.format(Locale.US, "%,d", it) } ?: "-"
internal fun signed(value: Int): String = if (value >= 0) "+$value" else value.toString()
internal fun duration(seconds: Long): String = String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)

@Composable private fun ShopCalendarScreen(vm: DashboardModel) {
    val history = vm.shopHistory.orEmpty()
    val byDate = remember(history) { history.filter { it.time > 0 }.groupBy { shopDate(it.time) } }
    val today = shopDate(System.currentTimeMillis())
    var chosenIso by rememberSaveable { mutableStateOf(today.toString()) }
    var monthIso by rememberSaveable { mutableStateOf(java.time.YearMonth.from(today).toString()) }
    val chosen = java.time.LocalDate.parse(chosenIso)
    val month = java.time.YearMonth.parse(monthIso)
    val currentMonth = java.time.YearMonth.from(today)
    val start = month.atDay(1).dayOfWeek.value - 1
    val weeks = (start + month.lengthOfMonth() + 6) / 7
    val records = byDate[chosen].orEmpty().sortedByDescending { it.time }
    fun navigate(target: java.time.YearMonth) {
        monthIso = target.toString()
        chosenIso = (if (target == currentMonth) today else target.atDay(1)).toString()
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
        item {
            SectionTitle("상점 기록", "${byDate.size}일 기록")
            Text("상점을 조회하면 자동 기록됩니다. · 한국 시간", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${month.year}년 ${month.monthValue}월", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        IconButton(onClick = { navigate(month.minusMonths(1)) }) { Icon(Icons.Default.KeyboardArrowLeft, "이전 달") }
                        IconButton(onClick = { navigate(month.plusMonths(1)) }, enabled = month < currentMonth) { Icon(Icons.Default.KeyboardArrowRight, "다음 달") }
                        TextButton(onClick = { navigate(currentMonth) }) { Text("오늘") }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        listOf("월", "화", "수", "목", "금", "토", "일").forEach { day ->
                            Text(day, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    repeat(weeks) { week ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            repeat(7) { col ->
                                val n = week * 7 + col - start + 1
                                if (n !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f).height(48.dp))
                                else {
                                    val day = month.atDay(n)
                                    val hasRecord = day in byDate
                                    val selected = day == chosen
                                    Column(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) Coral.copy(alpha = .23f) else if (hasRecord) PanelHigh else Color.Transparent)
                                        .then(if (selected) Modifier.border(1.dp, Coral, RoundedCornerShape(12.dp)) else Modifier)
                                        .clickable(enabled = day <= today) { chosenIso = day.toString() },
                                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                        Text(n.toString(), color = if (selected) Coral else if (day > today) Muted.copy(alpha = .45f) else if (hasRecord) TextMain else Muted,
                                            fontWeight = if (hasRecord || day == today) FontWeight.Bold else FontWeight.Normal)
                                        if (hasRecord) Box(Modifier.padding(top = 3.dp).size(5.dp).clip(RoundedCornerShape(3.dp)).background(Mint))
                                    }
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(6.dp).background(Mint, RoundedCornerShape(3.dp)))
                        Text("기록 있음", color = Muted, style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.weight(1f))
                        Text("최대 365개 조회 기록", color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${chosen.monthValue}월 ${chosen.dayOfMonth}일 상점", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (chosen == today) TextButton(onClick = vm::recordToday, enabled = vm.loading[DashboardTab.STORE.name] != true) {
                    Text(if (vm.loading[DashboardTab.STORE.name] == true) "조회 중" else "오늘 조회")
                }
            }
            if (chosen == today) vm.errors[DashboardTab.STORE.name]?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
        if (records.isEmpty()) item { EmptyState("이 날짜의 상점 조회 기록이 없습니다.") }
        items(records) { snapshot ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val time = java.time.Instant.ofEpochMilli(snapshot.time).atZone(java.time.ZoneId.of("Asia/Seoul"))
                    Text("조회 ${time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}", color = Muted, style = MaterialTheme.typography.labelMedium)
                    if (snapshot.offers.isNotEmpty()) snapshot.offers.forEach { offer ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Artwork(offer.iconUrl, offer.name, Modifier.width(84.dp).height(54.dp))
                            Text(offer.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            Text("${num(offer.vp)} VP", color = Coral, style = MaterialTheme.typography.labelLarge)
                        }
                    } else snapshot.items.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
}

@Composable private fun GameSettingsScreen(vm: DashboardModel) {
    val report = vm.preferences
    var group by rememberSaveable { mutableStateOf("마우스") }
    val fields = report?.fields.orEmpty().filter { it.group == group }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SectionTitle("인게임 설정", "읽기 전용") }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("서버 연동", fontWeight = FontWeight.Bold)
                    Text(if (vm.loading[vm.key()] == true) "조회 중…" else report?.http?.let { "HTTP $it · ${report.format}" } ?: report?.format ?: "조회 대기",
                        color = if ((report?.http ?: 0) in 200..299 && report?.fields?.isNotEmpty() == true) Mint else Muted)
                    report?.detail?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                    Text("확인된 설정 ${report?.fields?.size ?: 0}개 · 토큰 및 원본 응답 미저장", color = Muted, style = MaterialTheme.typography.labelSmall)
                    OutlinedButton(onClick = { vm.load(true) }, enabled = vm.loading[vm.key()] != true) { Text("다시 조회") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("마우스", "조준점").forEach { label -> FilterChip(group == label, { group = label }, { Text(label) }) }
            }
        }
        if (fields.isEmpty()) item { EmptyState(if (vm.loading[vm.key()] == true) "설정을 읽는 중…" else "이 분류의 확인된 저장값이 없습니다.") }
        items(fields) { field ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(field.label, fontWeight = FontWeight.SemiBold)
                        Text(field.name, color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    Text(field.value, color = Coral, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

