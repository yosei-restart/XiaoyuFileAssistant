package com.laoyu.fileassistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/** Shizuku 状态 */
data class ShizukuState(val installed: Boolean, val running: Boolean, val granted: Boolean, val uid: Int) {
    val usable: Boolean get() = installed && running && granted
}

object ShizukuRepo {

    private const val REQ_CODE = 1001
    // 后台执行 binder 阻塞命令（避免主线程卡顿）
    private val execPool = java.util.concurrent.Executors.newCachedThreadPool()

    fun state(context: Context): ShizukuState {
        val installed = try {
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0) != null
        } catch (_: Exception) { false }
        if (!installed || Shizuku.isPreV11()) return ShizukuState(false, false, false, -1)
        val running = try { Shizuku.pingBinder() } catch (_: Exception) { false }
        val granted = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        val uid = if (granted) try { Shizuku.getUid() } catch (_: Exception) { -1 } else -1
        return ShizukuState(true, running, granted, uid)
    }

    fun requestPermission(listener: Shizuku.OnRequestPermissionResultListener) {
        Shizuku.addRequestPermissionResultListener(listener)
        Shizuku.requestPermission(REQ_CODE)
    }

    /** 绑定 shell 服务，执行一句命令，返回结果；失败返回 null */
    suspend fun exec(context: Context, command: String, timeoutMs: Long = 15000): String? {
        if (!state(context).granted) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<String?> { cont ->
                var service: IShellService? = null
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        service = try { IShellService.Stub.asInterface(binder) } catch (_: Exception) { null }
                        // 关键：binder 回调在主线程，exec 是阻塞式的 find/stat，必须切到后台线程执行，
                        // 否则扫描微信/QQ私有目录时会卡住 UI（用户反馈的卡顿根因）。
                        execPool.execute {
                            val result = try { service?.exec(command) } catch (_: RemoteException) { null }
                            try { Shizuku.unbindUserService(args(context), this, true) } catch (_: Exception) {}
                            if (cont.isActive) cont.resume(result)
                        }
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                try { Shizuku.bindUserService(args(context), conn) }
                catch (_: Exception) { if (cont.isActive) cont.resume(null) }
                cont.invokeOnCancellation {
                    try { Shizuku.unbindUserService(args(context), conn, true) } catch (_: Exception) {}
                }
            }
        }
    }

    private fun args(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShellUserService::class.java.name)
    ).daemon(false).processNameSuffix("shell").version(1)

    /**
     * 扫描微信/QQ 私有目录中有意义的文件（文档/音频/压缩包/图片/视频）。
     * 返回 "mtime秒|大小|路径" 解析后的 FileItem。
     */
    suspend fun scanPrivate(context: Context): List<FileItem> {
        // 性能关键：原方案对每个文件 fork 两次 stat（500 文件≈6秒，真机更慢）→「所有界面慢」。
        // 改用 find -printf 一次输出 mtime|size|path，零 fork（5000文件 find 仅约250ms）。
        // 先探测 -printf 是否可用，不可用退回 xargs 批量 stat（仍远快于逐文件）。
        val D = '$'
        val filter = "\\.(wav|mp3|m4a|flac|ogg|pdf|docx?|xlsx?|pptx?|txt|zip|rar|7z|jpg|jpeg|png|mp4)${D}"
        val dirs = "/sdcard/Android/data/com.tencent.mm /sdcard/Android/data/com.tencent.mobileqq"
        // %T@=mtime(浮点秒) %s=大小 %p=路径；按时间倒序取最新500，否则新下载的文件会被更早的截断掉
        val printfCmd = "find ${dirs} -type f -printf '%T@|%s|%p\\n' 2>/dev/null | " +
            "grep -iE '${filter}' | sort -t'|' -k1 -nr | head -500"
        var raw = exec(context, printfCmd, timeoutMs = 8000)
        if (raw == null || raw.startsWith("ERR:") || raw.isBlank()) {
            // 回退：xargs 批量 stat（一次 stat 处理多个文件，非逐文件 fork）
            val fallbackCmd = "find ${dirs} -type f 2>/dev/null | grep -iE '${filter}' | head -500 | " +
                "xargs -r stat -c '%Y|%s|%n' 2>/dev/null | sort -t'|' -k1 -nr"
            raw = exec(context, fallbackCmd, timeoutMs = 8000) ?: return emptyList()
        }
        if (raw.startsWith("ERR:")) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split("|", limit = 3)
            if (parts.size != 3) return@mapNotNull null
            // -printf 的 %T@ 是浮点秒（如 1797175741.305），toLongOrNull 会失败；先按 '.' 截断
            val mtimeSec = parts[0].substringBefore('.').toLongOrNull() ?: return@mapNotNull null
            val size = parts[1].toLongOrNull() ?: return@mapNotNull null
            val path = parts[2]
            val name = path.substringAfterLast('/')
            FileItem(
                path = path, name = name, size = size, modified = mtimeSec * 1000,
                kind = FileKind.of(name), source = FileItem.inferSource(path)
            )
        }.toList()
    }
}

/** 打开 Shizuku 官方安装页 */
fun openShizukuInstall(context: Context) {
    try {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://shizuku.rikka.app/download/"))
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    } catch (_: Exception) { }
}
