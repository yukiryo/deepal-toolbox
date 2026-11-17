param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',[string]$BridgeSourceDirectory='',[switch]$Diagnostics)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if(!$BridgeSourceDirectory){$BridgeSourceDirectory=Join-Path $root 'src\dev\deepal\toolbox\autoscale'}
$out=Join-Path $root 'build\bridge-connection-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(Get-ChildItem (Join-Path $PSScriptRoot 'bridge') -Filter *.java -Recurse | ForEach-Object FullName)
foreach($name in @('AutoScaleBridge.java','SettingsSnapshot.java','StateFeedback.java','ConnectionState.java','AutoScaleRules.java')){
 $source=Join-Path $BridgeSourceDirectory $name
 if(Test-Path -LiteralPath $source){$sources+=$source}
}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Production bridge connection host compilation failed'}
$scenarios=if($Diagnostics){@('diagnostic-timeout','diagnostic-link','diagnostic-ack','diagnostic-permission')}else{@('timeout','blocked-worker','retry','boot-retry','stale-callback','link-failure','old-server','permission-cache')}
foreach($scenario in $scenarios){
 & "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.autoscale.BridgeConnectionTests $scenario
 if($LASTEXITCODE -ne 0){throw "Production bridge connection host scenario failed: $scenario"}
}
