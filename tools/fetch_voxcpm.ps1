#requires -Version 7.0
<#
.SYNOPSIS
  下载并校验 VoxCPM 1.5 端侧运行时、QNN HTP 运行库与 official/basic/htp 三组权重，落盘到 .cache\voxcpm。

.DESCRIPTION
  上游发布（Renakoni/VoiceBag 与 Renakoni/Voicebox）：
    - voxcpm15-backend-v8-arm64-v8a.zip        → 运行时（libvoicebox_voxcpm15.so、int8mm、assets/steps、provider-probe.onnx）
    - voxcpm15-htp-runtime-v4-arm64-v8a.zip    → QNN HTP（Hexagon v75）运行库
    - voxcpm15-official-v1.zip                 → models\official（q8-vae-f16.gguf、prompt.f32、prompt_text.txt）
    - voxcpm15-basic-v1.zip                    → models\basic（decoder.bin、audio.cl）
    - voxcpm15-htp-v1.zip                      → models\htp（velocity.onnx、time.f32、dt.f32）
  整理后的目录布局（tools\build_pack.ps1 直接读取）：
    .cache\voxcpm\models\{official,basic,htp}
    .cache\voxcpm\runtime\{*.so, int8mm\*, assets\steps\*.f32, provider-probe.onnx, qnn\*}
    .cache\voxcpm\licenses\
  支持断点续传（curl -C -）；已存在且 SHA-256 一致的压缩包会跳过下载。

.EXAMPLE
  pwsh tools\fetch_voxcpm.ps1
#>
param(
    [string]$CacheDir = "",
    [switch]$SkipDownload
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $CacheDir) { $CacheDir = Join-Path $root ".cache\voxcpm" }
New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

$zips = @(
    @{
        name = "voxcpm15-backend-v8-arm64-v8a.zip"
        sha  = "ff6f4a556e2bedb2e785334da78e76a3019cdf5d6821810ec7a33b018c2797c9"
        url  = "https://github.com/Renakoni/VoiceBag/releases/download/voxcpm15-runtime-v8/voxcpm15-backend-v8-arm64-v8a.zip"
    },
    @{
        name = "voxcpm15-htp-runtime-v4-arm64-v8a.zip"
        sha  = "d9327b77460b2005bb23d3bfcd34e4e16a47bcdd95daa5df76f9c18e44807a1e"
        url  = "https://github.com/Renakoni/Voicebox/releases/download/voxcpm15-runtime-v4/voxcpm15-htp-runtime-v4-arm64-v8a.zip"
    },
    @{
        name = "voxcpm15-official-v1.zip"
        sha  = "482848487f72e0259267d091a3a49cb19197863971545b78628ffc413a09cc7c"
        url  = "https://github.com/Renakoni/Voicebox/releases/download/voxcpm15-models-v1/voxcpm15-official-v1.zip"
    },
    @{
        name = "voxcpm15-basic-v1.zip"
        sha  = "0d4c16014d3f6f8d74bc6b24a8de202c0b088cfc24e5a54bb715384e471b16bd"
        url  = "https://github.com/Renakoni/Voicebox/releases/download/voxcpm15-models-v1/voxcpm15-basic-v1.zip"
    },
    @{
        name = "voxcpm15-htp-v1.zip"
        sha  = "f5ddc320b0c083c884ec17fe9b5cc13f0c1b361f049842e67a7153b2ac32fa49"
        url  = "https://github.com/Renakoni/Voicebox/releases/download/voxcpm15-models-v1/voxcpm15-htp-v1.zip"
    }
)

function Get-Sha256Hex([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Fetch-File([string]$Url, [string]$OutFile, [string]$Sha) {
    if ((Test-Path -LiteralPath $OutFile -PathType Leaf) -and ((Get-Sha256Hex $OutFile) -eq $Sha)) {
        Write-Host "已存在且校验通过，跳过：$(Split-Path -Leaf $OutFile)"
        return
    }
    if (-not (Get-Command curl.exe -ErrorAction SilentlyContinue)) { throw "需要 curl.exe（Windows 10 1803+ 自带）" }
    Write-Host "下载：$Url"
    & curl.exe -L --fail --retry 3 --retry-delay 3 --connect-timeout 20 -C - -o $OutFile $Url
    if ($LASTEXITCODE -ne 0) { throw "下载失败（curl exit $LASTEXITCODE）：$Url" }
    $got = Get-Sha256Hex $OutFile
    if ($got -ne $Sha) {
        throw "SHA-256 不符：$OutFile`n  期望 $Sha`n  实际 $got"
    }
}

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Expand-ZipTo([string]$Zip, [string]$Dest) {
    New-Item -ItemType Directory -Force -Path $Dest | Out-Null
    [System.IO.Compression.ZipFile]::ExtractToDirectory($Zip, $Dest, $true)
}

# ---------- 下载 ----------
foreach ($z in $zips) {
    $p = Join-Path $CacheDir $z.name
    if ($SkipDownload) {
        if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "缺少压缩包：$p" }
        if ((Get-Sha256Hex $p) -ne $z.sha) { throw "SHA-256 不符：$p" }
    } else {
        Fetch-File -Url $z.url -OutFile $p -Sha $z.sha
    }
}

# ---------- 解压整理 ----------
$modelsDir = Join-Path $CacheDir "models"
$runtimeDir = Join-Path $CacheDir "runtime"
$licensesDir = Join-Path $CacheDir "licenses"
$tmpDir = Join-Path $CacheDir "_extract_tmp"
if (Test-Path -LiteralPath $tmpDir) { Remove-Item -LiteralPath $tmpDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
try {
    # 权重：三个压缩包内均为扁平结构，直接作为各自子目录
    Expand-ZipTo (Join-Path $CacheDir "voxcpm15-official-v1.zip") (Join-Path $tmpDir "official")
    Expand-ZipTo (Join-Path $CacheDir "voxcpm15-basic-v1.zip") (Join-Path $tmpDir "basic")
    Expand-ZipTo (Join-Path $CacheDir "voxcpm15-htp-v1.zip") (Join-Path $tmpDir "htp")
    # 运行时：后端与 QNN 运行库解压到同一目录
    Expand-ZipTo (Join-Path $CacheDir "voxcpm15-backend-v8-arm64-v8a.zip") (Join-Path $tmpDir "runtime")
    Expand-ZipTo (Join-Path $CacheDir "voxcpm15-htp-runtime-v4-arm64-v8a.zip") (Join-Path $tmpDir "runtime")

    foreach ($d in @("models", "runtime", "licenses")) {
        $p = Join-Path $CacheDir $d
        if (Test-Path -LiteralPath $p) { Remove-Item -LiteralPath $p -Recurse -Force }
    }
    New-Item -ItemType Directory -Force -Path $modelsDir, $runtimeDir, $licensesDir | Out-Null

    # 权重文件（许可文本单独归档到 licenses）
    foreach ($group in @("official", "basic", "htp")) {
        $src = Join-Path $tmpDir $group
        $dst = Join-Path $modelsDir $group
        New-Item -ItemType Directory -Force -Path $dst | Out-Null
        Get-ChildItem -LiteralPath $src -File | ForEach-Object {
            if ($_.Name -match "LICENSE|NOTICE") {
                Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $licensesDir $_.Name) -Force
            } else {
                Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $dst $_.Name) -Force
            }
        }
    }

    # 运行时：只保留 App 需要的库、步长表与 QNN 运行库；tasks.jar / bridge.json / assets/models.json 为 VoiceBag 下载脚本用，不打包
    $rtTmp = Join-Path $tmpDir "runtime"
    foreach ($n in @("libvox_cpu_features.so", "libvoicebox_voxcpm15.so", "provider-probe.onnx")) {
        $p = Join-Path $rtTmp $n
        if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "运行时缺少 $n" }
        Copy-Item -LiteralPath $p -Destination $runtimeDir
    }
    Copy-Item -LiteralPath (Join-Path $rtTmp "int8mm") -Destination (Join-Path $runtimeDir "int8mm") -Recurse -Force
    Copy-Item -LiteralPath (Join-Path $rtTmp "assets\steps") -Destination (Join-Path $runtimeDir "assets\steps") -Recurse -Force
    $qnnOut = Join-Path $runtimeDir "qnn"
    New-Item -ItemType Directory -Force -Path $qnnOut | Out-Null
    foreach ($n in @("libonnxruntime-qnn.so", "libQnnHtp.so", "libQnnHtpPrepare.so", "libQnnSystem.so", "libQnnHtpV75Stub.so", "libQnnHtpV75Skel.so")) {
        $p = Join-Path $rtTmp $n
        if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "运行时缺少 $n" }
        Copy-Item -LiteralPath $p -Destination $qnnOut
    }
    if (Test-Path -LiteralPath (Join-Path $rtTmp "licenses")) {
        Get-ChildItem -LiteralPath (Join-Path $rtTmp "licenses") -File | ForEach-Object {
            Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $licensesDir $_.Name) -Force
        }
    }
} finally {
    Remove-Item -LiteralPath $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
}

# ---------- 结果自检 ----------
$expect = @(
    "models\official\q8-vae-f16.gguf", "models\official\prompt.f32", "models\official\prompt_text.txt",
    "models\basic\decoder.bin", "models\basic\audio.cl",
    "models\htp\velocity.onnx", "models\htp\time.f32", "models\htp\dt.f32",
    "runtime\libvox_cpu_features.so", "runtime\libvoicebox_voxcpm15.so",
    "runtime\int8mm\libvoicebox_voxcpm15.so", "runtime\provider-probe.onnx",
    "runtime\assets\steps\4.f32", "runtime\assets\steps\30.f32",
    "runtime\qnn\libonnxruntime-qnn.so", "runtime\qnn\libQnnHtp.so",
    "runtime\qnn\libQnnHtpPrepare.so", "runtime\qnn\libQnnSystem.so",
    "runtime\qnn\libQnnHtpV75Stub.so", "runtime\qnn\libQnnHtpV75Skel.so",
    "licenses\VoxCPM-LICENSE.txt"
)
foreach ($rel in $expect) {
    if (-not (Test-Path -LiteralPath (Join-Path $CacheDir $rel) -PathType Leaf)) { throw "整理后缺少：$rel" }
}
Write-Host "VoxCPM 1.5 运行时与权重已就绪：$CacheDir"