param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21', [switch]$ExpectRed)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\host-tests'
$data=Join-Path $root 'build\host-test-data'
New-Item -ItemType Directory -Force -Path $out,$data | Out-Null
$sources=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Recurse -Filter *.java | Where-Object { $_.Name -ne 'ToolboxDiagnostics.java' } | ForEach-Object FullName)
$sources+=Join-Path $PSScriptRoot 'dev\deepal\toolbox\diagnostics\DiagnosticsTests.java'
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Diagnostics host compilation failed'}
$failed=0
$passed=0
foreach($scenario in @('rotation','restart','filter','redaction','timeout-open','timeout-descriptor','timeout-read','timeout-cleanup','capture-limit','capture-utf8','recent-exceptions')) {
 & "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dtoolbox.diagnostics.testRoot=$data" -cp $out dev.deepal.toolbox.diagnostics.DiagnosticsTests $scenario
 if($LASTEXITCODE -ne 0){$failed++} else {$passed++}
}
Write-Output "Diagnostics scenarios: passed=$passed failed=$failed"
if($ExpectRed){if($failed -eq 0){throw 'Expected missing-behavior scenarios to fail'}} elseif($failed -ne 0){throw 'Diagnostics host scenario failed'}
