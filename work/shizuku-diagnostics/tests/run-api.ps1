param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21', [switch]$ExpectRed)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\api-host-tests'
$data=Join-Path $root 'build\api-host-test-data'
New-Item -ItemType Directory -Force -Path $out,$data | Out-Null
$sources=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Recurse -Filter *.java | ForEach-Object FullName)
$sources+=@(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'stubs') -Recurse -Filter *.java | ForEach-Object FullName)
$sources+=Join-Path $PSScriptRoot 'dev\deepal\toolbox\diagnostics\ApiTests.java'
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Diagnostics API host compilation failed'}
$failed=0
$passed=0
foreach($scenario in @('denied','granted','missing','future','deep-cause','event-stall','empty','revoked','limit','remote-timeout')) {
 & "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dtoolbox.diagnostics.testRoot=$data" -cp $out dev.deepal.toolbox.diagnostics.ApiTests $scenario
 if($LASTEXITCODE -ne 0){$failed++} else {$passed++}
}
Write-Output "Diagnostics API scenarios: passed=$passed failed=$failed"
if($ExpectRed){if($failed -eq 0){throw 'Expected missing public export behavior to fail'}} elseif($failed -ne 0){throw 'Diagnostics API host scenario failed'}
