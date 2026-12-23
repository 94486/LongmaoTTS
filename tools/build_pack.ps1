#requires -Version 7.0
<#
.SYNOPSIS
  构建龙猫TTS 离线包：骁龙方案为统一包（ZipVoice + Qwen3-TTS-0.6B），天玑方案为 ZipVoice 专用包（天玑版 App 不启用 Qwen3）。

.DESCRIPTION
  输入：.cache\zipvoice\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia、.cache\demo_voice、
        .cache\qwen3\qwen3-runtime-v7、.cache\qwen3\qwen-talker-0.6b-base-Q4_K_M.gguf、.cache\qwen3\qwen-tokenizer-12hz-F32.gguf
  输出：dist\longmao-tts-snapdragon-pack-v3.zip（packType=full）与
        dist\longmao-tts-dimensity-pack-v4.zip（packType=zipvoice，仅 ZipVoice）

.EXAMPLE
  pwsh tools\build_pack.ps1
#>
param(
    [string]$ModelDir = "",
    [string]$DemoDir = "",
    [string]$QwenRuntimeDir = "",
    [string]$QwenModelDir = "",
    [string]$CacheDir = "",
    [string]$OutDir = "",
    [int]$PackVersion = 3,
    [string]$PackVersionName = "2.0.1",
    [int]$MinAppVersionCode = 6,
    [int]$DimensityPackVersion = 4,
    [string]$DimensityPackVersionName = "2.1.0",
    [int]$DimensityMinAppVersionCode = 11,
    [ValidateSet("all", "snapdragon", "dimensity")]
    [string]$Target = "all",
    [switch]$KeepStage
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $CacheDir) { $CacheDir = Join-Path $root ".cache" }
if (-not $ModelDir) { $ModelDir = Join-Path $CacheDir "zipvoice\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia" }
if (-not $DemoDir) { $DemoDir = Join-Path $CacheDir "demo_voice" }
if (-not $QwenRuntimeDir) { $QwenRuntimeDir = Join-Path $CacheDir "qwen3\qwen3-runtime-v7" }
if (-not $QwenModelDir) { $QwenModelDir = Join-Path $CacheDir "qwen3" }
if (-not $OutDir) { $OutDir = Join-Path $root "dist" }
$stageRoot = Join-Path $CacheDir "pack_stage"

$qwenFiles = [ordered]@{
    "qwen-talker-0.6b-base-Q4_K_M.gguf" = "4b468ec7b1f62b90ef4ca316c0aa57deadfd54b2cf9651703ea753cedaf04226"
    "qwen-tokenizer-12hz-F32.gguf"      = "b16b95557c7c7340a121757bd6855b9609e1cf4ad3fad0778b89393293ae5f3d"
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
    [System.IO.File]::WriteAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
}

function Get-Sha256Hex([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

# ---------- 输入校验 ----------
$modelFiles = @("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt", "lexicon.txt")
foreach ($f in $modelFiles) {
    $p = Join-Path $ModelDir $f
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "ZipVoice 模型目录缺少文件：$p" }
}
# ZipVoice 的声码器 Vocos 24kHz 不在模型压缩包里，需要单独从 sherpa-onnx vocoder-models 下载
$vocoder = Join-Path (Split-Path $ModelDir -Parent) "vocos_24khz.onnx"
if (-not (Test-Path -LiteralPath $vocoder -PathType Leaf)) {
    throw "缺少 ZipVoice 声码器：$vocoder（下载 https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos_24khz.onnx 放到该路径）"
}
$espeakDir = Join-Path $ModelDir "espeak-ng-data"
foreach ($f in @("phontab", "phonindex", "phondata")) {
    $p = Join-Path $espeakDir $f
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "espeak-ng-data 缺少文件：$p" }
}
$hasDemo = (Test-Path -LiteralPath (Join-Path $DemoDir "ref.wav") -PathType Leaf) -and
           (Test-Path -LiteralPath (Join-Path $DemoDir "voice.json") -PathType Leaf)
if (-not $hasDemo) { Write-Warning "未找到示例音色（$DemoDir），离线包将不包含示例音色。" }

$plans = @(
    [ordered]@{
        id             = "snapdragon"
        displayName    = "龙猫TTS 离线包 · 骁龙方案"
        defaultThreads = 4
        accel          = $true
        qwen           = $true
        packType       = "full"
        packVersion    = $PackVersion
        packVersionName = $PackVersionName
        minAppCode     = $MinAppVersionCode
        description    = "适配骁龙平台的统一离线包：极速档 ZipVoice-Distill（ONNX CPU）+ 高质量档 Qwen3-TTS-0.6B（Talker CPU，编解码支持 Vulkan / Hexagon HTP 自动回退）。"
    },
    [ordered]@{
        id             = "dimensity"
        displayName    = "龙猫TTS 离线包 · 天玑方案"
        defaultThreads = 6
        accel          = $false
        qwen           = $false
        packType       = "zipvoice"
        packVersion    = $DimensityPackVersion
        packVersionName = $DimensityPackVersionName
        minAppCode     = $DimensityMinAppVersionCode
        description    = "适配天玑平台的 ZipVoice 专用离线包：极速档 ZipVoice-Distill（ONNX CPU，默认 6 线程，含 Vocos 声码器）；天玑版不启用 Qwen3。"
    }
)
if ($Target -ne "all") {
    $plans = @($plans | Where-Object { $_.id -eq $Target })
    if ($plans.Count -eq 0) { throw "未知方案：$Target" }
}
$needQwen = @($plans | Where-Object { $_.qwen }).Count -gt 0

foreach ($name in $qwenFiles.Keys) {
    if (-not $needQwen) { break }
    $p = Join-Path $QwenModelDir $name
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "缺少 Qwen3 权重：$p（先运行 tools\fetch_qwen.ps1）" }
    $h = Get-Sha256Hex $p
    if ($h -ne $qwenFiles[$name]) { throw "Qwen3 权重 SHA-256 不符：$p" }
}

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
$licenseFiles = @(
    "licenses/ggml-LICENSE.txt",
    "licenses/Qwen3-TTS-LICENSE.txt",
    "licenses/qwentts-LICENSE.txt",
    "licenses/VoiceBox-LICENSE.txt"
)
if ($needQwen) {
    foreach ($rel in ($runtimeCommon + $runtimeAccel + $licenseFiles)) {
        $p = Join-Path $QwenRuntimeDir ($rel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "Qwen3 运行时目录缺少文件：$p" }
    }
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
if (Test-Path -LiteralPath $stageRoot) { Remove-Item -LiteralPath $stageRoot -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$createdAt = [DateTimeOffset]::Now.ToString("yyyy-MM-ddTHH:mm:sszzz")

foreach ($plan in $plans) {
    $id = $plan.id
    $stage = Join-Path $stageRoot $id

    # ---- ZipVoice ----
    $zipOut = Join-Path $stage "models\zipvoice"
    New-Item -ItemType Directory -Force -Path $zipOut | Out-Null
    Write-Host "[$id] 复制 ZipVoice 模型…"
    foreach ($f in $modelFiles) {
        Copy-Item -LiteralPath (Join-Path $ModelDir $f) -Destination (Join-Path $zipOut $f)
    }
    Copy-Item -LiteralPath $espeakDir -Destination (Join-Path $zipOut "espeak-ng-data") -Recurse
    Copy-Item -LiteralPath $vocoder -Destination (Join-Path $zipOut "vocos_24khz.onnx")

    # ---- Qwen3（仅骁龙统一包）----
    if ($plan.qwen) {
        $qwenOut = Join-Path $stage "models\qwen3"
        New-Item -ItemType Directory -Force -Path $qwenOut | Out-Null
        Write-Host "[$id] 复制 Qwen3 权重…"
        foreach ($name in $qwenFiles.Keys) {
            Copy-Item -LiteralPath (Join-Path $QwenModelDir $name) -Destination (Join-Path $qwenOut $name)
        }
        $runList = @($runtimeCommon)
        if ($plan.accel) { $runList += $runtimeAccel }
        Write-Host "[$id] 复制 Qwen3 运行时（$($runList.Count) 个文件）…"
        foreach ($rel in ($runList + $licenseFiles)) {
            $dstRel = if ($runList -contains $rel) { "runtime/$rel" } else { $rel }
            $dst = Join-Path $stage ($dstRel.Replace('/', '\'))
            New-Item -ItemType Directory -Force -Path (Split-Path -Path $dst -Parent) | Out-Null
            Copy-Item -LiteralPath (Join-Path $QwenRuntimeDir ($rel.Replace('/', '\'))) -Destination $dst
        }
    } else {
        Write-Host "[$id] 天玑专用包：跳过 Qwen3 权重与运行时"
    }

    # ---- 示例音色 ----
    if ($hasDemo) {
        $demoOut = Join-Path $stage "voices\demo"
        New-Item -ItemType Directory -Force -Path $demoOut | Out-Null
        Copy-Item -LiteralPath (Join-Path $DemoDir "ref.wav") -Destination (Join-Path $demoOut "ref.wav")
        Copy-Item -LiteralPath (Join-Path $DemoDir "voice.json") -Destination (Join-Path $demoOut "voice.json")
    }
    # ---- 组件来源/许可说明（按方案生成） ----
    $noticeLines = @(
        "龙猫TTS 离线包 · 组件来源与许可说明",
        "==========================================",
        "1. 极速档 · ZipVoice-Distill（sherpa-onnx-zipvoice-distill-int8-zh-en-emilia）",
        "   - 来源：https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models",
        "   - 项目：ZipVoice / sherpa-onnx（Apache-2.0）",
        "   - 说明：蒸馏版中英双语声音克隆 TTS 模型（int8 量化），训练数据来自 Emilia 语料。",
        "2. espeak-ng-data",
        "   - 来源：espeak-ng（GPL-3.0），随 sherpa-onnx 模型分发，仅作为文本前端字典数据使用。",
        "2b. ZipVoice 声码器 vocos_24khz.onnx（models/zipvoice/vocos_24khz.onnx）",
        "   - 来源：https://github.com/k2-fsa/sherpa-onnx/releases/tag/vocoder-models",
        "   - 项目：Vocos（MIT）；将 ZipVoice 输出的 24 kHz 声学特征还原为波形。"
    )
    if ($plan.qwen) {
        $noticeLines += @(
            "3. 高质量档 · Qwen3-TTS-0.6B Base（Q4_K_M Talker + F32 12Hz Codec）",
            "   - 上游：Qwen3-TTS（Alibaba Qwen，Apache-2.0），见 licenses/Qwen3-TTS-LICENSE.txt",
            "   - 权重来源：https://github.com/Renakoni/VoiceBag/releases/tag/qwen3-models-v1",
            "   - 文件：models/qwen3/qwen-talker-0.6b-base-Q4_K_M.gguf",
            "           models/qwen3/qwen-tokenizer-12hz-F32.gguf",
            "4. qwen3-android 运行时（qwen3-runtime-v7）",
            "   - 来源：https://github.com/Renakoni/VoiceBag/releases/tag/qwen3-runtime-v7",
            "   - qwentts（MIT）：licenses/qwentts-LICENSE.txt；ggml（MIT）：licenses/ggml-LICENSE.txt",
            "   - Android 绑定与 VoiceBox 补丁（AGPL-3.0）：licenses/VoiceBox-LICENSE.txt",
            "   - 说明：VoiceBox 为 AGPL-3.0 项目，本离线包按其发布页提供的预编译运行时分发；如对外分发请遵守 AGPL-3.0 义务，或自行从源码重建原生库替换。",
            "   - 骁龙方案包含 runtime/accelerated（Vulkan + Hexagon HTP 加速库、int8mm 内核）。"
        )
    } else {
        $noticeLines += @(
            "3. 天玑专用包说明",
            "   - 天玑方案只包含 ZipVoice 极速档，不含 Qwen3 权重与运行时。",
            "   - ZipVoice 声码器 Vocos 24 kHz 与 espeak-ng 仅作为上述模型配套数据使用。"
        )
    }
    $noticeLines += @(
        "附. 示例音色",
        "   - 由系统中文语音合成生成的中性示例音频，仅用于首次体验，可删除后导入自己的音色。",
        "",
        "本离线包仅包含模型推理所需文件，不含任何用户音频或个人信息。",
        "龙猫TTS · 略懂的大龙猫"
    )
    Write-Utf8NoBom (Join-Path $stage "NOTICE.txt") (($noticeLines -join "`n") + "`n")

    # ---------- 生成 manifest.json ----------
    $stagePrefix = (Resolve-Path -LiteralPath $stage).Path.TrimEnd('\', '/') + [System.IO.Path]::DirectorySeparatorChar
    $entries = Get-ChildItem -LiteralPath $stage -Recurse -File |
        ForEach-Object { $_.FullName.Substring($stagePrefix.Length).Replace('\', '/') } |
        Sort-Object -CaseSensitive
    $fileList = [System.Collections.Generic.List[object]]::new()
    $total = 0L
    $maxUnpacked = if ($plan.qwen) { 2048L * 1024 * 1024 } else { 1536L * 1024 * 1024 }
    $maxZip = if ($plan.qwen) { 2048L * 1024 * 1024 } else { 1200L * 1024 * 1024 }
    foreach ($rel in $entries) {
        $full = Join-Path $stage ($rel.Replace('/', '\'))
        $len = (Get-Item -LiteralPath $full).Length
        $total += $len
        if ($total -gt $maxUnpacked) { throw "离线包解压后超过上限" }
        $fileList.Add([ordered]@{ path = $rel; size = $len; sha256 = (Get-Sha256Hex $full) })
    }
    if ($entries.Count -gt 4000) { throw "离线包文件数超过 4000 上限" }

    # 注意：不要把单元素数组写进 `if` 表达式再赋给 ordered 哈希，PowerShell 会把它解包成字符串，
    # 导致 manifest.json 出现 "engines":"zipvoice"，App 端 optJSONArray 读到 null 报「缺少 engines」。
    $manifestEngines = [System.Collections.Generic.List[string]]::new()
    $manifestEngines.Add("zipvoice")
    if ($plan.qwen) { $manifestEngines.Add("qwen3") }

    $manifest = [ordered]@{
        format            = 1
        packId            = "longmao-tts-offline"
        packType          = $plan.packType
        plan              = $id
        version           = $plan.packVersion
        versionName       = $plan.packVersionName
        minAppVersionCode = $plan.minAppCode
        displayName       = $plan.displayName
        description       = $plan.description
        createdAt         = $createdAt
        engines           = $manifestEngines
        defaultThreads    = $plan.defaultThreads
        files             = $fileList
    }
    $manifestJson = ($manifest | ConvertTo-Json -Depth 6 -Compress)
    $manifestPath = Join-Path $stage "manifest.json"
    Write-Utf8NoBom $manifestPath $manifestJson

    # ---------- 打包 zip ----------
    $zipName = "longmao-tts-$id-pack-v$($plan.packVersion).zip"
    $zipPath = Join-Path $OutDir $zipName
    if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
    Write-Host "[$id] 压缩 $zipName（$($fileList.Count) 个文件，解压后 $([math]::Round($total / 1MB, 1)) MB）…"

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
}

Write-Host "校验清单：$(Join-Path $OutDir 'SHA256SUMS.txt')"

if (-not $KeepStage) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue
}