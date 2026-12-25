# 龙猫TTS 真机测试方案（骁龙）

> **当前版本：v1.2.2（versionCode 25）+ 离线包 v8（3.2.0）· 服务端（`com.longmao.tts`）+ 客户端（`com.longmao.tts.client`）双包；主引擎 VoxCPM 1.5，Qwen3‑TTS‑0.6B 兜底**。当前版本的真机验证见下方「0. 当前版本验证」；「0.4」起为历史版本记录，CosyVoice3 已整体移除，旧 v6/v7 包不再被 App 接受。v1.0.0 时期的旧测试方案已移至 [`testing-history.md`](testing-history.md)。

本方案对应四条验收主线：流畅的克隆音色 TTS、录音新建音色、导入音频新建音色、朗读自然且可被系统/其它应用通过系统 TTS 调用。综合审查结论与后续路线见 [`project-review.md`](project-review.md)。

## 0. 当前版本验证（v1.2.2 / v1.2.1 / v1.2.0，2026-12-25）

以下按验证顺序记录 v1.2.2、v1.2.1 与 v1.2.0 的真机结果：VoxCPM 首音修复（T4r）→ 关于与鸣谢页及协议调整（T4p）→ 主链路（T4k）→ Bug 与 UI 细节（T4l）→ 开源合规与文字优化（T4m–T4o）。

### 0.0.2 VoxCPM 首音无意义声音修复（T4r，v1.2.2，2026-12-25）

**问题**：VoxCPM 1.5 是续写式克隆；参考音频在语音中途结束（音色库多数自录音/导入音频经 `trimSilence` 后尾部仅 0–120ms，原文末尾也可能被截断），模型会把尾音残留续到每段开头。实测音色「林」：参考 5.64s、末尾 100ms RMS 仍有 0.147（无尾静音），原文「那眼前最不一样。」而 ASR 只到「那眼前最不。」；修复前输出 0.00–0.11s 为未对齐浊音，正文 0.18s 才起音。

**改动**：`VoxEngine` 编码参考音色前给参考 WAV 末尾补 500ms 静音（不改用户原文件），prompt 缓存键升级为 `voxcpm15-v2-tailpad500`（旧缓存失效，用该音色时自动重提取）；新增 `LeadingSilenceGate`，流式回调与结果 WAV 统一裁掉引擎补静音产生的开头纯静音（5ms 窗 RMS ≥ -58 dBFS 视为起音，保留 10ms 预卷），样本对账加上已裁静音数。新增 `LeadingSilenceGateTest` 3 项单测。

| 检查项 | 结果 |
| --- | --- |
| 离线对比（同种子，音频分析 + Qwen3-ASR 强制对齐） | 原 prompt：0.00–0.11s 浊音（zc≈9 次/20ms）→ 0.12–0.17s 停顿 → `傍[0.16……]` / 正文 0.18s 起；尾补 500ms prompt（对照）：0–0.24s 静音 → `傍[0.24–0.48]`，无前导杂音；内置官方音色对照：0–0.32s 静音 → `傍[0.32–0.48]`，说明问题源于自定义参考音频尾部截断而非声码器固有问题 |
| 单测 | 158 项全通过（25 套件，新增 `LeadingSilenceGateTest` 3 项：跨分片去静音与预卷、片内去前导静音、后续分片透传） |
| 真机：「林」首次重新提取 + 合成 | 覆盖安装 1.2.2 / 25 后首次合成自动生成新缓存（39 帧 / 39936 字节，v2 键），`serve route=htp load_seconds=8.59`，`opened 9418ms`；`elapsed=6061ms firstPcm=959ms rtf=0.526`，音频 11.52s；但补静音后开头有 0.80s 纯静音（0.80s 才起音），随即补 `LeadingSilenceGate` |
| 真机：加入 `LeadingSilenceGate` 后（保存的 WAV 实测） | WAV 时长 10.72s / 472,752 样本；0.00–0.10s 直接为「风」的气声（RMS 0.008–0.032，过零率高），0.12s 进入韵母；强制对齐 `风[0.00–0.32] 从[0.32–0.56] 窗[0.56–0.80]`，ASR 全文正确；裁掉前导静音 800ms（35,280 样本），`elapsed=6307ms firstPcm=1364ms rtf=0.59`，播放 `underruns=0` |
| 最终 APK（含样本对账修正）复跑 | `trimmed leading silence=790ms`、`samples=473193`（+34,839=508,032，与引擎报告一致，无样本数不一致告警）；`elapsed=6027ms firstPcm=1218ms rtf=0.562 audioMs=10730`；保存 WAV 10.73s，0.00–0.10s 为「风」气声、0.12s 韵母，ASR 全文正确；播放 `underruns=1`（uiautomator 抓取期间一次调度抖动；上一次同逻辑为 0） |

### 0.0 关于与鸣谢页与协议统一（T4p，v1.2.1，2026-12-25）

**改动**：项目原创部分协议由 AGPL-3.0-only 统一为 MITNC-1.0（MIT + NO CLAUDE），同步根 `LICENSE`、APK `assets/licenses/MITNC-1.0.txt`、`THIRD_PARTY_NOTICES.md` 与离线包许可文件名；新增服务端/客户端共用的「关于与鸣谢」页（`AboutActivity`），上方展示软件名称、版本、作者（略懂的大龙猫）、开源地址与 MITNC-1.0，下方按模型、推理引擎与运行库、开源组件、构建与测试工具统一列出第三方模块名称与许可协议；修正客户端连接步骤 3 文案；文档不再将 Qualcomm QNN 再授权列为发布阻断项。

**产物**：双端 APK 与离线包 v8 的最新体积、SHA-256 见 `dist/SHA256SUMS.txt`；单测 155 项全通过。

| 检查项 | 结果 |
| --- | --- |
| 安装与版本 | 服务端 `com.longmao.tts`、客户端 `com.longmao.tts.client` 均覆盖安装成功，`versionName=1.2.1 / versionCode=24` |
| 服务端关于页 | ✅ 通过：「离线包」页底部「关于与鸣谢」入口可点击；`AboutActivity` 展示龙猫TTS、版本 1.2.1 · 骁龙版、作者「略懂的大龙猫」、开源地址、MITNC-1.0（MIT + NO CLAUDE）及全部四组开源鸣谢；顶部/底部滚动无截断，返回可用 |
| 客户端关于页 | ✅ 通过：「连接」页底部「关于与鸣谢」入口可点击；页面展示版本 1.2.1 · 客户端，其余内容与服务端一致；连接步骤 3 已显示「填写服务端地址与配对码」 |
| 许可资产 | 两端 APK 均包含 `assets/licenses/MITNC-1.0.txt` 与更新后的 `THIRD_PARTY_NOTICES.md`（哈希与仓库一致）；离线包 v8 包含 `licenses/Longmao-MITNC-1.0.txt`，`verify_pack.ps1` PASS |

### 0.0.1 VoxCPM RTF 回归（T4q，v1.2.1，2026-12-25）

条件：骁龙平板（SM8650Q，Android 16），服务端 `1.2.1 / 24`，当前音色「林」，42 字示例文本，VoxCPM 1.5 走 `CPU + OpenCL + HTP`；合成前后清空 logcat，记录 `LongmaoPerf` / `VoxEngine` / `LongmaoAudio`。本轮未改代码。

| 场景 | 关键实测 |
| --- | --- |
| 新进程首次合成（HTP 图缓存有效） | `serve route=htp load_seconds=2.204`，`opened 2934ms`；`elapsed=6095ms audioMs=10720 firstPcmMs=821 rtf=0.57`；播放 `underruns=0` |
| 42 字热态连续 3 次 | 第 1 次 `firstPcm=440ms elapsed=5640ms audioMs=10720 rtf=0.53`；第 2 次 `420ms / 5681ms / rtf=0.53`；第 3 次 `426ms / 5498ms / rtf=0.51`；均 `underruns=0` |
| 阅读页连续朗读（《潮汐邮局》第 4 章） | 3 块：59 字 `rtf=0.500 firstPcm=432ms audioMs=12960`；39 字 `rtf=0.497 firstPcm=369ms audioMs=10560`；66 字 `rtf=0.512 firstPcm=477ms audioMs=16960`；停止后 `stream released bufferMs=1000 underruns=0`，UI 段落高亮与进度正常 |
| 系统 TTS 自检（VoxCPM） | 引擎热重开 `serve route=htp load_seconds=2.318`；26 字 `elapsed=6032ms firstPcm=724ms audioMs=5760 rtf=1.05`；日志 `system TTS self-test: 系统朗读完成，其它应用可通过系统 TTS 调用` |
| 结论 | 42 字热态 RTF 0.51–0.53、首音 0.42–0.44 s；阅读长块 0.50–0.51、首音 0.37–0.48 s；连续朗读 0 欠载；短句系统 TTS 仍受固定开销影响为 1.05 |

### 0.1 双包主链路（T4k：双端读写、多章续读与系统默认 TTS 通过）

**改动**：新增局域网 TTS 共享服务（`share/ShareProtocol`、`ShareServer`、`ShareClient`、`SharePrefs`、`ShareService`、`ShareBus`、`SynthService.trySynthesize` 非阻塞占用）；服务端「离线包」页新增共享卡片；新增 `client` flavor 独立客户端包（`com.longmao.tts.client`：朗读页、阅读页连续朗读 + TXT/EPUB 导入、连接页 + UDP 搜索、`ClientTtsService` 系统 TTS、`ClientReaderService` 前台服务、`ClientSession` 单连接 + 非阻塞合成锁）。

**产物（T4k 测试时）**：服务端 APK 6,519,460 字节 / `453574c6…f15574`；客户端 APK 6,639,401 字节 / `4cb31a59…bb0aa9`；离线包 v8 `b089faea…d96e5a`。后续 T4m–T4o 仅改许可资产、文案与布局并重打 APK，离线包在合规轮重建为 `5e4e7f06…1065ab`；**当前产物哈希以 `dist/SHA256SUMS.txt` 为准**。设备：SM8650Q 骁龙 8 Gen 3 6 核 / 8 GB 平板（<SNAPDRAGON_SERIAL>，Hexagon v75，Android 16）。

| 项目 | 结果 |
| --- | --- |
| 单测 | 155 项全通过（21 套件，0 失败；新增 `ShareProtocolTest` 8 项：JSON/音频帧往返、断帧 EOF、空音频帧、语种与引擎标签映射、鉴权优先级、本地回环假服务端验证 `ShareClient` 的 hello→welcome→synth→begin/audio/end 与第二连接 `BUSY`） |
| 安装与清单 | 两个 APK 均覆盖安装成功：`com.longmao.tts` 1.2.0（23）、`com.longmao.tts.client` 1.2.0（23）；客户端合并清单只保留 `ClientMainActivity / ClientTtsService / ClientReaderService` |
| 系统 TTS 注册 | `cmd package query-services -a android.intent.action.TTS_SERVICE` 同时列出 `LongmaoTextToSpeechService` 与 `ClientTtsService`；系统默认引擎保持 `com.lenovo.menu_assistant.hd` |
| 服务端共享开启与监听 | 离线包页打开开关后 UI「运行中 / 共享服务已开启，等待客户端连接。服务音色：关。」显示 `<服务端 IP>:18765 或 <热点 IP>:18765`、配对码 `<6 位配对码>`；`ss -ltnu` 确认 `tcp *:18765 LISTEN`、`udp *:18766 UNCONN`；`dumpsys activity services com.longmao.tts` 确认 `ShareService isForeground=true foregroundId=21320 types=0x10`（connectedDevice），通知渠道 `longmao_share_service` 常驻 |
| 客户端发现 / 配对 / 重连 | 「搜索局域网」UDP 发现 2 个服务端；点选填入地址 + 配对码连接后 TCP `<服务端 IP>:<临时端口> ↔ :18765 ESTAB`，状态「已连接 服务端：龙猫TTS v1.2.0 / 当前音色：关 · 默认引擎：VoxCPM 1.5 / 支持 10 语种」；客户端重装后首次调用系统 TTS 能用已存 token 自动重连成功；收尾轮验证客户端进程被系统回收重启后，阅读页点「朗读」同样用已存 token 自动重连成功 |
| 朗读页（VoxCPM 中英混合文本） | 服务端日志 `chars=19,45` 两块共 65 字：`loadMs=10621`（HTP 冷编译）、`firstPcmMs=1014`、`elapsedMs=4526`、`audioMs=6882`、`rtf=0.66`；客户端流式播完显示「播放完毕（0:06）」；点「保存 WAV」写出 `龙猫共享朗读_20261225_113335.wav`（606,860 字节 ≈ 6.88 s，44.1 kHz PCM16 单声道） |
| 阅读页：中文 TXT 连续朗读 | 导入 `t4k_zh.txt`（《潮汐邮局》，1 章 188 字）；VoxCPM 分块 `chars=4→rtf 0.923`（标题短句）、`60→0.479`、`23→0.525`、`51→0.493`、`14→0.579`、`33→0.518`，首音 0.40–0.65 s；UI 进度走到 `0:37 / 0:37` 后按钮回「朗读」；中途「暂停」后 3 s 内进度停在 `0:32 / 0:37`、按钮变「继续」，继续后播完；返回书架显示「已读完」 |
| 阅读页：日文 TXT 自动回退 Qwen3 | 导入 `t4k_ja.txt`（1 章 197 字）；标题显示 `Qwen3-TTS 0.6B`（无手动切换），说明 `EngineSelector` 按日文回退生效；Qwen 分块 `rtf=1.93`（冷态 `firstPcmMs=4318`）、随后 `rtf=1.01` / `1.25`，连续播完 3 块（共约 21.5 s 音频），无崩溃 |
| 系统 TTS 自检（VoxCPM） | 「测试系统朗读」走系统 `TextToSpeech(app, listener, "com.longmao.tts.client")`：绑定 `ClientTtsService`（voices=11）→ 服务端 `VoxEngine synth chars=24 samples=169344 elapsed=2515ms firstPcm=865ms rtf=0.655` → 客户端日志 `系统朗读完成，其它应用可通过系统 TTS 调用`，按钮恢复 |
| 非阻塞：阅读朗读中调用系统 TTS | 修复前发现 `onSynthesizeText` 异步失败只调 `callback.error()`，AOSP `PlaybackSynthesisCallback.error()` 未 start 时不会派发 `onError`，自检按钮一直转圈到 25 s 超时；改为 `failCallback`（`error()` 后补 `done()`）重装后：`remote synthesis failed: BUSY 本机正在朗读，请稍后再试` 到 `系统朗读失败（错误码 -3，可能未连接或服务端正忙）` 仅 17 ms，按钮 1.8 s 内恢复「测试系统朗读」 |
| 非阻塞：同一 TCP 并发 synth | 自写协议脚本（`pair code` 换 token）在同一连接先发长英文 `id=a` 再立即发 `id=b`：`id=b` 立即收到 `{"type":"error","code":"BUSY","message":"上一次请求仍在合成，请先等待或取消"}`；`id=a` 正常 `begin`→240 个音频帧（846,720 字节）→`end {audioMs:9603, rtf:0.582, firstPcmMs:394, engine:"voxcpm"}`；`ping→pong` 正常 |
| 非阻塞：第二 TCP 连接 / 断开重连 | 第一条会话保持时第二条 TCP 握手收到 `{"type":"error","code":"BUSY","message":"服务端已有设备在使用，请稍后再试"}` 后服务端主动关闭；第一条断开后新连接重新 `welcome` 成功（会话清理正常） |
| 非阻塞：服务端本机合成时共享请求 | 服务端合成页点「开始合成」42 字：`VoxEngine synth elapsed=4716ms audioMs=8160 rtf=0.578`；同一时间段共享连接发 `synth` 117 ms 内收到 `{"type":"error","code":"BUSY","message":"服务端正忙（可能正在本机合成），请稍后重试"}`，无音频帧，不排队 |
| 朗读页初始状态修复 | 修复前从未播放也显示「播放完毕（0:00）」（`StreamingPlayer.stop()` 回调 0/0）；`ClientStudioFragment` 仅当 `totalMs > 0` 更新完成文案。重装后首次进入朗读页状态文案为空，正常 |
| 收尾轮：共享开关关闭 → 重开 | 已连接状态下关闭服务端共享开关：`ShareService` 停止、`ss` 中 18765/18766 消失、服务端 UI 显示「共享服务未开启…」；客户端点「开始朗读」立即（约 1 s）显示「合成失败：服务端已断开连接」并回到「未连接 / 尚未连接服务端」；重新开启共享开关后客户端点「开始朗读」用已存 token 自动重连并播完「播放完毕（0:06）」（无手动重配对） |
| 收尾轮：多章 TXT 跨章续读 | 构造并导入 `t4k_multi2.txt`（2 章 85 字：《第一章 清晨》45 字、《第二章 夜晚》40 字）；书架显示「TXT · 2 章 · 85 字」；文章页「上一章 / 下一章」切章正常（第 1/2 章 ↔ 第 2/2 章）；从第一章点朗读，客户端自动重连后连续播完第一章（`0:09 / 0:09`）并自动续读第二章（`0:04 / 0:08` → `0:08 / 0:08`），读完按钮回「朗读」、书架显示「已读完」；中途暂停 2.2 s 进度保持 `0:01 / 0:09`、按钮「继续」，继续后播完；第一章播放中（`0:01 / 0:04`）点停止保存 `progressChapter=0`（实际播放章节），不再误存到预合成的第二章 |
| 收尾轮：跨章显示/进度修复 | 首轮实测发现预合成（领先 45 s）在第一章未播完时就提前把章节标题/进度切到第二章，且停止时可能保存到下一章。`ClientReaderController` 改为记录每章在会话时间轴上的区间，按 `StreamingPlayer` 实际播放位置更新 `chapterIndex/chapterTitle` 与章节内 `chapterPositionMs/chapterTotalMs`，跨章时才 `saveProgress`，读完在 `onStreamCompleted` 中标记；重装后实测：第一章播放期间标题保持第一章、进度 `0:04 / 0:09` 为章节内进度，播完才切到第二章 `0:04 / 0:08`，最终书架「已读完」且 `library.json` `finished=true` |
| 收尾轮：阅读页自动重连修复 | 首轮收尾发现客户端进程重启后 `ClientReaderFragment.onPlayClicked` 先检查 `ClientSession.isConnected`，无连接时直接跳「连接」页，导致已存 token 的自动重连用不上；改为直接调用 `startPlayback()`，由其内 `ClientSession.ensureConnected()` 用已存地址+token 自动重连。重装后启动客户端（未手动连接）进入阅读页点朗读，状态「准备中…」→ 自动连接并正常跨章播完 |
| 收尾轮：真实外部 App 调用（系统默认 TTS） | 在系统设置「文字转语音输出」把首选引擎改为「龙猫TTS 客户端」（确认弹窗确定，`settings get secure tts_default_synth = com.longmao.tts.client`），点设置页「播放」：`dumpsys activity services com.longmao.tts.client` 显示 `ClientTtsService` 已绑定（`binding=AppBindRecord{...:system}`），`ss` 确认 `<服务端 IP>:<临时端口> ↔ :18765 ESTAB`，客户端进程 `AudioTrack` 以 44.1 kHz 播放 119,952 帧（≈2.72 s）后正常停止，证明系统设置 App 经系统默认 TTS 绑定客户端、经局域网服务端合成并播放成功；测后已恢复默认引擎 `com.lenovo.menu_assistant.hd` |
| 收尾与现场 | 已恢复搜狗输入法（`com.sohu.inputmethod.sogou.oem/...SogouIME`）、`svc power stayon false`、`screen_off_timeout=120000`、系统默认 TTS 恢复 `com.lenovo.menu_assistant.hd`；客户端测试书 `t4k_zh` / `t4k_ja` / `t4k_multi2` 已从阅读库删除，`/sdcard/Download/t4k_*.txt` 已删；服务端共享保持开启（18765/18766 监听，配对码 `<6 位配对码>`） |

**T4k 尚未覆盖 / 待后续**：① 独立 SoftAP 热点拓扑未单独实测（本轮仍是同设备回环 Wi-Fi + TCP，协议层不依赖 Wi-Fi）；② 未在任意第三方 APK 中调用，仅用系统设置 App 走真实系统默认 TTS 绑定/合成/播放链路；③ 客户端 EPUB 多章跨章本轮未复测（仅测 TXT 2 章；EPUB 导入解析与 TXT 共用 `BookImporter`/`ClientReaderController`）；④ 客户端外部保存的测试 WAV `龙猫共享朗读_20261225_113335.wav` 仍在 `/sdcard/Android/data/com.longmao.tts.client/files/Music/`（adb shell 无权删除）；⑤ 蓝牙 P2 回退按约定本期未实现。

### 0.2 Bug 核查与 UI 细节（T4l，2026-12-25）

**改动**：`ClientSession` 对刚取消的收尾请求最多等待 6 s（单等待者 CAS，覆盖 VoxCPM 原生 64 字块取消边界），修复停止后立即重播/切章误报 `BUSY`，正常并发仍立即 `BUSY`；`ClientStudioFragment` 状态改为「朗读完成…」→ 真正播完 `onStreamCompleted` 才显示「播放完毕」，失败停播放器、新会话前停旧播放器、`msText` 固定 `Locale.US`；`ClientReaderController/Fragment` 增加已读完「重读」从第 1 章开始、空正文失败收尾、`openBook` 加载序号防竞态、「准备中…」不产生假暂停；`SystemTtsSetup` 增加应用名解析，两端系统 TTS 卡片显示应用名、自检失败移除技术错误码；客户端连接页区分「当前服务端音色 / 上次连接音色」；书架删除按钮 48dp 并补无障碍描述。

**产物**：`longmao-tts-snapdragon-1.2.0-debug.apk`（6,654,064 字节，SHA-256 `6c65f79f2ce27a5683fd85a9160a6eac5071579c4cbdabe203c9dd425ab325c9`）；`longmao-tts-client-1.2.0-debug.apk`（6,803,398 字节，SHA-256 `cd3a18aa410d5a25bd3119395068a7486a760584af04db9575d9bccaf1fd539b`）；离线包 v8 未变（`b089faea…d96e5a`）。单测 155 项通过；双包已覆盖安装。

| 项目 | 结果 |
| --- | --- |
| 系统 TTS 卡片与自检 | 两端状态卡片默认引擎显示「天禧AI」（不再显示 `com.lenovo.menu_assistant.hd`）；客户端连接页显示「当前服务端音色：关 · VoxCPM 1.5」；点「测试系统朗读」`ClientTtsService voices=11`，日志「系统朗读完成，其它应用可通过系统 TTS 调用」，按钮恢复 |
| 朗读页停止后立即重播 | 播放 1.3 s 后点停止、约 0.2 s 后立即点开始：首轮直接命中「本机正在朗读，请稍后再试」；改为 6 s 取消收尾等待后，1.6 s 截图状态为「正在等待服务端合成…」（无 BUSY）；服务端 `LongmaoPerf` 确认旧请求 3.84 s 收尾、新请求 3.81 s 正常完成（`rtf=0.55–0.56`），随后进入播放并显示保存 WAV（该轮截图中的「播放完毕」时机偏早，已在下条修复并复测） |
| 朗读页状态时机 | 合成结束（约 5 s）显示「朗读完成（VoxCPM 1.5），可保存 WAV 或再次朗读。」；约 9 s 音频实际播完后才显示「播放完毕（0:06）」 |
| 阅读：已读完重读 | 导入两章 `bug_book.txt`（85 字）连续播完：进度 `0:09/0:09 → 0:08/0:08`，按钮「重读」；书架显示「TXT · 2 章 · 85 字 · 已读完」；点「重读」后标题立即回 `第 1/2 章 · 第一章 清晨` 并从第一章开始播，自动跨到第二章 |
| 阅读：播放中切下一章 | 第一章播放中约 1.2 s 点「下一章」：先进入「准备中…」，随后自动停旧请求并开始第二章，无 BUSY 报错，标题 `第 2/2 章 · 第二章 夜晚` |
| 删除与现场 | 删除确认框「删除《bug_book》？」→ 删除后书架为空；测试书与 `/sdcard/Download/bug_book.txt` 已删除；恢复搜狗输入法、`svc power stayon false`；服务端共享保持开启，客户端保持已连接 |

### 0.3 开源合规与文字优化（T4m–T4o，2026-12-25）

**内容（T4m / T4n）**：新增 `LICENSE`（AGPL-3.0-only）、`THIRD_PARTY_NOTICES.md`、`tools/fetch_compliance_sources.ps1`；离线包增加 `licenses/Longmao-AGPL-3.0.txt`、`sources/` 对应源码包并更新 `NOTICE.txt`；APK 打入 `assets/licenses/`；服务端「离线包→关于」与客户端「连接」页各一行可点击的许可/源码地址；修正关于页 VoxCPM.cpp 许可为 Apache-2.0；`.gitignore` 排除旧 CosyVoice 脚本与本地解锁工具。T4n 将完整鸣谢与 65 个 APK 运行时模块清单写入 `THIRD_PARTY_NOTICES.md`，补齐 Material Design Icons 等素材与构建/测试组件。未改业务逻辑。

**内容（T4o，文档 / 注释 / 文案与版面优化）**：重写 README 为当前版本使用说明，把版本记录移入 `docs/changelog.md`，把 v1.0.0 旧测试方案移入 `docs/testing-history.md`；重排项目审查、真机测试方案与合规报告的标题和历史区块；修正过时的 CosyVoice / 缓冲 / 线程注释。APP 端：合并「离线包」页两个关于卡片为「关于与许可」；共享说明改为「连接方式 / 使用规则」，修复共享状态「等待连接 + 已连接」并存；合成页引擎说明分两行、参数面板去除负间距；语音编辑操作按钮改为独立行；字号、播放、音色、客户端连接/阅读等按钮统一为至少 48dp 触控高度；修正阅读页章节提示「点击切换目录」与实际交互不符的问题。未改协议与业务逻辑。

**最终产物（T4o 重建）**：`longmao-tts-snapdragon-1.2.0-debug.apk`（7,580,084 字节，SHA-256 `3b5092f19371c2f88c9dc969d82d2303b6b7da4d19ee5e079d1cfa4c0140a41e`）；`longmao-tts-client-1.2.0-debug.apk`（7,626,797 字节，SHA-256 `1a3c4b59607b1a66c89ebb75991cfc7e66c731b59a9f4d172ce602993aeeeebc`）；`longmao-tts-snapdragon-pack-v8.zip`（2,300,910,805 字节，75 文件，SHA-256 `5e4e7f06c275cfd8b1d2b74bbd6156cb5b3183388b882482491dd1555d1065ab`，本轮未改）。`verify_pack.ps1` PASS；单测 155 项全通过；双包构建成功；APK 内 `assets/licenses/THIRD_PARTY_NOTICES.md` 与仓库文件一致（13,362 字节）。

| 检查项 | 结果 |
| --- | --- |
| APK 资产 | 两端 APK 均含 `assets/licenses/{AGPL-3.0,Apache-2.0,MIT-ONNXRuntime,MIT-ggml,MIT-qwentts}.txt` 与 `THIRD_PARTY_NOTICES.md`（哈希与仓库一致） |
| 离线包内容 | 含 `licenses/Longmao-AGPL-3.0.txt`、`sources/README.txt`、两份运行时源码 zip（SHA-256 与 `fetch_compliance_sources.ps1` 锁定值一致）、更新后的 `NOTICE.txt`；manifest 75 文件逐项校验 PASS |
| 真机状态 | T4o 双端 APK 已安装到骁龙平板（`versionCode=23 / 1.2.0`）；T4o 版面与 v1.2.1 关于与鸣谢页均已解锁后截图核对 |
| 待处理 | 无；Qualcomm QNN 授权已不作为发布阻断项（v1.2.1） |


## 0.4 历史版本：v1.1.1 / v8（T4j，2026-12-25，默认引擎切到 VoxCPM）

**改动**：`Prefs.synthEngine` 默认 `voxcpm`（一次性迁移 `default_engine_vox_migrated` 把旧落盘的 `qwen3` 重置为 `voxcpm`）；新增 `voice/EngineSelector.kt`（默认引擎、`isVoxTextSupported`、`voxUnavailableReason`、`resolve`）；合成页 chip 顺序 VoxCPM 在前并默认选中、文案与离线包页文案同步；阅读页 `ReaderController.effectiveEngine` 按章节文本解析；系统 TTS `pickDefaultEntry` 优先 VoxCPM、显式 Vox 音色遇非中英文文本回退同音色/同语种 Qwen3 条目。离线包 v8 仅重建 manifest description（默认主引擎改为 VoxCPM），71 个文件与包内容不变。

**产物**：`longmao-tts-snapdragon-1.1.1-debug.apk`（6,558,246 字节，SHA-256 `09f216f8086c0305e673e3ca599a03c97a9a41514eb154eb1aa9227d45a6fb2f`）；`longmao-tts-snapdragon-pack-v8.zip`（2,295,726,662 字节，71 文件，压缩 2189.4 MB / 解压 2647.1 MB，SHA-256 `b089faea876e598c2df1a54778b09e8aaaea375eb386d83e4f18e6290ed96e5a`，`verify_pack.ps1` PASS）。设备：SM8650Q 骁龙 8 Gen 3 6 核 / 8 GB 平板（<SNAPDRAGON_SERIAL>，Hexagon v75，Android 16）。

| 项目 | 结果 |
| --- | --- |
| 单测 | 147 项全通过（20 套件，0 失败；新增 `EngineSelectorTest` 12 项：normalize、文本语种判定、Vox 可用保持、缺原文/非中英文文本/缺包回退、两者不可用保持首选、首选 Qwen3 保持与缺包反向回退、音频过短不减回退） |
| 安装 / 迁移 | 覆盖安装 1.1.1；启动后 `shared_prefs` 出现 `default_engine_vox_migrated=true`，`synth_engine` 由旧值 `qwen3` 一次性迁移为 `voxcpm`；旧音色、阅读进度保留 |
| 合成页默认态 | 引擎 chip 顺序：`VoxCPM`（checked=true，bounds [829,616][1111,748]）在前、`Qwen3-TTS` 在后；说明「VoxCPM 1.5（Q8_0）· 默认主引擎 · 需要参考原文 · 中英文 · 44.1 kHz · 不支持语速调节」；切换 Qwen3 时说明「Qwen3-TTS-0.6B · 参考原文可选 · 10 语种 · 不支持语速调节」 |
| 离线包页与重新导入 | 文案「已校验并启用 · 主引擎为 VoxCPM 1.5，可在合成页切换 Qwen3-TTS」「VoxCPM 1.5（Q8_0，默认主引擎）」；重新导入新 v8 约 10 s 完成（显示 `导入：2026-12-25 10:57 · longmao-tts-snapdragon-pack-v8.zip`，3.2.0 / 71 文件）；平板端 `sha256sum` 与 dist 一致（`b089faea…d96e5a`） |
| 默认 VoxCPM 合成（42 字示例文本，音色「关」） | APK 升级后进程内首次打开：`serve route=htp {"load_seconds":9.259,"cpu_threads":4}`、`opened 9997ms`（升级后 codeCache 失效重编译），`synth chars=42 elapsed=5071ms firstPcm=1073ms rtf=0.621`，`LongmaoPerf engine=VoxCPM loadMs=9997 firstPcmMs=1077 elapsedMs=5079 audioMs=8160 rtf=0.62`；UI 结果卡「8.2 秒 · RTF 0.62 · VoxCPM」「首音 1.08 秒 · VoxCPM · CPU + OpenCL + HTP」 |
| VoxCPM 再次启动（同版本新进程，热缓存） | 手动切 Qwen3 并重启验证后再切回 VoxCPM：`serve route=htp {"load_seconds":2.089}`、`opened 2822ms`、`synth elapsed=4893ms firstPcm=905ms rtf=0.600`，`LongmaoPerf rtf=0.60`；证明 HTP 编译缓存可跨进程复用（仅 APK 升级后首次需重编译） |
| 自动回退：音色缺参考原文 | 临时清空示例音色「示例音色 · 康康」的 `promptText`（已备份并在测后原样恢复）：合成页默认仍勾选 VoxCPM，点开始合成后底部 Snackbar「音色「示例音色 · 康康」缺少参考原文，VoxCPM 需要原文，本次改用 Qwen3-TTS …」，进度标题「Qwen3 合成中 · Qwen3 正在合成第 1/1 段…」，结果卡「10.0 秒 · RTF 0.86 · Qwen3」「首音 1.81 秒 · Talker CPU · 编解码 Vulkan + Hexagon · i8mm」（冷态）；热态再跑 `engine=Qwen3 firstPcmMs=442 elapsedMs=6767 rtf=0.68` |
| 手动切 Qwen3 持久化 | 点 Qwen3 chip → `synth_engine=qwen3`；杀进程重启后仍 `qwen3` 且 chip `Qwen3-TTS checked=true`（一次性迁移不会覆盖用户选择）；再点回 VoxCPM → `synth_engine=voxcpm` |
| 系统 TTS 自检（默认优先 VoxCPM） | `voices=112`；点「测试系统朗读」后默认走 VoxCPM：`VoxEngine synth chars=26 samples=176400 elapsed=3973ms firstPcm=420ms rtf=0.993`，`LongmaoPerf engine=VoxCPM firstPcmMs=421 rtf=0.99`，`system TTS self-test: 系统朗读完成，其它应用可通过系统 TTS 调用`（热态 VoxCPM，无需再切 Qwen3 冷启动） |
| 阅读页连续朗读（VoxCPM） | 《潮汐邮局》第 4/8 章，提示「音色：关 · 引擎：VoxCPM 1.5」；连续 2 块：`chars=68 elapsed=6606ms firstPcm=495ms rtf=0.523`、`chars=59 elapsed=5807ms firstPcm=518ms rtf=0.526`，日志 `LongmaoPerf engine=VoxCPM`；点停止 `stream released bufferMs=1000 underruns=0`，UI 回「待朗读 / 开始朗读」 |
| 自动回退：非中英文文本（阅读页） | 推送 2 句日文 TXT 并导入：点开始朗读，日志 `LongmaoReader: engine fallback voxcpm -> qwen3: 文本包含中英文以外的文字`；`LongmaoPerf engine=Qwen3 lang=japanese rtf=0.98 firstPcmMs=1737 audioMs=6400`，停止 `stream released bufferMs=1500 underruns=0`；测后已通过书架「移除阅读记录」删除测试书并删除 `/sdcard/Download/t4j_jp_test.txt` |
| 收尾状态 | 示例音色参考原文已恢复；当前音色恢复为「关」；`synth_engine=voxcpm`、`default_engine_vox_migrated=true`；`svc power stayon false`，`screen_off_timeout=120000`；阅读库仅保留《潮汐邮局》；无 FATAL/崩溃 |

**T4j 观察（非阻塞）**：① 阅读页底部提示固定显示偏好引擎「引擎：VoxCPM 1.5」，实际回退 Qwen3 时仅日志记录（`LongmaoReader: engine fallback …`），界面不单独提示（阅读页自动回退无 Snackbar）；② VoxCPM 升级 APK 后首次打开仍需 ~10 s 重编译 HTP 图，同版本后续启动复用缓存约 2.8 s；③ 全新安装/清除缓存后的首次等待仍为现有「准备中」提示，未做后台预热；④ 系统 TTS「显式指定 VoxCPM 音色 + 非中英文文本」回退分支与 Emoji/繁体边界仅由单测覆盖，真机未单独构造调用方验证。

## 0.5 历史版本：v1.1.0 / v8（T4i，2026-12-25）

**产物**：`longmao-tts-snapdragon-1.1.0-debug.apk`（6,540,941 字节，SHA-256 `c00d5dfe5df3db88ada3b8212a8029ad7ad95a13a192c3e28730a164d16beea7`）；`longmao-tts-snapdragon-pack-v8.zip`（2,295,726,663 字节，71 文件，解压 2.59 GB，SHA-256 `cb87af89f00d401251006262bfaf873b63e08d506c12f388ddd1948edd3e9679`，`verify_pack.ps1` PASS）。设备：SM8650Q 骁龙 8 Gen 3 6 核 / 8 GB 平板（Hexagon v75，Android 16）。

| 项目 | 结果 |
| --- | --- |
| 单测 | 135 项全通过（19 套件，0 失败） |
| 安装 / 导入 | 覆盖安装 1.1.0；旧 v7 目录启动时自动清理；文件选择器导入 v8 约 10 s 完成，App 内「校验」通过；平板端 `sha256sum` 与 PC 一致 |
| 离线包页状态 | 版本 3.2.0（v8）· 71 个文件；大小：解压 2.59 GB · 压缩包 2.14 GB；引擎：VoxCPM 1.5 + Qwen3‑TTS‑0.6B |
| VoxCPM 探针与加载 | `acceleration probes: gpu=true htp=true`；`serve route=htp {"load_seconds":9.70255,"cpu_threads":4}`，首次打开 10.4 s（含 HTP 图编译并写入 `codeCacheDir/voxcpm15`）；切换 Qwen3 后再切回重新打开 2.3 s |
| VoxCPM 42 字（官方示例文本，当前音色「中文 · 6.2 秒 · 采访」） | 冷态：`loadMs=10424 firstPcmMs=1343 elapsedMs=5761 audioMs=8160 rtf=0.71`；热态：`firstPcmMs=730 elapsedMs=4948 audioMs=8160 rtf=0.61`；第 3 次（切回后）`firstPcmMs=947 elapsedMs=5053 rtf=0.62`；UI 结果卡显示「RTF 0.62 · 首音 0.95 秒 · VoxCPM · CPU + OpenCL + HTP」 |
| 引擎共存切换 | VoxCPM 合成 → 切 Qwen3：正常释放 Vox 并加载 Qwen3（冷态 `Total 10485.8 ms, RTF 1.181`，`LongmaoPerf rtf=1.39`，`backend='Talker CPU · 编解码 Vulkan + Hexagon · i8mm'`，UI 显示 RTF 1.39 / 首音 6.47 s）→ 切回 VoxCPM：重新打开 2.3 s 后正常合成 |
| 阅读页连续朗读（VoxCPM，后台跨章） | 《潮汐邮局》从第 1 章第 6/11 段起播，约 6 分钟连续读完至第 4/8 章第 3/9 段（已播放 05:54，UI「正在朗读 · 预合成中」），共 24+ 分块：`chars=14–68`，`elapsedMs=1501–10949`，`firstPcmMs=391–645`，`rtf=0.54–0.68`；`LongmaoAudio` 无 underrun 记录；点「停止」后 `stream released bufferMs=1000 underruns=0`，UI 回到「待朗读 / 开始朗读」，无崩溃 |
| 系统 TTS 自检 | `LongmaoTextToSpeechService` 启动，`voices=112`（8 个音色 × VoxCPM 中/英 + Qwen3 10 语种，重名去重后 112）；系统已识别本应用；默认中文音色优先 Qwen3，自检触发 Vox→Qwen 切换并完成朗读，`LongmaoPerf rtf=2.23 (cold, audioMs=4480)`，日志 `system TTS self-test: 系统朗读完成，其它应用可通过系统 TTS 调用` |
| 音色页 | 8 个音色 · 8 个可用（全部带参考原文，VoxCPM 与 Qwen3 均可选） |
| 内存 | VoxCPM HTP 加载并朗读后 `TOTAL PSS 2,157,337 KB`（Native Heap 1.90 GB），无 OOM/重建 |
| 异常日志 | 应用侧无 FATAL/失败/超时日志（仅系统 Play 服务联网失败等无关日志） |

**T4i 观察与待后续处理（非阻塞）**：① 系统 TTS 自检从 VoxCPM 切到 Qwen3 冷启动约 10 s，短句冷态 RTF 2.23，仍属 Qwen 冷态既定表现；② 系统 TTS 默认优先 Qwen3，VoxCPM 系统音色需调用方显式指定音色名（本次未单独用第三方客户端指定 Vox 音色实测）；③ VoxCPM 非 HTP 芯片的 OpenCL/CPU 回退路线未在真机触发（本机 HTP 探测成功）；④ VoxCPM 首次 HTP 打开 10.4 s 期间界面为「准备中」，阅读页首块起播需等待此次编译；⑤ 阅读测试中屏幕曾超时息屏（朗读在后台继续正常），测试完成后已恢复 `svc power stayon false` 与 120 s 息屏设置。

## 1. 测试设备与产物

| 设备 | 序列号 | 系统 / 芯片 | 安装 APK | 离线包 |
| --- | --- | --- | --- | --- |
| 骁龙平板（A 设备，服务端） | `<SERVER_SERIAL>` | Android 16 / SM8650Q 6 核 / 8 GB / Hexagon v75 | `longmao-tts-snapdragon-1.2.0-debug.apk` | `longmao-tts-snapdragon-pack-v8.zip`（format 1，version 8 / 3.2.0，VoxCPM 1.5 + Qwen3-TTS-0.6B） |
| 第二台安卓设备（B 设备，客户端） | `<CLIENT_SERIAL>` | Android 8.0+（minSdk 26），与 A 设备同一 Wi-Fi 或加入 A 的热点 | `longmao-tts-client-1.2.0-debug.apk` | 无需离线包 |

- 包名：服务端 `com.longmao.tts`，客户端 `com.longmao.tts.client`；当前发布包为 debug 签名测试包。
- 当前哈希以 `dist/SHA256SUMS.txt` 为准，不在正文重复固定值。
- 测试证据优先使用页面文字、`adb logcat`、生成 WAV、`dumpsys` 与哈希校验；按用户要求不依赖截屏。文档中的序列号统一使用占位符。

## 2. 测试前准备

```powershell
$adb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
$root = (Resolve-Path .).Path
$serial = "<SERVER_SERIAL>"   # 客户端测试改为 <CLIENT_SERIAL>

# 1. 核对产物哈希
Get-Content (Join-Path $root "dist\SHA256SUMS.txt")

# 2. 覆盖安装双端 APK（保留音色、书架与设置）
& $adb -s $serial install -r (Join-Path $root "dist\longmao-tts-snapdragon-1.2.0-debug.apk")
& $adb -s $serial install -r (Join-Path $root "dist\longmao-tts-client-1.2.0-debug.apk")

# 3. 清空并采集日志（另开终端保持）
& $adb -s $serial logcat -c
& $adb -s $serial logcat -v time -s LongmaoPerf:V LongmaoQwen:V LongmaoLang:V LongmaoSystemTts:V LongmaoShare:V ClientReader:V QwenNative:V *:S |
  Tee-Object -FilePath (Join-Path $root "logs\snapdragon-v1.2.0.log")
```

- `LongmaoPerf`：每次合成输出 `engine`、`chunks`、`stream`、`gapsMs`、`loadMs`、`firstPcmMs`、`elapsedMs`、`audioMs`、`rtf`、`backend`。
- `LongmaoShare`：共享服务启停、配对、请求、忙拒与断开原因。
- `LongmaoSystemTts`：系统 TTS 绑定、音色选择与朗读结果。

## 3. 当前版本回归用例（v1.2.0）

### S1 安装、升级与离线包（P0）

1. 在已装旧版（v1.1.x / v6 或 v7 离线包）的设备上覆盖安装 v1.2.0 服务端 APK：音色、书架、进度与设置保留；旧引擎 `cosyvoice` 或旧默认引擎迁移为 VoxCPM；旧 v6/v7 离线包应提示需要重新导入 v8。
2. 导入 `longmao-tts-snapdragon-pack-v8.zip`：确认校验通过、离线包页显示两个引擎、默认主引擎为 VoxCPM 1.5。
3. 故意选错 zip：提示具体校验失败原因，当前已启用模型不变。

### S2 音色与引擎（P0）

1. 录音新建：按提示朗读 3–10 秒，保存后参考原文自动填入；试听、重录、换音频、改原文可用。
2. 导入音频新建：源文件保持原格式与原文件名，不重编码；试听正常。
3. 引擎适配：VoxCPM 行显示「可用 / 缺原文 / 音频不足 1.2 秒」；Qwen3 行显示「可用（可免原文）」；在「合成」页切换 VoxCPM / Qwen3 后重启 App，选择保持。

### S3 合成、流式与阅读（P0）

1. 「合成」页默认 VoxCPM，42 字左右中文应流式播放并记录 RTF、首音耗时与运行后端；保存 WAV 可用。
2. 切到缺少参考原文或非中英文音色/文本时，自动回退 Qwen3 并提示原因；声明的音频规格与服务端实际输出一致（VoxCPM 44.1 kHz，Qwen3 24 kHz）。
3. 「阅读」页导入 TXT / EPUB：从任意段落开始朗读、暂停/继续、回跳本章、跨章续读、退出后恢复进度正常。
4. 朗读页及系统 TTS 的文案与状态一致：不再出现未播放就显示「播放完毕」、停止后立即重播误报忙等问题；字号 A- / A+ 可点击且区域不小于 48dp。

### S4 系统 TTS（P0）

1. 「离线包」页的「系统 TTS 设置」可打开系统设置，把首选引擎设为「龙猫TTS」；「系统自检」通过并给出当前音色与语种。
2. 在系统设置中改选其它 TTS 引擎或关闭本应用后，自检应给出可读的失败原因，而不是一直转圈。
3. 其它应用/系统设置「播放」示例文本可经系统 TTS 调用本机完成朗读（证据：绑定 `LongmaoTextToSpeechService` + 音频输出）。

### S5 局域网共享与客户端（P0）

1. 服务端「离线包」页开启「局域网 TTS 共享」，核对地址/端口（默认 18765）、配对码与通知栏前台服务。
2. 客户端「连接」页搜索局域网或手填地址 + 配对码连接；重启客户端后自动重连。
3. 客户端「朗读」页播放并保存 WAV；「阅读」页导入 TXT / EPUB 连续朗读、暂停、停止、上下章与后台播放正常。
4. 客户端「系统 TTS 设置」设为首选引擎后，「测试系统朗读」成功；其它 App 的系统朗读经服务端合成并回传播放。
5. 服务端关闭共享开关后，客户端应尽快提示断开并可自动重连；服务端当前音色切换后，客户端下一次朗读使用新音色。

### S6 非阻塞策略（P0）

1. 客户端朗读进行中，再发起第二个请求（同连接并发 / 系统 TTS / 另一条 TCP 连接）应快速返回 `BUSY`，不排队。
2. 服务端本机正在合成时，客户端新请求应快速返回忙，不阻塞本机合成。
3. 停止后立即重播或切章不应误报忙（服务端回传 `cancelled` 后发新请求）。

### S7 文档、文案与版面（P1）

1. 「离线包」页只保留一个「关于与许可」卡片；共享说明分「连接方式 / 使用规则」两段；状态文字不出现「等待连接 + 已连接」并存。
2. 合成页引擎说明分两行展示；高级参数面板在窄屏不出现负间距重叠，按钮触控高度不小于 48dp。
3. 客户端连接页的操作步骤按 1/2/3 展示，系统 TTS 说明按要点分条；所有页面无截断、无错位、无旧品牌残留。

## 4. 数据记录模板

| 用例 | 设备 | 操作 / 文本 | 引擎与后端 | loadMs / firstPcmMs / elapsedMs | audioMs / rtf | 结果与证据 |
| --- | --- | --- | --- | --- | --- | --- |
| S3-1 | 服务端平板 | 42 字中文 | VoxCPM / HTP |  |  |  |

## 5. 退出标准

- P0 用例全部通过；P1 问题已记录并评估影响。
- 双端 APK 与离线包哈希与 `dist/SHA256SUMS.txt` 一致；单测全通过。
- 自动回退、非阻塞忙拒、系统 TTS 调用、客户端连续朗读四条链路均有可复核证据。