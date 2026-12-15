@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.laoyu.fileassistant

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import android.media.MediaPlayer
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val BlueMain = Color(0xFF2563EB)
val BlueLight = Color(0xFFDCE8FF)  // 选中底色：淡蓝（原来过淡近白，用户看成灰）
val InkDark = Color(0xFF1A2233)
val GreySub = Color(0xFF7A869A)

// Shizuku 授权状态变化后 +1，触发各页重新扫描
var shizukuEpoch by mutableStateOf(0)

// 内置查看器当前文件路径（null=不显示）
var viewingPath by mutableStateOf<String?>(null)

// 更多工具页显示开关
var showExtraTools by mutableStateOf(false)
var openTrash by mutableStateOf(false)  // 侧栏进入时让工具页直接展开回收站

// 网络功能覆盖层（从PC访问 / 我的网络 / 网盘）
var showPcAccess by mutableStateOf(false)
var showMyNetwork by mutableStateOf(false)
var showCloudDrive by mutableStateOf(false)
// 文件操作覆盖层
var htmlChoicePath by mutableStateOf<String?>(null)   // HTML 打开方式选择
var mediaPlayingPath by mutableStateOf<String?>(null) // 音视频播放器
var propsFilePath by mutableStateOf<String?>(null)    // 文件属性面板
var actionTarget by mutableStateOf<String?>(null)     // 文件操作菜单目标路径
var clipboardPath by mutableStateOf<String?>(null)    // 单选复制/剪切剪贴板（长按菜单）
var clipboardPaths by mutableStateOf<List<String>>(emptyList()) // 多选复制/剪切剪贴板
var clipboardCut by mutableStateOf(false)             // true=剪切 false=复制
var renameTarget by mutableStateOf<String?>(null)     // 重命名目标
var renameDraft by mutableStateOf("")
var sharePaths by mutableStateOf<List<String>>(emptyList())   // 待分享的文件路径

// 多选批量模式
var selectionMode by mutableStateOf(false)
var selectedPaths by mutableStateOf<Set<String>>(emptySet())
var selectionSource by mutableStateOf<List<String>>(emptyList()) // 当前页全部可选路径，供全选用
fun enterSelection(path: String) {
    selectionMode = true; selectedPaths = setOf(path)
}
fun toggleSelected(path: String) {
    selectedPaths = if (path in selectedPaths) selectedPaths - path else selectedPaths + path
    if (selectedPaths.isEmpty()) exitSelection()
}
fun exitSelection() {
    selectionMode = false; selectedPaths = emptySet(); selectionSource = emptyList()
}
var compressPickerExpanded by mutableStateOf(false)   // 压缩文件选择器
// 全局操作作用域：删除/压缩等跨 Composable 操作用它，避免宿主销毁导致协程取消、进度弹窗卡死
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

// 压缩/解压进度弹窗：-1f=不显示，0..1f=进度
var opProgress by mutableFloatStateOf(-1f)
var opLabel by mutableStateOf("")
// 文件操作菜单发起的压缩/解压请求
data class ArchiveOpRequest(val path: String, val mode: String)  // mode = "zip" | "unzip"
var archiveOpRequest by mutableStateOf<ArchiveOpRequest?>(null)
// 压缩/解压完成后询问是否前往查看
var askGoTarget by mutableStateOf<String?>(null)
var afterOpTargetDir by mutableStateOf<String?>(null) // 操作完成后可前往查看的目录
var browseTargetPending by mutableStateOf<String?>(null) // 浏览页待跳转目录
var showFavorites by mutableStateOf(false)
var showClean by mutableStateOf(false)
var showVideoGif by mutableStateOf(false)
var drawerOpen by mutableStateOf(false)
var mainTab by mutableStateOf(0) // 全局当前页签，导航统一走这里
var showGlobalSearch by mutableStateOf(false)

// 收藏变动计数：收藏/取消后 +1，收藏页与属性面板据此实时刷新
var favoritesEpoch by mutableIntStateOf(0)

// 文件变动计数：删除/重命名/复制后 +1，各页 LaunchedEffect 监听它重扫列表
var fileChangeEpoch by mutableIntStateOf(0)
fun notifyFileChanged() {
    invalidateFileCache(); cachedApkFiles = null; fileChangeEpoch++
    // 不清 cachedApps：已安装应用列表与文件变动无关，清了会导致应用页无谓重扫（PackageManager 很慢）
}

// 下拉刷新计数：只由用户下拉手势 +1。最新文件页只认它，不认 fileChangeEpoch，
// 这样后台扫描/其他页文件变动都不会打断当前页（用户要求：本页除非下拉，否则不自动刷新）
var pullRefreshEpoch by mutableIntStateOf(0)

// 后台扫描补充完成计数：全量FS/私有目录扫描完成后 +1。
// 与 fileChangeEpoch 区分：这是「后台首次补全数据」，不是用户操作引起的变动。
// 最新文件页监听它补一次刷新，解决「诊断行写后台完成但列表仍空」的错位。
var backgroundReadyEpoch by mutableIntStateOf(0)

// 全局扫描缓存：切页签不重复扫描。文件变动后调 invalidateFileCache()。
var cachedScan: List<FileItem>? = null
var cachedNewFiles: List<FileItem>? = null   // 新文件页最终结果（含私有目录），切页不走重复扫描
var cachedApps: List<AppItem>? = null        // 已安装应用缓存
var cachedApkFiles: List<ApkFileItem>? = null // 安装包文件缓存
// 私有目录（微信/QQ）扫描结果独立缓存：扫描慢（真机 5~20 秒），必须异步，不阻塞首屏
var cachedPrivate: List<FileItem>? = null
var privateScanRunning = false
var privateScanEpoch by mutableIntStateOf(0)   // 私有扫描完成后 +1，触发各页合并刷新
var cachedFsFull: List<FileItem>? = null        // 全量文件系统遍历权威结果（补 MediaStore 漏项）
var fsFullScanRunning = false
fun invalidateFileCache() { cachedScan = null; cachedNewFiles = null; cachedFsFull = null }
/**
 * 统一扫描入口（分级）：
 *  ① 系统索引 MediaStore（公共目录，毫秒级）——所有人可用
 *  ② Shizuku 私有目录（微信/QQ 的 Android/data，系统索引扫不到）——授权后追加
 * 结果合并去重，缓存复用；Shizuku 授权变化由 shizukuEpoch 触发失效。
 */
// 扫描诊断信息（显示在「最新文件」页，方便定位慢在哪一段）
var scanDiag by mutableStateOf("")
// 各页面加载耗时（key=页面名，value=耗时文本）；页面顶部统一显示，方便定位慢在哪
val pageTimings = androidx.compose.runtime.mutableStateMapOf<String, String>()
fun recordTiming(page: String, ms: Long, extra: String = "") {
    pageTimings[page] = "${ms}ms" + if (extra.isBlank()) "" else " · $extra"
}

suspend fun scanCached(context: Context): List<FileItem> {
    cachedScan?.let { return it }
    val t0 = System.currentTimeMillis()
    var usedFallback = false
    val fast = FileRepo.scanFast(context)
    if (fast == null) usedFallback = true
    val tPub = System.currentTimeMillis() - t0
    // 首屏数据源优先级：全量FS（权威，含后台补全结果）> 系统索引 > 暴力
    val publicFiles = cachedFsFull ?: fast ?: FileRepo.scan(context)
    val privateFiles = cachedPrivate ?: emptyList()
    val merged = (publicFiles + privateFiles).distinctBy { it.path }
        .sortedByDescending { it.modified }
    cachedScan = merged
    val srcLabel = when {
        cachedFsFull != null -> "全量FS${cachedFsFull!!.size}"
        usedFallback -> "暴力遍历${tPub}ms"
        else -> "系统索引${tPub}ms"
    }
    val priLabel = when {
        !ShizukuRepo.state(context).usable -> "私有未启用"
        cachedPrivate == null -> "私有后台扫描中…"
        else -> "私有${cachedPrivate!!.size}"
    }
    val fsLabel = if (cachedFsFull == null) " · 全量FS补扫中…" else ""
    scanDiag = "$srcLabel · $priLabel$fsLabel · 共${merged.size}文件"
    // 后台补扫：全量文件系统遍历（权威，补 MediaStore 漏项）+ 私有目录
    startFullScanIfNeeded(context)
    startPrivateScanIfNeeded(context)
    return merged
}

/** 后台全量文件系统遍历：MediaStore 会漏（索引延迟/.nomedia/ROM 差异），用它补齐，保证「全面扫描」。 */
fun startFullScanIfNeeded(context: Context) {
    if (fsFullScanRunning || cachedFsFull != null) return
    fsFullScanRunning = true
    appScope.launch {
        val t = System.currentTimeMillis()
        val result = FileRepo.scan(context)   // 全量遍历，shouldSkip 已修正不再误杀用户目录
        val cost = System.currentTimeMillis() - t
        cachedFsFull = result
        fsFullScanRunning = false
        cachedScan = null
        cachedNewFiles = null
        scanDiag = "全量FS${result.size}个(${cost}ms) 权威 · 私有${cachedPrivate?.size ?: 0} · 共${(result + (cachedPrivate ?: emptyList())).distinctBy { it.path }.size}文件"
        fileChangeEpoch++   // 触发各页重扫合并
        backgroundReadyEpoch++   // 通知最新文件页补一次刷新
    }
}

/** 后台扫描微信/QQ 私有目录；不阻塞调用方。完成后写缓存 + 触发各页刷新。 */
fun startPrivateScanIfNeeded(context: Context) {
    if (!ShizukuRepo.state(context).usable) return
    if (privateScanRunning || cachedPrivate != null) return
    privateScanRunning = true
    appScope.launch {
        val t = System.currentTimeMillis()
        val result = ShizukuRepo.scanPrivate(context)
        val cost = System.currentTimeMillis() - t
        cachedPrivate = result
        privateScanRunning = false
        cachedScan = null           // 让下次 scanCached 重新合并私有结果
        cachedNewFiles = null
        val base = cachedFsFull?.size ?: 0
        scanDiag = "${if (base > 0) "全量FS$base" else "系统索引已缓存"} · 私有目录${cost}ms(${result.size}) · 后台补充完成"
        privateScanEpoch++          // 各页 LaunchedEffect 监听此值重扫合并
        fileChangeEpoch++
        backgroundReadyEpoch++      // 通知最新文件页补一次刷新
    }
}

// 关掉全部覆盖层。导航/切页签前调用，避免旧覆盖层盖住新页面。
fun closeAllOverlays() {
    viewingPath = null
    showExtraTools = false
    openTrash = false
    showGlobalSearch = false
    showPcAccess = false
    showMyNetwork = false
    showCloudDrive = false
    htmlChoicePath = null
    htmlViewerPath = null
    mediaPlayingPath = null
    propsFilePath = null
    actionTarget = null
    renameTarget = null
    showFavorites = false
    showClean = false
    showVideoGif = false
    compressPickerExpanded = false
    showDuplicateFinder = false
    showStorageAnalyzer = false
    showBookmarkManager = false
    appDetailPackage = null
    archivePreviewPath = null
    showBatchRename = false
    exitSelection()  // 切页/导航时清掉多选，避免工具栏残留到别的页
}

// 请求浏览页跳转并切到浏览页签（tab=1）
fun browseNavigateTo(path: String) {
    closeAllOverlays()
    mainTab = 1
    browseTargetPending = path
}

// 内置可查看的文本/图片扩展名
val INLINE_TEXT = setOf("txt", "log", "md", "markdown", "csv", "tsv", "json", "xml", "svg", "ini", "conf", "cfg", "yaml", "yml", "properties", "toml", "java", "kt", "kts", "py", "js", "jsx", "ts", "tsx", "css", "scss", "php", "go", "rs", "c", "cpp", "h", "sql", "sh", "bat", "ps1", "gradle", "gitignore")
val INLINE_IMAGE = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
val INLINE_MEDIA = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "amr", "wma", "aiff",
    "mp4", "mkv", "avi", "mov", "flv", "webm", "wmv", "m4v", "3gp")

// ---------- 权限 ----------

fun hasAllFilesAccess(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

fun requestAllFilesAccess(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}")
    )
    context.startActivity(intent)
}

@Composable
fun PermissionGate(onGranted: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasAllFilesAccess(context)) }
    LaunchedEffect(Unit) { if (granted) onGranted() }

    if (granted) return

    Column(
        Modifier.fillMaxSize().background(Color.White).padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(88.dp).background(BlueLight, CircleShape),
            contentAlignment = Alignment.Center
        ) { Text("📁", fontSize = 42.sp) }
        Spacer(Modifier.height(24.dp))
        Text("需要「所有文件访问权限」", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = InkDark)
        Spacer(Modifier.height(12.dp))
        Text(
            "开启后可扫描全机公共目录文件、分类、压缩解压、提取安装包。\n微信/QQ 私有目录需额外开启 Shizuku（在主界面操作）。",
            fontSize = 15.sp, color = GreySub, lineHeight = 24.sp
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = {
                requestAllFilesAccess(context)
                granted = hasAllFilesAccess(context)
                if (granted) onGranted()
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BlueMain),
            shape = RoundedCornerShape(14.dp)
        ) { Text("去开启权限", fontSize = 16.sp) }
        Spacer(Modifier.height(16.dp))
        Text("开启路径：设置 → 应用 → 文件管理助手 → 允许管理所有文件", fontSize = 13.sp, color = GreySub)
    }
}

// ---------- 复用组件 ----------

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.weight(1f))
        if (action != null) Text(action, color = BlueMain, fontSize = 14.sp,
            modifier = Modifier.clickable(onClick = onAction))
    }
}

@Composable
fun KindChip(kind: FileKind?, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(if (kind == null) "全部" else "${kind.emoji} ${kind.label}",
            maxLines = 1, softWrap = false) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = BlueMain,
            selectedLabelColor = Color.White
        )
    )
}

@Composable
fun EmptyHint(text: String) {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(text, color = GreySub, fontSize = 14.sp)
    }
}

fun openFile(context: Context, file: File) {
    exitSelection()  // 打开文件前退出多选，避免覆盖层下残留工具栏
    val ext = file.extension.lowercase()
    // APK：走系统安装器（ACTION_INSTALL_PACKAGE + FileProvider 授权）
    if (ext == "apk" || ext == "xapk" || ext == "apks") {
        try {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            else Uri.fromFile(file)
            val i = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            }
            context.startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(context, "无法启动安装：${e.message}", Toast.LENGTH_LONG).show()
        }
        return
    }
    // 音视频：内置播放器（用独立状态，避免和文本查看器冲突）
    if (ext in INLINE_MEDIA) {
        mediaPlayingPath = file.absolutePath
        return
    }
    // HTML：弹出选择（网页 / 源代码）
    if (ext == "html" || ext == "htm") {
        htmlChoicePath = file.absolutePath
        return
    }
    // txt/日志/代码/图片：内置查看器直接显示，不依赖外部 App
    if (ext in INLINE_TEXT || ext in INLINE_IMAGE) {
        viewingPath = file.absolutePath
        return
    }
    try {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        else Uri.fromFile(file)
        val mime = when (ext) {
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "doc" -> "application/msword"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "xls" -> "application/vnd.ms-excel"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "rtf" -> "application/rtf"
            "mp4", "mkv", "avi", "mov", "flv", "webm", "wmv", "m4v", "3gp" -> "video/*"
            "mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "amr", "wma", "aiff" -> "audio/*"
            "heic", "heif", "ico", "tiff", "tif" -> "image/*"
            "apk" -> "application/vnd.android.package-archive"
            "xapk" -> "application/vnd.android.package-archive"
            "apks" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            "bz2", "tbz2" -> "application/x-bzip2"
            else -> "*/*"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) { }
}

// ---------- 内置文件查看器 ----------

@Composable
fun FileViewerScreen() {
    val path = viewingPath ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ext = path.substringAfterLast('.', "").lowercase()
    val isImage = ext in INLINE_IMAGE
    var text by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var showEditor by remember { mutableStateOf(false) }
    var encoding by remember { mutableStateOf("UTF-8") }
    var showEncoding by remember { mutableStateOf(false) }

    LaunchedEffect(path, encoding) {
        loading = true
        error = ""
        if (isImage) {
            loading = false
        } else {
            val result = withContext(Dispatchers.IO) {
                try {
                    val content = if (path.contains("/Android/data/") && ShizukuRepo.state(context).usable) {
                        val D = '$'
                        val cmd = "cat \"${path.replace("\"", "\\\"")}\""
                        ShizukuRepo.exec(context, cmd, 20000) ?: ""
                    } else {
                        val cs = try { java.nio.charset.Charset.forName(encoding) } catch (_: Exception) { Charsets.UTF_8 }
                        File(path).readText(cs)
                    }
                    if (content.length > 200000) content.take(200000) + "\n\n……（仅显示前 20 万字）" else content
                } catch (e: Exception) {
                    error = "读取失败：${e.message}"
                    ""
                }
            }
            text = result
            loading = false
        }
    }

    Box(Modifier.fillMaxSize().background(Color.White)
        .swipeToDismiss { viewingPath = null }) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { viewingPath = null }) {
                    Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain)
                }
                Column(Modifier.weight(1f)) {
                    Text(path.substringAfterLast('/'), fontSize = 15.sp,
                        fontWeight = FontWeight.Medium, color = InkDark,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (isImage) "图片预览" else "文本 · ${text.length} 字",
                        fontSize = 11.sp, color = GreySub)
                }
                if (!isImage) {
                    IconButton(onClick = { showEncoding = true }) {
                        Text(encoding, fontSize = 10.sp, color = BlueMain, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { showEditor = true }) {
                        Icon(Icons.Filled.Edit, "编辑", tint = BlueMain)
                    }
                    IconButton(onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                try {
                                    val out = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/文本导出")
                                    out.mkdirs()
                                    val f = File(out, path.substringAfterLast('/'))
                                    f.writeText(text)
                                    "已导出到 Download/文件助手/文本导出/"
                                } catch (e: Exception) { "导出失败：${e.message}" }
                            }
                            Toast.makeText(context, r, Toast.LENGTH_SHORT).show()
                        }
                    }) { Icon(Icons.Filled.Save, "导出", tint = BlueMain) }
                }
            }
            Box(Modifier.fillMaxSize().weight(1f)) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LoadingIndicator()
                    }
                    error.isNotBlank() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(error, color = Color(0xFFC62828), fontSize = 14.sp)
                    }
                    isImage -> ImageViewer(path)
                    else -> Text(
                        text, color = InkDark, fontSize = 14.sp, lineHeight = 22.sp,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
                    )
                }
            }
        }
    }
    if (showEditor && !isImage) {
        TextEditorDialog(path, text, onClose = { showEditor = false })
    }
    if (showEncoding) {
        AlertDialog(
            onDismissRequest = { showEncoding = false },
            title = { Text("选择读取编码") },
            text = {
                LazyColumn {
                    items(listOf("UTF-8", "GBK", "GB2312", "GB18030", "Big5", "UTF-16", "UTF-16LE", "ISO-8859-1", "US-ASCII")) { enc ->
                        Row(Modifier.fillMaxWidth().clickable {
                            encoding = enc; showEncoding = false
                        }.padding(vertical = 12.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(enc, fontSize = 15.sp, color = if (enc == encoding) BlueMain else InkDark,
                                fontWeight = if (enc == encoding) FontWeight.Bold else FontWeight.Normal)
                            if (enc == encoding) Spacer(Modifier.weight(1f).then(Modifier)) else {}
                            if (enc == encoding) Icon(Icons.Filled.Check, null, tint = BlueMain, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showEncoding = false }) { Text("关闭") } }
        )
    }
}

@Composable
fun ImageViewer(path: String) {
    AndroidView(
        modifier = Modifier.fillMaxSize().background(Color(0xFFF2F4F8)),
        factory = { ctx ->
            ImageView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }
        },
        update = { iv ->
            val bmp = BitmapFactory.decodeFile(path)
            iv.setImageBitmap(bmp)
        }
    )
}

// ---------- HTML 打开方式选择 ----------

@Composable
fun HtmlChoiceDialog() {
    val path = htmlChoicePath ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { htmlChoicePath = null },
        title = { Text("打开 HTML 文件") },
        text = {
            Text("「${path.substringAfterLast('/')}」请选择打开方式：")
        },
        confirmButton = {
            TextButton(onClick = {
                htmlChoicePath = null
                viewingPath = path          // 源代码（内置文本查看器）
            }) { Text("查看源代码") }
        },
        dismissButton = {
            TextButton(onClick = {
                htmlChoicePath = null
                htmlViewerPath = path       // 网页预览
            }) { Text("网页预览") }
        }
    )
}

// HTML 网页预览覆盖层
var htmlViewerPath by mutableStateOf<String?>(null)

@Composable
fun HtmlWebViewScreen(onClose: () -> Unit) {
    val path = htmlViewerPath ?: return
    val isAsset = path.startsWith("asset:")
    Column(Modifier.fillMaxSize().background(Color.White)
        .swipeToDismiss { htmlViewerPath = null }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("网页预览", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.weight(1f))
            Text(path.substringAfterLast('/'), fontSize = 11.sp, color = GreySub,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        AndroidView(
            modifier = Modifier.fillMaxSize().weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = true
                    settings.allowContentAccess = true
                    webViewClient = WebViewClient()
                    if (isAsset) {
                        loadDataWithBaseURL(null, path.removePrefix("asset:"), "text/html", "UTF-8", null)
                    } else {
                        // WebView 默认禁止 file://，改为读取内容后 loadDataWithBaseURL
                        Thread {
                            try {
                                val html = File(path).readText(Charsets.UTF_8)
                                post { loadDataWithBaseURL("file://${File(path).parent}/", html, "text/html", "UTF-8", null) }
                            } catch (e: Exception) {
                                post { loadDataWithBaseURL(null, "<h3>读取失败：${e.message}</h3>", "text/html", "UTF-8", null) }
                            }
                        }.start()
                    }
                }
            }
        )
    }
}

// ---------- 音视频内置播放器 ----------

@Composable
fun MediaPlayerScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val path = mediaPlayingPath ?: return
    val ext = path.substringAfterLast('.', "").lowercase()
    val isVideo = ext in setOf("mp4", "mkv", "avi", "mov", "flv", "webm", "wmv", "m4v", "3gp")
    val uri = Uri.parse("file://$path")

    Column(Modifier.fillMaxSize().background(Color.Black)
        .swipeToDismiss { mediaPlayingPath = null }) {
        Row(Modifier.fillMaxWidth().background(Color(0xFF111827)).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = Color.White) }
            Text(path.substringAfterLast('/'), fontSize = 15.sp, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxSize().weight(1f), contentAlignment = Alignment.Center) {
            if (isVideo) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoURI(uri)
                            val ctrl = MediaController(ctx)
                            ctrl.setAnchorView(this)
                            setMediaController(ctrl)
                            setOnErrorListener { _, _, _ ->
                                Toast.makeText(ctx, "视频解码失败：格式可能不被系统支持", Toast.LENGTH_LONG).show()
                                true
                            }
                            start()
                        }
                    }
                )
            } else {
                AudioPlayerBody(path)
            }
        }
    }
}

@Composable
private fun AudioPlayerBody(path: String) {
    val context = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableIntStateOf(0) }
    var dur by remember { mutableIntStateOf(0) }
    val player = remember { MediaPlayer() }
    DisposableEffect(Unit) {
        onDispose { try { player.release() } catch (_: Exception) {} }
    }
    LaunchedEffect(path) {
        try {
            player.setDataSource(path)
            player.prepare()
            dur = player.duration
            player.setOnCompletionListener { playing = false; pos = 0 }
        } catch (e: Exception) {
            Toast.makeText(context, "音频加载失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
        Text("🎵", fontSize = 72.sp)
        Spacer(Modifier.height(8.dp))
        Text(path.substringAfterLast('/'), fontSize = 16.sp, color = Color.White,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(24.dp))
        Text("${fmtTime(pos)} / ${fmtTime(dur)}", fontSize = 13.sp, color = Color(0xFF9CA3AF))
        Slider(
            value = pos.toFloat().coerceIn(0f, dur.toFloat().coerceAtLeast(1f)),
            onValueChange = { pos = it.toInt() },
            onValueChangeFinished = { try { player.seekTo(pos) } catch (_: Exception) {} },
            valueRange = 0f..dur.toFloat().coerceAtLeast(1f),
            colors = SliderDefaults.colors(thumbColor = BlueMain, activeTrackColor = BlueMain)
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { try { player.seekTo((pos - 10000).coerceAtLeast(0)); pos = player.currentPosition } catch (_: Exception) {} }) {
                Icon(Icons.Filled.Replay10, "后退10秒", tint = Color.White, modifier = Modifier.size(36.dp))
            }
            FloatingActionButton(onClick = {
                try {
                    if (playing) { player.pause(); playing = false }
                    else { player.start(); playing = true }
                } catch (_: Exception) {}
            }, containerColor = BlueMain) {
                Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (playing) "暂停" else "播放", tint = Color.White)
            }
            IconButton(onClick = { try { player.seekTo((pos + 10000).coerceAtMost(dur)); pos = player.currentPosition } catch (_: Exception) {} }) {
                Icon(Icons.Filled.Forward10, "前进10秒", tint = Color.White, modifier = Modifier.size(36.dp))
            }
        }
        LaunchedEffect(playing) {
            while (playing) {
                kotlinx.coroutines.delay(500)
                try { pos = player.currentPosition } catch (_: Exception) {}
            }
        }
    }
}

private fun fmtTime(ms: Int): String {
    val s = ms / 1000
    return String.format("%02d:%02d", s / 60, s % 60)
}

// ---------- 文件属性面板 ----------

@Composable
fun FilePropsDialog() {
    val path = propsFilePath ?: return
    val context = LocalContext.current
    val f = File(path)
    val kind = FileKind.of(f.name)
    val absolute = try { f.canonicalPath } catch (_: Exception) { f.absolutePath }
    val parentPath = f.parent ?: "（根目录）"
    val created = try {
        val attrs = java.nio.file.Files.readAttributes(
            java.nio.file.Paths.get(path), java.nio.file.attribute.BasicFileAttributes::class.java)
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(attrs.creationTime().toMillis()))
    } catch (_: Exception) { "不可用" }
    val rows = listOf(
        "文件名" to f.name,
        "所在路径" to f.absolutePath,
        "规范路径" to absolute,
        "上级目录" to parentPath,
        "类型" to "${kind.label}（${f.extension.ifBlank { "无扩展名" }}）",
        "大小" to "${FileItem.formatSize(f.length())}（${f.length()} 字节）",
        "修改时间" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(f.lastModified())),
        "创建时间" to created,
        "可读性" to (if (f.canRead()) "是" else "否") + " / 可写：" + (if (f.canWrite()) "是" else "否"),
        "是否隐藏" to if (f.name.startsWith(".")) "是" else "否",
        "来源" to FileItem.inferSource(f.absolutePath)
    )
    AlertDialog(
        onDismissRequest = { propsFilePath = null },
        title = { Text("文件属性") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                rows.forEach { (k, v) ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        Text(k, fontSize = 11.sp, color = GreySub)
                        Text(v, fontSize = 13.sp, color = InkDark)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("关于回收站", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                Text("「移到回收站」会把文件移动到：\nDownload/文件助手/回收站/\n不删除、不丢失，可在「工具 → 更多工具 → 回收站」中恢复（恢复到 Download/文件助手/恢复/）。",
                    fontSize = 11.sp, color = GreySub, lineHeight = 16.sp)
                Spacer(Modifier.height(6.dp))
                val favState = favoritesEpoch.let { Favorites.isFav(context, path) }
                TextButton(onClick = {
                    val added = Favorites.toggle(context, path)
                    Toast.makeText(context, if (added) "已收藏" else "已取消收藏", Toast.LENGTH_SHORT).show()
                }) { Text(if (favState) "★ 取消收藏" else "☆ 加入收藏", color = BlueMain) }
                TextButton(onClick = {
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                        val r = withContext(Dispatchers.IO) { ExtraRepo.moveToTrash(f) }
                        invalidateFileCache()
                        Toast.makeText(context, r.msg(), Toast.LENGTH_SHORT).show()
                        propsFilePath = null
                    }
                }) { Text("🗑 移到回收站", color = Color(0xFFC62828)) }
            }
        },
        confirmButton = { TextButton(onClick = { propsFilePath = null }) { Text("关闭") } }
    )
}

// ---------- 媒体缩略图（分类页网格） ----------

@Composable
fun MediaThumb(f: FileItem, onClick: () -> Unit) {
    val isVideo = f.kind == FileKind.VIDEO
    val selected = f.path in selectedPaths
    Column(
        Modifier.padding(3.dp).clip(RoundedCornerShape(10.dp))
            .background(if (selected) BlueLight else Color.White)
            .combinedClickable(
                onClick = { if (selectionMode) toggleSelected(f.path) else onClick() },
                onLongClick = { if (selectionMode) toggleSelected(f.path) else enterSelection(f.path) }
            )
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color(0xFFE8EBF0)),
            contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(Icons.Filled.CheckCircle, "已选", tint = BlueMain,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        // 后台解码缩略图，避免阻塞主线程
                        java.util.concurrent.ThreadPoolExecutor(
                            2, 4, 1, java.util.concurrent.TimeUnit.SECONDS,
                            java.util.concurrent.LinkedBlockingQueue()
                        ).execute {
                            val bmp = if (isVideo) {
                                @Suppress("DEPRECATION")
                                android.media.ThumbnailUtils.createVideoThumbnail(f.path, android.provider.MediaStore.Images.Thumbnails.MINI_KIND)
                            } else {
                                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                                BitmapFactory.decodeFile(f.path, opts)
                            }
                            post { setImageBitmap(bmp) }
                        }
                    }
                }
            )
            if (isVideo) {
                Text("▶", fontSize = 24.sp, color = Color.White,
                    modifier = Modifier.background(Color(0x99000000), CircleShape).padding(8.dp))
            }
        }
        Text(f.name, fontSize = 11.sp, color = InkDark, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
    }
}

// 左右滑动关闭覆盖层（兼容"左滑返回"的各种手势习惯）
fun Modifier.swipeToDismiss(onDismiss: () -> Unit): Modifier = this.pointerInput(Unit) {
    var total = 0f
    detectHorizontalDragGestures(
        onDragStart = { total = 0f },
        onDragEnd = { if (kotlin.math.abs(total) > 100f) onDismiss() }
    ) { change, dragAmount ->
        change.consume()
        total += dragAmount
    }
}

// ---------- 操作菜单发起的压缩/解压（自动执行 + 进度弹窗） ----------

@Composable
fun ArchiveOpDialog() {
    val req = archiveOpRequest ?: return
    val context = LocalContext.current
    LaunchedEffect(req) {
        val src = File(req.path)
        val outBase = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手")
        val r = if (req.mode == "zip") {
            val target = File(outBase, "压缩/${src.nameWithoutExtension}.zip")
            opLabel = "压缩：${src.name}"; opProgress = 0f
            val result = ArchiveHelper.zip(src, target, onProgress = { opProgress = it })
            result
        } else {
            val target = File(outBase, "解压/${src.name.substringBeforeLast('.')}")
            opLabel = "解压：${src.name}"; opProgress = 0f
            val result = ArchiveHelper.extract(src, target, onProgress = { opProgress = it })
            result
        }
        opProgress = -1f
        archiveOpRequest = null
        Toast.makeText(context, r.msg(), Toast.LENGTH_SHORT).show()
        if (r is OpResult.Success) {
            val out = if (req.mode == "zip")
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "文件助手/压缩/${src.nameWithoutExtension}.zip")
            else File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "文件助手/解压/${src.name.substringBeforeLast('.')}")
            askGoTarget = out.absolutePath
        }
    }
}

// ---------- 各页加载耗时显示（灰色小字，点一下不做事，纯展示） ----------

@Composable
fun TimingLine(page: String) {
    val t = pageTimings[page]
    if (!t.isNullOrBlank()) {
        Text("⏱ $page $t", fontSize = 10.sp, color = GreySub,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 1.dp))
    }
}

// ---------- 统一加载动画：呼吸文字 + 跑马点 + 转圈，一眼就能看出"还在动" ----------
// 用户反馈：静态灰字"加载中"很难被发现。改成持续呼吸(明暗伸缩) + 三个点依次亮灭，
// 即使不细读文字，余光也能看到它在动。

/** 三个依次亮灭的圆点，营造"正在运行"的动感 */
@Composable
fun LoadingDots(color: Color = BlueMain, dotSize: androidx.compose.ui.unit.Dp = 7.dp) {
    val t = rememberInfiniteTransition(label = "loadingDots")
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val alpha by t.animateFloat(
                initialValue = 0.2f, targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    // 三个点周期略有差异，相位自然错开，一直往复、不同步 = 跑马灯效果
                    animation = tween(360 + i * 130, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ), label = "dot$i"
            )
            Box(Modifier.size(dotSize).clip(CircleShape).background(color.copy(alpha = alpha)))
        }
    }
}

/** 呼吸动画的强调文字：透明度在 0.5~1 之间来回，配合圆点非常显眼 */
@Composable
fun BreathingText(
    text: String,
    color: Color = BlueMain,
    fontSize: androidx.compose.ui.unit.TextUnit = 14.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    modifier: Modifier = Modifier
) {
    val t = rememberInfiniteTransition(label = "breatheText")
    val alpha by t.animateFloat(
        initialValue = 0.5f, targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ), label = "alpha"
    )
    Text(text, fontSize = fontSize, color = color.copy(alpha = alpha), fontWeight = fontWeight,
        modifier = modifier)
}

@Composable
fun LoadingIndicator(label: String = "加载中…") {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator(color = BlueMain, strokeWidth = 3.dp,
            modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            BreathingText(text = label, fontSize = 15.sp)
            Spacer(Modifier.width(8.dp))
            LoadingDots()
        }
    }
}

/** 醒目扫描提示条：浅蓝底 + 进度条 + 呼吸文字 + 跑马点，放在列表顶部/空态，绝不会被忽略 */
@Composable
fun ScanningBanner(text: String, detail: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        .background(BlueLight, RoundedCornerShape(12.dp))
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = BlueMain, strokeWidth = 3.dp,
                modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                BreathingText(text = text, fontSize = 15.sp)
                Spacer(Modifier.width(8.dp))
                LoadingDots()
            }
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
            color = BlueMain, trackColor = Color.White
        )
        if (detail != null) {
            Spacer(Modifier.height(6.dp))
            Text(detail, fontSize = 12.sp, color = GreySub)
        }
    }
}

/**
 * 常驻扫描角标：只要后台还在扫，就一直挂在列表顶部，绝不"一闪而过"。
 * 扫描标志是普通 var（非状态），用 400ms 轮询快照驱动重组。
 */
@Composable
fun PersistentScanBadge() {
    var scanning by remember { mutableStateOf(fsFullScanRunning || privateScanRunning) }
    LaunchedEffect(Unit) {
        while (true) {
            scanning = fsFullScanRunning || privateScanRunning
            delay(400)
        }
    }
    if (!scanning) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        .background(BlueLight, RoundedCornerShape(10.dp))
        .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(color = BlueMain, strokeWidth = 2.dp,
            modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        BreathingText("后台扫描中 · 文件会不断出现", color = BlueMain, fontSize = 13.sp,
            modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        LoadingDots()
    }
}

/** 全屏醒目扫描动画：大面积呼吸底色 + 大转圈 + 脉冲圆 + 横向扫光条，余光都能看出在动 */
@Composable
fun FullScreenScanning(text: String = "正在扫描手机文件", detail: String? = null) {
    val t = rememberInfiniteTransition(label = "fullScan")
    val pulse by t.animateFloat(          // 圆点脉冲放大缩小
        initialValue = 0.85f, targetValue = 1.15f,
        animationSpec = infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse")
    val sweep by t.animateFloat(          // 扫光条从左到右循环
        initialValue = -1f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep")
    Box(Modifier.fillMaxSize().background(BlueLight), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)) {
            Box(contentAlignment = Alignment.Center) {
                // 外层大转圈（旋转 = 明确的"在动"信号）
                CircularProgressIndicator(color = BlueMain.copy(alpha = 0.25f), strokeWidth = 8.dp,
                    modifier = Modifier.size(110.dp))
                // 内层脉冲圆（放大缩小）
                Box(Modifier.size(74.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }
                    .clip(CircleShape).background(BlueMain))
                Text("🔍", fontSize = 34.sp)
            }
            Spacer(Modifier.height(30.dp))
            Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = BlueMain)
            Spacer(Modifier.height(12.dp))
            LoadingDots(color = BlueMain, dotSize = 12.dp)
            if (detail != null) {
                Spacer(Modifier.height(16.dp))
                Text(detail, fontSize = 13.sp, color = InkDark.copy(alpha = 0.7f))
            }
            Spacer(Modifier.height(26.dp))
            // 横向扫光条
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                .background(BlueMain.copy(alpha = 0.15f))) {
                Box(Modifier.fillMaxWidth(0.35f).height(6.dp).clip(RoundedCornerShape(3.dp))
                    .background(BlueMain)
                    .graphicsLayer { translationX = sweep * size.width * 1.85f })
            }
        }
    }
}

// ---------- 压缩/解压完成后：是否前往查看 ----------

@Composable
fun AskGoTargetDialog() {
    val target = askGoTarget ?: return
    AlertDialog(
        onDismissRequest = { askGoTarget = null },
        title = { Text("操作完成", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = BlueMain) },
        text = { Text("已输出到：\n$target\n\n是否前往该目录查看？", fontSize = 14.sp, color = InkDark) },
        confirmButton = {
            TextButton(onClick = {
                askGoTarget = null
                val f = File(target)
                val dir = if (f.isDirectory) f else f.parentFile
                dir?.let { browseNavigateTo(it.absolutePath) }
            }) { Text("前往查看", color = BlueMain) }
        },
        dismissButton = { TextButton(onClick = { askGoTarget = null }) { Text("留在当前", color = GreySub) } }
    )
}

// ---------- 压缩/解压进度弹窗（全局，正在处理时不可取消） ----------

@Composable
fun ArchiveProgressDialog() {
    if (opProgress < 0f) return
    AlertDialog(
        onDismissRequest = {},   // 处理中不可点外部取消
        title = { Text(opLabel.ifBlank { "处理中…" }, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = BlueMain) },
        text = {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                LinearProgressIndicator(  // 跑马灯（无限循环），文件操作耗时不确定，确定百分比反而误导
                    modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                    color = BlueMain, trackColor = BlueLight)
                Spacer(Modifier.height(12.dp))
                Text("处理中，请勿关闭应用", fontSize = 12.sp, color = GreySub,
                    modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        },
        confirmButton = {}
    )
}

// ---------- 压缩文件选择器（多选取文件压缩） ----------

@Composable
fun CompressPickerDialog(files: List<FileItem>, onDismiss: () -> Unit, onConfirm: (List<FileItem>, String) -> Unit) {
    val selected = remember { mutableStateListOf<FileItem>() }
    var search by remember { mutableStateOf("") }
    var zipName by remember { mutableStateOf("") }
    val shown = files.filter { search.isBlank() || it.name.contains(search, true) }.take(100)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择要压缩的文件") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                OutlinedTextField(value = zipName, onValueChange = { zipName = it },
                    placeholder = { Text("压缩包名称（可留空）", fontSize = 13.sp) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = search, onValueChange = { search = it },
                    placeholder = { Text("搜索文件名", fontSize = 13.sp) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text("已选 ${selected.size} 个 · 合并打成一个 ZIP", fontSize = 11.sp, color = BlueMain)
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(shown, key = { it.path }) { f ->
                        val isSel = f in selected
                        Row(Modifier.fillMaxWidth().clickable {
                            if (isSel) selected.remove(f) else selected.add(f)
                        }.padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = isSel, onCheckedChange = {
                                if (isSel) selected.remove(f) else selected.add(f)
                            })
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name, fontSize = 13.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${f.displaySize} · ${f.displayTime}", fontSize = 11.sp, color = GreySub)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (selected.isNotEmpty()) onConfirm(selected.toList(), zipName.trim()) else onDismiss()
            }) {
                Text("合并压缩 ${selected.size} 个")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

// 把一组路径作为文件分享出去（系统分享面板）
fun shareFiles(context: Context, paths: List<String>) {
    val files = paths.map { File(it) }.filter { it.exists() }
    if (files.isEmpty()) return
    val uris = ArrayList<android.net.Uri>()
    files.forEach {
        uris.add(if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
        else android.net.Uri.fromFile(it))
    }
    val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(i, "分享文件"))
}

// ---------- 文件操作菜单（打开/重命名/复制/剪切/删除/属性/分享） ----------

@Composable
fun FileActionSheet() {
    val path = actionTarget ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val f = File(path)
    val items = listOf(
        "打开" to Icons.Filled.OpenInNew,
        "重命名" to Icons.Filled.Edit,
        "复制" to Icons.Filled.ContentCopy,
        "剪切" to Icons.Filled.ContentCut,
        "删除（移到回收站）" to Icons.Filled.Delete,
        "属性" to Icons.Filled.Info,
        "分享" to Icons.Filled.Share,
        "批量选择" to Icons.Filled.CheckCircle,
        "压缩" to Icons.Filled.FolderZip,
        "解压" to Icons.Filled.Unarchive,
        "预览压缩包" to Icons.Filled.Unarchive
    ).filter { (label, _) ->
        if (label == "解压" || label == "预览压缩包")
            !f.isDirectory && f.name.substringAfterLast('.').lowercase() in
                setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "tar.gz", "tar.bz2")
        else true
    }
    ModalBottomSheet(onDismissRequest = { actionTarget = null }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(f.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = InkDark,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(f.absolutePath, fontSize = 11.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            items.forEach { (label, icon) ->
                Row(Modifier.fillMaxWidth().clickable {
                    actionTarget = null
                    when (label) {
                        "打开" -> if (f.isDirectory) browseNavigateTo(f.absolutePath) else openFile(context, f)
                        "重命名" -> { renameTarget = path; renameDraft = f.name }
                        "复制" -> { clipboardPath = path; clipboardCut = false
                            Toast.makeText(context, "已复制，到目标文件夹点「粘贴」", Toast.LENGTH_SHORT).show() }
                        "剪切" -> { clipboardPath = path; clipboardCut = true
                            Toast.makeText(context, "已剪切，到目标文件夹点「粘贴」", Toast.LENGTH_SHORT).show() }
                        "删除（移到回收站）" -> appScope.launch {
                            opLabel = "正在删除：${f.name}"; opProgress = 0f
                            try {
                                val r = withContext(Dispatchers.IO) { ExtraRepo.moveToTrash(f) }
                                notifyFileChanged()
                                Toast.makeText(context, "${r.msg()} · 列表已刷新", Toast.LENGTH_SHORT).show()
                            } finally { opProgress = -1f }  // 无论成功/异常都关弹窗，避免卡死
                        }
                        "属性" -> propsFilePath = path
                        "分享" -> shareFiles(context, listOf(path))
                        "批量选择" -> enterSelection(path)
                        "压缩" -> archiveOpRequest = ArchiveOpRequest(path, "zip")
                        "解压" -> archiveOpRequest = ArchiveOpRequest(path, "unzip")
                        "预览压缩包" -> archivePreviewPath = path
                    }
                }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, tint = BlueMain, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(label, fontSize = 15.sp, color = InkDark)
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

// ---------- 重命名对话框 ----------

@Composable
fun RenameDialog() {
    val path = renameTarget ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { renameTarget = null },
        title = { Text("重命名") },
        text = {
            OutlinedTextField(value = renameDraft, onValueChange = { renameDraft = it },
                label = { Text("新名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(onClick = {
                renameTarget = null
                scope.launch {
                    val r = ExtraRepo.rename(File(path), renameDraft.trim())
                    Toast.makeText(context, r.msg(), Toast.LENGTH_SHORT).show()
                }
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
    )
}

// ---------- 多选批量工具栏 ----------

@Composable
fun SelectionToolbar() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val n = selectedPaths.size
    // 复制/剪切写入剪贴板，到浏览页粘贴；批量删除只进回收站（不提供彻底删除，防误操作）

    fun batchDelete() {
        val paths = selectedPaths.toList()
        exitSelection()
        appScope.launch {
            opLabel = "正在删除 ${paths.size} 个文件…"; opProgress = 0f
            try {
                var ok = 0
                withContext(Dispatchers.IO) {
                    paths.forEach { p ->
                        try { val r = ExtraRepo.moveToTrash(File(p)); if (r is OpResult.Success) ok++ } catch (_: Exception) {}
                    }
                }
                notifyFileChanged()  // 通知各页重扫（APK列表等），否则删除后列表不变
                Toast.makeText(context, "已删除 $ok/${paths.size} 个（在回收站）", Toast.LENGTH_SHORT).show()
            } finally { opProgress = -1f }  // 无论成功/异常都关弹窗
        }
    }
    fun batchClipboard(cut: Boolean) {
        clipboardPaths = selectedPaths.toList()
        clipboardPath = null
        clipboardCut = cut
        exitSelection()
        Toast.makeText(context, "已${if (cut) "剪切" else "复制"} ${clipboardPaths.size} 项，到浏览页粘贴", Toast.LENGTH_SHORT).show()
    }
    // 两行布局：按钮恢复标准 48dp，窄屏不再裁切
    val toolBtn = Modifier.size(48.dp)
    Column(Modifier.fillMaxWidth().background(Color.White).padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = { exitSelection() }, modifier = toolBtn) { Icon(Icons.Filled.Close, "取消", tint = BlueMain) }
            Text("已选 $n", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = BlueMain)
            IconButton(onClick = {
                // 全选范围严格限定为当前页 selectionSource；为空则什么都不选，绝不回退全机（防误删全机文件）
                val all = selectionSource
                if (all.isEmpty()) {
                    Toast.makeText(context, "当前页没有可选项目", Toast.LENGTH_SHORT).show()
                    return@IconButton
                }
                selectedPaths = if (selectedPaths.size == all.size && all.containsAll(selectedPaths)) emptySet() else all.toSet()
                if (selectedPaths.isEmpty()) exitSelection()
            }, modifier = toolBtn) { Icon(Icons.Filled.SelectAll, "全选/取消", tint = BlueMain) }
            IconButton(onClick = { if (selectedPaths.isNotEmpty()) shareFiles(context, selectedPaths.toList()) }, modifier = toolBtn) {
                Icon(Icons.Filled.Share, "分享", tint = BlueMain)
            }
            IconButton(onClick = { if (selectedPaths.isNotEmpty()) showBatchRename = true }, modifier = toolBtn) {
                Icon(Icons.Filled.DriveFileRenameOutline, "批量重命名", tint = BlueMain)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = { batchClipboard(false) }, modifier = toolBtn) { Icon(Icons.Filled.ContentCopy, "复制", tint = BlueMain) }
            IconButton(onClick = { batchClipboard(true) }, modifier = toolBtn) { Icon(Icons.Filled.ContentCut, "剪切", tint = BlueMain) }
            IconButton(onClick = { batchDelete() }, modifier = toolBtn) { Icon(Icons.Filled.Delete, "删除", tint = Color(0xFFC62828)) }
        }
    }
}

// 各页面排序方式（全局保存，避免局部 remember 被重组/切页重置导致"点了没反应"）
var browseSortMode by mutableIntStateOf(0)   // 浏览页
var apkSortMode by mutableIntStateOf(0)      // 安装包页
var favSortMode by mutableIntStateOf(0)      // 收藏页
var searchSortMode by mutableIntStateOf(0)   // 全局搜索页
var trashSortMode by mutableIntStateOf(0)    // 回收站
var categorySortMode by mutableIntStateOf(0) // 分类详情页

// ==================== 通用文件排序（列表类页面共用） ====================
// mode: 0=时间↓ 1=时间↑ 2=名称↑ 3=名称↓ 4=大小↓ 5=大小↑ 6=类型
val SORT_LABELS = listOf("修改时间↓（最新优先）", "修改时间↑（最旧优先）", "名称 A→Z", "名称 Z→A",
    "大小↓（大到小）", "大小↑（小到大）", "按类型")

fun sortFileItems(list: List<FileItem>, mode: Int): List<FileItem> = when (mode) {
    0 -> list.sortedByDescending { it.modified }
    1 -> list.sortedBy { it.modified }
    2 -> list.sortedWith(compareBy<FileItem>({ it.name.lowercase() }, { it.path }))
    3 -> list.sortedWith(compareByDescending<FileItem> { it.name.lowercase() })
    4 -> list.sortedByDescending { it.size }
    5 -> list.sortedBy { it.size }
    6 -> list.sortedWith(compareBy<FileItem>({ it.kind.ordinal }, { it.name.lowercase() }))
    else -> list
}

@Composable
fun SortButton(mode: Int, onMode: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.Sort, "排序", tint = BlueMain)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SORT_LABELS.forEachIndexed { idx, label ->
                DropdownMenuItem(text = { Text(if (idx == mode) "✓ $label" else label, fontSize = 13.sp) },
                    onClick = { onMode(idx); expanded = false })
            }
        }
    }
}
