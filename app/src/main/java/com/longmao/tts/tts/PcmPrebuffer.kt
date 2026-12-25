package com.longmao.tts.tts

import java.util.ArrayDeque

/**
 * 系统 TTS 路径的 PCM 预缓冲：在首次回调前按时间阈值攒够分片，再一次性交给 SynthesisCallback。
 * 只用于会话开头；一旦开始输出，后续分片直接透传（见 [LongmaoTextToSpeechService]）。
 * 短句在整段合成结束时由调用方调用 [drain] 立即冲刷，不会为了凑满预缓冲而额外等待。
 */
internal class PcmPrebuffer(private val targetMs: Int) {
    private val pending = ArrayDeque<SynthAudioPacket>()
    private var pendingMs = 0.0

    val isEmpty: Boolean get() = pending.isEmpty()

    /** 加入一个分片；达到预缓冲目标时返回 true，调用方应立刻 drain 并开始输出。 */
    fun add(packet: SynthAudioPacket): Boolean {
        val rate = packet.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
        pending.addLast(packet)
        pendingMs += packet.samples.size * 1000.0 / rate
        return targetMs <= 0 || pendingMs >= targetMs
    }

    /** 按到达顺序取出所有待输出分片并清空缓冲。 */
    fun drain(): List<SynthAudioPacket> {
        if (pending.isEmpty()) return emptyList()
        val out = ArrayList<SynthAudioPacket>(pending.size)
        while (pending.isNotEmpty()) out.add(pending.removeFirst())
        pendingMs = 0.0
        return out
    }

    fun clear() {
        pending.clear()
        pendingMs = 0.0
    }

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 24000
    }
}