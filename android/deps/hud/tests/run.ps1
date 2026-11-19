param(
    [string]$JavaDirectory = '<BUILD_CACHE>\tools\jdk-21',
    [string]$GradleUserHome = '<BUILD_CACHE>\gradle-user-home',
    [string]$AndroidSdkDirectory = '<BUILD_CACHE>\tools\android-sdk'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$build = Join-Path $root 'build'
$out = Join-Path $build 'host-tests'
$hidden = Join-Path $build 'host-tests-hidden'
$rootFull = [IO.Path]::GetFullPath($root).TrimEnd('\')
foreach ($target in @($build, $out, $hidden)) {
    $targetFull = [IO.Path]::GetFullPath($target)
    if (-not $targetFull.StartsWith($rootFull + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Unsafe HUD lyric test output path'
    }
}
$outFull = [IO.Path]::GetFullPath($out)
if (Test-Path -LiteralPath $outFull) {
    Remove-Item -LiteralPath $outFull -Recurse -Force
}
New-Item -ItemType Directory -Force $outFull | Out-Null
if (Test-Path -LiteralPath $hidden) {
    Remove-Item -LiteralPath $hidden -Recurse -Force
}
New-Item -ItemType Directory -Force $hidden | Out-Null
$jsonJar = Get-ChildItem -LiteralPath $GradleUserHome -Recurse -Filter 'json-20240303.jar' `
    -File -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
if (-not $jsonJar) {
    throw 'Missing host test dependency org.json:json:20240303'
}
$androidJar = Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'
if (-not (Test-Path -LiteralPath $androidJar)) {
    throw "Missing Android API 36: $androidJar"
}
$hiddenAar = Join-Path (Split-Path $root -Parent) 'hiddenapibypass\hiddenapibypass-6.1.aar'
if (-not (Test-Path -LiteralPath $hiddenAar)) {
    throw "Missing HiddenApiBypass dependency: $hiddenAar"
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::ExtractToDirectory($hiddenAar, $hidden)
$hiddenClasses = Join-Path $hidden 'classes.jar'
if (-not (Test-Path -LiteralPath $hiddenClasses)) {
    throw 'HiddenApiBypass classes were not extracted'
}
$sources = @(
    Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter '*.java' -Recurse |
        ForEach-Object FullName
)
$sources += Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.java' -Recurse |
    ForEach-Object FullName
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 `
    -classpath "$jsonJar;$androidJar;$hiddenClasses" -d $outFull $sources
if ($LASTEXITCODE -ne 0) {
    throw 'HUD lyric host tests failed to compile'
}
foreach ($test in @(
    'dev.deepal.toolbox.hud.LyricCatalogTests',
    'dev.deepal.toolbox.hud.LrcAndTrackTests',
    'dev.deepal.toolbox.hud.HudDisplaySettingsTests'
)) {
    & "$JavaDirectory\bin\java.exe" -classpath "$outFull;$jsonJar" $test
    if ($LASTEXITCODE -ne 0) {
        throw "HUD host test failed: $test"
    }
}
