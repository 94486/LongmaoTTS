#requires -Version 7.0
<#
.SYNOPSIS
  下载并校验 Qwen3-TTS-0.6B 高质量档所需的运行时与权重，落盘到 .cache\qwen3。

.DESCRIPTION
  - qwen3-backend-v7-arm64-v8a.zip → 解压到 .cache\qwen3\qwen3-runtime-v7
  - qwen-talker-0.6b-base-Q4_K_M.gguf（约 600 MB）
  - qwen-tokenizer-12hz-F32.gguf（约 617 MB）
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
$models = @(
    @{ name = "qwen-talker-0.6b-base-Q4_K_M.gguf"; sha = "4b468ec7b1f62b90ef4ca316c0aa57deadfd54b2cf9651703ea753cedaf04226"; url = "https://github.com/Renakoni/VoiceBag/releases/download/qwen3-models-v1/qwen-talker-0.6b-base-Q4_K_M.gguf" },
    @{ name = "qwen-tokenizer-12hz-F32.gguf"; sha = "b16b95557c7c7340a121757bd6855b9609e1cf4ad3fad0778b89393293ae5f3d"; url = "https://github.com/Renakoni/VoiceBag/releases/download/qwen3-models-v1/qwen-tokenizer-12hz-F32.gguf" }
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
    & curl.exe -L --fail --retry 5 --retry-delay 3 -C - -o $OutFile $Url
    if ($LASTEXITCODE -ne 0) { throw "下载失败（curl exit $LASTEXITCODE）：$Url" }
    $got = Get-Sha256Hex $OutFile
    if ($got -ne $Sha) { throw "SHA-256 不符：$OutFile`n  期望 $Sha`n  实际 $got" }
}

$zipPath = Join-Path $CacheDir $runtimeZip
Fetch-File $runtimeUrl $zipPath $runtimeSha
if (-not (Test-Path -LiteralPath (Join-Path $runtimeExtracted "libqwen3_checkpoint.so") -PathType Leaf)) {
    if (Test-Path -LiteralPath $runtimeExtracted) { Remove-Item -LiteralPath $runtimeExtracted -Recurse -Force }
    Expand-Archive -LiteralPath $zipPath -DestinationPath $runtimeExtracted -Force
    Write-Host "已解压运行时：$runtimeExtracted"
} else {
    Write-Host "运行时已解压：$runtimeExtracted"
}

if (-not $SkipWeights) {
    foreach ($m in $models) {
        Fetch-File $m.url (Join-Path $CacheDir $m.name) $m.sha
    }
}

Write-Host "Qwen3 运行时与权重已就绪：$CacheDir"