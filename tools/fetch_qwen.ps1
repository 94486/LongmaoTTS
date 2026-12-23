#requires -Version 7.0
<#
.SYNOPSIS
  下载并校验 Qwen3-TTS-0.6B 高质量档所需的运行时与权重，落盘到 .cache\qwen3。

.DESCRIPTION
  - qwen3-backend-v7-arm64-v8a.zip → 解压到 .cache\qwen3\qwen3-runtime-v7（VoiceBag 原始运行时）
  - .cache\qwen3\qwen3-runtime-v9：经 ICL 缓存 + Talker KV 2048 + CPU 6 线程上限优化的运行时
    （由 tools\qwen_runtime\prepare_runtime_v9.ps1 从 v7 生成，需要本机 NDK 与 qwen3 源码）
  - qwen-talker-0.6b-base-Q4_K_M.gguf（约 600 MB）
  - qwen-tokenizer-12hz-F32.gguf（约 617 MB；Q4_K_M Codec 在骁龙 Adreno Vulkan 上会触发 shader link 崩溃，已回退 F32）
  支持断点续传（curl -C -）；已存在且 SHA-256 一致的文件会跳过。

.EXAMPLE
  pwsh tools\fetch_qwen.ps1
#>
param(
    [string]$CacheDir = "",
    [switch]$SkipWeights
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $CacheDir) { $CacheDir = Join-Path $root ".cache\qwen3" }
New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

$runtimeZip = "qwen3-backend-v7-arm64-v8a.zip"
$runtimeSha = "1a9f11706f1cebf6aa590b2f1cf43b5bb9a898a8d03e2b4f2910d715272e7466"
$runtimeUrl = "https://github.com/Renakoni/VoiceBag/releases/download/qwen3-runtime-v7/$runtimeZip"
$runtimeExtracted = Join-Path $CacheDir "qwen3-runtime-v7"
$runtimeV9 = Join-Path $CacheDir "qwen3-runtime-v9"
$models = @(
    @{
        name = "qwen-talker-0.6b-base-Q4_K_M.gguf"
        sha  = "4b468ec7b1f62b90ef4ca316c0aa57deadfd54b2cf9651703ea753cedaf04226"
        urls = @("https://github.com/Renakoni/VoiceBag/releases/download/qwen3-models-v1/qwen-talker-0.6b-base-Q4_K_M.gguf")
    },
    @{
        name = "qwen-tokenizer-12hz-F32.gguf"
        sha  = "b16b95557c7c7340a121757bd6855b9609e1cf4ad3fad0778b89393293ae5f3d"
        urls = @("https://github.com/Renakoni/VoiceBag/releases/download/qwen3-models-v1/qwen-tokenizer-12hz-F32.gguf")
    }
)

function Get-Sha256Hex([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Fetch-File([string[]]$Urls, [string]$OutFile, [string]$Sha) {
    if ((Test-Path -LiteralPath $OutFile -PathType Leaf) -and ((Get-Sha256Hex $OutFile) -eq $Sha)) {
        Write-Host "已存在且校验通过，跳过：$(Split-Path -Leaf $OutFile)"
        return
    }
    if (-not (Get-Command curl.exe -ErrorAction SilentlyContinue)) { throw "需要 curl.exe（Windows 10 1803+ 自带）" }
    $lastError = ""
    foreach ($url in $Urls) {
        Write-Host "下载：$url"
        & curl.exe -L --fail --retry 3 --retry-delay 3 --connect-timeout 20 -C - -o $OutFile $url
        if ($LASTEXITCODE -eq 0) {
            $got = Get-Sha256Hex $OutFile
            if ($got -eq $Sha) { return }
            $lastError = "SHA-256 不符：$OutFile`n  期望 $Sha`n  实际 $got"
        } else {
            $lastError = "下载失败（curl exit $LASTEXITCODE）：$url"
        }
        Write-Warning $lastError
        if (Test-Path -LiteralPath $OutFile -PathType Leaf) {
            $len = (Get-Item -LiteralPath $OutFile).Length
            if ($len -eq 0) { Remove-Item -LiteralPath $OutFile -Force }
        }
    }
    throw $lastError
}

$zipPath = Join-Path $CacheDir $runtimeZip
Fetch-File -Urls @($runtimeUrl) -OutFile $zipPath -Sha $runtimeSha
if (-not (Test-Path -LiteralPath (Join-Path $runtimeExtracted "libqwen3_checkpoint.so") -PathType Leaf)) {
    if (Test-Path -LiteralPath $runtimeExtracted) { Remove-Item -LiteralPath $runtimeExtracted -Recurse -Force }
    Expand-Archive -LiteralPath $zipPath -DestinationPath $runtimeExtracted -Force
    Write-Host "已解压运行时：$runtimeExtracted"
} else {
    Write-Host "运行时已解压：$runtimeExtracted"
}

if (-not (Test-Path -LiteralPath (Join-Path $runtimeV9 "libqwen3_checkpoint.so") -PathType Leaf)) {
    $prep = Join-Path $root "tools\qwen_runtime\prepare_runtime_v9.ps1"
    Write-Host "生成优化运行时 qwen3-runtime-v9：$prep"
    & pwsh -NoProfile -File $prep -CacheDir $CacheDir
    if ($LASTEXITCODE -ne 0) { throw "生成 qwen3-runtime-v9 失败（需要 NDK 28.2.13676358 与 .cache\qwen3\qwen3-sources\qwen3-android 源码）" }
} else {
    Write-Host "优化运行时已存在：$runtimeV9"
}

if (-not $SkipWeights) {
    foreach ($m in $models) {
        Fetch-File -Urls $m.urls -OutFile (Join-Path $CacheDir $m.name) -Sha $m.sha
    }
}

Write-Host "Qwen3 运行时与权重已就绪：$CacheDir"