package com.laoyu.fileassistant

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.*
import java.util.Locale

// ==================== 收藏（SharedPreferences 持久化） ====================

object Favorites {
    private const val PREFS = "fileassistant_favorites"
    private const val KEY = "paths"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context): Set<String> = try {
        prefs(context).getStringSet(KEY, emptySet()) ?: emptySet()
    } catch (_: Exception) { emptySet() }

    fun isFav(context: Context, path: String): Boolean = path in all(context)

    fun toggle(context: Context, path: String): Boolean {
        val set = all(context).toMutableSet()
        val added = if (set.contains(path)) { set.remove(path); false } else { set.add(path); true }
        prefs(context).edit().putStringSet(KEY, set).apply()
        favoritesEpoch++
        return added
    }

    fun remove(context: Context, path: String) {
        val set = all(context).toMutableSet(); set.remove(path)
        prefs(context).edit().putStringSet(KEY, set).apply()
        favoritesEpoch++
    }
}

// ==================== 清理：扫描垃圾 + 删除 ====================

data class CleanItem(val path: String, val name: String, val size: Long, val reason: String) {
    val displaySize: String get() = FileItem.formatSize(size)
}

object Cleaner {
    /** 扫描可清理项：应用缓存目录 / 临时文件 / 空文件夹 / 本App回收站 */
    suspend fun scan(context: Context): List<CleanItem> = withContext(Dispatchers.IO) {
        val out = ArrayList<CleanItem>()
        val root = Environment.getExternalStorageDirectory()
        val junkExts = setOf("tmp", "temp", "log", "bak", "old", "crdownload", "part", "~")
        val junkDirNames = setOf("cache", ".cache", "temp", "tmp", "临时文件")

        // 遍历公共存储（跳过私有目录，普通App读不到）
        val stack = ArrayDeque<File>(); stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 40000) {
            val dir = stack.removeLast(); visited++
            val children = try { dir.listFiles() } catch (_: Exception) { null } ?: continue
            val rel = dir.absolutePath.removePrefix(root.absolutePath)
            if (rel.contains("/Android/", true)) continue
            val childDirs = ArrayList<File>()
            var fileCount = 0
            for (f in children) {
                if (f.isDirectory) {
                    if (f.canRead() && f.name !in junkDirNames) childDirs.add(f)
                    else if (f.name in junkDirNames) {
                        val sz = dirSize(f)
                        out.add(CleanItem(f.absolutePath, f.name, sz, "缓存/临时目录"))
                    }
                } else if (f.isFile) {
                    fileCount++
                    val name = f.name.lowercase(Locale.ROOT)
                    val ext = name.substringAfterLast('.', "")
                    if (ext in junkExts || name.endsWith("~")) {
                        out.add(CleanItem(f.absolutePath, f.name, f.length(), "临时/备份文件"))
                    }
                }
            }
            // 空文件夹（非根目录、非重要目录）
            if (fileCount == 0 && childDirs.isEmpty() && dir != root &&
                !isImportantDir(dir.name)) {
                out.add(CleanItem(dir.absolutePath, dir.name, 0, "空文件夹"))
            }
            childDirs.forEach { stack.add(it) }
        }
        out.distinctBy { it.path }.sortedByDescending { it.size }
    }

    private fun isImportantDir(name: String) = name in setOf(
        "Download", "DCIM", "Documents", "Pictures", "Music", "Movies", "文件助手"
    )

    private fun dirSize(dir: File): Long {
        var total = 0L
        try { dir.walkTopDown().forEach { if (it.isFile) total += it.length() } } catch (_: Exception) {}
        return total
    }

    /** 删除到回收站（可恢复）而非硬删除 */
    suspend fun clean(items: List<CleanItem>): Pair<Int, Long> = withContext(Dispatchers.IO) {
        var n = 0; var bytes = 0L
        items.forEach { item ->
            try {
                val f = File(item.path)
                if (!f.exists()) return@forEach
                when (ExtraRepo.moveToTrash(f)) {
                    is OpResult.Success -> { bytes += item.size; n++ }
                    else -> {}
                }
            } catch (_: Exception) {}
        }
        n to bytes
    }
}

// ==================== 视频转 GIF（自实现 GIF89a + LZW 编码，无外部依赖） ====================

object GifEncoder {
    data class Result(val success: Boolean, val path: String = "", val message: String = "")

    /** 抽帧 + 编码 GIF。width=目标宽度(等比)，fps=帧率，seconds=时长上限 */
    suspend fun convert(videoPath: String, outFile: File, width: Int = 320, fps: Int = 10, seconds: Int = 6): Result =
        withContext(Dispatchers.IO) {
            try {
                if (!File(videoPath).exists()) return@withContext Result(false, message = "视频不存在")
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(videoPath)
                val durationMs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 6000L)
                    .coerceAtMost(seconds * 1000L)
                val totalFrames = ((durationMs / 1000f) * fps).toInt().coerceIn(1, 120)
                val delayCs = (100 / fps).coerceIn(2, 100) // GIF 延时单位 1/100 秒

                val frames = ArrayList<Bitmap>()
                for (i in 0 until totalFrames) {
                    val timeUs = (i * 1_000_000L / fps)
                    val bmp = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: continue
                    val h = (bmp.height * width.toFloat() / bmp.width).toInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(bmp, width, h, true)
                    frames.add(scaled)
                    if (scaled !== bmp) bmp.recycle()
                }
                retriever.release()
                if (frames.isEmpty()) return@withContext Result(false, message = "无法解码视频帧")
                val h = frames[0].height
                outFile.parentFile?.mkdirs()
                // 高质量：中位切分 256 色 + 抖动（GifCore 纯 Kotlin 实现）
                val pixelFrames = frames.map { bmp ->
                    val px = IntArray(width * h)
                    bmp.getPixels(px, 0, width, 0, 0, width, h)
                    px
                }
                FileOutputStream(outFile).use { out -> GifCore.encodeGif(pixelFrames, width, h, delayCs, out) }
                frames.forEach { it.recycle() }
                Result(true, outFile.absolutePath, "GIF 已生成：${outFile.name}（${totalFrames} 帧·高清）")
            } catch (e: Exception) {
                Result(false, message = "转换失败：${e.message}")
            }
        }



}
