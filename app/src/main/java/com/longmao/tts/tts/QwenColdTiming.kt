package com.longmao.tts.tts

/**
 * Qwen3 单次合成的冷/热分段计时，所有时间单位为毫秒。
 *
 * - [switchMs]：进入合成流程到开始加载模型（校验素材、分块、释放另一引擎内存，必要时触发 GC）
 * - [loadMs]：模型加载总耗时（热态为 0）；其中 [libsMs] 为 .so 加载与硬件探测，[openMs] 为权重装载与 KV 分配
 * - [prepMs]：加载完成到开始计时合成（读取参考原文、语种识别、参数校验）
 * - [firstCallMs]：第一块调用原生合成到首个 PCM 分片回调（含 WAV 读取、参考音频特征/ICL 快照、prefill、首帧 Codec 解码）
 * - [firstChunkMs]：第一块从开始合成计时到整块返回
 * - [firstPcmMs]：加载完成后到首个 PCM 分片（与历史日志 firstPcmMs 口径一致）
 * - [firstPcmTotalMs]：进入合成流程到首个 PCM 分片的总耗时（跨引擎切换后的真实冷启动首音）
 *
 * 原生侧还会在 logcat 的 QwenNative `[Perf]` 行给出 PromptBuild / Prefill / TTFA /
 * TalkerDecode / CodePredictor / CodecDecode / Total 细分，用于对照本对象的 App 侧分段。
 */
data class QwenColdTiming(
    val loadMs: Long,
    val libsMs: Long,
    val openMs: Long,
    val openAttempts: Int,
    val switchMs: Long,
    val prepMs: Long,
    val firstCallMs: Long,
    val firstChunkMs: Long,
    val firstPcmMs: Long,
    val firstPcmTotalMs: Long
) {
    val cold: Boolean get() = loadMs > 0L

    /** 追加到既有 LongmaoPerf engine=Qwen3 行，避免同一合成产生两条统计行。 */
    fun logFields(): String =
        "cold=$cold loadMs=$loadMs libsMs=$libsMs openMs=$openMs openAttempts=$openAttempts " +
            "switchMs=$switchMs prepMs=$prepMs firstCallMs=$firstCallMs firstChunkMs=$firstChunkMs " +
            "firstPcmMs=$firstPcmMs firstPcmTotalMs=$firstPcmTotalMs"
}