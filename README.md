# 龙猫TTS（LongmaoTTS）

Android 离线声音克隆 TTS，仅提供**骁龙方案**，当前版本 **v1.2.2**（versionCode 25）。项目以 **MITNC-1.0（MIT + NO CLAUDE）** 开源。

v1.2.2 包含两个 APK：服务端（A 设备）负责离线合成与局域网共享，客户端（B 设备）通过局域网使用服务端的朗读能力，并可注册为系统 TTS。

## 功能一览

| 能力 | 说明 |
| --- | --- |
| 离线声音克隆 | 导入 3–10 秒人声或直接录音创建音色；本地离线合成，音频只保存在本机 |
| 双引擎 | 默认 VoxCPM 1.5（中英文、44.1 kHz、需要参考原文）；Qwen3-TTS-0.6B 作为多语种、免原文兜底 |
| 阅读与连续朗读 | 导入 TXT / EPUB，书架与进度保存；按标点分块，边生成边播，跨章自动续播 |
| 系统 TTS | 注册为 Android 系统 TTS 引擎，其它应用可通过系统接口调用 |
| 局域网 TTS 共享 | 服务端开启后，客户端通过同一 Wi-Fi 或服务端热点连接；客户端可朗读、阅读和提供系统 TTS |
| 合规与分发 | APK 与离线包随附许可证、第三方声明与原生运行时对应源码 |

## 当前产物

`dist/` 下仅保留当前版本的三个交付文件，哈希记录在 `dist/SHA256SUMS.txt`。

| 文件 | 说明 |
| --- | --- |
| `longmao-tts-snapdragon-1.2.2-debug.apk` | 服务端 App（`com.longmao.tts`，6,626,908 字节，debug 签名）：离线 TTS + 局域网共享 + 系统 TTS + 阅读 |
| `longmao-tts-client-1.2.2-debug.apk` | 客户端 App（`com.longmao.tts.client`，6,612,915 字节，debug 签名）：连接服务端朗读/阅读 + 系统 TTS |
| `longmao-tts-snapdragon-pack-v8.zip` | 离线包 v8（3.2.0，2,300,901,876 字节，75 个文件，解压约 2.59 GiB）：VoxCPM 1.5 + Qwen3-TTS-0.6B + 运行时 + 许可与源码 |

当前 SHA-256（完整值见 `dist/SHA256SUMS.txt`）：

- 服务端 APK：`c28b3bc3…9d8743`
- 客户端 APK：`e7d98be9…8adb71`
- 离线包 v8：`b5dc9974…c9a5`

历史 v6 / v7 离线包已停止支持，也不再随 `dist/` 分发。更长的审查与真机记录见 [`docs/project-review.md`](docs/project-review.md) 和 [`docs/device-test-plan.md`](docs/device-test-plan.md)。

## 快速上手

### 服务端（A 设备）

1. 安装 `longmao-tts-snapdragon-1.2.2-debug.apk`。覆盖安装会保留音色库、书架和进度；旧 v6 / v7 离线包会被清理，需要重新导入 v8。
2. 把 `longmao-tts-snapdragon-pack-v8.zip` 传到设备，打开 App →「离线包」→「导入离线包 (.zip)」。导入时会逐个文件校验大小与 SHA-256；建议预留约 10 GB 可用空间。
3. 首次导入完成后自动铺示例音色，默认使用 VoxCPM 1.5。旧版本落盘的 `synth_engine=qwen3` 会在升级后一次性迁移为 VoxCPM，之后手动切换会保留。
4. 「音色」页：导入本地音频（mp3 / m4a / wav / flac / ogg 等）或直接录音（最长 20 秒），可填写名称、参考原文、性别、语言与风格标签。
   - 有原文且音频 ≥ 1.2 秒：两个引擎都可用。
   - 无原文：仅 Qwen3 可用；VoxCPM 会在合成时自动回退 Qwen3 并提示原因。
5. 「合成」页：选音色 → 选引擎 → 输入文字 → 开始合成。支持边生成边播、暂停/继续、重播、保存 WAV 与分享；结果卡展示时长、RTF、首音耗时和运行后端。
6. 「阅读」页：导入 TXT / EPUB，点击历史卡片继续阅读；可点击段落从该段开始朗读，拖动进度条回跳本章。
7. 「离线包」页底部可开启「局域网 TTS 共享」，并查看系统 TTS 引擎状态与执行自检；「关于与鸣谢」页集中展示软件信息、作者、开源地址、协议与第三方开源鸣谢。

### 客户端（B 设备）

1. 安装 `longmao-tts-client-1.2.2-debug.apk`。客户端不含离线模型，也不提供音色录入、音色管理或引擎切换。
2. 在服务端「离线包」页打开「局域网 TTS 共享」，记下地址、端口（默认 18765）与 6 位配对码。
3. 客户端「连接」页：两台设备连接同一 Wi-Fi 或服务端热点，点「搜索局域网」自动填入地址，或手动填写地址与配对码后点「连接」。首次配对成功后会保存 token，之后可自动重连。
4. 「朗读」页可直接输入文本（单次最多 2000 字），由服务端流式合成并在本机播放，可停止或保存 WAV。
5. 「阅读」页导入 TXT / EPUB，连续朗读、暂停、停止、上一章 / 下一章均可用；后台播放由前台服务保活。
6. 需要让其它应用调用时，在客户端「连接」页进入「系统 TTS 设置」，把首选引擎改为「龙猫TTS 客户端」，再点「测试系统朗读」验证。
7. 客户端「连接」页底部同样提供「关于与鸣谢」入口，展示软件信息与全部第三方开源鸣谢。

### 局域网共享规则

- 客户端始终使用服务端当前正在使用的音色；引擎由服务端按「VoxCPM 默认 + Qwen3 自动回退」解析，客户端不能自行切换。
- 服务端同一时间只服务一台设备，且不排队：已有设备连接时，新连接直接收到 `BUSY`；服务端本机正在合成时，共享请求也立即返回忙。
- 主通道为同 Wi-Fi / SoftAP + TCP；蓝牙 P2 回退本期未实现。

## 双引擎与自动回退

| 项目 | VoxCPM 1.5（默认主引擎） | Qwen3-TTS-0.6B（兜底引擎） |
| --- | --- | --- |
| 参考原文 | 必填 | 可选（留空仅提取音色特征） |
| 语种 | 中文、英文 | 中文、英文、日、韩、德、法、意、葡、西、俄 |
| 输出 | 44.1 kHz | 24 kHz |
| 加速路线 | HTP → OpenCL → CPU | Talker CPU；编解码 Vulkan / HTP 优先，失败回退 |
| 高级参数 | 不支持语速；无采样参数面板 | 支持 seed、采样参数、最大生成长度；不支持语速 |

**自动回退（VoxCPM → Qwen3）**：默认使用 VoxCPM 时，若当前音色缺少参考原文、参考音频不足 1.2 秒、文本含中英文以外文字，或设备/离线包不具备 VoxCPM，合成页、阅读页与系统 TTS 会自动改用 Qwen3 完成本次朗读并提示原因。两个引擎都不可用时保留首选引擎并显示错误。用户手动切到 Qwen3 后会持久保留。

**真机性能参考**（SM8650Q 骁龙 8 Gen 3 6 核 / 8 GB 平板，2026-12-25）：

- VoxCPM 1.5：42 字冷态 RTF 0.71 / 首音 1.34 秒，热态 RTF 0.61 / 首音 0.73 秒；阅读页连续朗读 24+ 分块 RTF 0.54–0.68、首音 0.39–0.59 秒、0 欠载；首次 HTP 加载 10.4 秒（含图编译），重新打开约 2.3 秒。
- Qwen3-TTS-0.6B：103 字热态 RTF 0.72–0.73，270 字 0.74–0.75，506 字 0.79–0.80；热态首音 0.68–0.69 秒。
- 未纳入的路线：CosyVoice3 短句首音固定开销大且与 Qwen3 同源，已移除；VoxCPM2 与 GPT-SoVITS 在当前 8 GB 设备上不合适。

## 离线包规范（format 1）

公共字段：`format=1`、`packId="longmao-tts-offline"`、`packType="full"`、`plan="snapdragon"`、`version>0`、`engines`（需同时含 `voxcpm` 与 `qwen3`，不得含已下线的 `cosyvoice`）、`files:[{path,size,sha256}]`；可选 `versionName / minAppVersionCode / displayName / description / createdAt / defaultThreads`。解压与压缩体积上限均为 6 GB。

```
longmao-tts-snapdragon-pack-v8.zip
├── manifest.json (packType=full, plan=snapdragon, version=8 / 3.2.0, engines=[voxcpm, qwen3])
├── NOTICE.txt
├── voices/demo/{ref.wav, voice.json}
├── models/voxcpm/official/{q8-vae-f16.gguf, prompt.f32, prompt_text.txt}
├── models/voxcpm/basic/{decoder.bin, audio.cl}
├── models/voxcpm/htp/{velocity.onnx, time.f32, dt.f32}
├── runtime/voxcpm/{libvox_cpu_features.so, libvoicebox_voxcpm15.so, provider-probe.onnx}
│   ├── int8mm/libvoicebox_voxcpm15.so
│   ├── assets/steps/{4..9, 11..30}.f32        （10 步直接用 models/htp 的 time/dt）
│   └── qnn/{libonnxruntime-qnn.so, libQnnHtp.so, libQnnHtpPrepare.so,
│            libQnnSystem.so, libQnnHtpV75Stub.so, libQnnHtpV75Skel.so}
├── models/qwen3/{qwen-talker-0.6b-base-Q4_K_M.gguf, qwen-tokenizer-12hz-F32.gguf}
├── runtime/{libqwen3_checkpoint.so, libqwen3_cpu_features.so, cpu/…, accelerated/…}
├── licenses/{Longmao-MITNC-1.0, VoxCPM, VoxCPM.cpp, GGML, Khronos-OpenCL, ONNXRuntime(+NOTICE), Qualcomm, Qwen3-TTS, qwentts, VoiceBox}…
└── sources/{README.txt, voxcpm15-runtime-v8-sources.zip, qwen3-runtime-v7-sources.zip}
```

- `qwen-tokenizer-12hz-F32.gguf` 是部署名，实际内容为选择性 F16 转换版本（`tools/convert_qwen_codec_f16.py` 生成）。
- 原生运行时：Qwen3 基于 `qwen3-android`（JNI `com.qwen3.android.Engine`，本地补丁在 `tools/qwen_runtime/`）；VoxCPM 基于 VoiceBag `voxcpm15-runtime-v8`（JNI `VoxNative`，管道命令 `enroll / prompt / stream`）。
- 两套原生库都包含 VoiceBox（AGPL-3.0）补丁；VoxCPM 模型为 Apache-2.0；QNN 运行库为 Qualcomm 专有许可。

## 系统 TTS 说明

- 服务端 `LongmaoTextToSpeechService` 与客户端 `ClientTtsService` 都已注册为系统 TTS 服务。
- 系统音色按「音色 · 引擎 · 语种」暴露：VoxCPM 支持中/英文，Qwen3 支持 10 语种。同一音色两个引擎都可用时，默认优先 VoxCPM；调用文本含中英文以外文字时自动回退到对应 Qwen3 条目。
- 两个引擎都不支持语速调节，系统传入的语速参数按 1.0× 处理。
- TalkBack 逐焦点短句对首音延时敏感，不在支持与验收范围内。

## 构建与发布

```powershell
# 环境：JDK 21、Android SDK、Gradle 缓存（按本机安装位置设置）
$env:JAVA_HOME = "<JDK 21 目录>"; $env:GRADLE_USER_HOME = "<Gradle 缓存目录>"; $env:ANDROID_HOME = "<Android SDK 目录>"

# 只构建双端 APK（不重建离线包）
pwsh -NoProfile -File tools\release.ps1 -SkipPacks

# 重建离线包需要：下载并校验模型/运行时缓存与合规源码包
pwsh -NoProfile -File tools\fetch_voxcpm.ps1        # VoxCPM 1.5 运行时与权重 → .cache\voxcpm
pwsh -NoProfile -File tools\fetch_qwen.ps1          # Qwen3 运行时与权重 → .cache\qwen3
pwsh -NoProfile -File tools\fetch_compliance_sources.ps1  # 对应源码包 → .cache\compliance

# 构建并校验 v8 离线包 → dist\longmao-tts-snapdragon-pack-v8.zip
pwsh -NoProfile -File tools\build_pack.ps1
pwsh -NoProfile -File tools\verify_pack.ps1

# 一键发布：单测 + 双端 APK + 构建/校验离线包
pwsh -NoProfile -File tools\release.ps1
```

- 单测命令：`.\gradlew.bat :app:testSnapdragonDebugUnitTest`。
- `build_pack.ps1` 默认读取 `.cache\voxcpm`、`.cache\qwen3` 与 `.cache\compliance`；`verify_pack.ps1` 会校验 75 个文件、必需许可/源码文件，并断言 VoxCPM 主干为 official Q8_0 `q8-vae-f16.gguf`（1,031,444,192 字节）、Qwen Codec 为选择性 F16（358,456,000 字节）。
- 当前构建只使用上述脚本；旧 CosyVoice 脚本、解锁工具与历史量化脚本已停止维护并从 Git 版本库排除。

## 源码结构

```
app/src/main/java/com/longmao/tts/
├── App.kt / core/        Plan、Prefs、PlaybackTuning、CpuTopology 等全局配置
├── pack/                 PackManifest / PackManager（导入校验、原子替换、旧数据清理）
├── tts/                  VoxEngine / QwenEngine / QwenOptions / QwenAccel / QwenLanguageDetector /
│                         SystemTts / LongmaoTextToSpeechService / SynthService
├── voice/                EngineSelector（默认引擎与自动回退）/ VoiceCompat / VoiceStore
├── reader/               ReaderController / BookParser / TextChunker
├── share/                ShareProtocol / ShareServer / ShareClient / SharePrefs / ShareService
├── audio/                StreamingPlayer / AudioPlayer / WavWriter
└── ui/                   StudioFragment / ReaderFragment / VoicesFragment / PackFragment / 各类 Sheet

app/src/client/java/com/longmao/tts/client/    （client flavor：com.longmao.tts.client）
├── ClientMainActivity / ClientStudioFragment / ClientReaderFragment / ClientConnectFragment
├── ClientPrefs / ClientSession / ClientReaderController / ClientReaderService
└── ClientTtsService
app/src/client/AndroidManifest.xml              （移除服务端入口，只注册客户端组件）

app/src/main/java/dev/renakoni/voicebox/…       VoxCPM / Qwen3 设备与 JNI 最小绑定
```

## 开源许可与合规

- 本项目原创部分以 **MITNC-1.0（MIT + NO CLAUDE）** 发布，许可证全文见 [`LICENSE`](LICENSE)；全部第三方组件、上游版本、本地修改与许可清单见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。VoiceBag / VoiceBox 等第三方组件仍遵循各自上游许可。
- 对应源代码：应用源码即本仓库，v1.2.2 已推送至 `main` 分支；离线包 `sources/` 内随附 `voxcpm15-runtime-v8-sources.zip` 与 `qwen3-runtime-v7-sources.zip`，`licenses/` 内随附全部许可证与 NOTICE。
- APK 内 `assets/licenses/` 随包提供 MITNC-1.0 许可证、第三方许可全文与完整第三方声明；服务端「离线包 → 关于与鸣谢」与客户端「连接 → 关于与鸣谢」为统一展示入口：上方为软件名称、作者、开源地址与开源协议，下方按分组列出全部第三方开源模块名称与许可协议。
- Qualcomm QNN 运行库为专有组件，随离线包保留 Qualcomm 许可与 NOTICE；其再分发授权不再作为公开分发阻断项。审查与整改记录见 [`docs/open-source-compliance-review.md`](docs/open-source-compliance-review.md)。

## 版本记录

| 版本 | 日期 | 要点 |
| --- | --- | --- |
| v1.2.2 | 2026-12-25 | 修复 VoxCPM 每段开头的无意义首音：参考音频尾补 500ms 静音并裁掉前导静音 |
| v1.2.1 | 2026-12-25 | 项目协议统一为 MITNC-1.0；新增「关于与鸣谢」页，集中展示软件信息与全部第三方模块名称及协议；去掉 QNN 发布阻断项 |
| v1.2.0 | 2026-12-25 | 局域网 TTS 共享、独立客户端包、全项目开源合规整改 |
| v1.1.1 | 2026-12-25 | 默认主引擎切到 VoxCPM 1.5，Qwen3 自动回退 |
| v1.1.0 | 2026-12-25 | 模型路线切换为 VoxCPM 1.5 + Qwen3-TTS，移除 CosyVoice3 |
| v1.0.0 及更早 | 2026-12-24 | Qwen3 主引擎 + CosyVoice3 备用；ZipVoice / sherpa-onnx 停用 |

完整变更说明见 [`docs/changelog.md`](docs/changelog.md)。