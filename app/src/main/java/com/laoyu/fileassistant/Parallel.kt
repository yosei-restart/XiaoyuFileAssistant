package com.laoyu.fileassistant

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 通用并行工具 + 空闲内存动态提速。
 *
 * 两层策略：
 * 1) 设备硬上限（init 时定）：按 是否低RAM/堆上限/CPU核数 定并发天花板，低端机不抢 CPU、不 OOM；
 * 2) 执行任务时实时读系统空闲内存（refresh）：空闲多就多用内存加速——
 *    放大读缓冲、提高并发、预分配足量工作集；空闲紧张自动退回保守档，避免拖卡系统。
 */
object Parallel {
    @Volatile private var appContext: Context? = null
    @Volatile private var ioBase = 2      // 设备硬上限（IO 并发）
    @Volatile private var cpuBase = 2     // 设备硬上限（CPU 并发）
    @Volatile private var initialized = false

    // 每次任务开始前按当前空闲内存刷新
    @Volatile private var ioConcurrency = 2
    @Volatile private var cpuConcurrency = 2
    @Volatile private var readBufKb = 64  // 文件读缓冲 KB（空闲内存越多越大，减少系统调用）
    @Volatile private var memTier = 1     // 0=紧张 1=适中 2=充裕
    @Volatile private var availMemMb = 0L

    /** 在 MainActivity.onCreate 调用一次，定设备硬上限 */
    fun init(context: Context) {
        appContext = context.applicationContext
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val cores = try { Runtime.getRuntime().availableProcessors() } catch (_: Exception) { 4 }.coerceIn(1, 16)
        val lowRam = try { am?.isLowRamDevice == true } catch (_: Exception) { false }
        val memClass = try { am?.largeMemoryClass ?: 128 } catch (_: Exception) { 128 }  // 单 App 可用堆上限 MB
        if (lowRam) {
            ioBase = 2; cpuBase = 2
        } else {
            val tier = when {
                memClass < 128 || cores <= 4 -> 2
                memClass < 256 || cores <= 6 -> 3
                else -> 4
            }
            ioBase = tier.coerceIn(2, 4).coerceAtMost(cores)
            cpuBase = (tier - 1).coerceIn(2, 4).coerceAtMost(cores)
        }
        initialized = true
        refresh()
    }

    /**
     * 执行重任务前调用：实时读系统当前空闲内存，活用空闲资源提速。
     * 空闲充裕 → 提高并发 + 放大读缓冲 + 足量预分配；空闲紧张 → 自动降档防卡顿/OOM。
     */
    fun refresh(context: Context? = null) {
        val ctx = context ?: appContext ?: return
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val info = ActivityManager.MemoryInfo()
        try { am.getMemoryInfo(info) } catch (_: Exception) { return }
        availMemMb = info.availMem / (1024L * 1024L)
        val low = info.lowMemory
        memTier = when {
            low || availMemMb < 150 -> 0
            availMemMb < 400 -> 1
            else -> 2
        }
        // 在设备硬上限内，按空闲内存档位缩放并发与读缓冲
        ioConcurrency = when (memTier) {
            0 -> 2
            1 -> ioBase.coerceAtMost(3)
            else -> ioBase
        }.coerceIn(2, ioBase)
        cpuConcurrency = when (memTier) {
            0 -> 2
            1 -> cpuBase.coerceAtMost(3)
            else -> cpuBase
        }.coerceIn(2, cpuBase)
        readBufKb = when (memTier) {
            0 -> 64
            1 -> 128
            else -> 256
        }
        Log.d("Parallel", "空闲内存提速档位: ${memStatus()}")
    }

    // 未初始化时的保守兜底
    private val ioC: Int get() = ioConcurrency.coerceIn(2, 4)
    private val cpuC: Int get() = cpuConcurrency.coerceIn(2, 4)

    /** 读缓冲字节数：空闲内存越多一次 read 越多，减少系统调用次数 */
    fun readBufSize(): Int = readBufKb * 1024

    /** 预分配容量：空闲充裕时按预期足量分配（免扩容拷贝），紧张时封顶防 OOM */
    fun preallocCap(expected: Int, capAtTier0: Int = 8000): Int =
        if (memTier == 0) minOf(expected, capAtTier0) else expected.coerceAtLeast(0)

    /** 当前内存加速状态文本（诊断用） */
    fun memStatus(): String = "空闲${availMemMb}MB·${when (memTier) { 0 -> "紧张"; 1 -> "适中"; else -> "充裕" }}·缓冲${readBufKb}K·并发$ioC/$cpuC"

    /** 并行 Map：把集合切片到多协程并行处理，结果按原顺序拼接（IO 密集） */
    suspend fun <T, R> map(items: List<T>, transform: suspend (T) -> R): List<R> = coroutineScope {
        if (items.size < 2) return@coroutineScope items.map { transform(it) }
        val chunk = (items.size + ioC - 1) / ioC
        items.chunked(chunk).map { part ->
            async(Dispatchers.IO) { part.map { transform(it) } }
        }.awaitAll().flatten()
    }

    /** 并行去重（按 key）：先分块并行 distinctBy，再按块顺序合并去重，严格保留首次出现顺序 */
    suspend fun <T, K> distinctBy(items: List<T>, key: (T) -> K): List<T> = withContext(Dispatchers.Default) {
        if (items.size < 4000) return@withContext items.distinctBy(key)
        val chunk = (items.size + cpuC - 1) / cpuC
        val partials = items.chunked(chunk).map { part -> async { part.distinctBy(key) } }.awaitAll()
        val seen = HashSet<K>(preallocCap(items.size))
        val out = ArrayList<T>(preallocCap(items.size))
        for (part in partials) for (item in part) if (seen.add(key(item))) out.add(item)
        out
    }

    private class Cursor<T>(val list: List<T>) {
        var i = 0
        val current: T get() = list[i]
        val hasNext: Boolean get() = i < list.size
    }

    /** 并行排序：分块并行 TimSort + k 路优先队列归并（多核，结果与 sortedWith 等价） */
    suspend fun <T> sortedWith(items: List<T>, comparator: Comparator<in T>): List<T> = withContext(Dispatchers.Default) {
        if (items.size < 4000) return@withContext items.sortedWith(comparator)
        val chunk = (items.size + cpuC - 1) / cpuC
        val runs = items.chunked(chunk).map { part -> async { part.sortedWith(comparator) } }.awaitAll()
        val pq = java.util.PriorityQueue<Cursor<T>>(runs.size) { a, b -> comparator.compare(a.current, b.current) }
        runs.forEach { run -> if (run.isNotEmpty()) pq.add(Cursor(run)) }
        val out = ArrayList<T>(preallocCap(items.size))
        while (pq.isNotEmpty()) {
            val c = pq.poll()
            out.add(c.current)
            c.i++
            if (c.hasNext) pq.add(c)
        }
        out
    }

    /** 并行按 Long 降序（文件 modified / size 等） */
    suspend fun <T> sortedDescendingBy(items: List<T>, selector: (T) -> Long): List<T> =
        sortedWith(items) { a, b -> selector(b).compareTo(selector(a)) }
}
