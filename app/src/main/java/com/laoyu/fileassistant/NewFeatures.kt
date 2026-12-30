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
import kotlinx.coroutines.withTimeout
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

    /**
     * 两级校验：同 size 分组 → 前 8KB 快筛 → 仅第一级撞车的候选再算前 256KB 精判。
     * 与原「所有候选直接算 256KB」结果完全等价（前 256KB 相同必推出前 8KB 相同，不漏判/不误判），
     * 但绝大多数同 size 异内容文件在 8KB 阶段即被排除，读盘量大幅下降。
     */
    suspend fun find(items: List<FileItem>): List<Group> = withContext(Dispatchers.IO) {
        Parallel.refresh()   // 执行任务时按当前空闲内存动态提速
        val sameSizeGroups = items.filter { it.size > 0 }.groupBy { it.size }
            .filter { it.value.size > 1 }.values
        // 第一级：同 size 候选只读前 8KB 快筛（并行 IO）
        val c1 = sameSizeGroups.flatten()
        val shortMd5s = Parallel.map(c1) { headMd5(File(it.path), 8192) }
        val shortByPath = HashMap<String, String>(c1.size)
        c1.forEachIndexed { i, f -> shortByPath[f.path] = shortMd5s[i] }
        // 第二级：仅第一级撞车的候选读前 256KB 精判
        val c2 = ArrayList<FileItem>()
        for (sameSize in sameSizeGroups) {
            sameSize.groupBy { shortByPath[it.path] ?: "" }.values
                .filter { it.size > 1 }.forEach { c2.addAll(it) }
        }
        val fullMd5s = Parallel.map(c2) { headMd5(File(it.path), 256 * 1024) }
        val fullByPath = HashMap<String, String>(c2.size)
        c2.forEachIndexed { i, f -> fullByPath[f.path] = fullMd5s[i] }
        // 按 (size, 8KB, 256KB) 三级 key 分组，等价于原 (size, 256KB)
        val groups = ArrayList<Group>()
        for (sameSize in sameSizeGroups) {
            sameSize.groupBy { shortByPath[it.path] ?: "" }.values
                .filter { it.size > 1 }
                .forEach { pre ->
                    pre.groupBy { fullByPath[it.path] ?: "" }.values
                        .filter { it.size > 1 }
                        .forEach { groups.add(Group(it[0].size, it)) }
                }
        }
        Parallel.sortedDescendingBy(groups) { it.size * (it.files.size - 1).toLong() }
    }

    private fun headMd5(f: File, limit: Int): String = try {
        val md = MessageDigest.getInstance("MD5")
        // 读缓冲按空闲内存动态放大（64/128/256KB）但不超过本次读取量，减少系统调用
        val buf = ByteArray(minOf(Parallel.readBufSize(), limit))
        var remaining = limit
        FileInputStream(f).use { input ->
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n <= 0) break
                md.update(buf, 0, n)
                remaining -= n
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { "" }
}

// ==================== 2. 应用详情补全 + 操作 ====================
data class AppDetail(
    val label: String, val pkg: String, val version: String, val versionCode: Long,
    val minSdk: Int, val targetSdk: Int, val installer: String,
    val summary: List<Pair<String, String>>, // 自动能力总结（按等级分行，任意 App 通用）
    val permGroups: List<Pair<String, List<String>>>,  // 5 类分组：(类别标题, 中文权限名列表，纯中文)
    val unknownPerms: List<String>,                    // 系统无中文、兜底也识别不了的第三方/厂商自定义权限（折叠展示）
    val activities: Int, val services: Int, val receivers: Int, val providers: Int,  // 只留系统客观数量
    val signature: String, val apkMd5: String, val firstInstall: String, val lastUpdate: String,
    val dataDir: String, val sourceDir: String, val nativeLibDir: String, val flags: List<String>,
    val installed: Boolean = true, val apkPath: String = ""   // 未安装包：installed=false，apkPath=源文件路径
)

object AppInspector {
    suspend fun detail(context: Context, pkg: String): AppDetail = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        var flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) flags = flags or PackageManager.GET_SIGNING_CERTIFICATES
        val p: PackageInfo = pm.getPackageInfo(pkg, flags)
        val app = p.applicationInfo
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val rawPerms = p.requestedPermissions?.toList() ?: emptyList()
        val shorts = rawPerms.map { it.removePrefix("android.permission.") }.toSet()
        val (permGroups, unknownPerms) = groupPermissions(pm, rawPerms)
        AppDetail(
            label = app?.loadLabel(pm)?.toString() ?: pkg,
            pkg = pkg, version = p.versionName ?: "-",
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong(),
            minSdk = app?.minSdkVersion ?: 0, targetSdk = app?.targetSdkVersion ?: 0,
            installer = installerLabel(pm, try { pm.getInstallerPackageName(pkg) } catch (_: Exception) { null }),
            summary = buildSummary(shorts),
            permGroups = permGroups,
            unknownPerms = unknownPerms,
            activities = p.activities?.size ?: 0, services = p.services?.size ?: 0,
            receivers = p.receivers?.size ?: 0, providers = p.providers?.size ?: 0,
            signature = signatureInfo(p), apkMd5 = fileMd5(app?.sourceDir),
            firstInstall = fmt.format(java.util.Date(p.firstInstallTime)),
            lastUpdate = fmt.format(java.util.Date(p.lastUpdateTime)),
            dataDir = app?.dataDir ?: "不可用",
            sourceDir = app?.sourceDir ?: "不可用",
            nativeLibDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) app?.nativeLibraryDir ?: "不可用" else "不可用",
            flags = flagLabels(app)
        )
    }

    /** 未安装 APK 分析：getPackageArchiveInfo 直接读 APK 清单/签名，不安装；超时/失败抛中文异常，由弹窗显示失败态 */
    suspend fun detailFromApk(context: Context, apkPath: String): AppDetail = withContext(Dispatchers.IO) {
        withTimeout(15000) {
            val pm = context.packageManager
            var flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
                PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) flags = flags or PackageManager.GET_SIGNING_CERTIFICATES
            if (!File(apkPath).exists()) throw IllegalStateException("安装包文件不存在或已被删除")
            val p: PackageInfo = try {
                pm.getPackageArchiveInfo(apkPath, flags)
            } catch (e: Exception) {
                throw IllegalStateException("无法读取此安装包（文件损坏或格式不支持）", e)
            } ?: throw IllegalStateException("无法解析此安装包（文件损坏或不是有效的 APK）")
            val app = p.applicationInfo
            // getPackageArchiveInfo 返回的 ApplicationInfo 需补 sourceDir 才能 loadLabel 拿到应用名
            if (app != null) {
                app.sourceDir = apkPath
                app.publicSourceDir = apkPath
            }
            val rawPerms = p.requestedPermissions?.toList() ?: emptyList()
            val shorts = rawPerms.map { it.removePrefix("android.permission.") }.toSet()
            val (permGroups, unknownPerms) = groupPermissions(pm, rawPerms)
            AppDetail(
                label = app?.loadLabel(pm)?.toString() ?: File(apkPath).nameWithoutExtension,
                pkg = p.packageName ?: "未知",
                version = p.versionName ?: "-",
                versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong(),
                minSdk = app?.minSdkVersion ?: 0, targetSdk = app?.targetSdkVersion ?: 0,
                installer = "未安装",
                summary = buildSummary(shorts),
                permGroups = permGroups,
                unknownPerms = unknownPerms,
                activities = p.activities?.size ?: 0, services = p.services?.size ?: 0,
                receivers = p.receivers?.size ?: 0, providers = p.providers?.size ?: 0,
                signature = signatureInfo(p), apkMd5 = "",   // 未安装包不算全文件 MD5，避免大包读盘拖慢
                firstInstall = "-", lastUpdate = "-",
                dataDir = "未安装", sourceDir = apkPath, nativeLibDir = "未安装",
                flags = flagLabels(app),
                installed = false, apkPath = apkPath
            )
        }
    }

    // ===== 权限按用途 5 类（按系统权限名匹配，任意 App 通用） =====
    private val FILE_PERMS = setOf(
        "MANAGE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE",
        "READ_MEDIA_AUDIO", "READ_MEDIA_VIDEO", "READ_MEDIA_IMAGES", "READ_MEDIA_VISUAL_USER_SELECTED",
        "MOUNT_UNMOUNT_FILESYSTEMS", "WRITE_MEDIA_STORAGE"
    )
    private val NET_PERMS = setOf(
        "INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE", "CHANGE_WIFI_STATE",
        "CHANGE_NETWORK_STATE", "NEARBY_WIFI_DEVICES", "BLUETOOTH", "BLUETOOTH_SCAN",
        "BLUETOOTH_CONNECT", "BLUETOOTH_ADVERTISE", "ACCESS_WIFI_MULTICAST_STATE"
    )
    private val APP_PERMS = setOf(
        "REQUEST_INSTALL_PACKAGES", "REQUEST_DELETE_PACKAGES", "QUERY_ALL_PACKAGES",
        "PACKAGE_USAGE_STATS", "GET_TASKS", "KILL_BACKGROUND_PROCESSES", "CLEAR_APP_CACHE",
        "INSTALL_PACKAGES", "DELETE_PACKAGES", "GET_PACKAGE_SIZE"
    )
    private val NOTIFY_PERMS = setOf(
        "POST_NOTIFICATIONS", "FOREGROUND_SERVICE", "WAKE_LOCK", "RECEIVE_BOOT_COMPLETED",
        "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM", "VIBRATE", "PERSISTENT_ACTIVITY"
    )
    private val PRIVACY_PERMS = setOf(
        "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION",
        "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "WRITE_CONTACTS",
        "READ_SMS", "SEND_SMS", "RECEIVE_SMS", "READ_CALL_LOG", "WRITE_CALL_LOG",
        "READ_PHONE_STATE", "ANSWER_PHONE_CALLS", "CALL_PHONE", "BODY_SENSORS",
        "READ_CALENDAR", "WRITE_CALENDAR", "ACCESS_MEDIA_LOCATION", "READ_PHONE_NUMBERS"
    )
    private val PRIVACY_NAMES = mapOf(
        "ACCESS_FINE_LOCATION" to "位置", "ACCESS_COARSE_LOCATION" to "位置", "ACCESS_BACKGROUND_LOCATION" to "后台定位",
        "CAMERA" to "相机", "RECORD_AUDIO" to "麦克风", "READ_CONTACTS" to "通讯录", "WRITE_CONTACTS" to "通讯录",
        "READ_SMS" to "短信", "SEND_SMS" to "短信", "RECEIVE_SMS" to "短信",
        "READ_CALL_LOG" to "通话记录", "WRITE_CALL_LOG" to "通话记录", "READ_PHONE_STATE" to "电话状态",
        "ANSWER_PHONE_CALLS" to "接听电话", "CALL_PHONE" to "拨打电话", "BODY_SENSORS" to "身体传感器",
        "READ_CALENDAR" to "日历", "WRITE_CALENDAR" to "日历", "ACCESS_MEDIA_LOCATION" to "媒体位置",
        "READ_PHONE_NUMBERS" to "电话号码"
    )

    /** 自动能力总结（按风险等级分行）：仅按申请的权限生成，任意 App 通用 */
    private fun buildSummary(shorts: Set<String>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val privacyHit = PRIVACY_NAMES.filter { (k, _) -> k in shorts }.values.distinct()
        // 高敏感：相机/麦克风/位置/通讯录/短信/电话等
        if (privacyHit.isNotEmpty()) out.add("🔴 高敏感 · 涉及隐私" to privacyHit.joinToString("、"))
        // 中风险：文件读写、安装应用、后台常驻
        val mid = ArrayList<String>()
        if (shorts.contains("MANAGE_EXTERNAL_STORAGE")) mid.add("管理手机全部文件")
        else if (shorts.any { it in FILE_PERMS }) mid.add("读写共享存储文件")
        if (shorts.contains("REQUEST_INSTALL_PACKAGES")) mid.add("安装应用")
        if (shorts.any { it in setOf("QUERY_ALL_PACKAGES", "GET_TASKS") }) mid.add("读取已装应用列表")
        if (shorts.any { it in setOf("FOREGROUND_SERVICE", "RECEIVE_BOOT_COMPLETED", "WAKE_LOCK") }) mid.add("后台常驻/开机自启")
        if (mid.isNotEmpty()) out.add("🟡 中风险 · 系统与文件" to mid.joinToString("、"))
        // 常规：联网、通知等
        val low = ArrayList<String>()
        if (shorts.contains("INTERNET")) low.add("访问网络")
        if (shorts.contains("POST_NOTIFICATIONS")) low.add("发送通知")
        if (shorts.any { it in setOf("BLUETOOTH", "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT") }) low.add("蓝牙")
        if (low.isNotEmpty()) out.add("🟢 常规 · 网络与通知" to low.joinToString("、"))
        // 未申请的敏感能力（让人一眼看到没碰这些）
        val notApplied = listOf("位置", "相机", "麦克风", "通讯录", "短信", "电话状态", "身体传感器")
            .filter { it !in privacyHit }
        if (notApplied.isNotEmpty()) out.add("✅ 未申请敏感权限" to notApplied.joinToString("、"))
        if (out.isEmpty()) out.add("✅ 无特殊权限" to "未申请任何敏感权限")
        return out
    }

    /** 权限按 5 类分组，组内用系统中文名；无法翻译的第三方/厂商自定义权限收集起来折叠展示 */
    private fun groupPermissions(pm: PackageManager, raw: List<String>):
            Pair<List<Pair<String, List<String>>>, List<String>> {
        val buckets = LinkedHashMap<String, MutableList<String>>()
        val unknown = ArrayList<String>()
        for (perm in raw) {
            val s = perm.removePrefix("android.permission.")
            val cat = when {
                s in FILE_PERMS -> "📁 文件存储"
                s in NET_PERMS -> "🌐 联网"
                s in APP_PERMS -> "📱 应用管理"
                s in NOTIFY_PERMS -> "🔔 通知与后台"
                s in PRIVACY_PERMS -> "🔒 隐私敏感"
                else -> "📎 其他权限"
            }
            val cn = permLabel(pm, perm)
            if (cn == null) unknown.add(perm)
            else buckets.getOrPut(cat) { ArrayList() }.add(cn)
        }
        return buckets.toList() to unknown
    }

    /** 系统本身无中文标签的权限兜底（少数特殊权限/厂商权限） */
    private val PERM_FALLBACK = mapOf(
        "MANAGE_EXTERNAL_STORAGE" to "管理所有文件（所有文件访问权限）",
        "ACCESS_MEDIA_LOCATION" to "访问媒体文件位置",
        "SYSTEM_ALERT_WINDOW" to "显示在其他应用上层",
        "WRITE_SETTINGS" to "修改系统设置",
        "PACKAGE_USAGE_STATS" to "查看应用使用情况",
        "REQUEST_COMPANION_RUN_IN_BACKGROUND" to "后台运行配套应用",
        "REQUEST_COMPANION_USE_DATA_IN_BACKGROUND" to "后台使用配套应用数据",
        "LOADER_USAGE_STATS" to "读取加载器使用统计",
        "READ_INPUT_STATE" to "读取输入状态",
        "INSTANT_APP_FOREGROUND_SERVICE" to "即时应用前台服务",
        "COMPANION_DEVICE" to "配套设备连接",
        "BLUETOOTH_SCAN" to "蓝牙扫描",
        "BLUETOOTH_CONNECT" to "蓝牙连接",
        "BLUETOOTH_ADVERTISE" to "蓝牙广播",
        "NEARBY_WIFI_DEVICES" to "连接附近 Wi-Fi 设备",
        "BODY_SENSORS" to "读取身体传感器",
        "SCHEDULE_EXACT_ALARM" to "设置精确闹钟",
        "USE_EXACT_ALARM" to "使用精确闹钟",
        "ACCESS_BACKGROUND_LOCATION" to "后台获取位置",
        "CAMERA" to "拍摄照片和视频",
        "RECORD_AUDIO" to "录制音频",
        "READ_CONTACTS" to "读取联系人",
        "WRITE_CONTACTS" to "修改联系人",
        "READ_CALL_LOG" to "读取通话记录",
        "WRITE_CALL_LOG" to "修改通话记录",
        "READ_SMS" to "读取短信",
        "SEND_SMS" to "发送短信",
        "RECEIVE_SMS" to "接收短信",
        "READ_PHONE_STATE" to "读取电话状态",
        "ANSWER_PHONE_CALLS" to "接听电话",
        "ACCESS_FINE_LOCATION" to "获取精确位置",
        "ACCESS_COARSE_LOCATION" to "获取大致位置",
        "VIBRATE" to "控制振动",
        "DISABLE_KEYGUARD" to "禁用锁屏",
        "MOUNT_UNMOUNT_FILESYSTEMS" to "挂载/卸载文件系统",
        "REBOOT" to "重启设备",
        "SHUTDOWN" to "关机",
        "INSTALL_PACKAGES" to "安装应用",
        "DELETE_PACKAGES" to "卸载应用",
        "CLEAR_APP_CACHE" to "清除应用缓存",
        "KILL_BACKGROUND_PROCESSES" to "结束后台进程",
        "GET_TASKS" to "获取应用任务信息",
        "PERSISTENT_ACTIVITY" to "常驻前台",
        "com.google.android.c2dm.permission.RECEIVE" to "接收云端推送",
        "READ_PRIVILEGED_PHONE_STATE" to "读取受保护的电话状态",
        "WRITE_WALLPAPER" to "设置壁纸",
        "com.android.launcher.permission.INSTALL_SHORTCUT" to "安装快捷方式",
        "com.android.launcher.permission.UNINSTALL_SHORTCUT" to "卸载快捷方式",
        "CHANGE_COMPONENT_ENABLED_STATE" to "启用或停用应用组件",
        "ACCESS_BLUETOOTH_SHARE" to "访问蓝牙共享",
        "READ_OWNER_DATA" to "读取设备所有者数据",
        "WRITE_OWNER_DATA" to "修改设备所有者数据",
        // 常见第三方 SDK / 厂商自定义权限（补中文，避免露英文）
        "com.google.android.gms.permission.AD_ID" to "读取广告标识符",
        "com.google.android.providers.gsf.permission.READ_GSERVICES" to "读取 Google 服务配置",
        "com.google.android.c2dm.permission.SEND" to "接收云端推送消息",
        "com.google.android.finsky.permission.BIND_GET_INSTALL_REFERRER_SERVICE" to "读取安装来源",
        "com.android.vending.CHECK_LICENSE" to "检查应用授权",
        "com.android.launcher.permission.READ_SETTINGS" to "读取桌面设置",
        "com.android.launcher.permission.WRITE_SETTINGS" to "修改桌面设置",
        "com.huawei.android.launcher.permission.CHANGE_BADGE" to "修改桌面角标（华为）",
        "com.huawei.android.launcher.permission.READ_SETTINGS" to "读取桌面设置（华为）",
        "com.huawei.android.launcher.permission.WRITE_SETTINGS" to "修改桌面设置（华为）",
        "com.sec.android.provider.badge.permission.READ" to "读取桌面角标（三星）",
        "com.sec.android.provider.badge.permission.WRITE" to "修改桌面角标（三星）",
        "com.sec.android.app.launcher.permission.READ_SETTINGS" to "读取桌面设置（三星）",
        "com.miui.home.permission.READ_SETTINGS" to "读取桌面设置（小米）",
        "com.oppo.launcher.permission.READ_SETTINGS" to "读取桌面设置（OPPO）",
        "com.vivo.launcher.permission.READ_SETTINGS" to "读取桌面设置（vivo）",
        "WRITE_MEDIA_STORAGE" to "写入媒体存储",
        "MANAGE_DOCUMENTS" to "管理文档"
    )

    /** 常见第三方/厂商自定义权限按关键字归类（系统无中文时的保守推测，仅进「其他权限」） */
    private fun vendorPermLabel(perm: String): String? {
        val p = perm.lowercase(Locale.ROOT)
        return when {
            "ad_id" in p || "adid" in p || "pangolin" in p || "gdt" in p || "umeng" in p ||
                "bytedance" in p || "toutiao" in p || "mobad" in p || ".msa" in p ||
                "supplementarydid" in p -> "广告/统计标识"
            "push" in p || "c2dm" in p || "messag" in p || "mipush" in p || "jpush" in p ||
                "getui" in p -> "消息推送"
            "badge" in p || "shortcut" in p || "launcher" in p || "desktop" in p ||
                "widget" in p -> "桌面角标/快捷方式"
            "huawei" in p || "miui" in p || "oppo" in p || "vivo" in p || "meizu" in p ||
                "coloros" in p || "funtouch" in p || "sec.android" in p || "samsung" in p ||
                "flyme" in p || "honor" in p || "oplus" in p || "heytap" in p ||
                "iadb" in p || ".api" in p -> "厂商系统接口"
            "google" in p || "gms" in p || "gsf" in p || "firebase" in p || "finsky" in p -> "Google 服务"
            else -> null
        }
    }

    /** 全数权限中文：有中文只显示中文（不夹英文）；系统无中文时查兜底表/关键字，仍识别不了返回 null */
    private fun permLabel(pm: PackageManager, perm: String): String? {
        val short = perm.removePrefix("android.permission.")
        val label = try {
            pm.getPermissionInfo(perm, 0)?.loadLabel(pm)?.toString()?.trim()
        } catch (_: Exception) { null }
        // 判断是否为「含中文」的有效标签，避免把英文残片（如 .PERMISSION）当中文显示
        val hasChinese = { s: String? -> !s.isNullOrBlank() && s.any { it.code in 0x4E00..0x9FFF } }
        return when {
            hasChinese(label) && label != perm -> label!!
            PERM_FALLBACK.containsKey(short) -> PERM_FALLBACK[short]!!
            PERM_FALLBACK.containsKey(perm) -> PERM_FALLBACK[perm]!!
            hasChinese(label) -> label!!
            else -> vendorPermLabel(perm)
        }
    }

    private fun installerLabel(pm: PackageManager, installer: String?): String = when (installer) {
        null, "" -> "未知（侧载）"
        "com.android.vending" -> "Google Play 商店"
        "com.tencent.android.qqdownloader" -> "应用宝"
        "com.tencent.assistant" -> "腾讯手机管家"
        "com.baidu.appsearch" -> "百度手机助手"
        "com.miui.gamebooster" -> "小米游戏中心"
        "com.miui.securitycenter" -> "小米应用商店"
        else -> try {
            pm.getApplicationInfo(installer, 0).loadLabel(pm).toString()
        } catch (_: Exception) { installer }
    }

    /** 签名证书 X.509：主体 CN / 算法 / 有效期 / SHA-256（对应 My APK 图7） */
    private fun signatureInfo(p: PackageInfo): String {
        return try {
            val bytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                p.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION") p.signatures?.firstOrNull()?.toByteArray()
            } ?: return "不可用"
            val cert = java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(java.io.ByteArrayInputStream(bytes)) as java.security.cert.X509Certificate
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }
            "主体：${cert.subjectX500Principal.name}\n算法：${cert.sigAlgName}\n" +
                "有效期：${fmt.format(cert.notBefore)} ~ ${fmt.format(cert.notAfter)}\nSHA-256：$sha"
        } catch (_: Exception) { "不可用" }
    }

    /** 应用 FLAGS 中文标签 */
    private fun flagLabels(app: android.content.pm.ApplicationInfo?): List<String> {
        if (app == null) return emptyList()
        val f = app.flags
        val out = ArrayList<String>()
        if (f and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) out.add("调试版")
        if (f and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP != 0) out.add("允许备份")
        if (f and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) out.add("系统应用")
        if (f and android.content.pm.ApplicationInfo.FLAG_LARGE_HEAP != 0) out.add("大内存堆")
        if (f and android.content.pm.ApplicationInfo.FLAG_HARDWARE_ACCELERATED != 0) out.add("硬件加速")
        if (f and android.content.pm.ApplicationInfo.FLAG_KILL_AFTER_RESTORE != 0) out.add("恢复后终止")
        if (f and android.content.pm.ApplicationInfo.FLAG_RESTORE_ANY_VERSION != 0) out.add("允许跨版本恢复")
        if (f and android.content.pm.ApplicationInfo.FLAG_EXTERNAL_STORAGE != 0) out.add("外部存储安装")
        if (f and android.content.pm.ApplicationInfo.FLAG_IS_GAME != 0) out.add("游戏")
        return out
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

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).swipeBack(onClose)) {
        TimingLine("查重")
        CompactSubTitle("重复文件查找", onClose) {
            SortMenu(DUP_SORT_LABELS, dupSortMode, { dupSortMode = it })
            CompactIconBtn("重新扫描", onClick = {
                scanning = true; scope.launch {
                    invalidateFileCache(); groups = DuplicateFinder.find(scanCached(context)); scanning = false
                }
            }) { Icon(Icons.Filled.Refresh, "重新扫描", tint = BlueMain, modifier = Modifier.size(23.4.dp)) }
        }
        val shownGroups = remember(groups, dupSortMode) {
            when (dupSortMode) {
                1 -> groups.sortedByDescending { it.size }
                2 -> groups.sortedBy { it.size }
                3 -> groups.sortedByDescending { it.files.size }
                4 -> groups.sortedBy { it.files.size }
                else -> groups
            }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 15.6.sp, color = BlueMain,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
        if (scanning) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Spacer(Modifier.height(10.dp)); Text("正在比对文件内容…", fontSize = 16.9.sp, color = GreySub)
                }
            }
        } else if (groups.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("✅", fontSize = 62.4.sp); Spacer(Modifier.height(8.dp))
                    Text("没有发现重复文件", fontSize = 18.2.sp, color = GreySub)
                }
            }
        } else {
            Text("发现 ${groups.size} 组重复 · 可释放约 ${FileItem.formatSize(wasted)}",
                fontSize = 13.sp, color = BlueMain, lineHeight = 13.sp,
                modifier = Modifier.padding(horizontal = 5.dp).height(Compact.STAT_H))
            val listState = rememberSortListState()
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                shownGroups.forEach { g ->
                    item {
                        Card(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                Text("每组 ${g.files.size} 个 · 单个 ${FileItem.formatSize(g.size)}",
                                    fontSize = 16.9.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                g.files.forEach { f ->
                                    Row(Modifier.fillMaxWidth().height(Compact.ROW_H), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(f.name, fontSize = 19.5.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(f.path, fontSize = 13.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        TextButton(onClick = {
                                            scope.launch {
                                                val r = withContext(Dispatchers.IO) { ExtraRepo.moveToTrash(File(f.path)) }
                                                msg = "已移动回收站"
                                                // 增量移除：只从当前 groups 剔除该项，不重扫全盘、不重算 MD5（毫秒级刷新）
                                                if (r is OpResult.Success) {
                                                    groups = groups.mapNotNull { g ->
                                                        val rest = g.files.filterNot { it.path == f.path }
                                                        if (rest.size > 1) g.copy(files = rest) else null
                                                    }
                                                }
                                            }
                                        }) { Text("删", color = Color(0xFFC62828), fontSize = 15.6.sp) }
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
    var scanning by remember { mutableStateOf(true) }
    // 监听后台补全 epoch：进页时若全量FS/私有目录还没扫完，扫完会自动重算，不再停在 0 B
    LaunchedEffect(fileChangeEpoch, backgroundReadyEpoch) {
        scanning = true
        val __t = System.currentTimeMillis()
        val all = scanCached(context)
        stats = StorageAnalyzer.analyze(all)
        total = all.sumOf { it.size }
        big = all.sortedByDescending { it.size }.take(20)
        recordTiming("分析器", System.currentTimeMillis() - __t, "${all.size}文件")
        scanning = false
    }
    // 首次扫描且数据未就绪时显示加载态，避免干巴巴的「0 B」误导
    if (scanning && total == 0L) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator("正在统计文件…") }
        return
    }
    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).swipeBack(onClose)) {
        TimingLine("分析器")
        CompactSubTitle("文件分析器", onClose) {
            SortMenu(ANALYZER_SORT_LABELS, analyzerSortMode, { analyzerSortMode = it })
        }
        val shownBig = remember(big, analyzerSortMode) {
            when (analyzerSortMode) {
                1 -> big.sortedBy { it.size }
                2 -> big.sortedWith(compareBy<FileItem> { it.name.lowercase(java.util.Locale.ROOT) })
                3 -> big.sortedByDescending { it.name.lowercase(java.util.Locale.ROOT) }
                4 -> big.sortedByDescending { it.modified }
                else -> big
            }
        }
        val listState = rememberSortListState()
        val shownKey = shownBig.joinToString("|") { it.path }
        LaunchedEffect(shownKey, selectionMode) { selectionSource = shownBig.map { it.path } }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp), shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Text("已索引文件占用", fontSize = 18.2.sp, color = GreySub)
                        Text(FileItem.formatSize(total), fontSize = 36.4.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                        Spacer(Modifier.height(2.dp))
                        stats.forEach { s ->
                            val pct = if (total == 0L) 0f else s.bytes.toFloat() / total
                            Column(Modifier.padding(vertical = 1.dp)) {
                                Row(Modifier.fillMaxWidth()) {
                                    Text("${s.kind.emoji} ${s.kind.label}", fontSize = 16.9.sp, color = InkDark, modifier = Modifier.weight(1f))
                                    Text("${s.displaySize} · ${(pct * 100).toInt()}%", fontSize = 15.6.sp, color = GreySub)
                                }
                                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth().height(7.8.dp),
                                    color = BlueMain, trackColor = BlueLight)
                            }
                        }
                    }
                }
            }
            item { SectionTitle("最大的 20 个文件") }
            items(shownBig, key = { it.path }) { f ->
                FileRow(f) { openFile(context, File(f.path)) }
            }
        }
    }
}

// ==================== UI：书签管理 ====================
@Composable
fun BookmarkManagerScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var paths by remember(bookmarksEpoch) { mutableStateOf(Bookmarks.all(context)) }
    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC)).swipeBack(onClose)) {
        CompactSubTitle("路径书签（${paths.size}）", onClose) {
            SortMenu(BOOKMARK_SORT_LABELS, bookmarkSortMode, { bookmarkSortMode = it })
        }
        val shownPaths = remember(paths, bookmarkSortMode) {
            when (bookmarkSortMode) {
                1 -> paths.sortedWith(compareBy<String> { it.lowercase(java.util.Locale.ROOT) })
                2 -> paths.sortedByDescending { it.lowercase(java.util.Locale.ROOT) }
                else -> paths
            }
        }
        if (shownPaths.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🔖", fontSize = 62.4.sp); Spacer(Modifier.height(8.dp))
                    Text("还没有书签", fontSize = 18.2.sp, color = GreySub)
                    Text("在浏览页点「☆ 加书签」收藏当前路径", fontSize = 15.6.sp, color = GreySub)
                }
            }
        } else {
            val listState = rememberSortListState()
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(shownPaths, key = { it }) { p ->
                    Row(Modifier.fillMaxWidth().height(Compact.ROW_H).background(Color.White).clickable {
                        browseNavigateTo(p); onClose()
                    }.padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("📁", fontSize = 26.sp); Spacer(Modifier.width(12.dp))
                        Text(p, fontSize = 19.5.sp, color = InkDark, modifier = Modifier.weight(1f),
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
fun AppDetailDialog(pkg: String, onClose: () -> Unit, apkPath: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf<AppDetail?>(null) }
    var errMsg by remember { mutableStateOf<String?>(null) }
    var showUnknown by remember { mutableStateOf(false) }
    LaunchedEffect(pkg, apkPath) {
        d = null; errMsg = null; showUnknown = false
        try {
            d = if (apkPath != null) AppInspector.detailFromApk(context, apkPath) else AppInspector.detail(context, pkg)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            errMsg = "解析超时（超过 15 秒），文件可能损坏或存储读取过慢"
        } catch (e: Exception) {
            errMsg = e.message ?: "无法解析此安装包"
        }
    }

    fun openSettings(action: String) {
        try {
            context.startActivity(Intent(action, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, "当前系统不支持此操作", Toast.LENGTH_SHORT).show()
        }
    }

    fun installApk() {
        try {
            val f = File(d?.apkPath ?: apkPath ?: return)
            val uri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N)
                androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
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
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("${d?.label ?: "应用详情"}${if (apkPath != null) "（未安装）" else ""}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (errMsg != null) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("⚠️ 无法解析", fontSize = 16.9.sp, fontWeight = FontWeight.Bold, color = Color(0xFFC62828))
                        Text(errMsg!!, fontSize = 14.3.sp, color = GreySub,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                    return@Column
                }
                if (d == null) {
                    LoadingIndicator(); return@Column
                }
                @Composable
                fun detailRow(k: String, v: String) {
                    Column(Modifier.padding(vertical = 2.dp)) {
                        Text(k, fontSize = 14.3.sp, color = GreySub)
                        Text(v, fontSize = 15.6.sp, color = InkDark)
                    }
                }
                val det = d!!
                // 能力总览（按风险等级分行，任意 App 通用）
                Card(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F4FD)),
                    shape = RoundedCornerShape(10.dp)) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("这个程序会干嘛", fontSize = 15.6.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                        det.summary.forEach { (level, text) ->
                            val lvColor = when {
                                level.startsWith("🔴") -> Color(0xFFC62828)
                                level.startsWith("🟡") -> Color(0xFFB45309)
                                level.startsWith("🟢") -> Color(0xFF0F6E56)
                                else -> Color(0xFF0F6E56)
                            }
                            Column(Modifier.padding(top = 3.dp)) {
                                Text(level, fontSize = 14.3.sp, fontWeight = FontWeight.Bold, color = lvColor)
                                Text(text, fontSize = 14.3.sp, color = InkDark)
                            }
                        }
                    }
                }
                if (!det.installed) {
                    Text("未安装包 · 以下为安装前的权限与签名分析", fontSize = 13.sp, color = GreySub,
                        modifier = Modifier.padding(top = 2.dp))
                }
                detailRow("应用名称", det.label)
                detailRow("包名", det.pkg)
                detailRow("版本", "${det.version} (${det.versionCode})")
                detailRow("SDK", "最小 ${det.minSdk} / 目标 ${det.targetSdk}")
                if (det.installed) {
                    detailRow("安装来源", det.installer)
                    detailRow("安装时间", det.firstInstall)
                    detailRow("更新时间", det.lastUpdate)
                }
                if (det.flags.isNotEmpty()) detailRow("属性", det.flags.joinToString(" · "))
                detailRow("组件数量", "活动 ${det.activities} · 服务 ${det.services} · 广播 ${det.receivers} · 提供者 ${det.providers}")
                // 权限按 5 类分组，全中文 + 全局连续序号
                var seq = 0
                det.permGroups.forEach { (title, items) ->
                    detailRow(title, items.joinToString("\n") { "${++seq}. $it" })
                }
                // 无法翻译的第三方/厂商自定义权限：折叠成一行，点开才看原始名
                if (det.unknownPerms.isNotEmpty()) {
                    Column(Modifier.padding(vertical = 2.dp)) {
                        Text("另有 ${det.unknownPerms.size} 项第三方/厂商自定义权限（无中文说明，点击${if (showUnknown) "收起" else "查看"}）",
                            fontSize = 14.3.sp, color = GreySub,
                            modifier = Modifier.clickable { showUnknown = !showUnknown })
                        if (showUnknown) {
                            Text(det.unknownPerms.joinToString("\n") { "${++seq}. $it" },
                                fontSize = 13.sp, color = GreySub,
                                modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
                detailRow("签名证书", det.signature)
                if (det.installed) detailRow("APK MD5", det.apkMd5)  // 未安装包不算全文件 MD5（避免大包读盘拖慢）
                detailRow("安装包路径", det.sourceDir)
                if (det.installed) {
                    detailRow("数据路径", det.dataDir)
                    detailRow("原生库路径", det.nativeLibDir)
                }
                Spacer(Modifier.height(8.dp))
                if (det.installed) {
                    Text("应用管理", fontSize = 16.9.sp, fontWeight = FontWeight.Bold, color = BlueMain)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { openSettings(Intent.ACTION_UNINSTALL_PACKAGE) },
                            modifier = Modifier.weight(1f).height(46.8.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) {
                            Text("卸载", fontSize = 14.3.sp, maxLines = 1, softWrap = false)
                        }
                        Button(onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) },
                            modifier = Modifier.weight(1f).height(46.8.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text("强停/清缓存", fontSize = 14.3.sp, maxLines = 1, softWrap = false)
                        }
                    }
                    Text("「强停/清缓存」跳转到系统应用详情页操作（Android 不开放直接强停/清缓存的公开接口）。",
                        fontSize = 13.sp, color = GreySub, modifier = Modifier.padding(top = 4.dp))
                } else {
                    Button(onClick = { installApk() }, modifier = Modifier.fillMaxWidth().height(46.8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BlueMain)) {
                        Text("安装此包", fontSize = 15.6.sp)
                    }
                }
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
                    fontSize = 15.6.sp, color = GreySub)
                Text("按当前选择顺序重命名，同名会跳过。", fontSize = 14.3.sp, color = GreySub)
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
            Column(Modifier.fillMaxWidth().heightIn(max = 546.dp)) {
                if (loading) LoadingIndicator() else {
                    Text("共 ${entries.size} 项 · 压缩包 ${FileItem.formatSize(File(path).length())}",
                        fontSize = 13.sp, color = GreySub)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        items(entries) { e ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (e.isDir) "📁" else "📄", fontSize = 19.5.sp)
                                Spacer(Modifier.width(8.dp))
                                Text(e.name, fontSize = 15.6.sp, color = InkDark, modifier = Modifier.weight(1f),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (!e.isDir && e.size > 0) Text(e.displaySize, fontSize = 14.3.sp, color = GreySub)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } }
    )
}
