[CmdletBinding()]
param(
    [ValidateSet('Android', 'Tests', 'Clean')]
    [string]$Target = 'Android',
    [ValidateSet('debug', 'release')]
    [string]$Configuration = 'debug'
)
$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
$cacheRoot = Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
$javaSdk = Join-Path $cacheRoot 'tools\jdk-21'
$androidSdk = Join-Path $cacheRoot 'tools\android-sdk'
$gradle = Join-Path $cacheRoot 'tools\gradle-8.9\bin\gradle.bat'
$gradleHome = Join-Path $cacheRoot 'gradle-user-home'
foreach ($required in @($javaSdk, $androidSdk, $gradle)) {
    if (-not (Test-Path -LiteralPath $required)) { throw ("构建工具缺失：" + $required + "。请先阅读 docs\维护说明.md。") }
}
$env:JAVA_HOME = $javaSdk
$env:ANDROID_HOME = $androidSdk
$env:ANDROID_SDK_ROOT = $androidSdk
$env:GRADLE_USER_HOME = $gradleHome
$env:PATH = (($env:PATH -split ';') | ForEach-Object { $_.Trim().Trim('"') } | Where-Object { $_ }) -join ';'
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
