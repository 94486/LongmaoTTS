package com.longmao.tts.core

/**
 * 流式起播预缓冲配置：先攒够一段连续音频再出声，吸收引擎启动阶段的帧耗时抖动。
 *
 * VoxCPM 1.5 原生按解码分片（约 0.6 秒级）流式写出，稳态 RTF 约 0.46–0.50、首批 PCM 约 1 秒；
 * Qwen3 原生按约 80 ms/帧流式输出，但最前面的若干帧 Talker/Codec 可能偏慢，
 * 若首帧一到就开播，播放器约 200 ms 的 AudioTrack 缓冲很容易被击穿，表现为开头几个词卡顿。
 */
object PlaybackTuning {
    /** 合成页：VoxCPM 首片约 0.6 秒，先攒约 1.2 秒（2 片）再出声，覆盖首批解码与 AudioTrack 启动。 */
    const val VOX_STUDIO_PREBUFFER_MS = 1200

    /** 阅读页：VoxCPM 有预合成提前量，起播缓冲 1.5 秒。 */
    const val VOX_READER_PREBUFFER_MS = 1500

    /** 合成页：Qwen3 先攒 1.5 秒再出声，覆盖启动阶段前几帧抖动。 */
    const val QWEN_STUDIO_PREBUFFER_MS = 1500

    /** 阅读页：Qwen3 连续朗读按章预合成，起播缓冲提高到 2 秒。 */
    const val QWEN_READER_PREBUFFER_MS = 2000

    /** 系统 TTS：Qwen3 在首次回调前先攒 1 秒 PCM；短句合成结束时立即冲刷，不额外等待。 */
    const val QWEN_SYSTEM_TTS_PREBUFFER_MS = 1000

    /** 系统 TTS：VoxCPM 首片约 0.6 秒，先攒 0.6 秒再回调系统；短句结束时立即冲刷。 */
    const val VOX_SYSTEM_TTS_PREBUFFER_MS = 600

    /**
     * AudioTrack 硬件缓冲目标时长：Qwen3 按 16 帧（1.28 秒）一块输出，块间空窗实测约 0.93–0.98 秒，
     * 800 ms 缓冲余量不足；提到 1500 ms 吸收块间抖动。VoxCPM 按解码分片持续输出，1000 ms 即可。
     */
    const val QWEN_STREAM_BUFFER_MS = 1500
    const val VOX_STREAM_BUFFER_MS = 1000
}