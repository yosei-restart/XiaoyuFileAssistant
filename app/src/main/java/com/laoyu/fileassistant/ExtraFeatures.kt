@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.laoyu.fileassistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date
import java.util.Locale

// ---------- 浏览页：逐级文件夹 + 存储概览 ----------

@Composable
fun BrowseTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val root = Environment.getExternalStorageDirectory()
    var current by remember { mutableStateOf(root) }
    // 前进/后退历史栈：右滑返回上一级，左滑前进到下一级
    val backStack = remember { mutableStateListOf<File>() }
    val forwardStack = remember { mutableStateListOf<File>() }
    fun navigateTo(dir: File) {
        if (dir.absolutePath == current.absolutePath) return
        backStack.add(current)
        forwardStack.clear()
        current = dir
    }
    fun goBack() {
        if (backStack.isEmpty()) return
        forwardStack.add(current)
        current = backStack.removeAt(backStack.size - 1)
    }
    fun goForward() {
        if (forwardStack.isEmpty()) return
        backStack.add(current)
        current = forwardStack.removeAt(forwardStack.size - 1)
    }
    var dirs by remember { mutableStateOf<List<DirNode>>(emptyList()) }
    var files by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    // 视图切换：0=列表 1=网格
    var viewMode by remember { mutableIntStateOf(0) }
    val listState = rememberSortListState()
    val gridState = rememberSortGridState()
    // 多标签页：每个标签独立保存路径 + 前进/后退历史，切换时互不干扰
    data class TabState(val path: String, val back: List<File>, val forward: List<File>)
    val tabs = remember { mutableStateListOf(TabState(root.absolutePath, emptyList(), emptyList())) }
    var activeTab by remember { mutableIntStateOf(0) }
    // 把当前历史写入当前标签
    fun saveCurrentTab() {
        tabs[activeTab] = TabState(current.absolutePath, backStack.toList(), forwardStack.toList())
    }
    // 从目标标签恢复路径与历史
    fun loadTab(i: Int) {
        current = File(tabs[i].path)
        backStack.clear(); backStack.addAll(tabs[i].back)
        forwardStack.clear(); forwardStack.addAll(tabs[i].forward)
    }
    fun switchTab(i: Int) {
        if (i == activeTab) return
        saveCurrentTab()
        activeTab = i
        loadTab(i)
    }
    fun addTab() {
        saveCurrentTab()
        tabs.add(TabState(current.absolutePath, emptyList(), emptyList()))
        activeTab = tabs.lastIndex
    }
    fun closeTab(i: Int) {
        if (tabs.size <= 1) return
        tabs.removeAt(i)
        activeTab = activeTab.coerceAtMost(tabs.lastIndex)
        loadTab(activeTab)
    }

    LaunchedEffect(browseTargetPending) {
        browseTargetPending?.let { target ->
            val dir = File(target)
            if (dir.exists()) {
                backStack.clear(); forwardStack.clear()
                if (dir.isDirectory) current = dir else {
                    current = dir.parentFile ?: root
                }
            }
            browseTargetPending = null
        }
    }

    LaunchedEffect(current, fileChangeEpoch) {
        // 标签名跟随当前路径实时更新（进入子目录后标签显示新目录名）
        if (tabs[activeTab].path != current.absolutePath) saveCurrentTab()
        loading = true
        val __t = System.currentTimeMillis()
        dirs = ExtraRepo.listDirs(current)
        files = withContext(Dispatchers.IO) {
            (current.listFiles()?.filter { it.isFile && it.length() > 0 }?.map { FileItem.from(it) } ?: emptyList())
                .sortedByDescending { it.modified }
        }
        recordTiming("浏览", System.currentTimeMillis() - __t)
        loading = false
    }

    // 浏览页多选范围 = 当前目录的文件夹 + 文件（供工具栏「全选」使用）。
    // 缺失时全选会回退到 cachedScan 即全机文件——误删风险极大，必须限定为当前目录。
    val browseScopeKey = current.absolutePath + "|" + dirs.joinToString(",") { it.path } + "|" + files.joinToString(",") { it.path }
    LaunchedEffect(browseScopeKey) {
        selectionSource = dirs.map { it.path } + files.map { it.path }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        TimingLine("浏览")
        // 常用路径快捷入口（整合抽屉里的主目录/根目录/下载/DCIM）
        Row(Modifier.fillMaxWidth().height(Compact.CHIP_H).horizontalScroll(rememberScrollState())
            .padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val shortcuts = listOf(
                "内部存储" to root,
                "根目录" to File("/"),
                "下载" to File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), ""),
                "相机" to File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "")
            )
            shortcuts.forEach { (label, dir) ->
                CompactChip(current.absolutePath == dir.absolutePath, label) { navigateTo(dir) }
            }
        }

        // 多标签栏：点标签切换，长按关闭，+ 新建
        Row(Modifier.fillMaxWidth().height(Compact.CHIP_H).horizontalScroll(rememberScrollState())
            .padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEachIndexed { i, tab ->
                val name = File(tab.path).name.ifBlank { "/" }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (i == activeTab) BlueMain else Color(0xFFE8EBF0),
                    modifier = Modifier.padding(end = 6.dp).combinedClickable(
                        onClick = { switchTab(i) },
                        onLongClick = { closeTab(i) }
                    )
                ) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontSize = 15.6.sp, color = if (i == activeTab) Color.White else InkDark,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (tabs.size > 1) {
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Filled.Close, "关闭标签", tint = if (i == activeTab) Color.White else GreySub,
                                modifier = Modifier.size(18.2.dp).clickable { closeTab(i) })
                        }
                    }
                }
            }
            CompactIconBtn("新建标签", onClick = { addTab() }) {
                Icon(Icons.Filled.Add, "新建标签", tint = BlueMain, modifier = Modifier.size(23.4.dp))
            }
        }

        // 路径面包屑 + 前进/后退（也可在列表区左右滑动）
        Row(Modifier.fillMaxWidth().height(Compact.CHIP_H).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            CompactIconBtn("后退（右滑）", onClick = { if (backStack.isNotEmpty()) goBack() }) {
                Icon(Icons.Filled.ArrowBack, "后退（右滑）",
                    tint = if (backStack.isNotEmpty()) BlueMain else Color(0xFFC8CFDA), modifier = Modifier.size(23.4.dp))
            }
            CompactIconBtn("前进（左滑）", onClick = { if (forwardStack.isNotEmpty()) goForward() }) {
                Icon(Icons.Filled.ArrowForward, "前进（左滑）",
                    tint = if (forwardStack.isNotEmpty()) BlueMain else Color(0xFFC8CFDA), modifier = Modifier.size(23.4.dp))
            }
            Text(
                current.absolutePath.removePrefix(root.absolutePath).ifBlank { "/" },
                fontSize = 16.9.sp, color = BlueMain, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            CompactIconBtn("上级", onClick = { if (current != root) navigateTo(current.parentFile ?: root) }) {
                Icon(Icons.Filled.ArrowUpward, "上级", tint = BlueMain, modifier = Modifier.size(23.4.dp))
            }
            // 排序方式
            SortButton(browseSortMode) { browseSortMode = it }
            // 视图切换（列表/网格）
            CompactIconBtn("切换视图", onClick = { viewMode = if (viewMode == 0) 1 else 0 }) {
                Icon(if (viewMode == 0) Icons.Filled.GridView else Icons.Filled.ViewList, "切换视图", tint = BlueMain,
                    modifier = Modifier.size(23.4.dp))
            }
            // 当前路径加书签（实心=已收藏，空心=未收藏，点后随 bookmarksEpoch 实时刷新）
            val bookmarked = bookmarksEpoch.let { Bookmarks.contains(context, current.absolutePath) }
            CompactIconBtn("书签", onClick = {
                val added = Bookmarks.toggle(context, current.absolutePath)
                Toast.makeText(context, if (added) "已加入书签" else "已取消书签", Toast.LENGTH_SHORT).show()
            }) {
                Icon(if (bookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                    if (bookmarked) "取消书签" else "加书签", tint = BlueMain, modifier = Modifier.size(23.4.dp))
            }
            if (clipboardPath != null || clipboardPaths.isNotEmpty()) {
                CompactIconBtn("粘贴", onClick = {
                    // 单选剪贴板 + 多选剪贴板统一处理
                    val srcs = (clipboardPath?.let { listOf(it) } ?: emptyList()) + clipboardPaths
                    val isCut = clipboardCut
                    clipboardPath = null; clipboardPaths = emptyList()
                    scope.launch {
                        var ok = 0
                        withContext(Dispatchers.IO) {
                            srcs.forEach { p ->
                                try {
                                    val f = File(p)
                                    if (!f.exists()) return@forEach
                                    if (isCut) ExtraRepo.moveTo(f, current) else ExtraRepo.copyTo(f, current)
                                    ok++
                                } catch (_: Exception) {}
                            }
                        }
                        invalidateFileCache()
                        Toast.makeText(context, "已${if (isCut) "移动" else "复制"} $ok/${srcs.size} 项到 ${current.name}",
                            Toast.LENGTH_SHORT).show()
                        dirs = ExtraRepo.listDirs(current)
                        files = withContext(Dispatchers.IO) {
                            (current.listFiles()?.filter { it.isFile && it.length() > 0 }?.map { FileItem.from(it) } ?: emptyList())
                                .sortedByDescending { it.modified }
                        }
                    }
                }) { Icon(Icons.Filled.ContentPaste, "粘贴", tint = BlueMain, modifier = Modifier.size(23.4.dp)) }
            }
        }

        val sortedFiles = sortFileItems(files, browseSortMode)
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
        } else {
            // 浏览页手势：仅确认「水平」拖动才触发，避免文件行 combinedClickable 拦截导致右滑无效
            // 多选态优先：右滑先撤销多选；无历史时右滑打开侧栏（用户要求：没有上一层文件夹，右滑就是打开侧栏）
            val swipeMod = Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    if (drag != null) {
                        var total = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            total += (c.position - c.previousPosition).x
                            c.consume()
                            if (!c.pressed) break
                        }
                        if (total > 80f) {
                            if (selectionMode) exitSelection()
                            else if (backStack.isNotEmpty()) goBack() else drawerOpen = true
                        } else if (total < -80f) goForward()
                    }
                }
            }
            if (viewMode == 1) {
                // 网格视图
                LazyVerticalGrid(state = gridState, columns = GridCells.Fixed(responsiveCols(3, 4, 5)),
                    modifier = swipeMod, contentPadding = PaddingValues(8.dp)) {
                    gridItems(dirs, key = { it.path }) { d ->
                        GridTile("📁", d.name, d.displaySize,
                            onClick = { if (selectionMode) toggleSelected(d.path) else navigateTo(File(d.path)) },
                            onLongClick = { actionTarget = d.path })
                    }
                    gridItems(sortedFiles, key = { it.path }) { f ->
                        GridTile(f.kind.emoji, f.name, f.displaySize,
                            onClick = { if (selectionMode) toggleSelected(f.path) else openFile(context, File(f.path)) },
                            onLongClick = { actionTarget = f.path })
                    }
                }
            } else LazyColumn(
                state = listState,
                modifier = swipeMod,
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(dirs, key = { it.path }) { d ->
                    val selected = d.path in selectedPaths
                    Row(Modifier.fillMaxWidth().background(if (selected) BlueLight else Color.White).combinedClickable(
                            onClick = { if (selectionMode) toggleSelected(d.path) else navigateTo(File(d.path)) },
                            onLongClick = { if (selectionMode) toggleSelected(d.path) else actionTarget = d.path }
                        ).height(Compact.ROW_H).padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (selectionMode) {
                            androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { toggleSelected(d.path) },
                                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = BlueMain, uncheckedColor = GreySub))
                            Spacer(Modifier.width(8.dp))
                        }
                        Box(Modifier.size(46.8.dp).background(BlueLight, RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center) { Text("📁", fontSize = 23.4.sp) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontSize = 19.5.sp, fontWeight = FontWeight.Medium, color = InkDark,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${d.childDirs} 文件夹 · ${d.childFiles} 文件 · ${d.displaySize}",
                                fontSize = 13.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("${d.displayTime}", fontSize = 14.3.sp, color = GreySub,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
                }
                items(sortedFiles, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                if (dirs.isEmpty() && files.isEmpty()) item { EmptyHint("此文件夹为空") }
            }
        }
    }
}

// 网格视图单格（浏览页视图切换用）
@Composable
private fun GridTile(emoji: String, name: String, sub: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(Modifier.padding(4.dp).clip(RoundedCornerShape(10.dp)).background(Color.White)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(72.8.dp).background(BlueLight, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center) { Text(emoji, fontSize = 36.4.sp) }
        Spacer(Modifier.height(6.dp))
        Text(name, fontSize = 15.6.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, fontSize = 13.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------- 来源分组（新文件页切换用） ----------

@Composable
fun GroupedFilesList(items: List<FileItem>, onOpen: (FileItem) -> Unit) {
    val groups = items.groupBy { it.source }
        .mapValues { (_, list) -> list.groupBy { groupDay(it.modified) } }
    val listState = rememberSortListState()
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        groups.forEach { (source, byDay) ->
            stickyHeader {
                Row(Modifier.fillMaxWidth().background(BlueLight).padding(horizontal = 5.dp, vertical = 2.dp)) {
                    Text("来自$source", fontSize = 16.9.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                }
            }
            byDay.forEach { (day, list) ->
                item {
                    Text(day, fontSize = 15.6.sp, color = GreySub, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                }
                items(list, key = { it.path }) { f -> FileRow(f) { onOpen(f) } }
            }
        }
    }
}

fun groupDay(ms: Long): String {
    val now = System.currentTimeMillis()
    val d = java.text.SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(ms))
    return when {
        ms >= now - 24 * 3600 * 1000 -> "刚刚 · $d"
        ms >= now - 7 * 24 * 3600 * 1000 -> "本周 · $d"
        else -> d
    }
}

// ---------- APK 文件扫描页（My APK 安装包页思路） ----------

@Composable
fun ApkFilesTab(embedded: Boolean = false) {
    val context = LocalContext.current
    val apks = cachedApkFiles ?: emptyList()   // 只读全局 State，切页零重算
    val loading = cachedApkLoading
    var query by remember { mutableStateOf("") }
    val listState = rememberSortListState()

    Column(Modifier.fillMaxSize().background(Color.White)) {
        if (!embedded) {
            Text("安装包文件", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.padding(horizontal = 5.dp).height(Compact.SUBTITLE_H),
                lineHeight = Compact.SUBTITLE_SP)
        }
        Text("点击查看权限与签名分析，点「安装」可装APP",
            fontSize = 13.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
        TimingLine("安装包")
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            CompactSearchBox(query, { query = it }, "搜索安装包", Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            SortButton(apkSortMode) { apkSortMode = it }
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
        } else {
            // mode: 0=时间↓ 1=时间↑ 2=名称↑ 3=名称↓ 4=大小↓ 5=大小↑ 6=类型(APK 无类型统一)
            val shown = apks.filter { query.isBlank() || it.name.contains(query, true) }.let {
                when (apkSortMode) {
                    1 -> it.sortedBy { a -> a.modified }
                    2 -> it.sortedBy { a -> a.name.lowercase(Locale.ROOT) }
                    3 -> it.sortedByDescending { a -> a.name.lowercase(Locale.ROOT) }
                    4 -> it.sortedByDescending { a -> a.size }
                    5 -> it.sortedBy { a -> a.size }
                    else -> it.sortedByDescending { a -> a.modified }
                }
            }
            // 全选范围 = 当前安装包列表（不只是已选中的）
            // key 用路径签名而非 List 对象：List 每次重组都是新实例，做 key 会触发重组循环淹没排序等状态更新
            val shownKey = shown.joinToString("|") { it.path }
            LaunchedEffect(shownKey, selectionMode) { selectionSource = shown.map { it.path } }
            Text("共 ${shown.size} 个安装包", fontSize = 13.sp, color = GreySub,
                modifier = Modifier.padding(horizontal = 5.dp).height(Compact.STAT_H),
                lineHeight = 13.sp)
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(shown, key = { it.path }) { a ->
                    val selected = a.path in selectedPaths
                    Row(Modifier.fillMaxWidth().heightIn(min = Compact.ROW_H)
                        .background(if (selected) BlueLight else Color.White)
                        .combinedClickable(
                            onClick = { if (selectionMode) toggleSelected(a.path) else appDetailApkPath = a.path },
                            onLongClick = { if (selectionMode) toggleSelected(a.path) else actionTarget = a.path }
                        ).padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (selectionMode) {
                            androidx.compose.material3.Checkbox(checked = selected,
                                onCheckedChange = { toggleSelected(a.path) },
                                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = BlueMain, uncheckedColor = GreySub))
                            Spacer(Modifier.width(8.dp))
                        }
                        Box(Modifier.size(46.8.dp).background(BlueLight, RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center) { Text("📱", fontSize = 23.4.sp) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.name, fontSize = 19.5.sp, color = InkDark, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            // 副标题显示完整文件名（最多两行），替代无意义的重复长路径，名称可看全
                            Text(a.name, fontSize = 13.sp, color = GreySub,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Button(onClick = {
                            try {
                                val f = File(a.path)
                                val uri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N)
                                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                else Uri.fromFile(f)
                                val i = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "application/vnd.android.package-archive")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(i)
                            } catch (e: Exception) {
                                Toast.makeText(context, "打开失败：${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }, modifier = Modifier.height(46.8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain),
                            contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Text("安装", fontSize = 15.6.sp)
                        }
                    }
                    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
                }
            }
        }
    }
}

// ---------- 回收站页（工具页「回收站」与侧栏入口共用） ----------

@Composable
fun ExtraToolsTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var trashFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var confirmDeleteFile by remember { mutableStateOf<File?>(null) }
    var confirmClearTrash by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { if (openTrash) openTrash = false }  // 消费一次侧栏标志
    LaunchedEffect(Unit) { trashFiles = ExtraRepo.listTrash() }

    fun toast(t: String) { msg = t; Toast.makeText(context, t, Toast.LENGTH_SHORT).show() }

    val scrollState = rememberSortScrollState()
    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).verticalScroll(scrollState)
        .swipeBack { showExtraTools = false }) {
        CompactSubTitle("回收站", { showExtraTools = false })
        if (msg.isNotBlank()) Text(msg, fontSize = 15.6.sp, color = BlueMain,
            modifier = Modifier.padding(horizontal = 5.dp))

        run {
            Spacer(Modifier.height(16.dp))
            val sortedTrash = sortFileItems(trashFiles.map { FileItem.from(it) }, trashSortMode)
                .map { File(it.path) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("回收站（${trashFiles.size}）", fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = InkDark, modifier = Modifier.weight(1f), lineHeight = 13.sp)
                SortButton(trashSortMode) { trashSortMode = it }
                if (trashFiles.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    // 一键恢复：全部恢复到 Download/文件助手/恢复/（非破坏性，直接执行）
                    Button(onClick = {
                        scope.launch {
                            val list = trashFiles
                            var ok = 0
                            withContext(Dispatchers.IO) {
                                list.forEach { f ->
                                    try { if (ExtraRepo.restore(f) is OpResult.Success) ok++ } catch (_: Exception) {}
                                }
                            }
                            toast("已恢复 $ok/${list.size} 项到原位置（无记录的恢复到 Download/文件助手/恢复/）")
                            trashFiles = ExtraRepo.listTrash()
                        }
                    }, modifier = Modifier.height(46.8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain)) {
                        Text("一键恢复", fontSize = 15.6.sp)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(onClick = { confirmClearTrash = true }, modifier = Modifier.height(46.8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) {
                        Text("一键清空", fontSize = 15.6.sp)
                    }
                }
            }
            if (trashFiles.isEmpty()) EmptyHint("回收站为空")
            else sortedTrash.forEach { f ->
                Row(Modifier.fillMaxWidth().height(Compact.ROW_H).background(Color.White).padding(horizontal = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (f.isDirectory) "📁 " else "") + f.name, fontSize = 19.5.sp,
                            color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(FileItem.formatSize(if (f.isDirectory) ExtraRepo.dirSize(f) else f.length()),
                            fontSize = 13.sp, color = GreySub)
                    }
                    Button(onClick = {
                        scope.launch {
                            val r = ExtraRepo.restore(f)
                            toast(r.msg())
                            trashFiles = ExtraRepo.listTrash()
                        }
                    }, modifier = Modifier.height(46.8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain)) {
                        Text("恢复", fontSize = 15.6.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { confirmDeleteFile = f }, modifier = Modifier.height(46.8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) {
                        Text("彻底删除", fontSize = 15.6.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    confirmDeleteFile?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDeleteFile = null },
            title = { Text("彻底删除") },
            text = { Text("将「${f.name}」从手机永久删除，无法恢复。确定继续？") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteFile = null
                    scope.launch {
                        val r = ExtraRepo.deleteForever(f)
                        toast(r.msg())
                        trashFiles = ExtraRepo.listTrash()
                    }
                }) { Text("永久删除", color = Color(0xFFC62828)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteFile = null }) { Text("取消") } }
        )
    }
    if (confirmClearTrash) {
        AlertDialog(
            onDismissRequest = { confirmClearTrash = false },
            title = { Text("一键清空回收站") },
            text = { Text("将回收站内 ${trashFiles.size} 项永久删除，无法恢复。确定继续？") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearTrash = false
                    scope.launch {
                        var ok = 0
                        withContext(Dispatchers.IO) {
                            trashFiles.forEach { f ->
                                try { if (ExtraRepo.deleteForever(f) is OpResult.Success) ok++ } catch (_: Exception) {}
                            }
                        }
                        toast("已清空 $ok/${trashFiles.size} 项（不可恢复）")
                        trashFiles = ExtraRepo.listTrash()
                    }
                }) { Text("全部永久删除", color = Color(0xFFC62828)) }
            },
            dismissButton = { TextButton(onClick = { confirmClearTrash = false }) { Text("取消") } }
        )
    }
}

// ---------- 文本编辑器（在查看器基础上可编辑保存） ----------

@Composable
fun TextEditorDialog(path: String, initial: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("编辑：${path.substringAfterLast('/')}") },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().height(390.dp),
                label = { Text("内容") })
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    File(path).writeText(text)
                    Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
                onClose()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } }
    )
}

// ---------- 全局搜索 ----------

@Composable
fun GlobalSearchScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var all by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(fileChangeEpoch) {
        val __t = System.currentTimeMillis()
        all = scanCached(context)  // 含系统索引 + 微信/QQ 私有目录
        recordTiming("搜索", System.currentTimeMillis() - __t, "${all.size}文件")
        loading = false
    }
    val results = if (query.isBlank()) emptyList() else
        sortFileItems(all.filter { it.name.contains(query, true) }, searchSortMode).take(200)

    Column(Modifier.fillMaxSize().background(Color.White).swipeBack(onClose)) {
        TimingLine("搜索")
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CompactIconBtn("返回", onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain, modifier = Modifier.size(23.4.dp)) }
            CompactSearchBox(query, { query = it }, "搜索全机文件名", Modifier.weight(1f))
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Spacer(Modifier.height(10.dp))
                    Text("正在建立文件索引…", fontSize = 16.9.sp, color = GreySub)
                }
            }
        } else if (query.isBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("输入关键词搜索全机文件", color = GreySub, fontSize = 18.2.sp)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("找到 ${results.size} 个结果", fontSize = 13.sp, color = GreySub, lineHeight = 13.sp,
                    modifier = Modifier.weight(1f).padding(horizontal = 5.dp).height(Compact.STAT_H))
                SortButton(searchSortMode) { searchSortMode = it }
            }
            val listState = rememberSortListState()
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(results, key = { it.path }) { f -> FileRow(f) { openFile(context, File(f.path)) } }
                if (results.isEmpty()) item { EmptyHint("没有匹配的文件") }
            }
        }
    }
}
