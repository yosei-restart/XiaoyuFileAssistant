@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.laoyu.fileassistant

import android.content.Context
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ==================== 收藏页 ====================

@Composable
fun FavoritesScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var paths by remember { mutableStateOf<List<String>>(emptyList()) }
    val listState = rememberSortListState()
    LaunchedEffect(favoritesEpoch) {
        paths = withContext(Dispatchers.IO) {
            Favorites.all(context).mapNotNull { p ->
                val f = File(p)
                if (f.exists()) FileItem.from(f) else null
            }.sortedByDescending { it.modified }.map { it.path }
        }
    }
    val items = remember(paths, favSortMode) {
        sortFileItems(paths.mapNotNull { p -> File(p).let { FileItem.from(it) } }, favSortMode)
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).swipeBack(onClose)) {
        CompactSubTitle("我的收藏（${items.size}）", onClose) {
            SortButton(favSortMode) { favSortMode = it }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("⭐", fontSize = 62.4.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("还没有收藏的文件", fontSize = 18.2.sp, color = GreySub)
                    Text("长按文件 → 属性面板 → 点「收藏」即可加入", fontSize = 15.6.sp, color = GreySub)
                }
            }
        } else {
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(items, key = { it.path }) { f ->
                    FileRow(f) { openFile(context, File(f.path)) }
                }
            }
        }
    }
}

// ==================== 清理页 ====================

@Composable
fun CleanScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<CleanItem>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var scanning by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    // 记录进入本页时的 epoch：清理过程中 moveToTrash 会多次 ++，忽略这些中间值，
    // 只在其变化时（其他页面操作 or 本页清理结束后手动 refreshTick++）重扫一次
    var epochSnapshot by remember { mutableIntStateOf(fileChangeEpoch) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshTick) {
        scanning = true
        items = Cleaner.scan(context)
        selected = emptySet()
        scanning = false
    }
    // 其他页面引起的文件变动：epoch 与快照不一致时重扫一次并更新快照
    LaunchedEffect(fileChangeEpoch) {
        if (fileChangeEpoch != epochSnapshot && !cleaning) {
            epochSnapshot = fileChangeEpoch
            refreshTick++
        }
    }
    val totalBytes = items.filter { it.path in selected }.sumOf { it.size }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).swipeBack(onClose)) {
        CompactSubTitle("清理垃圾", onClose) {
            SortMenu(CLEAN_SORT_LABELS, cleanSortMode, { cleanSortMode = it })
            CompactIconBtn("重新扫描", onClick = {
                result = ""
                refreshTick++
            }) { Icon(Icons.Filled.Refresh, "重新扫描", tint = BlueMain, modifier = Modifier.size(23.4.dp)) }
        }
        val shownItems = remember(items, cleanSortMode) {
            when (cleanSortMode) {
                1 -> items.sortedByDescending { it.size }
                2 -> items.sortedBy { it.size }
                3 -> items.sortedWith(compareBy<CleanItem> { it.name.lowercase(java.util.Locale.ROOT) })
                4 -> items.sortedByDescending { it.name.lowercase(java.util.Locale.ROOT) }
                else -> items
            }
        }
        if (result.isNotBlank()) Text(result, fontSize = 15.6.sp, color = BlueMain,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
        Card(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.padding(16.dp)) {
                Text(if (scanning) "正在扫描…" else "发现 ${items.size} 项可清理",
                    fontSize = 19.5.sp, fontWeight = FontWeight.Bold, color = InkDark)
                Text("已选 ${selected.size} 项 · ${FileItem.formatSize(totalBytes)}",
                    fontSize = 15.6.sp, color = GreySub, modifier = Modifier.padding(top = 6.dp))
                Text("清理 = 移到回收站（可在 更多工具→回收站 恢复），不硬删除。",
                    fontSize = 14.3.sp, color = GreySub, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { selected = items.map { it.path }.toSet() },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = BlueLight, contentColor = BlueMain)) {
                        Text("全选", fontSize = 16.9.sp)
                    }
                    Button(onClick = { confirm = true }, enabled = selected.isNotEmpty(),
                        modifier = Modifier.weight(1f)) { Text("清理所选", fontSize = 16.9.sp) }
                }
            }
        }
        val listState = rememberSortListState()
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(shownItems, key = { it.path }) { item ->
                val isSel = item.path in selected
                Row(Modifier.fillMaxWidth().height(Compact.ROW_H).clickable {
                    selected = if (isSel) selected - item.path else selected + item.path
                }.background(Color.White).padding(horizontal = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isSel, onCheckedChange = {
                        selected = if (it) selected + item.path else selected - item.path
                    })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, fontSize = 19.5.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${item.reason} · ${item.displaySize}", fontSize = 13.sp, color = GreySub)
                    }
                }
            }
            if (!scanning && items.isEmpty()) item { EmptyHint("没有发现可清理项，手机很干净") }
        }
    }
    // 清理中遮罩：明确反馈，避免用户以为卡死
    if (cleaning) {
        Box(Modifier.fillMaxSize().background(Color(0x99000000)),
            contentAlignment = Alignment.Center) {
            Card(shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = BlueMain, strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("正在清理…", fontSize = 18.2.sp, color = InkDark)
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("确认清理") },
            text = { Text("将 ${selected.size} 项移到回收站，可随时恢复。确定继续？") },
            confirmButton = {
                TextButton(onClick = {
                    val picked = items.filter { it.path in selected }
                    confirm = false
                    cleaning = true
                    result = "正在清理 ${picked.size} 项…"
                    scope.launch {
                        val (n, bytes) = Cleaner.clean(picked)
                        cleaning = false
                        result = "✓ 已清理 $n 项（${FileItem.formatSize(bytes)}），可在回收站恢复"
                        Toast.makeText(context, "已清理 $n 项", Toast.LENGTH_SHORT).show()
                        // 清理过程 moveToTrash 多次 ++epoch，这里同步快照并只重扫一次
                        epochSnapshot = fileChangeEpoch
                        refreshTick++
                    }
                }) { Text("确定", color = Color(0xFFC62828)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}

// ==================== 视频转 GIF ====================

@Composable
fun VideoToGifScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var videos by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var selected by remember { mutableStateOf<FileItem?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var fps by remember { mutableIntStateOf(10) }
    var seconds by remember { mutableIntStateOf(6) }
    var width by remember { mutableIntStateOf(320) }
    var name by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        videos = withContext(Dispatchers.IO) {
            scanCached(context).filter { it.kind == FileKind.VIDEO }.sortedByDescending { it.modified }
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).swipeBack(onClose)) {
        CompactSubTitle("视频转 GIF", onClose) {
            SortMenu(SORT_LABELS, videoSortMode, { videoSortMode = it })
        }
        val shownVideos = remember(videos, videoSortMode) { sortFileItems(videos, videoSortMode) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("1. 选择视频", fontSize = 18.2.sp, fontWeight = FontWeight.Bold, color = InkDark)
            if (shownVideos.isEmpty()) {
                EmptyHint("没有找到视频文件")
            } else {
                val listState = rememberSortListState()
                LazyColumn(state = listState, modifier = Modifier.heightIn(max = 338.dp)) {
                    items(shownVideos, key = { it.path }) { v ->
                        val isSel = selected?.path == v.path
                        Row(Modifier.fillMaxWidth().height(Compact.ROW_H).clickable { selected = v }
                            .background(if (isSel) BlueLight else Color.White)
                            .padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("🎬", fontSize = 26.sp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(v.name, fontSize = 19.5.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${v.displaySize} · ${v.displayTime}", fontSize = 13.sp, color = GreySub)
                            }
                            if (isSel) Icon(Icons.Filled.CheckCircle, null, tint = BlueMain)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("2. 参数设置", fontSize = 18.2.sp, fontWeight = FontWeight.Bold, color = InkDark)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = fps.toString(), onValueChange = { fps = it.toIntOrNull()?.coerceIn(5, 24) ?: 10 },
                    label = { Text("帧率") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = seconds.toString(), onValueChange = { seconds = it.toIntOrNull()?.coerceIn(1, 30) ?: 6 },
                    label = { Text("时长(秒)") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = width.toString(), onValueChange = { width = it.toIntOrNull()?.coerceIn(120, 640) ?: 320 },
                    label = { Text("宽度(px)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = name, onValueChange = { name = it },
                    label = { Text("文件名(可空)") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Text("GIF 体积受帧率/时长/宽度影响，帧数越多体积越大。", fontSize = 14.3.sp, color = GreySub)
            Spacer(Modifier.height(16.dp))
            Button(onClick = {
                val v = selected
                if (v == null) { Toast.makeText(context, "请先选择视频", Toast.LENGTH_SHORT).show(); return@Button }
                busy = true; result = "正在转换…"
                scope.launch {
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/GIF")
                    dir.mkdirs()
                    val base = name.ifBlank { v.name.substringBeforeLast('.') + "_gif" }
                    val finalName = if (base.endsWith(".gif", true)) base else "$base.gif"
                    val r = GifEncoder.convert(v.path, File(dir, finalName), width, fps, seconds)
                    result = r.message; busy = false
                    Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(62.4.dp)) {
                Text(if (busy) "转换中…" else "开始转换")
            }
            Spacer(Modifier.height(10.dp))
            if (result.isNotBlank()) Text(result, fontSize = 16.9.sp, color = BlueMain)
            Spacer(Modifier.height(6.dp))
            Text("输出目录：Download/文件助手/GIF/", fontSize = 15.6.sp, color = GreySub)
        }
    }
}

// ==================== 侧边抽屉内容 ====================

@Composable
fun AppDrawerContent(
    onClose: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().fillMaxHeight().background(Color.White)) {
        // 头部
        Column(Modifier.fillMaxWidth().background(BlueLight).padding(24.dp, 32.dp)) {
            Box(Modifier.size(72.8.dp).background(Color.White, RoundedCornerShape(28.dp)),
                contentAlignment = Alignment.Center) {
                Text("📁", fontSize = 36.4.sp)
            }
            Spacer(Modifier.height(12.dp))
            Text("文件管理助手", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark)
            Text("本地文件管理 · 无需登录", fontSize = 15.6.sp, color = GreySub)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            // 收藏
            DrawerItem("⭐", "收藏") { onNavigate("favorites") }
            DrawerItem("🔖", "路径书签") { onNavigate("bookmarks") }
            DrawerItem("🔍", "重复文件查找") { onNavigate("duplicates") }
            DrawerItem("📊", "文件分析器") { onNavigate("analyzer") }
            DrawerItem("🧹", "清理垃圾") { onNavigate("clean") }
            DrawerItem("🗑", "回收站") { onNavigate("trash") }
            DrawerItem("🎞", "视频转 GIF") { onNavigate("gif") }
            Divider(Modifier.padding(vertical = 8.dp))
            Text("本地", fontSize = 15.6.sp, color = GreySub, modifier = Modifier.padding(20.dp, 10.dp, 20.dp, 4.dp))
            DrawerItem("🏠", "主页") { onNavigate("home") }
            DrawerItem("📱", "主目录") { onNavigate("primary") }
            DrawerItem("🗂", "根目录") { onNavigate("root") }
            DrawerItem("📥", "下载") { onNavigate("download") }
            DrawerItem("💾", "内部存储") { onNavigate("storage") }
            Divider(Modifier.padding(vertical = 8.dp))
            Text("库 / 网络 / 工具", fontSize = 15.6.sp, color = GreySub, modifier = Modifier.padding(20.dp, 10.dp, 20.dp, 4.dp))
            DrawerItem("🗃", "库（分类）") { onNavigate("library") }
            DrawerItem("🌐", "网络") { onNavigate("network") }
            DrawerItem("🧰", "工具") { onNavigate("tools") }
            Divider(Modifier.padding(vertical = 8.dp))
            DrawerItem("🔒", "系统隐藏文件", actionLabel = if (hasAllFilesAccess(context)) "已开启" else "解锁") {
                if (!hasAllFilesAccess(context)) requestAllFilesAccess(context)
                else Toast.makeText(context, "已拥有所有文件访问权限", Toast.LENGTH_SHORT).show()
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DrawerItem(emoji: String, label: String, actionLabel: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(emoji, fontSize = 26.sp)
        Spacer(Modifier.width(16.dp))
        Text(label, fontSize = 19.5.sp, color = InkDark, modifier = Modifier.weight(1f))
        if (actionLabel != null) {
            Surface(color = if (actionLabel == "已开启") Color(0xFFE8F7EF) else BlueMain,
                shape = RoundedCornerShape(6.dp)) {
                Text(actionLabel, fontSize = 14.3.sp, color = if (actionLabel == "已开启") Color(0xFF0F6E56) else Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
            }
        }
    }
}
