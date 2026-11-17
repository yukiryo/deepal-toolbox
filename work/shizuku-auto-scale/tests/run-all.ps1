param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21',[string]$AndroidSdkDirectory='<REPO_ROOT>\work\tools\android-sdk',[string]$EvidenceDirectory='<REPO_ROOT>\work\multi-app-auto-scale-verification\java')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$project=Split-Path (Split-Path $root -Parent) -Parent
New-Item -ItemType Directory -Force -Path $EvidenceDirectory | Out-Null
function Input-Fingerprints {
    $files=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter *.java -Recurse)
    $files+=@(Get-ChildItem -LiteralPath $PSScriptRoot -File -Recurse | Where-Object {$_.Extension -in @('.java','.ps1')})
    @($files | Sort-Object FullName | ForEach-Object {[pscustomobject]@{path=[IO.Path]::GetRelativePath($project,$_.FullName).Replace('\','/');sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}})
}
$before=@(Input-Fingerprints)
[pscustomobject]@{capturedAt=[DateTimeOffset]::Now.ToString('o');project=$project;inputs=$before} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $EvidenceDirectory 'test-inputs.json') -Encoding utf8
$groups=@(
    @{name='host';script='run.ps1';extra=@{}},
    @{name='connection';script='run-connection.ps1';extra=@{}},
    @{name='bridge';script='run-bridge-connection.ps1';extra=@{}},
    @{name='bridge-diagnostics';script='run-bridge-connection.ps1';extra=@{Diagnostics=$true}},
    @{name='multi-app';script='run-multi-app.ps1';extra=@{}},
    @{name='task-discovery';script='run-task-discovery.ps1';extra=@{}}
)
foreach($group in $groups){
    $log=Join-Path $EvidenceDirectory ('green-'+$group.name+'.txt')
    $arguments=@{JavaDirectory=$JavaDirectory}+$group.extra
    & (Join-Path $PSScriptRoot $group.script) @arguments *> $log
    Get-Content -LiteralPath $log
}
# Compile the production Android code against the real Android and official dependency APIs.
# This deliberately produces no production JAR; the release owner builds that serially.
$compile=Join-Path $EvidenceDirectory 'compile-only'
New-Item -ItemType Directory -Force -Path $compile | Out-Null
$classpath=@((Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'),(Join-Path (Split-Path $root -Parent) 'shizuku-diagnostics\toolbox-diagnostics.jar'),(Join-Path $root 'deps\annotation-1.3.0.jar'))
foreach($name in @('api','provider','aidl','shared')){$classpath+=Join-Path $root "build\$name-13.1.5\classes.jar"}
$classpath | ForEach-Object {[pscustomobject]@{path=$_;sha256=(Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash.ToLowerInvariant()}} | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $EvidenceDirectory 'compile-classpath.json') -Encoding utf8
$sources=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter *.java -Recurse | ForEach-Object FullName)
$compileLog=Join-Path $EvidenceDirectory 'green-production-compile.txt'
& "$JavaDirectory\bin\javac.exe" '-J-Duser.language=en' '-J-Duser.country=US' --release 8 -Xlint:-options -encoding UTF-8 -classpath ($classpath -join ';') -d $compile $sources *> $compileLog
if($LASTEXITCODE -ne 0){Get-Content -LiteralPath $compileLog;throw 'Production Android API compilation failed'}
'PASS production Android API compile; no JAR built' | Add-Content -LiteralPath $compileLog
Get-Content -LiteralPath $compileLog
$after=@(Input-Fingerprints)
$changes=Compare-Object $before $after -Property path,sha256
if($changes){throw 'Source or tests changed during verification; rerun against stable input'}
$after | Where-Object {$_.path -like 'work/shizuku-auto-scale/src/*'} | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $EvidenceDirectory 'tested-source-after.json') -Encoding utf8
[pscustomobject]@{finishedAt=[DateTimeOffset]::Now.ToString('o');result='passed';groups=@($groups.name);inputsStable=$true;productionJavaSources=$sources.Count;deviceRuntime='not-run';productionJarBuilt=$false} | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $EvidenceDirectory 'test-result.json') -Encoding utf8
