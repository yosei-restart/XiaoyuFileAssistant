package com.laoyu.fileassistant

import android.content.Context
import android.content.ContentResolver
import android.provider.MediaStore
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// ---------- 模型 ----------

enum class FileKind(val label: String, val emoji: String) {
    IMAGE("图片", "🖼"), VIDEO("视频", "🎬"), AUDIO("音频", "🎵"),
    DOCUMENT("文档", "📄"), ARCHIVE("压缩包", "📦"), APK("安装包", "📱"),
    OTHER("其他", "📎");

    companion object {
        private val MAP = mapOf(
            "jpg" to IMAGE, "jpeg" to IMAGE, "png" to IMAGE, "gif" to IMAGE,
            "webp" to IMAGE, "bmp" to IMAGE, "heic" to IMAGE, "heif" to IMAGE,
            "svg" to IMAGE, "ico" to IMAGE, "tif" to IMAGE, "tiff" to IMAGE,
            "mp4" to VIDEO, "mkv" to VIDEO, "avi" to VIDEO, "mov" to VIDEO,
            "flv" to VIDEO, "wmv" to VIDEO, "webm" to VIDEO, "m4v" to VIDEO, "3gp" to VIDEO,
            "mp3" to AUDIO, "wav" to AUDIO, "flac" to AUDIO, "aac" to AUDIO,
            "ogg" to AUDIO, "m4a" to AUDIO, "opus" to AUDIO, "amr" to AUDIO,
            "wma" to AUDIO, "aiff" to AUDIO,
            "pdf" to DOCUMENT, "doc" to DOCUMENT, "docx" to DOCUMENT,
            "xls" to DOCUMENT, "xlsx" to DOCUMENT, "ppt" to DOCUMENT,
            "pptx" to DOCUMENT, "txt" to DOCUMENT, "log" to DOCUMENT,
            "csv" to DOCUMENT, "epub" to DOCUMENT, "rtf" to DOCUMENT,
            "md" to DOCUMENT, "json" to DOCUMENT, "xml" to DOCUMENT, "tsv" to DOCUMENT,
            "zip" to ARCHIVE, "rar" to ARCHIVE, "7z" to ARCHIVE,
            "tar" to ARCHIVE, "gz" to ARCHIVE, "bz2" to ARCHIVE, "tgz" to ARCHIVE, "tbz2" to ARCHIVE,
            "apk" to APK, "xapk" to APK, "apks" to APK
        )
        fun of(name: String): FileKind {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return MAP[ext] ?: OTHER
        }
    }
}

data class FileItem(
    val path: String,
    val name: String,
    val size: Long,
    val modified: Long,
    val kind: FileKind,
    val source: String   // 推断来源：微信/QQ/下载/其他
) {
    val displaySize: String get() = formatSize(size)
    val displayTime: String get() = fmt.format(Date(modified))

    companion object {
        private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        fun formatSize(b: Long): String = when {
            b >= 1024L * 1024 * 1024 -> String.format(Locale.getDefault(), "%.2f GB", b / 1073741824.0)
            b >= 1024L * 1024 -> String.format(Locale.getDefault(), "%.2f MB", b / 1048576.0)
            b >= 1024 -> String.format(Locale.getDefault(), "%.1f KB", b / 1024.0)
            else -> "$b B"
        }
        fun from(f: File): FileItem = FileItem(
            path = f.absolutePath, name = f.name, size = f.length(),
            modified = f.lastModified(), kind = FileKind.of(f.name),
            source = inferSource(f.absolutePath)
        )
        fun inferSource(path: String): String = when {
            path.contains("com.tencent.mm", true) -> "微信"
            path.contains("com.tencent.mobileqq", true) -> "QQ"
            path.contains("/WeiXin/", true) -> "微信"          // 微信公共目录副本
            path.contains("/Android/data/", true) -> "应用私有"
            path.contains("/Download/", true) -> "下载"
            path.contains("DCIM", true) -> "相机"
            else -> "本机"
        }
    }
}

data class AppItem(
    val packageName: String,
    val label: String,
    val version: String,
    val apkPath: String,
    val apkSize: Long,
    val sdk: Int,
    val system: Boolean
) {
    val displaySize: String get() = FileItem.formatSize(apkSize)
}

sealed class OpResult {
    data class Success(val message: String, val output: File? = null) : OpResult()
    data class Failure(val message: String) : OpResult()
}

// ---------- 扫描 ----------

object FileRepo {

    // 只跳过应用私有缓存 + 自身目录；用「路径段精确匹配」，不再用 contains 子串
    // （旧逻辑 contains("files"/"cache") 会误杀 Download/weixin/files 等正常用户目录 → 用户文件扫不到）
    private val SKIP_SEGMENTS = setOf("cache", ".cache", "code_cache", "databases", "shared_prefs")

    private fun shouldSkip(path: String): Boolean {
        val p = path.replace('\\', '/')
        // 自身私有目录 + 回收站必跳
        if (p.contains("Android/data/com.laoyu.fileassistant", true)) return true
        if (p.contains("/文件助手/回收站", true)) return true
        // 缓存段只在「应用私有目录」内跳过；公共目录（Download/Documents/weixin 等）一律不跳
        if (p.contains("/Android/data/", true)) {
            val segs = p.split('/')
            if (segs.any { SKIP_SEGMENTS.contains(it.lowercase()) }) return true
        }
        return false
    }

    /** 单棵子树 DFS（供并行分片调用，无共享可变状态） */
    private fun scanTree(start: File, maxVisited: Int = 60000): List<FileItem> {
        val out = ArrayList<FileItem>()
        val stack = ArrayDeque<File>()
        stack.add(start)
        var visited = 0
        while (stack.isNotEmpty() && visited < maxVisited) {
            val dir = stack.removeLast()
            visited++
            val children = try { dir.listFiles() } catch (_: Exception) { null } ?: continue
            if (shouldSkip(dir.absolutePath)) continue
            for (f in children) {
                if (f.isDirectory) {
                    // 跳过符号链接与深层系统目录，防止死循环
                    if (f.canRead()) stack.add(f)
                } else if (f.isFile && f.length() > 0) {
                    out.add(FileItem.from(f))
                }
            }
        }
        return out
    }

    /** 递归扫描全部文件（顶层目录分片并行遍历，IO 等待重叠），按修改时间倒序。limit 防止 OOM。 */
    suspend fun scan(context: Context, limit: Int = 50000): List<FileItem> = withContext(Dispatchers.IO) {
        Parallel.refresh(context)   // 执行任务时按当前空闲内存动态提速
        val root = Environment.getExternalStorageDirectory()
        val top = try { root.listFiles() } catch (_: Exception) { null } ?: return@withContext emptyList()
        val topDirs = top.filter { it.isDirectory && it.canRead() }
        // 顶层目录各自独立 DFS，多协程并行；根目录直属文件单独收集
        val rootFiles = top.filter { it.isFile && it.length() > 0 }.map { FileItem.from(it) }
        val parts = Parallel.map(topDirs) { dir -> scanTree(dir) }
        val out = ArrayList<FileItem>(Parallel.preallocCap(rootFiles.size + parts.sumOf { it.size }))
        out.addAll(rootFiles)
        parts.forEach { out.addAll(it) }
        val sorted = Parallel.sortedDescendingBy(out) { it.modified }
        if (sorted.size > limit) sorted.take(limit) else sorted
    }

    /**
     * 流式搜索：边遍历文件系统边把匹配文件按批回调，模拟电脑搜索「逐一追加」。
     * onBatch(本批匹配, 已扫描目录数) 每积累一批或每扫完若干目录回调一次；扫完回调 done=true。
     * 支持协程取消：关键词变化时上层取消旧 Job，循环内 isActive 检查会中止。
     */
    suspend fun searchFilesStream(
        context: Context,
        keyword: String,
        onBatch: (List<FileItem>, Int) -> Unit,
        onDone: (Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isEmpty()) { onDone(0); return@withContext }
        val root = Environment.getExternalStorageDirectory()
        val stack = ArrayDeque<File>()
        stack.add(root)
        var visited = 0
        var batch = ArrayList<FileItem>()
        var sinceEmit = 0
        while (stack.isNotEmpty() && visited < 60000) {
            if (!isActive) return@withContext   // 被取消：静默退出，不回调完成
            val dir = stack.removeLast()
            visited++
            val children = try { dir.listFiles() } catch (_: Exception) { null } ?: continue
            if (shouldSkip(dir.absolutePath)) continue
            for (f in children) {
                if (f.isDirectory) {
                    if (f.canRead()) stack.add(f)
                } else if (f.isFile && f.length() > 0 && f.name.contains(q, true)) {
                    batch.add(FileItem.from(f))
                    sinceEmit++
                }
            }
            // 每积累 15 个匹配 或 每扫 400 个目录，推一批，让结果逐条追加可见
            if (batch.isNotEmpty() && (sinceEmit >= 15 || visited % 400 == 0)) {
                onBatch(batch.toList(), visited)
                batch = ArrayList<FileItem>()
                sinceEmit = 0
            }
        }
        if (!isActive) return@withContext
        if (batch.isNotEmpty()) onBatch(batch.toList(), visited)
        onDone(visited)
    }

    /**
     * 快速扫描：走 MediaStore 系统数据库（对标 App 毫秒级的关键），不暴力遍历文件系统。
     * MediaStore 由系统维护索引，查几千文件仅几十毫秒；暴力 File.listFiles 在 FUSE 上是秒级。
     * 若查询为空（索引未建立）返回 null，调用方 fallback 到 scan()。
     */
    suspend fun scanFast(context: Context, limit: Int = 50000): List<FileItem>? = withContext(Dispatchers.IO) {
        try {
            val uri = MediaStore.Files.getContentUri("external")
            val proj = arrayOf(
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DISPLAY_NAME
            )
            // 关键坑：MediaStore.query 的 sortBy 不接受 SQL 的 LIMIT（抛 IllegalArgumentException: Invalid token LIMIT），
            // 一旦抛异常就 fallback 到暴力遍历全盘 → 秒级卡顿（v3.2~v3.3「所有界面慢」的真正根因）。
            // 正解：用官方 Bundle QueryArg.LIMIT 限制行数；兼容失败再退普通 query（不带 LIMIT，读游标时截断）。
            val sort = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            val args = Bundle().apply {
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED))
                putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, -1)  // -1=降序(DESC)
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.SIZE} > 0")
            }
            var cursor = try { context.contentResolver.query(uri, proj, args, null) } catch (_: Exception) { null }
            if (cursor == null) {
                // 部分 ROM 不支持 Bundle QueryArg，退回旧式 query（sort 不带 LIMIT）
                try { cursor = context.contentResolver.query(uri, proj, "${MediaStore.MediaColumns.SIZE} > 0", null, sort) }
                catch (_: Exception) { return@withContext null }
            }
            val out = ArrayList<FileItem>()
            cursor?.use { c ->
                val iPath = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val iDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (iPath < 0) return@withContext null  // 无 DATA 列，fallback
                while (c.moveToNext() && out.size < limit) {
                    val path = c.getString(iPath) ?: continue
                    if (shouldSkip(path)) continue
                    val name = if (iName >= 0) c.getString(iName) ?: path.substringAfterLast('/') else path.substringAfterLast('/')
                    out.add(FileItem(
                        path = path, name = name,
                        size = if (iSize >= 0) c.getLong(iSize) else 0L,
                        modified = if (iDate >= 0) c.getLong(iDate) * 1000L else 0L,
                        kind = FileKind.of(name),
                        source = FileItem.inferSource(path)
                    ))
                }
            }
            if (out.isEmpty()) null else out
        } catch (_: Exception) { null }
    }

    /** 目录列表（从所有文件中聚合），返回路径+数量+大小 */
    fun groupByDir(items: List<FileItem>): List<DirItem> =
        items.groupBy { it.path.substringBeforeLast('/') }
            .map { (p, list) -> DirItem(p, p.substringAfterLast('/'), list.size, list.sumOf { it.size }) }
            .sortedByDescending { it.size }

    data class DirItem(val path: String, val name: String, val count: Int, val size: Long) {
        val displaySize: String get() = FileItem.formatSize(size)
    }
}

// ---------- 压缩 / 解压 ----------

object ArchiveHelper {

    /** ZIP 压缩一个文件/文件夹到 outFile。文件夹递归；空文件夹也写入条目。 */
    suspend fun zip(source: File, outFile: File, onProgress: ((Float) -> Unit)? = null): OpResult = withContext(Dispatchers.IO) {
        try {
            if (!source.exists()) return@withContext OpResult.Failure("源文件不存在")
            if (outFile.parentFile?.exists() != true) outFile.parentFile?.mkdirs()
            val allFiles = if (source.isDirectory) source.walkTopDown().filter { it.isFile }.toList() else listOf(source)
            val totalBytes = allFiles.sumOf { it.length() }.coerceAtLeast(1)
            var doneBytes = 0L
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { zos ->
                if (source.isDirectory) {
                    val base = source.absolutePath
                    source.walkTopDown().forEach { f ->
                        val entryName = f.absolutePath.removePrefix(base).trimStart('/') + if (f.isDirectory) "/" else ""
                        if (entryName.isNotBlank() && entryName != "/") {
                            zos.putNextEntry(ZipEntry(entryName))
                            if (f.isFile) f.inputStream().use { it.copyTo(zos, 65536) }
                            zos.closeEntry()
                            if (f.isFile) { doneBytes += f.length(); onProgress?.invoke((doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)) }
                        }
                    }
                } else {
                    zos.putNextEntry(ZipEntry(source.name))
                    source.inputStream().use { it.copyTo(zos, 65536) }
                    zos.closeEntry()
                    onProgress?.invoke(1f)
                }
            }
            OpResult.Success("压缩完成：${outFile.name}", outFile)
        } catch (e: Exception) {
            OpResult.Failure("压缩失败：${e.message}")
        }
    }

    /** 把多个文件/文件夹打进同一个 ZIP。自动处理重名（加 _2/_3）。 */
    suspend fun zipMany(sources: List<File>, outFile: File, onProgress: ((Float) -> Unit)? = null): OpResult = withContext(Dispatchers.IO) {
        try {
            if (sources.isEmpty()) return@withContext OpResult.Failure("没有选择文件")
            if (outFile.parentFile?.exists() != true) outFile.parentFile?.mkdirs()
            val used = HashSet<String>()
            fun unique(name: String): String {
                var n = name
                var i = 2
                while (!used.add(n)) {
                    val dot = name.lastIndexOf('.')
                    n = if (dot > 0) "${name.substring(0, dot)}_$i${name.substring(dot)}" else "${name}_$i"
                    i++
                }
                return n
            }
            var count = 0
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { zos ->
                sources.forEach { src ->
                    if (!src.exists()) return@forEach
                    if (src.isDirectory) {
                        val base = src.absolutePath
                        val prefix = unique(src.name)
                        src.walkTopDown().forEach { f ->
                            val rel = f.absolutePath.removePrefix(base).trimStart('/')
                            val entryName = if (rel.isEmpty()) "$prefix/" else "$prefix/$rel" + if (f.isDirectory) "/" else ""
                            zos.putNextEntry(ZipEntry(entryName))
                            if (f.isFile) f.inputStream().use { it.copyTo(zos, 65536) }
                            zos.closeEntry()
                        }
                    } else {
                        zos.putNextEntry(ZipEntry(unique(src.name)))
                        src.inputStream().use { it.copyTo(zos, 65536) }
                        zos.closeEntry()
                    }
                    count++
                    onProgress?.invoke((count.toFloat() / sources.size).coerceIn(0f, 1f))
                }
            }
            OpResult.Success("压缩完成：$count 个文件 → ${outFile.name}", outFile)
        } catch (e: Exception) {
            OpResult.Failure("压缩失败：${e.message}")
        }
    }

    /** 解压 ZIP / RAR / 7Z / TAR / GZ / BZ2 / TGZ 到 outDir。格式按扩展名分派。 */
    suspend fun extract(archive: File, outDir: File, onProgress: ((Float) -> Unit)? = null): OpResult = withContext(Dispatchers.IO) {
        try {
            if (!archive.exists()) return@withContext OpResult.Failure("压缩包不存在")
            outDir.mkdirs()
            onProgress?.invoke(0.05f)
            val lower = archive.name.lowercase(Locale.ROOT)
            when {
                lower.endsWith(".zip") -> unzip(archive, outDir, onProgress)
                lower.endsWith(".rar") -> { unrar(archive, outDir); onProgress?.invoke(0.9f) }
                lower.endsWith(".7z") -> { un7z(archive, outDir); onProgress?.invoke(0.9f) }
                lower.endsWith(".tar") -> { untar(archive.inputStream(), outDir); onProgress?.invoke(0.9f) }
                lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ->
                    { untar(org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(archive.inputStream()), outDir); onProgress?.invoke(0.9f) }
                lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") ->
                    { untar(org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(archive.inputStream()), outDir); onProgress?.invoke(0.9f) }
                lower.endsWith(".gz") -> { uncompressed(org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(archive.inputStream()), outDir, archive.name.removeSuffix(".gz")); onProgress?.invoke(0.9f) }
                lower.endsWith(".bz2") -> { uncompressed(org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(archive.inputStream()), outDir, archive.name.removeSuffix(".bz2")); onProgress?.invoke(0.9f) }
                else -> return@withContext OpResult.Failure("不支持的格式：${archive.extension}")
            }
            onProgress?.invoke(1f)
            OpResult.Success("解压完成 → ${outDir.name}", outDir)
        } catch (e: Exception) {
            OpResult.Failure("解压失败：${e.message}")
        }
    }

    private fun safeChild(dir: File, name: String): File {
        val clean = name.replace('\\', '/').trimStart('/').removePrefix("../")
        val f = File(dir, clean)
        val canonical = f.canonicalPath
        require(canonical == dir.canonicalPath || canonical.startsWith(dir.canonicalPath + File.separator)) {
            "压缩包含不安全路径：$name"
        }
        return f
    }

    private fun unzip(archive: File, outDir: File, onProgress: ((Float) -> Unit)? = null) {
        val total = try { java.util.zip.ZipFile(archive).use { it.size() } } catch (_: Exception) { 0 }
        var done = 0
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zis ->
            var e: ZipEntry?
            while (zis.nextEntry.also { e = it } != null) {
                val entry = e ?: break
                val target = safeChild(outDir, entry.name)
                if (entry.isDirectory) target.mkdirs()
                else {
                    target.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(target)).use { zis.copyTo(it, 65536) }
                }
                zis.closeEntry()
                done++
                if (total > 0) onProgress?.invoke((0.05f + 0.9f * done / total).coerceIn(0f, 1f))
            }
        }
    }

    private fun unrar(archive: File, outDir: File) {
        com.github.junrar.Archive(archive).use { a ->
            for (h in a.fileHeaders) {
                val target = safeChild(outDir, h.fileName)
                if (h.isDirectory) target.mkdirs()
                else {
                    target.parentFile?.mkdirs()
                    a.getInputStream(h).use { src -> BufferedOutputStream(FileOutputStream(target)).use { src.copyTo(it, 65536) } }
                }
            }
        }
    }

    private fun un7z(archive: File, outDir: File) {
        org.apache.commons.compress.archivers.sevenz.SevenZFile(archive).use { z ->
            while (true) {
                val entry = z.nextEntry ?: break
                val target = safeChild(outDir, entry.name)
                if (entry.isDirectory) target.mkdirs()
                else {
                    target.parentFile?.mkdirs()
                    z.getInputStream(entry).use { src ->
                        BufferedOutputStream(FileOutputStream(target)).use { src.copyTo(it, 65536) }
                    }
                }
            }
        }
    }

    private fun untar(input: java.io.InputStream, outDir: File) {
        input.use { raw ->
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(raw).use { tis ->
                while (true) {
                    val entry = tis.nextEntry ?: break
                    val target = safeChild(outDir, entry.name)
                    if (entry.isDirectory) target.mkdirs()
                    else {
                        target.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(target)).use { tis.copyTo(it, 65536) }
                    }
                }
            }
        }
    }

    private fun uncompressed(input: java.io.InputStream, outDir: File, name: String) {
        input.use { src ->
            val target = safeChild(outDir, name)
            target.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(target)).use { src.copyTo(it, 65536) }
        }
    }
}

// ---------- APK 提取 ----------

object ApkHelper {

    suspend fun listInstalled(context: Context): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val result = ArrayList<AppItem>()
        // 不取 GET_META_DATA：加载全部元数据极慢，这里只需 label/version/sourceDir
        val flags = 0
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }
        for (p: PackageInfo in list) {
            val app = p.applicationInfo ?: continue
            val path = app.sourceDir ?: continue
            val apk = File(path)
            if (!apk.exists()) continue
            val sdk = app.targetSdkVersion
            result.add(
                AppItem(
                    packageName = p.packageName,
                    label = app.loadLabel(pm).toString(),
                    version = p.versionName ?: "-",
                    apkPath = path,
                    apkSize = apk.length(),
                    sdk = sdk,
                    system = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            )
        }
        result.sortWith(compareBy({ it.system }, { it.label.lowercase(Locale.ROOT) }))
        result
    }

    /** 提取 base.apk 到目标目录（不重新打包、不重签名） */
    suspend fun export(app: AppItem, outDir: File): OpResult = withContext(Dispatchers.IO) {
        try {
            outDir.mkdirs()
            val safeName = app.label.replace(Regex("[/\\\\:*?\"<>|]"), "_").take(60)
            val out = File(outDir, "${safeName}_${app.version}.apk")
            File(app.apkPath).inputStream().use { src -> FileOutputStream(out).use { src.copyTo(it, 65536) } }
            OpResult.Success("已导出：${out.name}", out)
        } catch (e: Exception) {
            OpResult.Failure("导出失败：${e.message}")
        }
    }
}

// ---------- 扩展：文件夹浏览 / 存储概览 / APK 文件扫描 / 回收站 ----------

data class DirNode(
    val path: String,
    val name: String,
    val childDirs: Int,
    val childFiles: Int,
    val size: Long,
    val modified: Long,
    val hasMedia: Boolean
) {
    val displaySize: String get() = FileItem.formatSize(size)
    val displayTime: String get() = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(modified))
}

data class StorageInfo(val total: Long, val free: Long, val used: Long) {
    val usedPercent: Int get() = if (total == 0L) 0 else ((used.toFloat() / total) * 100).toInt()
    val usedText: String get() = FileItem.formatSize(used)
    val totalText: String get() = FileItem.formatSize(total)
}

object ExtraRepo {

    /** 列出某目录下的子文件夹（含大小/数量），最简统计：只统计直接子项文件大小 */
    suspend fun listDirs(dir: File): List<DirNode> = withContext(Dispatchers.IO) {
        val children = try { dir.listFiles() } catch (_: Exception) { null } ?: return@withContext emptyList()
        val out = ArrayList<DirNode>()
        for (f in children) {
            if (!f.isDirectory || !f.canRead()) continue
            val subs = try { f.listFiles() } catch (_: Exception) { null } ?: emptyArray()
            val files = subs.count { it.isFile }
            var size = 0L
            var newest = 0L
            var media = false
            for (s in subs) {
                if (s.isFile) {
                    size += try { s.length() } catch (_: Exception) { 0L }
                    val m = try { s.lastModified() } catch (_: Exception) { 0L }
                    if (m > newest) newest = m
                    if (FileKind.of(s.name) in setOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO)) media = true
                }
            }
            out.add(DirNode(f.absolutePath, f.name,
                subs.count { it.isDirectory }, files, size, newest, media))
        }
        out.sortByDescending { it.size }
        out
    }

    /** 内部存储用量（StatFs） */
    fun storage(): StorageInfo = try {
        val stat = android.os.StatFs(Environment.getExternalStorageDirectory().absolutePath)
        val total = stat.totalBytes
        val free = stat.availableBytes
        StorageInfo(total, free, total - free)
    } catch (_: Exception) {
        StorageInfo(0, 0, 0)
    }

    /** 扫描磁盘上的 APK / XAPK 文件 */
    suspend fun scanApkFiles(context: Context): List<ApkFileItem> = withContext(Dispatchers.IO) {
        // 快路径：MediaStore 系统索引查 apk/xapk/apks（毫秒级），替代暴力遍历全盘 40000 目录（实测 11 秒）
        val uri = MediaStore.Files.getContentUri("external")
        val proj = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DISPLAY_NAME)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.apk' OR ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.xapk' OR ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.apks'")
            putInt(ContentResolver.QUERY_ARG_LIMIT, 500)
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, -1)
        }
        val out = ArrayList<ApkFileItem>()
        val ok = try {
            context.contentResolver.query(uri, proj, args, null)?.use { c ->
                val iPath = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val iDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (iPath >= 0) {
                    while (c.moveToNext() && out.size < 500) {
                        val path = c.getString(iPath) ?: continue
                        if (path.contains("/文件助手/回收站")) continue
                        val name = if (iName >= 0) c.getString(iName) ?: path.substringAfterLast('/') else path.substringAfterLast('/')
                        out.add(ApkFileItem(path, name,
                            if (iSize >= 0) c.getLong(iSize) else 0L,
                            if (iDate >= 0) c.getLong(iDate) * 1000L else 0L))
                    }
                }
            }
            out.isNotEmpty()
        } catch (_: Exception) { false }
        if (ok) return@withContext out.sortedByDescending { it.modified }

        // 兜底：暴力遍历（MediaStore 无结果/异常时）
        val root = Environment.getExternalStorageDirectory()
        val stack = ArrayDeque<File>()
        stack.add(root)
        var visited = 0
        val fallback = ArrayList<ApkFileItem>()
        while (stack.isNotEmpty() && visited < 40000 && fallback.size < 500) {
            val d = stack.removeLast()
            visited++
            val children = try { d.listFiles() } catch (_: Exception) { null } ?: continue
            for (f in children) {
                if (f.isDirectory) {
                    if (f.canRead() && !f.name.equals("Android", true) && f.name != "回收站") stack.add(f)
                } else if (f.isFile) {
                    val n = f.name.lowercase(Locale.ROOT)
                    if (n.endsWith(".apk") || n.endsWith(".xapk") || n.endsWith(".apks")) {
                        fallback.add(ApkFileItem(f.absolutePath, f.name, f.length(), f.lastModified()))
                    }
                }
            }
        }
        fallback.sortByDescending { it.modified }
        fallback
    }

    private val trashDir: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/回收站")

    /** 删除到回收站（移动），不真删 */
    suspend fun moveToTrash(file: File): OpResult = withContext(Dispatchers.IO) {
        try {
            trashDir.mkdirs()
            var target = File(trashDir, file.name)
            var i = 1
            while (target.exists()) {
                target = File(trashDir, "${file.nameWithoutExtension}_$i.${file.extension}")
                i++
            }
            var lastErr = ""
            val ok = if (file.renameTo(target)) true else {
                // rename 失败（Android 11+ 对媒体/APK 常见）→ 复制 + 删除
                try {
                    if (file.isDirectory) file.copyRecursively(target, overwrite = false)
                    else file.copyTo(target, overwrite = false, bufferSize = 65536)
                    if (!file.deleteRecursively()) {
                        // 复制成功但源删不掉：目标是副本，源仍在 → 当作失败，清副本避免重复
                        target.deleteRecursively()
                        lastErr = "源删除失败（文件可能被占用）"
                        false
                    } else true
                } catch (e: Exception) { lastErr = e.message ?: "未知错误"; false }
            }
            if (ok) {
                // 记录原路径到同名 sidecar，供「恢复到原位置」使用
                try { File(trashDir, ".${target.name}.origin").writeText(file.absolutePath) } catch (_: Exception) {}
                notifyFileChanged(); OpResult.Success("已移到回收站：${file.name}", target)
            }
            else OpResult.Failure("移动失败：${file.name}${if (lastErr.isNotBlank()) "（$lastErr）" else ""}")
        } catch (e: Exception) {
            OpResult.Failure("移动失败：${e.message}")
        }
    }

    suspend fun listTrash(): List<File> = withContext(Dispatchers.IO) {
        // 文件与文件夹都列出（只排除 .origin sidecar 等隐藏项），否则删掉的文件夹在回收站里"隐形"占空间
        (trashDir.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList())
            .sortedByDescending { it.lastModified() }
    }

    /** 递归统计目录真实大小（供回收站文件夹行显示） */
    fun dirSize(dir: File): Long {
        if (!dir.isDirectory) return dir.length()
        val children = try { dir.listFiles() } catch (_: Exception) { null } ?: return 0L
        return children.sumOf { if (it.isDirectory) dirSize(it) else try { it.length() } catch (_: Exception) { 0L } }
    }

    suspend fun restore(file: File): OpResult = withContext(Dispatchers.IO) {
        try {
            // 优先按 sidecar 记录的原始路径恢复；老文件无记录则回退到统一「恢复」目录
            val originFile = File(trashDir, ".${file.name}.origin")
            val originPath = if (originFile.exists()) originFile.readText().trim() else ""
            val target = if (originPath.isNotBlank()) {
                File(originPath)
            } else {
                val outDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "文件助手/恢复")
                outDir.mkdirs()
                File(outDir, file.name)
            }
            target.parentFile?.mkdirs()
            // 原路径已有同名文件时不覆盖，加序号，避免恢复时误删新文件
            var finalTarget = target
            var i = 1
            while (finalTarget.exists()) {
                finalTarget = if (target.extension.isBlank()) File(target.parentFile, "${target.name}_$i")
                else File(target.parentFile, "${target.nameWithoutExtension}_$i.${target.extension}")
                i++
            }
            if (file.isDirectory) {
                file.copyRecursively(finalTarget, overwrite = false)
                file.deleteRecursively()
            } else {
                file.copyTo(finalTarget, overwrite = false, bufferSize = 65536)
                file.delete()
            }
            if (originFile.exists()) originFile.delete()
            OpResult.Success("已恢复到原位置：${finalTarget.parent}", finalTarget)
        } catch (e: Exception) {
            OpResult.Failure("恢复失败：${e.message}")
        }
    }

    /** 重命名（文件或文件夹） */
    suspend fun rename(file: File, newName: String): OpResult = withContext(Dispatchers.IO) {
        try {
            if (newName.isBlank() || newName.contains('/') || newName.contains('\\'))
                return@withContext OpResult.Failure("名称无效")
            val target = File(file.parentFile, newName)
            if (target.exists()) return@withContext OpResult.Failure("同名文件已存在")
            if (file.renameTo(target)) { notifyFileChanged(); OpResult.Success("已重命名为 $newName", target) }
            else OpResult.Failure("重命名失败")
        } catch (e: Exception) { OpResult.Failure("重命名失败：${e.message}") }
    }

    /** 复制到目标目录（文件/文件夹），自动改名去重 */
    suspend fun copyTo(file: File, destDir: File): OpResult = withContext(Dispatchers.IO) {
        try {
            destDir.mkdirs()
            var target = File(destDir, file.name)
            var i = 1
            while (target.exists()) {
                target = if (file.extension.isBlank()) File(destDir, "${file.name}_$i")
                         else File(destDir, "${file.nameWithoutExtension}_$i.${file.extension}")
                i++
            }
            if (file.isDirectory) file.copyRecursively(target, overwrite = false)
            else file.copyTo(target, overwrite = false, bufferSize = 65536)
            notifyFileChanged()
            OpResult.Success("已复制到 ${destDir.name}/${target.name}", target)
        } catch (e: Exception) { OpResult.Failure("复制失败：${e.message}") }
    }

    /** 移动（剪切）到目标目录 */
    suspend fun moveTo(file: File, destDir: File): OpResult = withContext(Dispatchers.IO) {
        try {
            destDir.mkdirs()
            var target = File(destDir, file.name)
            var i = 1
            while (target.exists()) {
                target = if (file.extension.isBlank()) File(destDir, "${file.name}_$i")
                         else File(destDir, "${file.nameWithoutExtension}_$i.${file.extension}")
                i++
            }
            val ok = if (file.renameTo(target)) true else {
                try {
                    if (file.isDirectory) file.copyRecursively(target, overwrite = false)
                    else file.copyTo(target, overwrite = false, bufferSize = 65536)
                    file.deleteRecursively()
                } catch (_: Exception) { false }
            }
            if (ok) { notifyFileChanged(); OpResult.Success("已移动到 ${destDir.name}/${target.name}", target) }
            else OpResult.Failure("移动失败")
        } catch (e: Exception) { OpResult.Failure("移动失败：${e.message}") }
    }

    /** 彻底删除：从回收站直接删除，不可恢复 */
    suspend fun deleteForever(file: File): OpResult = withContext(Dispatchers.IO) {
        try {
            // 只允许删回收站内的文件，防误删
            if (!file.canonicalPath.startsWith(trashDir.canonicalPath + File.separator))
                return@withContext OpResult.Failure("只能彻底删除回收站内的文件")
            val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
            if (ok) {
                try { File(trashDir, ".${file.name}.origin").delete() } catch (_: Exception) {}
                notifyFileChanged(); OpResult.Success("已彻底删除：${file.name}（不可恢复）", file)
            } else OpResult.Failure("删除失败：${file.name}")
        } catch (e: Exception) {
            OpResult.Failure("删除失败：${e.message}")
        }
    }
}

data class ApkFileItem(
    val path: String, val name: String, val size: Long, val modified: Long
) {
    val displaySize: String get() = FileItem.formatSize(size)
    val displayTime: String get() = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(modified))
}

fun OpResult.msg(): String = when (this) {
    is OpResult.Success -> message
    is OpResult.Failure -> message
}
