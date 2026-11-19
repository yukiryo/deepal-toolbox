[CmdletBinding()]
param([string]$ApkPath)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$cacheRoot = Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
$aapt2 = Join-Path $cacheRoot 'tools\android-sdk\build-tools\36.0.0\aapt2.exe'
$apksigner = Join-Path $cacheRoot 'tools\android-sdk\build-tools\36.0.0\apksigner.bat'
if (-not (Test-Path -LiteralPath $aapt2)) { throw "缺少 aapt2：$aapt2" }
if (-not (Test-Path -LiteralPath $ApkPath)) { throw "找不到 APK：$ApkPath" }
$badging = & $aapt2 dump badging $ApkPath 2>&1
if ($LASTEXITCODE -ne 0) { throw "aapt2 读取 APK 失败：$badging" }
$text = $badging -join "`n"
$gradleText = Get-Content -Raw -Encoding UTF8 (Join-Path $projectRoot 'android\app\build.gradle.kts')
$expectedCode = [regex]::Match($gradleText, 'versionCode\s*=\s*(\d+)').Groups[1].Value
$expectedName = [regex]::Match($gradleText, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
if (-not $expectedCode -or -not $expectedName) { throw '无法从 android\app\build.gradle.kts 读取预期版本' }
$checks = [ordered]@{
    '包名' = $text -match "package: name='dev\.deepal\.toolbox'"
    "versionCode $expectedCode" = $text -match "versionCode='$expectedCode'"
    "versionName $expectedName" = $text -match "versionName='$([regex]::Escape($expectedName))'"
    'minSdk 26' = $text -match "sdkVersion:'26'"
    'targetSdk 36' = $text -match "targetSdkVersion:'36'"
    '主图标' = $text -match "application:.*icon='res/[^']+\.xml'"
    '不含 Mono 运行库' = -not ($text -match 'libmonosgen|libmonodroid')
}
foreach ($item in $checks.GetEnumerator()) {
    if (-not $item.Value) { throw "APK 静态核对失败：$($item.Key)" }
    "通过：$($item.Key)"
}
if (Test-Path -LiteralPath $apksigner) {
    $verify = & $apksigner verify --verbose --print-certs $ApkPath 2>&1
    if ($LASTEXITCODE -eq 0) {
        $verify | Select-String -Pattern 'Verified using|Signer #1 certificate DN|SHA-256 digest' | ForEach-Object { $_.Line }
    } else {
        "提示：调试版签名核对未通过或未签名；正式发布需使用 release 构建。"
    }
}
(Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash
