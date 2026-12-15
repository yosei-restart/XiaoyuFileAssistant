@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.laoyu.fileassistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

// ==================== 覆盖层开关（放这里，closeAllOverlays 在 Ui.kt 里统一清） ====================
var showDuplicateFinder by mutableStateOf(false)
var showStorageAnalyzer by mutableStateOf(false)
var showBookmarkManager by mutableStateOf(false)
var appDetailPackage by mutableStateOf<String?>(null)
var archivePreviewPath by mutableStateOf<String?>(null)
var showBatchRename by mutableStateOf(false)
var showMultiTabInfo by mutableStateOf(false)
var bookmarksEpoch by mutableIntStateOf(0)

// ==================== 1. 重复文件查找 ====================
object DuplicateFinder {
    data class Group(val size: Long, val files: List<FileItem>)

    /** 按 size 分组 → 大小相同的再算前 64KB 的 MD5，避免读整个大文件 */
    suspend fun find(items: List<FileItem>): List<Group> = withContext(Dispatchers.IO) {
        items.filter { it.size > 0 }.groupBy { it.size }
            .filter { it.value.size > 1 }.values
            .flatMap { sameSize ->
                sameSize.groupBy { f -> headMd5(File(f.path)) }.values.filter { it.size > 1 }
            }
            .map { Group(it[0].size, it) }
            .sortedByDescending { it.size * (it.files.size - 1) }
    }

    private fun headMd5(f: File): String = try {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(65536)
        FileInputStream(f).use { input ->
            repeat(4) {
                val n = input.read(buf)
                if (n <= 0) return@repeat
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { "" }
}

// ==================== 2. 应用详情补全 + 操作 ====================
data class AppDetail(
    val label: String, val pkg: String, val version: String, val versionCode: Long,
    val minSdk: Int, val targetSdk: Int, val installer: String,
    val permissions: List<String>, val activities: Int, val services: Int,
    val signature: String, val apkMd5: String, val firstInstall: String, val lastUpdate: String
)

object AppInspector {
    suspend fun detail(context: Context, pkg: String): AppDetail = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        var flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) flags = flags or PackageManager.GET_SIGNING_CERTIFICATES
        val p: PackageInfo = pm.getPackageInfo(pkg, flags)
        val app = p.applicationInfo
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        AppDetail(
            label = app?.loadLabel(pm)?.toString() ?: pkg,
            pkg = pkg, version = p.versionName ?: "-",
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong(),
            minSdk = app?.minSdkVersion ?: 0, targetSdk = app?.targetSdkVersion ?: 0,
            installer = try { pm.getInstallerPackageName(pkg) ?: "未知（侧载）" } catch (_: Exception) { "未知" },
            permissions = p.requestedPermissions?.toList() ?: emptyList(),
            activities = p.activities?.size ?: 0, services = p.services?.size ?: 0,
            signature = signatureMd5(p), apkMd5 = fileMd5(app?.sourceDir),
            firstInstall = fmt.format(java.util.Date(p.firstInstallTime)),
            lastUpdate = fmt.format(java.util.Date(p.lastUpdateTime))
        )
    }

    private fun signatureMd5(p: PackageInfo): String {
        return try {
            val bytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                p.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION") p.signatures?.firstOrNull()?.toByteArray()
            } ?: return "不可用"
            val md = MessageDigest.getInstance("SHA-256").digest(bytes)
            md.joinToString("") { "%02x".format(it) }.take(32) + "…"
        } catch (_: Exception) { "不可用" }
    }

    private fun fileMd5(path: String?): String {
        if (path == null) return "不可用"
        return try {
            val md = MessageDigest.getInstance("MD5")
            FileInputStream(path).use { buf -> val b = ByteArray(65536); while (true) { val n = buf.read(b); if (n <= 0) break; md.update(b, 0, n) } }
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) { "不可用" }
    }
}

// ==================== 4. 文件分析器 ====================
object StorageAnalyzer {
    data class KindStat(val kind: FileKind, val count: Int, val bytes: Long) {
        val displaySize get() = FileItem.formatSize(bytes)
    }
    fun analyze(items: List<FileItem>): List<KindStat> =
        FileKind.entries.map { k ->
            val list = items.filter { it.kind == k }
            KindStat(k, list.size, list.sumOf { it.size })
        }.filter { it.count > 0 }.sortedByDescending { it.bytes }
}

// ==================== 5. 书签/路径收藏 ====================
object Bookmarks {
    private const val PREFS = "fileassistant_bookmarks"
    private const val KEY = "paths"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<String> =
        (prefs(ctx).getStringSet(KEY, emptySet()) ?: emptySet()).toList().sorted()

    fun contains(ctx: Context, path: String): Boolean = path in (prefs(ctx).getStringSet(KEY, emptySet()) ?: emptySet())

    fun toggle(ctx: Context, path: String): Boolean {
        val set = all(ctx).toMutableSet()
        val added = if (set.contains(path)) { set.remove(path); false } else { set.add(path); true }
        prefs(ctx).edit().putStringSet(KEY, set).apply()
        bookmarksEpoch++
        return added
    }
}

// ==================== 6. 批量重命名（前缀+序号） ====================
object BatchRename {
    suspend fun run(paths: List<String>, prefix: String, start: Int): Pair<Int, String> = withContext(Dispatchers.IO) {
        var ok = 0
        paths.forEachIndexed { i, p ->
            try {
                val f = File(p)
                if (!f.exists()) return@forEachIndexed
                val ext = if (f.isDirectory || f.extension.isBlank()) "" else ".${f.extension}"
                val name = "$prefix${start + i}$ext"
                if (ExtraRepo.rename(f, name) is OpResult.Success) ok++
            } catch (_: Exception) {}
        }
        invalidateFileCache()
        ok to "已重命名 $ok/${paths.size} 个（前缀 $prefix，从 $start 开始）"
    }
}

// ==================== 8. 压缩包内预览（不解压） ====================
object ArchivePreview {
    data class Entry(val name: String, val size: Long, val isDir: Boolean) {
        val displaySize get() = FileItem.formatSize(size)
    }
    suspend fun list(file: File): List<Entry> = withContext(Dispatchers.IO) {
        val name = file.name.lowercase(Locale.ROOT)
        try {
            when {
                name.endsWith(".zip") -> ZipFile(file).use { z -> z.entries().toList().map { Entry(it.name, it.size, it.isDirectory) } }
                name.endsWith(".rar") -> com.github.junrar.Archive(file).use { a ->
                    a.fileHeaders.map { Entry(it.fileName, it.unpSize, it.isDirectory) }
                }
                name.endsWith(".7z") -> org.apache.commons.compress.archivers.sevenz.SevenZFile(file).use { z ->
                    val out = mutableListOf<Entry>()
                    while (true) { val e = z.nextEntry ?: break; out.add(Entry(e.name, e.size, e.isDirectory)) }
                    out
                }
                name.endsWith(".tar") || name.endsWith(".tar.gz") || name.endsWith(".tgz") || name.endsWith(".tar.bz2") -> {
                    var input: java.io.InputStream = FileInputStream(file)
                    if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) input = org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(input)
                    if (name.endsWith(".tar.bz2")) input = org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(input)
                    input.use { raw -> org.apache.commons.compress.archivers.tar.TarArchiveInputStream(raw).use { t ->
                        val out = mutableListOf<Entry>()
                        while (true) { val e = t.nextEntry ?: break; out.add(Entry(e.name, e.size, e.isDirectory)) }
                        out
                    } }
                }
                else -> listOf(Entry("（不支持预览此格式，请解压后查看）", 0, false))
            }
        } catch (e: Exception) {
            listOf(Entry("预览失败：${e.message}", 0, false))
        }
    }
}

// ==================== UI：重复文件查找 ====================
@Composable
fun DuplicateFinderScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var groups by remember { mutableStateOf<List<DuplicateFinder.Group>>(emptyList()) }
    var scanning by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val __t = System.currentTimeMillis()
        groups = DuplicateFinder.find(scanCached(context))
        recordTiming("查重", System.currentTimeMillis() - __t, "${groups.size}组")
        scanning = false
    }
    val wasted = groups.sumOf { it.size * (it.files.size - 1) }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        TimingLine("查重")
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("重复文件查找", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.weight(1f))
            IconButton(onClick = { scanning = true; scope.launch {
                invalidateFileCache(); groups = DuplicateFinder.find(scanCached(context)); scanning = false
            } }) { Icon(Icons.Filled.Refresh, "重新扫描", tint = BlueMain) }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = BlueMain,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (scanning) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Spacer(Modifier.height(10.dp)); Text("正在比对文件内容…", fontSize = 13.sp, color = GreySub)
                }
            }
        } else if (groups.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("✅", fontSize = 48.sp); Spacer(Modifier.height(8.dp))
                    Text("没有发现重复文件", fontSize = 14.sp, color = GreySub)
                }
            }
        } else {
            Text("发现 ${groups.size} 组重复 · 可释放约 ${FileItem.formatSize(wasted)}",
                fontSize = 13.sp, color = BlueMain, modifier = Modifier.padding(16.dp, 10.dp))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                groups.forEach { g ->
                    item {
                        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                Text("每组 ${g.files.size} 个 · 单个 ${FileItem.formatSize(g.size)}",
                                    fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                g.files.forEach { f ->
                                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(f.name, fontSize = 12.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(f.path, fontSize = 10.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        TextButton(onClick = {
                                            scope.launch {
                                                val r = withContext(Dispatchers.IO) { ExtraRepo.moveToTrash(File(f.path)) }
                                                msg = "已将 ${f.name} 移到回收站：${r.msg()}"
                                                groups = DuplicateFinder.find(scanCached(context))
                                            }
                                        }) { Text("删", color = Color(0xFFC62828), fontSize = 12.sp) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== UI：文件分析器 ====================
@Composable
fun StorageAnalyzerScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var stats by remember { mutableStateOf<List<StorageAnalyzer.KindStat>>(emptyList()) }
    var total by remember { mutableLongStateOf(0L) }
    var big by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    LaunchedEffect(Unit) {
        val __t = System.currentTimeMillis()
        val all = scanCached(context)
        stats = StorageAnalyzer.analyze(all)
        total = all.sumOf { it.size }
        big = all.sortedByDescending { it.size }.take(20)
        recordTiming("分析器", System.currentTimeMillis() - __t, "${all.size}文件")
    }
    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        TimingLine("分析器")
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("文件分析器", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("已索引文件占用", fontSize = 14.sp, color = GreySub)
                        Text(FileItem.formatSize(total), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                        Spacer(Modifier.height(12.dp))
                        stats.forEach { s ->
                            val pct = if (total == 0L) 0f else s.bytes.toFloat() / total
                            Column(Modifier.padding(vertical = 5.dp)) {
                                Row(Modifier.fillMaxWidth()) {
                                    Text("${s.kind.emoji} ${s.kind.label}", fontSize = 13.sp, color = InkDark, modifier = Modifier.weight(1f))
                                    Text("${s.displaySize} · ${(pct * 100).toInt()}%", fontSize = 12.sp, color = GreySub)
                                }
                                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth().height(6.dp),
                                    color = BlueMain, trackColor = BlueLight)
                            }
                        }
                    }
                }
            }
            item { SectionTitle("最大的 20 个文件") }
            items(big, key = { it.path }) { f ->
                Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(f.kind.emoji, fontSize = 20.sp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontSize = 13.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(f.path, fontSize = 10.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(f.displaySize, fontSize = 12.sp, color = BlueMain)
                }
                Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
            }
        }
    }
}

// ==================== UI：书签管理 ====================
@Composable
fun BookmarkManagerScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var paths by remember(bookmarksEpoch) { mutableStateOf(Bookmarks.all(context)) }
    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("路径书签（${paths.size}）", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark)
        }
        if (paths.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🔖", fontSize = 48.sp); Spacer(Modifier.height(8.dp))
                    Text("还没有书签", fontSize = 14.sp, color = GreySub)
                    Text("在浏览页点「☆ 加书签」收藏当前路径", fontSize = 12.sp, color = GreySub)
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(paths, key = { it }) { p ->
                    Row(Modifier.fillMaxWidth().background(Color.White).clickable {
                        browseNavigateTo(p); onClose()
                    }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("📁", fontSize = 20.sp); Spacer(Modifier.width(12.dp))
                        Text(p, fontSize = 13.sp, color = InkDark, modifier = Modifier.weight(1f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { Bookmarks.toggle(context, p); paths = Bookmarks.all(context) }) {
                            Icon(Icons.Filled.Delete, "删除书签", tint = Color(0xFFC62828))
                        }
                    }
                    Spacer(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFFEEF1F6)))
                }
            }
        }
    }
}

// ==================== UI：应用详情 + 操作 ====================
@Composable
fun AppDetailDialog(pkg: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf<AppDetail?>(null) }
    LaunchedEffect(pkg) { d = AppInspector.detail(context, pkg) }

    fun openSettings(action: String) {
        try {
            context.startActivity(Intent(action, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, "当前系统不支持此操作", Toast.LENGTH_SHORT).show()
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(d?.label ?: "应用详情") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (d == null) {
                    LoadingIndicator(); return@Column
                }
                val rows = listOf(
                    "包名" to d!!.pkg, "版本" to "${d!!.version} (${d!!.versionCode})",
                    "SDK" to "最小 ${d!!.minSdk} / 目标 ${d!!.targetSdk}",
                    "安装来源" to d!!.installer,
                    "组件" to "活动 ${d!!.activities} · 服务 ${d!!.services}",
                    "签名 SHA-256" to d!!.signature, "APK MD5" to d!!.apkMd5,
                    "安装时间" to d!!.firstInstall, "更新时间" to d!!.lastUpdate,
                    "权限（${d!!.permissions.size}）" to (d!!.permissions.joinToString("\n") { it.removePrefix("android.permission.") }
                        .ifBlank { "无" })
                )
                rows.forEach { (k, v) ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(k, fontSize = 11.sp, color = GreySub)
                        Text(v, fontSize = 12.sp, color = InkDark)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("应用管理", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { openSettings(Intent.ACTION_UNINSTALL_PACKAGE) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) { Text("卸载", fontSize = 12.sp) }
                    Button(onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }, modifier = Modifier.weight(1f)) {
                        Text("强停/清缓存", fontSize = 12.sp)
                    }
                }
                Text("「强停/清缓存」跳转到系统应用详情页操作（Android 不开放直接强停/清缓存的公开接口）。",
                    fontSize = 10.sp, color = GreySub, modifier = Modifier.padding(top = 4.dp))
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } }
    )
}

// ==================== UI：批量重命名 ====================
@Composable
fun BatchRenameDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paths = remember { selectedPaths.toList() }
    var prefix by remember { mutableStateOf("文件_") }
    var start by remember { mutableIntStateOf(1) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("批量重命名（${paths.size} 个）") },
        text = {
            Column {
                OutlinedTextField(value = prefix, onValueChange = { prefix = it },
                    label = { Text("名称前缀") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = start.toString(), onValueChange = { start = it.toIntOrNull() ?: 1 },
                    label = { Text("起始序号") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                Text("预览：${prefix}${start}、${prefix}${start + 1}、${prefix}${start + 2} …（保留原扩展名）",
                    fontSize = 12.sp, color = GreySub)
                Text("按当前选择顺序重命名，同名会跳过。", fontSize = 11.sp, color = GreySub)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onClose(); exitSelection()
                scope.launch {
                    val (_, tip) = BatchRename.run(paths, prefix.trim(), start)
                    Toast.makeText(context, tip, Toast.LENGTH_LONG).show()
                }
            }) { Text("开始") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } }
    )
}

// ==================== UI：压缩包内预览 ====================
@Composable
fun ArchivePreviewDialog(path: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<ArchivePreview.Entry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(path) { entries = ArchivePreview.list(File(path)); loading = false }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("压缩包内容") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                if (loading) LoadingIndicator() else {
                    Text("共 ${entries.size} 项 · 压缩包 ${FileItem.formatSize(File(path).length())}",
                        fontSize = 11.sp, color = GreySub)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        items(entries) { e ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (e.isDir) "📁" else "📄", fontSize = 15.sp)
                                Spacer(Modifier.width(8.dp))
                                Text(e.name, fontSize = 12.sp, color = InkDark, modifier = Modifier.weight(1f),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (!e.isDir && e.size > 0) Text(e.displaySize, fontSize = 11.sp, color = GreySub)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } }
    )
}
