@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.laoyu.fileassistant

import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    }
}

class MainActivity : ComponentActivity() {

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { Shizuku.addRequestPermissionResultListener(shizukuPermListener) } catch (_: Exception) {}
        setContent {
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

@Composable
fun MainScreen() {
    val context = LocalContext.current
    val navScope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = androidx.compose.material3.DrawerValue.Closed)
    // 页签切换必清多选（架构保险：任何途径改 mainTab 都不留残留工具栏）
    LaunchedEffect(mainTab) { if (selectionMode) exitSelection() }
    // 后台预热两个慢列表（应用622个≈2.7s / 安装包≈11s），用户切到对应页时已缓存，避免干等
    LaunchedEffect(Unit) {
        appScope.launch {
            if (cachedApps == null) {
                val t = System.currentTimeMillis()
                cachedApps = ApkHelper.listInstalled(context)
                recordTiming("应用", System.currentTimeMillis() - t, "预热 ${cachedApps!!.size}个")
            }
        }
    }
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

    LaunchedEffect(drawerOpen) {
        if (drawerOpen) drawerState.open()
    }
    ModalNavigationDrawer(
        drawerState = drawerState,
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
            TopAppBar(
                title = { Text("文件管理助手", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = InkDark) },
                navigationIcon = {
                    IconButton(onClick = { drawerOpen = true }) {
                        Icon(Icons.Filled.Menu, "菜单", tint = BlueMain)
                    }
                },
                actions = {
                    IconButton(onClick = { showGlobalSearch = true }) {
                        Icon(Icons.Filled.Search, "全局搜索", tint = BlueMain)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                val items = listOf(
                    Icons.Filled.FiberNew to "新文件",
                    Icons.Filled.FolderOpen to "浏览",
                    Icons.Filled.Folder to "分类",
                    Icons.Filled.Build to "工具",
                    Icons.Filled.Android to "应用"
                )
                items.forEachIndexed { i, (icon, label) ->
                    NavigationBarItem(
                        selected = mainTab == i, onClick = { closeAllOverlays(); mainTab = i },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = BlueMain, selectedTextColor = BlueMain,
                            indicatorColor = BlueLight, unselectedIconColor = GreySub, unselectedTextColor = GreySub
                        )
                    )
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
                            pullRefreshEpoch++         // 只通知「靠下拉刷新」的页（最新文件页）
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
            if (showCloudDrive) CloudDriveScreen(onClose = { showCloudDrive = false })
            if (htmlChoicePath != null) HtmlChoiceDialog()
            if (htmlViewerPath != null) HtmlWebViewScreen(onClose = { htmlViewerPath = null })
            if (mediaPlayingPath != null) MediaPlayerScreen(onClose = { mediaPlayingPath = null })
            if (propsFilePath != null) FilePropsDialog()
            if (actionTarget != null) FileActionSheet()
            if (renameTarget != null) RenameDialog()
            if (showFavorites) FavoritesScreen(onClose = { showFavorites = false })
            if (showClean) CleanScreen(onClose = { showClean = false })
            if (showVideoGif) VideoToGifScreen(onClose = { showVideoGif = false })
            if (showDuplicateFinder) DuplicateFinderScreen(onClose = { showDuplicateFinder = false })
            if (showStorageAnalyzer) StorageAnalyzerScreen(onClose = { showStorageAnalyzer = false })
            if (showBookmarkManager) BookmarkManagerScreen(onClose = { showBookmarkManager = false })
            if (appDetailPackage != null) AppDetailDialog(pkg = appDetailPackage!!, onClose = { appDetailPackage = null })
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
    var files by remember { mutableStateOf(cachedNewFiles ?: emptyList()) }
    var loading by remember { mutableStateOf(cachedNewFiles == null) }
    var filter by remember { mutableStateOf<FileKind?>(null) }
    var query by remember { mutableStateOf("") }
    var timeWindow by remember { mutableIntStateOf(7) }  // 0=全部 1=今天 7=近7天 30=近30天
    var grouped by remember { mutableStateOf(false) }  // 按来源分组
    var sortMode by remember { mutableIntStateOf(0) }  // 0=时间↓ 1=时间↑ 2=名称↑ 3=名称↓ 4=大小↓ 5=大小↑ 6=类型
    var showSortMenu by remember { mutableStateOf(false) }
    var refreshed by remember { mutableIntStateOf(0) }
    val shizukuState = remember(refreshed, shizukuEpoch) { ShizukuRepo.state(context) }
    var privateCount by remember { mutableIntStateOf(0) }
    var firstRun by remember { mutableStateOf(true) }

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

    // 本页在「下拉刷新 / 顶部刷新 / Shizuku 变化 / 后台扫描补充完成」时重扫。
    // 不监听 fileChangeEpoch：其他页的文件变动不会打断当前页（用户要求）。
    // backgroundReadyEpoch 只在后台全量/私有扫描完成时触发，解决「诊断行写完成但列表仍空」。
    val bgReadySnapshot = remember { mutableIntStateOf(backgroundReadyEpoch) }
    LaunchedEffect(refreshed, shizukuEpoch, pullRefreshEpoch, backgroundReadyEpoch, selectionMode, searching) {
        if (searching || selectionMode) return@LaunchedEffect  // 搜索中/多选中不打断
        val bgJustReady = bgReadySnapshot.intValue != backgroundReadyEpoch
        bgReadySnapshot.intValue = backgroundReadyEpoch
        if (firstRun) {
            firstRun = false
            cachedNewFiles?.let { files = it; loading = false; return@LaunchedEffect }
        }
        // 后台刚补充完数据：缓存已被清，必须真正重扫，不能再吃旧缓存
        if (!bgJustReady && cachedNewFiles != null) {
            files = cachedNewFiles!!; loading = false; return@LaunchedEffect
        }
        loading = true
        val result = scanCached(context)  // 已含系统索引 + 全量FS + Shizuku 私有目录结果
        privateCount = result.count { it.source == "微信" || it.source == "QQ" }
        cachedNewFiles = result
        files = result
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("最新文件", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = InkDark,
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
                        DropdownMenuItem(text = { Text(label, fontSize = 13.sp) }, onClick = {
                            sortMode = idx; showSortMenu = false
                        })
                    }
                }
            }
            IconButton(onClick = { invalidateFileCache(); refreshed++ }) { Icon(Icons.Filled.Refresh, "刷新", tint = BlueMain) }
        }

        // Shizuku 状态条：点击安装/授权/刷新私有目录
        val shizukuLabel = when {
            !shizukuState.installed -> "安装 Shizuku → 解锁微信/QQ 私有目录"
            !shizukuState.running -> "启动 Shizuku（无线调试）→ 解锁私有目录"
            !shizukuState.granted -> "授权 Shizuku 给文件管理助手 → 解锁私有目录"
            else -> "Shizuku 已连接 · 私有目录 $privateCount 个文件（点击刷新）"
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
            .clickable {
                when {
                    !shizukuState.installed -> openShizukuInstall(context)
                    !shizukuState.granted -> ShizukuRepo.requestPermission(shizukuPermListener)
                    else -> { invalidateFileCache(); cachedPrivate = null; refreshed++ }
                }
            }
            .background(if (shizukuState.usable) Color(0xFFE8F7EF) else BlueLight, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("🔑", fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            Text(shizukuLabel, fontSize = 11.sp, color = if (shizukuState.usable) Color(0xFF0F6E56) else BlueMain,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!shizukuState.usable) Icon(Icons.Filled.ChevronRight, null, tint = BlueMain,
                modifier = Modifier.size(14.dp))
        }
        if (scanDiag.isNotBlank()) {
            Text(scanDiag, fontSize = 9.sp, color = GreySub,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 1.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        // 紧凑搜索框：自绘边框 + BasicTextField，38dp 高度内文字垂直居中，不再被裁剪
        Box(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                .height(38.dp)
                .border(1.dp, BlueMain, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, null, tint = GreySub, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = InkDark),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (query.isBlank()) Text("搜索文件名", fontSize = 14.sp, color = GreySub)
                        inner()
                    }
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val windows = listOf(1 to "今天", 7 to "近7天", 30 to "近30天", 0 to "全部")
            windows.forEach { (days, label) ->
                FilterChip(
                    selected = timeWindow == days,
                    onClick = { timeWindow = days },
                    label = { Text(label, fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = BlueMain, selectedLabelColor = Color.White
                    )
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            KindChip(null, filter == null) { filter = null }
            FileKind.entries.forEach { k -> KindChip(k, filter == k) { filter = k } }
        }

        if (searching) {
            // ===== 实时搜索模式：边扫边追加，带进度条，扫完才完整 =====
            if (searchScanning) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp), color = BlueMain,
                        trackColor = BlueLight)
                    Spacer(Modifier.height(4.dp))
                    Text("正在扫描全机文件… 已扫描 $searchVisited 个目录，找到 ${searchResults.size} 个",
                        fontSize = 11.sp, color = GreySub)
                }
            } else if (searchDone) {
                Text("搜索完成 · 找到 ${searchResults.size} 个文件",
                    fontSize = 11.sp, color = GreySub,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(searchResults, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                if (searchDone && searchResults.isEmpty()) item { EmptyHint("没有找到匹配的文件") }
            }
        } else if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("正在扫描全机文件…", color = GreySub, fontSize = 14.sp)
                }
            }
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
            Text("${scopeLabel}新增 ${shown.size} 个文件${if (listStillScanning) " · 后台扫描中…" else ""} · ${if (grouped) "按来源分组" else sortLabel}",
                fontSize = 11.sp, color = if (listStillScanning) BlueMain else GreySub,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            if (grouped) {
                GroupedFilesList(shown) { f -> openFile(context, File(f.path)) }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(shown, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                    if (shown.isEmpty()) item {
                        val stillScanning = fsFullScanRunning || privateScanRunning ||
                            (ShizukuRepo.state(context).usable && cachedPrivate == null) || cachedFsFull == null
                        if (stillScanning) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp)) {
                                LoadingIndicator()
                                Spacer(Modifier.height(12.dp))
                                Text("还在扫描手机文件…", color = GreySub, fontSize = 14.sp)
                                Spacer(Modifier.height(4.dp))
                                Text("稍等片刻，找到的文件会自动出现", color = GreySub, fontSize = 12.sp)
                            }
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
        Modifier.fillMaxWidth().combinedClickable(
            onClick = { if (selectionMode) toggleSelected(f.path) else onClick() },
            onLongClick = { if (selectionMode) toggleSelected(f.path) else actionTarget = f.path }
        )
            .background(if (selected) BlueLight else Color.White).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { toggleSelected(f.path) },
                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = BlueMain, uncheckedColor = GreySub))
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.size(40.dp).background(BlueLight, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) { Text(f.kind.emoji, fontSize = 20.sp) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = InkDark,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text("${f.displaySize} · ${f.displayTime} · 来自${f.source}",
                fontSize = 12.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = GreySub, modifier = Modifier.size(18.dp))
    }
    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
}

// ---------- 分类 ----------

@Composable
fun CategoriesTab() {
    val context = LocalContext.current
    var files by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var opened by remember { mutableStateOf<FileKind?>(null) }

    LaunchedEffect(fileChangeEpoch) {
        val __t = System.currentTimeMillis()
        files = scanCached(context)
        recordTiming("分类", System.currentTimeMillis() - __t, "${files.size}文件")
        loading = false
    }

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
        val listKey = list.joinToString("|") { it.path }
        LaunchedEffect(listKey, selectionMode) { selectionSource = list.map { it.path } }
        Column(Modifier.fillMaxSize().background(Color.White)) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { exitSelection(); opened = null }) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
                Text("${kind.emoji} ${kind.label}（${list.size}）", fontSize = 18.sp,
                    fontWeight = FontWeight.Bold, color = InkDark, modifier = Modifier.weight(1f))
                SortButton(categorySortMode) { categorySortMode = it }
                if (mediaGrid) {
                    IconButton(onClick = { gridMode = !gridMode }) {
                        Icon(if (gridMode) Icons.Filled.ViewList else Icons.Filled.GridView,
                            if (gridMode) "列表" else "网格", tint = BlueMain)
                    }
                }
            }
            if (mediaGrid && gridMode) {
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize().weight(1f),
                    contentPadding = PaddingValues(4.dp)
                ) {
                    gridItems(list, key = { it.path }) { f ->
                        MediaThumb(f) { openFile(context, File(f.path)) }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(list, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                    if (list.isEmpty()) item { EmptyHint("暂无${kind.label}") }
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text("文件分类", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.padding(20.dp))
            TimingLine("分类")
            val groups = FileKind.entries.map { k -> k to files.count { it.kind == k } }
            groups.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { (k, count) ->
                        Card(
                            modifier = Modifier.weight(1f).heightIn(min = 96.dp).clickable { exitSelection(); opened = k },
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(2.dp)
                        ) {
                            Column(Modifier.fillMaxSize().padding(16.dp),
                                verticalArrangement = Arrangement.Center) {
                                Text(k.emoji, fontSize = 28.sp)
                                Spacer(Modifier.height(6.dp))
                                Text("${k.label}  $count", fontSize = 14.sp,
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
    val scrollState = rememberScrollState()

    Column(Modifier.fillMaxSize().verticalScroll(scrollState)) {
        Text("工具", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.padding(20.dp))

        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
            .heightIn(min = 72.dp).clickable { showExtraTools = true },
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = BlueLight)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("🧰", fontSize = 24.sp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("更多工具", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                    Text("回收站 · 快传 · 网盘 · PC访问 · 我的网络", fontSize = 11.sp, color = GreySub,
                        softWrap = true)
                }
                Icon(Icons.Filled.ChevronRight, null, tint = BlueMain)
            }
        }

        // 新工具：查重 / 分析器 / 书签（对标 ES、MiXplorer）
        val newTools = listOf(
            Triple("🔍", "重复文件查找") { exitSelection(); showDuplicateFinder = true },
            Triple("📊", "文件分析器") { exitSelection(); showStorageAnalyzer = true },
            Triple("🔖", "路径书签") { exitSelection(); showBookmarkManager = true }
        )
        newTools.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { (emoji, label, action) ->
                    Card(modifier = Modifier.weight(1f).heightIn(min = 72.dp).clickable(onClick = action),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(2.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(emoji, fontSize = 22.sp); Spacer(Modifier.width(8.dp))
                            Text(label, fontSize = 13.sp, color = InkDark, fontWeight = FontWeight.Medium, softWrap = true)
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
    Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(f.kind.emoji, fontSize = 22.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, fontSize = 14.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(f.displaySize, fontSize = 12.sp, color = GreySub)
        }
        Button(onClick = onAction, modifier = Modifier.height(36.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain),
            contentPadding = PaddingValues(horizontal = 12.dp)) { Text("$action 执行", fontSize = 12.sp) }
    }
    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
}

// ---------- 应用 ----------

@Composable
fun AppsTab() {
    val context = LocalContext.current
    var apps by remember { mutableStateOf(cachedApps ?: emptyList()) }
    var loading by remember { mutableStateOf(cachedApps == null) }
    var query by remember { mutableStateOf("") }
    var subTab by remember { mutableIntStateOf(0) }  // 0=已安装 1=安装包文件
    var appFilter by remember { mutableIntStateOf(0) }  // 0=全部 1=用户 2=系统
    var askGoApk by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/安装包")

    LaunchedEffect(fileChangeEpoch) {
        cachedApps?.let { apps = it; loading = false; recordTiming("应用", 0, "缓存命中 ${it.size}"); return@LaunchedEffect }
        val __t = System.currentTimeMillis()
        apps = ApkHelper.listInstalled(context)
        recordTiming("应用", System.currentTimeMillis() - __t, "${apps.size}个应用")
        cachedApps = apps
        loading = false
    }

    Column(Modifier.fillMaxSize().background(Color.White)) {
        Text("应用与安装包", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.padding(20.dp, 16.dp, 20.dp, 8.dp))
        TimingLine("应用")
        TabRow(selectedTabIndex = subTab, containerColor = Color.White,
            contentColor = BlueMain) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 },
                text = { Text("已安装应用") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 },
                text = { Text("安装包文件") })
        }
        if (subTab == 1) {
            ApkFilesTab(embedded = true)
            return@Column
        }
        Text("原理：复制已安装应用的原始 APK 文件到 Download/文件助手/安装包/，不重新打包、不重签名。提取出的 APK 与官方安装包一致，可重新安装（同签名可覆盖更新）。",
            fontSize = 12.sp, color = GreySub, lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text("搜索应用名或包名", fontSize = 14.sp) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = GreySub) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            shape = RoundedCornerShape(12.dp)
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "全部", 1 to "用户应用", 2 to "系统应用").forEach { (v, label) ->
                FilterChip(selected = appFilter == v, onClick = { appFilter = v },
                    label = { Text(label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = BlueMain, selectedLabelColor = Color.White))
            }
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
        } else {
            val shown = apps.filter { a ->
                (query.isBlank() || a.label.contains(query, true) || a.packageName.contains(query, true)) &&
                        (appFilter == 0 || (appFilter == 2) == a.system)
            }
            Text("共 ${shown.size} 个应用", fontSize = 12.sp, color = GreySub,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(shown, key = { it.packageName }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { exitSelection(); appDetailPackage = a.packageName }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(42.dp).background(BlueLight, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center) { Text("🤖", fontSize = 20.sp) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = InkDark,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.packageName} · v${a.version} · SDK ${a.sdk} · ${a.displaySize}${if (a.system) " · 系统" else ""}",
                                fontSize = 11.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Button(onClick = {
                            scope.launch {
                                val r = ApkHelper.export(a, outDir)
                                Toast.makeText(context, r.msg(), Toast.LENGTH_LONG).show()
                                if (r is OpResult.Success) askGoApk = outDir.absolutePath
                            }
                        }, modifier = Modifier.height(36.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain),
                            contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Text("提取", fontSize = 12.sp)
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
