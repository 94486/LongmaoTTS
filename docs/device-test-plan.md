# 龙猫TTS v0.9.0 真机测试方案

本方案对应四条验收主线：流畅的克隆音色 TTS、录音新建音色、导入音频新建音色、朗读自然且可被系统/其它应用通过系统 TTS 调用。  
**本轮暂不执行真机测试**，先固化测试步骤、日志字段和记录模板；设备接入后按本方案直接跑完并回填结果。

## 1. 测试设备与产物

| 设备 | 序列号 | 系统 / 芯片 | 安装 flavor | 离线包 |
| --- | --- | --- | --- | --- |
| 骁龙平板 | `<SNAPDRAGON_SERIAL>` | Android 16 / 8 GB | `longmao-tts-snapdragon-0.9.0-debug.apk` | `longmao-tts-snapdragon-pack-v3.zip` |
| 天玑手机 | `<DIMENSITY_SERIAL>` | Android 17 / 天玑 9400+ / 约 11.5 GB | `longmao-tts-dimensity-0.9.0-debug.apk` | `longmao-tts-dimensity-pack-v4.zip` |

- 两个 flavor 包名均为 `com.longmao.tts`，**同一台设备只能装一个**，不可共存。
- 离线包保持不变；若设备上已有对应离线包和音色，直接覆盖安装 APK 即可，覆盖安装不应清掉音色库。
- 按用户要求**不依赖截屏**：证据使用页面文字状态、`adb logcat`、生成的 WAV、`SHA256SUMS.txt` 与 `dumpsys`。
- 文档中的设备序列号统一用占位符表示，实际测试时替换为本机 `adb devices` 显示的序列号，不要把真实序列号写回仓库。

## 2. 测试前准备

```powershell
$adb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
$root = (Resolve-Path .).Path
$serial = "<SNAPDRAGON_SERIAL>"   # 天玑手机改为 <DIMENSITY_SERIAL>
& $adb devices -l

# 核对 APK 哈希与 dist\SHA256SUMS.txt 一致
Get-FileHash (Join-Path $root "dist\longmao-tts-snapdragon-0.9.0-debug.apk") -Algorithm SHA256
Get-FileHash (Join-Path $root "dist\longmao-tts-dimensity-0.9.0-debug.apk") -Algorithm SHA256

# 骁龙平板（天玑手机换 $serial 与 APK 文件名）
& $adb -s $serial install -r (Join-Path $root "dist\longmao-tts-snapdragon-0.9.0-debug.apk")

# 清空旧日志并开始采集（另开一个终端保持运行）
& $adb -s $serial logcat -c
& $adb -s $serial logcat -v time -s LongmaoPerf:V LongmaoQwen:V LongmaoLang:V LongmaoSystemTts:V *:S |
  Tee-Object -FilePath (Join-Path $root "logs\snapdragon-v0.9.0.log")
```

- `LongmaoPerf` 每次合成都输出：`engine`、`chunks`、`stream`、`gapsMs`、`loadMs`、`firstPcmMs`、`elapsedMs`、`audioMs`、`rtf`、`backend`（Qwen3）或 `threads`（ZipVoice）。
- `gapsMs` 为块间插入静音序列，例如 `360/220/90`，用于核对标点停顿类型是否命中。
- 系统 TTS 日志看 `LongmaoSystemTts`。

## 3. 用例

### T0 安装、升级与离线包（双机，P0）

1. 覆盖安装 v0.9.0，确认原有音色、当前音色、离线包状态保留。
2. 进入「离线包」页确认显示已就绪；若未导入则导入对应离线包 zip。
3. 进入「音色」页确认旧音色预览/适配状态正常。

通过标准：不闪退；离线包已就绪；音色列表与当前音色保留。

### T1 录音新建音色（双机，P0，流程回归）

本轮**刻意不改录音交互**，继续验证引导式流程是否顺手：

1. 「音色」页点「录音新建」→ 选一个范本（可点「换一句」）。
2. 点「开始录音」→ 朗读 3–10 秒 → 点「停止录音」。
3. 点「试听录音」→ 点「使用这段」。
4. 检查新建音色编辑页：原文自动带入、名称自动生成（我的音色 / 我的音色 2…）、波形与质量评估可见。
5. 点保存。
6. 追加负例：录不足 1.2 秒或拒绝麦克风权限时的提示。

通过标准：操作步骤与 v0.8.0 一致，没有新增必填项或额外弹窗；保存后新音色置顶，若此前无可用当前音色则自动设为当前；原文与朗读文本一致。

### T2 导入音频新建音色（双机，P0）

准备 3–10 秒清晰人声：`mp3/m4a/wav` 各一个。

1. 「音色」页点「导入音频新建」→ 选文件 → 等待解析。
2. 检查显示 24 kHz 单声道、时长、波形、质量评估、自动名称。
3. **骁龙版**：不填原文直接看适配状态（应显示 Qwen3 可用、ZipVoice 缺原文），保存后是否自动设为当前；再编辑填入原文，双引擎均应变为可用。
4. **天玑版**：不填原文时应提示不可用/需补原文；填入原文后 ZipVoice 变为可用。
5. 试听、换音频、重录、删除分别过一遍。

通过标准：解析不闪退；自动名称去重正确；适配状态与实际引擎一致；保存后可用性判断正确。

### T3 标点感知停顿（v0.9.0 新增，双机，P0）

在「合成」页分别输入以下 4 段文本，跑 **骁龙 ZipVoice、骁龙 Qwen3、天玑 ZipVoice**；每段在日志中核对 `gapsMs` 并主观听感确认停顿层次：

| 编号 | 输入文本 | 预期日志 `gapsMs` | 听感预期 |
| --- | --- | --- | --- |
| P1 段落 | `第一段朗读测试。\n第二段朗读测试。` | `360` | 两段之间有明确换段停顿，明显长于句号 |
| P2 句末 | `清晨的阳光照进窗户，屋里亮了起来。傍晚的时候我们沿着湖边慢慢散步，看见天边的云被晚霞染成了橘红色，远处的山也慢慢暗了下来，湖面上泛起层层波纹，大家都在开心地拍照。夜里我们回到家里，还在回味今天的风景。`（三句共 100 字） | ZipVoice `220/220`；Qwen3 `220` | 句间停顿自然，不拖沓 |
| P3 逗号 | `今天早上我起得很早，洗漱完以后先去楼下买了一份热腾腾的早饭，然后沿着河边慢慢走到公园，坐在长椅上看着来来往往的人群和湖面上游来游去的水鸟，听着树叶沙沙作响，喝着温热的豆浆慢慢发呆，心里觉得特别平静。`（99 字） | ZipVoice 流式 `90/90`、非流式 `90`；Qwen3 `90` | 逗号处停顿比句号短，不机械等长 |
| P4 硬切 | 120 个无标点汉字（`测` 重复 120 次） | ZipVoice 流式 `60/60`、非流式 `60`；Qwen3 `60` | 硬切处停顿最短，不出现突兀长静音 |

通过标准：
- `gapsMs` 与预期边界类型一致（360 / 220 / 90 / 60）。
- 段落 > 句末 > 逗号 > 硬切，主观听感层次清楚；若某档明显过快/过慢，记录建议值，回到 `SpeechPauses` 常量微调。
- 流式与非流式结果一致，无明显爆音/截断。

> 说明：模型自身在句尾已有一定收束静音，日志中的 `gapsMs` 只是额外拼接的静音；以实际听感为准，不只看数值。

### T4 流畅度与性能（骁龙，P1）

统一准备两段测试文本：约 120 字（含段落+句号+逗号）与约 400 字（多段）。每项热态重复 2 次，取第 2 次数据。

1. **ZipVoice 线程档位**：依次切 2 / 3 / 4 / 6 线程，记录 `threads / loadMs / firstPcmMs / elapsedMs / audioMs / rtf / gapsMs`；确认默认 4 线程是否仍最优。
2. **Qwen3**：
   - 记录 `LongmaoQwen` 加速探测结论与 `LongmaoPerf` 的 `backend`（期望关注 `vulkan` / `htp` / `int8` / `i8mm` 实际值）。
   - 有原文 / 无原文各测一次；记录同样字段与 `lang`、`seed`。
   - 切引擎时确认释放另一方内存、不闪退。
3. **流式**：观察首片出现时间、进度条推进、暂停/继续、取消合成、合成完成切入结果卡；长文本若因块间生成慢于播放出现等待/断音，记录发生在第几块和 `elapsedMs`。
4. **结果卡**：重播、拖动、保存 WAV、分享；核对音频时长与 `audioMs` 基本一致。

通过标准：无崩溃/无 ANR；流式可暂停继续和取消；首音延迟、RTF 与后端如实记录；长文如出现等待须标注具体场景。**不预设未经验证的硬阈值**，以 v0.6.0 历史基线（骁龙 ZipVoice 4 线程热 RTF 1.61；Qwen3 免原文 0.74–0.78、有原文 1.05，加载约 1.8 s）作对照，并据此决定后续首块长度/缓冲/线程策略。

### T4b 天玑 ZipVoice 性能（P1）

1. 依次切 4 / 5 / 6 / 8 线程，使用与 T4 相同的 120 字 / 400 字文本，记录 `threads / loadMs / firstPcmMs / elapsedMs / audioMs / rtf / gapsMs`。
2. 确认合成页不出现 Qwen3 入口；天玑包状态正常。
3. 测流式首音、暂停/继续、取消、结果卡、保存 WAV。

通过标准：**首次拿到天玑 ZipVoice 的真实 RTF 基线**；确定默认 6 线程是否需要调整；无闪退/异常发热以外的阻塞问题。

### T5 系统 TTS 与外部调用（双机，P0 核心 + P1 完整）

前置：离线包已导入，至少有一个可用音色（骁龙建议再准备含 Qwen3 的高质量档音色）。

1. **系统发现与默认引擎**
   - 系统「设置 → 文字转语音输出 / TTS」应出现「龙猫TTS 骁龙版 / 天玑版」，可设为首选；也可用命令核对/设置：
     ```powershell
     & $adb shell settings get secure tts_default_synth
     & $adb shell settings put secure tts_default_synth com.longmao.tts
     ```
   - 点击系统 TTS 设置里的「试听示例」，应能听到当前音色朗读，`LongmaoSystemTts` 有绑定与合成日志。
2. **音色列表**
   - 查看系统音色列表：骁龙应同时出现「极速档」中文/英文与「高质量档」多语种；天玑只出现极速档中文/英文。新建/删除音色并重新初始化客户端后列表应更新。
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
| 长文流式供不上播放 | 块间是否出现可感知等待 | 人工听感 + `elapsedMs/rtf/gapsMs` |
| ZipVoice RTF > 1 | 骁龙/天玑各线程档位真实差距 | `LongmaoPerf` |

## 4. 数据记录模板

每次测试把日志中的原始字段抄到下表（同一用例热态重复 2 次，记第 2 次）：

| 日期 | 设备/序列号 | flavor/版本 | 用例 | 引擎 | 线程/原文 | 文本 | loadMs | firstPcmMs | elapsedMs | audioMs | rtf | gapsMs | backend/lang | 结论/备注 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
|  |  |  |  |  |  |  |  |  |  |  |  |  |  |  |

问题记录需附：复现步骤、预期/实际、`LongmaoPerf` 或 `LongmaoSystemTts` 原始日志行、是否稳定复现。

## 5. 退出标准

- **P0 全通过**：T0、T1、T2、T3 停顿层次、T5 系统发现 + `speak` + `stop` + `synthesizeToFile`。
- **P1 有完整基线**：T4 骁龙双引擎各线程/后端数据、T4b 天玑 4/5/6/8 线程数据；记录流式是否存在断音及系统 TTS 首句延迟。
- 若 T3 实听认为某档停顿过长/过短，记录建议值，下一轮只调整 `SpeechPauses` 常量并复测 P1–P4。
- 所有测试完成后更新本文件回填结果，并把发现的问题按优先级进入下一轮优化。