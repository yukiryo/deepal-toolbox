param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\host-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(Get-ChildItem (Join-Path $root 'src') -Filter *.java -Recurse | Where-Object {$_.Name -in @('ScalePolicy.java','WmProto.java','TransactionEngine.java','SettingsSnapshot.java','DurableFile.java','StateFeedback.java')} | ForEach-Object FullName)
$sources+=@(Get-ChildItem $PSScriptRoot -Filter *.java | ForEach-Object FullName)
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Host compilation failed'}
& "$JavaDirectory\bin\java.exe" "-Dautoscale.testRoot=$root\build" -cp $out dev.deepal.toolbox.autoscale.RuntimeTests
if($LASTEXITCODE -ne 0){throw 'Host tests failed'}
