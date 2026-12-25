#requires -Version 7.0
<#
.SYNOPSIS
  独立校验龙猫TTS离线包：清单格式、文件数量、逐文件 size + SHA-256、路径规则、必需文件。
.DESCRIPTION
  模拟 App 端 PackManager 导入校验逻辑，用于在装机前确认 dist 下的离线包可用。
  默认校验骁龙统一包（pack-v8，VoxCPM 1.5 + Qwen3-TTS-0.6B，默认主引擎 Qwen3）；也可用 -PackPath 单独校验任意包。
  默认断言 VoxCPM 主干为 official q8-vae-f16.gguf（1,031,444,192 字节）、Qwen Codec 为选择性 F16
  （358,456,000 字节，部署名仍为 qwen-tokenizer-12hz-F32.gguf）。
  如需校验旧版 FP32 Codec 的包，加 -AllowLegacyModels。
.EXAMPLE
  pwsh tools\verify_pack.ps1
  pwsh tools\verify_pack.ps1 -PackPath dist\longmao-tts-snapdragon-pack-v8.zip -Plan snapdragon
#>
param(
    [string]$PackPath = "",
    [string]$Plan = "",
    [string]$DistDir = "",
    [switch]$AllowLegacyModels
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $DistDir) { $DistDir = Join-Path $root "dist" }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$voxRequired = @(
    "models/voxcpm/official/q8-vae-f16.gguf",
    "models/voxcpm/official/prompt.f32",
    "models/voxcpm/official/prompt_text.txt",
    "models/voxcpm/basic/decoder.bin",
    "models/voxcpm/basic/audio.cl",
    "models/voxcpm/htp/velocity.onnx",
    "models/voxcpm/htp/time.f32",
    "models/voxcpm/htp/dt.f32",
    "runtime/voxcpm/libvox_cpu_features.so",
    "runtime/voxcpm/libvoicebox_voxcpm15.so",
    "runtime/voxcpm/int8mm/libvoicebox_voxcpm15.so",
    "runtime/voxcpm/provider-probe.onnx",
    "runtime/voxcpm/qnn/libonnxruntime-qnn.so",
    "runtime/voxcpm/qnn/libQnnHtp.so",
    "runtime/voxcpm/qnn/libQnnHtpPrepare.so",
    "runtime/voxcpm/qnn/libQnnSystem.so",
    "runtime/voxcpm/qnn/libQnnHtpV75Stub.so",
    "runtime/voxcpm/qnn/libQnnHtpV75Skel.so"
) + @(4..30 | Where-Object { $_ -ne 10 } | ForEach-Object { "runtime/voxcpm/assets/steps/$_.f32" })
$voxLicenses = @(
    "licenses/VoxCPM-LICENSE.txt",
    "licenses/VoxCPM.cpp-LICENSE.txt",
    "licenses/VoxCPM.cpp-NOTICE.txt",
    "licenses/GGML-LICENSE.txt",
    "licenses/Khronos-OpenCL-LICENSE.txt",
    "licenses/ONNXRuntime-LICENSE.txt",
    "licenses/ONNXRuntime-NOTICE.txt",
    "licenses/Qualcomm-LICENSE.pdf",
    "licenses/Qualcomm-NOTICE.txt"
)
$qwenRequired = @(
    "models/qwen3/qwen-talker-0.6b-base-Q4_K_M.gguf",
    "models/qwen3/qwen-tokenizer-12hz-F32.gguf",
    "runtime/libqwen3_checkpoint.so",
    "runtime/libqwen3_cpu_features.so",
    "runtime/cpu/libqwen3_jni.so"
)
$accelRequired = @(
    "runtime/accelerated/libqwen3_jni.so",
    "runtime/accelerated/int8mm/libqwen3_jni.so",
    "runtime/accelerated/libggml-htp-v73.so",
    "runtime/accelerated/libggml-htp-v75.so",
    "runtime/accelerated/libggml-htp-v79.so",
    "runtime/accelerated/libggml-htp-v81.so",
    "runtime/accelerated/libggml-htp-v85.so"
)
$licenses = @(
    "licenses/Qwen3-TTS-LICENSE.txt",
    "licenses/qwentts-LICENSE.txt",
    "licenses/VoiceBox-LICENSE.txt"
)
$complianceRequired = @(
    "licenses/Longmao-MITNC-1.0.txt",
    "sources/README.txt",
    "sources/voxcpm15-runtime-v8-sources.zip",
    "sources/qwen3-runtime-v7-sources.zip"
)

$voxGgufSize = 1031444192L
$qwenCodecF16Size = 358456000L

function Test-SafePath([string]$p) {
    if ([string]::IsNullOrEmpty($p) -or $p.Length -gt 240) { return $false }
    if ($p.StartsWith("/") -or $p.Contains("\") -or $p.Contains(":")) { return $false }
    if ($p.Contains("//")) { return $false }
    foreach ($seg in $p.Split("/")) {
        if ($seg -eq "" -or $seg -eq "." -or $seg -eq "..") { return $false }
    }
    return $true
}

function Test-OnePack([string]$ZipFull, [string]$ExpectPlan, [bool]$ExpectOptimized = $false) {
    $fail = [System.Collections.Generic.List[string]]::new()
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipFull)
    try {
        $mEntry = $zip.GetEntry("manifest.json")
        if (-not $mEntry) { throw "缺少 manifest.json" }
        $sr = [System.IO.StreamReader]::new($mEntry.Open(), [System.Text.Encoding]::UTF8)
        try { $mText = $sr.ReadToEnd() } finally { $sr.Dispose() }
        $m = $mText | ConvertFrom-Json
        # PowerShell 的 @($scalar) 会把字符串也当成单元素集合，必须直接校验原始 JSON 类型，
        # 否则会漏掉 "engines":"voxcpm" 这类 App 端 optJSONArray 读不到的错误清单。
        $jsonDoc = [System.Text.Json.JsonDocument]::Parse($mText)
        try {
            $rootEl = $jsonDoc.RootElement
            $enginesEl = [System.Text.Json.JsonElement]::new()
            if (-not $rootEl.TryGetProperty("engines", [ref]$enginesEl) -or $enginesEl.ValueKind -ne [System.Text.Json.JsonValueKind]::Array) {
                $fail.Add("manifest.json 的 engines 必须是 JSON 数组（当前不是数组）")
            } else {
                $nonString = @($enginesEl.EnumerateArray() | Where-Object { $_.ValueKind -ne [System.Text.Json.JsonValueKind]::String })
                if ($nonString.Count -gt 0) { $fail.Add("manifest.json 的 engines 数组包含非字符串项") }
            }
            $filesEl = [System.Text.Json.JsonElement]::new()
            if (-not $rootEl.TryGetProperty("files", [ref]$filesEl) -or $filesEl.ValueKind -ne [System.Text.Json.JsonValueKind]::Array) {
                $fail.Add("manifest.json 的 files 必须是 JSON 数组")
            }
        } finally {
            $jsonDoc.Dispose()
        }

        if ($m.format -ne 1) { $fail.Add("format=$($m.format)") }
        if ($m.packId -ne "longmao-tts-offline") { $fail.Add("packId=$($m.packId)") }
        if ($ExpectPlan -and $m.plan -ne $ExpectPlan) { $fail.Add("plan=$($m.plan) 期望 $ExpectPlan") }
        if ($m.plan -ne "snapdragon") { $fail.Add("plan 非法（仅支持骁龙方案）：$($m.plan)") }
        if ([int]$m.version -le 0) { $fail.Add("version 非法") }

        $packType = if ($m.PSObject.Properties.Name -contains "packType" -and $m.packType) { "$($m.packType)" } else { "" }
        $engines = @($m.engines)
        $requiredNow = @()
        $maxUnpacked = 6144L * 1024 * 1024
        $maxZip = 6144L * 1024 * 1024
        if ($packType -eq "full") {
            if ("voxcpm" -notin $engines) { $fail.Add("engines 缺少 voxcpm") }
            if ("qwen3" -notin $engines) { $fail.Add("engines 缺少 qwen3") }
            if ("cosyvoice" -in $engines) { $fail.Add("engines 不应再包含已下线的 cosyvoice") }
            $requiredNow = @($voxRequired) + @($voxLicenses) + @($qwenRequired) + @($accelRequired) + @($licenses) + @($complianceRequired) + @("NOTICE.txt")
        } else {
            $fail.Add("packType 非法（当前只支持 full，且旧版 CosyVoice3 / ZipVoice 包已不再支持）：$packType")
        }
        if (@($m.files).Count -gt 4000) { $fail.Add("文件数超过 4000") }

        $manifestPaths = [System.Collections.Generic.HashSet[string]]::new()
        $total = 0L
        foreach ($f in $m.files) {
            if (-not (Test-SafePath $f.path)) { $fail.Add("非法路径：$($f.path)"); continue }
            if ($f.path -eq "manifest.json" -or $f.path -eq "receipt.json") { $fail.Add("路径冲突：$($f.path)") }
            if (-not $manifestPaths.Add($f.path)) { $fail.Add("重复路径：$($f.path)") }
            if ($f.sha256 -notmatch "^[0-9a-f]{64}$") { $fail.Add("SHA 格式错误：$($f.path)") }
            $e = $zip.GetEntry($f.path)
            if (-not $e) { $fail.Add("zip 中缺少：$($f.path)"); continue }
            $total += $e.Length
            if ($e.Length -ne [int64]$f.size) { $fail.Add("大小不符：$($f.path) zip=$($e.Length) 清单=$($f.size)"); continue }
            $s = $e.Open()
            try { $hash = [Convert]::ToHexString([System.Security.Cryptography.SHA256]::HashData($s)).ToLowerInvariant() } finally { $s.Dispose() }
            if ($hash -ne $f.sha256) { $fail.Add("SHA-256 不符：$($f.path)") }
        }
        foreach ($req in $requiredNow) {
            if (-not $manifestPaths.Contains($req)) { $fail.Add("清单缺少必需文件：$req") }
        }
        if ($packType -eq "full") {
            foreach ($bad in @(
                "bridge.json", "tasks.jar", "assets/checkpoint-layout.json", "assets/checkpoint-metadata.bin",
                "libqwen3_checkpoint.so", "libqwen3_cpu_features.so",
                "runtime/voxcpm/tasks.jar", "runtime/voxcpm/bridge.json", "runtime/voxcpm/assets/models.json",
                "runtime/voxcpm/assets/htp.json"
            )) {
                if ($manifestPaths.Contains($bad)) { $fail.Add("清单包含不应打包的文件：$bad") }
            }
            foreach ($p in @($manifestPaths)) {
                if ($p -like "models/cosyvoice/*" -or $p -like "runtime/cosyvoice/*") { $fail.Add("清单仍包含 CosyVoice 文件：$p") }
            }
            $hasAccel = @(@($m.files) | Where-Object { $_.path -like "runtime/accelerated/*" }).Count -gt 0
            if (-not $hasAccel) { $fail.Add("缺少 accelerated 运行库") }
        }
        if ($ExpectOptimized) {
            $voxEntry = @($m.files | Where-Object { $_.path -eq "models/voxcpm/official/q8-vae-f16.gguf" }) | Select-Object -First 1
            if (-not $voxEntry) {
                $fail.Add("优化包缺少 models/voxcpm/official/q8-vae-f16.gguf")
            } elseif ([int64]$voxEntry.size -ne $voxGgufSize) {
                $fail.Add("VoxCPM 主干大小不符（期望 official v1 $voxGgufSize 字节，实际 $($voxEntry.size)）")
            }
            $codecEntry = @($m.files | Where-Object { $_.path -eq "models/qwen3/qwen-tokenizer-12hz-F32.gguf" }) | Select-Object -First 1
            if (-not $codecEntry) {
                $fail.Add("优化包缺少 qwen-tokenizer-12hz-F32.gguf")
            } elseif ([int64]$codecEntry.size -ne $qwenCodecF16Size) {
                $fail.Add("优化包 qwen-tokenizer-12hz-F32.gguf 大小不符（期望 F16 $qwenCodecF16Size 字节，实际 $($codecEntry.size)）")
            }
        }
        if ($total -gt $maxUnpacked) { $fail.Add("解压体积超过上限 $([math]::Round($maxUnpacked / 1MB)) MB") }
        foreach ($e in $zip.Entries) {
            if ($e.FullName -eq "manifest.json") { continue }
            if (-not $manifestPaths.Contains($e.FullName)) { $fail.Add("zip 包含清单外文件：$($e.FullName)") }
            if ($e.FullName.Contains("\")) { $fail.Add("zip 条目使用反斜杠：$($e.FullName)") }
        }
        $zipLen = (Get-Item -LiteralPath $ZipFull).Length
        if ($zipLen -gt $maxZip) { $fail.Add("压缩包超过上限 $([math]::Round($maxZip / 1MB)) MB") }
        $sha = (Get-FileHash -LiteralPath $ZipFull -Algorithm SHA256).Hash.ToLowerInvariant()

        Write-Host "== $(Split-Path -Leaf $ZipFull)"
        Write-Host "   packType=$packType plan=$($m.plan) v$($m.version) ($($m.versionName)) threads=$($m.defaultThreads) engines=$($engines -join ',')"
        Write-Host "   displayName=$($m.displayName)"
        Write-Host "   files=$(@($m.files).Count) zipEntries=$($zip.Entries.Count) unpacked=$([math]::Round($total / 1MB, 1)) MB zipSize=$([math]::Round($zipLen / 1MB, 1)) MB"
        Write-Host "   zipSha256=$sha"
        Write-Host "   demoVoice=$([bool]($manifestPaths.Contains('voices/demo/ref.wav'))) notice=$([bool]($manifestPaths.Contains('NOTICE.txt'))) optimized=$ExpectOptimized"
    } finally {
        $zip.Dispose()
    }
    if ($fail.Count -eq 0) {
        Write-Host "   RESULT: PASS"
        return $true
    } else {
        Write-Host "   RESULT: FAIL（$($fail.Count) 项）"
        $fail | Select-Object -First 15 | ForEach-Object { Write-Host "     - $_" }
        return $false
    }
}

$ok = $true
$expectOptimized = -not $AllowLegacyModels.IsPresent
if ($PackPath) {
    if (-not (Test-Path -LiteralPath $PackPath)) { throw "文件不存在：$PackPath" }
    $ok = Test-OnePack (Resolve-Path -LiteralPath $PackPath).Path $Plan $expectOptimized
} else {
    $packs = @(
        @{ plan = "snapdragon"; name = "longmao-tts-snapdragon-pack-v8.zip" }
    )
    foreach ($p in $packs) {
        $z = Join-Path $DistDir $p.name
        if (-not (Test-Path -LiteralPath $z)) { Write-Host "缺少 $z"; $ok = $false; continue }
        if (-not (Test-OnePack $z $p.plan $expectOptimized)) { $ok = $false }
    }
}
if (-not $ok) { exit 1 }