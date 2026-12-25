#requires -Version 7.0
<#
.SYNOPSIS
  龙猫TTS 一键发布脚本：跑单测 → 编译骁龙 APK → 打包骁龙统一离线包 → 独立校验 → 汇总 SHA256SUMS.txt。

.DESCRIPTION
  版本号从 app\build.gradle 的 appVersionName / appVersionCode 读取。
  产物输出到 dist\：
    longmao-tts-snapdragon-<version>-debug.apk  （A 设备服务端：离线克隆 TTS + 局域网共享服务）
    longmao-tts-client-<version>-debug.apk      （B 设备客户端：局域网朗读/阅读 + 系统 TTS）
    longmao-tts-snapdragon-pack-v8.zip  （骁龙统一包：VoxCPM 1.5 + Qwen3-TTS-0.6B，默认主引擎 VoxCPM 1.5）
    SHA256SUMS.txt
  旧版 pack-v6 / pack-v7（含已下线的 CosyVoice3）不在新 App 支持范围，仅保留历史文件不删除。

.EXAMPLE
  pwsh tools\release.ps1
  pwsh tools\release.ps1 -SkipPacks      # 只编译 APK 并更新 APK 的哈希行
  pwsh tools\release.ps1 -SkipTests -SkipPacks
#>
param(
    [switch]$SkipTests,
    [switch]$SkipPacks
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path $PSScriptRoot -Parent
Set-Location $root
$dist = Join-Path $root "dist"

$gradleText = Get-Content -LiteralPath (Join-Path $root "app\build.gradle") -Raw -Encoding UTF8
$mName = [regex]::Match($gradleText, "def\s+appVersionName\s*=\s*'([^']+)'")
$mCode = [regex]::Match($gradleText, "def\s+appVersionCode\s*=\s*(\d+)")
if (-not $mName.Success -or -not $mCode.Success) { throw "无法从 app\build.gradle 读取版本号" }
$version = $mName.Groups[1].Value
$code = $mCode.Groups[1].Value
Write-Host "== 龙猫TTS 发布 v$version (versionCode $code)"

# 环境变量：需事先设置 JAVA_HOME（JDK 21）与 ANDROID_HOME（Android SDK）
foreach ($var in @("JAVA_HOME", "ANDROID_HOME")) {
    if (-not (Get-Item "Env:$var" -ErrorAction SilentlyContinue)) {
        throw "请先设置 $var 环境变量（例如 JDK 21 / Android SDK 路径）"
    }
}

$tasks = @()
if (-not $SkipTests) {
    $tasks += ":app:testSnapdragonDebugUnitTest"
}
$tasks += ":app:assembleSnapdragonDebug"
$tasks += ":app:assembleClientDebug"

Write-Host "== Gradle：$($tasks -join ' ')"
& (Join-Path $root "gradlew.bat") --no-daemon @tasks --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle 构建失败（exit $LASTEXITCODE）" }

if (-not $SkipPacks) {
    Write-Host "== 打包骁龙统一离线包"
    & pwsh -NoProfile -File (Join-Path $root "tools\build_pack.ps1")
    if ($LASTEXITCODE -ne 0) { throw "build_pack.ps1 失败" }
    Write-Host "== 独立校验统一离线包"
    & pwsh -NoProfile -File (Join-Path $root "tools\verify_pack.ps1")
    if ($LASTEXITCODE -ne 0) { throw "verify_pack.ps1 失败" }
}

New-Item -ItemType Directory -Force -Path $dist | Out-Null
# 清理旧版本 APK 与不在白名单内的旧离线包
Get-ChildItem -LiteralPath $dist -Filter "longmao-tts-*-debug.apk" | Remove-Item -Force
$keepPacks = @(
    "longmao-tts-snapdragon-pack-v6.zip",
    "longmao-tts-snapdragon-pack-v7.zip",
    "longmao-tts-snapdragon-pack-v8.zip"
)
Get-ChildItem -LiteralPath $dist -Filter "longmao-tts-*.zip" | Where-Object { $_.Name -notin $keepPacks } | Remove-Item -Force

$src = Join-Path $root "app\build\outputs\apk\snapdragon\debug\app-snapdragon-debug.apk"
if (-not (Test-Path -LiteralPath $src -PathType Leaf)) { throw "缺少 APK：$src" }
$dst = Join-Path $dist "longmao-tts-snapdragon-$version-debug.apk"
Copy-Item -LiteralPath $src -Destination $dst -Force
Write-Host "APK：$(Split-Path -Leaf $dst)  $([math]::Round((Get-Item -LiteralPath $dst).Length / 1MB, 2)) MB"

$clientSrc = Join-Path $root "app\build\outputs\apk\client\debug\app-client-debug.apk"
if (-not (Test-Path -LiteralPath $clientSrc -PathType Leaf)) { throw "缺少客户端 APK：$clientSrc" }
$clientDst = Join-Path $dist "longmao-tts-client-$version-debug.apk"
Copy-Item -LiteralPath $clientSrc -Destination $clientDst -Force
Write-Host "APK：$(Split-Path -Leaf $clientDst)  $([math]::Round((Get-Item -LiteralPath $clientDst).Length / 1MB, 2)) MB"

# 汇总 SHA256SUMS.txt：服务端 APK + 客户端 APK + 离线包 zip
$files = [System.Collections.Generic.List[string]]::new()
$files.Add("longmao-tts-snapdragon-$version-debug.apk")
$files.Add("longmao-tts-client-$version-debug.apk")
$files.Add("longmao-tts-snapdragon-pack-v8.zip")
$lines = foreach ($f in ($files | Sort-Object)) {
    $h = (Get-FileHash -LiteralPath (Join-Path $dist $f) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$h  $f"
}
$sumsPath = Join-Path $dist "SHA256SUMS.txt"
[System.IO.File]::WriteAllText($sumsPath, (($lines -join "`n") + "`n"), [System.Text.UTF8Encoding]::new($false))
Write-Host "== SHA256SUMS.txt"
$lines | ForEach-Object { Write-Host $_ }
Write-Host "完成。"