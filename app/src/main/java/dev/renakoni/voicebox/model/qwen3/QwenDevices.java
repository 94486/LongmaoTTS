// SPDX-License-Identifier: AGPL-3.0-only
package dev.renakoni.voicebox.model.qwen3;

/**
 * 原生加速库（libqwen3_jni.so / libqwen3_cpu_features.so）的 JNI 探针绑定。
 *
 * 预编译原生库导出的符号固定为 dev.renakoni.voicebox.model.qwen3.QwenDevices.probe / hasInt8Kernels，
 * 因此包名与类名必须保持一致；这里只声明两个本地方法，不含参考工程源码。
 */
public final class QwenDevices {
    private QwenDevices() {
    }

    /** 探测 Vulkan（htp=false）或 Hexagon HTP（htp=true）后端是否可用；仅在已加载加速版运行库后调用。 */
    public static native boolean probe(boolean htp);

    /** CPU 是否同时支持 dotprod 与 i8mm（可使用 int8mm 加速内核）。 */
    public static native boolean hasInt8Kernels();
}