package com.laoyu.fileassistant

import java.io.OutputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * GIF89a 纯 Kotlin 编码核心（无 Android 依赖，可 JVM 单元测试）。
 * 高质量量化：中位切分 256 色全局调色板 + Floyd-Steinberg 误差扩散。
 */
object GifCore {

    // ---------- 量化 ----------

    private class Box(var colors: IntArray) {
        var rMin = 255; var rMax = 0
        var gMin = 255; var gMax = 0
        var bMin = 255; var bMax = 0

        init { recompute() }

        private fun recompute() {
            rMin = 255; rMax = 0; gMin = 255; gMax = 0; bMin = 255; bMax = 0
            for (c in colors) {
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r < rMin) rMin = r; if (r > rMax) rMax = r
                if (g < gMin) gMin = g; if (g > gMax) gMax = g
                if (b < bMin) bMin = b; if (b > bMax) bMax = b
            }
        }

        val range: Int get() = maxOf(rMax - rMin, gMax - gMin, bMax - bMin)

        fun split(): Pair<Box, Box>? {
            if (colors.size < 2 || range == 0) return null
            val axis = when (maxOf(rMax - rMin, gMax - gMin, bMax - bMin)) {
                rMax - rMin -> 0
                gMax - gMin -> 1
                else -> 2
            }
            fun chan(c: Int) = when (axis) { 0 -> (c shr 16) and 0xFF; 1 -> (c shr 8) and 0xFF; else -> c and 0xFF }
            val sorted = colors.copyOf().toList().sortedBy(::chan).toIntArray()
            val mid = sorted.size / 2
            if (mid == 0 || mid == sorted.size) return null
            return Box(sorted.copyOfRange(0, mid)) to Box(sorted.copyOfRange(mid, sorted.size))
        }

        fun average(): Int {
            var r = 0; var g = 0; var b = 0
            for (c in colors) { r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF }
            val n = colors.size
            return (0xFF000000.toInt()) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
    }

    /** 从采样像素中位切分出 count 色调色板 */
    fun buildPalette(samples: IntArray, count: Int = 256): IntArray {
        val valid = samples.filter { (it and 0xFFFFFF) != 0 }.toIntArray()
        if (valid.isEmpty()) return IntArray(count) { 0xFF000000.toInt() }
        val boxes = ArrayList<Box>(count)
        boxes.add(Box(valid))
        while (boxes.size < count) {
            var best = -1; var bestRange = 0
            for (i in boxes.indices) if (boxes[i].range > bestRange) { bestRange = boxes[i].range; best = i }
            if (best < 0 || bestRange == 0) break
            val parts = boxes[best].split() ?: break
            boxes.removeAt(best)
            boxes.add(parts.first); boxes.add(parts.second)
        }
        val pal = IntArray(count) { 0xFF000000.toInt() }
        for (i in boxes.indices) pal[i] = boxes[i].average()
        for (i in boxes.size until count) pal[i] = pal[maxOf(0, boxes.size - 1)]
        return pal
    }

    /** 加权欧氏距离找最近色索引（人眼对绿更敏感） */
    fun nearestIndex(r: Int, g: Int, b: Int, palette: IntArray): Int {
        var best = 0; var bestD = Long.MAX_VALUE
        for (i in palette.indices) {
            val c = palette[i]
            val dr = r - ((c shr 16) and 0xFF).toLong()
            val dg = g - ((c shr 8) and 0xFF).toLong()
            val db = b - (c and 0xFF).toLong()
            val d = 30 * dr * dr + 59 * dg * dg + 11 * db * db
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** 5bit/通道查找表，避免逐像素 256 次距离计算 */
    fun buildLookup(palette: IntArray): IntArray {
        val lut = IntArray(32768)
        for (r5 in 0..31) for (g5 in 0..31) for (b5 in 0..31) {
            val r = (r5 shl 3) or (r5 shr 2)
            val g = (g5 shl 3) or (g5 shr 2)
            val b = (b5 shl 3) or (b5 shr 2)
            lut[(r5 shl 10) or (g5 shl 5) or b5] = nearestIndex(r, g, b, palette)
        }
        return lut
    }

    private fun clamp(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v

    /** Floyd-Steinberg 抖动量化：返回每像素调色板索引 */
    fun quantizeDither(pixels: IntArray, w: Int, h: Int, palette: IntArray, lut: IntArray): ByteArray {
        val out = ByteArray(pixels.size)
        val stride = w + 2
        var cr = FloatArray(stride); var cg = FloatArray(stride); var cb = FloatArray(stride)
        var nr = FloatArray(stride); var ng = FloatArray(stride); var nb = FloatArray(stride)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = pixels[y * w + x]
                val r = clamp(((p shr 16) and 0xFF) + cr[x + 1].toInt())
                val g = clamp(((p shr 8) and 0xFF) + cg[x + 1].toInt())
                val b = clamp((p and 0xFF) + cb[x + 1].toInt())
                val idx = lut[((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)]
                out[y * w + x] = idx.toByte()
                val c = palette[idx]
                val dr = r - ((c shr 16) and 0xFF).toFloat()
                val dg = g - ((c shr 8) and 0xFF).toFloat()
                val db = b - (c and 0xFF).toFloat()
                cr[x + 2] += dr * 7f / 16; cg[x + 2] += dg * 7f / 16; cb[x + 2] += db * 7f / 16
                nr[x] += dr * 3f / 16; ng[x] += dg * 3f / 16; nb[x] += db * 3f / 16
                nr[x + 1] += dr * 5f / 16; ng[x + 1] += dg * 5f / 16; nb[x + 1] += db * 5f / 16
                nr[x + 2] += dr / 16; ng[x + 2] += dg / 16; nb[x + 2] += db / 16
            }
            var t = cr; cr = nr; nr = t
            t = cg; cg = ng; ng = t
            t = cb; cb = nb; nb = t
            java.util.Arrays.fill(nr, 0f); java.util.Arrays.fill(ng, 0f); java.util.Arrays.fill(nb, 0f)
        }
        return out
    }

    // ---------- 编码 ----------

    fun encodeGif(frames: List<IntArray>, w: Int, h: Int, delayCs: Int, out: OutputStream) {
        val samples = ArrayList<Int>(frames.size * w * h / 23)
        for (f in frames) {
            var i = 0
            while (i < f.size) { samples.add(f[i]); i += 23 } // 隔 23 采样，控内存
        }
        val palette = buildPalette(samples.toIntArray(), 256)
        val lut = buildLookup(palette)
        val writer = GifWriter(w, h, palette, out)
        writer.writeHeader()
        writer.writeLoop()
        for (f in frames) writer.writeFrame(quantizeDither(f, w, h, palette, lut), delayCs)
        writer.finish()
    }

    // ---------- GIF89a 写入 ----------

    class GifWriter(val w: Int, val h: Int, val palette: IntArray, val out: OutputStream) {
        fun writeHeader() {
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            writeShort(w); writeShort(h)
            out.write(0xF7) // GCT flag + size 256
            out.write(0); out.write(0)
            for (c in palette) {
                out.write((c shr 16) and 0xFF); out.write((c shr 8) and 0xFF); out.write(c and 0xFF)
            }
        }
        fun writeLoop() {
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        }
        fun writeFrame(indexes: ByteArray, delayCs: Int) {
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x00))
            writeShort(delayCs)
            out.write(byteArrayOf(0x00, 0x00))
            out.write(0x2C)
            writeShort(0); writeShort(0); writeShort(w); writeShort(h)
            out.write(0x00)
            out.write(8)
            val lzw = GifLzw.encode(indexes, 8)
            var pos = 0
            while (pos < lzw.size) {
                val n = minOf(255, lzw.size - pos)
                out.write(n); out.write(lzw, pos, n); pos += n
            }
            out.write(0)
        }
        fun finish() { out.write(0x3B); out.flush() }
        private fun writeShort(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
    }

    // ---------- LZW ----------

    object GifLzw {
        fun encode(pixels: ByteArray, minCodeSize: Int): ByteArray {
            val clear = 1 shl minCodeSize
            val end = clear + 1
            var codeSize = minCodeSize + 1
            var nextCode = end + 1
            val dict = HashMap<Int, Int>()
            val bitBuf = BitWriter()
            bitBuf.write(clear, codeSize)
            var prefix = pixels[0].toInt() and 0xFF
            for (i in 1 until pixels.size) {
                val k = pixels[i].toInt() and 0xFF
                val key = (prefix shl 8) or k
                val existing = dict[key]
                if (existing != null) prefix = existing
                else {
                    bitBuf.write(prefix, codeSize)
                    if (nextCode < 4096) {
                        dict[key] = nextCode++
                        if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
                    } else {
                        bitBuf.write(clear, codeSize)
                        dict.clear(); nextCode = end + 1; codeSize = minCodeSize + 1
                    }
                    prefix = k
                }
            }
            bitBuf.write(prefix, codeSize)
            bitBuf.write(end, codeSize)
            return bitBuf.bytes()
        }

        class BitWriter {
            private val buf = ByteArrayOutputStream()
            private var cur = 0; private var bits = 0
            fun write(code: Int, size: Int) {
                cur = cur or (code shl bits)
                bits += size
                while (bits >= 8) { buf.write(cur and 0xFF); cur = cur shr 8; bits -= 8 }
            }
            fun bytes(): ByteArray { if (bits > 0) buf.write(cur and 0xFF); return buf.toByteArray() }
        }
    }
}
