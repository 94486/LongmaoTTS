package com.longmao.tts.reader

/**
 * 阅读会话内「播放时间 -> 朗读单元/段落」的映射时间线。
 *
 * 时间线按音频追加顺序严格递增，旧版本每次进度回调都从第 0 个 span 线性扫描且从不回收；
 * 长书连续朗读时 span 数量会一直增长。这里改为：
 * - 二分查找当前播放位置对应的 span（O(log n)）；
 * - 回收明显早于当前播放位置的旧 span，只保留当前 span 及其之前的 1 个边界 span，
 *   使常驻 span 数量只与预合成窗口（约 45 秒）有关，与已朗读时长无关。
 *
 * 该类型不依赖 Android，可在 JVM 单元测试中直接覆盖。
 */
internal data class AudioSpan(
    val chapterIndex: Int,
    val chapterTitle: String,
    val chapterUnitCount: Int,
    val unitIndex: Int,
    val paragraphIndex: Int,
    val startMs: Int,
    val endMs: Int,
    val startOffset: Int,
    val endOffset: Int,
    val segments: List<ReadingUnitSegment> = emptyList()
)

internal class AudioSpanTimeline {
    private val spans = ArrayList<AudioSpan>()
    private var head = 0

    val retainedSize: Int get() = spans.size - head
    val isEmpty: Boolean get() = head >= spans.size

    fun clear() {
        spans.clear()
        head = 0
    }

    fun last(): AudioSpan? = if (head < spans.size) spans[spans.lastIndex] else null

    fun replaceLast(span: AudioSpan) {
        check(head < spans.size) { "timeline is empty" }
        spans[spans.lastIndex] = span
    }

    fun add(span: AudioSpan) {
        spans.add(span)
    }

    /**
     * 查找覆盖 positionMs 的 span；若已越过最后一个 span 的末尾则返回最后一个 span
     * （与原实现 `idx == spans.lastIndex` 的行为一致）。同时回收不再需要的旧 span。
     */
    fun locate(positionMs: Int): AudioSpan? {
        if (head >= spans.size) return null
        var lo = head
        var hi = spans.size - 1
        var found = -1
        // 找到第一个 endMs > positionMs 的 span；endMs 随时间严格递增。
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (spans[mid].endMs > positionMs) {
                found = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        val idx = if (found >= 0) found else spans.lastIndex
        val selected = spans[idx]
        // 保留当前 span 以及它前面 1 个边界 span；更早的 span 不会再有进度回调用到。
        val newHead = (idx - 1).coerceAtLeast(head)
        if (newHead > head) {
            head = newHead
            if (head >= COMPACT_THRESHOLD && head * 2 >= spans.size) {
                spans.subList(0, head).clear()
                head = 0
            }
        }
        return selected
    }

    /** 仅测试/诊断使用：查看当前保留的 span 快照。 */
    fun snapshot(): List<AudioSpan> = spans.subList(head, spans.size).toList()

    private companion object {
        const val COMPACT_THRESHOLD = 64
    }
}