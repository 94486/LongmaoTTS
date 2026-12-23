#requires -Version 7.0
<#
.SYNOPSIS
  从 VoiceBag 的 qwen3-runtime-v7 预编译包生成龙猫TTS 的 qwen3-runtime-v8（ICL 缓存 + Talker KV 2048）。

.DESCRIPTION
  步骤：
  1. 复制 .cache\qwen3\qwen3-runtime-v7 到 qwen3-runtime-v8（保留 v7 原样作为来源）；
  2. 精确替换三个 libqwen3_jni.so 中 Talker KV 初始化常量 4096 → 2048（校验修改前后的 SHA-256）；
  3. 用 qwen3_jni_cached.cpp 重编 libqwen3_checkpoint.so（ICL codes 缓存 + KV 上下文安全收紧）。

  前置条件：
  - 已运行 tools\fetch_qwen.ps1（得到 qwen3-runtime-v7）；
  - .cache\qwen3\qwen3-sources\qwen3-android 含原生源码与头文件；
  - Android NDK 28.2.13676358（ANDROID_HOME / ANDROID_SDK_ROOT 或 local.properties 指向 SDK）。
#>
param(
    [string]$CacheDir = "",
    [string]$SourceDir = "",
    [string]$SdkDir = ""
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$root = Split-Path -Path (Split-Path -Path $PSScriptRoot -Parent) -Parent
if (-not $CacheDir) { $CacheDir = Join-Path $root ".cache\qwen3" }
if (-not $SourceDir) { $SourceDir = Join-Path $CacheDir "qwen3-sources\qwen3-android" }
if (-not $SdkDir) {
    if ($env:ANDROID_HOME) { $SdkDir = $env:ANDROID_HOME }
    elseif ($env:ANDROID_SDK_ROOT) { $SdkDir = $env:ANDROID_SDK_ROOT }
    else {
        $localProps = Join-Path $root "local.properties"
        if (Test-Path -LiteralPath $localProps -PathType Leaf) {
            $m = [regex]::Match((Get-Content -LiteralPath $localProps -Raw), "sdk\.dir\s*=\s*(.+)")
            if ($m.Success) { $SdkDir = $m.Groups[1].Value.Trim().Replace("\\", "\") }
        }
    }
}
if (-not $SdkDir) { throw "未找到 Android SDK；请设置 ANDROID_HOME 或传入 -SdkDir" }
$SdkDir = [System.IO.Path]::GetFullPath($SdkDir)

$v7 = Join-Path $CacheDir "qwen3-runtime-v7"
$v8 = Join-Path $CacheDir "qwen3-runtime-v8"
if (-not (Test-Path -LiteralPath (Join-Path $v7 "libqwen3_checkpoint.so") -PathType Leaf)) {
    throw "缺少 stock 运行时：$v7（请先运行 tools\fetch_qwen.ps1）"
}
$nativeDir = Join-Path $SourceDir "native"
$qwenttsSrc = Join-Path $SourceDir "third_party\qwentts\src"
$ggmlInc = Join-Path $SourceDir "third_party\qwentts\ggml\include"
$cpuLinkLib = Join-Path $v7 "cpu\libqwen3_jni.so"
foreach ($p in @(
    (Join-Path $nativeDir "qwen3_jni.cpp"),
    (Join-Path $qwenttsSrc "qwen.h"),
    (Join-Path $ggmlInc "ggml.h"),
    $cpuLinkLib,
    (Join-Path $PSScriptRoot "qwen3_jni_cached.cpp"),
    (Join-Path $PSScriptRoot "checkpoint_rows.cpp")
)) {
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { throw "缺少构建文件：$p" }
}

function Get-Sha256Hex([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

if (Test-Path -LiteralPath $v8) { Remove-Item -LiteralPath $v8 -Recurse -Force }
Copy-Item -LiteralPath $v7 -Destination $v8 -Recurse

# ---- 1) 二进制补丁：Talker KV 4096 -> 2048 ----
# arm64 `mov w4, #0x1000` (0x52820004) -> `mov w4, #0x800` (0x52810004)
$patches = @(
    @{ rel = "cpu\libqwen3_jni.so"; offset = 0xb1fb4; before = "a23113e8373974da0ff13eb4a88a3df940c614e7bf966344c2d5a3b080b61e6c"; after = "b5bec40abc73715a0d4488d1463abe4efcdfc4fd9efd170075c2fec19faccdf1" },
    @{ rel = "accelerated\libqwen3_jni.so"; offset = 0x1382dc8; before = "ceaeb769ebd9462c682bf1e91abf54bd44cdeafc5a0c351e72e64b83cdd1b5e5"; after = "6b702807c441947baac1e87462a042d7b2e691598945e4a909988dc49affa233" },
    @{ rel = "accelerated\int8mm\libqwen3_jni.so"; offset = 0x13838d8; before = "78af1e89216bb8ba2b67d9de2543622b17f5ce6ca64c45b99d437047acf9c378"; after = "088319634e4546ca016fc281656ca19c5cb8b77d2ae1e096711d307519b1b345" }
)
foreach ($p in $patches) {
    $file = Join-Path $v8 $p.rel
    $sha = Get-Sha256Hex $file
    if ($sha -ne $p.before) { throw "源运行时哈希不符（需要 stock v7）：$($p.rel) 实际 $sha" }
    $bytes = [System.IO.File]::ReadAllBytes($file)
    $old = [byte[]](0x04, 0x00, 0x82, 0x52)
    $new = [byte[]](0x04, 0x00, 0x81, 0x52)
    for ($i = 0; $i -lt 4; $i++) {
        if ($bytes[$p.offset + $i] -ne $old[$i]) { throw "补丁位置字节不符：$($p.rel) @ $($p.offset)" }
    }
    [Array]::Copy($new, 0, $bytes, $p.offset, 4)
    [System.IO.File]::WriteAllBytes($file, $bytes)
    $after = Get-Sha256Hex $file
    if ($after -ne $p.after) { throw "补丁后哈希不符：$($p.rel) 实际 $after" }
    Write-Host "已补丁 $($p.rel)：KV 4096 -> 2048"
}

# ---- 2) 重编 libqwen3_checkpoint.so ----
$ndk = Join-Path $SdkDir "ndk\28.2.13676358"
$clang = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\clang++.exe"
if (-not (Test-Path -LiteralPath $clang -PathType Leaf)) { throw "缺少 NDK 编译器：$clang" }
$exports = Join-Path $env:TEMP "longmao_qwen_exports.map"
Set-Content -LiteralPath $exports -Encoding ascii -Value '{ global: Java_com_qwen3_android_Engine_synthesizeConfigured; Java_dev_renakoni_voicebox_model_qwen3_checkpoint_QwenCheckpointConverter_convertRows; local: *; };'
$out = Join-Path $v8 "libqwen3_checkpoint.so"
$argsList = @(
    "--target=aarch64-linux-android30", "-std=c++17", "-shared", "-fPIC", "-O2",
    "-ffunction-sections", "-fdata-sections", "-static-libstdc++",
    "-Wl,--gc-sections", "-Wl,--no-undefined", "-Wl,-z,max-page-size=16384",
    "-Wl,--version-script=$exports",
    "-I", $nativeDir, "-I", $qwenttsSrc, "-I", $ggmlInc,
    (Join-Path $PSScriptRoot "qwen3_jni_cached.cpp"),
    (Join-Path $PSScriptRoot "checkpoint_rows.cpp"),
    $cpuLinkLib, "-llog", "-o", $out
)
& $clang @argsList
if ($LASTEXITCODE -ne 0) { throw "编译 libqwen3_checkpoint.so 失败（exit $LASTEXITCODE）" }
Remove-Item -LiteralPath $exports -Force -ErrorAction SilentlyContinue

$checkpointSha = Get-Sha256Hex $out
Write-Host "已生成 qwen3-runtime-v8：$v8"
Write-Host "libqwen3_checkpoint.so sha256=$checkpointSha"
Write-Host "（参考哈希：d7b35a6b8388c4059fcfb0be97c4c599a5efa3eb17c3e39e9b3de87cfb6c67cb）"