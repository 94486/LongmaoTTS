#requires -Version 7.0
<#
.SYNOPSIS
  龙猫TTS 一键发布脚本：跑单测 → 编译双方案 APK → 打包两个统一离线包 → 独立校验 → 汇总 SHA256SUMS.txt。

.DESCRIPTION
  版本号从 app\build.gradle 的 appVersionName / appVersionCode 读取。
  产物输出到 dist\：
    longmao-tts-<flavor>-<version>-debug.apk                                         ×2
    longmao-tts-snapdragon-pack-v3.zip                                               （骁龙统一包：ZipVoice + Qwen3）
    longmao-tts-dimensity-pack-v4.zip                                                （天玑专用包：仅 ZipVoice）
    SHA256SUMS.txt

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
    $tasks += ":app:testSnapdragonDebugUnitTest", ":app:testDimensityDebugUnitTest"
}
$tasks += ":app:assembleSnapdragonDebug", ":app:assembleDimensityDebug"

Write-Host "== Gradle：$($tasks -join ' ')"
& (Join-Path $root "gradlew.bat") --no-daemon @tasks --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle 构建失败（exit $LASTEXITCODE）" }

if (-not $SkipPacks) {
    Write-Host "== 打包离线包（骁龙统一包 双引擎 / 天玑专用包 仅 ZipVoice）"
    & pwsh -NoProfile -File (Join-Path $root "tools\build_pack.ps1")
    if ($LASTEXITCODE -ne 0) { throw "build_pack.ps1 失败" }
    Write-Host "== 独立校验统一离线包"
    & pwsh -NoProfile -File (Join-Path $root "tools\verify_pack.ps1")
    if ($LASTEXITCODE -ne 0) { throw "verify_pack.ps1 失败" }
}

New-Item -ItemType Directory -Force -Path $dist | Out-Null
# 清理旧版本 APK 与不在白名单内的旧离线包
Get-ChildItem -LiteralPath $dist -Filter "longmao-tts-*-debug.apk" | Remove-Item -Force
$keepPacks = @("longmao-tts-snapdragon-pack-v3.zip", "longmao-tts-dimensity-pack-v4.zip")
Get-ChildItem -LiteralPath $dist -Filter "longmao-tts-*.zip" | Where-Object { $_.Name -notin $keepPacks } | Remove-Item -Force

$apks = @(
    @{ flavor = "snapdragon"; src = "app\build\outputs\apk\snapdragon\debug\app-snapdragon-debug.apk" },
    @{ flavor = "dimensity"; src = "app\build\outputs\apk\dimensity\debug\app-dimensity-debug.apk" }
)
foreach ($a in $apks) {
    $src = Join-Path $root $a.src
    if (-not (Test-Path -LiteralPath $src -PathType Leaf)) { throw "缺少 APK：$src" }
    $dst = Join-Path $dist "longmao-tts-$($a.flavor)-$version-debug.apk"
    Copy-Item -LiteralPath $src -Destination $dst -Force
    Write-Host "APK：$(Split-Path -Leaf $dst)  $([math]::Round((Get-Item -LiteralPath $dst).Length / 1MB, 2)) MB"
}

# 汇总 SHA256SUMS.txt：两个 APK + dist 下所有离线包 zip
$files = [System.Collections.Generic.List[string]]::new()
$files.Add("longmao-tts-snapdragon-$version-debug.apk")
$files.Add("longmao-tts-dimensity-$version-debug.apk")
Get-ChildItem -LiteralPath $dist -Filter "longmao-tts-*.zip" | ForEach-Object { $files.Add($_.Name) }
$lines = foreach ($f in ($files | Sort-Object)) {
    $h = (Get-FileHash -LiteralPath (Join-Path $dist $f) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$h  $f"
}
$sumsPath = Join-Path $dist "SHA256SUMS.txt"
[System.IO.File]::WriteAllText($sumsPath, (($lines -join "`n") + "`n"), [System.Text.UTF8Encoding]::new($false))
Write-Host "== SHA256SUMS.txt"
$lines | ForEach-Object { Write-Host $_ }
Write-Host "完成。"