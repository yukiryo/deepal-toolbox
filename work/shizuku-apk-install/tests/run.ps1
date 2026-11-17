param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\host-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'dev') -Filter *.java -Recurse | ForEach-Object FullName)
foreach($name in @('InstallSession.java','PmProcessRunner.java','InstallJob.java')){
 $source=Join-Path $root "src\dev\deepal\toolbox\installer\$name"
 if(Test-Path -LiteralPath $source){$sources+=$source}
}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Installer host compilation failed'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.installer.InstallSessionTests
if($LASTEXITCODE -ne 0){throw 'Installer transaction host tests failed'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.installer.InstallJobTests
if($LASTEXITCODE -ne 0){throw 'Installer lifecycle host tests failed'}
if(Test-Path -LiteralPath (Join-Path $PSScriptRoot 'dev\deepal\toolbox\installer\PmProcessRunnerTests.java')){
 & "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.installer.PmProcessRunnerTests
 if($LASTEXITCODE -ne 0){throw 'Installer process host tests failed'}
}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.installer.InstallSessionLaunchTests
if($LASTEXITCODE -ne 0){throw 'Installer real launch boundary tests failed'}
& (Join-Path $PSScriptRoot 'run-bridge.ps1') -JavaDirectory $JavaDirectory
