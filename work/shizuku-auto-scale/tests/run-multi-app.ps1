param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',[string]$Scenario='all')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\multi-app-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(Get-ChildItem (Join-Path $PSScriptRoot 'bridge') -Filter *.java -Recurse | Where-Object {$_.Name -notin @('AutoScaleUserService.java','BridgeConnectionTests.java')} | ForEach-Object FullName)
$sources+=@(Get-ChildItem (Join-Path $PSScriptRoot 'service') -Filter *.java -Recurse | ForEach-Object FullName)
$sources+=@(Get-ChildItem (Join-Path $root 'src') -Filter *.java -Recurse | Where-Object {$_.Name -ne 'AndroidTaskPort.java'} | ForEach-Object FullName)
$sources+=@(Join-Path $PSScriptRoot 'RuntimeTests.java';Join-Path $PSScriptRoot 'ReviewTests.java')
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Real multi-app service/bridge host compilation failed'}
$cases=if($Scenario -eq 'all'){@('service:immediate','service:switch','service:same-task','service:restore-failure','service:baseline','service:no-repeat','service:missing-lock-leave','service:focus-race','service:scheduling','service:reconfigure','service:conflict','service:death','service:not-ready','service:focus-restore-unconfirmed','service:transient-task-switch','service:transient-resume','rules:contract','rules:migration','rules:validation','rules:legacy','rules:active','rules:state-error')}else{@($Scenario)}
foreach($case in $cases){
    $group,$name=$case.Split(':')
    $class=if($group -eq 'service'){'ServiceMonitorTests'}else{'RulesBridgeTests'}
    & "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $out "dev.deepal.toolbox.autoscale.$class" $name
    if($LASTEXITCODE -ne 0){throw "Multi-app scenario failed: $case"}
}
