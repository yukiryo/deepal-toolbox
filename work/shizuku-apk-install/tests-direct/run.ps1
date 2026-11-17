param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\direct-host-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'dev') -Filter *.java -Recurse | ForEach-Object FullName)
$engine=Join-Path $root 'src\dev\deepal\toolbox\installer\DirectInstallEngine.java'
if(Test-Path -LiteralPath $engine){$sources+=$engine}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Direct installation host compilation failed'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.installer.DirectInstallEngineTests
if($LASTEXITCODE -ne 0){throw 'Direct installation behavior tests failed'}
& (Join-Path $PSScriptRoot 'run-platform.ps1') -JavaDirectory $JavaDirectory
