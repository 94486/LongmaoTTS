# 龙猫TTS 历史测试方案与记录（v1.0.0 基线）

> 本文档保存 v1.0.0 / v7 离线包时期的测试设备、准备命令与 T0–T7 用例原文，仅用于历史审计。
> 当前版本（v1.2.0，双端 APK + 离线包 v8 + 局域网共享）的验证记录与测试步骤见 [`device-test-plan.md`](device-test-plan.md)。
> 文中 CosyVoice3、v6/v7 离线包、Qwen3 默认主引擎等描述均已过期，不代表当前实现。

---
## 1. 测试设备与产物

| 设备 | 序列号 | 系统 / 芯片 | 安装 APK | 离线包 |
| --- | --- | --- | --- | --- |
| 骁龙平板 | `<SNAPDRAGON_SERIAL>` | Android 16 / 8 GB（6 可见核） | `longmao-tts-snapdragon-1.0.0-debug.apk` | 默认发布包 `longmao-tts-snapdragon-pack-v7.zip`（T4g 重建并已正式重新导入，默认主引擎 Qwen3）；`longmao-tts-snapdragon-pack-v6.zip` 保留作回退 |

- 包名 `com.longmao.tts`。
- **v1.0.0 基线**：统一离线包 `snapdragon-pack-v7.zip`（manifest `version=7` / `3.1.0` / `minAppVersionCode=20`，Qwen3-TTS-0.6B 为默认主引擎 + CosyVoice3-0.5B 备用）。包内 `speech_tokenizer_v3.onnx` 为 INT8 weight-only、Qwen Codec 为选择性 F16（部署名仍为 `qwen-tokenizer-12hz-F32.gguf`），Qwen runtime v9（ICL 缓存含悬垂修复 + KV 2048 + 参考尾部 0.5 s 静音修复），Cosy 原生运行时含固定容量 1152 帧与 `requestStop`；默认包压缩约 3.02 GiB / 解压约 3.29 GiB。旧 `pack-v5`/`zipvoice` 包会被拒绝并给出中文原因。
- **回退包（保留，不列入默认发布项）**：`longmao-tts-snapdragon-pack-v6.zip`（3968.5 MiB，Qwen Codec F32 + FP32 特征模型，manifest `version=6`）；如 v7 出现异常，可在「离线包」页重新导入 v6 恢复。
- **本轮收尾改动（v7 转正后）**：合成页默认主引擎与回退顺序改为 Qwen3；`Prefs` 默认 `synth_engine=qwen3`；「离线包」页运行设置新增「自动 · N 线程」（按 CPU 拓扑取性能核数−1，6 核 5 性能核→4、满血 8 Gen 3→5、全大核→6，手动档位 2/3/4/6）；`LongmaoPerf` 的 Qwen3 行追加 `cold/libsMs/openMs/openAttempts/switchMs/prepMs/firstCallMs/firstChunkMs/firstPcmMs/firstPcmTotalMs` 与 `pcmChunks/pcmFrames/pcmMaxGapMs/pcmMaxGapAtMs`。
- **T4g 真机修复**：Qwen ICL 参考音频尾部补 0.5 s 静音（消除开头渗音）；`StreamingPlayer` 缓冲 800 ms + `URGENT_AUDIO` 播放线程优先级；Cosy 运行时 `requestStop` + `CosyEngine` 看门狗（35 s OpenCL / 90 s CPU 回退首 PCM 超时、用户取消）与超时重开会话；释放 Qwen 后 GC 再加载 Cosy。
- **T4h 流式加固**：`StreamingPlayer` 按引擎配置缓冲（Qwen3 **1500 ms** / CosyVoice3 800 ms），并改为先写首块再 `play()` 消除启动 underrun；`QwenEngine` 增加 30 s 无 PCM 看门狗（连续无输出时标记超时，由原生在下一个 AR 步取消）；最终 APK 重建为 `b67b0138…5d76`，T4h 真机回归见下方专节。
- 按用户要求**不依赖截屏**：证据使用页面文字状态、`adb logcat`、生成的 WAV、`SHA256SUMS.txt` 与 `dumpsys`。
- 文档中的设备序列号统一用占位符表示，实际测试时替换为本机 `adb devices` 显示的序列号，不要把真实序列号写回仓库。

## 2. 测试前准备

```powershell
$adb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
$root = (Resolve-Path .).Path
$serial = "<SNAPDRAGON_SERIAL>"
& $adb devices -l

# 核对 APK 哈希与 dist\SHA256SUMS.txt 一致
Get-FileHash (Join-Path $root "dist\longmao-tts-snapdragon-1.0.0-debug.apk") -Algorithm SHA256

# 安装
& $adb -s $serial install -r (Join-Path $root "dist\longmao-tts-snapdragon-1.0.0-debug.apk")

# 清空旧日志并开始采集（另开一个终端保持运行）
& $adb -s $serial logcat -c
& $adb -s $serial logcat -v time -s LongmaoPerf:V LongmaoQwen:V LongmaoLang:V LongmaoSystemTts:V QwenNative:V *:S |
  Tee-Object -FilePath (Join-Path $root "logs\snapdragon-v1.0.0.log")
```

- `LongmaoPerf` 每次合成都输出：`engine`、`chunks`、`stream`、`gapsMs`、`loadMs`、`firstPcmMs`、`elapsedMs`、`audioMs`、`rtf`、`backend`（Qwen3，并追加 `cold/libsMs/openMs/openAttempts/switchMs/prepMs/firstCallMs/firstChunkMs/firstPcmMs/firstPcmTotalMs`）或 `mode` / `threads`（CosyVoice3，如 `opencl` / `stream-cpu`）。
- `gapsMs` 为块间插入静音序列，例如 `360/220/90`，用于核对标点停顿类型是否命中。
- 系统 TTS 日志看 `LongmaoSystemTts`。

## 3. 用例

### T0 安装、升级与离线包（P0）

1. 覆盖安装 v1.0.0，确认原有音色、当前音色、阅读书架/进度保留；已导入的离线包（v6 或 v7）应显示「已就绪」，默认引擎为 Qwen3。
2. 若设备未导入过离线包，导入默认 `snapdragon-pack-v7.zip`，确认一次导入成功、离线包页引擎为 Qwen3 + CosyVoice3；另选旧 `snapdragon-pack-v5.zip`（旧 ZipVoice 统一包）应被明确拒绝并提示旧版离线包不再支持，当前已装离线包不受影响。
3. 进入「音色」页确认旧音色预览/适配状态正常；打开「离线包」页确认 CosyVoice 线程默认选中「自动 · N 线程」（本机应显示 6 核性能核 5 个 → 自动 4 线程），可切到手动 2/3/4/6 再切回自动。

通过标准：不闪退；默认 v7 离线包导入/已安装状态正常，旧 pack-v5 被拒绝；音色列表、当前音色与阅读进度保留；线程「自动」不把手动值写回偏好。

### T1 录音新建音色（P0，流程回归）

1. 「音色」页点「录音新建」→ 选一个范本（可点「换一句」）。
2. 点「开始录音」→ 朗读 3–10 秒 → 点「停止录音」。
3. 点「试听录音」→ 点「使用这段」。
4. 检查新建音色编辑页：原文自动带入、名称自动生成（我的音色 / 我的音色 2…）、波形与质量评估可见。
5. 点保存。
6. 追加负例：录不足 1.2 秒或拒绝麦克风权限时的提示。

通过标准：没有新增必填项或额外弹窗；保存后新音色置顶，若此前无可用当前音色则自动设为当前；原文与朗读文本一致。

### T2 导入音频新建音色（P0）

准备 3–10 秒清晰人声：`mp3/m4a/wav` 各一个。

1. 「音色」页点「导入音频新建」→ 选文件 → 等待解析。
2. 检查显示 24 kHz 单声道、时长、波形、质量评估、自动名称。
3. 不填原文直接看适配状态（应显示 Qwen3 可用、CosyVoice3 缺原文），保存后是否自动设为当前；再编辑填入原文，双引擎均应变为可用。
4. 试听、换音频、重录、删除分别过一遍。

通过标准：解析不闪退；自动名称去重正确；适配状态与实际引擎一致；保存后可用性判断正确。

### T3 标点感知停顿（P0）

在「合成」页分别输入以下 4 段文本，跑 **CosyVoice3、Qwen3**；每段在日志中核对 `gapsMs` 并主观听感确认停顿层次：

| 编号 | 输入文本 | 预期日志 `gapsMs` | 听感预期 |
| --- | --- | --- | --- |
| P1 段落 | `第一段朗读测试。\n第二段朗读测试。` | `360` | 两段之间有明确换段停顿，明显长于句号 |
| P2 句末 | `清晨的阳光照进窗户，屋里亮了起来。傍晚的时候我们沿着湖边慢慢散步，看见天边的云被晚霞染成了橘红色，远处的山也慢慢暗了下来，湖面上泛起层层波纹，大家都在开心地拍照。夜里我们回到家里，还在回味今天的风景。`（三句共 100 字） | CosyVoice3 `220`；Qwen3 `220` | 句间停顿自然，不拖沓 |
| P3 逗号 | `今天早上我起得很早，洗漱完以后先去楼下买了一份热腾腾的早饭，然后沿着河边慢慢走到公园，坐在长椅上看着来来往往的人群和湖面上游来游去的水鸟，听着树叶沙沙作响，喝着温热的豆浆慢慢发呆，心里觉得特别平静。`（99 字） | CosyVoice3 流式/非流式 `90`；Qwen3 `90` | 逗号处停顿比句号短，不机械等长 |
| P4 硬切 | 120 个无标点汉字（`测` 重复 120 次） | CosyVoice3 流式/非流式 `60`；Qwen3 `60` | 硬切处停顿最短，不出现突兀长静音 |

通过标准：
- `gapsMs` 与预期边界类型一致（360 / 220 / 90 / 60）。
- 段落 > 句末 > 逗号 > 硬切，主观听感层次清楚；若某档明显过快/过慢，记录建议值，回到 `SpeechPauses` 常量微调。
- 流式与非流式结果一致，无明显爆音/截断。

> 说明：模型自身在句尾已有一定收束静音，日志中的 `gapsMs` 只是额外拼接的静音；以实际听感为准，不只看数值。

### T4 流畅度与性能（P1）

统一准备两段测试文本：约 120 字（含段落+句号+逗号）与约 400 字（多段）。每项热态重复 2 次，取第 2 次数据。

1. **CosyVoice3 线程档位**：依次切 2 / 3 / 4 / 6 线程，记录 `threads / loadMs / firstPcmMs / elapsedMs / audioMs / rtf / gapsMs`；确认默认 4 线程是否仍最优。
2. **Qwen3**：
   - 记录 `LongmaoQwen` 加速探测结论与 `LongmaoPerf` 的 `backend`（关注 `vulkan` / `htp` / `int8` / `i8mm` 实际值）。
   - 有原文 / 无原文各测一次；记录同样字段与 `lang`、`seed`。
   - 切引擎时确认释放另一方内存、不闪退。
3. **流式**：观察首片出现时间、进度条推进、暂停/继续、取消合成、合成完成切入结果卡；长文本若因块间生成慢于播放出现等待/断音，记录发生在第几块和 `elapsedMs`。
4. **结果卡**：重播、拖动、保存 WAV、分享；核对音频时长与 `audioMs` 基本一致。

通过标准：无崩溃/无 ANR；流式可暂停继续和取消；首音延迟、RTF 与后端如实记录；长文如出现等待须标注具体场景。记录 CosyVoice3 各后端（`opencl` / `stream-cpu`）与 Qwen3 的实测 RTF、首音延迟；Qwen3 历史基线为免原文 0.74–0.78。

### T4c 骁龙 Qwen3 优化专项（v1.0.0 更新，P1）

> 2026-12-24 状态：第 1/2/3/5/6 项已由 T4e（v6）与 T4d（v7）日志覆盖（F32/v7 F16 均走 `Vulkan0+HTP0`、ICL 缓存 hit、KV=2048 clamp、预缓冲无 underrun）；第 4 项线程结论保持 3 线程；`max_new_tokens=4096` 高级参数与 ≥500 字超长原文的中文提示未单独重测。

前置：已导入 `snapdragon-pack-v6.zip`（F32 Codec + runtime v9），使用同一个已填参考原文的音色。日志需同时开启 `QwenNative`。测试前先清理后台（`adb shell am kill-all` 并停掉无关应用），确保 8 GB 平板有足够内存。

1. **F32 Codec 加载与稳定性**
   - 冷启动 Qwen3 合成一段 50–100 字文本：确认无 shader link / `vk::createComputePipeline` 崩溃，记录 `LongmaoQwen`、`LongmaoPerf` 的加载耗时、`backend`、`firstPcmMs / elapsedMs / audioMs / rtf`。
   - 保存 WAV 并主观确认音质正常（无爆音/截断）；确认不再加载 Q4_K_M Codec。
2. **ICL 编码缓存**
   - 合成 ≥ 220 字文本（Qwen3 按 96 字分块，至少 3 块），日志中应看到首次 `[Qwen3] voice ref cached: ref_T=...`，后续块为 `[Qwen3] voice ref cache hit: ...`；同进程内再次合成应直接 hit。
   - 对比同一音色「有原文（ICL，走缓存）」与「无原文（x_vector，走 speaker cache）」：记录首块与后续块 `firstPcmMs/elapsedMs/rtf`，确认首块与后续块延迟差距缩小、无串音/音色漂移。
   - 切换引擎或 App 重启后缓存应清空，首次再次出现 `cached`。
3. **KV Cache 2048 与安全收紧**
   - 使用默认 `max_new_tokens=2048` 合成约 400 字多段文本，日志应出现 `[Qwen3] KV=2048 prompt_upper=... clamp max_new_tokens 2048 -> ...` 与 `[KVCache] Allocated: ... max_seq_len 2048 ...`；合成不截断、不崩溃，无 `prefill`/decode 越界或 FATAL。
   - 在高级参数把 `max_new_tokens` 调到 4096 重复长文本，仍应被安全收紧且正常结束；把某音色参考原文改得非常长（≥ 500 字）再合成，应给出中文「提示过长」提示而不是原生崩溃。
   - 记录加载 Qwen3 前后 `dumpsys meminfo com.longmao.tts` 的 Total PSS，与 history 值（约 2.3 GB）对比。
4. **线程策略与热态 RTF（v0.9.2 实测结论，v1.0.0 继续沿用）**
   - 运行时保持上游 `hardware_concurrency()/2` 线程策略：6 核骁龙平板冷启动日志为 `CPU threads: 3`。
   - 实测对照（同一音色、同一段文本，已清理后台）：3 线程热态 `rtf=0.78 / firstPcmMs=856`、4 线程 `rtf=0.82 / TTFA=618ms`、5 线程 `rtf=1.25`、6 线程 `rtf=1.88`（TalkerDecode 16ms→48ms/frame）。保留原版 3 线程。
   - 冷态（首次合成/新音色）仍需一次性构建参考音频 codec 快照（约 5.4 s），表现为 `firstPcmMs≈8s / rtf≈1.2`；同进程二次合成命中 `voice ref cache hit: ref_T=77` 后首音 0.86 s、热态 RTF 0.75–0.96。
5. **流式起播预缓冲（Qwen3）**
   - 合成页热态用 Qwen3 合成 50–100 字：日志 `firstPcmMs` 仍约 0.86 s，但实际出声应等攒够 1.5 s 音频后开始；主观确认最前面几个词不再出现断续/卡顿，且不出现 `AudioFlinger underrun`。
   - 阅读页用 Qwen3 连续朗读含短对话的章节：起播预缓冲 2 s，段落切换应连续；重点记录短段落下是否仍因逐段合成出现块间等待，作为后续“短段落打包”依据（现已实现，见 T4e）。
   - 系统 TTS 用 Qwen3 调 `speak`：首次 `audioAvailable` 前先攒 1 s PCM；合成短句（如「好的」）应在合成结束时立即输出，不额外等待 1 s。
6. **GPU + NPU（HTP）修复复测（2026-12-23 实测通过）**
   - 背景：旧版 `HTP probe: unavailable` 的根因是 `targetSdk 35` 未声明 `<uses-native-library android:name="libcdsprpc.so" android:required="false"/>`，ggml-hexagon 的 `dlopen("libcdsprpc.so")` 直接报 `library not found`，探针未进入任何 FastRPC 调用；APK 已补声明。
   - 实测日志：`HTP probe: available (arch candidates=[73, 75, 79, 81, 85])`、`Vulkan probe: available`、`Qwen codec device candidates=[Vulkan0+HTP0, Vulkan0]`、`DAC backend: HTP0`、`Qwen3 ready ... backend='Talker CPU · 编解码 Vulkan + Hexagon · i8mm' device='Vulkan0+HTP0' vulkan=true htp=true int8=true`；`Speaker encoder loaded on HTP0 in 17 ms`、`Codec 16-frame graph: HTP0 30 matmuls, Vulkan0 85 matmuls, 102 splits`。
   - 性能（100 字两段，同一已填原文音色）：冷态 `firstPcmMs=5965 / elapsedMs=21472 / audioMs=20940 / rtf=1.03`；热态 `firstPcmMs=851 / elapsedMs=15286 / audioMs=20060 / rtf=0.76`（首块 `rtf=0.721`、CodecDecode 5.63 s；次块 `rtf=1.005`、CodecDecode 1.49 s）。HTP 已实际参与编码器/Codec 解码，Talker 仍在 CPU。

通过标准：F32 Codec 加载/音质正常且无原生崩溃；缓存日志与预期一致且同进程二次合成不再出现 `ref_T=0`；KV 2048 下长文本与极端参数无越界；热态 RTF <1、首音 <1 s（冷态 RTF 约 1.2 属一次性参考快照构建成本）；内存与 RTF 数据完整记录。

### T4d 优化包 v7 验证（2026-12-24，P0；已通过并转正为默认包）

前置：设备已解锁，覆盖安装本轮 APK（含 `AudioSpanTimeline`）；音色库与旧包保留；先把 `dist\longmao-tts-snapdragon-pack-v7.zip` `adb push` 到 `/sdcard/Download/`，确认可被系统文件选择器看到；先记下 v6 下同一音色/同一文本的 Qwen3 与 CosyVoice3 基线数据供对比。日志同时开启 `LongmaoPerf / LongmaoQwen / LongmaoCosy / QwenNative / CosyVoiceNative`。测试前先 `adb shell am kill-all` 清理后台。

已在 PC / 骁龙 CPU 完成的证据（本轮，后续 App 内均已在 T4d 真机确认）：
- Qwen Codec 选择性 F16：骁龙 CPU 探针加载自检通过、编码码一致 2258/2272 = 99.38%、解码对比 F32 波形 SNR 53.84 dB、流式解码对比非流式 106.16 dB；**Vulkan0+HTP0 真机路径已通过 T4d**（103 字冷态 `rtf=0.94`、热态 `0.72–0.73`，无 shader link/SIGABRT）。
- Cosy `speech_tokenizer_v3.onnx` INT8 weight-only：骁龙 ORT 1.27 探针加载成功，与 PC 输出逐位一致，对比 FP32 本样本 token 一致 281/286 = 98.25%；加载约 0.51 s（FP32 1.50 s）、热态推理约 1.10 s（FP32 0.85 s）；**App 内 INT8 特征提取与新音色合成已通过 T4d**（缺缓存提取 `voice_extract_ms=1582.67`，新音色提取 `1512.64 ms`，缓存正常生成，热态 RTF 0.63/0.67，无报错/闪退；人工听感评分未做）。

1. **导入与校验**
   - 在「离线包」页导入候选 zip，确认提示需要空间按新解压体积（约 3.29 GiB）动态计算、逐文件校验通过、一次导入成功，离线包页显示引擎为 CosyVoice3 + Qwen3（可核对已装 manifest `version=7`）。
   - 记下导入耗时；导入后执行一次「校验」。若中途失败，确认旧 v6 包仍可用且未损坏。
2. **Qwen3 Codec F16 加速路径与音质**
   - 冷启动用 Qwen3 合成 50–100 字（同一已填原文音色）：日志应出现 `Vulkan0+HTP0`（或 Vulkan0 / CPU 自动回退），**不得出现** `Failed to link shaders`、`vk::createComputePipeline`、SIGABRT 或闪退；记录 `loadMs / firstPcmMs / elapsedMs / audioMs / rtf` 与 `CodecDecode` 分段耗时（若有）。
   - 保存 WAV 主观听感：无爆音、截断、金属声或明显音色漂移；与 v6 基线对比音质应无可感知差异。
   - 再合成 120–400 字多块文本触发 `voice ref cache hit`，记录热态 RTF/首音，要求不差于 v6 基线（热态 RTF 约 0.75–0.96、首音约 0.86 s；允许小幅波动）。若加速加载失败或性能/音质明显回退，记录错误并回退 v6。
3. **CosyVoice3 INT8 特征提取与新建音色**
   - 用「导入音频新建」或「录音新建」新建一个 3–10 秒带原文的音色（建议与 v6 下已有同音频音色对比）：确认提取不报错、不闪退，记录从保存到可用的等待时间（INT8 模型仅在此步加载/推理，不参与后续合成）。
   - 用新音色切换 CosyVoice3 合成 100 字两段：确认音色与 v6 同音频建出的音色听感接近、无异常节奏/吞字；记录 `firstPcmMs / elapsedMs / audioMs / rtf` 与 v6 基线（热态 100 字 RTF 约 0.66–0.88）对比。
   - 若提取失败/明显变慢到不可接受，或合成音色明显变差，回退该优化并记录。
4. **阅读页运行优化回归（新 APK，可与 T7 合并）**
   - 导入一本 ≥5 章、含短对话与长段的 TXT/EPUB，连续朗读至少 3 章：确认当前段高亮与进度条平滑推进，不因提前预合成跳段，无 UI 卡顿/ANR。
   - 连续快速点「下一章」、拖动进度条、暂停/继续、切后台再回来，再强杀 App 重进：`library.json` 应保存最新章节与偏移，不出现旧去抖快照覆盖新进度；通知栏/前台服务随播放正确启停。
   - 观察长会话日志与 `dumpsys cpuinfo com.longmao.tts`，确认进度回调不再引发持续升温或卡顿（内部 span 应有界，不需要用户可见）。

通过标准：v7 包一次导入/校验成功；Qwen3 在 Vulkan/HTP 加速路径加载、合成、首音/RTF 与听感均不回退；CosyVoice3 INT8 新建音色成功且音色听感无回退；阅读长书进度/高亮/落盘正常。**任一项失败：立即在「离线包」页重新导入 `longmao-tts-snapdragon-pack-v6.zip` 回退并记录失败项。**

**2026-12-24 真机实测记录（SM8650Q / Android 16 / 6 可见核；结论：通过，v7 已转正为默认发布包）**

1. **导入与校验**：v7 包（模型文件与当前默认 `longmao-tts-snapdragon-pack-v7.zip` 一致，46 个文件）经「离线包 → 重新导入离线包 → DocumentsUI」导入成功，日志/界面确认 `版本：3.1.0（v7）· 46 个文件`、解压 3.29 GB / 压缩包 3.02 GB，点击「校验」显示「最近校验：通过」；`files/models/current/receipt.json` 为 `version=7, minAppVersionCode=20`。设备端 `speech_tokenizer_v3.onnx` 为 269,016,222 bytes（SHA-256 `340a0528…509d`），`qwen-tokenizer-12hz-F32.gguf` 为 358,456,000 bytes（SHA-256 `8acfd21a…7110`）。转正后重新打包并校验默认包 SHA-256 `39845774aa8a34a1a7d976a002f177203928eb32f7c855e926b6793c11a2d2e7`（T4g 重建前版本；T4g 重建后的最终默认包 SHA-256 为 `3b890ab4176f8368e7bc57e8cf583c543ce81be90ff7f058cb234d5fe2bcaf4e`，见 T4g）；`v6.zip` 仍在设备 Download 与电脑 `dist/` 保留，可回退。
2. **Qwen3 103 字两段（同音色 v6/v7 对比，v7 日志 `v7_qwen_103_*.log`）**：
   - v6 基线：预热 `loadMs=1516 firstPcmMs=5484 elapsedMs=24127 audioMs=26520 rtf=0.91`；热态 1/2 `firstPcmMs=702/694 elapsedMs=17343/17507 audioMs=23320/23400 rtf=0.74/0.75`。
   - v7：预热 `loadMs=960 firstPcmMs=5725 elapsedMs=22179 audioMs=23720 rtf=0.94`（冷态小幅波动）；热态 1/2 `firstPcmMs=679/688 elapsedMs=17742/17712 audioMs=24520/24120 rtf=0.72/0.73`，略优于 v6。
   - 后端日志：`Qwen codec device candidates=[Vulkan0+HTP0, Vulkan0, ]`、`Talker backend: CPU (CPU threads: 3)`、`Codec backend: Vulkan0`、`DAC backend: HTP0`、`Qwen3 ready ... device='Vulkan0+HTP0' vulkan=true htp=true int8=true`；`Codec 16-frame graph: HTP0 30 matmuls, Vulkan0 85 matmuls, 102 splits`；`[Qwen3] voice ref cached: ref_T=70` 后块及热态命中 `voice ref cache hit`；`KV=2048 ... clamp max_new_tokens 2048 -> 1626/1608`。无 `Failed to link shaders`、`createComputePipeline`、SIGABRT/FATAL。热态 `CodecDecode` 记录为 3901.5 / 4519.9 ms（预热 7741.9 / 4370.7 ms），但整体 RTF 已下降，无截断/underrun。**听感为客观链路验证（无 underrun、无崩溃、输出时长正常）；本机无法监听平板扬声器，未做人工听感评分。**
3. **CosyVoice3 INT8 特征提取与合成（v6/v7 对比，日志 `v7_cosy_103_*.log`、`v7_cosy_newvoice_*.log`）**：
   - 删除林志玲特征缓存（`75747f…gguf`）强制走 v7 `speech_tokenizer_v3.onnx` INT8 提取：`voice_extract_ms=1582.670`，缓存重新生成（91,904 bytes）；预热 `firstPcmMs=14302 elapsedMs=24429 audioMs=29775 rtf=0.82`；热态两轮 `firstPcmMs=8859/8780 elapsedMs=18821/18697 audioMs=29775 rtf=0.63/0.63`。v6 基线预热 `firstPcmMs=12480 elapsedMs=23142 rtf=0.69`、热态 `firstPcmMs=9858/9859 elapsedMs=20692/20685 audioMs=33775 rtf=0.61/0.61`（样本音频时长受随机 token 数影响，v7 样本短约 4 s；绝对热态耗时从约 20.7 s 降至 18.7–18.9 s，首音快约 1 s，RTF 0.61→0.63 属音频变短的统计变化，无回退判定）。
   - 新建音色链路：用一份新参考 WAV（追加 100 ms 静音使特征哈希不同，音色 `V7测试音色` 注入音色库模拟新建）走全新缓存，预热 `voice_extract_ms=1512.644`、`firstPcmMs=13077 elapsedMs=28139 audioMs=31455 rtf=0.89`、新缓存 93,184 bytes 生成；热态 `firstPcmMs=8852 elapsedMs=20991 audioMs=31455 rtf=0.67`，无报错/闪退。测试后已删除该测试音色与缓存。
   - 说明：本轮验证的是新建音色实际使用的「缺缓存 → INT8 提取 → 写缓存 → 合成」完整路径；未在本轮重复走「导入音频新建」UI 表单（该 UI 前轮已验证），也未做人工听感评分。
4. **阅读页运行优化回归（6 章测试书 `t4d_sixchapters`，DocumentsUI 导入，引擎 Qwen3 + 林志玲）**：
   - 连续朗读：第 1 章冷态 `firstPcmMs=5846 elapsedMs=16402 audioMs=16160 rtf=1.01`，自动切到第 2 章（热态 `rtf=0.75`）并继续预合成第 3 章（`rtf=0.77`），无跳段/重复/崩溃；第 4/5/6 章热态 `rtf=0.78–0.79`。页面高亮与进度条随音频推进（截图记录 `t4d_reading_start.png` 等）。
   - 暂停/继续：暂停后 2.5 s 两次截图均停在 `第 2/6 章 · 已播放 00:18 · 本章 8% · 已暂停`；点「继续」2.6 s 后推进到 `已播放 00:20 · 本章 17%`。
   - 快速切章：连续点击「下一章」3 次（间隔 220 ms），从第 2 章准确到第 5 章，`library.json` `progressChapter=4`（0-based），开始朗读第 5 章，无崩溃/ANR。
   - 拖动进度条：第 5 章拖动后保存 `progressOffset=52 / 103`（界面 50%），从头续播；随后立即 `am force-stop`（250 ms 内）再读 `library.json`，进度仍保存为第 2 章 `progressOffset=50 / 112`，重进 App 恢复「第 2/6 章 · 本章 45%」，无旧去抖快照覆盖。
   - 后台播放：播放第 1 章时按 HOME，`dumpsys activity services` 显示 `ReaderService isForeground=true foregroundId=4201`，通知含「暂停 / 停止」动作；返回 App 后从 `第 4/8 段 · 已播放 00:05 · 本章 49%` 继续到 `第 6/8 段 · 已播放 00:11 · 本章 71%`，未重新起播。
   - 读完收尾：读完第 6 章后显示「全书已读完 / 重新朗读 / 已读完」，`library.json` 写入 `finished=true, progressChapter=5, progressOffset=79`，`ReaderService` 前台服务自动关闭。
   - CPU：播放/首次合成窗口 `dumpsys cpuinfo com.longmao.tts` 显示进程 36%（31% user + 5.2% kernel，窗口包含 Qwen 冷态加载与首次合成，整机 TOTAL 14%）；无 ANR/FATAL，未测温度。
   - 测试结束后已清理 6 章测试书、T4e 测试书与探针 APK，恢复原书架《潮汐邮局》与当前音色/引擎；设备保留 v7 已安装状态；该测试时为转正前构建，模型文件与默认 v7 包一致。

### T4e Qwen3 多字/短段 RTF 优化专项（2026-12-24，P0）

前置：设备已解锁；覆盖安装本轮 APK（`dist\longmao-tts-snapdragon-1.0.0-debug.apk`），继续使用 v6 稳定包与同一个已填参考原文的 Qwen3 音色；测试前 `adb shell am kill-all` 清理后台并确认无其它 TTS/音乐/录音占用 CPU。日志同时抓 `LongmaoPerf QwenNative LongmaoQwen`。本轮改动：Qwen 合成与阅读均改为跨短段均衡打包（`splitQwenDetailed` / `packQwenPieces`，最少块数均分、96+4 尾块配平）；阅读 `ReadingUnitSegment` + `AudioSpan.segments` 保证多段单元高亮与点击精确起播；Qwen 原生调用期间临时 `THREAD_PRIORITY_AUDIO`。CosyVoice3 分块未改。

1. **270 字 / 500 字长文热态 RTF（目标稳定 <0.9）**
   - 合成页用 Qwen3 合成 270 字（无换行、有正常标点）与 500 字文本各 2 轮：先看 `LongmaoPerf` 的 `chunks=... firstPcmMs=... elapsedMs=... audioMs=... rtf=...`。
   - 通过标准：热态每轮整体 `rtf < 0.9`（270 字应均衡为约 3 块 ×90 字，500 字约 6 块 ×84 字；不再出现 96+4 之类超短尾块）；首音 `firstPcmMs` 与基线 0.86 s 同级（允许 ±0.2 s）；无 `AudioFlinger underrun`、无崩溃、无截字/漏句。若 270/500 字仍 >0.9 或持续上升，记录每块 `rtf`/`TalkerDecode`/`CodecDecode` 并判定是热降频还是分块问题。
2. **多段落/短对话均衡打包**
   - 合成页粘贴 12 行短对话（每行 5–10 字、带标点）用 Qwen3 合成：应合并成约 1 个单元（日志 `chunks` 明显少于行数），整体热态 `rtf < 0.9`；听感上相邻对话间有自然停顿、不吞字。
   - 如果段落末尾没有标点，确认合并后的段落交界有可闻短停顿（算法补“，”），不出现两段粘连成一句。
3. **阅读页跨短段打包回归**
   - 用含短对话的章节连续朗读：观察当前段高亮是否随音频在打包单元内逐段推进（不再长期停在单元第一段），进度条平滑；点击打包单元里的第 2/3 个短段落，应从被点击的那一段开始朗读，而不是回到单元开头。
   - 记录阅读页长章节连续朗读 3 分钟的 `LongmaoPerf rtf` 与块间隔：热态目标整体 <0.9；短对话段不应再出现逐段合成的块间等待或频繁 `AudioFlinger underrun`；不出现跳段/重复朗读/重启章节。
4. **调度优先级 A/B**
   - 若设备可回退旧 APK：对比同一 270 字热态 RTF 与首音；若 `THREAD_PRIORITY_AUDIO` 导致 UI 掉帧或无明显收益，则回退该线程提权（保留均衡打包），并记录数据。若无法回退，则观察 UI 滑动/翻页是否卡顿与长文 RTF 是否稳定。
5. **回退标准**：出现截字/漏字、严重听感退化（段落粘连、吞停顿）、阅读高亮/点击段落错位、或 270/500 字热态 RTF 未低于优化前且 >0.9，则回退 Qwen 均衡打包与跨段合并，仅保留单测/文档记录并回报。

通过标准：270/500 字 Qwen 热态整体 RTF 稳定 <0.9，短对话合并后听感自然，阅读页高亮/点击/续读无回归，无崩溃与 `AudioFlinger underrun`。

**2026-12-24 真机实测记录（v6 稳定包 + 当前 APK，SM8650Q / 6 可见核→Qwen CPU 3 线程；结论：通过）**

- **270 字热态**（`春风吹过田野，带来花草的清香。` ×18，Qwen3 + 林志玲 + 4 线程）：冷/预热 `chunks=3 firstPcmMs=5754 elapsedMs=47019 audioMs=57560 rtf=0.82`；热态两轮整体 RTF 约 `0.74 / 0.75`，首音 `0.68–0.69 s`；每块首次命中 `voice ref cache hit`，3 块均衡为约 90 字级，无 96+4 超短尾块；无 underrun、无崩溃、无截断。
- **506 字约 500 字长文**（7 个长句、最长句 69–82 字）：冷/预热 `chunks=7 firstPcmMs≈5330 elapsedMs≈92600 audioMs≈113560 rtf=0.81`；热态两轮 `chunks=7`、RTF `0.79 / 0.80`、首音 `0.70–0.89 s`；因单句长度接近 target=85 无法两句合并，按语义保留 7 块（非异常尾块）。
- **12 行短对话打包**（每行 5–10 字、带标点，共约 109 字）：冷/预热 `chunks=2`、RTF≈0.97；热态两轮均 `chunks=2 gapsMs=360`、RTF `0.73 / 0.74`、首音 `0.69–0.71 s`，证明 12 段对话跨段均衡打包为 2 块，无逐段 12 次合成等待。
- **无标点短行合并**（6 行、共 42 字，行末无标点）：预热/热态均 `chunks=1 gapsMs=0 audioMs=8800`、热态 RTF≈0.75，段间补「，」并合并成单块，无粘连崩溃/截断。
- **阅读页跨短段打包与连续朗读**（4 章测试书《T4E 短对话与长文》，847 字，章节 109/284/223/231 字）：点击第 1 章第 2 段「还行，就是有点忙。」立即从该段起播，UI 显示「第 2/12 段 · 已播放 00:00 · 本章 9% · 预合成中」；随后 5/10/15/20 s 截图逐段高亮推进到 第 5/12、8/12、11/12 段，证明 `ReadingUnitSegment` + `AudioSpan.segments` 映射正常；连续朗读整本完成（首轮约 187.9 s 音频，第二轮约 183.9 s；12 条 `LongmaoPerf` 每单元 1 条、`chunks=1`，`firstPcmMs=701–916 ms`、`elapsedMs=6440–16419`、`audioMs=6880–20480`、`rtf=0.73–0.94`、按音频/耗时加权约 0.82），结束显示「全书已读完」并停止服务；`AudioFlinger` 统计两轮 track 均 `Underruns=240` 帧（约 10 ms 固定尾差）、`writeErrors=0`，logcat 无 underrun/写入失败/崩溃。测试书为注入测试数据，测试后已清理。
- 说明：270/500 字 A/B 在 v6 稳定包完成；v7 默认包的 Qwen 103 字热态 RTF 0.72–0.73 见 T4d 记录。

### T4f 本轮收尾回归（2026-12-24，P1；已通过）

前置：覆盖安装最新 `dist\longmao-tts-snapdragon-1.0.0-debug.apk`（SHA-256 `fca944bb545509ef511df12cb96e0b7a45e87ecf1ce7a91c47d6d5e1ea9e85a5`）；已装 v7 离线包或重新导入 `dist\longmao-tts-snapdragon-pack-v7.zip`（SHA-256 `39845774aa8a34a1a7d976a002f177203928eb32f7c855e926b6793c11a2d2e7`）；清后台并抓 `LongmaoPerf / QwenNative / CosyVoiceNative / LongmaoQwen`。

1. **默认主引擎与线程迁移**：从旧 APK 覆盖安装后首次启动，`threads` 旧偏好会被自动清理一次（升级兼容），「离线包」页应默认选中「自动 · 4」；清除 `synth_engine` 偏好（或全新安装）后打开合成页，Qwen3 芯片应默认选中；音色选择面板与系统 TTS 默认音色同样优先 Qwen3；手动切到 CosyVoice3 或手动选线程后杀进程重开应保留选择。
2. **Cosy 自适应线程**：打开「离线包」页运行设置，应显示「自动 · 4」（本机 6 核对系统应识别为性能核 5 个），说明中出现「6 核（性能核 5 个）」；切手动 3 线程再切回自动，确认 `prefs.threads` 不再被自动值写死；Cosy 合成 100 字记录 `threads=4` 与热态 RTF（目标与既有 0.63 同级）。
3. **Qwen 冷/热分段**：冷态合成 100 字与热态再合成 1 次，核对 `LongmaoPerf` 行同时包含 `cold=true/false loadMs libsMs openMs openAttempts switchMs prepMs firstCallMs firstChunkMs firstPcmMs firstPcmTotalMs`，且热态 `loadMs=0`；`firstPcmTotalMs` 为含加载与切换的真实首音。若冷态经引擎切换触发，确认 `switchMs` 可反映切换耗时。
4. **界面文案与排版**：合成页标题/无包页/引擎说明/示例文本/页脚均为客观说明，不再出现「请进来」「声音助手」「出声自然」等字样；生成按钮为声波图标；离线包页文案为新包大小且引擎顺序 Qwen 在前；阅读页空态/音色页搜索提示/录音提示一致。
5. **基础合成**：用 Qwen3 与 CosyVoice3 各合成一段，确认可播放、保存 WAV 正常；无崩溃/ANR。

**2026-12-24 真机实测记录（SM8650Q / Android 16 / 6 可见核；结论：通过）**

1. **安装与迁移**：`adb install -r` 覆盖安装最新 APK 成功，冷启动 `MainActivity` 无 FATAL；`shared_prefs` 中 `threads` 已被自动清理（`threads_auto_migrated=true`），`active_voice`（林志玲）与阅读进度（《潮汐邮局》第 3 章、offset 527）保留，`synth_engine` 默认 `qwen3`。
2. **默认主引擎与文案界面**：合成页启动后 Qwen3-TTS 芯片默认 `CHECKED`，说明为“Qwen3-TTS-0.6B · 默认主引擎 · 参考原文可选 · 首次加载约 1.3 GB · 不支持语速调节”，页面无“请进来/声音助手/出声自然”等文案；点击「填入示例」得到 42 字自然段落（`t4f_ui_sample.xml`）。生成按钮为声波图标；截图/布局核验正常。
3. **离线包与运行设置**：通过「离线包 → 重新导入离线包 → DocumentsUI」选中 `/sdcard/Download/longmao-tts-snapdragon-pack-v7.zip`，导入成功，页面显示 `版本：3.1.0（v7）· 46 个文件`、`已校验并启用 · 主引擎为 Qwen3`，导入记录刷新为 `2026-12-24 17:05 · longmao-tts-snapdragon-pack-v7.zip`（已不再是旧 candidate 文件名）；旧 `v7-candidate.zip` 已删除。运行设置默认选中「自动 · 4」，说明为“自动建议 4 线程。CPU 拓扑：6 核（性能核 5 个）；按性能核数 − 1 选择，预留 1 核给界面与音频”；手动点 3 线程后 `prefs.threads=3` 持久化，切回自动后 `threads` 键被清除，自动档不写回偏好。
4. **Qwen3 冷/热分段计时**（林志玲、42 字、Qwen3；日志 `logs/t4f_qwen_cold.log`、`t4f_qwen_hot.log`）：
   - 冷态首次合成：`Qwen3 ready in 1079 ms: libs=348 ms open=731 ms attempts=1 backend='Talker CPU · 编解码 Vulkan + Hexagon · i8mm' device='Vulkan0+HTP0'`；`LongmaoPerf`：`cold=true loadMs=1080 libsMs=348 openMs=731 openAttempts=1 switchMs=1 prepMs=21 firstCallMs=5745 firstChunkMs=11487 firstPcmMs=5745 firstPcmTotalMs=6847 elapsedMs=11488 audioMs=9120 rtf=1.26`。冷态首音含加载约 6.8 s、总耗时 11.5 s，符合首次加载预期。
   - 热态再次合成：`cold=false loadMs=0 libsMs=0 openMs=0 openAttempts=0 switchMs=1 prepMs=10 firstCallMs=699 firstChunkMs=6499 firstPcmMs=699 firstPcmTotalMs=710 elapsedMs=6500 audioMs=9520 rtf=0.68`；UI 显示 `9.5 秒 · RTF 0.68 · Qwen3` 与 `首音 0.70 秒 · Talker CPU · 编解码 Vulkan + Hexagon · i8mm`，冷/热字段拆分完整且热态 `loadMs=0`。
5. **Cosy 自适应线程与合成**：切到 CosyVoice3 后芯片 `CHECKED`、说明同步切换；合成同一 42 字段落，日志 `CosyVoiceNative: llm_threads=4`、`mode=opencl segments=1 total_ms=12294.586 samples=394560 rtf=0.74785`；`LongmaoPerf engine=CosyVoice mode=opencl threads=4 chunks=1 chars=42 stream=true speed=1.0 loadMs=919 firstPcmMs=12890 elapsedMs=12904 audioMs=16440 rtf=0.78`，无崩溃（`logs/t4f_cosy.log`）。本次为同引擎内首次合成，包含加载与首音等待；100 字热态基准仍参考 T4d 的 RTF 0.63。
6. **收尾状态**：测试完成后已切回 Qwen3 主引擎，`prefs.synth_engine=qwen3`，`threads` 保持未设置（自动 4 线程），当前音色仍为林志玲；`LongmaoPerf` 与 UI 均无崩溃/ANR。说明：本机无法监听平板音频，听感仅依据可播报与日志波形统计，未做人工听感评分。

### T4g 真机可用性修复回归（2026-12-24，P0；已通过）

前置：骁龙平板（SM8650Q / Android 16 / 6 可见核 / 8 GB）已解锁；覆盖安装含 Qwen ICL 尾部静音、800 ms 播放缓冲、Cosy `requestStop`/看门狗修复的测试 APK；离线包重建为 `dist\longmao-tts-snapdragon-pack-v7.zip`（3,241,865,014 bytes，46 文件，SHA-256 `3b890ab4176f8368e7bc57e8cf583c543ce81be90ff7f058cb234d5fe2bcaf4e`），已 `adb push` 到 `/sdcard/Download/`（设备端 `sha256sum` 一致）。最终移除临时调试 WAV 代码后重新构建 APK，跑单测并覆盖安装。

1. **Qwen3 开头异响修复（ICL 尾部静音）**：
   - 根因：参考特征由预编译 `libqwen3_jni.so` 的 `qt_extract_voice_ref` 提取，原实现未按上游在参考音频尾部补 0.5 s 静音，导致参考音频最后音素渗入每段生成音频前 0–60 ms（上游 Qwen3TTS 0.3.1 已有 leading bleed 修复说明）。
   - 修复：在自有封装 `tools/qwen_runtime/qwen3_jni_cached.cpp` 中，调用 `qt_extract_voice_ref` 前把参考 PCM（135,372 样本）后追加 12,000 个零样本（0.5 s @ 24 kHz）；不改预编译上游库、不改音色 WAV。重编 `libqwen3_checkpoint.so` 65,104 bytes，SHA-256 `82c9d9f4383109aa0b3cbcbf3be060a3e11915a760d855b423a49d36882c84af`；新 v7 包已包含并由 `verify_pack.ps1` PASS。
   - 真机验证：日志 `QwenNative [Qwen3] voice ref cached: ref_T=76 samples=135372`（修复前约 70 帧，+6 帧静音已生效）；拉取开头 4 s WAV（`logs/qwen_head_new.wav`，192,044 bytes，24 kHz 16-bit 单声道）做 10 ms 窗波形统计：0–110 ms 每窗 RMS≈0.00%、峰值 0.0%，约 120–140 ms 才起音，未见 0–60 ms 渗音脉冲。未保留修复前 WAV，因此对照依据为 `ref_T` 帧数与修复后波形。
2. **Qwen3 流式播放防卡顿（800 ms 缓冲 + 播放线程优先级）**：
   - 阅读页连续朗读（第 4/8 章起播、第 4/9 段，约 38 s 后停止）：三段日志分别 `elapsedMs=18708 audioMs=19120 rtf=0.98`、`elapsedMs=13084 audioMs=17920 rtf=0.73`、`elapsedMs=13990 audioMs=18560 rtf=0.75`；`pcmChunks=13`、`pcmMaxGapMs≈927–982`；结束时 `LongmaoAudio: stream released bufferMs=800 underruns=0`，连续朗读无 AudioTrack underrun。
3. **CosyVoice3 正常合成回归**：
   - 切到 Cosy 后同进程合成 42 字（林志玲）：`CosyEngine: runtime loaded: int8mm=true openCl=true`、`models loaded in 892ms, openCl=true, threads=4`、`synth mode=opencl chars=42 samples=394560 elapsed=12338ms firstPcm=12817ms rtf=0.750`（首次切换预热）；后续热态 `firstPcm=9573–9580ms elapsed=9587–9590ms audioMs=16440 rtf=0.58`；本次未复现 209 s 卡死。
4. **CosyVoice3 取消与恢复**：
   - 在合成进行中约 1.3 s 点击进度卡「停止」：日志 `CosyEngine: 用户取消 CosyVoice 合成，请求中止 mode=opencl`（`19:46:45.533`），UI 快速回到「开始合成」且进度卡消失；未出现 `合成失败`/看门狗异常。
   - 紧接着再次合成同段文本成功：`CosyEngine: synth mode=opencl chars=42 samples=394560 elapsed=9580ms firstPcm=9580ms rtf=0.583`，`LongmaoPerf loadMs=892 firstPcmMs=9584 elapsedMs=9590 audioMs=16440 rtf=0.58`，说明取消后原生会话可继续使用。注：运行中 `uiautomator dump` 会因界面忙碌失败并可能拉到旧 XML，取消操作按布局坐标/截图执行，不能依赖运行态 dump。历史 42 字 `llm_ms=209225` 卡死因未复现，仍未彻底证明根因；现由 35 s/90 s 首 PCM 超时 + 原生 `requestStop` + 重开会话兜底。
5. **新 v7 包正式导入与设备端哈希**：
   - 在 App「离线包 → 重新导入离线包 → DocumentsUI」选中 `/sdcard/Download/longmao-tts-snapdragon-pack-v7.zip` 导入成功（导入记录 `2026-12-24 19:50`，`版本：3.1.0（v7）· 46 个文件`，解压 3.29 GB / 压缩包 3.02 GB，徽标「已就绪」）。
   - `run-as` 校验设备 `files/models/current`：`libqwen3_checkpoint.so` = `82c9d9f4383109aa0b3cbcbf3be060a3e11915a760d855b423a49d36882c84af`；`runtime/cosyvoice/libvoicebox_cosyvoice.so` = `deede3065667a71bec5b861585d1995635b2bcc6e26c1fea539059e01abdabe4`；`runtime/cosyvoice/int8mm/libvoicebox_cosyvoice.so` = `1f9fdd2e8483a84038d0ab0ddf6c14340d65ea5b744da557c16b21afa15bfcca`，与本地重建产物一致。
6. **最终 APK 构建与冒烟**：
   - 移除 `SynthService`/`QwenEngine` 中临时 `qwen_head.wav` 调试代码后运行 `tools/release.ps1 -SkipPacks`：单测 132 项全部通过，APK 重新生成并复制到 `dist\longmao-tts-snapdragon-1.0.0-debug.apk`（约 7.01 MiB，SHA-256 `f0d740aa761ae301151469c3db3610c3e59bebf0e577406eedcd320c681d22a6`）；`dist\SHA256SUMS.txt` 已更新 APK 行与 v7 包行。
   - 覆盖安装最终 APK 后启动正常，默认主引擎为 Qwen3；使用新导入 v7 包合成 42 字（林志玲，冷态）：`QwenNative [Qwen3] voice ref cached: ref_T=76 samples=135372`；`LongmaoPerf engine=Qwen3 backend='Talker CPU · 编解码 Vulkan + Hexagon · i8mm' cold=true loadMs=879 libsMs=198 openMs=681 openAttempts=1 switchMs=2 prepMs=61 firstCallMs=6139 firstPcmMs=6139 pcmChunks=13 pcmFrames=238080 pcmMaxGapMs=939 elapsedMs=12724 audioMs=9920 rtf=1.28`；`LongmaoAudio: stream completed durationMs=9920 bufferMs=800 prebufferMs=1500 underruns=0`；UI 结果卡显示 `9.9 秒 · RTF 1.28 · Qwen3`、`首音 6.14 秒 · Talker CPU · 编解码 Vulkan + Hexagon · i8mm`，无错误/崩溃。
7. **收尾**：默认主引擎保持 Qwen3（`prefs.synth_engine=qwen3`），当前音色仍为林志玲；临时延长的息屏超时已恢复为 120,000 ms。测试证据：`logs\qwen_head_new.wav`、`logs\final_qwen_result*.xml`、`logs\final_pack_tab.xml`、`logs\final_pack_importing.xml`、`logs\final_gradle.log`、`logs\final_release.log`。

### T4h Qwen3 流式缓冲提升与无 PCM 看门狗回归（2026-12-24，P0；已通过）

前置：骁龙平板（SM8650Q / Android 16 / 6 可见核 / 8 GB）已解锁，离线包仍为 T4g 正式导入的 v7（`runtime/libqwen3_checkpoint.so` = `82c9d9f4…c84af`，`runtime` 其余哈希与本地一致，未重建包）。本轮只重建并覆盖安装 APK：最终 `dist\longmao-tts-snapdragon-1.0.0-debug.apk`，7,349,220 bytes，SHA-256 `b67b0138e36e7d218ad44538bc798cbd5b22809ea7ccfc114471474ca5505d76`。代码变更：`PlaybackTuning` 增加 `QWEN_STREAM_BUFFER_MS=1500` / `COSY_STREAM_BUFFER_MS=800`；`StreamingPlayer.start(..., bufferMs)` 按会话配置缓冲并支持先写首块再 `play()`；`QwenEngine.synthesize` 增加 30 s 无 PCM 看门狗。

1. **Qwen3 合成页（最终 APK，42 字，歌手女声）**
   - 冷态（强制停止进程后首次）：`Qwen3 ready in 1525 ms`，`QwenNative [Perf] Prefill 788.1 ms / TTFA 5165.7 ms / CodecDecode 8009.0 ms / Total 11775.6 ms (109 frames, audio 8.72 s, RTF 1.350)`；`LongmaoPerf engine=Qwen3 cold=true loadMs=1526 libsMs=346 openMs=1179 openAttempts=1 switchMs=1 prepMs=18 firstCallMs=7857 firstChunkMs=14159 firstPcmMs=7858 firstPcmTotalMs=9403 elapsedMs=14160 audioMs=8720 rtf=1.62 pcmChunks=12 pcmMaxGapMs=899 pcmMaxGapAtMs=11460`；`LongmaoAudio: stream completed durationMs=8720 bufferMs=1500 prebufferMs=1500 underruns=0`，`stream released bufferMs=1500 underruns=0`。
   - 热态：`QwenNative [Perf] Prefill 845.1 ms / TTFA 903.2 ms / CodecDecode 2976.9 ms / Total 6728.4 ms (97 frames, audio 7.76 s, RTF 0.867)`；`LongmaoPerf loadMs=0 firstCallMs=1036 firstPcmMs=1037 pcmChunks=10 pcmMaxGapMs=1109 pcmMaxGapAtMs=2024 elapsedMs=6746 audioMs=7760 rtf=0.87`；`stream completed durationMs=7760 bufferMs=1500 prebufferMs=1500 underruns=0`。UI 结果卡显示 `7.8 秒 · RTF 0.87 · Qwen3`。
2. **阅读页连续朗读（最终 APK）**
   - 首轮（修复前 APK，同一实现但 `play()` 早于首块写入）：第 1 章连续 7 块约 113.6 s，`rtf=0.71/0.79/0.80/0.86/0.86/0.87/0.94`，`pcmMaxGapMs=917–1144`，结束 `stream completed durationMs=113570 bufferMs=1500 prebufferMs=2000 underruns=1` → 暴露启动瞬间空缓冲或长时间调度间隙风险。
   - 修复：`StreamingPlayer` 先写入首块 512 帧再调用 `AudioTrack.play()`，并每 80 ms 轮询 `underrunCount` 记录增量诊断。
   - 最终 APK 75 s 连续朗读（《潮汐邮局》第 1 章，从第 1 段起播，约 78 s 停止）：4 个块 `LongmaoPerf`：冷态首块 `elapsedMs=22091 audioMs=19920 rtf=1.11 firstPcmMs=7656 pcmMaxGapMs=1096`，随后 `elapsedMs=15947 audioMs=20160 rtf=0.79 pcmMaxGapMs=1033`、`elapsedMs=14330 audioMs=17760 rtf=0.81 pcmMaxGapMs=1023`、`elapsedMs=13685 audioMs=17040 rtf=0.80 pcmMaxGapMs=1102`；日志无 `stream underrun` 诊断，停止时 `stream released bufferMs=1500 underruns=0`。
3. **Qwen3 取消与恢复**
   - 活跃生成中约 10 s 点「停止」：`QwenNative [Pipeline] cancelled at step 190 (slot 0)`，随即 `LongmaoAudio: stream released bufferMs=1500 underruns=0`；UI 回到「开始朗读 / 待朗读」，无 `Qwen3 超过...` 看门狗误报。
   - 再次点「开始朗读」恢复正常合成并完成播放：`LongmaoPerf elapsedMs=11534 audioMs=15280 rtf=0.75 firstPcmMs=969 pcmMaxGapMs=989 pcmMaxGapAtMs=1815`；随后在下一块生成中点「停止」，日志 `cancelled at step 156` / `179`、`stream released bufferMs=1500 underruns=0`，连续多次取消/重启均正常。
4. **看门狗说明**：30 s 阈值覆盖冷态首音 6–15 s 与 CodecDecode 最长实测约 9 s；`Sink.receive/isCancelled` 在超时后返回 false/true，原生在下一个 AR 步停止并抛出「Qwen3 超过 30 秒无音频输出，已中止，请重试。」。若原生正卡在不可轮询的 `CodecDecode` 内，需等该段返回后超时才会生效；本轮未人为制造 30 s 无 PCM 场景（避免长时间空等），仅验证了取消路径与正常合成不误报。
5. **构建与收尾**：`PlaybackTuningTest` 新增 `streamBufferUsesPerEngineSizing` 用例，`testSnapdragonDebugUnitTest` **133 项全通过**；`tools/release.ps1 -SkipPacks` 重建 APK 并更新 `dist/SHA256SUMS.txt`（APK 行 `b67b0138…5d76`；v7 包行保持 `3b890ab4…bcaf4e`）。测试完成后默认主引擎保持 Qwen3（`prefs.synth_engine=qwen3`），屏幕熄屏超时从测试临时值恢复为 120,000 ms。证据日志：`logs\t4h3_studio_cold.logcat`、`logs\t4h3_studio_hot.logcat`、`logs\t4h3_reader75.logcat`、`logs\t4h3_cancel1.logcat`、`logs\t4h3_recover.logcat`、`logs\t4h3_recover2.logcat`、`logs\t4h3_recover_final.logcat`。

### T5 系统 TTS 与外部调用（P0 核心 + P1 完整）

前置：离线包已导入，至少有一个可用音色（建议再准备含 Qwen3 的高质量档音色）。

1. **应用内「系统 TTS 引擎」卡片与系统发现**
   - 「离线包」页「系统 TTS 引擎」卡片应显示：`✓ 系统已识别「龙猫TTS 骁龙版」为 TTS 引擎`；默认引擎状态与 `settings get secure tts_default_synth` 一致；离线包已导入且音色可用时显示可用音色数量。
   - 点「系统 TTS 设置」应跳到系统 TTS 设置页，可把首选引擎设为「龙猫TTS 骁龙版」；点「测试系统朗读」应听到 `你好，我是龙猫TTS，现在可以被系统和其它应用调用。`，完成后提示「系统朗读完成…」，日志中出现 `LongmaoSystemTts: system TTS self-test: 系统朗读完成…`；失败时记录提示文案与 `LongmaoSystemTts` 错误日志。
   - 2026-12-23 实测：`cmd package query-services` 中本服务 `isDefault=true`；卡片状态「已注册」→ 设默认后「系统默认」；打开 `TextToSpeechSettingsActivity` 正常；自检日志 `Longmao system TTS service created; voices=39` → `system TTS self-test: 系统朗读完成…`；默认音色已改为优先 Qwen3 高质量档（初测 CosyVoice3 冷态 RTF 1.77，改后 Qwen3 冷态 14.8 s、热态 `firstPcmMs=842 ms / elapsedMs=5811 / audioMs=5120`）。
   - 也可用命令核对/设置：
     ```powershell
     & $adb shell settings get secure tts_default_synth
     & $adb shell settings put secure tts_default_synth com.longmao.tts
     ```
   - 点击系统 TTS 设置里的「试听示例」，应能听到当前音色朗读，`LongmaoSystemTts` 有绑定与合成日志。
2. **音色列表**
   - 查看系统音色列表：应同时出现 CosyVoice3 与 Qwen3 对应的多语种音色（按「音色 · 引擎 · 语种」展示）。新建/删除音色并重新初始化客户端后列表应更新。
3. **TalkBack / 读屏（评估为不适用，不纳入验收）**
   - TalkBack 以焦点切换触发的超短句为主，对起播延迟和逐句衔接要求接近实时；本 TTS 面向句子/段落连续朗读，流式首音热态约 0.7 s、冷态数秒，且逐焦点碎片会打散打包与韵律，不适合该场景。因此不做 TalkBack 适配与实测，也不作为待补缺陷。
4. **第三方 `TextToSpeech` 调用**
   - 用最小测试应用或支持自选 TTS 引擎的阅读类应用，显式指定引擎 `com.longmao.tts`（Android 11+ 客户端 manifest 需声明 `<queries>` 的 `android.intent.action.TTS_SERVICE`）。
   - 分别验证：中文/英文 `speak`；`setSpeechRate(0.7 / 1.0 / 1.3)` 对 CosyVoice3 生效、Qwen3 保持 1.0×；`stop()` 中途打断；`synthesizeToFile` 产出可播放文件；`setPitch` 忽略；`getVoices` 与默认语音选择符合预期。
   - 日志核对 `LongmaoSystemTts` 是否有 `no usable voice`、`callback unavailable`、`synthesis failed`、`synthesis cancelled` 等异常。

通过标准：系统设置能发现并选中；`speak` 中文正常出声；`stop` 能中断且下次合成正常；`synthesizeToFile` 文件可播放；语速映射正确；无崩溃。首次冷启动延迟如实记录，作为下一轮预热/缓冲优化的依据；TalkBack 逐焦点实时朗读不适用，不纳入本项验收。

**2026-12-24 真机实测记录（v7 包 + 当前 APK；P0 核心通过）**

- **系统发现与设置**：`settings get secure tts_default_synth` = `com.longmao.tts`；`cmd package query-services -a android.intent.action.TTS_SERVICE` 中 `com.longmao.tts.tts.LongmaoTextToSpeechService` 存在且 `isDefault=true`。离线包页「系统 TTS 引擎」卡片显示「系统默认」「✓ 系统已识别『龙猫TTS 骁龙版』为 TTS 引擎」「其它应用可直接调用」「离线包已就绪，可用音色 10 个」。
- **应用内自检**：点「测试系统朗读」→ 日志 `LongmaoSystemTts: Longmao system TTS service created; voices=200` → `LongmaoPerf engine=Qwen3 ... loadMs=936 firstPcmMs=5851 elapsedMs=12013 audioMs=6080 rtf=1.98` → `system TTS self-test: 系统朗读完成，其它应用可通过系统 TTS 调用`（短句冷态固定开销高，耗时约 12 s，属已知风险）。
- **第三方 `TextToSpeech` 探针**（`com.longmao.ttsprobe`，manifest 声明 `TTS_SERVICE` queries，显式绑定 `com.longmao.tts`；测试后已卸载）：
  - `getVoices` 共 **200** 条（CosyVoice3 90 + Qwen3 110），中文默认音色为 `林志玲 · Qwen3-TTS · 中文（中国）`，同时存在 `林志玲 · CosyVoice3 · 中文（中国）`。
  - `speak`（默认 Qwen3，热态，文本 27 字）：`onStart` 后约 1.5 s 起播，`LongmaoPerf firstPcmMs=712 elapsedMs=6367 audioMs=5520 rtf=1.15`，`onDone` 约 7.3 s；无错误回调。
  - `stop()`：长文本播放/合成中 2.2 s 调 `stop()`，立即 `onStop interrupted=true` 且日志 `synthesis cancelled`；600 ms 后再次 `speak` 成功恢复（`firstPcmMs=730 elapsedMs=5283 audioMs=4480`，`onDone` 正常）。
  - `synthesizeToFile`（默认 Qwen3，文本 31 字）：生成 `/sdcard/Android/data/com.longmao.ttsprobe/files/qwen_probe.wav`，307,244 bytes，RIFF/WAVE、24 kHz、单声道、16-bit、6.40 s，与 `audioMs=6400` 一致，可正常播放。
  - CosyVoice3 音色 `speak`（13 字）：`onStart` 约 8.8 s（冷态），`LongmaoPerf engine=CosyVoice mode=opencl threads=4 firstPcmMs=7707 elapsedMs=12032 audioMs=4920 rtf=2.45`，`onDone` 正常；短句固定开销高，符合基线。
- **CosyVoice3 语速映射**（`synthesizeToFile`，同一 32 字文本）：`rate=0.7 / 1.0 / 1.3` 对应 `speed=0.7 / 1.0 / 1.3`，WAV 时长 **12.44 / 8.72 / 6.70 s**（比例与 1/rate 一致）。Qwen3 传 `0.7 / 1.3` 时日志无 `speed` 字段，输出时长 6.88 / 5.92 s（随机 token 波动，不按语速缩放），符合「Qwen3 暂不支持语速」设计。
- 未测项：系统设置页「试听示例」、`setPitch` 被忽略的行为（前轮只做了代码与默认音色验证）；TalkBack 因超短句实时性要求与本 TTS 不匹配，评估为不适用。

### T7 阅读页与连续朗读（P0 本轮新增）

> 2026-12-24 状态：T7 原有两章短书/Deep Iteration 记录继续有效；新 APK + v7 的暂停/继续、快速切章、拖动落盘、后台前台服务、强杀恢复与读完收尾回归见 T4d 第 4 项记录。

前置：离线包已导入、至少一个 CosyVoice3 可用音色（需参考原文）；准备含章节标题的 UTF‑8 TXT（2 章以上，每章 ≥ 1 段）。

1. **TXT 导入与解析**：底部导航「阅读」→ 空态「选择 TXT 文件」/右上「导入 TXT」→ 系统 DocumentsUI 选择 TXT（无存储权限弹窗）。确认章节数、章节名、段落排版正确；没有章节标题的长文按约 3500 字分节；开头只有书名/作者短行时不单独生成「开篇」；GB18030 TXT 中文不乱码。
2. **排版与定位**：顶部显示书名/第 x/y 章/章名/进度条/百分比/已播放时间，底部显示当前音色、引擎、语速。点击「章名」弹出章节列表并可切换；「上一章/下一章」在首尾章置灰；点击任意正文段落应从该段开头开始朗读并高亮。
3. **连续朗读**：从第一章开始播放，观察当前段落高亮并自动滚动；进度百分比在块内平滑增长（不是只在换块时跳 0%→100%）。等待第一章最后一块播放时检查日志是否已出现下一章首块的 `CosyEngine: synth mode=opencl chars=…`，即**下一章在当前章播完前完成预合成**；章节交界预计只保留约 360 ms 段落停顿，不应重新加载模型或出现 8–12 s 空档。
4. **暂停/继续/停止**：播放中点「暂停」→ 状态「已暂停」、按钮「继续」，等待 2 秒进度保持不变；点「继续」→ 进度继续增长；点「停止」→ 状态「待朗读」、通知消失、返回后再点「开始朗读」从保存的块首（selectChapter 后为章首）继续。
5. **后台播放**：播放中按 HOME，`dumpsys activity services com.longmao.tts` 应看到 `ReaderService` 且 `isForeground=true foregroundId=4201`；通知栏出现「龙猫朗读 · 书名 / 章名 · 正在朗读」并可展开暂停/继续、停止。等待数秒后回到 App，进度应从切后台前的时刻继续（未见归零重建）。
6. **读完与持久化**：最后一章播完 → 自动回到「待朗读」，进度显示当前章 100% 与总时长，通知与前台服务关闭；强制停止 App 后重进应恢复上次章节与块首；导入新 TXT 后进度重置到第一章。
7. **2026-12-24 真机记录（SM8650Q / Android 16 / 6 可见核，CosyVoice3 4 线程）**：
   - 两章短书（各 55 字单段）：导入后显示 `reader_short`、2 章无多余开篇；第一章音频 11.84 s，首章合成 10.9 s，冷态首块 `rtf=0.92`；第一章播放期间第二章首块于 8.4 s 后完成（`pcm +13040ms`），章节交界无长时间空档；第二章播完自动停在「第 2/2 章 · 本章 100% · 已播放 00:13 · 待朗读」。
   - 热态合成 `firstPcmMs=8.4 s / rtf=0.64`（55 字）；提示音后进度截图：本章 22%、已播放 00:02、正在朗读，段落高亮与进度条正常。
   - 暂停 2 秒进度保持 00:17 不变，继续后 3 秒 → 00:22；HOME 后服务 `ReaderService isForeground=true`、通知标题 `龙猫朗读 · reader_short`，返回 App 显示正在朗读并继续推进。
   - 预合成节流上限 45 s，防止长书 PCM 堆积；章节/段落高亮映射由 `AudioSpan` 按实际播放头计算，不随预合成提前跳段。
8. **2026-12-24 阅读页深度迭代记录（SM8650Q / Android 16 / 6 可见核，CosyVoice3 4 线程）**：
   - 冷启动默认落在「阅读」；底部导航顺序为「阅读 / 合成 / 音色 / 离线包」。
   - 通过 DocumentsUI 导入 TXT（`测试书.txt`，3 章）与 EPUB（`星夜.epub`，2 章、作者「龙猫」）：文章页正确显示书名/作者/格式、章节标题、衬线纸张正文与段落；EPUB 章节大标题未在正文重复。
   - 书架首页：阅读历史 2 本按最近阅读排序；继续阅读卡片显示格式/作者/章数/进度，历史卡片显示字块封面、已读百分比、第 x/y 章与相对时间；打开另一本书后排序更新；删除《测试书》后确认弹窗与 `books/<id>/` 文件同步清理，列表剩余 1 本。
   - 文章页：`A+` 两次字号从 17sp → 19sp 并写入 `longmao_prefs`；拖动进度条到 58% 后本章字符偏移保存为 29、书架显示 80%；点击 `重新朗读` 的已完成书完成后显示「全书已读完 / 重新朗读」；EPUB 短书连续朗读至整本读完，`ReaderService` 前台服务与 `isForeground=true` 正常，读完自动停止并标记 `finished=true`。
   - 测试后设备清理：删除 `/sdcard/Download/测试书.txt`、`星夜.epub` 与 App 内测试书架/偏好。

### T6 风险观察清单（不单独判失败，但必须记录）

| 风险 | 观察点 | 证据 |
| --- | --- | --- |
| 系统 TTS 首句冷加载 | 第三方长句调用是否等待超时、是否被截断 | `LongmaoQwen` / `LongmaoPerf` / 计时 |
| `onSynthesizeText` 线程回调兼容性 | 目标 ROM 上是否正常 `start/audioAvailable/done/error` | `LongmaoSystemTts` |
| Qwen3 HTP 环境变量前置 | 探测结果是否变化、有无原生崩溃 | `LongmaoQwen` |
| 编解码后端兼容（F32） | Vulkan / HTP / CPU 是否能加载，是否自动回退，Adreno 是否再出现 shader link 崩溃 | `LongmaoQwen` / `QwenNative` |
| ICL 缓存失效/串音 | 换音色、切引擎、重启后缓存是否清空，输出是否仍是该音色 | `QwenNative` + 听感 |
| KV 2048 越界保护 | 长文本、max_new_tokens=4096、超长参考原文 | `QwenNative` + `LongmaoPerf` |
| 长文流式供不上播放 | 块间是否出现可感知等待 | 人工听感 + `elapsedMs/rtf/gapsMs` |
| CosyVoice3 RTF > 1 | 骁龙各线程档位真实差距 | `LongmaoPerf` |

## 4. 数据记录模板

每次测试把日志中的原始字段抄到下表（同一用例热态重复 2 次，记第 2 次）：

| 日期 | 设备/序列号 | 版本 | 用例 | 引擎 | 线程/原文 | 文本 | loadMs | firstPcmMs | elapsedMs | audioMs | rtf | gapsMs | backend/lang | 结论/备注 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
|  |  |  |  |  |  |  |  |  |  |  |  |  |  |  |

问题记录需附：复现步骤、预期/实际、`LongmaoPerf` 或 `LongmaoSystemTts` 原始日志行、是否稳定复现。

## 5. 退出标准

- **P0 全通过**：T0（v6 就绪或导入成功、旧 pack-v5 被拒绝）、T1、T2、T3 停顿层次、T5 系统发现 + `speak` + `stop` + `synthesizeToFile`。
- **P1 有完整基线**：T4 双引擎各线程/后端数据、T4c v1.0.0 数据（F32 Codec 稳定性、ICL 命中与延迟、KV 2048 稳定性与内存、3 线程热态 RTF、Qwen3 三路径预缓冲听感）；记录流式是否存在断音及系统 TTS 首句延迟。
- 若 T3 实听认为某档停顿过长/过短，记录建议值，下一轮只调整 `SpeechPauses` 常量并复测 P1–P4。
- 所有测试完成后更新本文件回填结果，并把发现的问题按优先级进入下一轮优化。
- **2026-12-24 最新状态**：T4e（Qwen3 270/500 字与短对话 RTF/阅读映射）、T4d（v7 导入/校验、Qwen Vulkan+HTP、Cosy INT8 新音色提取、阅读运行优化回归）、T4f（默认 Qwen3 主引擎与旧线程偏好迁移、v7 默认包重新导入刷新记录、Cosy 自动 4 线程按 CPU 拓扑、Qwen 冷/热分段计时、界面文案收尾）、T4g（Qwen ICL 尾部静音修复开头渗音、800 ms 流式缓冲 + 播放线程优先级、Cosy 原生 `requestStop`/看门狗/取消与恢复、重建 v7 包并正式重新导入、最终 APK 构建与冒烟）、**T4h（Qwen3 AudioTrack 缓冲 1500 ms、首块先写再 play 消除启动 underrun、Qwen 30 s 无 PCM 看门狗、最终 APK 133 项单测与冷/热/阅读/取消恢复回归）**、T5 的 P0 链路（系统发现/默认引擎/声速/`stop`/`synthesizeToFile`/语速映射）均已实测通过；最终默认包 SHA-256 `3b890ab4176f8368e7bc57e8cf583c543ce81be90ff7f058cb234d5fe2bcaf4e`，最终 APK（T4h）SHA-256 `b67b0138e36e7d218ad44538bc798cbd5b22809ea7ccfc114471474ca5505d76`；v7 已转正为默认发布包，仍保留 v6 回退包。TalkBack 读屏因逐焦点超短句、低延迟诉求与本 TTS 定位不匹配，评估为不适用、不纳入支持与验收；未覆盖项：系统设置页试听示例、`setPitch` 忽略行为、Qwen 高级参数 `max_new_tokens=4096` 与超长参考原文负例、Cosy 209 s 卡死的稳定复现、Qwen 30 s 看门狗人为超时场景，以及人工听感评分（本机无法监听平板音频）。