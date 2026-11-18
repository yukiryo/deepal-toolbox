param(
 [string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',
 [string]$AndroidSdkDirectory='<REPO_ROOT>\work\tools\android-sdk'
)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$out=Join-Path $root 'build\classes'
$rootFull=[IO.Path]::GetFullPath($root).TrimEnd('\')
$outFull=[IO.Path]::GetFullPath($out)
if(!$outFull.StartsWith($rootFull+'\',[StringComparison]::OrdinalIgnoreCase) -or $outFull -ne (Join-Path $rootFull 'build\classes')){
 throw 'Refusing to clean unexpected HUD lyric build directory'
}
foreach($dir in @((Join-Path $rootFull 'build'),$outFull)){
 if((Test-Path -LiteralPath $dir) -and ((Get-Item -LiteralPath $dir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){
  throw 'Refusing to clean linked HUD lyric build directory'
 }
}
if(Test-Path -LiteralPath $outFull){Remove-Item -LiteralPath $outFull -Recurse -Force}
New-Item -ItemType Directory -Force $out | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$hiddenAar=Join-Path (Split-Path $root -Parent) 'shizuku-apk-install\deps\hiddenapibypass-6.1.aar'
if(!(Test-Path -LiteralPath $hiddenAar)){throw "Missing public hidden-API compatibility dependency: $hiddenAar"}
$hiddenDir=Join-Path $root 'build\hiddenapibypass-6.1'
if(Test-Path -LiteralPath $hiddenDir){Remove-Item -LiteralPath $hiddenDir -Recurse -Force}
New-Item -ItemType Directory -Force $hiddenDir | Out-Null
[IO.Compression.ZipFile]::ExtractToDirectory($hiddenAar,$hiddenDir)
$androidJar=Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'
if(!(Test-Path -LiteralPath $androidJar)){throw "Missing Android API 36: $androidJar"}
$classpath=@($androidJar,(Join-Path $hiddenDir 'classes.jar'))
$sources=@(Get-ChildItem (Join-Path $root 'src') -Filter *.java -Recurse | ForEach-Object FullName)
if($sources.Count -lt 8){throw 'HUD lyric source inventory is incomplete'}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -classpath ($classpath -join ';') -d $out $sources
if($LASTEXITCODE -ne 0){throw 'HUD lyric Java compilation failed'}
$jar=Join-Path $root 'hud-lyrics-bridge.jar'
& "$JavaDirectory\bin\jar.exe" --create --date=2026-11-18T00:00:00Z --file $jar -C $out .
if($LASTEXITCODE -ne 0){throw 'HUD lyric jar packaging failed'}
$entries=@(& "$JavaDirectory\bin\jar.exe" tf $jar)
if($LASTEXITCODE -ne 0 -or ($entries | Where-Object {$_ -match '^(android/|androidx/|org/lsposed/)'})){
 throw 'Compile-only stubs or separately supplied dependencies leaked into the HUD lyric bridge JAR'
}
Get-Item -LiteralPath $jar | Select-Object FullName,Length
Write-Output ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant())
