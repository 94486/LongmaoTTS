# 龙猫TTS（LongmaoTTS）

Android 端离线声音克隆 TTS，当前版本 **v0.9.2**，仅提供骁龙方案（`com.longmao.tts`）。

一个统一离线包同时包含两个引擎，导入一次后可在合成页自由切换：

- **极速档 · ZipVoice‑Distill**（sherpa‑onnx 2.0.4 · ONNX Runtime CPU · int8）：出声快，支持语速调节，参考原文必填；流式播放为文本块级，只在完整句子边界把首块缩短到第一句，不在句中硬切。
- **高质量档 · Qwen3‑TTS‑0.6B**（qwen3‑android ggml 运行时 · Talker Q4_K_M + 12 Hz Codec F32）：更贴近原声，参考原文可选（留空走音色特征模式，填写走完整上下文克隆），支持 seed、高级采样参数、语种自动识别与原生分片级流式播放（边生成边播），不支持语速调节。v0.9.2 缓存参考音频 ICL 编码并修复缓存命中悬垂，Talker KV Cache 2048，CPU 线程保持上游 `hardware_concurrency()/2` 策略（6 核骁龙平板 3 线程最优）。真机热态 RTF 0.75–0.96、首音 0.86 s；冷态首次合成需一次性构建参考音频快照（约 5.4 s，整体 RTF≈1.2）。

## 交付物（dist/）

| 文件 | 说明 |
| --- | --- |
| `longmao-tts-snapdragon-0.9.2-debug.apk` | 骁龙版 App（仅 arm64‑v8a，debug 签名；ZipVoice + Qwen3 双引擎，含系统 TTS 服务） |
| `longmao-tts-snapdragon-pack-v5.zip` | 统一离线包（极速档 + 高质量档；F32 Codec + runtime v9，含 Vulkan / Hexagon HTP 加速库） |
| `SHA256SUMS.txt` | 以上两个文件的 SHA‑256 |

APK 约 20 MB，模型全部放在离线包中；在 App「离线包」页导入一次 zip 即可。

## 安装与使用

1. 安装 `longmao-tts-snapdragon-0.9.2-debug.apk`。
2. 把 `longmao-tts-snapdragon-pack-v5.zip` 传到设备，打开 App →「离线包」页 →「导入离线包 (.zip)」。
   导入会校验方案、清单、逐文件大小与 SHA‑256，全部通过后才原子替换旧模型；失败不动原有模型，并给出中文原因。
3. 导入后自动铺示例音色（「示例音色 · 康康」），并把合成页切到可用的引擎。
4. 「音色」页：导入本地音频（mp3/m4a/wav/flac/ogg 等，经 MediaCodec 解码为 24 kHz 单声道）或直接录音（最长 20 秒）；每个音色可填名称、参考原文、性别、语言、风格，并给出质量评估与引擎适配状态（有原文且音频 ≥ 1.2 秒 → 两个引擎都可用；无原文 → 仅高质量档可用）。
5. 「合成」页：选音色 → 选引擎 → 输入文字 → 开始合成。极速档可调语速 0.7–1.3×；边生成边播，首片音频到达后进度卡出现流式播放条（可暂停/继续，不可拖动），播完剩余缓冲后自动展示结果卡，可重播/拖动、保存 WAV、分享。Qwen3 可点「高级参数」设置 seed、Talker/Subtalker 采样参数与最大生成长度；结果卡与 `LongmaoPerf` 日志给出首音耗时与后端。
   「离线包」页的「运行设置」可调极速档线程数：2 / 3 / 4 / 6（默认 4）。
6. **被系统和其它应用调用（系统 TTS 引擎）**：「离线包」页的「系统 TTS 引擎」卡片会显示系统是否已识别本应用、当前是否为系统默认引擎，以及可用音色数量；点「系统 TTS 设置」可跳到系统「文字转语音输出 / TTS」把首选引擎设为「龙猫TTS 骁龙版」，点「测试系统朗读」会用标准 `android.speech.tts.TextToSpeech` 显式绑定本应用并朗读一句话，验证外部调用链路。其它应用用标准 `TextToSpeech` 调用（显式指定引擎包名 `com.longmao.tts`，Android 11+ 客户端需在 manifest 的 `<queries>` 声明 `android.intent.action.TTS_SERVICE`）。系统音色列表按「音色 · 引擎档位 · 语种」暴露：极速档支持中文/英语，Qwen3 档支持多语种；同一音色同时支持两档时，系统 TTS 默认音色优先取高质量档 Qwen3（热态更快、朗读更自然）；语速由系统 `setSpeechRate` 映射到 ZipVoice 的 0.7–1.3×，Qwen3 暂不响应语速。系统 TTS 走 `SynthService` 流式回调，边生成边回传 PCM16 给系统，`onStop` 取消当前合成。

### 加速与回退

- Qwen3 的 Talker 固定在 CPU；Codec F32 依次尝试 `Vulkan0+HTP0` → `Vulkan0` → CPU，自动回退；CPU 支持 dotprod+i8mm 时使用 int8mm 内核。
- 高质量档加速方式在加载时探测决定（`QwenDevices.probe(true/false)`），探测失败自动逐级回退，不提供手动开关。加速库仅在 Android 12（API 31）及以上尝试；HTP 仅当包内存在 `libggml-htp-v*.so` 时才探测。每个进程只能加载一种 JNI 运行库（cpu 或 accelerated）。
- 本机骁龙平板（SM8650Q / Android 16）真机复测：补齐 `<uses-native-library android:name="libcdsprpc.so" android:required="false"/>` 后 **HTP 已可用**，日志为 `HTP probe: available`、`Qwen codec device candidates=[Vulkan0+HTP0, Vulkan0]`、`DAC backend: HTP0`、`backend='Talker CPU · 编解码 Vulkan + Hexagon · i8mm'`（HTP0 30 matmuls / Vulkan0 85 matmuls），仍保留失败自动回退。修复前根因是 `targetSdk 35` 未声明该库，导致 ggml-hexagon 的 `dlopen("libcdsprpc.so")` 报 `library not found`，探针在调用任何 FastRPC API 前就失败。
- 实测 100 字两段（含标点停顿）热态：`firstPcmMs=851 ms`、`elapsedMs=15286`、`audioMs=20060`、整体 `rtf=0.76`；首块 RTF `0.721`、次块 `1.005`。冷态同文本 `firstPcmMs=5965 ms`、`rtf=1.03`（首次 codec 参考快照构建约 5 s）。
- 页面会读取 `Build.SOC_MANUFACTURER`（API 31+），检测到联发科芯片时给出非骁龙提示。

### v0.9.2 变更

- **Qwen3 Codec 回退 F32**：Q4_K_M Codec 在骁龙 Adreno Vulkan 上建管线时 shader link 失败（SIGABRT）；改回 `qwen-tokenizer-12hz-F32.gguf`（`b16b9555…5f3d`），Talker 仍为 Q4_K_M。
- **runtime v9（ICL 缓存修复 + KV 2048，线程保持上游策略）**：
  - `tools/qwen_runtime/prepare_runtime_v9.ps1` 在三个 `libqwen3_jni.so` 中把 Talker KV 初始化常量 4096 → 2048。
  - 修复 `qwen3_jni_cached.cpp` 中 `find_voice_ref` 的 `shared_ptr` 悬垂引用：原来 `const auto & entry = *it` 在 `erase(it)` 后失效，缓存对象析构把 `ref_T` 清零，导致同进程二次合成报 `--ref-text requires --ref-wav or --ref-rvq`。改为按值拷贝后再移动；热态可复用 ICL 编码与 codec 快照。
  - 线程保持上游 `hardware_concurrency()/2`：6 核骁龙平板实测 3 线程热态 RTF 0.78、4 线程 0.82、5 线程 1.16、6 线程 1.7（TalkerDecode 16 ms → 48 ms/frame），因此撤销线程补丁。
  - 骁龙离线包为 **pack-v5 / 2.2.0（minAppVersionCode 19）**，`libqwen3_checkpoint.so` 为修复版 `decae723…8769`。
- **流式分段修复**：`TextChunker.splitStreamingDetailed` 只在完整句子边界缩短首块；整段能放进 72 字但含多句且超过 32 字的文本也在第一句后断开，单句保持整块，不再按 32 字硬切句中碎片。
- **QwenEngine 状态读取去锁**：`loadedKeyOrNull / backendLabel / isLoaded / accelerationSummary / lastLoadMs` 改为 `@Volatile`。
- **清理**：移除多方案（flavor / 离线包 / 校验脚本）分支，仅保留骁龙方案；`Plan` 固定为骁龙。
- **系统 TTS**：`LongmaoTextToSpeechService` 补齐 `CATEGORY_DEFAULT` 声明，`AndroidManifest.xml` 增加 `<queries>`（TTS_SERVICE）与 `<uses-native-library libcdsprpc.so>`；新增 `SystemTtsSetup` 与「离线包」页「系统 TTS 引擎」卡片（系统识别状态、默认引擎、可用音色数、跳转系统设置、系统朗读自检）。真机验证：服务注册 `isDefault=true`；卡片显示已识别/系统默认/3 个可用音色；「系统 TTS 设置」可打开 `TextToSpeechSettingsActivity`；自检日志 `Longmao system TTS service created; voices=39` → `system TTS self-test: 系统朗读完成`（默认音色为 Qwen3 高质量档）。
- **验证**：骁龙单测通过；单 APK + pack-v5 已重建并通过 `verify_pack.ps1`；骁龙平板实测 F32 稳定，冷态 `rtf=1.20 / firstPcmMs=8.08 s`，热态 90 字 `rtf=0.75 / firstPcmMs=868 ms`，270 字多块热态 `rtf=0.96 / firstPcmMs=0.87 s`。
- **质量加固（本轮）**：
  - minSdk 26 的 API 29 兼容修复：`AudioDecoder` 输出格式通道数读取与 `QwenLanguageDetector` 在旧系统走安全分支；`windowLightNavigationBar` 移入 `values-v27`，Lint 错误清零。
  - 离线包导入互斥（`PackManager.isBusy` + `ReentrantLock`），`current→old / staging→current` 中断后启动自动恢复 `.old`；导入后若 runtime `.so` 指纹变化提示重启 App。
  - `PackManager.installed()` 内存缓存；音色页搜索防抖、元数据/文件存在性/占用空间读取与试听/复制/删除移出主线程。
  - 录音/导入音频改经 `cacheDir/pending_audio` 临时 WAV 路径传递，避免大 `FloatArray` 进入 Fragment arguments/result Bundle。
  - 内置示例音色禁止删除且按版本只铺一次；旋转/视图销毁时明确取消合成与流式播放并清理状态。
  - 单次合成文本上限 2000 字；流式播放去掉重复 PCM 拷贝；`StreamingPlayer`/`AudioPlayer` 由工作线程自行释放 `AudioTrack`，`AudioPlayer` 接入音频焦点。

## 离线包规范（format 1）

公共字段：`format=1`、`packId="longmao-tts-offline"`、`packType`（统一包 `full`；旧版单档 `zipvoice` / `qwen3` 兼容）、`plan="snapdragon"`、`version>0`、`engines`（`full` 需同时含 `zipvoice` 与 `qwen3`）、`files:[{path,size,sha256}]`；可选 `versionName / minAppVersionCode / displayName / description / createdAt / defaultThreads`。

```
longmao-tts-snapdragon-pack-v5.zip
├── manifest.json (packType=full, plan=snapdragon, engines=[zipvoice, qwen3])
├── NOTICE.txt
├── models/zipvoice/{encoder.int8.onnx, decoder.int8.onnx, vocos_24khz.onnx, tokens.txt, lexicon.txt, espeak-ng-data/**}
├── models/qwen3/{qwen-talker-0.6b-base-Q4_K_M.gguf, qwen-tokenizer-12hz-F32.gguf}
├── runtime/{libqwen3_checkpoint.so, libqwen3_cpu_features.so, cpu/libqwen3_jni.so, accelerated/**}（v9）
├── licenses/{ggml,Qwen3-TTS,qwentts,VoiceBox}-LICENSE.txt
└── voices/demo/{ref.wav, voice.json}
```

App 侧限制：路径禁止绝对路径、`..`、反斜杠、冒号、双斜杠；zip 内除 `manifest.json` 外不得有清单外文件；逐文件 size + SHA‑256 校验通过后才启用。安装目录 `filesDir/models/current/`（`receipt.json` 记录 manifest、导入时间、zip 名称与大小）；「校验」可随时重算全部文件哈希。导入前按清单解压大小动态检查可用空间（约需解压体积 + 临时 zip + 128 MB 余量）。

运行时基于预编译的 `qwen3-android` 动态库，按 JNI 约定最小自写绑定（`com.qwen3.android.Engine`、`dev.renakoni.voicebox.model.qwen3.QwenDevices`）；本地补丁源码位于 `tools/qwen_runtime/`，原生库包含 VoiceBox（AGPL‑3.0）补丁，许可文件已随包附带，**对外公开分发时需遵守 AGPL‑3.0 义务，或从源码重建原生库替换**。

## 源码结构

```
app/src/main/java/
├── com/longmao/tts/
│   ├── App.kt                   Application + AppGraph
│   ├── core/                    WavIo / AudioMath / AudioAnalyzer / TextChunker / Fmt / Prefs / Plan
│   ├── pack/                    PackManifest（full / zipvoice / qwen3 清单）/ PackManager（单目录导入、校验、卸载）
│   ├── voice/                   VoiceProfile / VoiceStore / VoiceCompat（按已装引擎计算可用状态）
│   ├── tts/                     TtsEngine（ZipVoice）/ QwenEngine（Qwen3）/ QwenOptions / QwenAccel / QwenLanguageDetector / SystemTts / LongmaoTextToSpeechService / SynthService
│   ├── audio/                   AudioPlayer / StreamingPlayer（边生成边播）/ VoiceRecorder / AudioDecoder
│   └── ui/                      MainActivity + Studio / Voices / Pack 页 + 5 个 BottomSheet（含 QwenAdvancedSheet）
├── com/qwen3/android/Engine.java                              Qwen3 JNI 最小绑定
└── dev/renakoni/voicebox/model/qwen3/QwenDevices.java         加速探针（包名与原生符号固定）
```

关键实现点：

- **ZipVoice**：`TtsEngine` 用 `OfflineTts(null as AssetManager?, cfg)` 走原生 `newFromFile` 加载绝对路径；`numSteps=5`、ZipVoice 参数 `(0.1, 0.5, 0.1, 1.0)`。线程数变更或导入新包后自动重载。
- **Qwen3**：`QwenEngine` 加载顺序 `libqwen3_cpu_features.so` →（预置 `GGML_VK_CACHE_DIR` 与 HTP 环境变量）→ `libqwen3_jni.so`（cpu 或 accelerated[/int8mm]）→ `libqwen3_checkpoint.so`；`Engine.open(talker, codec, "CPU", codecDevice)`；`synthesizeConfigured` 传入 `QwenOptions`（默认 temp 0.9 / top_k 50 / top_p 1.0 / rep 1.05，subtalker 同，max_new_tokens 2048，seed -1 随机）。HTP 通过 `GGML_HEXAGON_LIBHTP_DIR / GGML_HEXAGON_DEVICES=HTP0 / GGML_ENABLE_HEXAGON=1` 环境变量开启，Vulkan 缓存目录为 `cacheDir`。`libqwen3_checkpoint.so` 在带参考原文时缓存 `qt_extract_voice_ref` 结果（最多 8 个音色，按 PCM 哈希命中）并向运行时传 `ref_spk_emb/ref_codes`；`max_new_tokens` 会按 2048 KV 上下文自动收紧。
- **Qwen3 运行时补丁**：`tools/qwen_runtime/prepare_runtime_v9.ps1` 从 stock v7 复制出 v9，精确替换三个 `libqwen3_jni.so` 中的 Talker KV 4096→2048（修改前后 SHA‑256 校验），再用 `qwen3_jni_cached.cpp` + `checkpoint_rows.cpp` 重编 `libqwen3_checkpoint.so`。
- **合成流水线**：`SynthService.synthesize(..., engineId, stream, onAudio, onFirstAudio)` 按引擎路由并支持流式分片。ZipVoice 按 72 字分块（流式时首块按完整句子缩短），Qwen3 按 96 字分块；块间按切点类型插入静音（段落 360 ms / 句末 220 ms / 逗号 90 ms / 硬切 60 ms），支持取消；Qwen3 先用系统语言识别（失败退书写系统判断），参考原文与目标语种不同则清空参考原文。
- **音色管理**：一音色一目录（`ref.wav` + `meta.json`）；支持导入、录音、编辑、替换/重录、试听、复制、删除、快速切换；参考音频统一 24 kHz 单声道 16‑bit WAV（去首尾静音、截到 15 秒）。极速档要求原文，高质量档原文选填。

## 构建

环境：JDK 21、Android SDK（platform android‑35、build-tools 36.0.0）、Gradle 8.9（wrapper）、AGP 8.7.3、Kotlin 2.0.21。构建前设置 `JAVA_HOME` 与 `ANDROID_HOME` 环境变量。

```powershell
$env:JAVA_HOME="<JDK 21 路径>"; $env:ANDROID_HOME="<Android SDK 路径>"
# 单元测试 + 骁龙 debug APK
.\gradlew.bat :app:testSnapdragonDebugUnitTest :app:assembleSnapdragonDebug

# 下载并校验 Qwen3 运行时与权重（首次构建/离线包前需要，可断点续传）
pwsh tools\fetch_qwen.ps1
# 单独重建优化运行时 v9（ICL 缓存修复 + KV 2048），校验补丁前后哈希
pwsh tools\qwen_runtime\prepare_runtime_v9.ps1
# 一键发布：单测 + APK + 骁龙统一离线包 + 独立校验 + SHA256SUMS.txt
pwsh tools\release.ps1
# 也可分步执行：
#   pwsh tools\build_pack.ps1   骁龙统一包（.cache\zipvoice、.cache\qwen3、.cache\demo_voice）
#   pwsh tools\verify_pack.ps1  独立校验 dist 下骁龙统一包
```

单测覆盖：WAV 读写 / 重采样 / 去静音 / 拼接（含按块独立静音）、音频质量评估、原文检查、文本分块与流式首块切分（段落/标点/英文句号/缩写/小数/域名/右引号合并、切点边界类型与停顿预期）、离线包清单解析与安全校验（统一包 / 旧单档 / Q4_K_M 必需文件 / 旧 F32 包拒绝）、已装引擎下的音色适配状态、Qwen 文本语种识别与原文选择、Qwen 高级参数解析与校验、Qwen HTP 版本解析与平台摘要、骁龙线程档位与回落规则、系统 TTS 语种匹配/PCM16 编码/语速映射/音色重名。

## 已知限制

- **真机覆盖**：骁龙平板（SM8650Q / Android 16）已验证 HTP0 可用（Vulkan0+HTP0）、F32 Codec 稳定性、ICL 缓存热态命中、KV 2048 多块合成与冷/热 RTF；系统 TTS 卡片、跳转系统设置、系统默认引擎切换与语音自检已实测通过（自检冷态 14.8 s、热态首音 842 ms/5.1 s 音频）。其余 TalkBack 与长文本听感按 [`docs/device-test-plan.md`](docs/device-test-plan.md) 继续验证。日志 tag：`LongmaoPerf LongmaoQwen LongmaoLang LongmaoSystemTts QwenNative`。
- **系统 TTS 限制**：外部应用通过系统 `TextToSpeech` 调用前需在 App 内导入离线包并准备可用音色；系统 TTS 的 `setPitch` 不生效，Qwen3 暂不响应系统语速；`onGetVoices` 在每次绑定时按当前离线包与音色实时生成，导入新包/新建音色后需要让客户端重新初始化 TTS 才能刷新音色列表。
- APK 为 debug 签名；正式分发需配置 release keystore。音色库位于 `filesDir/voices`，覆盖安装保留；离线包方案不匹配会清掉旧模型目录。
- Qwen3 运行时为预编译库，同进程只能加载一种 JNI 库：固定走 accelerated（API < 31 或探测失败时回退到非 int8mm 库 / CPU 设备，不能退回加载 cpu 库）。
- 流式播放当前为会话级实现：合成过程中只支持暂停/继续，不支持拖动；AudioTrack 失败时自动退回“合成完成后播结果卡”；ZipVoice 为文本块级流式（单句短文本首块即整块），Qwen3 为原生分片级流式。按设计不提供“仅 Vulkan / 仅 CPU”加速开关，后端完全由加载时探测自动选择与回退。
- Qwen3 常驻内存约 1.3 GB 权重 + 运行时开销，已做切换引擎互斥释放与系统低内存释放。
- 示例音色为系统中文语音合成生成的播报音色，仅用于首次体验，不可删除；`test_wavs/` 中的原始样例未打进离线包。
- 单次合成文本上限 2000 字（超出会提示分段），避免超长文本 PCM 峰值过高；旋转/视图重建会停止当前合成与流式播放，需要重新发起；导入含不同 runtime 组件的离线包后需重启 App 才能加载新原生库。
- GitHub 公开仓库不发布 Release/Tag，上传前需核查并清理本地路径、设备序列号与截图等隐私内容。