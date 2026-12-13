[CmdletBinding()]
param(
    [ValidateSet('Android', 'Tests', 'Clean', 'Verify')]
    [string]$Target = 'Android',
    [ValidateSet('release')]
    [string]$Configuration = 'release',
    [ValidateSet('Outputs', 'Release')]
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
$verifyScript = Join-Path $projectRoot 'scripts\verify-emulator.ps1'
if ($Target -eq 'Verify' -and $VerifyApkSource -eq 'Outputs') {
    & $verifyScript
    exit $LASTEXITCODE
}
Push-Location -LiteralPath (Join-Path $projectRoot 'android')
try {
    $task = switch ($Target) {
        'Tests' { ':app:testReleaseUnitTest' }
        'Clean' { ':app:clean' }
        default { ':app:assembleRelease' }
    }
    & $gradle $task --console plain
    if ($LASTEXITCODE -ne 0) { throw ("$Target 操作失败，退出码 $LASTEXITCODE" + "。") }
}
finally {
    Pop-Location
}
if ($Target -in 'Android', 'Verify') {
    $apk = Join-Path $projectRoot 'android\app\build\outputs\apk\release\app-release.apk'
    & (Join-Path $projectRoot 'scripts\verify-android.ps1') -ApkPath $apk
    if ($Target -eq 'Verify') {
        & $verifyScript -ApkPath $apk
        exit $LASTEXITCODE
    }
}
