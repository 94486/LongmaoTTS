# 第三方组件、开源许可与鸣谢

龙猫TTS（LongmaoTTS）原创部分以 **MIT + NO CLAUDE License 1.0（MITNC-1.0）** 发布，许可证全文见仓库根目录 [`LICENSE`](LICENSE)。第三方组件、模型与原生运行时仍遵循各自上游许可证（例如 VoiceBag / VoiceBox 运行库为 AGPL-3.0-only），在本文件逐项列明。

对应源代码获取方式：

- 龙猫TTS 应用、构建脚本与本地补丁：<https://github.com/94486/LongmaoTTS>（v1.2.1 对应源码已推送至 `main` 分支）
- 离线包内 `sources/` 同时附带两套原生运行时的上游对应源代码包：
  - `sources/voxcpm15-runtime-v8-sources.zip`
  - `sources/qwen3-runtime-v7-sources.zip`
- 完整许可原文与 NOTICE 随 APK（`assets/licenses/`）及离线包（`licenses/`、`NOTICE.txt`）分发。

## 0. 开源鸣谢（Acknowledgments）

本项目使用了以下开源项目、模型与工具，在此向原作者和贡献者致谢：

- **语音模型与推理**：OpenBMB **VoxCPM 1.5**（模型与官方实现）；bluryar **VoxCPM.cpp**；Alibaba Qwen **Qwen3-TTS**（代码与 0.6B Base 权重）；**qwentts**（`The omnivoice.cpp authors`）；**ggml**（ggml-org 及贡献者，含 Hexagon/HTP 后端）；Microsoft **ONNX Runtime**；Khronos **OpenCL Headers**；**dr_wav / dr_libs**（David Reid）；**SoX Resampler (soxr)**（Rob Sykes / soxr 贡献者，见源码包）；**cpp-httplib**（yhirose）；**yyjson**（YaoYuan）。
- **Android 原生运行时与适配**：Renakoni **VoiceBag / VoiceBox**（VoxCPM 1.5 与 Qwen3 的 Android 绑定、运行时打包及 `synthesis.patch`）；**qwen3-android**（qwen3 JNI 与 Android 工程）；**ming-android**（OpenCL loader 辅助代码，随 VoiceBag 源码包）。
- **Android 基础库**：Google **AndroidX / Jetpack** 各模块；Google **Material Components for Android**；JetBrains **Kotlin**、**kotlinx.coroutines**、JetBrains Annotations；Google **Guava ListenableFuture**、**Error Prone Annotations**。
- **界面素材**：Google **Material Design Icons**（部分矢量图标路径经简化/改绘后用于本应用）。
- **开发、构建与测试**：**Gradle**、**Android Gradle Plugin**、**Kotlin Gradle Plugin**、**NumPy**；测试使用 **JUnit 4**、**Hamcrest**、**org.json**（详见 2.2，均不随 APK 分发）。
- **其它组件**：**Qualcomm QNN / Hexagon Runtime**（专有，按 Qualcomm AI Stack License 随离线包分发）。

## 1. 原生运行时、模型与源码包组件

| 组件 | 来源 / 版本 | 许可证 | 本地修改与说明 |
| --- | --- | --- | --- |
| VoiceBag / VoiceBox | <https://github.com/Renakoni/VoiceBag>；运行时发布页 `voxcpm15-runtime-v8`、`qwen3-runtime-v7`；本仓库对应源码固定为 VoiceBag 提交 `69a77976d2f114423f1deb8ba992587da92e852e` | AGPL-3.0-only | 离线包内 `runtime/voxcpm/libvoicebox_voxcpm15.so` 等来自 `voxcpm15-runtime-v8`；`runtime/libqwen3_jni.so` 等基于 `qwen3-runtime-v7` 与本地补丁构建。 |
| `tools/qwen_runtime/checkpoint_rows.cpp` | 复制自 VoiceBox `Android/model/qwen3/checkpoint_rows.cpp`（提交 `c4da9da3ec88ee240c51904fa64f35341529ea92`） | AGPL-3.0-only | 代码未改动，仅补 SPDX 与来源头。 |
| `tools/qwen_runtime/qwen3_jni_cached.cpp` | 派生自 qwen3-android `native/qwen3_jni.cpp`（`2edb35f87b709a070b2d5379f77e5c52a1daa585`）与 VoiceBox `Android/model/qwen3/synthesis.patch` | 至少 AGPL-3.0-only | 参考音频 ICL 编码缓存、Talker KV Cache 2048、ICL 状态快照复用；与 `tools/qwen_runtime/prepare_runtime_v9.ps1` 配合重建 `qwen3-runtime-v9`。 |
| `app/src/main/java/com/qwen3/android/Engine.java` | 对照 VoiceBox `Android/model/qwen3/src/main/java/com/qwen3/android/Engine.java` | 至少 AGPL-3.0-only | JNI 接口声明；本地仅调整注释。 |
| `app/src/main/java/dev/renakoni/voicebox/model/voxcpm15/VoxNative.kt`、`app/src/main/java/dev/renakoni/voicebox/model/qwen3/QwenDevices.java` | 龙猫TTS 编写的最小 JNI 绑定 | AGPL-3.0-only | 为匹配预编译运行时导出的符号而保留上游包名与类名。 |
| Qwen3-TTS-0.6B Base 权重（`models/qwen3/`） | <https://github.com/QwenLM/Qwen3-TTS>（Apache-2.0）；权重来自 VoiceBag `qwen3-models-v1` | Apache-2.0 | Talker：`qwen-talker-0.6b-base-Q4_K_M.gguf`；Codec：部署名 `qwen-tokenizer-12hz-F32.gguf` 实为本地选择性 F16 转换版本（`tools/convert_qwen_codec_f16.py`）。 |
| VoxCPM 1.5 权重（`models/voxcpm/`） | <https://github.com/OpenBMB/VoxCPM>（模型提交 `300e4260b509066151d623dc9c0aa922cf82232b`，Apache-2.0）；经 VoxCPM.cpp（`e5b89534e379c79b923c9969b79c3858d140bedb`，Apache-2.0）转换 | Apache-2.0 | `official/q8-vae-f16.gguf`、`basic/decoder.bin + audio.cl`、`htp/velocity.onnx + time.f32/dt.f32`；运行时分发来自 VoiceBag `voxcpm15-runtime-v8`。 |
| VoxCPM.cpp | bluryar/VoxCPM.cpp 提交 `e5b89534e379c79b923c9969b79c3858d140bedb` | Apache-2.0 | 模型转换与推理核心；本地转换脚本在 VoiceBag 源码包中。 |
| ONNX Runtime | <https://github.com/microsoft/onnxruntime>（1.27.0 Android QNN 包） | MIT | `runtime/voxcpm/qnn/libonnxruntime-qnn.so`；NOTICE 见 `licenses/ONNXRuntime-NOTICE.txt`。 |
| ggml | <https://github.com/ggml-org/ggml> | MIT | 嵌入 `libvoicebox_voxcpm15.so`、`libqwen3_jni.so` 等；`licenses/GGML-LICENSE.txt`。 |
| Khronos OpenCL Headers | <https://github.com/KhronosGroup/OpenCL-Headers> | Apache-2.0 | `licenses/Khronos-OpenCL-LICENSE.txt`；源码包 `voxcpm15-runtime-v8-sources.zip` 内也附带 `third_party/CL/LICENSE`。 |
| qwentts | 随 qwen3-android / VoiceBox 分发 | MIT | 版权行为 `The omnivoice.cpp authors`；见 `licenses/qwentts-LICENSE.txt`。 |
| dr_wav（dr_libs） | 经 VoxCPM.cpp 嵌入 `libvoicebox_voxcpm15.so` | Public Domain / MIT-0 | 上游为双许可无署名要求实现；此处列明以方便审计与致谢。 |
| soxr（SoX Resampler） | VoiceBox 源码包 `third_party/soxr`（供 VoiceBox 使用，随 `qwen3-runtime-v7-sources.zip` 分发） | LGPL-2.1-or-later | 源码包内附 `soxr/LICENCE` 与 `COPYING.LGPL`；本仓库构建的 `libqwen3_jni.so` 为独立进程内动态加载组件，源码随包提供。 |
| cpp-httplib | `qwen3-runtime-v7-sources.zip` 内 `qwentts/vendor/cpp-httplib` | MIT（Copyright © 2017 yhirose） | 仅用于上游 `tts-server` 源码；本应用未使用其 HTTP 服务端功能，但源码随对应源码包附带。 |
| yyjson | `qwen3-runtime-v7-sources.zip` 内 `qwentts/vendor/yyjson` | MIT | 随上游 qwentts 源码包附带。 |
| ming-android OpenCL loader | `voxcpm15-runtime-v8-sources.zip` 内 `ming-android/native/cl_runtime.h` | 随 VoiceBag 源码包按 AGPL-3.0 归档 | 未见单独许可文件；作为 VoxCPM OpenCL 加载辅助头随对应源码包提供。 |
| Qualcomm QNN / Hexagon 运行库 | `runtime/voxcpm/qnn/libQnn*.so`、`libonnxruntime-qnn.so` | Qualcomm AI Stack License（专有，非开源） | 随包附 `licenses/Qualcomm-LICENSE.pdf`、`licenses/Qualcomm-NOTICE.txt`；不作为公开分发阻断项。 |

## 2. APK 内第三方依赖（按 Gradle 实际解析版本）

### 2.1 随服务端 / 客户端 APK 分发的模块（均为 Apache-2.0）

以下模块以未修改目标码形式打包，许可原文见 APK `assets/licenses/Apache-2.0.txt`：

- **AndroidX Activity**：`androidx.activity:activity:1.8.0`、`androidx.activity:activity-ktx:1.8.0`
- **AndroidX AppCompat**：`androidx.appcompat:appcompat:1.7.1`、`androidx.appcompat:appcompat-resources:1.7.1`
- **AndroidX Annotation**：`androidx.annotation:annotation:1.8.1`、`androidx.annotation:annotation-jvm:1.8.1`、`androidx.annotation:annotation-experimental:1.4.0`
- **AndroidX Arch Core**：`androidx.arch.core:core-common:2.2.0`、`androidx.arch.core:core-runtime:2.2.0`
- **AndroidX CardView / Collection / Concurrent / ConstraintLayout / CoordinatorLayout**：`androidx.cardview:cardview:1.0.0`、`androidx.collection:collection:1.1.0`、`androidx.collection:collection-ktx:1.1.0`、`androidx.concurrent:concurrent-futures:1.1.0`、`androidx.constraintlayout:constraintlayout:2.2.1`、`androidx.constraintlayout:constraintlayout-core:1.1.1`、`androidx.coordinatorlayout:coordinatorlayout:1.1.0`
- **AndroidX Core**：`androidx.core:core:1.13.1`、`androidx.core:core-ktx:1.13.1`
- **AndroidX CustomView / CursorAdapter / DrawerLayout / DynamicAnimation / DocumentFile**：`androidx.cursoradapter:cursoradapter:1.0.0`、`androidx.customview:customview:1.1.0`、`androidx.customview:customview-poolingcontainer:1.0.0`、`androidx.documentfile:documentfile:1.0.0`、`androidx.drawerlayout:drawerlayout:1.1.1`、`androidx.dynamicanimation:dynamicanimation:1.0.0`
- **AndroidX Emoji2**：`androidx.emoji2:emoji2:1.3.0`、`androidx.emoji2:emoji2-views-helper:1.3.0`
- **AndroidX Fragment / ViewBinding**：`androidx.fragment:fragment:1.6.2`、`androidx.fragment:fragment-ktx:1.6.2`、`androidx.databinding:viewbinding:8.7.3`
- **AndroidX Interpolator / Legacy / Loader / LocalBroadcastManager / Print / ProfileInstaller / ResourceInspection**：`androidx.interpolator:interpolator:1.0.0`、`androidx.legacy:legacy-support-core-utils:1.0.0`、`androidx.loader:loader:1.0.0`、`androidx.localbroadcastmanager:localbroadcastmanager:1.0.0`、`androidx.print:print:1.0.0`、`androidx.profileinstaller:profileinstaller:1.4.0`、`androidx.resourceinspection:resourceinspection-annotation:1.0.1`
- **AndroidX Lifecycle**：`androidx.lifecycle:lifecycle-common:2.6.2`、`androidx.lifecycle:lifecycle-livedata:2.6.2`、`androidx.lifecycle:lifecycle-livedata-core:2.6.2`、`androidx.lifecycle:lifecycle-livedata-core-ktx:2.6.2`、`androidx.lifecycle:lifecycle-process:2.6.2`、`androidx.lifecycle:lifecycle-runtime:2.6.2`、`androidx.lifecycle:lifecycle-runtime-ktx:2.6.2`、`androidx.lifecycle:lifecycle-viewmodel:2.6.2`、`androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2`、`androidx.lifecycle:lifecycle-viewmodel-savedstate:2.6.2`
- **AndroidX RecyclerView / SavedState / Startup / Tracing / Transition / VectorDrawable / ViewPager / VersionedParcelable**：`androidx.recyclerview:recyclerview:1.3.0`、`androidx.savedstate:savedstate:1.2.1`、`androidx.savedstate:savedstate-ktx:1.2.1`、`androidx.startup:startup-runtime:1.1.1`、`androidx.tracing:tracing:1.0.0`、`androidx.transition:transition:1.5.0`、`androidx.vectordrawable:vectordrawable:1.1.0`、`androidx.vectordrawable:vectordrawable-animated:1.1.0`、`androidx.versionedparcelable:versionedparcelable:1.1.1`、`androidx.viewpager:viewpager:1.0.0`、`androidx.viewpager2:viewpager2:1.0.0`
- **Google Material Components**：`com.google.android.material:material:1.12.0`（Apache-2.0）
- **Kotlin 与协程**：`org.jetbrains.kotlin:kotlin-stdlib:2.0.21`、`org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1`、`org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.8.1`、`org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1`（Apache-2.0）；`kotlinx-coroutines-bom:1.8.1` 与 `org.jetbrains.kotlin:kotlin-bom:1.8.22` 仅版本约束，无代码
- **Google / JetBrains 注解与并发**：`com.google.guava:listenablefuture:1.0`、`com.google.errorprone:error_prone_annotations:2.15.0`、`org.jetbrains:annotations:23.0.0`（Apache-2.0）
- **界面图标素材**：部分矢量图标路径来自 Google Material Design Icons（Apache-2.0，Copyright Google LLC），已做简化/改绘并随应用使用

> 说明：`androidx.databinding:viewbinding:8.7.3`、`androidx.constraintlayout` 等为构建/运行依赖；每个模块的完整许可文本均为 Apache License 2.0，已随 APK `assets/licenses/Apache-2.0.txt` 分发。

### 2.2 仅构建、转换或测试使用（不随 APK 分发）

| 组件 | 版本 / 用途 | 许可证 | 说明 |
| --- | --- | --- | --- |
| JUnit 4 | `junit:junit:4.13.2`，单元测试 | Eclipse Public License 1.0 | 不随 APK 分发 |
| Hamcrest Core | `org.hamcrest:hamcrest-core:1.3`，JUnit 依赖 | BSD-3-Clause | 不随 APK 分发 |
| org.json | `org.json:json:20240303`，单元测试 | Public Domain（Maven POM 声明） | 不随 APK 分发 |
| Gradle Wrapper | Gradle 8.9 | Apache-2.0 | 构建工具，不随 APK 分发 |
| Android Gradle Plugin | 8.7.3 | Apache-2.0 | 构建工具，不随 APK 分发 |
| Kotlin Gradle Plugin | 2.0.21 | Apache-2.0 | 构建工具，不随 APK 分发 |
| NumPy | `tools/convert_qwen_codec_f16.py` 等转换脚本 | BSD-3-Clause | 一次性权重转换工具，不随 APK 分发 |
| Android SDK / Build Tools / NDK | 编译环境 | Android SDK Terms / Apache-2.0（NDK 部分） | 不随 APK 分发 |
| JDK 21 | 编译运行环境 | GPLv2 + Classpath Exception | 不随 APK 分发 |

## 3. 构建与许可清单维护

- 构建顺序：`pwsh tools\fetch_compliance_sources.ps1` → `pwsh tools\build_pack.ps1` → `pwsh tools\verify_pack.ps1` → `pwsh tools\release.ps1 -SkipPacks`。
- `tools/build_pack.ps1` 会把 `licenses/`、`sources/`、`NOTICE.txt` 写入离线包并计入 `manifest.json`；`tools/verify_pack.ps1` 校验必需项与哈希。
- 通过 Gradle 更新依赖后应重新核对 2.1/2.2 的模块与版本；新增/升级任何第三方组件、模型或原生运行时，须同步更新本文件、`LICENSE`/许可文本、APK `assets/licenses/` 与离线包 `licenses/`、`sources/`、`NOTICE.txt`。
- 本文件同步复制为 APK 内 `assets/licenses/THIRD_PARTY_NOTICES.md`；项目许可证同步复制为 `assets/licenses/MITNC-1.0.txt`，`assets/licenses/AGPL-3.0.txt` 供 VoiceBag / VoiceBox 等第三方模块引用。