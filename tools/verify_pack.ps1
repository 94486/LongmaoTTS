#requires -Version 7.0
<#
.SYNOPSIS
  独立校验龙猫TTS离线包：清单格式、文件数量、逐文件 size + SHA-256、路径规则、必需文件。
.DESCRIPTION
  模拟 App 端 PackManager 导入校验逻辑，用于在装机前确认 dist 下的离线包可用。
  默认校验骁龙统一包（pack-v3，含 Qwen3）与天玑专用包（pack-v4，仅 ZipVoice）；也可用 -PackPath 单独校验任意包。
.EXAMPLE
  pwsh tools\verify_pack.ps1
  pwsh tools\verify_pack.ps1 -PackPath dist\longmao-tts-snapdragon-pack-v2.zip -Plan snapdragon
#>
param(
    [string]$PackPath = "",
    [string]$Plan = "",
    [string]$DistDir = ""
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $DistDir) { $DistDir = Join-Path $root "dist" }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$zipRequired = @(
    "models/zipvoice/encoder.int8.onnx",
    "models/zipvoice/decoder.int8.onnx",
    "models/zipvoice/vocos_24khz.onnx",
    "models/zipvoice/tokens.txt",
    "models/zipvoice/lexicon.txt",
    "models/zipvoice/espeak-ng-data/phontab",
    "models/zipvoice/espeak-ng-data/phonindex",
    "models/zipvoice/espeak-ng-data/phondata"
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
    "licenses/ggml-LICENSE.txt",
    "licenses/Qwen3-TTS-LICENSE.txt",
    "licenses/qwentts-LICENSE.txt",
    "licenses/VoiceBox-LICENSE.txt"
)

function Test-SafePath([string]$p) {
    if ([string]::IsNullOrEmpty($p) -or $p.Length -gt 240) { return $false }
    if ($p.StartsWith("/") -or $p.Contains("\") -or $p.Contains(":")) { return $false }
    if ($p.Contains("//")) { return $false }
    foreach ($seg in $p.Split("/")) {
        if ($seg -eq "" -or $seg -eq "." -or $seg -eq "..") { return $false }
    }
    return $true
}

function Test-OnePack([string]$ZipFull, [string]$ExpectPlan) {
    $fail = [System.Collections.Generic.List[string]]::new()
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipFull)
    try {
        $mEntry = $zip.GetEntry("manifest.json")
        if (-not $mEntry) { throw "缺少 manifest.json" }
        $sr = [System.IO.StreamReader]::new($mEntry.Open(), [System.Text.Encoding]::UTF8)
        try { $mText = $sr.ReadToEnd() } finally { $sr.Dispose() }
        $m = $mText | ConvertFrom-Json
        # PowerShell 的 @($scalar) 会把字符串也当成单元素集合，必须直接校验原始 JSON 类型，
        # 否则会漏掉 "engines":"zipvoice" 这类 App 端 optJSONArray 读不到的错误清单。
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
        if ($m.plan -notin @("snapdragon", "dimensity")) { $fail.Add("plan 非法：$($m.plan)") }
        if ([int]$m.version -le 0) { $fail.Add("version 非法") }

        $packType = if ($m.PSObject.Properties.Name -contains "packType" -and $m.packType) { "$($m.packType)" } else { "zipvoice" }
        $engines = @($m.engines)
        $requiredNow = @()
        $maxUnpacked = 0L
        $maxZip = 0L
        if ($packType -eq "full") {
            if ("zipvoice" -notin $engines) { $fail.Add("engines 缺少 zipvoice") }
            if ("qwen3" -notin $engines) { $fail.Add("engines 缺少 qwen3") }
            if ($m.plan -eq "dimensity") { $fail.Add("天玑方案不应使用 full 统一包（Qwen3 已移除）") }
            $requiredNow = @($zipRequired) + @($qwenRequired) + @($licenses)
            if ($m.plan -eq "snapdragon") { $requiredNow += $accelRequired }
            $maxUnpacked = 2048L * 1024 * 1024
            $maxZip = 2048L * 1024 * 1024
        } elseif ($packType -eq "zipvoice") {
            if ("zipvoice" -notin $engines) { $fail.Add("engines 缺少 zipvoice") }
            if ($m.plan -eq "dimensity" -and "qwen3" -in $engines) { $fail.Add("天玑专用包不应包含 qwen3 引擎") }
            $requiredNow = @($zipRequired) + @("NOTICE.txt")
            $maxUnpacked = 1536L * 1024 * 1024
            $maxZip = 1200L * 1024 * 1024
        } elseif ($packType -eq "qwen3") {
            if ("qwen3" -notin $engines) { $fail.Add("engines 缺少 qwen3") }
            $requiredNow = @($qwenRequired) + @($licenses)
            if ($m.plan -eq "snapdragon") { $requiredNow += $accelRequired }
            $maxUnpacked = 2048L * 1024 * 1024
            $maxZip = 2048L * 1024 * 1024
        } else {
            $fail.Add("packType 非法：$packType")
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
        if ($packType -in @("full", "qwen3")) {
            if ($m.plan -eq "dimensity") { $fail.Add("天玑方案不应包含 Qwen3 运行库") }
        }
        if ($m.plan -eq "dimensity") {
            $qwenLeak = @(@($m.files) | Where-Object {
                $_.path -like "models/qwen3/*" -or $_.path -like "runtime/*" -or $_.path -like "licenses/*"
            })
            if ($qwenLeak.Count -gt 0) { $fail.Add("天玑专用包混入 Qwen3/运行时文件：$($qwenLeak[0].path)") }
        }
        if ($packType -in @("full", "qwen3")) {
            foreach ($bad in @(
                "bridge.json", "tasks.jar", "assets/checkpoint-layout.json", "assets/checkpoint-metadata.bin",
                "libqwen3_checkpoint.so", "libqwen3_cpu_features.so"
            )) {
                if ($manifestPaths.Contains($bad)) { $fail.Add("清单包含不应打包的文件：$bad") }
            }
            $needAccel = ($m.plan -eq "snapdragon")
            $hasAccel = @(@($m.files) | Where-Object { $_.path -like "runtime/accelerated/*" }).Count -gt 0
            if ($needAccel -and -not $hasAccel) { $fail.Add("骁龙方案缺少 accelerated 运行库") }
            if (-not $needAccel -and $hasAccel) { $fail.Add("天玑方案不应包含 accelerated 运行库") }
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
        Write-Host "   demoVoice=$([bool]($manifestPaths.Contains('voices/demo/ref.wav'))) notice=$([bool]($manifestPaths.Contains('NOTICE.txt')))"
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
if ($PackPath) {
    if (-not (Test-Path -LiteralPath $PackPath)) { throw "文件不存在：$PackPath" }
    $ok = Test-OnePack (Resolve-Path -LiteralPath $PackPath).Path $Plan
} else {
    $packs = @(
        @{ plan = "snapdragon"; name = "longmao-tts-snapdragon-pack-v3.zip" },
        @{ plan = "dimensity"; name = "longmao-tts-dimensity-pack-v4.zip" }
    )
    foreach ($p in $packs) {
        $z = Join-Path $DistDir $p.name
        if (-not (Test-Path -LiteralPath $z)) { Write-Host "缺少 $z"; $ok = $false; continue }
        if (-not (Test-OnePack $z $p.plan)) { $ok = $false }
    }
}
if (-not $ok) { exit 1 }