param(
    [string]$JavaDirectory = (Join-Path $PSScriptRoot '..\tools\jdk-21'),
    [string]$EvidenceName = 'settings-tests.log'
)
$ErrorActionPreference = 'Stop'
$classes = Join-Path $PSScriptRoot 'build\settings-tests'
$evidence = Join-Path $PSScriptRoot '..\dpi-scale-verification'
New-Item -ItemType Directory -Path $classes, $evidence -Force | Out-Null
$sources = @((Join-Path $PSScriptRoot 'tests\DpiSettingsTest.java'))
$settings = Join-Path $PSScriptRoot 'src\dev\deepal\apk\dpi\v1\DpiSettings.java'
if (Test-Path -LiteralPath $settings) { $sources += $settings }
& (Join-Path $JavaDirectory 'bin\javac.exe') -encoding UTF-8 -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'Settings test compilation failed.' }
& (Join-Path $JavaDirectory 'bin\java.exe') -cp $classes dev.deepal.apk.dpi.v1.DpiSettingsTest |
    Tee-Object -FilePath (Join-Path $evidence $EvidenceName)
if ($LASTEXITCODE -ne 0) { throw 'Settings behavior tests failed.' }
