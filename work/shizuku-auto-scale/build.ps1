param(
 [string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',
 [string]$AndroidSdkDirectory='<REPO_ROOT>\work\tools\android-sdk'
)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$commonJar=Join-Path (Split-Path $root -Parent) 'shizuku-diagnostics\toolbox-diagnostics.jar'
if(!(Test-Path -LiteralPath $commonJar)){throw 'Build the shared toolbox diagnostics runtime first using shizuku-diagnostics/build.ps1.'}
$out=Join-Path $root 'build\classes'
$rootFull=[IO.Path]::GetFullPath($root).TrimEnd('\')
$outFull=[IO.Path]::GetFullPath($out)
if(!$outFull.StartsWith($rootFull+'\',[StringComparison]::OrdinalIgnoreCase) -or $outFull -ne (Join-Path $rootFull 'build\classes')){throw 'Refusing to clean unexpected build directory'}
foreach($dir in @((Join-Path $rootFull 'build'),$outFull)){
 if((Test-Path -LiteralPath $dir) -and ((Get-Item -LiteralPath $dir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Refusing to clean linked build directory'}
}
if(Test-Path -LiteralPath $outFull){Remove-Item -LiteralPath $outFull -Recurse -Force}
New-Item -ItemType Directory -Force $out | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$inventory=Get-Content -LiteralPath (Join-Path $root 'dependencies.json') -Raw | ConvertFrom-Json
foreach($dependency in $inventory.artifacts){
 if($dependency.file -notmatch '^deps/[a-zA-Z0-9.\-]+$'){throw 'Unsafe dependency inventory path'}
 $dependencyPath=Join-Path $root $dependency.file
 if((Get-FileHash -LiteralPath $dependencyPath -Algorithm SHA256).Hash -ne $dependency.sha256){throw "Dependency hash mismatch: $($dependency.file)"}
}
$classpath=@((Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'))
$classpath+=$commonJar
$classpath+=Join-Path $root 'deps\annotation-1.3.0.jar'
foreach($name in @('api','provider','aidl','shared')){
 $aar=Join-Path $root "deps\$name-13.1.5.aar"
 if(!(Test-Path -LiteralPath $aar)){throw "Missing official dependency: $aar"}
 $dir=Join-Path $root "build\$name-13.1.5"
 if(Test-Path -LiteralPath $dir){Remove-Item -LiteralPath $dir -Recurse -Force}
 New-Item -ItemType Directory -Force $dir | Out-Null
 [IO.Compression.ZipFile]::ExtractToDirectory($aar,$dir)
 $classpath+=Join-Path $dir 'classes.jar'
}
$sources=@(Get-ChildItem (Join-Path $root 'src') -Filter *.java -Recurse | ForEach-Object FullName)
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -classpath ($classpath -join ';') -d $out $sources
if($LASTEXITCODE -ne 0){throw 'AutoScale Java compilation failed'}
$jar=Join-Path $root 'autoscale-bridge.jar'
& "$JavaDirectory\bin\jar.exe" --create --date=2026-11-16T00:00:00Z --file $jar -C $out .
if($LASTEXITCODE -ne 0){throw 'AutoScale jar packaging failed'}
Get-Item -LiteralPath $jar | Select-Object FullName,Length
Write-Output ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant())
