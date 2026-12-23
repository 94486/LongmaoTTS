# 龙猫TTS（LongmaoTTS）

Android 端离线声音克隆 TTS。当前版本 **v0.9.0**，两个方案独立成不同形态：

- **骁龙版**：统一离线包同时包含两个引擎，导入一次后自由切换：
  - **极速档 · ZipVoice‑Distill**（sherpa‑onnx 2.0.4 · ONNX Runtime CPU · int8）：出声快，支持语速调节，参考原文必填；流式播放为文本块级（多段文本会把首块缩短到 32 字以内加快首音）。
  - **高质量档 · Qwen3‑TTS‑0.6B**（qwen3‑android ggml 运行时 · Talker Q4_K_M + 12 Hz Codec）：更贴近原声，参考原文可选（留空走音色特征模式，填写走完整上下文克隆），支持 seed、高级采样参数、语种自动识别与原生分片级流式播放（边生成边播），不支持语速调节，首次合成需加载数秒。
- **天玑版**：Qwen3 在天玑上实测不可用，已彻底移除该方案；App 只使用 **ZipVoice‑Distill**，配套离线包 `longmao-tts-dimensity-pack-v4.zip` 只含 ZipVoice 模型与 Vocos 声码器（压缩包 149.5 MB / 解压 195.2 MB），不再下载或安装 1.3 GB 的 Qwen3 资源。

## 交付物（dist/）

| 文件 | 说明 |
| --- | --- |
| `longmao-tts-snapdragon-0.9.0-debug.apk` | 骁龙版 App（仅 arm64‑v8a，debug 签名；ZipVoice + Qwen3 双引擎，含系统 TTS 服务） |
| `longmao-tts-dimensity-0.9.0-debug.apk` | 天玑版 App（仅 ZipVoice，无 Qwen3 入口，含系统 TTS 服务） |
| `longmao-tts-snapdragon-pack-v3.zip` | 骁龙 · 统一离线包（极速档 + 高质量档，含 Vulkan / Hexagon HTP 加速库；解压约 1.46 GB） |
| `longmao-tts-dimensity-pack-v4.zip` | 天玑 · ZipVoice 专用离线包（仅极速档 + Vocos 声码器；解压约 195 MB） |
| `SHA256SUMS.txt` | 以上四个文件的 SHA‑256 |

APK 与离线包分离：APK 约 20 MB，每套方案只需一个离线包 zip，在 App「离线包」页导入一次。

## 安装与使用

1. 按机型安装对应 APK（骁龙版 / 天玑版；两者同包名 `com.longmao.tts`，互相覆盖，不共存）。
2. 把对应方案的离线包 zip 传到手机，打开 App →「离线包」页 →「导入离线包 (.zip)」。
   导入会校验方案、清单、逐文件大小与 SHA‑256，全部通过后才原子替换旧模型；失败不动原有模型，并给出中文原因。天玑版只接受不含 Qwen3 的 ZipVoice 专用包，带 Qwen3 的旧统一包会被拒绝并提示。
3. 导入后自动铺示例音色（「示例音色 · 康康」），并把合成页切到可用的引擎。
4. 「音色」页：导入本地音频（mp3/m4a/wav/flac/ogg 等，经 MediaCodec 解码为 24 kHz 单声道）或直接录音（最长 20 秒）；
   每个音色可填名称、参考原文、性别、语言、风格，并给出质量评估与引擎适配状态：
   骁龙版：有原文且音频 ≥ 1.2 秒 → 两个引擎都可用；无原文但音频 ≥ 1.2 秒 → 仅高质量档可用（「可用 · 免原文」）。
   天玑版：ZipVoice 需要原文与音频 ≥ 1.2 秒，仅显示 ZipVoice 适配状态。
5. 「合成」页：选音色 →（骁龙版可选引擎）→ 输入文字 → 开始合成；极速档可调语速 0.7–1.3×。合成采用**边生成边播**：第一片音频到达后进度卡内出现流式播放条（可暂停/继续，不可拖动），播完剩余缓冲后自动切入结果卡，可重播/拖动、保存 WAV、分享。骁龙版选 Qwen3 时可点「高级参数」设置 seed、Talker/Subtalker 采样参数与最大生成长度，高级参数下方会显示当前加速状态；结果卡与 `LongmaoPerf` 日志会给出首音耗时与后端。
   「离线包」页的「运行设置」可调极速档线程数：骁龙版 2 / 3 / 4 / 6 线程（默认 4，实测 4 快于 8），天玑版 4 / 5 / 6 / 8 线程（默认 6）。
6. **被系统和其它应用调用（系统 TTS 引擎）**：先导入离线包并准备可用音色，再到系统「设置 → 文字转语音输出 / TTS」把首选引擎设为「龙猫TTS 骁龙版 / 天玑版」。TalkBack/读屏等系统朗读会自动使用；其它应用用标准 `android.speech.tts.TextToSpeech` 即可调用（显式指定引擎包名 `com.longmao.tts`，Android 11+ 客户端需在 manifest 的 `<queries>` 声明 `android.intent.action.TTS_SERVICE`）。系统音色列表按「音色 · 引擎档位 · 语种」暴露：极速档支持中文/英语（默认，延迟低），骁龙版导入含 Qwen3 的离线包后还会暴露高质量档多语种音色；语速由系统 `setSpeechRate` 映射到 ZipVoice 的 0.7–1.3×，Qwen3 暂不响应语速。系统 TTS 走 `SynthService` 流式回调，边生成边回传 PCM16 给系统，`onStop` 会取消当前合成。

### 双方案差异

| | 骁龙方案 | 天玑方案 |
| --- | --- | --- |
| App 名 | 龙猫TTS 骁龙版 | 龙猫TTS 天玑版 |
| 离线包 | `longmao-tts-snapdragon-pack-v3.zip`（统一包） | `longmao-tts-dimensity-pack-v4.zip`（ZipVoice 专用包） |
| 极速档引擎 | ZipVoice ONNX CPU（默认 4 线程） | ZipVoice ONNX CPU（默认 6 线程） |
| 高质量档引擎 | Talker CPU；Codec 依次尝试 `Vulkan0+HTP0` → `Vulkan0` → CPU，自动回退；CPU 支持 dotprod+i8mm 时用 int8mm 内核；HTP 环境变量在加载加速库前设置 | **无**（Qwen3 已从天玑方案移除，合成页不显示引擎切换） |
| 导入错档/不兼容离线包 | 拒绝并提示 | 拒绝带 Qwen3 的包与骁龙包，只接受天玑专用 ZipVoice 包 |

高质量档的加速方式在加载时探测决定：`QwenDevices.probe(true/false)` 探测 HTP0 / Vulkan0，探测失败会自动逐级回退，无需用户在设置里选择。加速库仅在 Android 12（API 31）及以上尝试，低版本直接用 CPU 运行库；HTP 仅当包内存在 `libggml-htp-v*.so` 时才探测。每个进程只能加载一种 JNI 运行库（cpu 或 accelerated），因此骁龙版一旦尝试加速库，后续即固定使用同一套库并用探测结果选择设备。页面会读取 `Build.SOC_MANUFACTURER`（API 31+）在 SoC 与所选方案不一致时给提醒。

### v0.9.0 变更（标点感知停顿 + 真机测试方案）

- **朗读停顿按边界分级**：
  - `TextChunker` 新增 `SpeechBoundary`（NONE / PARAGRAPH / SENTENCE / CLAUSE / HARD）与 `SpeechChunk`，新接口 `splitDetailed` / `splitStreamingDetailed` 保留每块前切点类型；原 `split` / `splitStreaming` 签名与输出不变。
  - `SpeechPauses` 将边界映射为静音时长：段落 **360 ms**、句末 **220 ms**、逗号/次级标点 **90 ms**、无标点硬切 **60 ms**；不再使用统一 160 ms。
  - `SynthService` 的 ZipVoice（流式/非流式）与 Qwen3（流式/非流式）均按每段 `boundaryBefore` 写入 `SynthAudioPacket.gapBeforeMs`，系统 TTS 与流式播放自动生效；结果合并改用 `AudioMath.concatWithSilence(parts, gaps)` 按段独立补静音。
  - `LongmaoPerf` 日志新增 `gapsMs=...`（如 `360/220/90`），真机可直接核对边界分类是否命中。
- **录音与导入流程**：录音新建保持现有引导式步骤（范本→录音→试听→使用这段→保存），未增加弹窗、必填项或额外操作；保存时自动命名、可用时自动设为当前的既有行为不变。
- **真机测试方案**：新增 [`docs/device-test-plan.md`](docs/device-test-plan.md)，覆盖双设备安装与日志命令、录音/导入回归、P1–P4 停顿核对文本与预期 `gapsMs`、骁龙/天玑性能矩阵、系统 TTS/TalkBack/第三方调用与记录模板。本轮只准备方案，未执行真机测试。
- **测试与发布**：版本升至 0.9.0（versionCode 17）；新增 6 项单测，单测 **96 项/flavor** 通过；双 APK 已重建并更新 `SHA256SUMS.txt`，离线包 `snapdragon-pack-v3` / `dimensity-pack-v4` 未改动。

### v0.8.0 变更（标点感知朗读分段 + 系统 TTS 引擎）

- **朗读分段更合理**：
  - 段落（换行）作为硬边界，段落之间不再被合并成同一块，保留自然停顿；纯标点/符号段落不单独成块。
  - 中文句末标点（。！？!?；;……．）与右引号/右括号始终跟随前一句；超长句优先在次级标点（，,、：:、破折号/波浪号）切分，最后才硬切。
  - 英文句号 `.` 现在会正确切句并保留句间空格（修复原先 `Hello!Another` 粘连），同时保护小数（3.14）、域名（example.com）、常见缩写（Mr. / Dr. / e.g. / U.S. / 姓名首字母）不被误拆；`...` 省略号可断句。
  - 硬切时把紧跟切点的标点/右引号并入前一块，不再出现以“。”开头的碎片块；英文硬切优先在单词边界断开。
  - 流式首块缩短后，剩余部分在首块内部重新合并，不再跨原段落粘回同一块。
- **注册为安卓系统 TTS 引擎**：
  - 新增 `LongmaoTextToSpeechService`（`TextToSpeechService`），manifest 以 `android.intent.action.TTS_SERVICE` + `android.permission.BIND_TTS_SERVICE` 导出；系统设置、TalkBack/读屏和任意 `TextToSpeech` 客户端可绑定调用。
  - 每个可用音色按「极速档 / 高质量档 × 语种」暴露为系统 Voice（显示名如「小美 · 极速档 · 中文（中国）」），极速档为默认语音，高质量档仅在骁龙版且离线包含 Qwen3 时出现；同名音色自动加短 ID 去重。
  - `onSynthesizeText` 通过 `SynthService` 真流式回调输出 24 kHz 单声道 PCM16（按 `getMaxBufferSize()` 分片、保留段间 160 ms 静音），`onStop` 取消当前任务；系统语速 100 映射 1.0×（ZipVoice 限幅 0.7–1.3×），Qwen3 暂不响应语速。
  - 新增 `SystemTts` 纯逻辑与 `SystemTtsTest`，覆盖语种匹配、系统语速换算、PCM16 小端编码、重名去重；单测 90 项/flavor 通过。真机仍需验证系统设置识别、TalkBack 与第三方应用实际调用（当前无设备在线）。
- **测试与发布**：版本升至 0.8.0（versionCode 16）；双 flavor debug APK 已重新构建并更新 `SHA256SUMS.txt`，离线包保持 `snapdragon-pack-v3` / `dimensity-pack-v4` 未变。

### v0.7.0 变更（骁龙 Qwen3 加速、高级参数与语种、边生成边播）

- **骁龙 Qwen3 加速体验**：
  - 调整加载顺序：`libqwen3_cpu_features.so` → 设置 `GGML_VK_CACHE_DIR` 与 HTP 环境变量（存在 `libggml-htp-v*.so` 时）→ `System.load(libqwen3_jni.so)` → `System.load(libqwen3_checkpoint.so)` → `probe(true)` → `probe(false)`，确保 ggml 在库加载阶段就能读到 Hexagon/Vulkan 配置；HTP 探测失败时清理全部 `GGML_HEXAGON_* / GGML_ENABLE_HEXAGON` 环境变量。
  - 新增 `QwenAccel`：解析包内 HTP 库版本列表、输出 SDK/SoC/型号/硬件平台摘要；合成页 Qwen3 引擎说明下方实时显示「当前加速：…」；结果卡与 `LongmaoPerf` 日志显示首音耗时和实际后端（如 `Talker CPU · 编解码 Vulkan · i8mm`）。
  - 按用户要求**不增加**「仅 Vulkan / 仅 CPU」开关，全部由探测结果自动选择与回退。
- **Qwen3 高级参数与语种自动识别**：
  - 新增 `QwenOptions` 与 `QwenAdvancedSheet`：支持 `seed`（-1 随机或固定整数可复现）、`do_sample`、`temperature`、`top_k`、`top_p`、`repetition_penalty`、Subtalker 对应采样参数、`max_new_tokens`（1–4096）；输入框逐项中文校验，支持一键恢复默认；参数以 JSON 持久化在 `SharedPreferences`，损坏或越界自动回落默认值。
  - `QwenEngine.synthesize` 改为调用 `Engine.synthesizeConfigured` 传入全部参数，并在原生 `Sink.receive` 同步回调 PCM 分片。
  - 新增 `QwenLanguageDetector`：优先用系统 `TextClassifier` 检测语种（置信度 ≥ 0.9），不可用或低置信度时按假名→日语、谚文→韩语、西里尔→俄语、汉字/拉丁主导兜底；目标文本与参考原文语种不同则清空参考原文（只取音色特征），同语种保留完整上下文克隆；`LongmaoPerf` 与 `LongmaoLang` 记录识别结果。
- **流式合成与边生成边播**：
  - 新增 `StreamingPlayer`：后台线程把配方分片持续写入 `AudioTrack`（`ENCODING_PCM_FLOAT`，24 kHz 单声道），支持暂停/继续、音频焦点与耳机拔出自动暂停、实时播放进度；AudioTrack 创建/写入失败会回调降级，不阻塞合成。
  - `SynthService.synthesize` 新增 `stream / onAudio / onFirstAudio`：Qwen3 为原生回调分片级真流式；ZipVoice 为文本块级流式，多段文本用 `TextChunker.splitStreaming` 把首块缩短到 32 字以内（单块短文本保持原样），块间仍插入 160 ms 静音并记录首音耗时。
  - 合成页进度卡新增流式播放条（暂停/继续、已播/已缓冲时间、首音耗时），合成完成且剩余音频播完后自动展示结果卡，可重播/拖动/保存/分享；旋转重建时保留流式播放器与进度状态。
- **测试与发布**：版本升至 0.7.0（versionCode 15）；新增 `QwenOptionsTest`、`QwenAccelTest`，扩展 `QwenTextTest`、`TextChunkerTest`，单测 78 项/flavor 全部通过；双 flavor debug APK 已构建并更新 `SHA256SUMS.txt`。当前 `adb devices` 无设备在线，v0.7.0 真机加速探测、高级参数效果与流式首音延迟留待设备接入后实测。

### v0.6.0 变更（最后一轮优化：线程档位、诊断日志与发布整理）

- **线程档位按平台细化**：骁龙改为 2 / 3 / 4 / 6（移除实测更慢的 8 线程，新增 3 线程档），天玑为 4 / 5 / 6 / 8（新增 5 线程档）；旧版保存的不适用档位自动回落到默认档（骁龙 4 / 天玑 6），运行说明中直接给出调优提示。
- **诊断日志增强**：
  - Qwen3 加载时输出加速库类型（accelerated / int8mm）、SoC SDK、包内 HTP 库列表、HTP/Vulkan 探测结果与编解码候选顺序；HTP 探测失败时清理全部 `GGML_HEXAGON_* / GGML_ENABLE_HEXAGON` 环境变量并记录回退原因。
  - 每次合成结束输出 `LongmaoPerf` 日志：引擎、线程数、分块数、加载耗时、纯合成耗时、音频时长与 RTF，便于不截屏直接通过 `adb logcat -s LongmaoPerf LongmaoQwen` 收集真机数据。
- **测试**：新增 `PlanTest`（线程档位包含默认值、非法值回落、双 flavor 档位区分），单测 59 项/flavor。
- **发布**：版本号升至 0.6.0（versionCode 14）；骁龙统一包 `pack-v3` 未改动，天玑专用包 `pack-v4` 重打以修复 manifest 的 `engines` 字段（PowerShell 单元素数组被解包成字符串，App 端报「离线包清单缺少 engines」），`build_pack.ps1` 改为显式 `List[string]` 序列化，`verify_pack.ps1` 增加原始 JSON 类型校验；修复后的 `pack-v4` 已导入天玑手机并显示「已就绪」。双 APK 未受影响，仍为 v0.6.0，已覆盖安装到骁龙平板与天玑手机。
- **天玑 `pack-v4` 新 SHA-256**：`2b6a3b788b6d3a5471cc448a2922e947083a1888c8c673158330e35966394669`（旧包 `4eb2…` 已废弃）。

### v0.5.0 变更（音色管理优化）

- **新建入口直达**：音色库顶部直接提供「导入音频新建」「录音新建」两个按钮，不再经过二次选择弹层；移除旧的 `AddSourceSheet`。合成页选音色面板新增「新建音色」入口。
- **录音新建闭环**：
  - 录音面板内置 3 段 3–10 秒朗读范本，可「换一句」或直接编辑文字；录音时锁定文本，避免原文与录音不一致。
  - 录音自动裁掉首尾静音（-45 dB，保留 120 ms 缓冲）；试听带波形进度；点「使用这段」后可自动把朗读文本带入参考原文，省去手打。
  - 编辑音色页重录后会自动用新朗读文本替换旧原文，避免原文与音频错位。
- **音色库管理**：
  - 新增搜索框，可按名称、原文、风格、声音类型、语言、来源文件名检索（空格分隔多关键词）。
  - 排序改为：当前音色置顶 → 用户音色按最近修改 → 示例音色置底；副标题显示音色数、可用数与占用空间；筛选时显示「显示 x 个 / 共 y 个」。
  - 支持快速重命名（校验空名称与重名）、设为当前、编辑、复制、删除；「更多」里当前音色显示为「当前使用中」。
  - 无匹配结果有独立空状态与「清除搜索和筛选」；未填原文的卡片用警示色提示「点此补充」。
- **编辑面板**：显示音频来源（麦克风录音 / 文件名）、原文字数提示；新音色默认名按文件名或「我的音色」自动去重（我的音色 2、3…）；换音频后若已有原文会提醒核对。
- **测试**：新增 `VoiceLibraryTest` 6 项（搜索、筛选、排序、默认命名、重名、朗读范本），单测 57 项/flavor 通过。骁龙平板已验证音色库新版布局、搜索与无结果状态、录音面板；完整录音保存链路因设备被其他测试占用未完成实测。

### v0.4.1 变更（应用图标重做）

- 新图标：深绿渐变底 + 奶油色龙猫脸 + 暖杏色耳朵 + 4 根圆头声波竖条，替换原先 5 根白条的粗糙图形；主体落在自适应图标 66dp 安全区内。
- `ic_launcher.xml` / `ic_launcher_round.xml` 改为引用矢量渐变背景与新前景，并补充 Android 13+ 主题图标 `ic_launcher_monochrome`（实心脸部挖空声波）。
- 骁龙平板安装 v0.4.1（versionCode 12）实测桌面图标显示正常，原有数据与离线包保留。

### v0.4.0 变更（天玑独立方案 + 两轮审计优化）

- **天玑版彻底移除 Qwen3**：`Plan.supportsQwen=false`；合成页隐藏引擎切换，音色编辑页只显示 ZipVoice 适配，离线包页/关于/运行说明全部改为 ZipVoice 专用文案；天玑专用包 `longmao-tts-dimensity-pack-v4.zip`（`packType=zipvoice`，149.5 MB / 363 文件）不再包含 Qwen3 权重、运行库与许可文件，导入校验拒绝任何带 Qwen3 的包。
- **界面与系统适配**：
  - 根布局统一处理 `WindowInsets`（状态栏/挖孔/导航栏/输入法），不再侵入状态栏；宽度 ≥ 840dp 时改用左侧 `NavigationRail`，主内容与底部弹层限宽居中（`MaxWidthFrameLayout` / 统一弹层限宽），平板不再横跨整屏。
  - 主题固定为 `Theme.Material3.Light.NoActionBar`，补齐 `windowLightNavigationBar`，避免 DayNight 与浅色资源混搭。
  - 次要文字 `text_tertiary` 加深为 `#64716B`（对背景对比度 4.73:1，满足 WCAG AA）。
  - 结果合成完成自动滚动到结果卡；清空草稿改带「撤销」Snackbar；音色卡增加「当前」文字徽标；清除静态像按钮的方案标签；清理 `pack-v1/v2`、第二阶段接入等死文案；音色编辑页提示与 Qwen3 可留空规则对齐；线程/性别/语言 ChipGroup 允许换行；放大试听/⋮/清空/保存/分享触控目标；Slider 增加「播放进度」描述。
- **健壮性与状态**：
  - 合成任务与离线包导入/校验任务改挂 Fragment `lifecycleScope`，旋转/重建视图不中断；合成结果与进度在重建后恢复（不重复自动播放）。
  - 修复 UI 重建后离线包页无 ViewModel 时的重复任务风险；导入走「去补原文/去导包」来源页后，保存/导入成功自动回合成页（离线包页动态拼接方案名，去重 `骁龙方案（骁龙方案）`）。
  - ZipVoice 合成已有 `@Synchronized` 保护释放竞争。
- **天玑说明**：离线包名升至 v4，天玑版 App 不再兼容旧 `dimensity-pack-v3.zip`（含 Qwen3），需使用新的 v4 包；旧版若已装 v3 包会在更新后被识别为不兼容，引导重新导入。
- **测试**：单测 51 项/flavor 通过（新增天玑 ZipVoice 包接受、天玑带 Qwen3 / Qwen3-only / 混入 Qwen3 文件拒绝等用例）；骁龙平板（Android 16）实测新版界面：状态栏/导航栏 insets、侧边导航、限宽布局、清空撤销、合成结果自动滚动、音色编辑弹层按钮完整显示与校验通过。

### v0.3.6 变更（真机迭代）

- **修复**：恢复上次草稿后字数统计一直显示「0 字」→ 先注册 `TextWatcher` 再回填草稿。
- **修复**：合成结束恢复按钮状态时，把旧版单档包缺失的引擎 chip 也一并启用 → 改回按包内引擎重新置灰。
- **诊断**：Qwen3 加载完成后输出日志 `LongmaoQwen: Qwen3 ready in <ms> ms: backend=... vulkan=... htp=... int8=...`，方便排查加速后端。
- **真机修复（v0.3.1–v0.3.5）**：底部导航递归导致导入闪退（加锁）、ZipVoice 补 `vocos_24khz.onnx` 声码器、`slider_seek` 去掉步进解决拖动闪退、底部弹层横屏强制全展开、编辑音色弹层按钮被挤出屏幕。
- **骁龙平板实测（Android 16）**：`pack-v3` 导入约 3 秒；ZipVoice@4 线程热 RTF 1.61；Qwen3 免原文音色热 RTF 0.74–0.78、有原文热 RTF 1.05（Vulkan + i8mm，HTP 未探测到），加载 1.8 秒，进程内存约 2.3 GB；音色导入/编辑/双引擎适配、播放/拖动进度条/保存弹窗、切换引擎释放内存均验证通过。

### v0.3.5 变更

- **统一离线包**：`packType="full"`、`engines=["zipvoice","qwen3"]`，一个 zip 同时装两个引擎；文件名 `longmao-tts-<plan>-pack-v3.zip`，导入目录统一为 `filesDir/models/current`。
- **修复真机 1**：`MainActivity.syncNav` 程序化设置底部导航选中项时触发 `OnItemSelectedListener` 递归导致点「导入离线包」StackOverflow 闪退，已加同步锁。
- **修复真机 2**：ZipVoice 缺少声码器。sherpa-onnx 2.0.4 起 ZipVoice 需要单独的 `vocos_24khz.onnx`（不在模型压缩包里，从 `vocoder-models` 发布页下载），已加入 `models/zipvoice/vocos_24khz.onnx`、`TtsEngine` 传参、清单必需文件与打包/校验脚本。
- **界面**：离线包页改为单张卡片（导入中 / 已就绪 / 未安装三种状态）；合成页引擎切换按包内是否含该引擎置灰并提示；音色适配按已装引擎集合计算。
- 其余延续 v0.2.1：跨引擎释放模型内存、低内存释放 Qwen3、取消信号传入原生 Sink、Qwen3 分块 96 字、音频偏短提示。
- 工程：`tools\build_pack.ps1` 直接产出两个统一包，`tools\verify_pack.ps1` 校验统一包，`tools\release.ps1` 一键测试 + 双 APK + 双包 + 哈希（`tools\build_qwen_pack.ps1` 已并入）。
## 离线包规范（format 1）

公共字段：`format=1`、`packId="longmao-tts-offline"`、`packType`（骁龙统一包 `full`；天玑专用包与旧版单档 `zipvoice`；旧版 `qwen3` 仅骁龙兼容）、`plan ∈ {snapdragon, dimensity}`、`version>0`、`engines`（`full` 需同时含 `zipvoice` 与 `qwen3`；天玑包只允许 `zipvoice`）、`files:[{path,size,sha256}]`；可选 `versionName / minAppVersionCode / displayName / description / createdAt / defaultThreads`。

```
骁龙统一包：longmao-tts-snapdragon-pack-v3.zip  （v3 / 2.0.1，解压 1464.3 MB，379 文件）
├── manifest.json (packType=full, plan=snapdragon, engines=[zipvoice, qwen3])
├── NOTICE.txt
├── models/zipvoice/{encoder.int8.onnx, decoder.int8.onnx, vocos_24khz.onnx, tokens.txt, lexicon.txt, espeak-ng-data/**}
├── models/qwen3/{qwen-talker-0.6b-base-Q4_K_M.gguf, qwen-tokenizer-12hz-F32.gguf}
├── runtime/{libqwen3_checkpoint.so, libqwen3_cpu_features.so, cpu/libqwen3_jni.so, accelerated/**}
├── licenses/{ggml,Qwen3-TTS,qwentts,VoiceBox}-LICENSE.txt
└── voices/demo/{ref.wav, voice.json}

天玑专用包：longmao-tts-dimensity-pack-v4.zip  （v4 / 2.1.0，解压 195.2 MB，363 文件，无 Qwen3）
├── manifest.json (packType=zipvoice, plan=dimensity, engines=[zipvoice], defaultThreads=6)
├── NOTICE.txt
├── models/zipvoice/**（同上，含 vocos_24khz.onnx 与 espeak-ng-data）
└── voices/demo/{ref.wav, voice.json}
```

App 侧限制：路径禁止绝对路径、`..`、反斜杠、冒号、双斜杠；zip 内除 `manifest.json` 外不得有清单外文件；逐文件 size + SHA‑256 校验通过后才启用。安装目录 `filesDir/models/current/`（`receipt.json` 记录 manifest、导入时间、zip 名称与大小）；「校验」可随时重算全部文件哈希。导入前需预留约 3 GB（骁龙统一包）或约 1 GB（天玑专用包）可用空间（zip 拷贝 + 解压 + 旧目录替换余量）。导入新版包时会清理旧的 `filesDir/models_qwen3/` 遗留目录。

运行时是预编译的 `qwen3-android` 动态库，按 JNI 约定最小自写绑定（`com.qwen3.android.Engine`、`dev.renakoni.voicebox.model.qwen3.QwenDevices`），没有抄录 VoiceBag 的 Kotlin 源码；但原生库包含 VoiceBox（AGPL‑3.0）补丁，许可文件已随包附带，**对外公开分发时需遵守 AGPL‑3.0 义务，或从源码重建原生库替换**。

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
- **Qwen3**：`QwenEngine` 加载顺序 `libqwen3_cpu_features.so` →（预置 `GGML_VK_CACHE_DIR` 与 HTP 环境变量）→ `libqwen3_jni.so`（cpu 或 accelerated[/int8mm]）→ `libqwen3_checkpoint.so`；`Engine.open(talker, codec, "CPU", codecDevice)`；`synthesizeConfigured` 传入 `QwenOptions`（默认 temp 0.9 / top_k 50 / top_p 1.0 / rep 1.05，subtalker 同，max_new_tokens 2048，seed -1 随机）。参考音频传 24 kHz 单声道 WAV 路径；HTP 通过 `GGML_HEXAGON_LIBHTP_DIR / GGML_HEXAGON_DEVICES=HTP0 / GGML_ENABLE_HEXAGON=1` 环境变量开启，Vulkan 缓存目录为 `cacheDir`。
- **合成流水线**：`SynthService.synthesize(..., engineId, stream, onAudio, onFirstAudio)` 按引擎路由并支持流式分片。ZipVoice 按 72 字分块（流式多块时首块 ≤ 32 字），Qwen3 按 96 字分块；块间按切点类型插入静音（段落 360 ms / 句末 220 ms / 逗号 90 ms / 硬切 60 ms），支持取消；Qwen3 先用系统语言识别（失败退书写系统判断），参考原文与目标语种不同则置空避免跨语种串音。
- **音色管理**：一音色一目录（`ref.wav` + `meta.json`）；支持导入、录音、编辑、替换/重录、试听、复制、删除、快速切换；参考音频统一 24 kHz 单声道 16‑bit WAV（去首尾静音、截到 15 秒）。极速档要求原文，高质量档原文选填。

## 构建

环境：JDK 21、Android SDK（platform android‑35、build-tools 36.0.0）、Gradle 8.9（wrapper）、AGP 8.7.3、Kotlin 2.0.21。构建前设置 `JAVA_HOME` 与 `ANDROID_HOME` 环境变量。

```powershell
$env:JAVA_HOME="<JDK 21 路径>"; $env:ANDROID_HOME="<Android SDK 路径>"
# 单元测试（每 flavor 96 项）+ 两个方案 APK
.\gradlew.bat :app:testSnapdragonDebugUnitTest :app:testDimensityDebugUnitTest :app:assembleSnapdragonDebug :app:assembleDimensityDebug

# 下载并校验 Qwen3 运行时与权重（首次构建/离线包前需要，可断点续传；天玑包不依赖这些文件）
pwsh tools\fetch_qwen.ps1
# 一键发布：单测 + 双 APK + 两个离线包 + 独立校验 + SHA256SUMS.txt
pwsh tools\release.ps1
# 也可分步执行：
#   pwsh tools\build_pack.ps1                    骁龙统一包 + 天玑专用包（.cache\zipvoice、.cache\qwen3、.cache\demo_voice）
#   pwsh tools\build_pack.ps1 -Target dimensity  只重打天玑 ZipVoice 专用包（不需要 Qwen3 缓存）
#   pwsh tools\build_pack.ps1 -Target snapdragon 只重打骁龙统一包
#   pwsh tools\verify_pack.ps1                   独立校验 dist 下两个离线包
```

单测每个 flavor 96 项：WAV 读写 / 重采样 / 去静音 / 拼接（含按块独立静音）、音频质量评估、原文检查、文本分块与流式首块切分（含段落/标点/英文句号/缩写/小数/域名/右引号合并、切点边界类型与停顿预期）、离线包清单解析与安全校验（骁龙统一包 / 天玑专用 ZipVoice 包 / 旧单档 / 天玑拒收 Qwen3）、已装引擎下的音色适配状态、Qwen 文本语种识别与原文选择、Qwen 高级参数解析与校验、Qwen HTP 版本解析与平台摘要、平台线程档位与回落规则、系统 TTS 语种匹配/PCM16 编码/语速映射/音色重名。

## 已知限制

- **真机覆盖**：v0.6.0 双 APK 曾覆盖安装到骁龙平板（Android 16，8 GB）与天玑手机（天玑 9400+，Android 17）。v0.7.0–v0.9.0 完成代码、单测与构建时 `adb devices` 无设备在线，**尚未装机实测**；设备接入后按 [`docs/device-test-plan.md`](docs/device-test-plan.md) 执行，重点验证：P1–P4 停顿层次与 `gapsMs`（360/220/90/60）、骁龙 Qwen3 HTP 环境变量前置后的探测日志与实际后端、seed/高级采样参数效果、系统语种识别、Qwen3 与 ZipVoice 的流式首音延迟/暂停继续/结果切换、天玑 ZipVoice 流式表现与 4/5/6/8 线程 RTF，以及系统设置能否发现龙猫 TTS 引擎、TalkBack/第三方 `TextToSpeech` 的选音色/语速/停止/合成到文件。可用 `adb logcat -s LongmaoPerf LongmaoQwen LongmaoLang LongmaoSystemTts` 读取测试数据。
- **系统 TTS 限制**：外部应用通过系统 `TextToSpeech` 调用时需要先在 App 内导入离线包并准备可用音色；骁龙/天玑两版同包名，系统里同一时间只能安装一个；系统 TTS 的 `setPitch` 不生效，Qwen3 暂不响应系统语速；`onGetVoices` 在每次绑定时按当前离线包与音色实时生成，导入新包/新建音色后需要让客户端重新初始化 TTS 才能刷新音色列表。
- APK 为 debug 签名；正式分发需配置 release keystore。两个方案同包名，不能在同一台手机共存；音色库位于 `filesDir/voices`，覆盖安装保留，若离线包方案不匹配会清掉旧模型目录。
- Qwen3 运行时为预编译库，同进程只能加载一种 JNI 库：骁龙版固定走 accelerated（API < 31、CPU 不支持 i8mm 或探测失败时自动回退到非 int8mm 库 / CPU 设备，不能退回加载 cpu 库）；骁龙平板实测 HTP 未探到，实际使用 Vulkan0 + int8mm，部分机型开启 HTP 可能不稳定，原生层崩溃无法被 Java 捕获。
- 流式播放当前为会话级实现：合成过程中只支持暂停/继续，不支持拖动；AudioTrack 失败时自动退回“合成完成后播结果卡”；ZipVoice 为文本块级流式（单块短文本无首段提前出声），Qwen3 为原生分片级流式。按设计不提供“仅 Vulkan / 仅 CPU”加速开关，后端完全由加载时探测自动选择与回退。
- Qwen3 常驻内存约 1.3 GB 权重 + 运行时开销，已做切换引擎互斥释放与系统低内存释放，但尚无更细的内存档位策略。
- 天玑方案只保留 ZipVoice 纯 CPU 多线程，不含 Qwen3 与 NPU 路径；天玑专用包 v4 与旧 `dimensity-pack-v3.zip` 不兼容。
- 示例音色为系统中文语音合成生成的播报音色，仅用于首次体验；`test_wavs/` 中的原始样例未打进离线包。


