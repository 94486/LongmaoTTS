#requires -Version 7.0
<#
.SYNOPSIS
  下载并校验随离线包分发的原生运行时对应源代码包。

.DESCRIPTION
  从 VoiceBag 固定标签下载：
    - voxcpm15-runtime-v8-sources.zip
    - qwen3-runtime-v7-sources.zip
  输出到 .cache\compliance，供 tools\build_pack.ps1 打入离线包 sources\。

.EXAMPLE
  pwsh tools\fetch_compliance_sources.ps1
#>
param(
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $OutDir) { $OutDir = Join-Path $root ".cache\compliance" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$pinned = @(
    @{
        Name = "voxcpm15-runtime-v8-sources.zip"
        Url  = "https://github.com/Renakoni/VoiceBag/releases/download/voxcpm15-runtime-v8/voxcpm15-runtime-v8-sources.zip"
        Sha  = "1cdb5eb45f9b4ed991970a0a9dfa0a1aeadb4f1fb605af5b3c78b579135a8ffc"
    },
    @{
        Name = "qwen3-runtime-v7-sources.zip"
        Url  = "https://github.com/Renakoni/VoiceBag/releases/download/qwen3-runtime-v7/qwen3-runtime-v7-sources.zip"
        Sha  = "d991f09b983090d8d794fd4a28f8fbede61edd309af2276e3b09782b3560a287"
    }
)

function Get-Sha256Hex([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

foreach ($item in $pinned) {
    $path = Join-Path $OutDir $item.Name
    $ok = (Test-Path -LiteralPath $path -PathType Leaf) -and ((Get-Sha256Hex $path) -eq $item.Sha)
    if (-not $ok) {
        Write-Host "下载 $($item.Name)…"
        Invoke-WebRequest -Uri $item.Url -OutFile $path -UseBasicParsing -TimeoutSec 180
        if ((Get-Sha256Hex $path) -ne $item.Sha) {
            Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
            throw "SHA-256 不符：$($item.Name)"
        }
    }
    Write-Host "$($item.Name) ok：$(Get-Sha256Hex $path)"
}