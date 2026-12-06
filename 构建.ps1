[CmdletBinding()]
param(
    [ValidateSet('Android', 'Tests', 'Clean', 'Verify')]
    [string]$Target = 'Android',
    [ValidateSet('debug', 'release')]
    [string]$Configuration = 'debug',
    [ValidateSet('Outputs', 'Debug')]
    [string]$VerifyApkSource = 'Outputs'
)
$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
$cacheRoot = if ($env:DEEPAL_TOOLBOX_CACHE) {
    [IO.Path]::GetFullPath($env:DEEPAL_TOOLBOX_CACHE)
} else {
    Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
}
$javaSdk = Join-Path $cacheRoot 'tools\jdk-21'
$androidSdk = Join-Path $cacheRoot 'tools\android-sdk'
$gradle = Join-Path $cacheRoot 'tools\gradle-8.9\bin\gradle.bat'
$gradleHome = Join-Path $cacheRoot 'gradle-user-home'
$requiredTools = @($javaSdk, $androidSdk)
if (-not ($Target -eq 'Verify' -and $VerifyApkSource -eq 'Outputs')) { $requiredTools += $gradle }
foreach ($required in $requiredTools) {
    if (-not (Test-Path -LiteralPath $required)) { throw ("构建工具缺失：" + $required + "。请先阅读 README.md 中的构建说明。") }
}
$env:JAVA_HOME = $javaSdk
$env:ANDROID_HOME = $androidSdk
$env:ANDROID_SDK_ROOT = $androidSdk
$env:GRADLE_USER_HOME = $gradleHome
$env:PATH = (($env:PATH -split ';') | ForEach-Object { $_.Trim().Trim('"') } | Where-Object { $_ }) -join ';'
# -Target Verify：MuMu 模拟器验收，逻辑全在 scripts\verify-emulator.ps1，退出码原样透传（0 全绿 / 1 某步失败 / 2 实例起不来）。
# -VerifyApkSource Outputs（默认）直接用 outputs 的正式包，不构建；Debug 先构建 debug 包再验收（注意 debug 与正式包签名不同，会覆盖失败）。
if ($Target -eq 'Verify') {
    $verifyScript = Join-Path $projectRoot 'scripts\verify-emulator.ps1'
    if (-not (Test-Path -LiteralPath $verifyScript)) { throw ("缺少验收脚本：" + $verifyScript + "。") }
    if ($VerifyApkSource -eq 'Debug') {
        Push-Location -LiteralPath (Join-Path $projectRoot 'android')
        try {
            & $gradle ':app:assembleDebug' --console plain
            if ($LASTEXITCODE -ne 0) { throw ("Debug 构建失败，退出码 $LASTEXITCODE" + "。") }
        }
        finally {
            Pop-Location
        }
        $built = Get-ChildItem -LiteralPath (Join-Path $projectRoot 'android\app\build\outputs\apk\debug') -Filter '*.apk' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $built) { throw 'Debug 构建完成但找不到 APK 产物。' }
        $verifyApk = $built.FullName
    } else {
        $verifyApk = Join-Path $projectRoot 'outputs\深蓝L06工具箱-Android.apk'
        if (-not (Test-Path -LiteralPath $verifyApk)) {
            $legacyApk = Join-Path $projectRoot 'outputs\深蓝工具箱-Android.apk'
            if (Test-Path -LiteralPath $legacyApk) {
                throw "尚未产出新版正式成品（缺少 $verifyApk，outputs 内当前仍为旧版深蓝工具箱-Android.apk）。验收当前构建请改用 -VerifyApkSource Debug 或直接运行 scripts\verify-emulator.ps1 -ApkPath <路径>。"
            }
            throw "找不到待验收的正式安装包：$verifyApk"
        }
    }
    & $verifyScript -ApkPath $verifyApk
    exit $LASTEXITCODE
}
Push-Location -LiteralPath (Join-Path $projectRoot 'android')
try {
    switch ($Target) {
        'Android' {
            $task = if ($Configuration -eq 'release') { ':app:assembleRelease' } else { ':app:assembleDebug' }
            & $gradle $task --console plain
        }
        'Tests' {
            & $gradle :app:testDebugUnitTest --console plain
        }
        'Clean' {
            & $gradle :app:clean --console plain
        }
    }
    if ($LASTEXITCODE -ne 0) { throw ("$Target 操作失败，退出码 $LASTEXITCODE" + "。") }
}
finally {
    Pop-Location
}
