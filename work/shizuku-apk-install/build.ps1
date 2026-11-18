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
if(!$outFull.StartsWith($rootFull+'\',[StringComparison]::OrdinalIgnoreCase) -or $outFull -ne (Join-Path $rootFull 'build\classes')){throw 'Refusing to clean unexpected installer build directory'}
foreach($dir in @((Join-Path $rootFull 'build'),$outFull)){
 if((Test-Path -LiteralPath $dir) -and ((Get-Item -LiteralPath $dir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Refusing to clean linked installer build directory'}
}
if(Test-Path -LiteralPath $outFull){Remove-Item -LiteralPath $outFull -Recurse -Force}
New-Item -ItemType Directory -Force $out | Out-Null
$dependencyRoot=Join-Path (Split-Path $root -Parent) 'shizuku-auto-scale'
$inventory=Get-Content -LiteralPath (Join-Path $dependencyRoot 'dependencies.json') -Raw | ConvertFrom-Json
foreach($dependency in $inventory.artifacts){
 if($dependency.file -notmatch '^deps/[a-zA-Z0-9.\-]+$'){throw 'Unsafe dependency inventory path'}
 $dependencyPath=Join-Path $dependencyRoot $dependency.file
 if((Get-FileHash -LiteralPath $dependencyPath -Algorithm SHA256).Hash -ne $dependency.sha256){throw "Dependency hash mismatch: $($dependency.file)"}
}
$directInventory=Get-Content -LiteralPath (Join-Path $root 'dependencies-direct.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if(!$directInventory.PSObject.Properties['artifacts'] -or @($directInventory.artifacts).Count -lt 13){throw 'Direct-install dependency lock must enumerate the runtime, compile-only sources and licenses'}
$lockedPaths=@{}
foreach($dependency in $directInventory.artifacts){
 if($dependency.file -match '(^[\\/]|:|(^|[\\/])\.\.([\\/]|$))'){throw 'Unsafe direct-install dependency path'}
 if($dependency.file -notmatch '^(deps|hidden-api-stub|licenses)/' -or $dependency.sha256 -notmatch '^[0-9a-fA-F]{64}$' -or $lockedPaths.ContainsKey($dependency.file)){throw 'Invalid or duplicate direct-install dependency lock entry'}
 $lockedPaths[$dependency.file]=$dependency
 $dependencyPath=[IO.Path]::GetFullPath((Join-Path $root $dependency.file))
 if(!$dependencyPath.StartsWith($rootFull+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Direct-install dependency escaped its module'}
 if((Get-FileHash -LiteralPath $dependencyPath -Algorithm SHA256).Hash -ne $dependency.sha256){throw "Direct-install dependency hash mismatch: $($dependency.file)"}
}
foreach($required in @('deps/hiddenapibypass-6.1.aar','deps/hiddenapibypass-6.1.pom','licenses/Shizuku-API-MIT-LICENSE.txt','licenses/AndroidHiddenApiBypass-6.1-Apache-2.0-LICENSE.txt')){
 if(!$lockedPaths.ContainsKey($required)){throw "Required direct-install dependency is not locked: $required"}
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$androidJar=Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'
$classpath=@($androidJar,(Join-Path $dependencyRoot 'deps\annotation-1.3.0.jar'))
$classpath+=$commonJar
foreach($name in @('api','provider','aidl','shared')){
 $dir=Join-Path $root "build\$name-13.1.5"
 if(Test-Path -LiteralPath $dir){Remove-Item -LiteralPath $dir -Recurse -Force}
 New-Item -ItemType Directory -Force $dir | Out-Null
 [IO.Compression.ZipFile]::ExtractToDirectory((Join-Path $dependencyRoot "deps\$name-13.1.5.aar"),$dir)
 $classpath+=Join-Path $dir 'classes.jar'
}
# Official hidden-API stubs exist only on javac's classpath, never in the production output directory.
$stubOut=[IO.Path]::GetFullPath((Join-Path $root 'build\direct-hidden-api-classes'))
if(!$stubOut.StartsWith($rootFull+'\build\',[StringComparison]::OrdinalIgnoreCase) -or $stubOut -ne (Join-Path $rootFull 'build\direct-hidden-api-classes')){throw 'Unexpected compile-only output directory'}
if(Test-Path -LiteralPath $stubOut){
 if((Get-Item -LiteralPath $stubOut -Force).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Refusing to clean linked compile-only output'}
 Remove-Item -LiteralPath $stubOut -Recurse -Force
}
New-Item -ItemType Directory -Force $stubOut | Out-Null
$stubSources=@(Get-ChildItem -LiteralPath (Join-Path $root 'hidden-api-stub') -Filter *.java -Recurse | ForEach-Object FullName)
if($stubSources.Count -lt 9){throw 'Required official compile-only source set is incomplete'}
foreach($stubSource in $stubSources){
 $relative=$stubSource.Substring($rootFull.Length+1).Replace('\','/')
 if(!$lockedPaths.ContainsKey($relative) -or $lockedPaths[$relative].runtime -ne $false){throw "Compile-only source is missing from its non-runtime dependency lock: $relative"}
}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -classpath $androidJar -d $stubOut $stubSources
if($LASTEXITCODE -ne 0){throw 'Compile-only installation API stubs failed to compile'}
$classpath+=$stubOut
$hiddenApiDir=Join-Path $root 'build\hiddenapibypass-6.1'
if(Test-Path -LiteralPath $hiddenApiDir){Remove-Item -LiteralPath $hiddenApiDir -Recurse -Force}
New-Item -ItemType Directory -Force $hiddenApiDir | Out-Null
[IO.Compression.ZipFile]::ExtractToDirectory((Join-Path $root 'deps\hiddenapibypass-6.1.aar'),$hiddenApiDir)
$classpath+=Join-Path $hiddenApiDir 'classes.jar'
$sources=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter *.java -Recurse | ForEach-Object FullName)
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -classpath ($classpath -join ';') -d $out $sources
if($LASTEXITCODE -ne 0){throw 'APK installer Java compilation failed'}
$jar=Join-Path $root 'apk-install-bridge.jar'
& "$JavaDirectory\bin\jar.exe" --create --date=2026-11-16T00:00:00Z --file $jar -C $out .
if($LASTEXITCODE -ne 0){throw 'APK installer jar packaging failed'}
$entries=@(& "$JavaDirectory\bin\jar.exe" tf $jar)
if($LASTEXITCODE -ne 0 -or ($entries | Where-Object {$_ -match '^(android/|androidx/|org/lsposed/)'})){throw 'Compile-only stubs or separately supplied dependencies leaked into the installation bridge JAR'}
Get-Item -LiteralPath $jar | Select-Object FullName,Length
Write-Output ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant())
