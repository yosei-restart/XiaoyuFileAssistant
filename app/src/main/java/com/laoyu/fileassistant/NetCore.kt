@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.laoyu.fileassistant

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.*
import java.net.*
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors

// ==================== 从PC访问：内置 HTTP 文件服务器 ====================

object PcHttpServer {
    @Volatile private var server: ServerSocket? = null
    @Volatile var running = false
        private set
    var port = 8899
    private val pool = Executors.newCachedThreadPool()
    private val root: File get() = android.os.Environment.getExternalStorageDirectory()

    fun start(): String {
        if (running) return "已在运行"
        return try {
            // 显式绑定 0.0.0.0（所有网卡），确保局域网/热点客户端可连
            server = ServerSocket(port, 50, InetAddress.getByName("0.0.0.0"))
            running = true
            pool.execute {
                while (running) {
                    try {
                        val s = server?.accept() ?: break
                        pool.execute { handle(s) }
                    } catch (_: Exception) { break }
                }
            }
            "已启动"
        } catch (e: Exception) { "启动失败：${e.message}" }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) {}
        server = null
    }

    /** 自检：逐个连接页面显示的实际网卡 IP（不再只连 127.0.0.1），验证服务在各网卡地址上监听并响应 */
    fun selfCheck(context: Context): String {
        if (!running || server == null) return "服务未启动——先点「启动服务」"
        val ips = ipEntries(context).map { it.ip }
        if (ips.isEmpty()) return "自检失败：未检测到网络地址"
        val lines = ArrayList<String>()
        var okCount = 0
        ips.forEach { ip ->
            val ok = try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(ip, port), 2000)
                    s.soTimeout = 2000
                    s.getOutputStream().write("GET / HTTP/1.0\r\nHost: localhost\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    s.getOutputStream().flush()
                    val first = s.getInputStream().bufferedReader().readLine() ?: ""
                    first.contains("200")
                }
            } catch (_: Exception) { false }
            if (ok) okCount++
            lines.add("$ip:$port ${if (ok) "HTTP 200 ✓" else "无响应"}")
        }
        val head = if (okCount > 0) "自检通过：$okCount/${ips.size} 个地址响应" else "自检失败：所有地址均无响应"
        return head + "\n" + lines.joinToString("\n")
    }

    fun localIp(context: Context): String = try {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ip = wm?.connectionInfo?.ipAddress ?: 0
        if (ip != 0) {
            String.format(Locale.getDefault(), "%d.%d.%d.%d",
                ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff)
        } else {
            val en = NetworkInterface.getNetworkInterfaces()
            var r = ""
            while (en.hasMoreElements()) {
                val ni = en.nextElement()
                val ads = ni.inetAddresses
                while (ads.hasMoreElements()) {
                    val a = ads.nextElement()
                    val h = a.hostAddress ?: ""
                    if (!a.isLoopbackAddress && h.contains(".") && !h.startsWith("169.254")) { r = h; break }
                }
                if (r.isNotBlank()) break
            }
            r.ifBlank { "未获取到IP" }
        }
    } catch (_: Exception) { "未获取到IP" }

    data class IpEntry(val ip: String, val label: String)

    /**
     * 列出可用于局域网互联的地址 + 来源标签。
     * 过滤蜂窝数据接口（rmnet/ccmni/wwan）——那是运营商 APN 内网，电脑无法通过 WiFi 连到，
     * 正是「显示 10.x 却连不上」的根因。保留 WiFi / 热点 / 以太网。
     */
    fun ipEntries(context: Context): List<IpEntry> = try {
        val out = LinkedHashMap<String, String>() // ip -> label
        fun labelOf(name: String): String {
            val n = name.lowercase(Locale.ROOT)
            return when {
                n.contains("rmnet") || n.contains("ccmni") || n.contains("wwan") ||
                    n.contains("cellular") -> "蜂窝"
                n.contains("ap") || n.contains("tether") || n.contains("hotspot") -> "热点"
                n.startsWith("wlan") -> "WiFi"
                n.startsWith("eth") -> "以太网"
                else -> "局域网"
            }
        }
        val en = NetworkInterface.getNetworkInterfaces()
        while (en.hasMoreElements()) {
            val ni = en.nextElement()
            if (!ni.isUp) continue
            val label = labelOf(ni.name)
            val ads = ni.inetAddresses
            while (ads.hasMoreElements()) {
                val a = ads.nextElement()
                val h = a.hostAddress ?: ""
                if (a is Inet4Address && !a.isLoopbackAddress && !h.startsWith("169.254")) {
                    // 按 IP 段二次识别：热点常见 192.168.43.x / 172.20.10.x，蜂窝常见 10.x
                    val finalLabel = when {
                        label == "蜂窝" || h.startsWith("10.") -> "蜂窝"
                        h.startsWith("192.168.43.") || h.startsWith("172.20.10.") -> "热点"
                        else -> label
                    }
                    if (!out.containsKey(h)) out[h] = finalLabel
                }
            }
        }
        // 兜底：NetworkInterface 拿不到时用 WifiManager（WiFi 地址）
        if (out.isEmpty()) {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.connectionInfo?.ipAddress?.let { ip ->
                if (ip != 0) out[String.format(Locale.getDefault(), "%d.%d.%d.%d",
                    ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff)] = "WiFi"
            }
        }
        // 热点优先显示（电脑连热点场景），其次 WiFi/以太网
        val order = mapOf("热点" to 0, "WiFi" to 1, "以太网" to 2, "局域网" to 3, "蜂窝" to 9)
        out.map { IpEntry(it.key, it.value) }.sortedBy { order[it.label] ?: 9 }
    } catch (_: Exception) { emptyList() }

    /**
     * 纯按网卡接口名识别「电脑可连」的地址，不套 ipEntries 的 10.x 段判定。
     * 蜂窝接口（rmnet/ccmni/wwan/cellular）是运营商 APN 内网，电脑经 WiFi/热点不可达 → 排除；
     * 保留 WiFi / 热点 / 以太网 / 局域网，热点优先。
     * 独立函数，ipEntries 判定段零改动。
     */
    fun reachableEntries(context: Context): List<IpEntry> = try {
        val out = LinkedHashMap<String, String>()
        fun lanLabel(name: String): String? {
            val n = name.lowercase(Locale.ROOT)
            return when {
                n.contains("rmnet") || n.contains("ccmni") || n.contains("wwan") ||
                    n.contains("cellular") -> null // 蜂窝接口，排除
                n.startsWith("ap") || n.contains("softap") || n.contains("tether") ||
                    n.contains("hotspot") -> "热点"
                n.startsWith("wlan") -> "WiFi"
                n.startsWith("eth") -> "以太网"
                else -> "局域网"
            }
        }
        val en = NetworkInterface.getNetworkInterfaces()
        while (en.hasMoreElements()) {
            val ni = en.nextElement()
            if (!ni.isUp) continue
            val label = lanLabel(ni.name) ?: continue
            val ads = ni.inetAddresses
            while (ads.hasMoreElements()) {
                val a = ads.nextElement()
                val h = a.hostAddress ?: ""
                if (a is Inet4Address && !a.isLoopbackAddress && !h.startsWith("169.254")) {
                    if (!out.containsKey(h)) out[h] = label
                }
            }
        }
        // 兜底：NetworkInterface 拿不到时用 WifiManager（WiFi 地址）
        if (out.isEmpty()) {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.connectionInfo?.ipAddress?.let { ip ->
                if (ip != 0) out[String.format(Locale.getDefault(), "%d.%d.%d.%d",
                    ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff)] = "WiFi"
            }
        }
        val order = mapOf("热点" to 0, "WiFi" to 1, "以太网" to 2, "局域网" to 3)
        out.map { IpEntry(it.key, it.value) }.sortedBy { order[it.label] ?: 9 }
    } catch (_: Exception) { emptyList() }

    /** 兼容旧调用：返回可用局域网 IP 列表（不含蜂窝） */
    fun allIps(context: Context): List<String> = ipEntries(context).map { it.ip }
        .ifEmpty { listOf("未获取到IP") }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 15000
            val ins = BufferedInputStream(sock.getInputStream())
            val outs = BufferedOutputStream(sock.getOutputStream())
            // 读请求行
            val line = readLine(ins) ?: return
            val parts = line.split(" ")
            if (parts.size < 2) { sendHead(outs, "400 Bad Request"); sock.close(); return }
            val method = parts[0].uppercase(Locale.ROOT)
            var target = parts[1]
            // 跳过 header
            while (true) {
                val h = readLine(ins) ?: break
                if (h.isEmpty()) break
            }
            target = URLDecoder.decode(target, "UTF-8")
            val qIndex = target.indexOf('?')
            val query = if (qIndex >= 0) target.substring(qIndex + 1) else ""
            var path = if (qIndex >= 0) target.substring(0, qIndex) else target
            if (!path.startsWith("/")) path = "/$path"
            val params = parseQuery(query)

            when (method) {
                "GET" -> {
                    if (params.containsKey("q")) {
                        // 搜索：/?q=关键词 —— 限 2万目录/200 结果，防全盘卡死
                        val kw = params["q"]?.trim().orEmpty()
                        sendHtml(outs, if (kw.isEmpty()) dirHtml("/") else searchHtml(kw))
                    } else if (path == "/" && !params.containsKey("p")) {
                        sendHtml(outs, dirHtml("/"))
                    } else {
                        val p = params["p"] ?: path.trimStart('/')
                        val f = safeFile(p)
                        if (f == null) { sendHead(outs, "403 Forbidden", extra = "X-Reason: outside root"); sock.close(); return }
                        if (f.isDirectory) sendHtml(outs, dirHtml(p))
                        else if (f.isFile) sendFile(outs, f)
                        else sendHead(outs, "404 Not Found")
                    }
                }
                "POST" -> {
                    when (path) {
                        // 上传：/upload?p=目标目录&name=文件名，body 为文件字节
                        "/upload" -> {
                            val dir = params["p"] ?: ""
                            val name = params["name"] ?: "upload.bin"
                            val len = params["len"]?.toLongOrNull() ?: -1L
                            val dest = safeFile("$dir/$name")
                            if (dest == null || !validName(name)) { sendHead(outs, "403 Forbidden"); sock.close(); return }
                            try {
                                dest.parentFile?.mkdirs()
                                val data: ByteArray = if (len in 0..(500L * 1024 * 1024)) {
                                    val baos = ByteArrayOutputStream()
                                    val buf = ByteArray(8192)
                                    var total = 0L
                                    while (total < len) {
                                        val n = ins.read(buf)
                                        if (n <= 0) break
                                        baos.write(buf, 0, n); total += n
                                    }
                                    baos.toByteArray()
                                } else {
                                    ins.readBytes()
                                }
                                FileOutputStream(dest).use { fos -> fos.write(data) }
                                notifyFileChanged()
                                sendHtml(outs, okHtml("已保存 ${dest.name}（${data.size} 字节）到 ${dest.parent}"))
                            } catch (e: Exception) {
                                sendHead(outs, "500 Internal Server Error")
                            }
                        }
                        // 删除（移入回收站，可恢复）：/delete?p=相对路径
                        "/delete" -> {
                            val f = safeFile(params["p"] ?: "")
                            if (f == null || !f.exists() || !f.canWrite()) {
                                sendHead(outs, "403 Forbidden")
                            } else if (moveToTrashWeb(f)) {
                                sendHtml(outs, okHtml("已删除「${esc(f.name)}」（移入回收站，可在 App 内恢复）"))
                            } else {
                                sendHead(outs, "500 Internal Server Error")
                            }
                        }
                        // 重命名：/rename?p=相对路径&name=新名称
                        "/rename" -> {
                            val f = safeFile(params["p"] ?: "")
                            val name = params["name"]?.trim().orEmpty()
                            val dest = if (f != null && validName(name)) safeFile("${f.parentFile?.relativeTo(root)?.path.orEmpty()}/$name") else null
                            when {
                                f == null || !f.exists() || dest == null -> sendHead(outs, "403 Forbidden")
                                dest.exists() -> sendHtml(outs, okHtml("重命名失败：已存在同名「${esc(name)}」"))
                                f.renameTo(dest) -> {
                                    notifyFileChanged()
                                    sendHtml(outs, okHtml("已重命名为「${esc(name)}」"))
                                }
                                else -> sendHead(outs, "500 Internal Server Error")
                            }
                        }
                        // 新建文件夹：/mkdir?p=目标目录&name=文件夹名
                        "/mkdir" -> {
                            val dir = safeFile(params["p"] ?: "")
                            val name = params["name"]?.trim().orEmpty()
                            val dest = if (dir != null && dir.isDirectory && validName(name)) safeFile("${dir.relativeTo(root).path.orEmpty()}/$name") else null
                            when {
                                dir == null || !dir.isDirectory || dest == null -> sendHead(outs, "403 Forbidden")
                                dest.exists() -> sendHtml(outs, okHtml("新建失败：已存在「${esc(name)}」"))
                                dest.mkdirs() -> {
                                    notifyFileChanged()
                                    sendHtml(outs, okHtml("已新建文件夹「${esc(name)}」"))
                                }
                                else -> sendHead(outs, "500 Internal Server Error")
                            }
                        }
                        else -> sendHead(outs, "404 Not Found")
                    }
                }
                else -> sendHead(outs, "405 Method Not Allowed")
            }
            outs.flush()
        } catch (_: Exception) {}
        finally { try { sock.close() } catch (_: Exception) {} }
    }

    private fun safeFile(path: String): File? {
        val cleaned = path.trimStart('/').replace("\\", "/")
        val f = File(root, cleaned)
        return try {
            if (f.canonicalPath.startsWith(root.canonicalPath)) f else null
        } catch (_: Exception) { null }
    }

    /** 校验文件名/文件夹名，禁止路径穿越与非法字符 */
    private fun validName(name: String): Boolean =
        name.isNotBlank() && name !in setOf(".", "..") &&
            !name.contains("/") && !name.contains("\\") && !name.contains('\u0000')

    /** 网页端删除：移入 App 统一回收站（与原路径记录），可从 App 内恢复 */
    private fun moveToTrashWeb(f: File): Boolean = try {
        val trashDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/回收站")
        trashDir.mkdirs()
        var target = File(trashDir, f.name)
        var i = 1
        while (target.exists()) {
            val base = f.nameWithoutExtension
            target = File(trashDir, if (f.extension.isBlank()) "${f.name}_$i" else "${base}_$i.${f.extension}")
            i++
        }
        val moved = f.renameTo(target)
        if (moved) {
            try { File(trashDir, ".${target.name}.origin").writeText(f.absolutePath) } catch (_: Exception) {}
            notifyFileChanged()
        }
        moved
    } catch (_: Exception) { false }

    private fun readLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var b: Int
        while (input.read().also { b = it } != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return if (baos.size() == 0 && b == -1) null else baos.toString("UTF-8")
    }

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isBlank()) return emptyMap()
        val m = HashMap<String, String>()
        q.split("&").forEach { kv ->
            val i = kv.indexOf('=')
            if (i > 0) {
                try {
                    m[URLDecoder.decode(kv.substring(0, i), "UTF-8")] =
                        URLDecoder.decode(kv.substring(i + 1), "UTF-8")
                } catch (_: Exception) {}
            }
        }
        return m
    }

    private fun htmlHead(title: String) = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>$title</title><style>
body{font-family:-apple-system,Arial,sans-serif;margin:0;padding:16px;background:#f7f9fc;color:#1a2233}
h1{font-size:18px}a{color:#2563eb;text-decoration:none}li{padding:10px;border-bottom:1px solid #eef1f6;background:#fff;margin:2px 0;border-radius:8px}
.meta{color:#7a869a;font-size:12px}.up{background:#2563eb;color:#fff;padding:10px 16px;border:none;border-radius:8px}
input[type=file]{padding:8px}button{cursor:pointer}
.row{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.row .main{flex:1;min-width:180px}
.op{background:#fff;color:#2563eb;border:1px solid #cbd5e1;padding:5px 10px;border-radius:6px;font-size:12px}
.opd{background:#fff;color:#dc2626;border:1px solid #fecaca;padding:5px 10px;border-radius:6px;font-size:12px}
.nm{padding:8px;border:1px solid #cbd5e1;border-radius:8px;font-size:14px}
/* 搜索跑马灯：点搜索后立刻显示，服务端返回新页面后自动消失 */
#searchbar{display:none;height:5px;background:#dbeafe;border-radius:3px;overflow:hidden;margin:4px 0 12px}
#searchbar i{display:block;width:35%;height:100%;background:#2563eb;border-radius:3px;animation:slide 1.1s linear infinite}
@keyframes slide{0%{transform:translateX(-100%)}100%{transform:translateX(300%)}}
</style></head><body>"""

    private fun dirHtml(path: String): String {
        val sb = StringBuilder(htmlHead("文件管理助手"))
        sb.append("<h1>📁 文件管理助手 · /${esc(path.trimStart('/'))}</h1>")
        // 搜索框：整盘按文件名搜索
        sb.append("""
        <form action="/" method="get" onsubmit="document.getElementById('searchbar').style.display='block';document.getElementById('sbtn').disabled=true;document.getElementById('sbtn').textContent='搜索中…'" style="display:flex;gap:8px;margin-bottom:4px">
          <input name="q" placeholder="🔍 搜索全机文件名" style="flex:1;padding:10px;border:1px solid #cbd5e1;border-radius:8px;font-size:15px">
          <button type="submit" id="sbtn" class="up">搜索</button>
        </form>
        <div id="searchbar"><i></i></div>""".trimIndent())
        val f = safeFile(path)
        if (f == null || !f.isDirectory) {
            sb.append("<p>目录不存在</p>")
        } else {
            val parent = if (path == "/") "" else path.substringBeforeLast('/', "")
            val cur = enc(path.trimStart('/'))
            sb.append("<li><a href=\"/?p=${enc(parent)}\">⬆️ 返回上级</a></li>")
            // 新建文件夹
            sb.append("""
            <li class="row">
              <input class="nm" id="mkn" placeholder="📁 新建文件夹名" style="flex:1;min-width:160px">
              <button class="op" onclick="doMkdir()">＋ 新建文件夹</button>
            </li>""".trimIndent())
            val children: List<File> = try { f.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) } catch (_: Exception) { null } ?: emptyList()
            for (c in children) {
                val sub = if (path == "/") c.name else "${path.trimStart('/')}/${c.name}"
                val ps = js(enc(sub))
                val ns = js(esc(c.name))
                val iconMeta = if (c.isDirectory) {
                    val cnt = try { c.listFiles()?.size ?: 0 } catch (_: Exception) { 0 }
                    "📁 <a href=\"/?p=${enc(sub)}\">${esc(c.name)}</a> <span class=meta>$cnt 项</span>"
                } else {
                    "📄 <a href=\"/dl?p=${enc(sub)}\">${esc(c.name)}</a> <span class=meta>${FileItem.formatSize(c.length())}</span>"
                }
                sb.append("<li class=\"row\"><span class=\"main\">$iconMeta</span>" +
                    "<button class=\"op\" onclick=\"doRename('$ps','$ns')\">✏️</button>" +
                    "<button class=\"opd\" onclick=\"doDelete('$ps','$ns')\">🗑</button></li>")
            }
            // 操作脚本
            sb.append("""
            <script>
            var CUR='$cur';
            function reload(){setTimeout(function(){location.reload()},400);}
            function doMkdir(){
              var inp=document.getElementById('mkn'), n=(inp.value||'').trim();
              if(!n){alert('请输入文件夹名');return;}
              var x=new XMLHttpRequest(); x.open('POST','/mkdir?p='+CUR+'&name='+encodeURIComponent(n),true);
              x.onload=function(){ if(x.status==200){location.reload();} else {alert('新建失败 '+x.status+' '+x.responseText);} };
              x.send();
            }
            function doRename(p,name){
              var n=prompt('重命名「'+name+'」为：',name);
              if(n===null||!n.trim())return; n=n.trim();
              var x=new XMLHttpRequest(); x.open('POST','/rename?p='+p+'&name='+encodeURIComponent(n),true);
              x.onload=function(){ if(x.status==200){location.reload();} else {alert('重命名失败 '+x.status+' '+x.responseText);} };
              x.send();
            }
            function doDelete(p,name){
              if(!confirm('确定删除「'+name+'」吗？\n将移入回收站，可在 App 内恢复。'))return;
              var x=new XMLHttpRequest(); x.open('POST','/delete?p='+p,true);
              x.onload=function(){ if(x.status==200){location.reload();} else {alert('删除失败 '+x.status+' '+x.responseText);} };
              x.send();
            }
            </script>""".trimIndent())
            // 上传区
            sb.append("""
            <h1>⬆️ 上传文件到本目录</h1>
            <li>
              <input type="file" id="uf">
              <button class="up" onclick="doUpload()">上传</button>
              <div id="st" class="meta"></div>
            </li>
            <script>
            function doUpload(){
              var fi=document.getElementById('uf'); if(!fi.files||!fi.files[0]){alert('请先选择文件');return;}
              var file=fi.files[0];
              var st=document.getElementById('st'); st.textContent='上传中…';
              var xhr=new XMLHttpRequest();
              xhr.open('POST','/upload?p=${js(enc(path.trimStart('/')))}&name='+encodeURIComponent(file.name)+'&len='+file.size,true);
              xhr.onload=function(){ st.textContent = xhr.status==200 ? '✅ 上传完成' : '❌ 上传失败 '+xhr.status; if(xhr.status==200) setTimeout(function(){location.reload()},600); };
              xhr.onerror=function(){ st.textContent='❌ 网络错误'; };
              xhr.send(file);
            }
            </script>""".trimIndent())
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    /** 整盘文件名搜索：限 2万目录 / 200 结果 / 8秒超时，避免卡死；结果按修改时间倒序 */
    private fun searchHtml(kw: String): String {
        val sb = StringBuilder(htmlHead("搜索结果"))
        sb.append("<h1>🔍 搜索「${esc(kw)}」</h1>")
        sb.append("""<form action="/" method="get" onsubmit="document.getElementById('searchbar').style.display='block';document.getElementById('sbtn').disabled=true;document.getElementById('sbtn').textContent='搜索中…'" style="display:flex;gap:8px;margin-bottom:4px">
          <input name="q" value="${esc(kw)}" style="flex:1;padding:10px;border:1px solid #cbd5e1;border-radius:8px;font-size:15px">
          <button type="submit" id="sbtn" class="up">搜索</button></form>
        <div id="searchbar"><i></i></div>""".trimIndent())
        val hits = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.add(root)
        var visited = 0
        val deadline = System.currentTimeMillis() + 8000
        while (stack.isNotEmpty() && visited < 20000 && hits.size < 200 &&
               System.currentTimeMillis() < deadline) {
            val dir = stack.removeLast()
            visited++
            val children = try { dir.listFiles() } catch (_: Exception) { null } ?: continue
            for (f in children) {
                if (f.isDirectory) {
                    if (f.canRead() && !shouldSkip(f.absolutePath)) stack.add(f)
                } else if (f.name.contains(kw, true)) hits.add(f)
            }
        }
        if (hits.isEmpty()) {
            sb.append("<p>没找到匹配「${esc(kw)}」的文件（已扫 $visited 个目录）。</p>")
        } else {
            val truncated = if (visited >= 20000 || hits.size >= 200) "（已达上限，结果不全）" else ""
            sb.append("<p class=meta>找到 ${hits.size} 个 · 扫了 $visited 个目录 $truncated</p>")
            hits.sortByDescending { it.lastModified() }
            for (h in hits) {
                val rel = try { h.absolutePath.removePrefix(root.absolutePath) } catch (_: Exception) { h.name }
                val relTrim = rel.trimStart('/')
                val parent = relTrim.substringBeforeLast('/', "")
                sb.append("<li>📄 <a href=\"/dl?p=${enc(relTrim)}\">${esc(h.name)}</a> <span class=meta>${FileItem.formatSize(h.length())} · /${esc(parent)}</span></li>")
            }
        }
        sb.append("<p><a href=\"/\">⬅ 返回文件列表</a></p></body></html>")
        return sb.toString()
    }

    private fun shouldSkip(path: String): Boolean {
        val p = path.lowercase(Locale.ROOT)
        return p.contains("/android/data") || p.contains("/android/obb") ||
            p.contains("/android/sandbox") || p.contains("/data/")
    }

    private fun okHtml(msg: String) = "${htmlHead("文件管理助手")}<h1>$msg</h1><p><a href=\"/\">返回文件列表</a></p></body></html>"

    private fun sendHtml(out: OutputStream, html: String) {
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
    }

    private fun sendHead(out: OutputStream, status: String, extra: String = "") {
        out.write("HTTP/1.1 $status\r\n$extra\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
    }

    private fun sendFile(out: OutputStream, f: File) {
        val name = URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${f.length()}\r\nContent-Disposition: attachment; filename*=UTF-8''$name\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        try { FileInputStream(f).use { it.copyTo(out, 65536) } } catch (_: Exception) {}
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun js(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
}

// ==================== 我的网络：局域网扫描 / FTP / DLNA ====================

object NetTools {
    data class LanDevice(val ip: String, val ports: String, val name: String)
    data class FtpEntry(val name: String, val path: String, val isDir: Boolean, val size: Long)
    data class UpnpDevice(val name: String, val location: String, val type: String)

    /** 扫描局域网：并发探测同网段常见端口 */
    suspend fun scanLan(context: Context, onProgress: (Int) -> Unit = {}): List<LanDevice> = withContext(Dispatchers.IO) {
        // 用所有本机 IP 的网段（含热点 192.168.43.x），不再只靠 WiFi IP
        val segs = PcHttpServer.allIps(context).filter { it.contains(".") && !it.startsWith("未") }
            .map { it.substringBeforeLast('.') }.distinct()
        if (segs.isEmpty()) return@withContext emptyList()
        val commonPorts = intArrayOf(80, 21, 22, 445, 8080, 515, 631, 53, 1900)
        val out = java.util.Collections.synchronizedList(ArrayList<LanDevice>())
        val pool = Executors.newFixedThreadPool(48)
        val tasks = ArrayList<java.util.concurrent.Future<*>>()
        val hosts = ArrayList<String>()
        for (seg in segs) for (i in 1..254) hosts.add("$seg.$i")
        val total = hosts.size
        var done = 0
        val progressLock = Any()
        for (host in hosts) {
            tasks.add(pool.submit {
                val open = ArrayList<Int>()
                // 先探测 80/445/21（最可能有服务），省时间
                for (p in commonPorts) {
                    try {
                        Socket().use { s ->
                            s.connect(InetSocketAddress(host, p), 400)
                            open.add(p)
                        }
                    } catch (_: Exception) {}
                }
                if (open.isNotEmpty()) out.add(LanDevice(host, open.joinToString(","), guessName(open)))
                synchronized(progressLock) { done++; onProgress(done * 100 / total) }
            })
        }
        try { tasks.forEach { it.get() } } catch (_: Exception) {}
        pool.shutdownNow()
        out.distinctBy { it.ip }.sortedBy { it.ip }
    }

    private fun guessName(ports: List<Int>) = when {
        445 in ports -> "Windows/NAS 共享"
        21 in ports -> "FTP 服务"
        80 in ports && 8080 in ports -> "Web/路由器"
        80 in ports -> "Web 设备"
        631 in ports -> "打印机"
        22 in ports -> "SSH 设备"
        else -> "网络设备"
    }

    /** FTP 连接并列出目录 */
    suspend fun ftpList(host: String, port: Int, user: String, pass: String, remoteDir: String): String = withContext(Dispatchers.IO) {
        try {
            val ftp = org.apache.commons.net.ftp.FTPClient()
            ftp.setDefaultTimeout(8000)
            ftp.connect(host, port)
            val ok = if (user.isBlank()) ftp.login("anonymous", "anonymous@x.com") else ftp.login(user, pass)
            if (!ok) { ftp.disconnect(); return@withContext "登录失败" }
            ftp.enterLocalPassiveMode()
            ftp.setFileType(org.apache.commons.net.ftp.FTP.BINARY_FILE_TYPE)
            if (remoteDir.isNotBlank()) ftp.changeWorkingDirectory(remoteDir)
            val sb = StringBuilder("当前目录：${ftp.printWorkingDirectory()}\n\n")
            val files = ftp.listFiles()
            if (files.isNullOrEmpty()) sb.append("（空目录）")
            else files.sortedBy { it.name }.forEach { f ->
                sb.append("${if (f.isDirectory) "📁" else "📄"} ${f.name}  ${if (f.isDirectory) "" else FileItem.formatSize(f.size)}\n")
            }
            ftp.logout(); ftp.disconnect()
            sb.toString()
        } catch (e: Exception) { "连接失败：${e.message}" }
    }

    /** FTP 下载文件到公共 Download */
    suspend fun ftpDownload(host: String, port: Int, user: String, pass: String, remotePath: String): String = withContext(Dispatchers.IO) {
        try {
            val ftp = org.apache.commons.net.ftp.FTPClient()
            ftp.setDefaultTimeout(8000)
            ftp.connect(host, port)
            if (user.isBlank()) ftp.login("anonymous", "anonymous@x.com") else ftp.login(user, pass)
            ftp.enterLocalPassiveMode()
            ftp.setFileType(org.apache.commons.net.ftp.FTP.BINARY_FILE_TYPE)
            val name = remotePath.substringAfterLast('/').ifBlank { "ftp_download.bin" }
            val outDir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "文件助手/FTP下载")
            outDir.mkdirs()
            val local = java.io.File(outDir, name)
            FileOutputStream(local).use { os ->
                if (!ftp.retrieveFile(remotePath, os)) throw IOException("retrieveFile 返回 false")
            }
            ftp.logout(); ftp.disconnect()
            "已下载：${local.absolutePath}（${FileItem.formatSize(local.length())}）"
        } catch (e: Exception) { "下载失败：${e.message}" }
    }

    /** SSDP 发现 DLNA / 安卓电视 */
    suspend fun discoverUpnp(timeoutMs: Int = 2500): List<UpnpDevice> = withContext(Dispatchers.IO) {
        val out = ArrayList<UpnpDevice>()
        try {
            val ds = DatagramSocket(null)
            ds.reuseAddress = true
            ds.bind(InetSocketAddress(0))
            ds.soTimeout = timeoutMs
            val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n"
            val packet = DatagramPacket(msg.toByteArray(StandardCharsets.US_ASCII), msg.length, InetAddress.getByName("239.255.255.250"), 1900)
            ds.send(packet)
            val end = System.currentTimeMillis() + timeoutMs
            val seen = HashSet<String>()
            while (System.currentTimeMillis() < end) {
                try {
                    val buf = ByteArray(4096)
                    val resp = DatagramPacket(buf, buf.size)
                    ds.receive(resp)
                    val text = String(resp.data, 0, resp.length, StandardCharsets.UTF_8)
                    var loc = ""; var st = ""; var srv = ""
                    text.lineSequence().forEach { ln ->
                        when {
                            ln.startsWith("LOCATION:", true) -> loc = ln.substringAfter(':').trim()
                            ln.startsWith("ST:", true) -> st = ln.substringAfter(':').trim()
                            ln.startsWith("SERVER:", true) -> srv = ln.substringAfter(':').trim()
                        }
                    }
                    val key = loc.ifBlank { resp.address.hostAddress + st }
                    if (key.isNotBlank() && seen.add(key)) {
                        val type = when {
                            st.contains("MediaServer", true) -> "媒体服务器"
                            st.contains("MediaRenderer", true) || st.contains("Tv", true) -> "电视/投屏"
                            st.contains("ContentDirectory", true) -> "内容目录"
                            else -> srv.ifBlank { "UPnP 设备" }
                        }
                        out.add(UpnpDevice(srv.ifBlank { st }, loc, type))
                    }
                } catch (_: SocketTimeoutException) { break } catch (_: Exception) {}
            }
            ds.close()
        } catch (_: Exception) {}
        out
    }
}
