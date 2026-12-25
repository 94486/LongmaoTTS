// SPDX-License-Identifier: AGPL-3.0-only
// Derived from VoiceBox Android/model/qwen3/src/main/java/com/qwen3/android/Engine.java
// Upstream: https://github.com/Renakoni/Voicebox/blob/c4da9da3ec88ee240c51904fa64f35341529ea92/Android/model/qwen3/src/main/java/com/qwen3/android/Engine.java
package com.qwen3.android;

/**
 * JNI binding for the prebuilt qwen3-android native runtime (libqwen3_jni.so + libqwen3_checkpoint.so).
 *
 * 类名、包名与方法签名必须和原生库导出的符号一致，不能改动。
 * 原生运行时组件许可：qwentts (MIT)、ggml (MIT)、Qwen3-TTS 模型 (Apache-2.0)；详见离线包 licenses/ 目录。
 */
public final class Engine {
    private Engine() {
    }

    /** 流式 PCM 回调：返回 false 表示中止合成。 */
    public interface Sink {
        boolean receive(float[] pcm);

        boolean isCancelled();
    }

    public static native long open(byte[] talker, byte[] codec, byte[] device, byte[] codecDevice);

    public static native void close(long handle);

    public static native boolean synthesizeConfigured(long handle, byte[] text, byte[] language, byte[] reference,
            byte[] transcript, byte[] speaker, boolean doSample, float temperature, int topK, float topP,
            float repetitionPenalty, boolean subtalkerDoSample, float subtalkerTemperature, int subtalkerTopK,
            float subtalkerTopP, int maxNewTokens, long seed, Sink sink);
}