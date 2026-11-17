param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',[string]$PortSource='')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if(!$PortSource){$PortSource=Join-Path $root 'src\dev\deepal\toolbox\autoscale\AndroidTaskPort.java'}
$out=Join-Path $root 'build\task-discovery-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(Get-ChildItem (Join-Path $PSScriptRoot 'bridge\android') -Filter *.java -Recurse | ForEach-Object FullName)
$sources+=@(Get-ChildItem (Join-Path $PSScriptRoot 'bridge\org') -Filter *.java -Recurse | ForEach-Object FullName)
$sources+=@(Get-ChildItem (Join-Path $PSScriptRoot 'adapter') -Filter *.java -Recurse | ForEach-Object FullName)
$sources+=@(Join-Path $PSScriptRoot 'service\android\app\ActivityManager.java';Join-Path $PSScriptRoot 'service\android\os\Process.java')
$sources+=$PortSource
foreach($name in @('WmProto.java','TransactionEngine.java','ScalePolicy.java','DurableFile.java','RetryableTaskException.java')){$sources+=Join-Path $root ('src\dev\deepal\toolbox\autoscale\'+$name)}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Task discovery host compilation failed'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $out dev.deepal.toolbox.autoscale.PortDiscoveryTests
if($LASTEXITCODE -ne 0){throw 'Production task discovery checks failed'}
