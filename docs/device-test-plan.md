# 龙猫TTS v0.9.2 真机测试方案（骁龙）

本方案对应四条验收主线：流畅的克隆音色 TTS、录音新建音色、导入音频新建音色、朗读自然且可被系统/其它应用通过系统 TTS 调用。

## 1. 测试设备与产物

| 设备 | 序列号 | 系统 / 芯片 | 安装 APK | 离线包 |
| --- | --- | --- | --- | --- |
| 骁龙平板 | `<SNAPDRAGON_SERIAL>` | Android 16 / 8 GB | `longmao-tts-snapdragon-0.9.2-debug.apk` | `longmao-tts-snapdragon-pack-v5.zip` |

- 包名 `com.longmao.tts`。
- **v0.9.2 必须重新导入 `snapdragon-pack-v5.zip`**：Q4_K_M Codec 在骁龙 Adreno Vulkan 上会触发 shader link 崩溃（SIGABRT），v0.9.2 已回退 F32 Codec（`qwen-tokenizer-12hz-F32.gguf`）并换用 `qwen3-runtime-v9`（ICL 缓存含悬垂修复 + KV 2048，保持上游线程策略）；已安装的 `snapdragon-pack-v4` 会被 App 识别为不可用，旧包导入也会被拒绝。覆盖安装 APK 不会清掉音色库，重新导入离线包后音色应保留。
- 按用户要求**不依赖截屏**：证据使用页面文字状态、`adb logcat`、生成的 WAV、`SHA256SUMS.txt` 与 `dumpsys`。
- 文档中的设备序列号统一用占位符表示，实际测试时替换为本机 `adb devices` 显示的序列号，不要把真实序列号写回仓库。

## 2. 测试前准备

```powershell
$adb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
$root = (Resolve-Path .).Path
$serial = "<SNAPDRAGON_SERIAL>"
& $adb devices -l

# 核对 APK 哈希与 dist\SHA256SUMS.txt 一致
Get-FileHash (Join-Path $root "dist\longmao-tts-snapdragon-0.9.2-debug.apk") -Algorithm SHA256

# 安装
& $adb -s $serial install -r (Join-Path $root "dist\longmao-tts-snapdragon-0.9.2-debug.apk")

# 清空旧日志并开始采集（另开一个终端保持运行）
& $adb -s $serial logcat -c
& $adb -s $serial logcat -v time -s LongmaoPerf:V LongmaoQwen:V LongmaoLang:V LongmaoSystemTts:V QwenNative:V *:S |
  Tee-Object -FilePath (Join-Path $root "logs\snapdragon-v0.9.2.log")
```

- `LongmaoPerf` 每次合成都输出：`engine`、`chunks`、`stream`、`gapsMs`、`loadMs`、`firstPcmMs`、`elapsedMs`、`audioMs`、`rtf`、`backend`（Qwen3）或 `threads`（ZipVoice）。
- `gapsMs` 为块间插入静音序列，例如 `360/220/90`，用于核对标点停顿类型是否命中。
- 系统 TTS 日志看 `LongmaoSystemTts`。

## 3. 用例

### T0 安装、升级与离线包（P0）

1. 覆盖安装 v0.9.2，确认原有音色、当前音色保留；离线包状态应显示为未就绪/需重新导入，而不是「已就绪」。
2. 尝试导入旧 `snapdragon-pack-v4.zip`，应被拒绝并提示缺少 `qwen-tokenizer-12hz-F32.gguf`；再导入新 `snapdragon-pack-v5.zip`，确认一次导入成功、引擎为 ZipVoice + Qwen3、音色列表与当前音色保留。
3. 进入「音色」页确认旧音色预览/适配状态正常。

通过标准：不闪退；重新导入 pack-v5 后离线包已就绪；音色列表与当前音色保留。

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
3. 不填原文直接看适配状态（应显示 Qwen3 可用、ZipVoice 缺原文），保存后是否自动设为当前；再编辑填入原文，双引擎均应变为可用。
4. 试听、换音频、重录、删除分别过一遍。

通过标准：解析不闪退；自动名称去重正确；适配状态与实际引擎一致；保存后可用性判断正确。

### T3 标点感知停顿（P0）

在「合成」页分别输入以下 4 段文本，跑 **ZipVoice、Qwen3**；每段在日志中核对 `gapsMs` 并主观听感确认停顿层次：

| 编号 | 输入文本 | 预期日志 `gapsMs` | 听感预期 |
| --- | --- | --- | --- |
| P1 段落 | `第一段朗读测试。\n第二段朗读测试。` | `360` | 两段之间有明确换段停顿，明显长于句号 |
| P2 句末 | `清晨的阳光照进窗户，屋里亮了起来。傍晚的时候我们沿着湖边慢慢散步，看见天边的云被晚霞染成了橘红色，远处的山也慢慢暗了下来，湖面上泛起层层波纹，大家都在开心地拍照。夜里我们回到家里，还在回味今天的风景。`（三句共 100 字） | ZipVoice `220/220`；Qwen3 `220` | 句间停顿自然，不拖沓 |
| P3 逗号 | `今天早上我起得很早，洗漱完以后先去楼下买了一份热腾腾的早饭，然后沿着河边慢慢走到公园，坐在长椅上看着来来往往的人群和湖面上游来游去的水鸟，听着树叶沙沙作响，喝着温热的豆浆慢慢发呆，心里觉得特别平静。`（99 字） | ZipVoice 流式/非流式 `90`；Qwen3 `90` | 逗号处停顿比句号短，不机械等长 |
| P4 硬切 | 120 个无标点汉字（`测` 重复 120 次） | ZipVoice 流式/非流式 `60`；Qwen3 `60` | 硬切处停顿最短，不出现突兀长静音 |

通过标准：
- `gapsMs` 与预期边界类型一致（360 / 220 / 90 / 60）。
- 段落 > 句末 > 逗号 > 硬切，主观听感层次清楚；若某档明显过快/过慢，记录建议值，回到 `SpeechPauses` 常量微调。
- 流式与非流式结果一致，无明显爆音/截断。

> 说明：模型自身在句尾已有一定收束静音，日志中的 `gapsMs` 只是额外拼接的静音；以实际听感为准，不只看数值。

### T4 流畅度与性能（P1）

统一准备两段测试文本：约 120 字（含段落+句号+逗号）与约 400 字（多段）。每项热态重复 2 次，取第 2 次数据。

1. **ZipVoice 线程档位**：依次切 2 / 3 / 4 / 6 线程，记录 `threads / loadMs / firstPcmMs / elapsedMs / audioMs / rtf / gapsMs`；确认默认 4 线程是否仍最优。
2. **Qwen3**：
   - 记录 `LongmaoQwen` 加速探测结论与 `LongmaoPerf` 的 `backend`（关注 `vulkan` / `htp` / `int8` / `i8mm` 实际值）。
   - 有原文 / 无原文各测一次；记录同样字段与 `lang`、`seed`。
   - 切引擎时确认释放另一方内存、不闪退。
3. **流式**：观察首片出现时间、进度条推进、暂停/继续、取消合成、合成完成切入结果卡；长文本若因块间生成慢于播放出现等待/断音，记录发生在第几块和 `elapsedMs`。
4. **结果卡**：重播、拖动、保存 WAV、分享；核对音频时长与 `audioMs` 基本一致。

通过标准：无崩溃/无 ANR；流式可暂停继续和取消；首音延迟、RTF 与后端如实记录；长文如出现等待须标注具体场景。以历史基线（骁龙 ZipVoice 4 线程热 RTF 1.61；Qwen3 免原文 0.74–0.78）作对照。

### T4c 骁龙 Qwen3 优化专项（v0.9.2 更新，P1）

前置：已导入 `snapdragon-pack-v5.zip`（F32 Codec + runtime v9），使用同一个已填参考原文的音色。日志需同时开启 `QwenNative`。测试前先清理后台（`adb shell am kill-all` 并停掉无关应用），确保 8 GB 平板有足够内存。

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
4. **线程策略与热态 RTF（v0.9.2 实测结论）**
   - 运行时保持上游 `hardware_concurrency()/2` 线程策略：6 核骁龙平板冷启动日志为 `CPU threads: 3`。
   - 实测对照（同一音色、同一段文本，已清理后台）：3 线程热态 `rtf=0.78 / firstPcmMs=856`、4 线程 `rtf=0.82 / TTFA=618ms`、5 线程 `rtf=1.25`、6 线程 `rtf=1.88`（TalkerDecode 16ms→48ms/frame）。保留原版 3 线程。
   - 冷态（首次合成/新音色）仍需一次性构建参考音频 codec 快照（约 5.4 s），表现为 `firstPcmMs≈8s / rtf≈1.2`；同进程二次合成命中 `voice ref cache hit: ref_T=77` 后首音 0.86 s、热态 RTF 0.75–0.96。
5. **GPU + NPU（HTP）修复复测（2026-12-23 实测通过）**
   - 背景：旧版 `HTP probe: unavailable` 的根因是 `targetSdk 35` 未声明 `<uses-native-library android:name="libcdsprpc.so" android:required="false"/>`，ggml-hexagon 的 `dlopen("libcdsprpc.so")` 直接报 `library not found`，探针未进入任何 FastRPC 调用；APK 已补声明。
   - 实测日志：`HTP probe: available (arch candidates=[73, 75, 79, 81, 85])`、`Vulkan probe: available`、`Qwen codec device candidates=[Vulkan0+HTP0, Vulkan0]`、`DAC backend: HTP0`、`Qwen3 ready ... backend='Talker CPU · 编解码 Vulkan + Hexagon · i8mm' device='Vulkan0+HTP0' vulkan=true htp=true int8=true`；`Speaker encoder loaded on HTP0 in 17 ms`、`Codec 16-frame graph: HTP0 30 matmuls, Vulkan0 85 matmuls, 102 splits`。
   - 性能（100 字两段，同一已填原文音色）：冷态 `firstPcmMs=5965 / elapsedMs=21472 / audioMs=20940 / rtf=1.03`；热态 `firstPcmMs=851 / elapsedMs=15286 / audioMs=20060 / rtf=0.76`（首块 `rtf=0.721`、CodecDecode 5.63 s；次块 `rtf=1.005`、CodecDecode 1.49 s）。HTP 已实际参与编码器/Codec 解码，Talker 仍在 CPU。

通过标准：F32 Codec 加载/音质正常且无原生崩溃；缓存日志与预期一致且同进程二次合成不再出现 `ref_T=0`；KV 2048 下长文本与极端参数无越界；热态 RTF <1、首音 <1 s（冷态 RTF 约 1.2 属一次性参考快照构建成本）；内存与 RTF 数据完整记录。

### T5 系统 TTS 与外部调用（P0 核心 + P1 完整）

前置：离线包已导入，至少有一个可用音色（建议再准备含 Qwen3 的高质量档音色）。

1. **应用内「系统 TTS 引擎」卡片与系统发现**
   - 「离线包」页「系统 TTS 引擎」卡片应显示：`✓ 系统已识别「龙猫TTS 骁龙版」为 TTS 引擎`；默认引擎状态与 `settings get secure tts_default_synth` 一致；离线包已导入且音色可用时显示可用音色数量。
   - 点「系统 TTS 设置」应跳到系统 TTS 设置页，可把首选引擎设为「龙猫TTS 骁龙版」；点「测试系统朗读」应听到 `你好，我是龙猫TTS，现在可以被系统和其它应用调用。`，完成后提示「系统朗读完成…」，日志中出现 `LongmaoSystemTts: system TTS self-test: 系统朗读完成…`；失败时记录提示文案与 `LongmaoSystemTts` 错误日志。
   - 2026-12-23 实测：`cmd package query-services` 中本服务 `isDefault=true`；卡片状态「已注册」→ 设默认后「系统默认」；打开 `TextToSpeechSettingsActivity` 正常；自检日志 `Longmao system TTS service created; voices=39` → `system TTS self-test: 系统朗读完成…`；默认音色已改为优先 Qwen3 高质量档（初测 ZipVoice 冷态 RTF 1.77，改后 Qwen3 冷态 14.8 s、热态 `firstPcmMs=842 ms / elapsedMs=5811 / audioMs=5120`）。
   - 也可用命令核对/设置：
     ```powershell
     & $adb shell settings get secure tts_default_synth
     & $adb shell settings put secure tts_default_synth com.longmao.tts
     ```
   - 点击系统 TTS 设置里的「试听示例」，应能听到当前音色朗读，`LongmaoSystemTts` 有绑定与合成日志。
2. **音色列表**
   - 查看系统音色列表：应同时出现「极速档」中文/英文与「高质量档」多语种。新建/删除音色并重新初始化客户端后列表应更新。
3. **TalkBack / 读屏**
   - 开启 TalkBack，焦点移动到文本上触发朗读；记录**首次朗读**（含模型加载）与**第二次热态**的起播延迟、是否被读屏超时跳过/截断；焦点切换或点停止应立刻中止。
   - 重点观察：Qwen3 首次约 1.8 s 加载 + 首片合成，TalkBack 是否可接受；ZipVoice 冷加载耗时。
4. **第三方 `TextToSpeech` 调用**
   - 用最小测试应用或支持自选 TTS 引擎的阅读类应用，显式指定引擎 `com.longmao.tts`（Android 11+ 客户端 manifest 需声明 `<queries>` 的 `android.intent.action.TTS_SERVICE`）。
   - 分别验证：中文/英文 `speak`；`setSpeechRate(0.7 / 1.0 / 1.3)` 对 ZipVoice 生效、Qwen3 保持 1.0×；`stop()` 中途打断；`synthesizeToFile` 产出可播放文件；`setPitch` 忽略；`getVoices` 与默认语音选择符合预期。
   - 日志核对 `LongmaoSystemTts` 是否有 `no usable voice`、`callback unavailable`、`synthesis failed`、`synthesis cancelled` 等异常。

通过标准：系统设置能发现并选中；`speak` 中文正常出声；`stop` 能中断且下次合成正常；`synthesizeToFile` 文件可播放；语速映射正确；无崩溃。首次冷启动延迟、读屏超时等风险如实记录，作为下一轮预热/缓冲优化的依据。

### T6 风险观察清单（不单独判失败，但必须记录）

| 风险 | 观察点 | 证据 |
| --- | --- | --- |
| 系统 TTS 首句冷加载 | TalkBack/第三方是否超时、是否被截断 | `LongmaoQwen` / `LongmaoPerf` / 计时 |
| `onSynthesizeText` 线程回调兼容性 | 目标 ROM 上是否正常 `start/audioAvailable/done/error` | `LongmaoSystemTts` |
| Qwen3 HTP 环境变量前置 | 探测结果是否变化、有无原生崩溃 | `LongmaoQwen` |
| 编解码后端兼容（F32） | Vulkan / HTP / CPU 是否能加载，是否自动回退，Adreno 是否再出现 shader link 崩溃 | `LongmaoQwen` / `QwenNative` |
| ICL 缓存失效/串音 | 换音色、切引擎、重启后缓存是否清空，输出是否仍是该音色 | `QwenNative` + 听感 |
| KV 2048 越界保护 | 长文本、max_new_tokens=4096、超长参考原文 | `QwenNative` + `LongmaoPerf` |
| 长文流式供不上播放 | 块间是否出现可感知等待 | 人工听感 + `elapsedMs/rtf/gapsMs` |
| ZipVoice RTF > 1 | 骁龙各线程档位真实差距 | `LongmaoPerf` |

## 4. 数据记录模板

每次测试把日志中的原始字段抄到下表（同一用例热态重复 2 次，记第 2 次）：

| 日期 | 设备/序列号 | 版本 | 用例 | 引擎 | 线程/原文 | 文本 | loadMs | firstPcmMs | elapsedMs | audioMs | rtf | gapsMs | backend/lang | 结论/备注 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
|  |  |  |  |  |  |  |  |  |  |  |  |  |  |  |

问题记录需附：复现步骤、预期/实际、`LongmaoPerf` 或 `LongmaoSystemTts` 原始日志行、是否稳定复现。

## 5. 退出标准

- **P0 全通过**：T0（重导 pack-v5 与旧包拒绝）、T1、T2、T3 停顿层次、T5 系统发现 + `speak` + `stop` + `synthesizeToFile`。
- **P1 有完整基线**：T4 双引擎各线程/后端数据、T4c v0.9.2 优化数据（F32 Codec 稳定性、ICL 命中与延迟、KV 2048 稳定性与内存、3 线程热态 RTF）；记录流式是否存在断音及系统 TTS 首句延迟。
- 若 T3 实听认为某档停顿过长/过短，记录建议值，下一轮只调整 `SpeechPauses` 常量并复测 P1–P4。
- 所有测试完成后更新本文件回填结果，并把发现的问题按优先级进入下一轮优化。