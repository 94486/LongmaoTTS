// SPDX-License-Identifier: AGPL-3.0-only
package dev.renakoni.voicebox.model.voxcpm15

import java.io.File

/**
 * VoxCPM 1.5 运行时（libvox_cpu_features.so / libvoicebox_voxcpm15.so）的 JNI 最小绑定。
 * 原生符号固定为 dev_renakoni_voicebox_model_voxcpm15_VoxNative_*，包名、类名与方法名不能改。
 * 运行库来自 VoiceBag 发布的 voxcpm15-runtime-v8。
 */
internal object VoxNative {
    fun load(directory: File) {
        System.load(File(directory, "libvox_cpu_features.so").absolutePath)
        val kernels = if (hasFastKernels()) File(directory, "int8mm") else directory
        System.load(File(kernels, "libvoicebox_voxcpm15.so").absolutePath)
    }

    private external fun hasFastKernels(): Boolean
    external fun probeGpu(source: String): Boolean
    external fun probeHtp(libraries: String, graph: String): Boolean
    external fun serve(
        models: String,
        libraries: String,
        work: String,
        route: String,
        cache: String,
        schedules: String,
        commandFd: Int,
        reportFd: Int
    )
}