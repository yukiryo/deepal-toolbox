param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',[switch]$Diagnostics)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\bridge-tests'
$cache=Join-Path $root 'build\host-cache'
New-Item -ItemType Directory -Force $out,$cache | Out-Null
$officialRoot=Join-Path $root 'build\official-source\rikka\shizuku\server'
New-Item -ItemType Directory -Force $officialRoot | Out-Null
$officialSource=Join-Path (Split-Path $root -Parent) 'shizuku-auto-scale\deps\UserServiceRecord.java.reference'
$officialCopy=Join-Path $officialRoot 'UserServiceRecord.java'
Copy-Item -LiteralPath $officialSource -Destination $officialCopy -Force
if((Get-FileHash -LiteralPath $officialSource -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $officialCopy -Algorithm SHA256).Hash){throw 'Official Shizuku source copy changed'}
$sources=@(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'bridge') -Filter *.java -Recurse | ForEach-Object FullName)
# This historical suite exercises the original UserService backend only.
$sources+=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter *.java -Recurse | Where-Object {$_.Name -notin @('DirectApkInstallBridge.java','DirectInstallEngine.java','AndroidDirectInstallPort.java')} | ForEach-Object FullName)
$sources+=$officialCopy
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Production installer bridge host compilation failed'}
$scenario=if($Diagnostics){'diagnostics'}else{'regression'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dinstaller.test.dir=$cache" -cp $out dev.deepal.toolbox.installer.BridgeTests $scenario
if($LASTEXITCODE -ne 0){throw 'Production installer bridge host tests failed'}
