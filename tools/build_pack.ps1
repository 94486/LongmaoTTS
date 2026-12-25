#requires -Version 7.0
<#
.SYNOPSIS
  构建龙猫TTS骁龙方案离线包（VoxCPM 1.5 + Qwen3-TTS-0.6B 统一包）。

.DESCRIPTION
  输入：
    .cache\voxcpm\models\{official,basic,htp}、runtime、licenses  （tools\fetch_voxcpm.ps1 下载整理）
    .cache\demo_voice                       （示例音色，可选）
    .cache\qwen3\qwen3-runtime-v9、qwen-talker-0.6b-base-Q4_K_M.gguf、qwen-tokenizer-12hz-F16.gguf
  输出：dist\longmao-tts-snapdragon-pack-v8.zip（packType=full，当前发布版：VoxCPM 1.5 + Qwen3-TTS-0.6B）
  Qwen3 默认打入 qwen-tokenizer-12hz-F16.gguf（部署名保持 qwen-tokenizer-12hz-F32.gguf）。
  可通过 -PackVersion/-PackVersionName/-ZipName 输出其他编号的包。

.EXAMPLE
  pwsh tools\build_pack.ps1
#>
param(
    [string]$VoxCacheDir = "",
    [string]$DemoDir = "",
    [string]$QwenRuntimeDir = "",
    [string]$QwenModelDir = "",
    [string]$ComplianceCacheDir = "",
    [string]$CacheDir = "",
    [string]$OutDir = "",
    [int]$PackVersion = 8,
    [string]$PackVersionName = "3.2.0",
    [int]$MinAppVersionCode = 21,
    [switch]$AllowLegacyModels,
    [string]$ZipName = "",
    [switch]$KeepStage
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $CacheDir) { $CacheDir = Join-Path $root ".cache" }
if (-not $VoxCacheDir) { $VoxCacheDir = Join-Path $CacheDir "voxcpm" }
if (-not $DemoDir) { $DemoDir = Join-Path $CacheDir "demo_voice" }
if (-not $QwenRuntimeDir) { $QwenRuntimeDir = Join-Path $CacheDir "qwen3\qwen3-runtime-v9" }
if (-not $QwenModelDir) { $QwenModelDir = Join-Path $CacheDir "qwen3" }
if (-not $ComplianceCacheDir) { $ComplianceCacheDir = Join-Path $CacheDir "compliance" }
if (-not $OutDir) { $OutDir = Join-Path $root "dist" }
$stageRoot = Join-Path $CacheDir "pack_stage"
$id = "snapdragon"
$stage = Join-Path $stageRoot $id

# ---- VoxCPM 1.5 期望值（与 tools\fetch_voxcpm.ps1 下载的 v1 权重一致）----
$voxPinned = [ordered]@{
    "models\official\q8-vae-f16.gguf"         = @{ Size = 1031444192L; Sha = "663d208463e251d85e93ca536d514ddd4f018b41c598a99e9257ed0fffd93228" }
    "models\official\prompt.f32"              = @{ Size = 52224L; Sha = "5de4eeec941a6c2d126ea903f8acaabb162aa3efd786597a5f819258ec028141" }
    "models\official\prompt_text.txt"         = @{ Size = 131L; Sha = "c3a314403dbbda7af60967b040c0be663553190356626eec191ce6e2d10787b6" }
    "models\basic\decoder.bin"                = @{ Size = 85860684L; Sha = "f9e740487965de50146be4673b1b6c07c5a26a8f8aac271f2118688643633dae" }
    "models\basic\audio.cl"                   = @{ Size = 3025L; Sha = "70f9bf3aff3238c8dd4fbab0adf524d6a9666afbc1965ad6e37ff335fae2ed45" }
    "models\htp\velocity.onnx"                = @{ Size = 479103422L; Sha = "5909ab4331eeb85bdadecf523248700441f65d60846a513aa93bd590b6d39ede" }
    "models\htp\time.f32"                     = @{ Size = 36864L; Sha = "f9d4e60e5f070fcf94bf502831e3d0b41db862c6eefb487519c70a9f2fada1ce" }
    "models\htp\dt.f32"                       = @{ Size = 36L; Sha = "0ba1c846d5cb5a81c8168cb27d85c79f080070742637e3c1163f97163a60f4a9" }
}
$voxRuntimeFiles = @(
    "libvox_cpu_features.so",
    "libvoicebox_voxcpm15.so",
    "provider-probe.onnx",
    "int8mm/libvoicebox_voxcpm15.so"
)
# 10 步不放步长表：原生直接读取 models\htp\time.f32 与 dt.f32（已验证的 HTP 图）
$voxStepFiles = @(4..30 | Where-Object { $_ -ne 10 } | ForEach-Object { "assets/steps/$_.f32" })
$voxQnnFiles = @(
    "libonnxruntime-qnn.so",
    "libQnnHtp.so",
    "libQnnHtpPrepare.so",
    "libQnnSystem.so",
    "libQnnHtpV75Stub.so",
    "libQnnHtpV75Skel.so"
)
$voxLicenseNames = @(
    "VoxCPM-LICENSE.txt",
    "VoxCPM.cpp-LICENSE.txt",
    "VoxCPM.cpp-NOTICE.txt",
    "GGML-LICENSE.txt",
    "Khronos-OpenCL-LICENSE.txt",
    "ONNXRuntime-LICENSE.txt",
    "ONNXRuntime-NOTICE.txt",
    "Qualcomm-LICENSE.pdf",
    "Qualcomm-NOTICE.txt"
)

$qwenTalkerFile = "qwen-talker-0.6b-base-Q4_K_M.gguf"
$qwenTalkerSha = "4b468ec7b1f62b90ef4ca316c0aa57deadfd54b2cf9651703ea753cedaf04226"
$qwenCodecPackName = "qwen-tokenizer-12hz-F32.gguf"
$qwenCodecF32File = "qwen-tokenizer-12hz-F32.gguf"
$qwenCodecF32Sha = "b16b95557c7c7340a121757bd6855b9609e1cf4ad3fad0778b89393293ae5f3d"
$qwenCodecF16File = "qwen-tokenizer-12hz-F16.gguf"
$qwenCodecF16Sha = "8acfd21a8e6fd682f82837eb1df0618cee0e0a21325730da11189f2c156d7110"
$complianceSources = @(
    @{ Name = "voxcpm15-runtime-v8-sources.zip"; Sha = "1cdb5eb45f9b4ed991970a0a9dfa0a1aeadb4f1fb605af5b3c78b579135a8ffc" },
    @{ Name = "qwen3-runtime-v7-sources.zip"; Sha = "d991f09b983090d8d794fd4a28f8fbede61edd309af2276e3b09782b3560a287" }
)
$projectLicensePath = Join-Path $root "LICENSE"

function Write-Utf8NoBom([string]$Path, [string]$Text) {
    [System.IO.File]::WriteAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
}

function Get-Sha256Hex([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

# ---------- 输入校验 ----------
Write-Host "[$id] 校验 VoxCPM 1.5 权重与运行时…"
foreach ($rel in $voxPinned.Keys) {
    $p = Join-Path $VoxCacheDir $rel
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "VoxCPM 缺少文件：$p（先运行 tools\fetch_voxcpm.ps1）" }
    $exp = $voxPinned[$rel]
    if ((Get-Item -LiteralPath $p).Length -ne $exp.Size) { throw "VoxCPM 文件大小不符：$p" }
    if ((Get-Sha256Hex $p) -ne $exp.Sha) { throw "VoxCPM 文件 SHA-256 不符：$p" }
}
foreach ($rel in ($voxRuntimeFiles + $voxStepFiles)) {
    $p = Join-Path $VoxCacheDir ("runtime\" + $rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "VoxCPM 运行时缺少文件：$p（先运行 tools\fetch_voxcpm.ps1）" }
}
foreach ($n in $voxQnnFiles) {
    $p = Join-Path $VoxCacheDir ("runtime\qnn\" + $n)
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "VoxCPM QNN 运行库缺少文件：$p（先运行 tools\fetch_voxcpm.ps1）" }
}
foreach ($n in $voxLicenseNames) {
    $p = Join-Path $VoxCacheDir ("licenses\" + $n)
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "缺少 VoxCPM 许可文件：$p（先运行 tools\fetch_voxcpm.ps1）" }
}

$hasDemo = (Test-Path -LiteralPath (Join-Path $DemoDir "ref.wav") -PathType Leaf) -and
           (Test-Path -LiteralPath (Join-Path $DemoDir "voice.json") -PathType Leaf)
if (-not $hasDemo) { Write-Warning "未找到示例音色（$DemoDir），离线包将不包含示例音色。" }

$qwenTalkerPath = Join-Path $QwenModelDir $qwenTalkerFile
if (-not (Test-Path -LiteralPath $qwenTalkerPath -PathType Leaf)) { throw "缺少 Qwen3 权重：$qwenTalkerPath（先运行 tools\fetch_qwen.ps1）" }
if ((Get-Sha256Hex $qwenTalkerPath) -ne $qwenTalkerSha) { throw "Qwen3 权重 SHA-256 不符：$qwenTalkerPath" }

$qwenCodecSourceFile = $qwenCodecF32File
$qwenCodecSourceSha = $qwenCodecF32Sha
if (-not $AllowLegacyModels) {
    $qwenCodecSourceFile = $qwenCodecF16File
    $qwenCodecSourceSha = $qwenCodecF16Sha
}
$qwenCodecSource = Join-Path $QwenModelDir $qwenCodecSourceFile
if (-not (Test-Path -LiteralPath $qwenCodecSource -PathType Leaf)) {
    throw "缺少 Qwen3 Codec 权重：$qwenCodecSource（先运行 tools\fetch_qwen.ps1，优化版见 tools\convert_qwen_codec_f16.py）"
}
if ((Get-Sha256Hex $qwenCodecSource) -ne $qwenCodecSourceSha) { throw "Qwen3 Codec 权重 SHA-256 不符：$qwenCodecSource" }

$runtimeCommon = @(
    "libqwen3_checkpoint.so",
    "libqwen3_cpu_features.so",
    "cpu/libqwen3_jni.so"
)
$runtimeAccel = @(
    "accelerated/libqwen3_jni.so",
    "accelerated/int8mm/libqwen3_jni.so",
    "accelerated/libggml-htp-v73.so",
    "accelerated/libggml-htp-v75.so",
    "accelerated/libggml-htp-v79.so",
    "accelerated/libggml-htp-v81.so",
    "accelerated/libggml-htp-v85.so"
)
$qwenLicenseFiles = @(
    "licenses/ggml-LICENSE.txt",
    "licenses/Qwen3-TTS-LICENSE.txt",
    "licenses/qwentts-LICENSE.txt",
    "licenses/VoiceBox-LICENSE.txt"
)
foreach ($rel in ($runtimeCommon + $runtimeAccel + $qwenLicenseFiles)) {
    $p = Join-Path $QwenRuntimeDir ($rel.Replace('/', '\'))
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "Qwen3 运行时目录缺少文件：$p" }
}
if (-not (Test-Path -LiteralPath $projectLicensePath -PathType Leaf)) { throw "缺少项目许可证：$projectLicensePath" }
foreach ($s in $complianceSources) {
    $p = Join-Path $ComplianceCacheDir $s.Name
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "缺少对应源代码包：$p（先运行 tools\fetch_compliance_sources.ps1）" }
    if ((Get-Sha256Hex $p) -ne $s.Sha) { throw "对应源代码包 SHA-256 不符：$p" }
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
if (Test-Path -LiteralPath $stageRoot) { Remove-Item -LiteralPath $stageRoot -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stage | Out-Null

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$createdAt = [DateTimeOffset]::Now.ToString("yyyy-MM-ddTHH:mm:sszzz")

# ---- VoxCPM 1.5 ----
Write-Host "[$id] 复制 VoxCPM 1.5 权重（official/basic/htp）与示例提示…"
foreach ($rel in $voxPinned.Keys) {
    $dst = Join-Path $stage ("models\voxcpm\" + $rel.Substring("models\".Length))
    New-Item -ItemType Directory -Force -Path (Split-Path -Path $dst -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $VoxCacheDir $rel) -Destination $dst
}
Write-Host "[$id] 复制 VoxCPM 运行时（$($voxRuntimeFiles.Count + $voxStepFiles.Count + $voxQnnFiles.Count) 个文件）…"
foreach ($rel in $voxRuntimeFiles) {
    $dst = Join-Path $stage ("runtime\voxcpm\" + $rel.Replace('/', '\'))
    New-Item -ItemType Directory -Force -Path (Split-Path -Path $dst -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $VoxCacheDir ("runtime\" + $rel.Replace('/', '\'))) -Destination $dst
}
foreach ($rel in $voxStepFiles) {
    $dst = Join-Path $stage ("runtime\voxcpm\" + $rel.Replace('/', '\'))
    New-Item -ItemType Directory -Force -Path (Split-Path -Path $dst -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $VoxCacheDir ("runtime\" + $rel.Replace('/', '\'))) -Destination $dst
}
foreach ($n in $voxQnnFiles) {
    $dst = Join-Path $stage ("runtime\voxcpm\qnn\" + $n)
    New-Item -ItemType Directory -Force -Path (Split-Path -Path $dst -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $VoxCacheDir ("runtime\qnn\" + $n)) -Destination $dst
}
New-Item -ItemType Directory -Force -Path (Join-Path $stage "licenses") | Out-Null
foreach ($n in $voxLicenseNames) {
    Copy-Item -LiteralPath (Join-Path $VoxCacheDir ("licenses\" + $n)) -Destination (Join-Path $stage ("licenses\" + $n))
}

# ---- Qwen3 ----
$qwenOut = Join-Path $stage "models\qwen3"
New-Item -ItemType Directory -Force -Path $qwenOut | Out-Null
Write-Host "[$id] 复制 Qwen3 权重…"
Copy-Item -LiteralPath $qwenTalkerPath -Destination (Join-Path $qwenOut $qwenTalkerFile)
Copy-Item -LiteralPath $qwenCodecSource -Destination (Join-Path $qwenOut $qwenCodecPackName)
$runList = @($runtimeCommon) + $runtimeAccel
Write-Host "[$id] 复制 Qwen3 运行时（$($runList.Count) 个文件）…"
foreach ($rel in ($runList + $qwenLicenseFiles)) {
    $dstRel = if ($runList -contains $rel) { "runtime/$rel" } else { $rel }
    $dst = Join-Path $stage ($dstRel.Replace('/', '\'))
    New-Item -ItemType Directory -Force -Path (Split-Path -Path $dst -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $QwenRuntimeDir ($rel.Replace('/', '\'))) -Destination $dst
}

# ---- 示例音色 ----
if ($hasDemo) {
    $demoOut = Join-Path $stage "voices\demo"
    New-Item -ItemType Directory -Force -Path $demoOut | Out-Null
    Copy-Item -LiteralPath (Join-Path $DemoDir "ref.wav") -Destination (Join-Path $demoOut "ref.wav")
    Copy-Item -LiteralPath (Join-Path $DemoDir "voice.json") -Destination (Join-Path $demoOut "voice.json")
}

# ---- 项目许可与对应源代码 ----
Copy-Item -LiteralPath $projectLicensePath -Destination (Join-Path $stage "licenses\Longmao-AGPL-3.0.txt")
$sourcesOut = Join-Path $stage "sources"
New-Item -ItemType Directory -Force -Path $sourcesOut | Out-Null
foreach ($s in $complianceSources) {
    Copy-Item -LiteralPath (Join-Path $ComplianceCacheDir $s.Name) -Destination (Join-Path $sourcesOut $s.Name)
}
$sourcesReadme = @(
    "龙猫TTS 离线包 · 对应源代码说明",
    "==========================================",
    "项目许可：AGPL-3.0-only（见 ../licenses/Longmao-AGPL-3.0.txt）",
    "应用源码：https://github.com/94486/LongmaoTTS （v1.2.0；发布产物时同步推送对应提交）",
    "",
    "本目录包含离线包内两套原生运行时的上游对应源代码包：",
    "- voxcpm15-runtime-v8-sources.zip",
    "  来自 https://github.com/Renakoni/VoiceBag/releases/tag/voxcpm15-runtime-v8",
    "  含 VoxCPM Android 绑定/补丁源码与 upstream.json（VoxCPM.cpp e5b89534、VoxCPM 300e4260）。",
    "- qwen3-runtime-v7-sources.zip",
    "  来自 https://github.com/Renakoni/VoiceBag/releases/tag/qwen3-runtime-v7",
    "  含 qwen3-android、VoiceBox 补丁与 Qwen3-TTS 相关源码。",
    "",
    "离线包中的 qwen3-runtime-v9 是在 v7 源码基础上应用本仓库 tools/qwen_runtime/ 下的",
    "qwen3_jni_cached.cpp、checkpoint_rows.cpp、prepare_runtime_v9.ps1 等本地补丁得到。",
    "完整构建与打包步骤见仓库 tools/qwen_runtime/README.md、tools/build_pack.ps1。",
    "第三方组件与许可清单见仓库 THIRD_PARTY_NOTICES.md 与本包 NOTICE.txt / licenses/。"
)
Write-Utf8NoBom (Join-Path $sourcesOut "README.txt") (($sourcesReadme -join "`n") + "`n")

# ---- 组件来源/许可说明 ----
$noticeLines = [System.Collections.Generic.List[string]]::new()
$noticeLines.AddRange([string[]]@(
    "龙猫TTS 离线包 · 组件来源与许可说明",
    "==========================================",
    "龙猫TTS 项目许可：AGPL-3.0-only（licenses/Longmao-AGPL-3.0.txt；仓库 LICENSE）",
    "应用源码：https://github.com/94486/LongmaoTTS （v1.2.0）",
    "对应源代码：原生运行时源码包见 sources/ 目录；第三方声明见仓库 THIRD_PARTY_NOTICES.md",
    "",
    "1. VoxCPM 1.5（models/voxcpm/）",
    "   - 上游模型：VoxCPM 1.5（VoxCPM.cpp 转换，Apache-2.0），见 licenses/VoxCPM-LICENSE.txt、VoxCPM.cpp-LICENSE.txt",
    "   - 权重来源：https://github.com/Renakoni/Voicebox/releases/tag/voxcpm15-models-v1",
    "   - 文件：official/q8-vae-f16.gguf（Q8 主干 + F16 VAE，约 984 MiB）、prompt.f32 / prompt_text.txt（默认提示编码），",
    "           basic/decoder.bin + audio.cl（44.1 kHz OpenCL 解码器），",
    "           htp/velocity.onnx + time.f32 / dt.f32（Hexagon HTP 加速流匹配图）。",
    "   - 运行时（runtime/voxcpm/，VoiceBag voxcpm15-runtime-v8）：libvoicebox_voxcpm15.so、int8mm 内核、",
    "     assets/steps/4..30.f32（按采样步数预计算的步长表）、provider-probe.onnx（GPU/HTP 探测）。",
    "2. VoxCPM 运行库与 QNN HTP（runtime/voxcpm/、runtime/voxcpm/qnn/）",
    "   - 来源：https://github.com/Renakoni/VoiceBag/releases/tag/voxcpm15-runtime-v8",
    "            https://github.com/Renakoni/Voicebox/releases/tag/voxcpm15-runtime-v4（仅含 Hexagon v75 运行库）",
    "   - ggml（MIT）：licenses/GGML-LICENSE.txt；OpenCL 头文件（Apache-2.0）：licenses/Khronos-OpenCL-LICENSE.txt",
    "   - ONNX Runtime（MIT）：licenses/ONNXRuntime-LICENSE.txt / ONNXRuntime-NOTICE.txt",
    "   - Qualcomm QNN（专有许可）：licenses/Qualcomm-LICENSE.pdf / Qualcomm-NOTICE.txt",
    "   - Android 绑定与 VoiceBox 补丁（AGPL-3.0-only）：licenses/VoiceBox-LICENSE.txt",
    "   - 说明：QNN 运行库仅包含 Hexagon v75（骁龙 8 Gen 3 等）；其他芯片探针失败后自动回退 OpenCL / CPU。",
    "     本包依 AGPL-3.0-only 分发，对应源码见 sources/voxcpm15-runtime-v8-sources.zip 与仓库地址。",
    "3. Qwen3-TTS-0.6B Base（Q4_K_M Talker + 12Hz Codec，models/qwen3/）",
    "   - 上游：Qwen3-TTS（Alibaba Qwen，Apache-2.0），见 licenses/Qwen3-TTS-LICENSE.txt",
    "   - 权重来源：https://github.com/Renakoni/VoiceBag/releases/tag/qwen3-models-v1",
    "   - 文件：models/qwen3/qwen-talker-0.6b-base-Q4_K_M.gguf",
    "           models/qwen3/qwen-tokenizer-12hz-F32.gguf（部署名保持不变以兼容 App 路径）"
))
if (-not $AllowLegacyModels) {
    $noticeLines.Add("   - 本地优化：Codec 为选择性 F16 GGUF（162 个卷积/Transformer/投影权重转 F16，236 个敏感张量保留 F32），")
    $noticeLines.Add("     体积由约 617 MiB 降至约 342 MiB；骁龙设备已验证加载、编解码与流式解码，Vulkan/HTP 加速正常。")
} else {
    $noticeLines.Add("   - 说明：Codec 使用 F32。")
}
$noticeLines.AddRange([string[]]@(
    "4. qwen3-android 运行时（qwen3-runtime-v9，基于 v7 源码及本地补丁）",
    "   - 来源：https://github.com/Renakoni/VoiceBag/releases/tag/qwen3-runtime-v7",
    "   - 本地优化：参考音频 ICL 编码缓存（含命中悬垂修复）、Talker KV Cache 4096→2048、ICL 状态快照复用",
    "   - 对应源码：sources/qwen3-runtime-v7-sources.zip + 仓库 tools/qwen_runtime/ 本地补丁",
    "   - qwentts（MIT）：licenses/qwentts-LICENSE.txt；ggml（MIT）：licenses/ggml-LICENSE.txt",
    "   - Android 绑定与 VoiceBox 补丁（AGPL-3.0-only）：licenses/VoiceBox-LICENSE.txt",
    "   - 骁龙方案包含 runtime/accelerated（Vulkan + Hexagon HTP 加速库、int8mm 内核）。",
    "5. 示例音色与声明",
    "   - 示例音色由系统中文语音合成生成，仅用于首次体验，可删除后导入自己的音色。",
    "   - 第三方组件清单：仓库 THIRD_PARTY_NOTICES.md；Qualcomm 专有许可与 NOTICE 见 licenses/。",
    "",
    "本离线包仅包含模型推理所需文件，不含任何用户音频或个人信息。",
    "龙猫TTS · 略懂的大龙猫"
))
Write-Utf8NoBom (Join-Path $stage "NOTICE.txt") (($noticeLines -join "`n") + "`n")

# ---------- 生成 manifest.json ----------
$stagePrefix = (Resolve-Path -LiteralPath $stage).Path.TrimEnd('\', '/') + [System.IO.Path]::DirectorySeparatorChar
$entries = Get-ChildItem -LiteralPath $stage -Recurse -File |
    ForEach-Object { $_.FullName.Substring($stagePrefix.Length).Replace('\', '/') } |
    Sort-Object -CaseSensitive
$fileList = [System.Collections.Generic.List[object]]::new()
$total = 0L
$maxUnpacked = 6144L * 1024 * 1024
$maxZip = 6144L * 1024 * 1024
foreach ($rel in $entries) {
    $full = Join-Path $stage ($rel.Replace('/', '\'))
    $len = (Get-Item -LiteralPath $full).Length
    $total += $len
    if ($total -gt $maxUnpacked) { throw "离线包解压后超过上限" }
    $fileList.Add([ordered]@{ path = $rel; size = $len; sha256 = (Get-Sha256Hex $full) })
}
if ($entries.Count -gt 4000) { throw "离线包文件数超过 4000 上限" }

# 注意：不要把单元素/多元素数组写进 `if` 表达式再赋给 ordered 哈希，PowerShell 会把它解包成字符串，
# 导致 manifest.json 出现 "engines":"voxcpm"，App 端 optJSONArray 读到 null 报「缺少 engines」。
$manifestEngines = [System.Collections.Generic.List[string]]::new()
$manifestEngines.Add("voxcpm")
$manifestEngines.Add("qwen3")

$manifest = [ordered]@{
    format            = 1
    packId            = "longmao-tts-offline"
    packType          = "full"
    plan              = $id
    version           = $PackVersion
    versionName       = $PackVersionName
    minAppVersionCode = $MinAppVersionCode
    displayName       = "龙猫TTS 离线包 · 骁龙方案"
    description       = "适配骁龙平台的统一离线包（VoxCPM 1.5 + Qwen3-TTS-0.6B，默认主引擎 VoxCPM 1.5）：VoxCPM 1.5（主干/解码器/流匹配图按设备能力自动选择 Hexagon HTP / OpenCL GPU / CPU，44.1 kHz 输出）+ Qwen3-TTS-0.6B（Talker 走 CPU，编解码支持 Vulkan / Hexagon HTP 自动回退）。"
    createdAt         = $createdAt
    engines           = $manifestEngines
    defaultThreads    = 4
    files             = $fileList
}
$manifestJson = ($manifest | ConvertTo-Json -Depth 6 -Compress)
$manifestPath = Join-Path $stage "manifest.json"
Write-Utf8NoBom $manifestPath $manifestJson

# ---------- 打包 zip ----------
$zipName = if ($ZipName) { $ZipName } else { "longmao-tts-$id-pack-v$PackVersion.zip" }
$zipPath = Join-Path $OutDir $zipName
if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
Write-Host "[$id] 压缩 $zipName（$($fileList.Count) 个文件，解压后 $([math]::Round($total / 1GB, 2)) GB）…"

$zip = [System.IO.Compression.ZipFile]::Open($zipPath, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    $all = @("manifest.json") + $entries
    foreach ($rel in $all) {
        $full = Join-Path $stage ($rel.Replace('/', '\'))
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $full, $rel, [System.IO.Compression.CompressionLevel]::Optimal)
    }
} finally {
    $zip.Dispose()
}

$zipLen = (Get-Item -LiteralPath $zipPath).Length
if ($zipLen -gt $maxZip) { throw "离线包压缩后超过上限" }
$zipSha = Get-Sha256Hex $zipPath

$sumsPath = Join-Path $OutDir "SHA256SUMS.txt"
$existing = [System.Collections.Generic.List[string]]::new()
if (Test-Path -LiteralPath $sumsPath) {
    foreach ($l in (Get-Content -LiteralPath $sumsPath -Encoding UTF8)) {
        if ($l -match "^\s*[0-9a-f]{64}\s{2}(.+)$" -and $Matches[1] -ne $zipName) { $existing.Add($l) }
    }
}
$existing.Add("$zipSha  $zipName")
$sorted = $existing | Sort-Object { ($_ -split "\s{2}", 2)[1] }
Write-Utf8NoBom $sumsPath (($sorted -join "`n") + "`n")
Write-Host "[$id] 完成：$zipPath（$([math]::Round($zipLen / 1MB, 1)) MB）"
Write-Host "[$id] SHA-256：$zipSha"
Write-Host "校验清单：$(Join-Path $OutDir 'SHA256SUMS.txt')"

if (-not $KeepStage) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
}