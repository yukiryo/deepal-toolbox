param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\connection-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@((Join-Path $root 'src\dev\deepal\toolbox\autoscale\ConnectionState.java'),(Join-Path $PSScriptRoot 'connection\ConnectionStateTests.java'))
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Connection lifecycle compilation failed'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $out dev.deepal.toolbox.autoscale.ConnectionStateTests
if($LASTEXITCODE -ne 0){throw 'Connection lifecycle tests failed'}
