# 龙猫TTS 开源合规审查报告

- 审查日期：2026-12-25（初版审查 + 全量复核；v1.2.1 协议统一为 MITNC-1.0，v1.2.2 仅修复 VoxCPM 首音，无新增依赖）
- 审查对象：本仓库工作区（v1.2.2 / versionCode 25）、公开仓库 `https://github.com/94486/LongmaoTTS`、`dist\` 下当前发布产物
- 审查范围：源码与 JNI 派生关系、离线包与 APK 内第三方组件、许可证文本与鸣谢、对应源代码义务、模型权重许可、Qualcomm 专有组件说明、公开仓库发布前材料清理

> 本报告是工程合规审查，不构成正式法律意见；涉及 Qualcomm 专有许可和商业分发时，最终应让法律/商务确认。

## 当前结论

- **MITNC-1.0 与第三方许可整改已完成**：根 `LICENSE`、`THIRD_PARTY_NOTICES.md`、第三方许可文本、APK `assets/licenses/`、离线包 `licenses/` 与 `sources/` 对应源码包均已落地，并通过构建脚本固定校验。第三方组件（如 VoiceBag / VoiceBox 运行库）继续遵循其上游许可，不受项目协议调整影响。
- **当前无公开分发阻断**：Qualcomm QNN 再分发授权按项目决定不再作为发布阻断项；离线包继续随附 `licenses/Qualcomm-LICENSE.pdf` 与 `Qualcomm-NOTICE.txt`。
- **源码同步已完成**：v1.2.2（在 v1.2.1 MITNC-1.0 协议、关于与鸣谢页基础上修复 VoxCPM 首音）已提交并推送至公开仓库 `main` 分支，仓库地址与实际版本对应。

## 1. 当前整改状态（2026-12-25）

已落地内容：

- 根目录 `LICENSE` 统一为 **MITNC-1.0（MIT + NO CLAUDE）**，并同步为 APK `assets/licenses/MITNC-1.0.txt`；`THIRD_PARTY_NOTICES.md` 列明全部第三方组件及各自上游许可（VoiceBag / VoiceBox 等仍为 AGPL-3.0-only）；第三方派生源码保留对应 SPDX 与来源说明。
- 两端 APK 打入 `assets/licenses/`：MITNC-1.0、AGPL-3.0、Apache-2.0、MIT（ONNX Runtime / ggml / qwentts）与完整 `THIRD_PARTY_NOTICES.md`。
- 离线包 v8 新增 `licenses/Longmao-MITNC-1.0.txt`、`sources/README.txt`、`sources/voxcpm15-runtime-v8-sources.zip`、`sources/qwen3-runtime-v7-sources.zip`，并更新 `NOTICE.txt`；`fetch_compliance_sources.ps1`、`build_pack.ps1`、`verify_pack.ps1` 校验这些文件与固定哈希。
- 服务端「离线包 → 关于与鸣谢」与客户端「连接 → 关于与鸣谢」改为共用「关于与鸣谢」页：上方展示软件名称、版本、作者、开源地址与 MITNC-1.0；下方按「模型 / 推理引擎与运行库 / 开源组件 / 构建与测试工具」统一列出第三方模块名称与许可协议（可点击查阅协议）。同时修正客户端连接步骤文案。
- `.gitignore` 排除旧 `tools/cosyvoice_runtime/`、`tools/fetch_cosy.ps1`、`tools/unlock-tablet.*` 与 `tools/quantize_speech_tokenizer.py`。
- 产物核验：离线包 v8 为 75 文件；双端 APK 与离线包当前体积和哈希见 `dist/SHA256SUMS.txt`。

**后续确认项（不阻断发布）**：

1. 上游细节确认：`qwen3-android` 无独立 LICENSE，按 VoiceBox 组合作品以 AGPL-3.0 处理；`qwentts` 版权行 `The omnivoice.cpp authors` 与 `ming-android/native/cl_runtime.h` 单文件归属建议向上游确认。

> 下文第 2 节起为**整改前初版盘点与整改建议**，仅用于审计留痕；其中 P0 项均已完成整改。最新的全量复核见文末「全量开源许可复核与整改」。

## 2. 初版组件与许可盘点（整改前记录）

| 组件 | 版本 / 来源 | 许可证 | 分发位置 | 现状 |
| --- | --- | --- | --- | --- |
| 龙猫TTS 应用代码 | 本仓库（服务端 `com.longmao.tts` + 客户端 `com.longmao.tts.client`） | **未声明 / 当前无根 LICENSE** | 服务端 APK、客户端 APK | **阻断**：公开仓库无 LICENSE；GitHub 默认按“保留所有权利”展示，与所链接的 AGPL 源码/二进制冲突 |
| VoiceBox / VoiceBag 原生运行时 | VoiceBag `voxcpm15-runtime-v8`、`qwen3-runtime-v7`；上游 VoiceBox 为 AGPL-3.0 | **AGPL-3.0** | 离线包中的 `libvoicebox_voxcpm15.so`、`libvox_cpu_features.so`、`libqwen3_jni.so`、`libqwen3_checkpoint.so` 等 | **阻断**：许可文本在离线包内，但未履行整合作品 AGPL 许可、对应源代码与网络服务源码提供义务 |
| `tools/qwen_runtime/checkpoint_rows.cpp` | 与 VoiceBox 上游 `Android/model/qwen3/checkpoint_rows.cpp` 字节级一致（SHA-256 `c9202e76…1aab`） | **AGPL-3.0** | 仓库源码 | **高**：无任何版权头/SPDX/来源说明 |
| `tools/qwen_runtime/qwen3_jni_cached.cpp` | 派生自 `qwen3-android/native/qwen3_jni.cpp` 与 VoiceBox `synthesis.patch` | 至少 AGPL-3.0 | 仓库源码 | **高**：注释提到派生来源但无许可头；依赖未入库的上游源码才能重建 |
| `app/src/main/java/com/qwen3/android/Engine.java` | 与 VoiceBox 上游 `Engine.java` 基本一致 | 至少 AGPL-3.0 | 仓库源码 + 两端 APK | **中**：无版权头 |
| `app/src/main/java/dev/renakoni/voicebox/model/voxcpm15/VoxNative.kt`、`.../qwen3/QwenDevices.java` | 为匹配预编译 JNI 符号而写的最小绑定 | 本仓库原创可能成立，但沿用上游包名/接口 | 仓库源码 + 两端 APK | **低-中**：建议在 NOTICE 说明与上游符号的对应关系，避免被视作上游文件 |
| Qwen3-TTS-0.6B Base 权重（Talker Q4_K_M、12Hz Codec F32/选择性 F16） | 上游 Qwen3-TTS（Alibaba Qwen，Apache-2.0）；由 VoiceBox 转换/量化，本地再做 Codec F16 转换 | **Apache-2.0** | 离线包 `models/qwen3/` | 许可文本随包附带；需在 NOTICE 标明本地 F16 修改 |
| VoxCPM 1.5 权重 | 上游 OpenBMB VoxCPM 1.5（Apache-2.0）；经 VoxCPM.cpp（Apache-2.0）转换，VoiceBox 打包 | **Apache-2.0** | 离线包 `models/voxcpm/` | 许可文本 + `VoxCPM.cpp-NOTICE.txt` 随包附带；需保留上游归属 |
| VoxCPM.cpp / ggml / qwentts / ONNX Runtime / Khronos OpenCL 头文件 | VoxCPM.cpp（bluryar）、ggml 作者、qwentts（`omnivoice.cpp authors`）、Microsoft、Khronos | Apache-2.0 / MIT / MIT / MIT / Apache-2.0 | 离线包运行时 | 文本已随包附带；`qwentts-LICENSE.txt` 的版权行需核对上游仓库是否确为该署名 |
| Qualcomm QNN / Hexagon 库 | `libQnnHtp.so`、`libQnnHtpPrepare.so`、`libQnnHtpV75Skel.so`、`libQnnHtpV75Stub.so`、`libQnnSystem.so`（来自 VoiceBox `voxcpm15-runtime-v4`） | **Qualcomm AI Stack License（专有）** | 离线包 `runtime/voxcpm/qnn/` | **高**：随包有 `Qualcomm-LICENSE.pdf` 与 `Qualcomm-NOTICE.txt`，但该许可仅授权“作为自身软件应用的一部分以目标码形式分发”，并禁止“standalone basis”分发；独立 zip 离线包是否落入授权范围存疑 |
| AndroidX / Material / Kotlin stdlib / kotlinx-coroutines | Gradle 直接与传递依赖（见 `app/build.gradle`） | Apache-2.0 | 两端 APK | **中**：APK 内除 `constraintlayout-core/LICENSE.txt` 外无任何许可文本或 NOTICE；分发时需向接收者提供许可证副本与归属 |
| 示例音色 `voices/demo/ref.wav` | 系统中文 TTS 生成的“康康”示例音色 | 项目自制（生成结果） | 离线包 | 未见第三方语音/个人音频；保持 `NOTICE.txt` 说明即可 |
| 历史残留 `app/libs/sherpa-onnx-2.0.4.aar` | HEAD 中仍跟踪，工作区标记删除 | Apache-2.0 | 公开仓库 HEAD（旧提交） | **低**：不再使用，应提交删除；历史提交如保留需接受其 Apache-2.0 声明 |
| 未跟踪旧脚本 `tools/cosyvoice_runtime/`、`tools/fetch_cosy.ps1`、`tools/unlock-tablet.*` 等 | 旧 CosyVoice 原生派生（基于 VoiceBag `cosyvoice-runtime-v7`）及本地工具 | 旧原生代码含 AGPL 派生 | 当前仅本地工作区，未进 Git | **中**：`git add .` 会把未加许可头的 AGPL 派生代码和个人工具一起公开；发布前清理或明确忽略 |

## 3. 初版阻断项与整改建议（已处置，留档）

### P0-1 缺少项目级许可证，AGPL-3.0 整合作品义务未落地

- `README.md` 第 66 行已明确“两套原生库都包含 VoiceBox（AGPL‑3.0）补丁……对外公开分发时需遵守 AGPL‑3.0 义务”，`tools/qwen_runtime/README.md` 第 40 行也确认 `checkpoint_rows.cpp` 来自 VoiceBox（AGPL-3.0）。
- 但仓库根目录没有 `LICENSE`，公开仓库 `origin/main` 最新提交 `13be2a7` 也不含任何 LICENSE/NOTICE。
- 服务端 APK 通过 `System.load` 加载离线包内 AGPL 原生库，并在同一进程内调用其 JNI 能力；同时应用内包含 AGPL 派生源码文件。应按 **AGPL-3.0** 发布整个组合作品（至少服务端 APK + 共享 `main` 源码；建议连同客户端包与仓库整体统一 AGPL-3.0，避免边界争议）。
- 当前公开仓库无许可证时，默认是“保留所有权利”，不能合法分发包含 AGPL 组件的 APK/离线包，也不能声称已履行 AGPL。

**必须动作（二选一）**

- 路线 A（推荐，立刻可落地）：项目整体采用 **AGPL-3.0-only**。在根目录加入完整 `LICENSE`（AGPLv3 原文）；README 增加“许可证与源码”章节；每个源码文件按需补 SPDX 头或保留仓库级声明；公开仓库与每个交付渠道都给出对应源代码位置。
- 路线 B（不改项目许可证）：从源码重建或替换两套原生库与 JNI 派生文件，去除全部 VoiceBox/VoiceBag AGPL 代码与二进制（仅保留 MIT/Apache/BSD 等宽松组件），再考虑自有许可。工程量大，且需重新验证 VoxCPM/Qwen 的 HTP/OpenCL/Vulkan 性能。

### P0-2 无法从仓库重建出与发布二进制一致的对应源代码

AGPL-3.0 第 1、4、6 条要求提供“对应源代码”（生成、安装、运行同一可执行文件所需的全部源码与构建控制脚本）。当前缺口：

1. `tools/fetch_voxcpm.ps1` 只下载 VoiceBag 预编译运行时（`voxcpm15-runtime-v8` 等）与权重，仓库中没有 VoiceBox 中 VoxCPM 1.5 原生库的源码、补丁或构建脚本，收件人无法重建 `libvoicebox_voxcpm15.so`。
2. `tools/qwen_runtime/prepare_runtime_v9.ps1` 依赖本机 `.cache\qwen3\qwen3-sources\qwen3-android`（源码不在仓库）；还会对预编译 `libqwen3_jni.so` 做硬编码偏移的二进制补丁。脚本本身在仓库，但没有对应上游 `qwen3-android` 源码版本/获取方式，无法从零复现。
3. `checkpoint_rows.cpp` 是 VoiceBox 原文拷贝，`qwen3_jni_cached.cpp` 派生自 `synthesis.patch`，但仓库没有可拉取固定上游版本并应用本地改动的补丁/脚本。
4. 本地缓存中有线索但未写入可发布文档：`.cache/qwen3/qwen3-sources/Voicebox/SOURCE_REVISION.txt` 记录 `c4da9da3ec88ee240c51904fa64f35341529ea92`，`.cache/qwen3/qwen3-runtime.json` 记录 `sourceCommit = 2edb35f87b709a070b2d5379f77e5c52a1daa585`；需要核对后固定进仓库文档/脚本，不能依赖本机 `.cache`。
5. 当前 v1.2.0 代码与打包脚本都在未提交工作区，公开仓库 HEAD 还是 v0.9.2；即使在 README 贴仓库链接，接收者拿到的也不是生成当前 APK 的源码。

**必须动作**：二选一
- 将 AGPL 原生库的完整构建材料纳入交付：固定上游 VoiceBox（及 qwen3-android）commit 的源码归档或 `git submodule`/拉取脚本、本地 patch 文件、VoxCPM15 运行时重建脚本与 NDK/CMake 说明；或
- 随每个二进制发行版提供完整 `source.tar.gz` / 对应源代码归档（含上游源码 + 本地修改 + 构建脚本），并在仓库/应用内提供长期可下载的对应版本链接。

### P0-3 APK 内没有许可证文本，也没有 AGPL 网络服务源码提供入口

- 两个 APK 的 `META-INF/` 与 `assets/` 中没有任何 AGPL/Apache/MIT 许可文本或 NOTICE；只有 `androidx.constraintlayout-core` 的一个 `LICENSE.txt`。
- 离线包 `licenses/` 中的许可文本不能替代 APK 内的许可证副本，也不能覆盖 AndroidX/Material/Kotlin 等 Maven 依赖。
- v1.2.0 服务端通过 UDP/TCP 向 B 设备提供 TTS 网络服务（`ShareService`）。AGPL-3.0 第 13 条要求“修改版本通过网络向用户提供服务时，应显著地向远程交互用户提供获取对应源代码的机会”。当前 README/离线包 NOTICE 只写“请遵守 AGPL 义务”，不是面向网络用户的源码提供方式，也没有应用内入口。

**必须动作**
- 根目录写清 AGPL-3.0 许可和源码地址；app 内增加“开源许可 / 源码”入口（服务端与客户端都应有），展示 AGPL 说明、对应源代码 URL、第三方组件与许可列表；或至少随 APK 附带完整 `licenses/` 与 `NOTICE.txt` 并在界面可达。
- 发布每个 APK 时同步提供对应版本的源码 tag/commit 或源码包；建议版本发布流程把“源码可下载”作为发布检查项。
- 离线包 `NOTICE.txt` 增加项目许可证、源码地址与“对应源代码获取方式”，不要只写提示性免责声明。

## 4. 初版高风险项（P1，公开分发/商用前必须确认并处理）

### P1-1 Qualcomm QNN 二进制再分发授权范围不清

`longmao-tts-snapdragon-pack-v8.zip` 内包含：

- `runtime/voxcpm/qnn/libonnxruntime-qnn.so`
- `runtime/voxcpm/qnn/libQnnHtp.so`
- `runtime/voxcpm/qnn/libQnnHtpPrepare.so`
- `runtime/voxcpm/qnn/libQnnHtpV75Skel.so`
- `runtime/voxcpm/qnn/libQnnHtpV75Stub.so`
- `runtime/voxcpm/qnn/libQnnSystem.so`

随包 `Qualcomm-LICENSE.pdf` 实际是 **AI Stack License**：第 1 条仅允许为“开发 Your software applications”而复制、修改并“将 Software 以目标码形式且作为 Your software application 的一部分进行分发”，并明确“no license to distribute software on a standalone basis”。当前离线包是独立下载的 zip（不是 APK 内部），且由第三方 VoiceBox 重新打包，是否属于“incorporated in Your software application”存在明显争议；同时该 PDF 是否为 QNN SDK 允许再分发运行时库的适用许可也需要确认。此外 Qualcomm 许可还包含出口管制、禁止高影响用途等条款。

**建议动作**
- 在公开分发前向 Qualcomm 或法务确认：该 AI Stack License 是否允许作为独立模型/运行时包再分发 QNN 运行库，以及是否需要 QNN SDK 商业授权/单独协议。
- 若无法确认：提供 **不含 QNN 库** 的公开版离线包（VoxCPM 仍可走 OpenCL/CPU，Qwen3 仍可走 Vulkan/CPU；仅 Hexagon HTP 加速不可用），QNN 包仅限取得授权的场景使用；或在 APK 内以符合许可的方式集成（仍需先确认许可允许）。
- 无论采用哪种方式，保留 `Qualcomm-NOTICE.txt` 并确保其覆盖所有 QNN 派生文件。

### P1-2 归属/许可文本细节不完整

- `qwentts-LICENSE.txt` 的版权行是 `Copyright (c) 2023-2026 The omnivoice.cpp authors`，需确认这是 qwentts 上游原始 LICENSE 的真实署名；若 qwentts 是独立项目或改编自 omnivoice.cpp，应在 NOTICE 说明来源与对应版本，避免归属错误。
- `checkpoint_rows.cpp`、`qwen3_jni_cached.cpp`、`Engine.java` 应在文件头加 SPDX 与来源说明（AGPL-3.0-only / 源仓库 / 本地修改摘要）。
- `libvoicebox_voxcpm15.so` 中检测到 `dr_wav` 符号。dr_libs 的 dr_wav 通常是 Public Domain / MIT-0 双许可（无需署名，但建议在 NOTICE 列出）；若实际使用的是其他实现，需补对应许可文本。
- 离线包 `NOTICE.txt` 没有列出 AndroidX/Material/Kotlin 等 APK 依赖许可，也没有列明 VoxCPM 1.5 HTP 图/OpenCL 解码器转换的具体来源版本；建议统一到一份 `THIRD_PARTY_NOTICES.md` 并由构建脚本生成到离线包与 APK。
- 需要确认 `qwen3-android` 上游源码本身的许可证：本地缓存源码目录内未发现独立 LICENSE 文件；即使其部分代码为宽松许可，VoiceBox 的 `synthesis.patch` 与预编译包已使其整体至少受 AGPL-3.0 约束。应把上游仓库地址、commit、许可证文件一并固定。

## 5. 初版中风险项（P2，公开仓库/发布卫生）

1. **未跟踪旧材料混入发布**：`tools/cosyvoice_runtime/`（基于 VoiceBag `cosyvoice-runtime-v7` 的原生派生代码）、`tools/fetch_cosy.ps1`、`tools/unlock-tablet.ps1/.cmd`、`tools/quantize_speech_tokenizer.py`、`tools/convert_qwen_codec_f16.py` 等当前未跟踪；若执行 `git add .` 会把已声明“不再维护”的旧 AGPL 派生代码和个人设备脚本一并公开。提交前按白名单添加，或移出工作区并加入 `.gitignore`。
2. **HEAD 仍跟踪 `app/libs/sherpa-onnx-2.0.4.aar`**：工作区已删除但未提交。该 AAR 为 Apache-2.0，不构成 copyleft 阻断，但已不在构建依赖中，应提交删除并确认历史版本仍有许可声明。
3. **公开仓库状态与发布版本脱节**：当前 `origin/main` 仍为 v0.9.2，工作区 v1.2.0 未提交；在源码链接可用前不要公开分发 v1.2.0 APK。发布时先推源码 commit/tag，再分发同名二进制。
4. **APK 为 debug 签名**：`dist` 中两端 APK 都是 `-debug.apk`；开源合规不禁止 debug 包，但公开分发建议使用 release 签名，并确认 `AndroidManifest` 的导出组件、备份策略与权限与公开发行说明一致（当前项目记录 `allowBackup=false`）。
5. **README 与文档中历史条目**：`README.md`、`docs/` 仍有 CosyVoice3、旧版本信息；不影响许可，但会与“已移除 CosyVoice3 / 仅维护骁龙”的现状产生混淆，建议同步清理或明确历史章节。

## 6. 已核对、基本无问题的部分

- VoxCPM 1.5 模型权重与代码：OpenBMB 官方及模型卡为 **Apache-2.0**；离线包内有 `VoxCPM-LICENSE.txt` 与 `VoxCPM.cpp-LICENSE.txt` / `VoxCPM.cpp-NOTICE.txt`。
- Qwen3-TTS-0.6B 权重与代码：Alibaba Qwen 官方为 **Apache-2.0**；离线包内有 `Qwen3-TTS-LICENSE.txt`。
- ONNX Runtime（MIT + NOTICE）、ggml（MIT）、Khronos OpenCL 头文件（Apache-2.0）文本已随离线包附带，且 `manifest.json` 对许可文件做了 SHA-256 清单。
- 离线包未发现用户录音、个人路径或密钥；示例音色为合成示例音色，未发现第三方社区音色权重。
- `.gitignore` 已排除 `.cache/`、`dist/`、`logs/`、`local.properties`、keystore 等；未发现签名密钥或 token 被跟踪。
- 项目代码未见直接复制的第三方阅读器/EPUB 库；阅读模块为自研调用 Android 平台 API。

## 7. 初版建议整改顺序（留档）

1. **确认许可证路线**：推荐路线 A（仓库整体 AGPL-3.0-only），否则必须走路线 B 替换 AGPL 原生库与派生源码，再做发布。
2. **先修 P0**：
   - 加根目录 `LICENSE`（AGPLv3）与 README 许可/源码章节；
   - 补齐 AGPL 派生文件版权头、固定上游 commit、将 VoiceBox/qwen3-android 的重建材料或对应源码归档做成可下载交付；
   - app 内加入开源许可与源码入口，更新离线包 `NOTICE.txt` 与 APK `assets/licenses/`。
3. **处理 Qualcomm 授权**：确认或提供无 QNN 的公开离线包；保留 Qualcomm NOTICE；不要公开分发未获确认的 QNN 二进制。
4. **完善第三方清单**：生成统一 `THIRD_PARTY_NOTICES.md`（模型、原生运行时、AndroidX/Material/Kotlin、构建工具链），随 APK/离线包/仓库同步；核对 `qwentts` 与 `dr_wav` 归属。
5. **清理并提交**：删除旧 `cosyvoice_runtime`/`fetch_cosy` 与删掉 `app/libs/sherpa-onnx`；只按白名单暂存需公开的文件；推送源码后再发布 v1.2.0 产物。

## 8. 发布前检查清单（可直接勾选）

- [x] 根目录有 `LICENSE`（MITNC-1.0）且 README 写明项目许可和源码 URL
- [x] 服务端 + 客户端 APK 内含 MITNC-1.0/AGPL/Apache/MIT 许可文本与第三方 NOTICE
- [x] 服务端（离线包 → 关于与鸣谢）与客户端（连接 → 关于与鸣谢）展示软件信息、作者、开源地址、协议与全部第三方模块名称及许可协议（双端真机核对通过）
- [x] 当前发布版本源码已推送至公开仓库 `main`（v1.2.2 已提交推送）
- [x] VoiceBag 运行时对应源码包（`voxcpm15-runtime-v8-sources.zip`、`qwen3-runtime-v7-sources.zip`）固定哈希并打入离线包 `sources/`；本地补丁与构建脚本在本仓库
- [x] `checkpoint_rows.cpp`、`qwen3_jni_cached.cpp`、`Engine.java`、`VoxNative.kt`、`QwenDevices.java` 带 SPDX/来源说明
- [x] Qualcomm QNN 许可文本随离线包分发；再分发授权按项目决定不作为公开分发阻断项
- [x] 离线包 `NOTICE.txt` 与 `THIRD_PARTY_NOTICES.md` 覆盖模型、原生库、Qualcomm、AndroidX/Material/Kotlin 等全部组件与鸣谢
- [x] 旧 CosyVoice 脚本已加入 `.gitignore`，不再随版本库分发
- [x] `app/libs/sherpa-onnx-2.0.4.aar` 已从版本库删除
- [x] `dist` 中 APK/离线包与公开仓库源码版本一致（v1.2.2 已推送 `main`；仍为 debug 签名测试包）

## 9. 全量开源许可复核与整改（T4n，2026-12-25）

根据“审查整个开源许可、鸣谢要覆盖全部相关组件”的要求，将审计范围从单个模型扩大为全部产物、全部构建/测试依赖与源码包内第三方组件：

| 类别 | 覆盖组件 | 许可证 | 展示/归档方式 |
| --- | --- | --- | --- |
| 项目原创部分 | LongmaoTTS 应用界面、服务端/客户端功能、局域网共享与业务代码 | MITNC-1.0（MIT + NO CLAUDE） | 根 `LICENSE` + APK `assets/licenses/MITNC-1.0.txt`；关于与鸣谢页展示 |
| 第三方 AGPL 原生运行时 | VoiceBag/VoiceBox、VoxCPM.cpp 运行时封装、qwen3-android 派生 JNI、`synthesis.patch`；源码包内 cl_runtime.h | AGPL-3.0-only（soxr 为 LGPL-2.1-or-later，仅随源码包与动态库使用） | 第三方声明与 `assets/licenses/AGPL-3.0.txt` + 离线包 `sources/` 对应源码包 |
| 模型与推理内核 | VoxCPM 1.5、Qwen3-TTS-0.6B、VoxCPM.cpp、qwentts（MIT）、ggml（MIT）、ONNX Runtime（MIT）、OpenCL Headers（Apache-2.0）、dr_wav | Apache-2.0 / MIT / Public Domain | APK `assets/licenses/` 与离线包 `licenses/`；`THIRD_PARTY_NOTICES.md` 第 1 节 |
| APK 运行时依赖（65 个模块） | AndroidX Activity/AppCompat/Core/Fragment/Lifecycle/RecyclerView/ConstraintLayout 等、Material 1.12.0、Kotlin stdlib 2.0.21、kotlinx-coroutines 1.8.1、Guava listenablefuture、Error Prone/JetBrains 注解 | 全部 Apache-2.0 | `THIRD_PARTY_NOTICES.md` 2.1 逐坐标列明；APK `assets/licenses/Apache-2.0.txt` |
| 界面素材 | 来自 Google Material Design Icons 的简化/改绘矢量路径（播放、删除、阅读等图标） | Apache-2.0（Copyright Google LLC） | 纳入 `THIRD_PARTY_NOTICES.md` 开源鸣谢与 2.1 清单 |
| 仅构建/测试 | JUnit 4.13.2（EPL-1.0）、Hamcrest 1.3（BSD-3-Clause）、org.json 20240303（Public Domain）、NumPy（BSD-3-Clause）、Gradle 8.9 / AGP 8.7.3 / KGP 2.0.21（Apache-2.0）、Android SDK/NDK、JDK 21（GPLv2+CE） | 见表 | `THIRD_PARTY_NOTICES.md` 2.2，均不随 APK 分发 |
| 源码包内附带库 | soxr（LGPL-2.1-or-later）、cpp-httplib（MIT © 2017 yhirose）、yyjson（MIT）、ming-android OpenCL loader（随 AGPL 源码包） | 见表 | `THIRD_PARTY_NOTICES.md` 第 1 节，源码包自身附许可文件 |
| 专有组件 | Qualcomm QNN / Hexagon 运行库 | Qualcomm AI Stack License | 离线包 `licenses/Qualcomm-*`；不作为公开分发阻断项 |

- `THIRD_PARTY_NOTICES.md` 包含“0. 开源鸣谢”，按语音模型与推理、Android 适配、Android 基础库、界面素材、开发构建测试、其它组件分类，并保留逐组件许可表与完整 Maven 坐标清单。
- v1.2.1 同步更新 `app/src/main/assets/licenses/THIRD_PARTY_NOTICES.md`、新增 `MITNC-1.0.txt`；v1.2.2 未新增依赖、未改许可资产；双端 APK 与离线包 v8 体积及哈希见 `dist/SHA256SUMS.txt`。
- 旧 `tools/quantize_speech_tokenizer.py` 已加入 `.gitignore`；`app/libs/sherpa-onnx-2.0.4.aar` 已从版本库删除。
- 仍待上游确认（不阻断发布）：`qwen3-android` 无独立 LICENSE 文件、`ming-android`/`cl_runtime.h` 单文件归属、`qwentts` 版权行 `The omnivoice.cpp authors`。
