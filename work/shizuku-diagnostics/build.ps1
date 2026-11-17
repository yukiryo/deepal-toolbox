param(
 [string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',
 [string]$AndroidSdkDirectory='<REPO_ROOT>\work\tools\android-sdk',
 [string]$DependencyDirectory=(Join-Path $PSScriptRoot '..\shizuku-auto-scale')
)
$ErrorActionPreference='Stop'
$rootFull=[IO.Path]::GetFullPath($PSScriptRoot).TrimEnd('\')
$buildFull=[IO.Path]::GetFullPath((Join-Path $rootFull 'build'))
$classFull=[IO.Path]::GetFullPath((Join-Path $buildFull 'classes'))
if(!$classFull.StartsWith($rootFull+'\',[StringComparison]::OrdinalIgnoreCase) -or $classFull -ne (Join-Path $rootFull 'build\classes')){throw 'Unexpected diagnostics build directory'}
foreach($directory in @($rootFull,$buildFull,$classFull)){
 if((Test-Path -LiteralPath $directory) -and ((Get-Item -LiteralPath $directory -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Refusing linked diagnostics build directory'}
}
if(Test-Path -LiteralPath $classFull){Remove-Item -LiteralPath $classFull -Recurse -Force}
New-Item -ItemType Directory -Force -Path $classFull | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$dependenciesRoot=[IO.Path]::GetFullPath($DependencyDirectory)
$inventory=Get-Content -LiteralPath (Join-Path $dependenciesRoot 'dependencies.json') -Raw | ConvertFrom-Json
$dependencyInputs=@()
$classpath=@((Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'))
foreach($name in @('api','provider','aidl','shared')){
 $relative="deps/$name-13.1.5.aar"
 $entry=@($inventory.artifacts | Where-Object {$_.file -eq $relative})
 if($entry.Count -ne 1){throw "Missing fixed dependency inventory entry: $relative"}
 $artifact=Join-Path $dependenciesRoot $relative
 $hash=(Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant()
 if($hash -ne $entry[0].sha256){throw "Official dependency hash mismatch: $relative"}
 $destination=Join-Path $buildFull "deps\$name-13.1.5"
 New-Item -ItemType Directory -Force -Path $destination | Out-Null
 $archive=[IO.Compression.ZipFile]::OpenRead($artifact)
 try{
  $classes=$archive.GetEntry('classes.jar')
  if($null -eq $classes){throw "Official AAR classes.jar missing: $relative"}
  [IO.Compression.ZipFileExtensions]::ExtractToFile($classes,(Join-Path $destination 'classes.jar'),$true)
 } finally {$archive.Dispose()}
 $classpath+=Join-Path $destination 'classes.jar'
 $dependencyInputs+=[ordered]@{file="shizuku-auto-scale/$relative";sha256=$hash}
}
$annotation='deps/annotation-1.3.0.jar'
$annotationEntry=@($inventory.artifacts | Where-Object {$_.file -eq $annotation})
$annotationPath=Join-Path $dependenciesRoot $annotation
$annotationHash=(Get-FileHash -LiteralPath $annotationPath -Algorithm SHA256).Hash.ToLowerInvariant()
if($annotationEntry.Count -ne 1 -or $annotationHash -ne $annotationEntry[0].sha256){throw 'Annotation dependency hash mismatch'}
$classpath+=$annotationPath
$dependencyInputs+=[ordered]@{file="shizuku-auto-scale/$annotation";sha256=$annotationHash}
$sources=@(Get-ChildItem -LiteralPath (Join-Path $rootFull 'src') -Recurse -Filter *.java | Sort-Object FullName | ForEach-Object FullName)
if($sources.Count -lt 1){throw 'Diagnostics sources missing'}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -classpath ($classpath -join ';') -d $classFull $sources
if($LASTEXITCODE -ne 0){throw 'Diagnostics production Java compilation failed'}
$temporaryJar=Join-Path $buildFull 'toolbox-diagnostics.jar'
& "$JavaDirectory\bin\jar.exe" --create --date=2026-11-17T00:00:00Z --file $temporaryJar -C $classFull .
if($LASTEXITCODE -ne 0){throw 'Diagnostics production jar packaging failed'}
$canonicalJar=Join-Path $rootFull 'toolbox-diagnostics.jar'
Copy-Item -LiteralPath $temporaryJar -Destination $canonicalJar -Force
$jarHash=(Get-FileHash -LiteralPath $canonicalJar -Algorithm SHA256).Hash.ToLowerInvariant()
$sourceInputs=@($sources | ForEach-Object { [ordered]@{file=$_.Substring($rootFull.Length+1).Replace('\','/');sha256=(Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash.ToLowerInvariant()} })
$result=[ordered]@{
 schemaVersion=1
 artifact='toolbox-diagnostics.jar'
 sha256=$jarHash
 bytes=(Get-Item -LiteralPath $canonicalJar).Length
 javaRelease=8
 androidApi=36
 sourceInputs=$sourceInputs
 dependencyInputs=$dependencyInputs
}
$result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $buildFull 'build-inputs.json') -Encoding utf8
Get-Item -LiteralPath $canonicalJar | Select-Object FullName,Length
Write-Output $jarHash
