@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.laoyu.fileassistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import rikka.shizuku.Shizuku

val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
    if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
        invalidateFileCache()  // 授权后私有目录要重新并入扫描缓存
        cachedPrivate = null   // 清私有缓存，触发后台重扫
        shizukuEpoch++
        appContext?.let { GlobalScan.request(it, "Shizuku授权") }
    }
}

// 已安装应用真实图标缓存（LruCache + remember，避免列表滚动反复解码）
private val appIconCache = object : android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(200) {}

private fun loadAppIcon(context: android.content.Context, pkg: String): androidx.compose.ui.graphics.ImageBitmap? {
    appIconCache[pkg]?.let { return it }
    return try {
        val d: Drawable = context.packageManager.getApplicationIcon(pkg)
        val bmp = if (d is BitmapDrawable && d.bitmap != null) d.bitmap else {
            val w = d.intrinsicWidth.coerceAtLeast(1)
            val h = d.intrinsicHeight.coerceAtLeast(1)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            d.setBounds(0, 0, w, h)
            d.draw(c)
            b
        }
        val img = bmp.asImageBitmap()
        appIconCache.put(pkg, img)
        img
    } catch (e: Exception) { null }
}

class MainActivity : ComponentActivity() {

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { Shizuku.addRequestPermissionResultListener(shizukuPermListener) } catch (_: Exception) {}
        Parallel.init(this)  // 按设备内存/核数分配扫描并发度，低端机降并发防卡顿
        appContext = applicationContext
        setContent {
            // 全程序按设备屏幕宽度等比缩放（基准 360dp 宽 = 雷电/主流 1080p@480dpi）。
            // dp 只消除「像素密度」差异，不消除「屏幕宽度 dp 数」差异：真机 393/412dp 宽时
            // 固定 dp 的占比就会变小、显得拥挤或错位。统一覆写 LocalDensity.density 后，
            // 所有 dp 与 sp 同步按 widthDp/360 缩放，任意设备占比与基准机一致。
            val widthDp = LocalConfiguration.current.screenWidthDp
            val baseDensity = LocalDensity.current
            val uiScale = (widthDp / 360f).coerceIn(0.75f, 1.5f)
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density = baseDensity.density * uiScale,
                    fontScale = baseDensity.fontScale
                )
            ) {
                MaterialTheme(colorScheme = lightColorScheme(primary = BlueMain)) {
                    var granted by remember { mutableStateOf(hasAllFilesAccess(this@MainActivity)) }
                    if (!granted) {
                        PermissionGate(onGranted = { granted = true })
                    } else {
                        MainScreen()
                    }
                }
            }
        }
    }
}

@Composable
fun MainScreen() {
    val context = LocalContext.current
    val navScope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = androidx.compose.material3.DrawerValue.Closed)
    // 页签切换必清多选（架构保险：任何途径改 mainTab 都不留残留工具栏）
    LaunchedEffect(mainTab) { if (selectionMode) exitSelection() }
    // 启动即发起全局事件驱动扫描（appScope 常驻，切页不取消）；结果写可观察 State，各页只读
    LaunchedEffect(Unit) { GlobalScan.request(context, "启动") }
    // 侧栏任意项点击：先真正关闭抽屉（drawerState 为准），再执行导航
    fun closeDrawerAnd(action: () -> Unit) {
        drawerOpen = false
        navScope.launch { drawerState.close() }
        action()
    }
    // 导航前关掉所有覆盖层，避免 GIF/清理等页面残留盖住新页面
    fun handleNav(dest: String) {
        closeDrawerAnd {
        closeAllOverlays()
        when (dest) {
            "home" -> mainTab = 0
            "library" -> mainTab = 2
            "tools" -> mainTab = 3
            "favorites" -> showFavorites = true
            "clean" -> showClean = true
            "trash" -> { showExtraTools = true; openTrash = true }
            "gif" -> showVideoGif = true
            "network" -> showMyNetwork = true
            "duplicates" -> showDuplicateFinder = true
            "analyzer" -> showStorageAnalyzer = true
            "bookmarks" -> showBookmarkManager = true
            "primary", "root", "download", "storage" -> {
                val root = Environment.getExternalStorageDirectory()
                val target = when (dest) {
                    "download" -> File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "")
                    "root" -> File("/")
                    else -> root
                }
                browseNavigateTo(target.absolutePath)
            }
        }
        }
    }

    // 手势/遮罩关闭抽屉时同步全局 drawerOpen：否则它残留 true，下次右滑赋 true 不触发重组，侧栏再也打不开
    LaunchedEffect(drawerState.currentValue) {
        drawerOpen = drawerState.currentValue == androidx.compose.material3.DrawerValue.Open
    }
    LaunchedEffect(drawerOpen) {
        if (drawerOpen) drawerState.open()
    }
    ModalNavigationDrawer(
        drawerState = drawerState,
        // 多选态禁用抽屉边缘右滑手势，让右滑统一走 swipeBack → 撤销多选（全程序一致）
        gesturesEnabled = !selectionMode,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                AppDrawerContent(
                    onClose = { drawerOpen = false; navScope.launch { drawerState.close() } },
                    onNavigate = { handleNav(it) })
            }
        }
    ) {
    Scaffold(
        topBar = {
            if (selectionMode) SelectionToolbar() else
            Row(Modifier.fillMaxWidth().height(Compact.TOP_BAR_H).background(Color.White)
                .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(31.2.dp).clickable { drawerOpen = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Menu, "菜单", tint = BlueMain, modifier = Modifier.size(23.4.dp))
                }
                Text("文件管理助手", fontSize = Compact.TOP_BAR_SP, fontWeight = FontWeight.Bold, color = InkDark,
                    modifier = Modifier.weight(1f))
                Box(Modifier.size(31.2.dp).clickable { showGlobalSearch = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Search, "全局搜索", tint = BlueMain, modifier = Modifier.size(23.4.dp))
                }
            }
        },
        bottomBar = {
            // 自绘紧凑底部导航：图标 20dp + 文字 12dp + 3dp 留白 = 35dp，绕开 Material3 最小高度
            Row(Modifier.fillMaxWidth().height(Compact.NAV_H).background(Color.White)) {
                val items = listOf(
                    Icons.Filled.FiberNew to "新文件",
                    Icons.Filled.FolderOpen to "浏览",
                    Icons.Filled.Folder to "分类",
                    Icons.Filled.Build to "工具",
                    Icons.Filled.Android to "应用"
                )
                items.forEachIndexed { i, (icon, label) ->
                    val on = mainTab == i
                    Column(Modifier.weight(1f).fillMaxHeight().clickable { closeAllOverlays(); mainTab = i },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(icon, label, tint = if (on) BlueMain else GreySub, modifier = Modifier.size(26.dp))
                        Text(label, fontSize = 13.sp, lineHeight = 15.6.sp,
                            color = if (on) BlueMain else GreySub)
                    }
                }
            }
        }
    ) { pad ->
        // 全局下拉刷新：按住快速大幅下拉（>150px 且 <600ms）触发，1 秒冷却；不 consume，不干扰正常滚动
        var pullDown by remember { mutableFloatStateOf(0f) }
        var pullStart by remember { mutableLongStateOf(0L) }
        var lastPull by remember { mutableLongStateOf(0L) }
        Box(Modifier.padding(pad).fillMaxSize().background(Color(0xFFF7F9FC))
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { pullDown = 0f; pullStart = System.currentTimeMillis() },
                    onDragEnd = {
                        val dt = System.currentTimeMillis() - pullStart
                        val now = System.currentTimeMillis()
                        if (pullDown > 150f && dt < 600L && now - lastPull > 1000L) {
                            lastPull = now
                            invalidateFileCache()      // 清缓存，保证下拉拿到最新数据
                            pullRefreshEpoch++
                            GlobalScan.request(context, "下拉刷新")  // 手动刷新：全局重扫
                            Toast.makeText(context, "已刷新", Toast.LENGTH_SHORT).show()
                        }
                        pullDown = 0f
                    }
                ) { change, dragAmount ->
                    if (dragAmount > 0f) pullDown += dragAmount else pullDown = 0f  // 只累积向下
                }
            }) {
            when (mainTab) {
                0 -> NewFilesTab()
                1 -> BrowseTab()
                2 -> CategoriesTab()
                3 -> ToolsTab()
                4 -> AppsTab()
            }
            // 内置文件查看器覆盖层（txt/png 等）
            if (viewingPath != null) FileViewerScreen()
            if (showExtraTools) ExtraToolsTab()
            if (showGlobalSearch) GlobalSearchScreen(onClose = { showGlobalSearch = false })
            if (showPcAccess) PcAccessScreen(onClose = { showPcAccess = false })
            if (showMyNetwork) MyNetworkScreen(onClose = { showMyNetwork = false })
            if (htmlChoicePath != null) HtmlChoiceDialog()
            if (htmlViewerPath != null) HtmlWebViewScreen(onClose = { htmlViewerPath = null })
            if (mediaPlayingPath != null) MediaPlayerScreen(onClose = { mediaPlayingPath = null })
            if (propsFilePath != null) FilePropsDialog()
            if (actionTarget != null) FileActionSheet()
            if (appActionPkg != null) AppActionSheet()
            if (renameTarget != null) RenameDialog()
            if (showFavorites) FavoritesScreen(onClose = { showFavorites = false })
            if (showClean) CleanScreen(onClose = { showClean = false })
            if (showVideoGif) VideoToGifScreen(onClose = { showVideoGif = false })
            if (showDuplicateFinder) DuplicateFinderScreen(onClose = { showDuplicateFinder = false })
            if (showStorageAnalyzer) StorageAnalyzerScreen(onClose = { showStorageAnalyzer = false })
            if (showBookmarkManager) BookmarkManagerScreen(onClose = { showBookmarkManager = false })
            if (appDetailPackage != null) AppDetailDialog(pkg = appDetailPackage!!, onClose = { appDetailPackage = null })
            if (appDetailApkPath != null) AppDetailDialog(pkg = "", onClose = { appDetailApkPath = null }, apkPath = appDetailApkPath)
            if (archivePreviewPath != null) ArchivePreviewDialog(path = archivePreviewPath!!, onClose = { archivePreviewPath = null })
            if (showBatchRename) BatchRenameDialog(onClose = { showBatchRename = false })
            if (archiveOpRequest != null) ArchiveOpDialog()
            ArchiveProgressDialog()
            AskGoTargetDialog()
        }
    }
    }
}

// ---------- 新文件 ----------

@Composable
fun NewFilesTab() {
    val context = LocalContext.current
    val files = cachedNewFiles ?: emptyList()   // 只读全局 State，切页零重算
    val loading = cachedFilesLoading
    var filter by remember { mutableStateOf<FileKind?>(null) }
    var query by remember { mutableStateOf("") }
    var timeWindow by remember { mutableIntStateOf(7) }  // 0=全部 1=今天 7=近7天 30=近30天
    var grouped by remember { mutableStateOf(false) }  // 按来源分组
    var sortMode by remember { mutableIntStateOf(0) }  // 0=时间↓ 1=时间↑ 2=名称↑ 3=名称↓ 4=大小↓ 5=大小↑ 6=类型
    var showSortMenu by remember { mutableStateOf(false) }
    val listState = rememberSortListState()
    val shizukuState = remember(shizukuEpoch) { ShizukuRepo.state(context) }

    // 实时搜索：关键词变化即取消旧扫描、清空结果、重新全盘扫描并逐批追加
    var searchResults by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var searchScanning by remember { mutableStateOf(false) }   // 正在扫描中
    var searchDone by remember { mutableStateOf(false) }       // 本轮扫描完成
    var searchVisited by remember { mutableIntStateOf(0) }     // 已扫描目录数（进度）
    val searching = query.isNotBlank()

    LaunchedEffect(query) {
        if (query.isBlank()) {
            searchResults = emptyList(); searchScanning = false; searchDone = false; searchVisited = 0
            return@LaunchedEffect
        }
        delay(250)  // 防抖：停止输入 250ms 后才开始，避免逐字触发全盘扫描
        searchResults = emptyList()
        searchVisited = 0
        searchDone = false
        searchScanning = true
        FileRepo.searchFilesStream(context, query,
            onBatch = { batch, visited ->
                searchResults = searchResults + batch
                searchVisited = visited
            },
            onDone = { visited ->
                searchVisited = visited
                searchScanning = false
                searchDone = true
            }
        )
    }

    Column(Modifier.fillMaxSize().swipeBack { drawerOpen = true }) {
        Row(Modifier.fillMaxWidth().height(Compact.SUBTITLE_H).padding(horizontal = 5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("最新文件", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.weight(1f))
            IconButton(onClick = { grouped = !grouped }) {
                Icon(if (grouped) Icons.Filled.ViewList else Icons.Filled.ViewAgenda,
                    if (grouped) "平铺" else "分组", tint = BlueMain)
            }
            Box {
                IconButton(onClick = { showSortMenu = true }) {
                    Icon(Icons.Filled.Sort, "排序", tint = BlueMain)
                }
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    listOf("修改时间↓（最新优先）", "修改时间↑（最旧优先）", "名称 A→Z", "名称 Z→A",
                        "大小↓（大到小）", "大小↑（小到大）", "按类型").forEachIndexed { idx, label ->
                        DropdownMenuItem(text = { Text(label, fontSize = 16.9.sp) }, onClick = {
                            sortMode = idx; scrollTopEpoch++; showSortMenu = false
                        })
                    }
                }
            }
            IconButton(onClick = { invalidateFileCache(); GlobalScan.request(context, "手动刷新") }) {
                Icon(Icons.Filled.Refresh, "刷新", tint = BlueMain)
            }
        }

        // Shizuku 状态条：点击安装/授权/刷新私有目录
        val shizukuLabel = when {
            !shizukuState.installed -> "安装 Shizuku → 解锁微信/QQ 私有目录"
            !shizukuState.running -> "启动 Shizuku（无线调试）→ 解锁私有目录"
            !shizukuState.granted -> "授权 Shizuku 给文件管理助手 → 解锁私有目录"
            else -> "Shizuku 已连接 · 点击刷新私有目录"
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp)
            .clickable {
                when {
                    !shizukuState.installed -> openShizukuInstall(context)
                    !shizukuState.granted -> ShizukuRepo.requestPermission(shizukuPermListener)
                    else -> { invalidateFileCache(); cachedPrivate = null; GlobalScan.request(context, "刷新私有目录") }
                }
            }
            .background(if (shizukuState.usable) Color(0xFFE8F7EF) else BlueLight, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("🔑", fontSize = 16.9.sp)
            Spacer(Modifier.width(6.dp))
            Text(shizukuLabel, fontSize = 14.3.sp, color = if (shizukuState.usable) Color(0xFF0F6E56) else BlueMain,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!shizukuState.usable) Icon(Icons.Filled.ChevronRight, null, tint = BlueMain,
                modifier = Modifier.size(18.2.dp))
        }
        if (scanDiag.isNotBlank()) {
            Text(scanDiag, fontSize = 11.7.sp, color = GreySub,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        CompactSearchBox(query, { query = it }, "搜索文件名",
            Modifier.fillMaxWidth().padding(horizontal = 5.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val windows = listOf(1 to "今天", 7 to "近7天", 30 to "近30天", 0 to "全部")
            windows.forEach { (days, label) ->
                CompactChip(timeWindow == days, label) { timeWindow = days }
            }
        }
        ScrollableChipRow {
            KindChip(null, filter == null) { filter = null }
            FileKind.entries.forEach { k -> KindChip(k, filter == k) { filter = k } }
        }

        // 常驻扫描角标：后台扫描期间一直在，不再依赖一闪而过的全屏动画
        PersistentScanBadge()

        if (searching) {
            // ===== 实时搜索模式：边扫边追加，带进度条，扫完才完整 =====
            if (searchScanning) {
                ScanningBanner(
                    text = "正在全盘扫描文件",
                    detail = "已扫描 $searchVisited 个目录 · 找到 ${searchResults.size} 个 · 结果会一个个冒出来"
                )
            } else if (searchDone) {
                Text("搜索完成 · 找到 ${searchResults.size} 个文件",
                    fontSize = 14.3.sp, color = GreySub,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(searchResults, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                if (searchDone && searchResults.isEmpty()) item { EmptyHint("没有找到匹配的文件") }
            }
        } else if (loading) {
            FullScreenScanning("正在扫描全机文件", "正在读取系统索引与手机存储，稍等片刻")
        } else {
            val cutoff = if (timeWindow == 0) 0L else
                System.currentTimeMillis() - timeWindow * 24L * 60 * 60 * 1000
            val filtered = files.filter { f ->
                (filter == null || f.kind == filter) && f.modified >= cutoff
            }
            val shown = when (sortMode) {
                0 -> filtered.sortedByDescending { it.modified }
                1 -> filtered.sortedBy { it.modified }
                2 -> filtered.sortedWith(compareBy<FileItem>({ it.name.lowercase() }, { it.path }))
                3 -> filtered.sortedWith(compareByDescending<FileItem> { it.name.lowercase() })
                4 -> filtered.sortedByDescending { it.size }
                5 -> filtered.sortedBy { it.size }
                6 -> filtered.sortedWith(compareBy<FileItem>({ it.kind.ordinal }, { it.name.lowercase() }))
                else -> filtered
            }
            val sortLabel = when (sortMode) {
                0 -> "时间↓"; 1 -> "时间↑"; 2 -> "名称A→Z"; 3 -> "名称Z→A"
                4 -> "大小↓"; 5 -> "大小↑"; 6 -> "类型"; else -> "时间↓"
            }
            val scopeLabel = when (timeWindow) { 1 -> "今天"; 7 -> "近7天"; 30 -> "近30天"; else -> "全部" }
            val listStillScanning = fsFullScanRunning || privateScanRunning ||
                (ShizukuRepo.state(context).usable && cachedPrivate == null) || cachedFsFull == null
            Text("${scopeLabel}新增 ${shown.size} 个文件 · ${if (grouped) "按来源分组" else sortLabel}",
                fontSize = 14.3.sp, color = GreySub,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
            if (grouped) {
                GroupedFilesList(shown) { f -> openFile(context, File(f.path)) }
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(shown, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                    if (shown.isEmpty()) item {
                        val stillScanning = fsFullScanRunning || privateScanRunning ||
                            (ShizukuRepo.state(context).usable && cachedPrivate == null) || cachedFsFull == null
                        if (stillScanning) {
                            FullScreenScanning("还在扫描手机文件",
                                "找到的文件会自动出现，不用手动刷新")
                        } else {
                            EmptyHint("这个时间范围内没有新文件")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FileRow(f: FileItem, onClick: () -> Unit) {
    val selected = f.path in selectedPaths
    Row(
        Modifier.fillMaxWidth().height(Compact.ROW_H).combinedClickable(
            onClick = { if (selectionMode) toggleSelected(f.path) else onClick() },
            onLongClick = { if (selectionMode) toggleSelected(f.path) else actionTarget = f.path }
        )
            .background(if (selected) BlueLight else Color.White).padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { toggleSelected(f.path) },
                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = BlueMain, uncheckedColor = GreySub))
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.size(46.8.dp).background(BlueLight, RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center) { Text(f.kind.emoji, fontSize = 23.4.sp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, fontSize = 19.5.sp, fontWeight = FontWeight.Medium, color = InkDark,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${f.displaySize} · ${f.displayTime} · 来自${f.source}",
                fontSize = 13.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = GreySub, modifier = Modifier.size(23.4.dp))
    }
    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
}

// ---------- 分类 ----------

@Composable
fun CategoriesTab() {
    val context = LocalContext.current
    val files = cachedNewFiles ?: emptyList()   // 只读全局 State，与最新文件页共用，切页零重算
    val loading = cachedFilesLoading
    var opened by remember { mutableStateOf<FileKind?>(null) }

    if (loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LoadingIndicator()
        }
        return
    }

    if (opened != null) {
        val kind = opened!!
        val list = sortFileItems(files.filter { it.kind == kind }, categorySortMode)
        val mediaGrid = kind == FileKind.IMAGE || kind == FileKind.VIDEO
        var gridMode by remember(kind) { mutableStateOf(true) }
        val listState = rememberSortListState()
        val gridState = rememberSortGridState()
        val listKey = list.joinToString("|") { it.path }
        LaunchedEffect(listKey, selectionMode) { selectionSource = list.map { it.path } }
        Column(Modifier.fillMaxSize().background(Color.White).swipeBack { exitSelection(); opened = null }) {
            CompactSubTitle("${kind.emoji} ${kind.label}（${list.size}）", { exitSelection(); opened = null }) {
                SortButton(categorySortMode) { categorySortMode = it }
                if (mediaGrid) {
                    CompactIconBtn(if (gridMode) "列表" else "网格", onClick = { gridMode = !gridMode }) {
                        Icon(if (gridMode) Icons.Filled.ViewList else Icons.Filled.GridView,
                            if (gridMode) "列表" else "网格", tint = BlueMain, modifier = Modifier.size(23.4.dp))
                    }
                }
            }
            if (mediaGrid && gridMode) {
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    state = gridState,
                    columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(responsiveCols(3, 4, 5)),
                    modifier = Modifier.fillMaxSize().weight(1f),
                    contentPadding = PaddingValues(4.dp)
                ) {
                    gridItems(list, key = { it.path }) { f ->
                        MediaThumb(f) { openFile(context, File(f.path)) }
                    }
                }
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(list, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                    if (list.isEmpty()) item { EmptyHint("暂无${kind.label}") }
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).swipeBack { drawerOpen = true }) {
            Text("文件分类", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.padding(horizontal = 5.dp).height(Compact.SUBTITLE_H),
                lineHeight = Compact.SUBTITLE_SP)
            TimingLine("分类")
            val groups = FileKind.entries.map { k -> k to files.count { it.kind == k } }
            groups.chunked(responsiveCols(2, 3, 4)).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { (k, count) ->
                        Card(
                            modifier = Modifier.weight(1f).heightIn(min = 101.4.dp).clickable { exitSelection(); opened = k },
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(2.dp)
                        ) {
                            Column(Modifier.fillMaxSize().padding(12.dp),
                                verticalArrangement = Arrangement.Center) {
                                Text(k.emoji, fontSize = 31.2.sp)
                                Spacer(Modifier.height(3.dp))
                                Text("${k.label}  $count", fontSize = 18.2.sp,
                                    fontWeight = FontWeight.Medium, color = InkDark)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

// ---------- 工具 ----------

@Composable
fun ToolsTab() {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    Column(Modifier.fillMaxSize().verticalScroll(scrollState).swipeBack { drawerOpen = true }) {
        Text("工具", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.padding(horizontal = 5.dp).height(Compact.SUBTITLE_H),
            lineHeight = Compact.SUBTITLE_SP)

        // 全部工具平铺，统一卡片规格（手机 2 列 / 平板 3 列 / 大屏 4 列 × 固定高度）
        val toolCols = responsiveCols(2, 3, 4)
        val allTools = listOf(
            Triple("🗑", "回收站") { exitSelection(); showExtraTools = true },
            Triple("💻", "从PC访问") { exitSelection(); showPcAccess = true },
            Triple("🌐", "我的网络") { exitSelection(); showMyNetwork = true },
            Triple("🔍", "重复文件查找") { exitSelection(); showDuplicateFinder = true },
            Triple("📊", "文件分析器") { exitSelection(); showStorageAnalyzer = true },
            Triple("🔖", "路径书签") { exitSelection(); showBookmarkManager = true },
            Triple("⭐", "收藏") { exitSelection(); showFavorites = true },
            Triple("🧹", "清理垃圾") { exitSelection(); showClean = true },
            Triple("🎞", "视频转 GIF") { exitSelection(); showVideoGif = true }
        )
        allTools.chunked(toolCols).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { (emoji, label, action) ->
                    Card(modifier = Modifier.weight(1f).height(93.6.dp).clickable(onClick = action),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(2.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(emoji, fontSize = 28.6.sp); Spacer(Modifier.width(8.dp))
                            Text(label, fontSize = 16.9.sp, color = InkDark, fontWeight = FontWeight.Medium, softWrap = true)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun ActionRow(f: FileItem, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(f.kind.emoji, fontSize = 28.6.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, fontSize = 19.5.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(f.displaySize, fontSize = 13.sp, color = GreySub)
        }
        Button(onClick = onAction, modifier = Modifier.height(46.8.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain),
            contentPadding = PaddingValues(horizontal = 12.dp)) { Text("$action 执行", fontSize = 15.6.sp) }
    }
    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
}

// ---------- 应用 ----------

@Composable
fun AppsTab() {
    val context = LocalContext.current
    val apps = cachedApps ?: emptyList()   // 只读全局 State，切页零重算
    val loading = cachedAppsLoading
    var query by remember { mutableStateOf("") }
    var subTab by remember { mutableIntStateOf(0) }  // 0=已安装 1=安装包文件
    var appFilter by remember { mutableIntStateOf(0) }  // 0=全部 1=用户 2=系统
    var askGoApk by remember { mutableStateOf<String?>(null) }
    val listState = rememberSortListState()
    val scope = rememberCoroutineScope()
    val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/安装包")

    Column(Modifier.fillMaxSize().background(Color.White)
        .swipeTabSwitch(subTab, 2, { exitSelection(); subTab = it }, { drawerOpen = true })) {
        Text("应用与安装包", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.padding(horizontal = 5.dp).height(Compact.SUBTITLE_H),
            lineHeight = Compact.SUBTITLE_SP)
        TimingLine("应用")
        CompactTabRow(subTab, listOf("已安装应用", "安装包文件")) { exitSelection(); subTab = it }
        if (subTab == 1) {
            ApkFilesTab(embedded = true)
            return@Column
        }
        Row(Modifier.padding(horizontal = 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("提取已安装应用至 ", fontSize = 13.sp, color = GreySub)
            Text(outDir.name, fontSize = 13.sp, color = BlueMain, fontWeight = FontWeight.Medium,
                modifier = Modifier.clickable { exitSelection(); browseNavigateTo(outDir.absolutePath) })
        }
        CompactSearchBox(query, { query = it }, "搜索应用名或包名",
            Modifier.fillMaxWidth().padding(horizontal = 5.dp))
        Spacer(Modifier.height(1.dp))   // 搜索框↔筛选Chip 间隔 1dp
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "全部", 1 to "用户应用", 2 to "系统应用").forEach { (v, label) ->
                    CompactChip(appFilter == v, label) { appFilter = v }
                }
            }
            SortMenu(APP_SORT_LABELS, appSortMode, { appSortMode = it }, Modifier.size(39.dp))
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
        } else {
            val shown = apps.filter { a ->
                (query.isBlank() || a.label.contains(query, true) || a.packageName.contains(query, true)) &&
                        (appFilter == 0 || (appFilter == 2) == a.system)
            }.let { list ->
                when (appSortMode) {
                    1 -> list.sortedWith(compareBy<AppItem>({ it.label.lowercase(java.util.Locale.ROOT) }, { it.packageName }))
                    2 -> list.sortedByDescending { it.label.lowercase(java.util.Locale.ROOT) }
                    3 -> list.sortedByDescending { it.apkSize }
                    4 -> list.sortedBy { it.apkSize }
                    5 -> list.sortedByDescending { it.sdk }
                    6 -> list.sortedWith(compareBy({ it.system }, { it.label.lowercase(java.util.Locale.ROOT) }))
                    else -> list
                }
            }
            Text("共 ${shown.size} 个应用", fontSize = 13.sp, color = GreySub,
                modifier = Modifier.padding(horizontal = 5.dp).height(Compact.STAT_H),
                lineHeight = 13.sp)
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(shown, key = { it.packageName }) { a ->
                    Row(Modifier.fillMaxWidth().height(Compact.ROW_H)
                        .combinedClickable(
                            onClick = { exitSelection(); appDetailPackage = a.packageName },
                            onLongClick = { appActionPkg = a.packageName }
                        )
                        .padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val icon = remember(a.packageName) { loadAppIcon(context, a.packageName) }
                        Box(Modifier.size(46.8.dp).background(BlueLight, RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center) {
                            if (icon != null) Image(icon, a.label, Modifier.size(41.6.dp))
                            else Text("🤖", fontSize = 23.4.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.label, fontSize = 19.5.sp, fontWeight = FontWeight.Medium, color = InkDark,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.packageName} · v${a.version} · SDK ${a.sdk} · ${a.displaySize}${if (a.system) " · 系统" else ""}",
                                fontSize = 13.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Button(onClick = {
                            scope.launch {
                                val r = ApkHelper.export(a, outDir)
                                Toast.makeText(context, r.msg(), Toast.LENGTH_LONG).show()
                                if (r is OpResult.Success) askGoApk = outDir.absolutePath
                            }
                        }, modifier = Modifier.height(46.8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain),
                            contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Text("提取", fontSize = 15.6.sp)
                        }
                    }
                    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
                }
            }
        }
    }
    askGoApk?.let { dir ->
        AlertDialog(
            onDismissRequest = { askGoApk = null },
            title = { Text("提取完成") },
            text = { Text("安装包已提取到：\n$dir\n\n是否前往该目录查看？") },
            confirmButton = {
                TextButton(onClick = { askGoApk = null; browseNavigateTo(dir) }) { Text("前往查看") }
            },
            dismissButton = { TextButton(onClick = { askGoApk = null }) { Text("留在当前") } }
        )
    }
}
