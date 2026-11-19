param(
    [string]$JavaDirectory = '<BUILD_CACHE>\tools\jdk-21',
    [string]$AndroidSdkDirectory = '<BUILD_CACHE>\tools\android-sdk'
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jar = Join-Path $root 'hud-lyrics-bridge.jar'
$build = Join-Path $root 'build'
$classes = Join-Path $build 'classes'
$hidden = Join-Path $build 'hiddenapibypass'
$rootFull = [IO.Path]::GetFullPath($root).TrimEnd('\')
foreach ($target in @($build, $classes, $hidden)) {
    $targetFull = [IO.Path]::GetFullPath($target)
    if (-not $targetFull.StartsWith($rootFull + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw "Unsafe HUD lyric build path: $targetFull"
    }
}
$androidJar = Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'
if (-not (Test-Path -LiteralPath $androidJar)) {
    throw "Missing Android API 36: $androidJar"
}
$hiddenAar = Join-Path (Split-Path $root -Parent) 'hiddenapibypass\hiddenapibypass-6.1.aar'
if (-not (Test-Path -LiteralPath $hiddenAar)) {
    throw "Missing HiddenApiBypass dependency: $hiddenAar"
}
if (Test-Path -LiteralPath $build) {
    Remove-Item -LiteralPath $build -Recurse -Force
}
New-Item -ItemType Directory -Force $classes | Out-Null
New-Item -ItemType Directory -Force $hidden | Out-Null
$sources = @(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter '*.java' -Recurse |
    ForEach-Object FullName)
if ($sources.Count -lt 12) {
    throw 'HUD lyric source inventory is incomplete'
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::ExtractToDirectory($hiddenAar, $hidden)
$hiddenClasses = Join-Path $hidden 'classes.jar'
if (-not (Test-Path -LiteralPath $hiddenClasses)) {
    throw 'HiddenApiBypass classes were not extracted'
}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 `
    -classpath "$androidJar;$hiddenClasses" -d $classes $sources
if ($LASTEXITCODE -ne 0) {
    throw 'HUD lyric source compilation failed'
}
& "$JavaDirectory\bin\jar.exe" --create --date=2026-11-19T00:00:00Z `
    --file $jar -C $classes .
if ($LASTEXITCODE -ne 0) {
    throw 'HUD lyric JAR packaging failed'
}
$entries = @(& "$JavaDirectory\bin\jar.exe" tf $jar)
if ($LASTEXITCODE -ne 0 -or ($entries | Where-Object { $_ -match '^(android/|androidx/|org/lsposed/)' })) {
    throw 'Compile-only stubs leaked into the HUD lyric bridge JAR'
}
$hash = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant()
Set-Content -LiteralPath "$jar.sha256" -Value "$hash  hud-lyrics-bridge.jar" -Encoding ascii
Get-Item -LiteralPath $jar | Select-Object FullName, Length
Write-Output $hash
