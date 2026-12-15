@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.laoyu.fileassistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ==================== 从PC访问 ====================

@Composable
fun PcAccessScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var running by remember { mutableStateOf(PcHttpServer.running) }
    var checkResult by remember { mutableStateOf("") }
    val ipEntries = remember { PcHttpServer.ipEntries(context) }
    fun copy(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("地址", text))
        Toast.makeText(context, "已复制：$text", Toast.LENGTH_SHORT).show()
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("从PC访问", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Card(shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                elevation = CardDefaults.cardElevation(2.dp),
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text(if (running) "● 服务运行中" else "○ 服务未启动",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        color = if (running) Color(0xFF16A34A) else Color(0xFFC62828))
                    if (!running) {
                        Spacer(Modifier.height(8.dp))
                        Text("服务默认是关闭的——必须先点下方「启动服务」，否则手机和电脑都打不开这些地址。",
                            fontSize = 13.sp, color = Color(0xFFC62828),
                            fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("电脑浏览器访问地址（有几个就试几个，能打开哪个用哪个；点一下即复制）：",
                        fontSize = 13.sp, color = GreySub)
                    Spacer(Modifier.height(6.dp))
                    if (ipEntries.isEmpty()) {
                        Text("当前没检测到任何网络地址，请连 WiFi 或开热点后回到本页。",
                            fontSize = 13.sp, color = Color(0xFFC62828))
                    } else {
                        // 仅 UI 层排序：10.x 地址放最前（用户实测可用），其余保持原顺序。
                        // 不改 NetCore.ipEntries 的判定逻辑，只重排展示。
                        val shown = ipEntries.sortedByDescending { it.ip.startsWith("10.") }
                        shown.forEachIndexed { idx, entry ->
                            val url = "http://${entry.ip}:${PcHttpServer.port}"
                            val primary = idx == 0   // 第一条标"优先试"
                            Row(Modifier.fillMaxWidth().clickable { copy(url) }
                                .background(if (primary) Color(0xFFE8F7EF) else Color(0xFFF0F6FF),
                                    RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(url, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                        color = if (primary) Color(0xFF0F6E56) else BlueMain)
                                    Text("${if (primary) "✅ 优先试 · " else "可试 · "}来源：${entry.label}${if (!running) " · 启动服务后可用" else ""}",
                                        fontSize = 11.sp,
                                        color = if (primary) Color(0xFF0F6E56) else GreySub)
                                }
                                Icon(Icons.Filled.ContentCopy, "复制",
                                    tint = if (primary) Color(0xFF0F6E56) else BlueMain)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    Text("上面每个地址都可以试——手机有多个网卡（WiFi、热点、VPN 等），哪个能在电脑浏览器打开就用哪个。若都打不开：查服务是否已启动、电脑防火墙是否放行 ${PcHttpServer.port}、路由器是否开了「AP隔离」。",
                        fontSize = 12.sp, color = GreySub)
                    Spacer(Modifier.height(18.dp))
                    Button(onClick = {
                        val r = if (running) { PcHttpServer.stop(); "服务已停止" } else PcHttpServer.start()
                        running = PcHttpServer.running
                        Toast.makeText(context, r, Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (running) Color(0xFFE05252) else BlueMain)) {
                        Text(if (running) "停止服务" else "启动服务（端口 ${PcHttpServer.port}）", fontSize = 15.sp)
                    }
                    if (checkResult.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(checkResult, fontSize = 12.sp,
                            color = if (checkResult.startsWith("自检通过")) Color(0xFF16A34A) else Color(0xFFC62828))
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        checkResult = kotlinx.coroutines.runBlocking {
                            withContext(kotlinx.coroutines.Dispatchers.IO) { PcHttpServer.selfCheck() }
                        }
                    }, modifier = Modifier.fillMaxWidth().height(44.dp)) {
                        Text("自检服务是否可用", fontSize = 14.sp)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("使用步骤", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = InkDark)
            Spacer(Modifier.height(8.dp))
            listOf(
                "1. 手机和电脑连接同一个 WiFi",
                "2. 点上方「启动服务」",
                "3. 点上方地址复制（已含 http:// 前缀），粘贴到电脑浏览器打开",
                "4. 在网页里点文件夹浏览、点文件下载、或上传文件到手机",
                "5. 用完点「停止服务」关闭，安全可控"
            ).forEach {
                Text(it, fontSize = 13.sp, color = InkDark, modifier = Modifier.padding(vertical = 5.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text("安全说明：服务只在手机本地运行，不经过任何外部服务器；默认关闭，只有你手动启动后才可访问，用完可随时停止。",
                fontSize = 12.sp, color = GreySub)
            Spacer(Modifier.height(8.dp))
            Text("访问范围：可浏览全部内部存储（与 USB 传输一致）。Android 11+ 系统限制第三方 App 访问 Android/data、Android/obb 等应用私有目录，这些目录 USB 调试可见但本机 HTTP 无法列出——系统限制，非 App 缺陷。",
                fontSize = 12.sp, color = GreySub)
        }
    }
}

// ==================== 我的网络 ====================

@Composable
fun MyNetworkScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sub by remember { mutableStateOf(0) } // 0=局域网 1=FTP 2=安卓电视

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("我的网络", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark)
        }
        TabRow(selectedTabIndex = sub, containerColor = Color.White, contentColor = BlueMain) {
            listOf("局域网", "FTP", "安卓电视").forEachIndexed { i, t ->
                Tab(selected = sub == i, onClick = { sub = i }, text = { Text(t) })
            }
        }
        when (sub) {
            0 -> LanScanPane(context, scope)
            1 -> FtpPane(context, scope)
            2 -> UpnpPane(scope)
        }
    }
}

@Composable
private fun LanScanPane(context: Context, scope: kotlinx.coroutines.CoroutineScope) {
    var devices by remember { mutableStateOf<List<NetTools.LanDevice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = BlueMain, modifier = Modifier.padding(16.dp, 8.dp))
        Button(onClick = {
            scanning = true; progress = 0; devices = emptyList(); msg = ""
            scope.launch {
                val r = NetTools.scanLan(context) { p -> progress = p }
                devices = r; scanning = false
                msg = if (r.isEmpty()) "未发现设备（需连接 WiFi）" else "发现 ${r.size} 台设备"
            }
        }, modifier = Modifier.fillMaxWidth().padding(16.dp).height(46.dp)) {
            Text(if (scanning) "扫描中… $progress/254" else "扫描局域网设备")
        }
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(devices, key = { it.ip }) { d ->
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)
                    .clickable {
                        if (d.ports.contains("80")) {
                            try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${d.ip}"))) }
                            catch (_: Exception) { Toast.makeText(context, "无法打开", Toast.LENGTH_SHORT).show() }
                        } else Toast.makeText(context, "设备 ${d.ip} 开放端口：${d.ports}", Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("🖥", fontSize = 24.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.ip, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = InkDark)
                            Text("${d.name} · 端口 ${d.ports}", fontSize = 12.sp, color = GreySub)
                        }
                        Icon(Icons.Filled.ChevronRight, null, tint = GreySub)
                    }
                }
            }
            if (!scanning && devices.isEmpty()) item { EmptyHint("点上方按钮扫描同一 WiFi 下的设备") }
        }
    }
}

@Composable
private fun FtpPane(context: Context, scope: kotlinx.coroutines.CoroutineScope) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("21") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var remoteDir by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        OutlinedTextField(host, { host = it }, label = { Text("FTP 地址") },
            placeholder = { Text("192.168.1.10") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(port, { port = it }, label = { Text("端口") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(user, { user = it }, label = { Text("用户名（留空=匿名）") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(pass, { pass = it }, label = { Text("密码") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(remoteDir, { remoteDir = it }, label = { Text("远程目录（可选）") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        Button(onClick = {
            if (host.isBlank()) { Toast.makeText(context, "请输入 FTP 地址", Toast.LENGTH_SHORT).show(); return@Button }
            busy = true; result = "连接中…"
            scope.launch {
                result = NetTools.ftpList(host.trim(), port.toIntOrNull() ?: 21, user.trim(), pass, remoteDir.trim())
                busy = false
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(46.dp)) { Text("列出文件") }
        Spacer(Modifier.height(12.dp))
        Text("文件列表：", fontSize = 13.sp, color = GreySub)
        Text(result, fontSize = 13.sp, color = InkDark,
            modifier = Modifier.fillMaxWidth().background(Color.White).padding(14.dp))
        Spacer(Modifier.height(10.dp))
        var dlPath by remember { mutableStateOf("") }
        OutlinedTextField(dlPath, { dlPath = it }, label = { Text("下载：输入远程文件完整路径") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            if (dlPath.isBlank()) { Toast.makeText(context, "请输入远程文件路径", Toast.LENGTH_SHORT).show(); return@Button }
            busy = true
            scope.launch {
                val r = NetTools.ftpDownload(host.trim(), port.toIntOrNull() ?: 21, user.trim(), pass, dlPath.trim())
                Toast.makeText(context, r, Toast.LENGTH_LONG).show(); busy = false
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("下载到手机") }
    }
}

@Composable
private fun UpnpPane(scope: kotlinx.coroutines.CoroutineScope) {
    var devices by remember { mutableStateOf<List<NetTools.UpnpDevice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Button(onClick = {
            scanning = true; devices = emptyList()
            scope.launch { devices = NetTools.discoverUpnp(); scanning = false }
        }, modifier = Modifier.fillMaxWidth().padding(16.dp).height(46.dp)) {
            Text(if (scanning) "搜索中…" else "搜索安卓电视 / DLNA 设备")
        }
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(devices) { d ->
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("📺 ${d.type}", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = InkDark)
                        Text(d.name, fontSize = 12.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(d.location, fontSize = 11.sp, color = GreySub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (!scanning && devices.isEmpty()) item { EmptyHint("点上方按钮搜索同一 WiFi 下的投屏设备") }
        }
    }
}

// ==================== 网盘实用版 ====================

private data class CloudApp(val label: String, val pkg: String, val emoji: String)

@Composable
fun CloudDriveScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<List<CloudApp>>(emptyList()) }
    var msg by remember { mutableStateOf("") }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    val name = "云盘导入_" + System.currentTimeMillis() + guessExt(context, uri)
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/网盘导入")
                    dir.mkdirs()
                    val dest = File(dir, name)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        java.io.FileOutputStream(dest).use { out -> input.copyTo(out) }
                    } ?: return@withContext "无法读取该文件"
                    "已导入：${dest.absolutePath}（${FileItem.formatSize(dest.length())}）"
                } catch (e: Exception) { "导入失败：${e.message}" }
            }
            msg = r
            Toast.makeText(context, r, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(Unit) {
        installed = withContext(Dispatchers.IO) {
            val candidates = listOf(
                CloudApp("百度网盘", "com.baidu.netdisk", "☁"),
                CloudApp("阿里云盘", "com.alicloud.databox", "☁"),
                CloudApp("夸克网盘", "com.quarkcloud.quark", "☁"),
                CloudApp("腾讯微云", "com.tencent.weiyun", "☁"),
                CloudApp("115 网盘", "com.115.news", "☁"),
                CloudApp("天翼云盘", "com.chinatelecom.bestpayclient", "☁")
            )
            candidates.filter { app ->
                try { context.packageManager.getPackageInfo(app.pkg, 0); true } catch (_: Exception) { false }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F9FC))) {
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "返回", tint = BlueMain) }
            Text("网盘", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = BlueMain,
                modifier = Modifier.padding(bottom = 10.dp))
            Text("从网盘导入文件", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = InkDark)
            Spacer(Modifier.height(8.dp))
            Text("打开系统文件选择器，在「浏览」里切换到已安装的网盘，选择文件即导入到 Download/文件助手/网盘导入/。",
                fontSize = 13.sp, color = GreySub)
            Spacer(Modifier.height(14.dp))
            Button(onClick = { pickLauncher.launch("*/*") }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text("📂 选择网盘文件导入")
            }
            Spacer(Modifier.height(24.dp))
            Text("已安装的网盘 App", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = InkDark)
            Spacer(Modifier.height(8.dp))
            if (installed.isEmpty()) {
                Text("未检测到常见网盘 App。你也可以使用系统选择器（上方按钮）从任意云盘取文件。",
                    fontSize = 13.sp, color = GreySub)
            } else {
                installed.forEach { app ->
                    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp).clickable {
                        try {
                            val i = context.packageManager.getLaunchIntentForPackage(app.pkg)
                            if (i != null) context.startActivity(i)
                            else Toast.makeText(context, "无法打开 ${app.label}", Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {}
                    }, shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(app.emoji, fontSize = 24.sp)
                            Spacer(Modifier.width(12.dp))
                            Text(app.label, fontSize = 15.sp, color = InkDark, modifier = Modifier.weight(1f))
                            Icon(Icons.Filled.Launch, null, tint = BlueMain)
                        }
                    }
                }
            }
        }
    }
}

private fun guessExt(context: Context, uri: Uri): String {
    val name = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (_: Exception) { null }
    return if (name != null && name.contains(".")) name.substring(name.lastIndexOf('.')) else ""
}
