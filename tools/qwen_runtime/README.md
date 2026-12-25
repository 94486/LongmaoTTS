# Qwen3 运行时 v9（骁龙）

`qwen3-runtime-v9` = VoiceBag `qwen3-runtime-v7` + 两项本地优化。

## 改动

1. **Talker KV Cache 4096 → 2048**：直接修改三个预编译库中的一条 arm64 指令（`mov w4, #0x1000` → `mov w4, #0x800`），其余 Vulkan / Hexagon HTP / int8mm 代码保持原样：
   - `cpu/libqwen3_jni.so`
   - `accelerated/libqwen3_jni.so`
   - `accelerated/int8mm/libqwen3_jni.so`
   脚本会校验修改前后的 SHA-256，任何不匹配立即中止。
2. **ICL 参考音频编码缓存 + KV 安全收紧**：由 `qwen3_jni_cached.cpp` + `checkpoint_rows.cpp` 重编 `libqwen3_checkpoint.so`：
   - 带参考原文时调用 `qt_extract_voice_ref` 提取 `ref_spk_emb` / `ref_codes`，按 24 kHz PCM 的 FNV-1a 哈希缓存（最多 8 个音色，`open/close` 清空），后续块跳过 speaker encoder 与 codec encode；
   - **ICL 开头渗音修复**：提取 `ref_codes` 前在参考音频尾部补齐 0.5 s 静音（对齐上游 `_load_ref_audio_with_silence`），避免参考音频最后一个音素渗入生成音频开头（0–60 ms 的“莫名发音”）；
   - **v9 修复**：`find_voice_ref` 原来用 `const auto & entry = *it` 引用 vector 元素，`erase(it)` 后引用悬垂，缓存对象的析构把 `ref_T` 清零并导致第二次合成报 `--ref-text requires --ref-wav or --ref-rvq`。现改为按值拷贝 `shared_ptr` 后再移动，缓存命中后 `ref_T=77` 保持有效，并可复用 runtime 的 codec ICL 状态快照（跳过首次约 5.4 s 的参考帧预热）。
   - 调用前按 `text bytes + transcript bytes + ref_T + 128 + 8` 估算提示上界，将 `max_new_tokens` 收紧到 2048 上下文内，避免 prefill/decode 越界；
   - 日志 tag `QwenNative` 输出 `voice ref cached` / `voice ref cache hit` 与 `KV=2048 ... clamp max_new_tokens`。
3. **CPU 线程保持上游策略**：上游 `backend_cpu_n_threads()` 为 `hardware_concurrency() / 2`，6 核骁龙平板为 3 线程。曾尝试二进制补丁改为 6 线程；实测同一设备同一音色：3 线程热态 RTF ≈ 0.78、4 线程 ≈ 0.82（逐帧略快但整体受 Codec/热状态影响）、5 线程 ≈ 1.16、6 线程退化到 ≈ 1.7（TalkerDecode 16 ms → 48 ms/frame）。5/6 线程与并发 Codec 争抢 CPU 核反而显著变慢，因此撤销线程补丁，保留原版 `/2`。

> v0.9.1 曾将 Codec 换为 `qwen-tokenizer-12hz-Q4_K_M.gguf`，实测在骁龙平板 Adreno Vulkan 路径下触发 `Failed to link shaders` → `vk::createComputePipeline ErrorUnknown` → SIGABRT；v0.9.2 起骁龙离线包回退 F32 Codec（`qwen-tokenizer-12hz-F32.gguf`），保留本运行时 v8/v9 的 ICL 缓存与 KV 2048。

## 生成

```powershell
# 前置：stock v7 已解压到 .cache\qwen3\qwen3-runtime-v7，
#       .cache\qwen3\qwen3-sources\qwen3-android 含上游源码与头文件，
#       已安装 NDK 28.2.13676358。
pwsh tools\qwen_runtime\prepare_runtime_v9.ps1
```

输出目录 `.cache\qwen3\qwen3-runtime-v9`，确定性 SHA-256：

| 文件 | SHA-256 |
| --- | --- |
| `libqwen3_checkpoint.so` | `82c9d9f4383109aa0b3cbcbf3be060a3e11915a760d855b423a49d36882c84af` |
| `cpu/libqwen3_jni.so` | `b5bec40abc73715a0d4488d1463abe4efcdfc4fd9efd170075c2fec19faccdf1` |
| `accelerated/libqwen3_jni.so` | `6b702807c441947baac1e87462a042d7b2e691598945e4a909988dc49affa233` |
| `accelerated/int8mm/libqwen3_jni.so` | `088319634e4546ca016fc281656ca19c5cb8b77d2ae1e096711d307519b1b345` |

> `checkpoint_rows.cpp` 来自 VoiceBox（AGPL-3.0），`qwen3_jni_cached.cpp` 派生自 VoiceBox 的 `synthesis.patch` 与 qwen3-android 的 `native/qwen3_jni.cpp`；分发二进制时请遵守对应许可义务。

## HTP（Hexagon NPU）使用前提

APK 的 `AndroidManifest.xml` 必须在 `<application>` 内声明：

```xml
<uses-native-library android:name="libcdsprpc.so" android:required="false" />
```

`targetSdk 31+` 下若未声明，ggml-hexagon 的 `htpdrv_init()` 执行 `dlopen("libcdsprpc.so")` 会报 `library "libcdsprpc.so" not found`，HTP 探测在进入任何 FastRPC 调用前即返回 false，只能回退 Vulkan/CPU。该声明已加入本仓库 manifest。