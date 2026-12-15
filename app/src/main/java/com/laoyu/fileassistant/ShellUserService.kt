package com.laoyu.fileassistant

import android.os.RemoteException
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 运行在 Shizuku shell 进程（UID 2000）中的 UserService。
 * 通过 AIDL 接收命令，以 shell 身份执行，返回输出。
 */
class ShellUserService : IShellService.Stub() {

    override fun exec(command: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        val out = StringBuilder()
        BufferedReader(InputStreamReader(p.inputStream, "UTF-8")).useLines { lines ->
            lines.forEach { out.append(it).append('\n') }
        }
        val err = BufferedReader(InputStreamReader(p.errorStream, "UTF-8")).readText()
        p.waitFor()
        if (err.isNotBlank() && out.isBlank()) "ERR:$err" else out.toString()
    } catch (e: Exception) {
        "ERR:${e.message}"
    }

    override fun getUid(): Int = try {
        android.system.Os.getuid()
    } catch (_: Exception) {
        -1
    }

    override fun destroyService() {
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
