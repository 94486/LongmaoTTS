# 龙猫TTS 项目审查与决策记录

> 最近更新：2026-12-25 · 当前版本 **v1.2.2**（versionCode 25）· 离线包 **v8 / 3.2.0** · 双端包（服务端 `com.longmao.tts` + 客户端 `com.longmao.tts.client`）
> 当前产物：服务端 APK、客户端 APK 与离线包 v8 的体积和完整哈希见 `dist/SHA256SUMS.txt`。

## 当前结论（v1.2.2）

- **产品形态**：四项核心能力——流畅的克隆音色 TTS、录音新建音色、导入音频新建音色、可被系统与其它应用调用的 TTS——均已在骁龙平板真机验证；v1.2.0 新增局域网 TTS 共享与独立客户端包，客户端支持朗读、TXT/EPUB 连续朗读与系统 TTS，但不含离线模型、音色管理和引擎切换。
- **引擎路线**：默认 **VoxCPM 1.5**（44.1 kHz，中英文，需参考原文），**Qwen3-TTS-0.6B** 作为多语种、免原文兜底；缺包、缺原文、音频过短或非中英文文本时自动回退。CosyVoice3 已全面移除，仅维护骁龙方案。
- **共享与客户端**：同 Wi-Fi / SoftAP + TCP（默认 18765，UDP 发现 18766）；蓝牙 P2 仅规划、未实现。服务端与客户端都以非阻塞方式处理忙请求（立即 `BUSY`，不排队）；客户端沿用服务端当前音色与引擎解析结果。
- **质量状态**：158 项单元测试通过；离线包 v8 75 文件校验通过；v1.2.0 双端主链路、Bug 修复轮（T4l）与共享非阻塞策略已在真机验证。v1.2.1 关于与鸣谢页已真机核对；v1.2.2 修复 VoxCPM 每段开头的无意义首音（参考音尾补 500ms 静音 + 前导静音裁切），真机「林」39 字保存 WAV `风[0.00–0.32]` 起音、无前导杂音；T4q VoxCPM RTF 回归 42 字热态 0.51–0.53 / 首音 0.42–0.44 s，阅读 3 块 0.50–0.51 / 0 欠载，系统 TTS 短句 1.05。
- **合规状态**：项目原创部分统一为 **MITNC-1.0（MIT + NO CLAUDE）**，全量第三方许可与鸣谢整改已完成（见 [`open-source-compliance-review.md`](open-source-compliance-review.md)）；v1.2.2 源码已推送至公开仓库 `main`。Qualcomm QNN 再分发授权不再作为发布阻断项，**当前无公开分发阻断**。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [`README.md`](../README.md) | 当前版本使用说明、离线包规范、构建命令与许可入口 |
| [`changelog.md`](changelog.md) | v1.0.0 至 v1.2.2 的版本变更与决策依据 |
| [`device-test-plan.md`](device-test-plan.md) | v1.2.0–v1.2.2 真机验证记录与当前回归用例 |
| [`testing-history.md`](testing-history.md) | v1.0.0 / v7 时期的旧测试方案与 T0–T7 用例原文（历史留档） |
| [`open-source-compliance-review.md`](open-source-compliance-review.md) | 开源合规审查、整改状态、全量复核与发布前检查清单 |

## 版本里程碑

| 版本 | 日期 | 核心变化 | 验证 |
| --- | --- | --- | --- |
| v1.2.2 | 2026-12-25 | 修复 VoxCPM 首音无意义声音：参考音频尾补 500ms 静音、前导静音门控 | 158 项单测；真机「林」39 字首音干净、前导静音已裁 |
| v1.2.1 | 2026-12-25 | 协议统一 MITNC-1.0；「关于与鸣谢」页与统一鸣谢清单；去掉 QNN 阻断项 | 155 项单测；双端 APK 真机安装；关于页与 T4q VoxCPM RTF 回归通过 |
| v1.2.0 | 2026-12-25 | 局域网 TTS 共享、独立客户端包、全项目开源合规、文档与文案优化 | 155 项单测；T4k / T4l 真机通过；T4o 真机核对 |
| v1.1.1 | 2026-12-25 | 默认主引擎改为 VoxCPM 1.5，Qwen3 自动回退 | T4j 真机通过；147 项单测 |
| v1.1.0 | 2026-12-25 | 模型路线切换为 VoxCPM 1.5 + Qwen3-TTS，移除 CosyVoice3 | T4i 真机通过；135 项单测 |
| v1.0.0 及更早 | 2026-12-24 | Qwen3 默认 + CosyVoice3 备用；ZipVoice / sherpa-onnx 停用 | 见历史测试原文 |

## 当前待办

1. 接入 release 签名后即可正式分发（当前 `dist` 仍为 debug 签名测试包）。
2. 上游细节确认：`qwen3-android` 无独立 LICENSE、`ming-android`/`cl_runtime.h` 单文件归属、`qwentts` 版权行 `The omnivoice.cpp authors`。
3. 后续版本继续维护 MITNC-1.0 与第三方许可清单：每次发布 APK 前同步推送对应源码提交，不创建 Release/Tag。

---
---

## 历史审查原文（v1.0.0，2026-12-24）

> 以下为 v1.0.0 时期审查原文，CosyVoice3、pack-v6/v7、Qwen3 默认主引擎等描述均已过期，仅作审计留档。

> 审查范围（历史）：本仓库 v1.0.0 代码、**133 个单元测试**、`dist/` 产物与 `.cache/` 构建缓存。
> 目标：判断四条验收主线的成熟度、离线包还有多少瘦身空间，并给出后续开发的优先级。真机数据如无特别说明，均来自 6 核骁龙平板（SM8650Q / Android 16 / 8 GB，1×A520 + 4×A720 + 1×X4）。

## 1. 结论摘要

- **核心功能已成型，进入“体验加固 + 精准调优”阶段**：双引擎（CosyVoice3-0.5B / Qwen3-TTS-0.6B）、录音/导入新建音色、应用内合成、TXT/EPUB 阅读与连续朗读、后台播放、系统 TTS 均已打通；当前不适合再重构架构。
- **离线包还有优化空间，但已经进入硬骨头阶段**：`pack-v6.zip` 为 **3.88 GiB（压缩后）/ 4.22 GiB（解压后）**，其中模型文件占解压体积 **98%**、运行时 `.so` 仅占 **2%**。继续压 zip 或删运行库基本没有收益，下一次瘦身必须动模型本身。
- **最值得优先做的模型瘦身实验（本轮已产出候选并完成 PC/骁龙 CPU 验证，见 1.1）**：
  1. CosyVoice 的 `speech_tokenizer_v3.onnx` 做 INT8 weight-only 量化（实际 924.5 → 256.6 MiB；只影响新建音色时的特征提取，风险隔离）；
  2. Qwen3 Codec 从 F32 换成选择性 F16（实际 617.27 → 341.85 MiB，同时省约 275 MiB 权重内存），已通过 CPU 探针但必须作为隔离实验验证 Vulkan/HTP，不能直接替换主包。
- **历史失败带来的硬约束**：Qwen3 的预编译 Vulkan/HTP 推理链路较脆（Q4_K_M Codec 曾因 shader link 失败回退 F32），Qwen 线程二进制补丁也已证明 5/6 线程更慢；因此不再把“改 Qwen 量化/线程数”当作低风险优化，任何改动都必须可回退、限时验证。
- **真机验证进展（2026-12-24 解锁后）**：T4e（Qwen3 270/500 字热态 RTF 0.74–0.80、12 行短对话合并 2 块、4 章 847 字阅读书逐段高亮/整本连续朗读）、T4d（v7 导入校验、Qwen `Vulkan0+HTP0` 热态 RTF 0.72–0.73、Cosy INT8 特征提取与新音色热态 RTF 0.67、6 章书阅读运行优化回归）、T5 P0（系统发现/默认引擎/自检、外部 `speak`/`stop`/`synthesizeToFile`、Cosy 语速映射 12.44/8.72/6.70 s）、T4g（Qwen ICL 尾部静音修复开头渗音、800 ms 流式缓冲、Cosy 原生 `requestStop` 取消与恢复正常、重建 v7 包正式重新导入、最终 APK 冒烟）与 **T4h（Qwen3 1500 ms 缓冲、首块先写再 play 消除启动 underrun、30 s 无 PCM 看门狗；42 字冷/热 `rtf=1.62/0.87`、阅读 75 s 连续 4 块 `rtf=0.79–0.81` 且 `underruns=0`、取消/恢复通过）** 均已实测通过；**v7 已转正为默认发布包，Qwen3 已设为默认主引擎**，v6 保留可回退。
- **当前最值得做的体验/工程项**：T4g/T4h 已补齐“开头异响、播放卡顿、Cosy 首次卡死不可取消、启动 underrun”四项真机可用性短板；剩余主要是 Qwen 冷态磁盘参考缓存（冷态首音 6–8 s）、Qwen Codec 流式块宽（16 帧 = 1.28 s，块间空窗 1.0–1.14 s；1500 ms 缓冲实测已 `underruns=0`，但余量约 0.36 s）的 A/B 验证、Cosy 209 s 卡死根因未彻底证明（已有超时看门狗/取消兜底）与其他边界回归。TalkBack 逐焦点超短句实时朗读与本 TTS 定位不匹配，评估为不适用、不纳入验收。
- **发布前硬性项**：真机全链路回归、release 签名、AGPL‑3.0 合规（VoiceBox/CosyVoice 原生库）与公开仓库隐私检查。

## 1.1 本轮落地结果（2026-12-24 晚更新）

### 离线模型优化（v7 已转正为默认发布包）

| 项 | 结果 | 验证状态 |
| --- | --- | --- |
| `speech_tokenizer_v3.onnx` INT8 | 放弃全量动态 INT8（best 91.29% token 一致率）与静态 QDQ（0.31%）；改用 ORT **8-bit weight-only `MatMulNBits`**（block 128、对称、仅 MatMul 权重）：924.5 → **256.6 MiB**（269,016,222 bytes，SHA-256 `340a0528463be67411cc968dfc9344383feee3ae22b67733ec7bd611047a509d`） | PC 10 样本平均 token 一致率 **98.77%**；骁龙平板 ORT 1.27 探针加载成功，PC/Android 输出逐位一致，演示样本 281/286 = **98.25%**；加载 1.50 s → 0.51 s，热态推理 0.85 s → 1.10 s。**T4d 真机通过**：缺缓存强制走 INT8 提取 `voice_extract_ms=1582.67`，新音色提取 `1512.64 ms`，缓存正常生成；Cosy 热态 RTF 0.63（v6 0.61，样本音频更短）、新音色热态 0.67，无报错/闪退；未做人工听感评分 |
| Qwen3 Codec 选择性 F16 | 只把运行时可按 F16 加载的 162 个权重转 F16（conv/transconv、encoder/decoder transformer、convnext、out_proj、upsample），236 个敏感张量（全部 codebook、encoder vq 主机读取张量、bias/norm/scale/alpha/beta 等）保持 F32：617.27 → **341.85 MiB**（358,456,000 bytes，SHA-256 `8acfd21a8e6fd682f82837eb1df0618cee0e0a21325730da11189f2c156d7110`） | PC GGUF 回读校验 PASS；骁龙平板 CPU 探针：加载自检 PASS、编码 RVQ 码一致 2258/2272 = **99.38%**、解码 SNR 53.84 dB、流式解码 106.16 dB。**T4d 真机通过**：`Vulkan0+HTP0`（HTP0 30 matmuls / Vulkan0 85 matmuls），Qwen 103 字冷态 `rtf=0.94`、热态 `0.72/0.73`（v6 F32 0.74/0.75），首音 0.68–0.69 s，无 shader link / SIGABRT；热态 `CodecDecode` 3.9–4.5 s 但整体 RTF 未回退 |
| 默认离线包 v7 | `dist/longmao-tts-snapdragon-pack-v7.zip`（manifest v7 / 3.1.0 / `minAppVersionCode=20`，默认主引擎 Qwen3），包内文件名保持 `speech_tokenizer_v3.onnx` 与 `qwen-tokenizer-12hz-F32.gguf` 以兼容 App 路径；**3091.7 MiB**（3.02 GiB，3,241,865,014 bytes），解压 **3373.6 MiB**（3.29 GiB）；对比 v6（3968.5 / 4317.0 MiB）分别减少约 876.8 MiB（−22.1%）与 943.4 MiB（−21.9%） | `verify_pack.ps1` 默认校验 PASS；SHA-256 `3b890ab4176f8368e7bc57e8cf583c543ce81be90ff7f058cb234d5fe2bcaf4e`（T4g 重建，含 Qwen ICL 尾部静音修复 + Cosy `requestStop`）；T4d 导入/双引擎回归通过，T4g 正式重新导入并校验设备端 runtime 哈希一致；旧 `pack-v6.zip` 保留作回退 |

- 可复现脚本：`tools/quantize_speech_tokenizer.py`、`tools/convert_qwen_codec_f16.py`（报告 `.cache/qwen3/codec-f16-report.json`）；打包入口 `tools/build_pack.ps1`（默认即 INT8 + F16，输出 `longmao-tts-snapdragon-pack-v7.zip`），校验入口 `tools/verify_pack.ps1`（默认断言 INT8 269,016,222 字节与 F16 358,456,000 字节）。生成与校验哈希已写入 README / `dist/SHA256SUMS.txt`。
- 历史教训继续有效：Q4_K_M Codec 在 Adreno Vulkan shader link 失败、Talker 5/6 线程更慢、强制 GC 对 Qwen 冷态无效。因此 v7 保留 `pack-v6.zip` 作为可随时回退的稳定基线。

### 运行优化（已落地代码与 APK）

- 新增 `reader/AudioSpanTimeline.kt`：`locate(positionMs)` 二分定位（O(log n) 替代每次从 0 线性扫描）；只保留当前 span 前 1 个边界 span，回收更早历史，达到 64 且半数以上可压缩时裁剪。
- `ReaderController` 书架落盘解耦：块内进度走 750 ms 去抖 + `Dispatchers.IO` 异步写 `library.json`；跳章、拖动、停止、读完、切书等关键节点同步写并取消待执行去抖，避免旧快照回写覆盖新进度。
- 新增 `AudioSpanTimelineTest`（3 个用例：1000 span 随机/边界对拍线性扫描、空/越界行为、`replaceLast`/`clear`）、Qwen3 多字/短段优化 7 个单测、`CpuTopologyTest`（4 个）与 `QwenColdTimingTest`（1 个），当前合计 **133 个 `@Test` 全部通过**；`tools/release.ps1` 重新打包 APK。
- **Qwen3 多字/短段 RTF 优化（已落地并通过 T4e 真机 + T4d v7 复测）**：新增 `TextChunker.splitQwenDetailed/packQwenPieces`，合成页与系统 TTS 由逐段 `splitDetailed(96)` 改为跨短段均衡打包（最少块数均分、96+4 尾块重配、无标点长片段按 target 再拆）；阅读页 `BookParser.buildQwenUnits` 章节级跨相邻短段落打包到 96 字，`ReadingUnitSegment` + `AudioSpan.segments` 保留高亮映射，点击打包单元内段落用 `ReadingUnit.sliceFrom` 精确起播；Qwen 加载/合成期间临时提升当前线程到 `THREAD_PRIORITY_AUDIO`。Cosy 64 字段落内行为未改。T4e 真机：270 字热态 RTF 0.74–0.75、506 字 0.79–0.80、12 行短对话合并 2 块 0.73–0.74、无标点 6 行合并 1 块 ≈0.75；4 章 847 字阅读书整本连续朗读完成、逐段高亮与点击起播正常。T4d v7 103 字热态 0.72–0.73。
- 阅读运行优化 T4d 回归通过：6 章书连续朗读自动切章/预合成；暂停停表-继续恢复；快速 3 次下一章准确到第 5 章；拖动后 250 ms 内强杀仍保存新偏移；HOME 后前台服务/通知/进度继续；读完写 `finished=true` 并停服务；无 ANR/FATAL。
- 本轮收尾（2026-12-24）已落地：Cosy 线程按 CPU 拓扑自适应（`CpuTopology`/`ThreadPolicy`/`CpuTopologyDetector`，6 核 5 性能核 → 4、满血 8 Gen 3 → 5、全大核 → 6，手动 2/3/4/6 或自动）与 Qwen 冷/热分段计时（`QwenColdTiming` 追加到 `LongmaoPerf` 行，拆分 libs / open / switch / prep / firstCall / firstChunk / 首音总耗时）。
- **T4g 真机可用性修复（2026-12-24 晚，已通过）**：① `qwen3_jni_cached.cpp` 在参考特征提取前追加 0.5 s 静音（12,000 样本 @ 24 kHz），消除参考尾音渗入每段开头；新 `libqwen3_checkpoint.so` SHA-256 `82c9d9f4…c84af`，真机 `voice ref cached: ref_T=76`，开头 4 s WAV 0–110 ms 静音、约 120–140 ms 起音。② `StreamingPlayer` 缓冲提升到 800 ms，播放线程 `THREAD_PRIORITY_URGENT_AUDIO`，完成/释放输出 `bufferMs=800 underruns=`；`LongmaoPerf` 追加 PCM 分片间隔统计；阅读连续朗读 3 段 RTF 0.98/0.73/0.75、`underruns=0`，最终 APK 42 字冷态 `rtf=1.28` 且 `underruns=0`。③ Cosy 原生运行时导出 `requestStop`（`cosyvoice_request_stop`），`CosyEngine` 增加看门狗（取消立即中止；首 PCM 超时 35 s OpenCL / 90 s CPU 回退并重开会话恢复音色），释放 Qwen 后 GC 再加载 Cosy；真机取消日志 `用户取消 CosyVoice 合成，请求中止 mode=opencl`，UI 快速复位，随后合成成功（热态 42 字 `rtf=0.58`），历史 209 s 卡死未复现。尚未落地：Qwen 预缓冲人工听感评分、Qwen 冷态参考快照磁盘缓存、Cosy 短对话跨段打包 A/B、Cosy 209 s 卡死稳定复现。
- **T4h Qwen3 流式阻塞加固（2026-12-24 晚，已通过）**：
  - 缓冲按引擎配置：`QWEN_STREAM_BUFFER_MS=1500`、`COSY_STREAM_BUFFER_MS=800`；`StreamingPlayer.start(rate, prebufferMs, bufferMs)` 创建缓冲并输出实际 `bufferMs`。首轮 113.6 s 连续朗读发现 `underruns=1`，随即将启动顺序改为**先写首块 512 帧再 `play()`**并加入 80 ms `underrunCount` 增量诊断；最终 APK 75 s 连续朗读（4 块，`rtf=1.11(冷)/0.79/0.81/0.80`，`pcmMaxGapMs=1023–1102`）`underruns=0`，合成页 42 字冷/热 `rtf=1.62/0.87` 且 `pcmMaxGapMs=899/1109`、均 `underruns=0`。
  - `QwenEngine.synthesize` 增加 30 s 无 PCM 看门狗：尾部每收到 PCM 刷新时间戳，超时后 `Sink.receive/isCancelled` 返回 false/true，原生在下一个 AR 步取消并抛可重试 `QwenException`；活跃生成中点停止实测 `cancelled at step 190`、`stream released bufferMs=1500 underruns=0`，再次起播 `rtf=0.75 firstPcmMs=969` 并正常取消。
  - 产物：单测 **133 项全通过**（新增 `PlaybackTuningTest.streamBufferUsesPerEngineSizing`）；APK 7,349,220 bytes、SHA-256 `b67b0138e36e7d218ad44538bc798cbd5b22809ea7ccfc114471474ca5505d76`；v7 包未变。证据见 `docs/device-test-plan.md` T4h 与 `logs/t4h3_*.logcat`。
  - 残余优化评估（均未落地）：① **Codec 流式块宽**：源码 `pipeline-codec.cpp` 中 `stream_chunk_frames = use_im2col ? 16 : 8`，16 帧 = 1.28 s；`pipeline-tts.cpp` 的 `codec_target` 从 1 帧逐级翻倍到 16 帧，块间实测空窗 1.0–1.14 s，是 1500 ms 缓冲余量（约 0.36 s）变薄的主因。可重编原生运行时把块宽上限降到 8 帧（640 ms，空窗约 0.5 s），但会提高 codec 调用次数、可能牺牲 RTF，且需重建 `libqwen3_jni.so` + 重新打包 3 GB，应作为独立 A/B 实验。② **冷态首音**：冷态 TTFA 5.2 s（热态 0.9 s，含首次 Vulkan/HTP 图/缓存预热）+ ICL 参考特征提取约 1.5–1.7 s；磁盘缓存参考快照或加载后后台预热可省约 1.5–4 s，只改善首次起播、不改变稳态 RTF。③ **缓冲余量**：若后续出现偶发调度停顿，可把 Qwen AudioTrack 缓冲从 1500 ms 再提高到 1800–2000 ms（内存增约 48–96 KB、不影响预缓冲/暂停响应）；当前 1500 ms 在 T4h 实测已无 underrun。④ **系统 TTS 预缓冲**：Qwen 系统 TTS 首次回调前仍为 1000 ms，低于块间空窗 1.1 s，但为了 TalkBack/外部应用低延迟未改，待系统 TTS 路径单独测出 underrun 再调。⑤ `parallel_codec` 已在真机路径生效（冷态 TTFA/Codec 总时长与 Total 的差值显示 AR 与 Codec 有重叠），无简单 Java 开关可再压；线程数 3 已是 6 核最优。

## 2. 当前基线与四条主线盘点

| 项目 | 现状 |
| --- | --- |
| APK | `longmao-tts-snapdragon-1.0.0-debug.apk`，7,349,220 bytes（约 **7.01 MiB**），debug 签名，仅 arm64‑v8a；含 Qwen3 默认主引擎、Cosy 自适应线程/看门狗/取消、Qwen 冷/热分段计时、ICL 尾部静音修复、Qwen 1500 ms / Cosy 800 ms 流式播放缓冲、首块先写再 play、Qwen 30 s 无 PCM 看门狗（SHA-256 `b67b0138e36e7d218ad44538bc798cbd5b22809ea7ccfc114471474ca5505d76`，详见 `dist/SHA256SUMS.txt`） |
| 离线包 | 默认发布包 `longmao-tts-snapdragon-pack-v7.zip`，**3091.7 MiB（3.02 GiB）**，解压 3373.6 MiB，46 个文件，manifest `version=7` / 3.1.0，T4g 重建并正式重新导入（SHA-256 `3b890ab4176f8368e7bc57e8cf583c543ce81be90ff7f058cb234d5fe2bcaf4e`）；旧版 `longmao-tts-snapdragon-pack-v6.zip`（3968.5 MiB / 3.88 GiB，`version=6`）保留作回退 |
| 单元测试 | **133 个 `@Test`**（含 `AudioSpanTimelineTest` 3 个、Qwen 均衡打包/阅读映射 7 个、`CpuTopologyTest` 4 个、`QwenColdTimingTest` 1 个、`PlaybackTuningTest` 新增流式缓冲配置 1 个），`testSnapdragonDebugUnitTest` 全通过 |
| 真机基线 | v6：CosyVoice3 热态 100 字 `rtf≈0.66–0.88`、首块 `firstPcmMs≈9.1 s`；Qwen3 热态 90 字 `firstPcmMs≈0.87 s`、`rtf≈0.75`，270 字热态 0.74–0.75、506 字 0.79–0.80。v7：Qwen 103 字冷/热 `0.94 / 0.72–0.73`，Cosy 103 字热态 0.63、首音 8.78–8.86 s；T4g：阅读连续朗读 Qwen 三段 0.98/0.73/0.75 且 `underruns=0`，APK 42 字冷态 1.28，Cosy 热态 42 字 0.58 且取消/恢复通过；**T4h（最终 APK）**：Qwen 42 字冷/热 `rtf=1.62/0.87`、`firstPcmMs=7858/1037`、`pcmMaxGapMs=899/1109`，阅读 75 s 连续 4 块 `rtf=1.11(冷)/0.79/0.81/0.80`、`pcmMaxGapMs=1023–1102`，全部 `bufferMs=1500 underruns=0`，取消/恢复通过；HTP0 已可用（Vulkan0+HTP0） |

| 验收主线 | 已有能力 | 仍欠缺/待验证 |
| --- | --- | --- |
| ① 流畅的克隆音色 TTS | 双引擎互斥驻留；Cosy 64 字均衡打包 + OpenCL Flow + `requestStop`/看门狗；Qwen ICL 编码缓存（尾部静音修复）+ KV 2048 + **跨短段均衡打包** + 1500 ms 流式缓冲 + 首块先写再 play + 30 s 无 PCM 看门狗；Qwen 合成页/阅读页/系统 TTS 预缓冲 1.5 s / 2 s / 1 s | T4e/T4d 已验证多字/短对话/阅读链路（270/506 字 Qwen 热态 0.74–0.80，v7 0.72–0.73），T4g 已验证开头渗音修复与 Cosy 取消/恢复，T4h 已验证 Qwen 1500 ms 缓冲、75 s 连续朗读 `underruns=0` 与取消/恢复；剩余：人工听感评分、Qwen Codec 块宽原生 A/B（16→8 帧）、Qwen 冷态参考快照缓存、Cosy 短对话跨段打包 |
| ② 便捷录音新建音色 | 3–10 秒录音、原文自动带入、质量评估、音色库管理 | 大段录音的边界体验未系统验证；TalkBack 逐焦点朗读因实时性不匹配不纳入支持 |
| ③ 便捷导入音频新建音色 | mp3/m4a/wav/flac/ogg 解码为 24 kHz 单声道；6 个附件音色已处理导入 | 暂无批量导入队列；Cosy 原文缺失时的引导可继续打磨 |
| ④ 朗读自然 + 系统 TTS 可调用 | TXT/EPUB 书架、历史、连续朗读、后台前台服务；系统 TTS 注册/默认引擎/自检/多语种音色 | T4d/T5 真机已验证系统发现/默认/200 条音色/外部 speak/stop/synthesizeToFile/Cosy 语速映射；剩余：冷态首次偏慢（自检 Qwen 12 s）、`setPitch` 忽略行为未测；TalkBack 逐焦点超短句场景评估为不适用 |

### 本轮新增并已完成真机确认的改动

- Qwen3 预缓冲：合成页 `0 → 1500 ms`、阅读页 `1500 → 2000 ms`、系统 TTS 首次回调前 `0 → 1000 ms`（短句段末立即冲刷）；T4g 将 `StreamingPlayer` 缓冲提升至 800 ms 并将播放线程提升为 `THREAD_PRIORITY_URGENT_AUDIO`；T4h 进一步按引擎配置（Qwen **1500 ms** / Cosy **800 ms**）、改为先写首块再 `play()` 消除启动 underrun、为 `QwenEngine` 增加 30 s 无 PCM 看门狗；最终 APK 合成页冷/热与阅读 75 s 连续朗读均 `underruns=0`、取消/恢复通过；Cosy 同时具备原生 `requestStop`、首次 PCM 超时看门狗与取消后恢复能力。
- 阅读运行优化：T4d 6 章书回归通过（暂停/继续、快速切章、拖动落盘、250 ms 内强杀恢复、后台前台服务、读完收尾）。
- 系统 TTS：T5 P0 真机通过（200 条音色 = Cosy 90 + Qwen 110；外部 `speak` 热态 `firstPcmMs=712 ms`；`stop` 中断与恢复；`synthesizeToFile` 生成 24 kHz/16-bit/单声道 WAV；Cosy 0.7/1.0/1.3 → 12.44/8.72/6.70 s）。
- 说明：本机不能监听平板音频，听感类结论仅基于客观链路（无 underrun、时长/文件正常、无崩溃），未做人工音质评分；TalkBack 逐焦点超短句实时朗读评估为不适用。测试用 6 章书、T4e 测试书、合成测试音色与探针 APK 已从设备清理，原书架《潮汐邮局》与音色/引擎偏好已恢复。

## 3. 离线包体积分析与优化空间

### 3.1 体积构成（按 `pack-v6.zip` 实际条目统计）

| 分组 | 文件数 | 解压 MiB | 压缩 MiB | 占解压体积 |
| --- | ---: | ---: | ---: | ---: |
| CosyVoice LLM `model.gguf`（Q4_K_M） | 1 | 1186.1 | 1096.9 | 27.5% |
| CosyVoice `speech_tokenizer_v3.onnx` + `campplus.onnx` | 2 | 951.5 | 875.8 | 22.0% |
| CosyVoice Flow + noise（含 offline/stream conditioner） | 5 | 643.7 | 595.4 | 14.9% |
| CosyVoice HiFT 全部 5 个文件（含非流式/流式两套） | 5 | 233.3 | 214.6 | 5.4% |
| Qwen3 Talker（Q4_K_M） | 1 | 599.8 | 580.0 | 13.9% |
| Qwen3 Codec（F32） | 1 | 617.3 | 574.6 | 14.3% |
| 全部运行时 `.so`（CosyVoice + Qwen3/HTP/Vulkan） | 17 | 84.3 | 30.8 | 2.0% |
| 示例音色 + 许可 + NOTICE | 14 | 1.0 | 0.5 | 0.0% |
| `manifest.json` | 1 | <0.1 | <0.1 | 0.0% |
| **合计** | **47** | **4317.0** | **3968.5** | **100%** |

结论：

- GGUF/ONNX 权重本身已接近不可压缩，zip 只从 4317 MiB 压到 3968.5 MiB（约 8%）；换 7z/LZMA2 或重排 zip 预计最多再省 1–2%，不值得改导入格式。
- 运行时 `.so` 压缩后只有 30.8 MiB（占压缩包 0.8%），删 CPU 回退库、部分 HTP 版本或重建库对整体体积几乎无感，反而损失兼容性。
- **体积优化只能围绕模型文件做**。

### 3.2 可行动作与预期收益

| 方案 | 预计节省（压缩后） | 前置条件/风险 | 建议 |
| --- | ---: | --- | --- |
| **A. `speech_tokenizer_v3.onnx` INT8 动态量化**（可带上 `campplus.onnx`） | **−0.45～0.65 GiB** | 198 个 initializer 全为 FLOAT（923.2 MiB），其中约 900 MiB 是 2D MatMul 权重，动态量化主要覆盖这类权重；仅用于新建音色的一次性特征提取，速度不敏感，但可能影响音色相似度；与 TTS 播放链路完全隔离 | **首推实验**：先建立 8–10 条固定音色回归集，再替换并做数值/听感对比 |
| **B. Qwen3 Codec F32 → F16** | **−0.28～0.30 GiB**（另省约 309 MiB 内存） | Codec GGUF 共 398 个张量、全部 F32（161.8M 参数），转 F16 理论可行；但 Q4_K_M Codec 曾在 Adreno Vulkan 触发 shader link 失败，F16 仍需在隔离测试包中验证 `Vulkan0+HTP0` / `Vulkan0` / CPU 回退，且要确认 F16 shader 不慢于 F32 | **第二优先、风险隔离实验**：必须可一键回退 F32；不通过就放弃，不拖累主线 |
| **C. Qwen3 Codec → Q4_K_M / 非 int8mm 路径复测** | −0.33～0.37 GiB | 历史失败发生在 `int8mm/libqwen3_jni.so` 的 Vulkan 管线；可低成本复测非 int8mm accelerated 库是否可加载 Q4_K_M，但不要作为默认计划 | 仅作 A/B 旁支实验，不投入主线时间 |
| **D. 去掉 HiFT 重复的一套** | **−0.07 GiB** | `hift.onnx`（约 79.6 MiB）用于 opencl 非流式；`hift-prefix/post/decoder-dynamic`（合计约 79.6 MiB）用于 `stream-cpu` 流式回退。两者当前都要保留 | 收益小、需要改原生并测回退，暂不做 |
| **E. Cosy LLM 降到 Q3_K_M / IQ4_XS** | 约 −0.12～0.23 GiB | 0.5B 模型对量化敏感，可能影响中文韵律与音色相似度，明显影响核心体验 | 不建议默认；只有接受可选“小体积包”时才考虑 |
| **F. 把 Cosy 音色特征模型拆成可选包** | −0.86 GiB | 会破坏“单 zip 一次导入”与设备端录音/导入新建音色体验，违背当前产品约束 | 不推荐；除非未来改成分层下载模式 |
| **G. 删运行时/重压 zip/清理许可** | < 0.03 GiB | 损失兼容性或合规文件 | 不做 |

> 执行状态（2026-12-24）：A 采用 weight-only `MatMulNBits` 8-bit（全量动态 INT8 与静态 QDQ 已否决），B 采用选择性 F16；两项均已通过 PC/CPU 探针并打入默认 `pack-v7.zip`（实测 3091.7 MiB，压缩 −22.1%），详见 1.1。**App 内加速路径、Cosy INT8 新音色与阅读回归均已通过 T4d 真机**（见 `device-test-plan.md` T4d），v7 已转正；C/D/E/F/G 本轮未做。

### 3.3 体积优化路线建议

1. **A（ONNX INT8）已完成并 T4d 通过**：`speech_tokenizer_v3.onnx` 仅量化 2D MatMul 权重为 8-bit weight-only，PC 10 样本平均 98.77%、骁龙 CPU 探针 98.25% token 一致率；真机缺缓存强制走 INT8 提取 `voice_extract_ms=1582.67`、新音色 `1512.64 ms`，缓存正常生成，无报错/闪退；人工听感评分未做。
2. **B（F16 Codec）已完成并 T4d 通过**：`Vulkan0+HTP0`（HTP0 30 matmuls / Vulkan0 85 matmuls）下 Qwen 103 字冷态 `rtf=0.94`、热态 `0.72/0.73`（v6 F32 0.74/0.75），首音 0.68–0.69 s，无 shader link / `createComputePipeline` / SIGABRT；热态 `CodecDecode` 3.9–4.5 s 但整体 RTF 未回退；v6 F32 回退路径与包保留。
3. **默认包体积已达约 3.02 GiB**（解压 3.29 GiB，压缩 −22.1%）；v7 已转正为默认包，`Plan.packFileName` / `release.ps1` / `build_pack.ps1` / `verify_pack.ps1` / 文案与 SHA 已同步。
4. 每次改包必须同步更新 `tools/fetch_cosy.ps1`/`fetch_qwen.ps1`（如涉及下载源）、`tools/build_pack.ps1`、`tools/verify_pack.ps1`、manifest 版本和 `dist/SHA256SUMS.txt`，并重新跑一遍真机导入与离线合成回归。

> 附：本地 `.cache/` 中还有已移除的 `zipvoice/`（约 195.6 MiB）与旧 `aar/`（约 141.4 MiB）缓存，它们不会进离线包；需要节省开发机磁盘时可单独清理，但不要影响 `fetch/build` 脚本复现。

## 4. 综合审查发现与优先级

### P0：原待闭环验证项（均已真机通过，留档）

| 项 | 结论 | 证据摘要 |
| --- | --- | --- |
| Qwen3 预缓冲三路径 | ✅ T4e/T4d 通过 | 270 字热态 RTF 0.74–0.75、506 字 0.79–0.80，12 行短对话合并 2 块 0.73–0.74；4 章 847 字阅读书 AI 两轮无 `AudioFlinger underrun` 日志/无崩溃；系统 TTS 短句段末冲刷立即 `onDone`。人工听感评分未做 |
| 默认离线包 v7 | ✅ T4d 通过并已转正 | 导入/校验成功；Qwen `Vulkan0+HTP0` 无 shader link/SIGABRT，103 字热态 RTF 0.72–0.73；Cosy INT8 缺缓存提取 1.58 s、新音色 1.51 s、热态 0.67；v6 回退包保留 |
| 阅读运行优化 | ✅ T4d 通过 | 6 章书连续朗读切章/预合成、暂停继续、220 ms 内 3 次下一章、拖动后 250 ms 内强杀仍保存新偏移、HOME 后台前台服务、读完 `finished=true` 与停服务；无 ANR/FATAL |
| 系统 TTS（T5 P0） | ✅ 真机通过 | 默认引擎 `com.longmao.tts`；`getVoices` 200 条（Cosy 90 + Qwen 110）；探针 `speak`/`stop`/`synthesizeToFile`（24 kHz 单声道 16-bit WAV 6.40 s）与 Cosy 语速 0.7/1.0/1.3 → 12.44/8.72/6.70 s；系统设置页试听、`setPitch` 未测；TalkBack 因实时性不匹配评估为不适用 |

### P1：影响“真正能用”的体验与性能问题

1. **阅读页长会话 `spans` 无上限增长（已修并 T4d 回归）**
   - 原问题：`appendPacket()` 不断向 `spans` 添加 `AudioSpan`，只在开始新会话时 `clear()`；`handleProgress()` 每次进度回调从第 0 项线性扫描到当前播放位置，还会同步写 `library.json`。
   - 已落地：`AudioSpanTimeline` 改为二分定位，当前 span 前只保留 1 个边界 span，达到 64 且半数以上可压缩时裁剪；块内进度保存改为 750 ms 去抖异步写，关键节点同步写并取消待执行去抖；`AudioSpanTimelineTest` 3 个用例 + 全量 132 单测通过。
   - T4d 真机已验证 6 章书连续朗读、拖动、快速跳章与 250 ms 内强杀恢复，`library.json` 保存最新进度、无旧快照覆盖。
2. **短段落/对话体阅读效果（Qwen3 已落地并通过 T4e，Cosy 仍待验证）**
   - 原问题：短段落（如 5–15 字对话行）各自成为一次 Qwen/Cosy 合成调用，叠加固定开销与 360 ms 段落停顿，造成 RTF 变差、节奏偏碎。
   - 已落地（仅 Qwen3）：`TextChunker.splitQwenDetailed` / `packQwenPieces` 跨相邻短段落均衡打包（最少块数均分、96+4 超短尾配平、无标点段间补“，”）；阅读 `ReadingUnitSegment`/`AudioSpan.segments`/`sliceFrom` 保留高亮与点击起播；合成页和系统 TTS 同步生效。Cosy 仍保持每段 64 字打包，避免破坏固定 Flow 节奏。
   - T4e 真机：270 字 0.74–0.75、506 字 0.79–0.80、12 行短对话合并 2 块 0.73–0.74、6 行无标点合并 1 块 ≈0.75，无超短尾块；4 章 847 字阅读书点击第 1 章第 2 段精确起播并逐段高亮。人工听感评分未做；Cosy 是否也跨短段打包需单独验证（64 字上限 + 固定 1152 帧 Flow 下固定成本高）。
3. **线程数按设备拓扑自适应（已落地）**
   - 已落地：`CpuTopology` / `ThreadPolicy` / `CpuTopologyDetector` 依次读取 `cpuN/cpu_capacity` 或 `cpufreq/cpuinfo_max_freq`，以最高档 75% 判定性能核，自动线程 = `clamp(性能核数−1, 2, min(6, 总核数))`；当前 6 核 5 性能核 → 4，满血 8 Gen 3 8 核 6 性能核 → 5，全大核 → 6，读不到拓扑回退 4；「离线包」页提供「自动 · N 线程」与手动 2/3/4/6。
   - Qwen Talker 仍走上游 `hardware_concurrency()/2` 且不再做二进制线程补丁（历史已证明 5/6 线程更慢）。
4. **Qwen3 冷态与引擎切换抖动**
   - Cosy→Qwen 切换后冷态 `CodecDecode` 约 8–9 s、短句 RTF≈2.06；T5 实测系统 TTS 自检冷态 `loadMs=936 elapsedMs=12013 audioMs=6080 rtf=1.98`，外部 `speak` 热态约 1.5 s 起播（`firstPcmMs=712 ms`）。已验证强制 `System.gc()` 无明显改善——原因更可能是切换时 Qwen 重新加载权重并重建参考音频 ICL 快照，而不是 Java 堆问题，因此不再做 GC 类尝试。
   - 已落地分段计时：`QwenEngine.lastLibsMs/lastOpenMs/lastOpenAttempts` + `QwenColdTiming` 追加到 `LongmaoPerf` 行（switch/load/libs/open/prep/firstCall/firstChunk/firstPcm/firstPcmTotal），可区分 .so 加载与权重装载。
   - 后续优先级：UI 明示首次较慢 → 大内存设备允许双引擎驻留 → Qwen 选中或系统 TTS 绑定后预热 → 在自有的 `libqwen3_checkpoint.so` 中把 `ref_spk_emb/ref_codes/ref_T` 缓存持久化到磁盘（冷启动跳过约 5.4 s 参考快照）。
5. **离线包导入空间与耗时成本**
   - 当前要复制 zip 到 cache、保留旧包并解压新包；默认包 v7 约 3.02 GiB（解压 3.29 GiB），导入建议预留约 10 GB 可用空间，较 v6 约 13 GB 下降约 22%（App 按 manifest 动态计算）。进一步建议：若未来仍嫌慢，可评估导入时直接流式读取 SAF zip（若可保证随机访问与校验）或至少避免重复拷贝；导入进度/失败恢复已有良好基础，保持原子替换逻辑不回退。

### P2：工程质量、发布与文档

1. **文档版本漂移（本次已修）**：`docs/device-test-plan.md` 仍写 v0.9.2、旧 APK 名、`stream-gpu` 与旧音色档位文案；README 中 Cosy“出声快”和系统 TTS 描述需与当前数据一致。
2. **代码注释漂移（本次已修）**：`SynthService` 的 KDoc 仍写 Cosy 语速 1.0 走 `stream-gpu`，实际统一走 `opencl`。
3. **测试结构**：**133 个单元测试**覆盖分块、解析、清单校验、预缓冲/流式缓冲配置、系统 TTS 编码、CPU 拓扑自适应与冷/热计时字段等纯逻辑；缺少 Android instrumentation/UI 自动化与性能回归脚本。按用户要求不引入 CI，建议继续完善 `tools/release.ps1` + `device-test-plan.md` 的本地可复现验证流程。
4. **发布准备**：当前 APK 为 debug 签名；公开分发前需配置 release keystore，并履行 VoiceBox/CosyVoice 运行时的 AGPL‑3.0 义务（公开对应源码或自行重建原生库）。APK 无 INTERNET 权限、`allowBackup=false`、导出组件有 `BIND_TTS_SERVICE` 保护，隐私基础良好；上传 GitHub 前仍按既有检查清理本地路径/序列号/截图。
5. **可访问性与边界**：通知栏按钮、超长 EPUB/书架删除恢复、权限拒绝等路径还需按 `device-test-plan.md` 补测；TalkBack 作为读屏 TTS 因逐焦点超短句与低延迟要求评估为不适用，不纳入支持；系统 TTS 的 `setPitch` 与 Qwen 语速不支持属于已知限制，需在用户文档保持明示。

### 做得好的地方（继续保持）

- 单 zip 统一离线包 + 逐文件 SHA‑256 校验 + 原子替换 + 中断恢复，失败不动旧模型。
- 双引擎互斥驻留、原生运行时问题有源码固化与可复现重建脚本（CosyVoice 1152 帧修复、Qwen runtime v9 补丁）。
- 阅读历史、后台前台服务、章节预合成无缝续播、系统 TTS 自检链路均已落地。
- 单测覆盖关键纯逻辑，发布/校验脚本可重复执行；离线包许可文件随包附带。

## 5. 后续开发路线图

| 阶段 | 内容 | 完成标准 |
| --- | --- | --- |
| 阶段 0（已完成） | ~~解锁设备并补测 Qwen3 预缓冲三路径、T4e、T4d、T5 P0~~ | ✅ T4e/T4d/T5 P0 全部通过；Qwen 270/506 字热态 0.74–0.80（<0.9），v7 103 字 0.72–0.73；阅读无 underrun/崩溃、进度/高亮/落盘正常 |
| 阶段 1（本轮已落地大部分） | ✅ v7 默认包与 Qwen3 主引擎；✅ Cosy 线程 CPU 拓扑自适应；✅ Qwen 冷/热分段计时；✅ T4f 新 APK 真机冒烟通过。剩余：Qwen 冷态磁盘 ICL 快照；Cosy 短对话跨段打包 A/B | 默认包 v7 的 build/verify/SHA 全同步；当前平板自动落到 4 线程；Qwen 冷态分段可在 `LongmaoPerf` 直接读取；磁盘快照与 Cosy A/B 有收益才保留 |
| 阶段 2（包瘦身，已完成） | v7 已转正并通过 T4d（−22.1%）；C/D 旁支实验不建议默认投入 | 单包体积下降且 Qwen Vulkan/HTP、Cosy 新音色无回退；v6 回退路径保持 |
| 阶段 3（交付收尾） | 系统设置页试听与 `setPitch` 边界回归；Qwen `max_new_tokens=4096` 与超长参考原文中文提示分支；导入音频新音色 UI 表单复测；release 签名 + AGPL 合规检查（TalkBack 读屏评估不适用、不纳入） | 四条主线 P0 全通过，可交付正式签名版本 |

## 6. 相关文档

- 当前状态与使用说明：[`README.md`](../README.md)
- 真机验收步骤与历史数据：[`docs/device-test-plan.md`](device-test-plan.md)
- 离线包与 APK 校验：`dist/SHA256SUMS.txt`、`pwsh tools/verify_pack.ps1`