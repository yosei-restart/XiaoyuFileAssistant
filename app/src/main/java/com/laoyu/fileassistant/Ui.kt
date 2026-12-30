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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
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

// ===== 全程序统一紧凑尺寸（用户 2026-12-27 定稿）=====
// 顶栏/副标题/耗时/统计贴合文字高度；搜索/筛选 30dp；列表行 50dp
object Compact {
    val TOP_BAR_H = 31.2.dp      // 顶栏 = 18sp 文字高
    val TOP_BAR_SP = 23.4.sp
    val SUBTITLE_H = 28.6.dp     // 副标题 = 16sp 文字高（比顶栏小 2 号）
    val SUBTITLE_SP = 20.8.sp
    val TIMING_H = 26.dp
    val TAB_H = 28.6.dp          // TabRow = 13sp 文字行高 + 1dp 文字↔横线间隔 + 2dp 横线
    val SEARCH_H = 39.dp
    val CHIP_H = 39.dp
    val STAT_H = 20.8.dp         // 统计行贴合 10sp 文字高
    val ROW_H = 65.dp
    val NAV_H = 45.5.dp          // 底部导航 = 图标20dp + 文字12dp + 3dp 留白
}

/**
 * 响应式列数（方案 C 的断点部分）：基于真实屏幕宽度 dp，遵循 WindowSizeClass 断点 600/840dp。
 * 注意必须用 LocalConfiguration.current.screenWidthDp（真实宽度），不能用 BoxWithConstraints.maxWidth——
 * 因为全局 LocalDensity 等比缩放已把逻辑宽度归一到 360dp，用逻辑宽度算断点永远不会触发。
 * @param phone 手机档(<600dp)列数；@param tablet 平板档(600~839dp)；@param expanded 大屏档(≥840dp)
 */
@Composable
fun responsiveCols(phone: Int, tablet: Int, expanded: Int): Int {
    val w = LocalConfiguration.current.screenWidthDp
    return when {
        w >= 840 -> expanded
        w >= 600 -> tablet
        else -> phone
    }
}

/** 自绘紧凑 TabRow：绕开 Material3 48dp 最小高度，贴合文字 */
@Composable
fun CompactTabRow(selected: Int, labels: List<String>, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().height(Compact.TAB_H).background(Color.White)) {
        labels.forEachIndexed { i, label ->
            Box(Modifier.weight(1f).fillMaxHeight().clickable { onSelect(i) }) {
                Text(label, fontSize = 16.9.sp, fontWeight = FontWeight.Bold,
                    color = if (selected == i) BlueMain else GreySub,
                    modifier = Modifier.align(Alignment.TopCenter))
                // 横线固定在底部 2dp；TAB_H=21dp 使文字底→横线顶约 1dp
                if (selected == i)
                    Spacer(Modifier.fillMaxWidth().height(2.dp).background(BlueMain)
                        .align(Alignment.BottomCenter))
            }
        }
    }
}

/** 自绘紧凑筛选 Chip：绕开 FilterChip 32dp 最小高度 */
@Composable
fun CompactChip(selected: Boolean, text: String, onClick: () -> Unit) {
    Box(
        Modifier.height(Compact.CHIP_H)
            .background(if (selected) BlueMain else Color.White, RoundedCornerShape(8.dp))
            .border(1.dp, if (selected) BlueMain else Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 15.6.sp, color = if (selected) Color.White else InkDark,
            maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
    }
}

/** 可横向滑动的 Chip 行：右边缘渐隐 + 箭头提示还有更多，滑到末尾自动消失 */
@Composable
fun ScrollableChipRow(content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    // 外层 Box 必须锁死高度，否则内部 fillMaxHeight 会把父 Box 撑到整屏剩余高度，箭头错位
    Box(Modifier.fillMaxWidth().height(Compact.CHIP_H + 5.2.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll)
            .padding(horizontal = 5.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
        // 右边缘渐隐 + 箭头：仅当右侧还有内容时显示，提示可滑动（不拦截 Chip 点击）
        if (scroll.maxValue > 0 && scroll.value < scroll.maxValue - 2) {
            Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(36.dp)
                .background(Brush.horizontalGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = 0.95f)))),
                contentAlignment = Alignment.CenterEnd) {
                Icon(Icons.Filled.ChevronRight, "右滑查看更多", tint = BlueMain,
                    modifier = Modifier.size(23.4.dp))
            }
        }
    }
}

/** 自绘紧凑搜索框：绕开 OutlinedTextField 56dp 最小高度 */
@Composable
fun CompactSearchBox(query: String, onQuery: (String) -> Unit, hint: String,
                     modifier: Modifier = Modifier) {
    Box(
        modifier.height(Compact.SEARCH_H)
            .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Search, null, tint = GreySub, modifier = Modifier.size(20.8.dp))
            Spacer(Modifier.width(6.dp))
            androidx.compose.foundation.text.BasicTextField(
                value = query, onValueChange = onQuery, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 16.9.sp, color = InkDark),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (query.isBlank()) Text(hint, fontSize = 16.9.sp, color = GreySub)
                    inner()
                }
            )
        }
    }
}

// Shizuku 授权状态变化后 +1，触发各页重新扫描
var shizukuEpoch by mutableStateOf(0)

// 内置查看器当前文件路径（null=不显示）
var viewingPath by mutableStateOf<String?>(null)

// 更多工具页显示开关
var showExtraTools by mutableStateOf(false)
var openTrash by mutableStateOf(false)  // 侧栏进入时让工具页直接展开回收站

// 网络功能覆盖层（从PC访问 / 我的网络）
var showPcAccess by mutableStateOf(false)
var showMyNetwork by mutableStateOf(false)
// 文件操作覆盖层
var htmlChoicePath by mutableStateOf<String?>(null)   // HTML 打开方式选择
var mediaPlayingPath by mutableStateOf<String?>(null) // 音视频播放器
var propsFilePath by mutableStateOf<String?>(null)    // 文件属性面板
var actionTarget by mutableStateOf<String?>(null)     // 文件操作菜单目标路径
var appActionPkg by mutableStateOf<String?>(null)     // 应用长按操作菜单目标包名
var appDetailApkPath by mutableStateOf<String?>(null) // 未安装 APK 分析目标路径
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
var appContext: Context? = null   // 全局 Context，供 notifyFileChanged 等无参事件触发全局扫描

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
    appContext?.let { GlobalScan.request(it, "文件变动") }
}

// 下拉刷新计数：只由用户下拉手势 +1。最新文件页只认它，不认 fileChangeEpoch，
// 这样后台扫描/其他页文件变动都不会打断当前页（用户要求：本页除非下拉，否则不自动刷新）
var pullRefreshEpoch by mutableIntStateOf(0)

// 后台扫描补充完成计数：全量FS/私有目录扫描完成后 +1。
// 与 fileChangeEpoch 区分：这是「后台首次补全数据」，不是用户操作引起的变动。
// 最新文件页监听它补一次刷新，解决「诊断行写后台完成但列表仍空」的错位。
var backgroundReadyEpoch by mutableIntStateOf(0)

// 全局扫描缓存：升级为可观察 State，页面只读 State 渲染，切页零重算；文件变动后调 invalidateFileCache()。
var cachedScan: List<FileItem>? = null
var cachedNewFiles by mutableStateOf<List<FileItem>?>(null)   // 新文件/分类页结果（含私有目录）
var cachedApps by mutableStateOf<List<AppItem>?>(null)        // 已安装应用缓存
var cachedApkFiles by mutableStateOf<List<ApkFileItem>?>(null) // 安装包文件缓存
var cachedFilesLoading by mutableStateOf(true)   // 全机文件（新文件/分类）首次扫描中
var cachedAppsLoading by mutableStateOf(true)    // 已安装应用首次扫描中
var cachedApkLoading by mutableStateOf(true)     // 安装包文件首次扫描中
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
    Parallel.refresh(context)   // 执行任务时按当前空闲内存动态提速
    val t0 = System.currentTimeMillis()
    val fs = cachedFsFull
    // A：全量FS已就绪时跳过白跑的 MediaStore 查询（其结果根本不会被采用）
    var usedFallback = false
    val fast = if (fs == null) {
        val r = FileRepo.scanFast(context)
        if (r == null) usedFallback = true
        r
    } else null
    val tPub = System.currentTimeMillis() - t0
    // 首屏数据源优先级：全量FS（权威，含后台补全结果）> 系统索引 > 暴力
    val publicFiles = fs ?: fast ?: FileRepo.scan(context)
    val privateFiles = cachedPrivate ?: emptyList()
    // B：数据源已由 FileRepo.scan 排好序去重，且无私有目录时直接复用，省去重复去重+排序
    val merged = if (fs != null && privateFiles.isEmpty()) {
        publicFiles
    } else {
        Parallel.sortedDescendingBy(
            Parallel.distinctBy(publicFiles + privateFiles) { it.path }
        ) { it.modified }
    }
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
    scanDiag = "$srcLabel · $priLabel · 共${merged.size}文件"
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
        val total = Parallel.distinctBy(result + (cachedPrivate ?: emptyList())) { it.path }.size
        scanDiag = "全量FS${result.size}个(${cost}ms) 权威 · 私有${cachedPrivate?.size ?: 0} · 共${total}文件"
        fileChangeEpoch++   // 触发各页重扫合并
        backgroundReadyEpoch++   // 通知最新文件页补一次刷新
        GlobalScan.request(context, "全量FS补全")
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
        GlobalScan.request(context, "私有目录补全")
    }
}

/**
 * 全局事件驱动扫描引擎（事件驱动，非页面生命周期驱动）：
 * - 只在「首次启动 / 文件变动 notifyFileChanged / 用户手动刷新 / 后台全量或私有补全」时发起；
 * - 跑在 appScope（全局），切页永不取消；结果写入可观察 State，页面只读 State 渲染、切回零重算；
 * - 连续事件用「运行中+待重跑」合并，避免重复扫描与竞态。
 */
object GlobalScan {
    private var job: Job? = null
    private var running = false
    private var rerun = false
    private var pendingCtx: Context? = null

    fun request(context: Context, reason: String) {
        pendingCtx = context.applicationContext
        if (running) { rerun = true; return }   // 正在扫，标记扫完再补一轮，不并发
        job?.cancel()
        job = appScope.launch {
            running = true
            try {
                do {
                    rerun = false
                    val ctx = pendingCtx ?: break
                    // 1) 全机文件（新文件 + 分类页共用）
                    val t0 = System.currentTimeMillis()
                    cachedFilesLoading = cachedNewFiles == null
                    val files = scanCached(ctx)
                    cachedNewFiles = files
                    cachedFilesLoading = false
                    recordTiming("分类", System.currentTimeMillis() - t0, "${files.size}文件")
                    // 2) 已安装应用（缓存命中则 0ms）
                    if (cachedApps == null) {
                        val ta = System.currentTimeMillis()
                        val apps = ApkHelper.listInstalled(ctx)
                        cachedApps = apps
                        recordTiming("应用", System.currentTimeMillis() - ta, "预热 ${apps.size}个")
                    }
                    cachedAppsLoading = false
                    // 3) 安装包文件（缓存命中则复用）
                    val tp = System.currentTimeMillis()
                    val apks = cachedApkFiles ?: ExtraRepo.scanApkFiles(ctx).also { cachedApkFiles = it }
                    cachedApkLoading = false
                    recordTiming("安装包", System.currentTimeMillis() - tp, "${apks.size}个")
                } while (rerun)
            } finally {
                running = false
            }
        }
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
    htmlChoicePath = null
    htmlViewerPath = null
    mediaPlayingPath = null
    propsFilePath = null
    actionTarget = null
    appActionPkg = null
    appDetailApkPath = null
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
// 内置播放器只处理音频；视频走系统播放器（内置 VideoView 解不了相机高码率/HEVC，真机实测有声无画）
val INLINE_MEDIA = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "amr", "wma", "aiff")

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
            Modifier.size(114.4.dp).background(BlueLight, CircleShape),
            contentAlignment = Alignment.Center
        ) { Text("📁", fontSize = 54.6.sp) }
        Spacer(Modifier.height(24.dp))
        Text("需要「所有文件访问权限」", fontSize = 28.6.sp, fontWeight = FontWeight.Bold, color = InkDark)
        Spacer(Modifier.height(12.dp))
        Text(
            "开启后可扫描全机公共目录文件、分类、压缩解压、提取安装包。\n微信/QQ 私有目录需额外开启 Shizuku（在主界面操作）。",
            fontSize = 19.5.sp, color = GreySub, lineHeight = 31.2.sp
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = {
                requestAllFilesAccess(context)
                granted = hasAllFilesAccess(context)
                if (granted) onGranted()
            },
            modifier = Modifier.fillMaxWidth().height(67.6.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BlueMain),
            shape = RoundedCornerShape(14.dp)
        ) { Text("去开启权限", fontSize = 20.8.sp) }
        Spacer(Modifier.height(16.dp))
        Text("开启路径：设置 → 应用 → 文件管理助手 → 允许管理所有文件", fontSize = 16.9.sp, color = GreySub)
    }
}

// ---------- 复用组件 ----------

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp).height(Compact.STAT_H),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.weight(1f), lineHeight = 13.sp)
        if (action != null) Text(action, color = BlueMain, fontSize = 13.sp,
            modifier = Modifier.clickable(onClick = onAction))
    }
}

// 二级页统一标题行：22dp / 16sp，返回与操作按钮自绘紧凑尺寸（绕开 IconButton 48dp 最小高度）
@Composable
fun CompactSubTitle(title: String, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(Compact.SUBTITLE_H).background(Color.White).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.6.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain, modifier = Modifier.size(23.4.dp))
        }
        Text(title, fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            lineHeight = Compact.SUBTITLE_SP)
        actions()
    }
}

// 紧凑图标按钮（排序/刷新等），22dp 不撑高标题行
@Composable
fun CompactIconBtn(desc: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Box(Modifier.size(28.6.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        icon()
    }
}

@Composable
fun KindChip(kind: FileKind?, selected: Boolean, onClick: () -> Unit) =
    CompactChip(selected, if (kind == null) "全部" else "${kind.emoji} ${kind.label}", onClick)

@Composable
fun EmptyHint(text: String) {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(text, color = GreySub, fontSize = 18.2.sp)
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
                Modifier.fillMaxWidth().height(Compact.SUBTITLE_H).background(Color.White).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(28.6.dp).clickable { viewingPath = null }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain, modifier = Modifier.size(23.4.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(path.substringAfterLast('/'), fontSize = Compact.SUBTITLE_SP,
                        fontWeight = FontWeight.Medium, color = InkDark,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = Compact.SUBTITLE_SP)
                    Text(if (isImage) "图片预览" else "文本 · ${text.length} 字",
                        fontSize = 13.sp, color = GreySub, lineHeight = 13.sp)
                }
                if (!isImage) {
                    IconButton(onClick = { showEncoding = true }) {
                        Text(encoding, fontSize = 13.sp, color = BlueMain, fontWeight = FontWeight.Bold)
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
                        Text(error, color = Color(0xFFC62828), fontSize = 18.2.sp)
                    }
                    isImage -> ImageViewer(path)
                    else -> Text(
                        text, color = InkDark, fontSize = 18.2.sp, lineHeight = 28.6.sp,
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
                            Text(enc, fontSize = 19.5.sp, color = if (enc == encoding) BlueMain else InkDark,
                                fontWeight = if (enc == encoding) FontWeight.Bold else FontWeight.Normal)
                            if (enc == encoding) Spacer(Modifier.weight(1f).then(Modifier)) else {}
                            if (enc == encoding) Icon(Icons.Filled.Check, null, tint = BlueMain, modifier = Modifier.size(23.4.dp))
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
        Row(Modifier.fillMaxWidth().height(Compact.SUBTITLE_H).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.6.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain, modifier = Modifier.size(23.4.dp))
            }
            Text("网页预览", fontSize = Compact.SUBTITLE_SP, fontWeight = FontWeight.Bold, color = InkDark,
                modifier = Modifier.weight(1f), lineHeight = Compact.SUBTITLE_SP)
            Text(path.substringAfterLast('/'), fontSize = 13.sp, color = GreySub,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), lineHeight = 13.sp)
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
        Row(Modifier.fillMaxWidth().height(Compact.SUBTITLE_H).background(Color(0xFF111827)).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.6.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.ArrowBack, "返回", tint = Color.White, modifier = Modifier.size(23.4.dp))
            }
            Text(path.substringAfterLast('/'), fontSize = Compact.SUBTITLE_SP, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = Compact.SUBTITLE_SP)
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
        Text("🎵", fontSize = 93.6.sp)
        Spacer(Modifier.height(8.dp))
        Text(path.substringAfterLast('/'), fontSize = 20.8.sp, color = Color.White,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(24.dp))
        Text("${fmtTime(pos)} / ${fmtTime(dur)}", fontSize = 16.9.sp, color = Color(0xFF9CA3AF))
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
                Icon(Icons.Filled.Replay10, "后退10秒", tint = Color.White, modifier = Modifier.size(46.8.dp))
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
                Icon(Icons.Filled.Forward10, "前进10秒", tint = Color.White, modifier = Modifier.size(46.8.dp))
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
                    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(k, fontSize = 14.3.sp, color = GreySub)
                        Text(v, fontSize = 16.9.sp, color = InkDark)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("关于回收站", fontSize = 15.6.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                Text("「移到回收站」会把文件移动到：\nDownload/文件助手/回收站/\n不删除、不丢失，可在「工具 → 更多工具 → 回收站」中恢复（恢复到 Download/文件助手/恢复/）。",
                    fontSize = 14.3.sp, color = GreySub, lineHeight = 20.8.sp)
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
                onLongClick = { if (selectionMode) toggleSelected(f.path) else actionTarget = f.path }
            )
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFE8EBF0)),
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
                Text("▶", fontSize = 31.2.sp, color = Color.White,
                    modifier = Modifier.background(Color(0x99000000), CircleShape).padding(8.dp))
            }
        }
        Text(f.name, fontSize = 14.3.sp, color = InkDark, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
                .background(if (selected) BlueLight else Color.White)
                .padding(horizontal = 6.dp, vertical = 2.dp))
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

/**
 * 页面级右滑返回手势（用户要求：右滑=返回上一层，无上层可返回则打开侧栏）。
 * - 多选等临时操作态优先：右滑先 exitSelection() 撤销多选，不打开侧栏/返回上层（再右滑才执行 onBack）；
 * - 仅确认「水平」拖动才触发，若子控件（横向滚动 Chip 行等）已消费水平手势则放弃，避免竞争误触；
 * - 与子列表上下滚动、combinedClickable 共存（复用 BrowseTab 已验证的 awaitHorizontalTouchSlopOrCancellation 模式）。
 * @param onBack 右滑超过阈值时执行：二级页=onClose 返回上一层，主 Tab 顶层页=打开侧栏
 */
fun Modifier.swipeBack(onBack: () -> Unit): Modifier = this.pointerInput(Unit) {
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
                if (selectionMode) exitSelection() else onBack()
            }
        }
    }
}

/**
 * 双子页左右滑动切换（应用页「已安装应用 / 安装包文件」）：小幅左右滑即在两页间切换。
 * - 左滑切到下一子页、右滑切到上一子页；已在首子页时右滑交回 onOpenDrawer（打开侧栏）；
 * - 多选态优先 exitSelection()；阈值 60px 比页面返回更灵敏，符合「小幅度」。
 * @param tab 当前子页索引，作为 pointerInput key 保证手势内拿到最新值
 */
fun Modifier.swipeTabSwitch(
    tab: Int,
    tabCount: Int,
    onChangeTab: (Int) -> Unit,
    onOpenDrawer: () -> Unit
): Modifier = this.pointerInput(tab) {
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
            if (kotlin.math.abs(total) > 60f) {
                if (selectionMode) exitSelection()
                else if (total < 0 && tab < tabCount - 1) onChangeTab(tab + 1)
                else if (total > 0 && tab > 0) onChangeTab(tab - 1)
                else if (total > 0) onOpenDrawer()
            }
        }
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
        Text("⏱ $page $t", fontSize = 13.sp, color = GreySub,
            modifier = Modifier.padding(horizontal = 5.dp).height(Compact.TIMING_H),
            lineHeight = 13.sp)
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
    fontSize: androidx.compose.ui.unit.TextUnit = 18.2.sp,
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
            modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            BreathingText(text = label, fontSize = 19.5.sp)
            Spacer(Modifier.width(8.dp))
            LoadingDots()
        }
    }
}

/** 醒目扫描提示条：浅蓝底 + 进度条 + 呼吸文字 + 跑马点，放在列表顶部/空态，绝不会被忽略 */
@Composable
fun ScanningBanner(text: String, detail: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp)
        .background(BlueLight, RoundedCornerShape(12.dp))
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = BlueMain, strokeWidth = 3.dp,
                modifier = Modifier.size(28.6.dp))
            Spacer(Modifier.width(12.dp))
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                BreathingText(text = text, fontSize = 19.5.sp)
                Spacer(Modifier.width(8.dp))
                LoadingDots()
            }
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            Modifier.fillMaxWidth().height(5.2.dp).clip(RoundedCornerShape(2.dp)),
            color = BlueMain, trackColor = Color.White
        )
        if (detail != null) {
            Spacer(Modifier.height(6.dp))
            Text(detail, fontSize = 15.6.sp, color = GreySub)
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp)
        .background(BlueLight, RoundedCornerShape(10.dp))
        .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(color = BlueMain, strokeWidth = 2.dp,
            modifier = Modifier.size(23.4.dp))
        Spacer(Modifier.width(10.dp))
        BreathingText("后台扫描中 · 文件会不断出现", color = BlueMain, fontSize = 16.9.sp,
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
                    modifier = Modifier.size(143.dp))
                // 内层脉冲圆（放大缩小）
                Box(Modifier.size(96.2.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }
                    .clip(CircleShape).background(BlueMain))
                Text("🔍", fontSize = 44.2.sp)
            }
            Spacer(Modifier.height(30.dp))
            Text(text, fontSize = 28.6.sp, fontWeight = FontWeight.Bold, color = BlueMain)
            Spacer(Modifier.height(12.dp))
            LoadingDots(color = BlueMain, dotSize = 12.dp)
            if (detail != null) {
                Spacer(Modifier.height(16.dp))
                Text(detail, fontSize = 16.9.sp, color = InkDark.copy(alpha = 0.7f))
            }
            Spacer(Modifier.height(26.dp))
            // 横向扫光条
            Box(Modifier.fillMaxWidth().height(7.8.dp).clip(RoundedCornerShape(3.dp))
                .background(BlueMain.copy(alpha = 0.15f))) {
                Box(Modifier.fillMaxWidth(0.35f).height(7.8.dp).clip(RoundedCornerShape(3.dp))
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
        title = { Text("操作完成", fontSize = 22.1.sp, fontWeight = FontWeight.Bold, color = BlueMain) },
        text = { Text("已输出到：\n$target\n\n是否前往该目录查看？", fontSize = 18.2.sp, color = InkDark) },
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
        title = { Text(opLabel.ifBlank { "处理中…" }, fontSize = 22.1.sp, fontWeight = FontWeight.Bold, color = BlueMain) },
        text = {
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                LinearProgressIndicator(  // 跑马灯（无限循环），文件操作耗时不确定，确定百分比反而误导
                    modifier = Modifier.fillMaxWidth().height(13.dp).clip(RoundedCornerShape(5.dp)),
                    color = BlueMain, trackColor = BlueLight)
                Spacer(Modifier.height(12.dp))
                Text("处理中，请勿关闭应用", fontSize = 15.6.sp, color = GreySub,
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
            Column(Modifier.fillMaxWidth().heightIn(max = 598.dp)) {
                OutlinedTextField(value = zipName, onValueChange = { zipName = it },
                    placeholder = { Text("压缩包名称（可留空）", fontSize = 16.9.sp) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = search, onValueChange = { search = it },
                    placeholder = { Text("搜索文件名", fontSize = 16.9.sp) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text("已选 ${selected.size} 个 · 合并打成一个 ZIP", fontSize = 14.3.sp, color = BlueMain)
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
                                Text(f.name, fontSize = 16.9.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${f.displaySize} · ${f.displayTime}", fontSize = 14.3.sp, color = GreySub)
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp)) {
            Text(f.name, fontSize = 20.8.sp, fontWeight = FontWeight.Bold, color = InkDark,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(f.absolutePath, fontSize = 14.3.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, tint = BlueMain, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(label, fontSize = 19.5.sp, color = InkDark)
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

// ---------- 应用长按操作面板（与文件操作面板一致的底部样式） ----------

@Composable
fun AppActionSheet() {
    val pkg = appActionPkg ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = cachedApps?.find { it.packageName == pkg }
    val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/安装包")
    val items = listOf(
        "启动应用" to Icons.Filled.OpenInNew,
        "提取安装包" to Icons.Filled.SaveAlt,
        "应用详情" to Icons.Filled.Info,
        "分享安装包" to Icons.Filled.Share,
        "卸载" to Icons.Filled.Delete,
        "应用设置" to Icons.Filled.Settings
    )
    ModalBottomSheet(onDismissRequest = { appActionPkg = null }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp)) {
            Text(app?.label ?: pkg, fontSize = 20.8.sp, fontWeight = FontWeight.Bold, color = InkDark,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(pkg, fontSize = 14.3.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (app != null)
                Text("v${app.version} · SDK ${app.sdk} · ${app.displaySize}${if (app.system) " · 系统应用" else ""}",
                    fontSize = 14.3.sp, color = GreySub)
            Spacer(Modifier.height(8.dp))
            items.forEach { (label, icon) ->
                Row(Modifier.fillMaxWidth().clickable {
                    appActionPkg = null
                    when (label) {
                        "启动应用" -> try {
                            val i = context.packageManager.getLaunchIntentForPackage(pkg)
                            if (i != null) context.startActivity(i)
                            else Toast.makeText(context, "该应用不可启动", Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {}
                        "提取安装包" -> if (app != null) scope.launch {
                            val r = ApkHelper.export(app, outDir)
                            Toast.makeText(context, r.msg(), Toast.LENGTH_LONG).show()
                        }
                        "应用详情" -> appDetailPackage = pkg
                        "分享安装包" -> if (app != null && File(app.apkPath).exists()) shareFiles(context, listOf(app.apkPath))
                        else Toast.makeText(context, "安装包不可读", Toast.LENGTH_SHORT).show()
                        "卸载" -> try {
                            context.startActivity(Intent(Intent.ACTION_UNINSTALL_PACKAGE,
                                Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) {
                            Toast.makeText(context, "当前系统不支持此操作", Toast.LENGTH_SHORT).show()
                        }
                        "应用设置" -> try {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) {
                            Toast.makeText(context, "当前系统不支持此操作", Toast.LENGTH_SHORT).show()
                        }
                    }
                }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, tint = if (label == "卸载") Color(0xFFC62828) else BlueMain,
                        modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(label, fontSize = 19.5.sp, color = if (label == "卸载") Color(0xFFC62828) else InkDark)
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
    // 单行紧凑布局：8 个元素一行均分，按钮 38dp
    val toolBtn = Modifier.size(49.4.dp)
    Row(Modifier.fillMaxWidth().background(Color.White).padding(vertical = 2.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly) {
        IconButton(onClick = { exitSelection() }, modifier = toolBtn) { Icon(Icons.Filled.Close, "取消", tint = BlueMain) }
        Text("已选 $n", fontSize = 15.6.sp, fontWeight = FontWeight.Bold, color = BlueMain)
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
        IconButton(onClick = {
            if (selectedPaths.size == 1) {
                val p = selectedPaths.first()
                exitSelection()
                renameTarget = p; renameDraft = File(p).name
            } else if (selectedPaths.size > 1) showBatchRename = true
        }, modifier = toolBtn) {
            Icon(Icons.Filled.DriveFileRenameOutline, "重命名", tint = BlueMain)
        }
        IconButton(onClick = { batchClipboard(false) }, modifier = toolBtn) { Icon(Icons.Filled.ContentCopy, "复制", tint = BlueMain) }
        IconButton(onClick = { batchClipboard(true) }, modifier = toolBtn) { Icon(Icons.Filled.ContentCut, "剪切", tint = BlueMain) }
        IconButton(onClick = { batchDelete() }, modifier = toolBtn) { Icon(Icons.Filled.Delete, "删除", tint = Color(0xFFC62828)) }
    }
}

// 各页面排序方式（全局保存，避免局部 remember 被重组/切页重置导致"点了没反应"）
var browseSortMode by mutableIntStateOf(0)   // 浏览页
var apkSortMode by mutableIntStateOf(0)      // 安装包页
var favSortMode by mutableIntStateOf(0)      // 收藏页
var searchSortMode by mutableIntStateOf(0)   // 全局搜索页
var trashSortMode by mutableIntStateOf(0)    // 回收站
var categorySortMode by mutableIntStateOf(0) // 分类详情页
var appSortMode by mutableIntStateOf(0)      // 已安装应用页
var cleanSortMode by mutableIntStateOf(0)    // 清理垃圾页
var videoSortMode by mutableIntStateOf(0)    // 视频转GIF页
var dupSortMode by mutableIntStateOf(0)      // 重复文件查找页
var analyzerSortMode by mutableIntStateOf(0) // 文件分析器页
var bookmarkSortMode by mutableIntStateOf(0) // 路径书签页
var lanSortMode by mutableIntStateOf(0)      // 局域网设备页
var upnpSortMode by mutableIntStateOf(0)     // UPnP设备页
var scrollTopEpoch by mutableIntStateOf(0)   // 点排序后递增，各列表页监听并回顶

// 各列表页统一使用：排序切换后视口回到第 1 条
@Composable
fun rememberSortListState(): androidx.compose.foundation.lazy.LazyListState {
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(scrollTopEpoch) { state.scrollToItem(0) }
    return state
}

@Composable
fun rememberSortGridState(): androidx.compose.foundation.lazy.grid.LazyGridState {
    val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(scrollTopEpoch) { state.scrollToItem(0) }
    return state
}

@Composable
fun rememberSortScrollState(): androidx.compose.foundation.ScrollState {
    val state = rememberScrollState()
    LaunchedEffect(scrollTopEpoch) { state.scrollTo(0) }
    return state
}

// ==================== 通用文件排序（列表类页面共用） ====================
// mode: 0=时间↓ 1=时间↑ 2=名称↑ 3=名称↓ 4=大小↓ 5=大小↑ 6=类型
val SORT_LABELS = listOf("修改时间↓（最新优先）", "修改时间↑（最旧优先）", "名称 A→Z", "名称 Z→A",
    "大小↓（大到小）", "大小↑（小到大）", "按类型")

// 各专用列表页的排序选项（mode 0 一律保持原默认顺序，避免改动既有行为）
val APP_SORT_LABELS = listOf("默认（系统→名称）", "名称 A→Z", "名称 Z→A",
    "大小↓（大到小）", "大小↑（小到大）", "SDK↓（高到低）", "用户应用优先")
val CLEAN_SORT_LABELS = listOf("默认（扫描顺序）", "大小↓（大到小）", "大小↑（小到大）", "名称 A→Z", "名称 Z→A")
val DUP_SORT_LABELS = listOf("默认（扫描顺序）", "单个大小↓（大到小）", "单个大小↑（小到大）", "重复数↓（多到少）", "重复数↑（少到多）")
val ANALYZER_SORT_LABELS = listOf("默认（大小↓）", "大小↑（小到大）", "名称 A→Z", "名称 Z→A", "修改时间↓（最新优先）")
val BOOKMARK_SORT_LABELS = listOf("默认（添加顺序）", "路径 A→Z", "路径 Z→A")
val LAN_SORT_LABELS = listOf("默认（扫描顺序）", "IP A→Z", "IP Z→A", "名称 A→Z", "名称 Z→A")
val UPNP_SORT_LABELS = listOf("默认（扫描顺序）", "名称 A→Z", "名称 Z→A", "类型 A→Z")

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
fun SortButton(mode: Int, onMode: (Int) -> Unit) = SortMenu(SORT_LABELS, mode, onMode)

// 通用排序按钮：各列表页可传自定义选项，勾选当前项
@Composable
fun SortMenu(labels: List<String>, mode: Int, onMode: (Int) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.size(28.6.dp).clickable { expanded = true }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Sort, "排序", tint = BlueMain, modifier = Modifier.size(23.4.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            labels.forEachIndexed { idx, label ->
                DropdownMenuItem(text = { Text(if (idx == mode) "✓ $label" else label, fontSize = 16.9.sp) },
                    onClick = { onMode(idx); scrollTopEpoch++; expanded = false })
            }
        }
    }
}
