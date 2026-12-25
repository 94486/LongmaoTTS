# 版本记录

本文档集中保存龙猫TTS 的版本变更，README 只保留当前版本的使用说明。更细的逐轮真机记录见 [`device-test-plan.md`](device-test-plan.md)，审查与整改结论见 [`project-review.md`](project-review.md) 和 [`open-source-compliance-review.md`](open-source-compliance-review.md)。

## v1.2.2（2026-12-25）· 修复 VoxCPM 每段开头的无意义首音

**问题与修复**

- 问题：VoxCPM 1.5 是续写式克隆，参考音频若在语音中途结束（音色库中多数自录音/导入音频尾部无静音），模型会把截断的尾音续到每段开头，试听为「无意义声音」。实测当前音色「林」的 5.64s 参考音频尾部无静音、原文末尾「一样」未完整读出，修复前输出前 0.11s 为未对齐浊音，正文 0.18s 才开始。
- 编码参考音色前统一给参考 WAV 末尾补 500ms 静音作为语音结束边界，并把 prompt 缓存键升级为 `voxcpm15-v2-tailpad500`（旧缓存自动失效，下次使用该音色时自动重新提取；不修改用户原始参考音频，也不影响 Qwen3）。
- 新增 `LeadingSilenceGate`：边生成边播时先扣住纯静音分片，检测到起音后再开始回调（5ms 窗 RMS ≥ -58 dBFS，保留 10ms 预卷），避免补静音后首音前多出数百毫秒空等；最终结果 WAV 与播放流保持一致，并按「已裁静音 + 输出样本 = 引擎报告样本」对账。
- 新增 `LeadingSilenceGateTest` 3 项单测（跨分片去静音与预卷、片内去前导静音、后续分片透传）。

**验证**

- 单测 158 项全通过（25 套件）；`release.ps1 -SkipPacks` 构建双端 APK 成功，离线包 v8 无需重建。
- 真机（骁龙平板，服务端 1.2.2 / versionCode 25，音色「林」，39 字，VoxCPM `CPU + OpenCL + HTP`）：修复后保存的 WAV 时长 10.72–10.73s，0.00s 直接是「风」的气声起音（强制对齐 `风[0.00–0.32]`，ASR 全文正确），无前导杂音；自动裁掉前导静音 790–800ms（`473,193 + 34,839 = 508,032`，与引擎报告一致，无样本数不一致告警）；最终复跑 `elapsed=6027ms / audioMs=10730 / firstPcm=1218ms / rtf=0.562`。详见 `docs/device-test-plan.md`「0.0.2」。

## v1.2.1（2026-12-25）· 协议统一 MITNC + 关于与鸣谢页

**许可与文档**

- 项目原创部分协议统一为 **MITNC-1.0（MIT + NO CLAUDE）**：根 `LICENSE` 与 APK `assets/licenses/MITNC-1.0.txt` 同步替换；`THIRD_PARTY_NOTICES.md` 仍按上游许可证逐项列明 VoiceBag / VoiceBox 等第三方组件（AGPL-3.0-only 等不变）。
- 离线包构建/校验脚本同步改为写入与校验 `licenses/Longmao-MITNC-1.0.txt`，`NOTICE.txt` 与源码说明更新为 MITNC-1.0 / v1.2.1。
- 文档去掉 Qualcomm QNN 再分发授权的发布阻断项，保留 Qualcomm 专有许可与 NOTICE 随包分发。

**界面**

- 服务端「离线包」页原「关于与许可」卡片改为「关于与鸣谢」入口；客户端「连接」页底部新增同一入口，两包共用独立「关于与鸣谢」页。
- 关于页上方展示软件名称、版本、作者（略懂的大龙猫）、开源地址与开源协议（MITNC-1.0）；下方「开源鸣谢」按模型、推理引擎与运行库、开源组件、构建与测试工具分组，统一列出引入模块的名称与许可协议（可点击查看协议）。
- 修正客户端连接步骤 3 的方位词错误（「上方地址」改为「服务端地址」）。

**验证**

- `release.ps1` 构建与 155 项单测通过；双端 APK 已覆盖安装到骁龙平板（v1.2.1 / versionCode 24），双端「关于与鸣谢」页已真机截图核对。
- T4q VoxCPM RTF 回归：新进程首次 42 字 `rtf=0.57 / firstPcm=0.82s`，热态 3 次 `rtf=0.51–0.53 / firstPcm=0.42–0.44s`；阅读 3 块 0.50–0.51、首音 0.37–0.48 s、0 欠载；系统 TTS 26 字自检 `rtf=1.05`。详见 `docs/device-test-plan.md`「0.0.1」。

## v1.2.0（2026-12-25）· 局域网 TTS 共享 + 独立客户端包 + 全项目合规

**新增能力**

- 新增 `client` flavor：应用名「龙猫TTS 客户端」，包名 `com.longmao.tts.client`。客户端不含离线模型、音色管理与引擎/音色切换，只使用服务端当前音色。
- 服务端新增局域网 TTS 共享：TCP 默认 18765，UDP 发现 18766；6 位配对码换取 token 后自动重连。服务端单次只服务一台设备，忙时直接返回 `BUSY`，不排队；服务端本机合成时共享请求也立即返回忙。
- 客户端提供「朗读」「阅读」「连接」三页：
  - 朗读：文本经服务端流式合成，本机边下边播，支持停止与保存 WAV。
  - 阅读：导入 TXT / EPUB，书架与进度保存，连续跨章朗读，预合成最多领先播放约 45 秒；后台朗读由 `ClientReaderService` 前台服务保活。
  - 连接：手动地址/端口/配对码、UDP 局域网搜索、断开、系统 TTS 状态与自检。
- 客户端注册 `ClientTtsService`，可设为系统默认 TTS，供其它应用通过系统 TTS 调用；服务端在「离线包」页提供「局域网 TTS 共享」卡片。

**协议与实现要点**

- `share/ShareProtocol.kt`：帧 = 4 字节长度 + 1 字节 kind（1=JSON 控制、2=PCM16 音频）+ payload；音频帧含 4 字节 seq 与 4 字节 gapBeforeMs；消息包含 `hello/welcome/synth/begin/end/cancelled/cancel/error/ping/pong`。
- `ShareServer`：每连接一个读循环 + 一个合成协程，音频按约 40 ms 切片下发；`SynthService.trySynthesize` 用 `Mutex.tryLock()` 非阻塞占用引擎；每次请求按 `prefs.activeVoiceId` 当前音色与 `EngineSelector` 解析引擎（VoxCPM 默认，缺原文或非中英文自动回退 Qwen3），支持取消与断线自动取消。
- `ClientSession`：全进程共用一条 TCP 连接 + 一把非阻塞合成锁；`ReentrantLock.tryLock()`，本机已有朗读或系统 TTS 在合成时，第二个请求立即报忙。对「刚取消、正在读回 cancelled 帧」的请求最多等待 6 秒，避免停止后立即重播或切章误报忙。

**真机与 Bug 修复**

- T4k：双包覆盖安装、共享服务开启与监听、UDP 发现/配对/重连、朗读保存 WAV、中文 TXT 连续朗读、日文 TXT 自动回退 Qwen3、系统 TTS 自检、非阻塞策略（第二 TCP 连接、同连接并发 synth、服务端本机合成、断开重连）全部通过；并修复朗读页初始误显示「播放完毕（0:00）」、`ClientTtsService` 失败回调未补 `done()` 导致等待超时、多章阅读按实际播放位置切章、客户端重启后阅读页自动重连。
- T4l：修复停止后立即重播/切章误报 `BUSY`；朗读页区分「朗读完成」与真正播完后的「播放完毕」；已读完书「重读」从第 1 章开始；「准备中…」不再产生假暂停；空正文失败收尾；系统 TTS 卡片显示应用名、去掉技术错误码；客户端连接页区分「当前 / 上次连接音色」；书架删除按钮 48dp 并补无障碍描述。

**合规整改（T4m / T4n）**

- 项目采用 AGPL-3.0-only；新增根 `LICENSE`、`THIRD_PARTY_NOTICES.md`；AGPL 派生源码补 SPDX 与来源头。
- 两端 APK 打入 `assets/licenses/`（AGPL、Apache-2.0、MIT 许可与完整第三方声明）；离线包 v8 打入 `licenses/Longmao-AGPL-3.0.txt`、`sources/README.txt` 与两份运行时对应源码包，`fetch_compliance_sources.ps1` / `build_pack.ps1` / `verify_pack.ps1` 固定哈希校验。
- `THIRD_PARTY_NOTICES.md` 覆盖全部原生组件、模型、65 个 APK 运行时模块、界面图标与仅构建/测试依赖，并新增「开源鸣谢」；APP 界面只保留一行可点击的许可与源码地址。
- 旧 CosyVoice 脚本与本地解锁工具加入 `.gitignore`；详见 [`open-source-compliance-review.md`](open-source-compliance-review.md)。

**文档、注释与界面优化（T4o）**

- README 重写为当前版本使用说明；版本记录集中到本文档；v1.0.0 旧测试方案移到 `testing-history.md`；项目审查、真机测试与合规报告补充当前状态摘要与导航，历史区块明确标注为留档。
- 修正过时注释（CosyVoice 线程/计时/缓冲说明、Qwen 参数作用范围、VoxCPM 加速路线等）。
- 服务端「离线包」页合并两个关于卡片为「关于与许可」；共享说明改为「连接方式 / 使用规则」两段，并修复共享状态文案矛盾。
- 合成页引擎说明分两行、移除高级参数区域的负间距；语音编辑面板把试听/换音频/重录移入独立操作行；各页主要按钮与图标按钮统一为至少 48dp 触控高度；修正阅读页「点击切换目录」误导文案并补充字号按钮无障碍描述；客户端连接页步骤与系统 TTS 说明改为分条展示。
- 155 项单测通过，双端 APK 重打：snapdragon `3b5092f1…a41e`（7,580,084 字节）、client `1a3c4b59…eebc`（7,626,797 字节）；离线包 v8 不变（`5e4e7f06…1065ab`）。T4o 版面调整尚未真机复测。

**收尾状态**：v1.2.0 源码已提交并推送到 GitHub `main`；T4o 双端 APK 已安装到骁龙平板并完成版面核对。Qualcomm QNN 授权问题已在 v1.2.1 从发布阻断项中移除。

## v1.1.1（2026-12-25）· 默认主引擎切到 VoxCPM 1.5

- `Prefs.synthEngine` 默认改为 `voxcpm`；一次性迁移 `default_engine_vox_migrated` 把旧版本落盘的 `qwen3` 重置为 `voxcpm`，之后用户手动切换 Qwen3 会保留。
- 新增 `EngineSelector`：VoxCPM 缺包、音色缺参考原文、音频不足 1.2 秒或文本含中英文以外文字时自动回退 Qwen3；合成页 Snackbar、阅读页日志给出原因；首选 Qwen3 缺包时反向回退 VoxCPM。
- 系统 TTS 默认音色优先 VoxCPM；显式指定 VoxCPM 音色但文本非中英文时，回退到同音色/同语种 Qwen3 条目。
- 合成页引擎按钮改为 VoxCPM 在前，说明文案与离线包页同步；离线包 v8 仅重建 manifest description（71 文件内容不变）。

## v1.1.0（2026-12-25）· 模型路线切换：Qwen3-TTS + VoxCPM 1.5

- 移除 CosyVoice3-0.5B：删除引擎代码、线程选择与语速滑杆；旧 `engine=cosyvoice` 自动迁移为 `voxcpm`；导入与启动时清理旧目录；`PackManifest` 拒绝旧包。
- 接入 VoxCPM 1.5：新增 `VoxNative` / `VoxEngine`，实现 `serve` 管道协议、HTP → OpenCL → CPU 探测与自动回退、HTP 图缓存、参考音色特征缓存、44.1 kHz 流式分片转换、取消与超时看门狗。
- 新增 VoxCPM 预缓冲参数；系统 TTS 暴露 VoxCPM 中/英文音色并按 44.1 kHz 输出。
- 离线包升级到 v8（3.2.0，minAppVersionCode 21）：统一包含 VoxCPM 1.5 与 Qwen3-TTS-0.6B；Qwen Codec 为选择性 F16。
- 选型依据：VoiceBag 同设备基准中 VoxCPM 1.5 短句 RTF 0.504 / 长段 0.462 / 首批 PCM 0.93–1.11 s；CosyVoice3 短句 0.730 / 长段 0.610 / 首批 2.98–7.37 s；Qwen3 短句 0.991 / 长段 0.707。VoxCPM 与 Qwen3 形成中英互补，且主干为 Apache-2.0。

## v1.0.0 及更早

- v1.0.0 / pack-v7：Qwen3 默认主引擎 + CosyVoice3 备用；Qwen ICL 尾部静音与 KV 2048、Codec 选择性 F16、阅读 spans 裁剪与异步落盘、系统 TTS 多语种。
- pack-v6：引入 CosyVoice3，离线包体积上限提升至 6 GB。
- pack-v5 及更早：ZipVoice / sherpa-onnx 与 Qwen3 早期版本，均已停止支持。

## 附录：项目审查更新原文（2026-12-25，按写入顺序归档）

> 以下为当时写入的原始记录，其中 APK 哈希与部分中间结论已被 T4o 最终产物取代，仅作留档。

> **2026-12-25 追加（v1.2.0 · 开源合规整改 T4m）**：落地 `LICENSE`（AGPL-3.0-only）与 `THIRD_PARTY_NOTICES.md`；AGPL 派生源码补 SPDX/来源头；两端 APK 打入 `assets/licenses/`；离线包 v8 打入 `licenses/Longmao-AGPL-3.0.txt`、`sources/{README.txt,voxcpm15-runtime-v8-sources.zip,qwen3-runtime-v7-sources.zip}` 并更新 `NOTICE.txt`；`fetch_compliance_sources.ps1` 固定源码包哈希，`build_pack.ps1`/`verify_pack.ps1` 强制校验；服务端「离线包→关于」与客户端「连接」页各加一行可点击的许可与源码地址（不展开冗长清单），并修正 VoxCPM.cpp 许可标注（Apache-2.0）。`verify_pack.ps1` PASS（75 文件）；单测 155 项通过。新产物：`longmao-tts-snapdragon-1.2.0-debug.apk` 6,654,672 字节 / `caf3f99b00e110aa48edf7d32a3f7d9654a3661807a0038f1510527cd0e42bec`；`longmao-tts-client-1.2.0-debug.apk` 6,938,639 字节 / `38fb0507034c1ab0ebd585490a19bec9e79cde0139a331326cec01266eea541d`；`longmao-tts-snapdragon-pack-v8.zip` 2,300,910,805 字节 / `5e4e7f06c275cfd8b1d2b74bbd6156cb5b3183388b882482491dd1555d1065ab`。**发布前仍须：把 v1.2.0 源码提交并推送到 GitHub；确认 Qualcomm QNN 再分发授权（或公开无 QNN 包）。**

> **2026-12-25 追加（全项目开源许可复核 T4n）**：`THIRD_PARTY_NOTICES.md` 升级为覆盖全项目的许可清单与开源鸣谢——补充 VoxCPM/Qwen/VoxCPM.cpp/qwentts/ggml/ONNX Runtime/OpenCL Headers/soxr/cpp-httplib/yyjson/ming-android 等全部原生与模型组件；逐一列出 APK 运行时解析到的 65 个 AndroidX/Material/Kotlin/Guava/注解模块（均 Apache-2.0）并在第 0 节添加开源鸣谢（含 Material Design Icons 素材）；单列 JUnit/Hamcrest/org.json/NumPy/Gradle/AGP/KGP/JDK 等仅构建测试使用项；修正图标与 VoxCPM.cpp 许可标注。同步复制至 `app/src/main/assets/licenses/THIRD_PARTY_NOTICES.md` 并重建双端 APK（离线包未改）。旧 `tools/quantize_speech_tokenizer.py` 已加入 `.gitignore`。新 APK 哈希如上；单测 155 项通过、BUILD SUCCESSFUL，APK 内 `assets/licenses/THIRD_PARTY_NOTICES.md`（13,362 字节，SHA-256 `4d6df9e472498f423a58a0de22791e7db339e4c72cddd0e48d95b233a97117d2`）已核验含完整鸣谢与 AndroidX 清单。

> **2026-12-25 追加（v1.2.0 · T4l Bug 核查与 UI 细节轮）**：本轮针对双包做 Bug 审计并真机复测。修复：① `ClientSession` 取消后仅对「刚取消的收尾请求」最多等 6 s（覆盖 VoxCPM 原生 64 字块取消边界），解决停止后立即重播、播放中点「下一章」误报「本机正在朗读」；正常并发仍立即 `BUSY` 不排队；② `ClientStudioFragment` 合成结束不再被进度回调提前改写为「播放完毕」，队列真正播空才切「播放完毕」；失败时停 AudioTrack；新朗读前停旧播放器防两段音频拼接；`msText` 固定 `Locale.US`；③ 客户端阅读：已读完书按钮「重读」并从第一章开始；「准备中…」不再产生假暂停（`togglePause` 在播放器未启动前直接返回）；`openBook` 增加加载序号避免快速切书竞态；空正文会失败收尾不再卡播放态；④ UI：两端系统 TTS 卡片默认引擎包名显示为应用名（本机为「天禧AI」），自检失败移除「错误码 -3」等技术文案，客户端连接页区分「当前服务端音色 / 上次连接音色」，书架删除按钮 48dp 并补「删除《书名》」描述。真机复测（T4l）：停止→立即重播等待旧块收尾后正常合成播放、无 BUSY；朗读页 5 s 时显示「朗读完成（VoxCPM 1.5）…」、9 s 时显示「播放完毕（0:06）」；已读完书点「重读」从第 1 章开始并自动跨到第 2 章、书架「已读完」；播放中「下一章」成功；系统 TTS 自检完成（`voices=11`）；删除测试书后书架清空。**155 项单测通过**。产物更新（`tools/release.ps1 -SkipPacks`）：`dist/longmao-tts-snapdragon-1.2.0-debug.apk` 6,654,064 字节 / SHA‑256 `6c65f79f2ce27a5683fd85a9160a6eac5071579c4cbdabe203c9dd425ab325c9`；`dist/longmao-tts-client-1.2.0-debug.apk` 6,803,398 字节 / SHA‑256 `cd3a18aa410d5a25bd3119395068a7486a760584af04db9575d9bccaf1fd539b`；离线包 v8 未变。设备已恢复搜狗输入法、`svc power stayon false`，测试书与 Download 文件已清理，服务端共享保持开启。下方 v1.2.0 块中 APK 哈希为 T4k 收尾时点，已被本轮取代。

> **2026-12-25 更新（v1.2.0 · 局域网 TTS 共享服务 + 独立客户端包）**：应用户决策落地「A 设备做服务端、B 设备做客户端」：主通道 SoftAP / 同 Wi‑Fi + TCP（默认 18765，UDP 18766 局域网发现），蓝牙 P2 仅规划为回退、本期未实现；新增 `client` flavor 独立包 `com.longmao.tts.client`（「龙猫TTS 客户端」）。服务端新增 `share/` 包：帧协议（4B 长度 + 1B kind，JSON 控制 + PCM16 音频帧 40 ms 切片）、配对码换 token、单客户端策略（第二个连接直接 `BUSY` 不排队）、`SynthService.trySynthesize` 用 `Mutex.tryLock()` 非阻塞占用（服务端本机合成时共享请求立即回 `BUSY`）、`ShareService`（`connectedDevice` 前台服务）与「离线包」页共享卡片（开关/地址/配对码/当前服务音色/重置配对码/断开设备）。客户端提供朗读页（流式播放 + 保存 WAV）、阅读页（TXT/EPUB 导入、进度、连续跨章朗读、预合成领先 45 s、`ClientReaderService` 前台服务）、连接页（手动地址/端口/配对码 + UDP 搜索 + 系统 TTS 引导与自检）与 `ClientTtsService`（系统 `TextToSpeechService` 经局域网合成并流式回传 PCM16）；客户端不含离线包导入、音色录入/管理与音色/引擎切换，音色只使用服务端当前音色，引擎由服务端 `EngineSelector` 解析（VoxCPM 默认，缺原文/非中英文自动回退 Qwen3）。`ClientSession` 全进程单连接 + 非阻塞 `ReentrantLock.tryLock()` 合成锁，本机也避免自占/排队。版本 **1.2.0 / 23**；产物 `dist/longmao-tts-snapdragon-1.2.0-debug.apk`（SHA‑256 `453574c6…f15574`）与 `dist/longmao-tts-client-1.2.0-debug.apk`（SHA‑256 `4cb31a59…bb0aa9`，T4k 收尾轮 4 处修复后重打），`tools/release.ps1` 已同步双包与 `SHA256SUMS.txt`。**155 项单测全通过**（新增 `ShareProtocolTest` 8 项，含本地回环验证 connect/synth/音频帧/BUSY）。平板已安装双包并确认系统同时注册两个 TTS 引擎。T4k 真机实测：服务端共享前台服务/监听/配对码正常；客户端 UDP 发现+配对、朗读页流式播放+保存 WAV（VoxCPM 中英 65 字 `rtf=0.66`、首音 1.01 s）、中文 TXT 阅读连续朗读/暂停/继续/读完（`rtf=0.48–0.58`）、日文 TXT 自动回退 Qwen3（`rtf=1.01–1.93`）、系统 TTS 自检（VoxCPM 24 字 `rtf=0.655`）均通过；非阻塞策略经协议脚本实测：第二 TCP 连接 `BUSY`、同连接并发 synth `BUSY`、服务端本机合成时共享请求 117 ms 内 `BUSY`、断开后重新接入正常；并修复四处真机问题（① 朗读页初始误显示「播放完毕（0:00）」；② `ClientTtsService` 失败时 `callback.error()` 后补 `done()`，使系统 TTS 忙时/失败时 17 ms 内触发 `onError` 而非 25 s 超时；③ 客户端多章阅读按实际播放位置切章/显示章节内进度，停止保存实际播放章节、播完才标记「已读完」，预合成不再提前切章；④ 客户端重启后阅读页点「朗读」自动用已存 token 重连）。收尾轮真机复测通过：关闭→重开服务端共享开关（客户端报「服务端已断开连接」→ 重开后自动重连播完）；2 章 TXT 跨章续读、上下章按钮、暂停 2.2 s 保持进度、继续播完、书架「已读完」且停止时保存实际播放章节；在系统设置把默认 TTS 引擎临时切为「龙猫TTS 客户端」并从系统设置页点「播放」（真实外部 App 路径：`ClientTtsService` 绑定、TCP ESTAB、`AudioTrack` 播放 119,952 帧 ≈2.72 s，测后恢复 `com.lenovo.menu_assistant.hd`）。尚未覆盖项：独立 SoftAP 拓扑、任意第三方 APK 调用（仅系统设置 App）、客户端 EPUB 多章复测；蓝牙 P2 回退本期未实现，详见 `docs/device-test-plan.md` T4k 记录。

> **2026-12-25 更新（v1.1.1 · 默认主引擎切到 VoxCPM 1.5）**：应用户决策，默认主引擎由 Qwen3‑TTS‑0.6B 切换为 **VoxCPM 1.5（Q8_0，HTP）**，Qwen3 保留为多语种/免原文兜底引擎。依据 T4i 实测差距：VoxCPM 热态 RTF 0.54–0.68 / 首音 0.39–0.95 s，Qwen3 冷态 RTF 1.39 / 首音 6.47 s、热态 RTF 0.72–0.87；Qwen3 的优势（10 语种、原文选填、seed/高级参数）通过自动回退保留。落地：`Prefs` 默认 `voxcpm` + 一次性迁移 `default_engine_vox_migrated`；新增 `EngineSelector`（缺包 / 音色缺参考原文 / 音频不足 1.2 s / 文本含中英文以外文字 → 自动回退 Qwen3，合成页 Snackbar 提示、阅读页日志记录）；合成页 chip 顺序与文案、离线包页文案、音色选择面板默认引擎、系统 TTS `pickDefaultEntry` 优先 VoxCPM（显式 Vox 音色遇非中英文文本回退同音色 Qwen3 条目）全部同步；APK **1.1.1 / versionCode 22**（SHA‑256 `09f216f8086c0305e673e3ca599a03c97a9a41514eb154eb1aa9227d45a6fb2f`）；离线包 v8 仅重建 manifest description（默认主引擎改为 VoxCPM，SHA‑256 `b089faea876e598c2df1a54778b09e8aaaea375eb386d83e4f18e6290ed96e5a`，71 文件不变，`verify_pack.ps1` PASS）。T4j 真机验证：升级后 `synth_engine` 自动迁移为 `voxcpm`、chip 顺序/默认选中与文案正确、默认合成 VoxCPM（冷 RTF 0.62 / 热 RTF 0.60、首音 0.91–1.08 s）、缺原文音色自动回退 Qwen3 并弹 Snackbar（冷 RTF 0.86 / 热 0.68）、日文章节阅读回退 Qwen3（日志 `engine fallback voxcpm -> qwen3: 文本包含中英文以外的文字`）、手动切 Qwen3 重启保留、系统 TTS 自检默认走 VoxCPM（`voices=112`，`firstPcmMs=421`）、阅读《潮汐邮局》VoxCPM 连续 2 块 RTF 0.52–0.53 且 0 欠载；**147 项单测全通过**（新增 `EngineSelectorTest` 12 项）。详见 `docs/device-test-plan.md` 的 T4j 记录。下文为更早版本审查原文，CosyVoice3 / 默认 Qwen3 相关结论仅作历史参考。

> **2026-12-25 更新（v1.1.0 · 模型路线切换）**：应用户决策，第二引擎由 CosyVoice3‑0.5B 更换为 **VoxCPM 1.5**，当前组合为 **Qwen3‑TTS‑0.6B（默认主引擎）+ VoxCPM 1.5**；CosyVoice3 代码、界面入口、打包与校验逻辑已全部移除，离线包升级为 **v8 / 3.2.0 / minAppVersionCode 21**（压缩 2.14 GiB / 解压 2.59 GiB）。决策依据：① VoiceBag 同设备实测 VoxCPM 1.5（Q8_0，GPU+NPU）短句 RTF 0.504 / 长段 0.462 / 首批 PCM 0.93–1.11 s / ASR 100%，全面优于 CosyVoice3（短句 0.730 / 长段 0.610 / 首批 2.98–7.37 s）与 Qwen3（0.991/0.707）；② CosyVoice3 与 Qwen3 同属阿里，替换为 VoxCPM 形成中英双引擎互补；③ VoxCPM 主干 Apache‑2.0。本机 T4i 实测：VoxCPM 走 Hexagon HTP（首次加载 10.4 s、热打开 2.3 s），42 字冷/热 RTF 0.71 / 0.61、首音 1.34 / 0.73 s；阅读连续朗读 24+ 块 RTF 0.54–0.68、0 欠载；引擎互切与系统 TTS 自检通过；135 项单测通过。下文为 v1.0.0（2026‑12‑24）审查原文，其中 CosyVoice3 相关结论仅作历史参考；当前版本的接入要点与真机数据见 `README.md` 与 `docs/device-test-plan.md` 的 T4i 记录。
