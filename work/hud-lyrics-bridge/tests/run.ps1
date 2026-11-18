param(
 [string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21'
)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$module=Split-Path $root -Parent
$out=Join-Path $module 'build\tests'
if(Test-Path -LiteralPath $out){
 $full=[IO.Path]::GetFullPath($out)
 $rootFull=[IO.Path]::GetFullPath($module).TrimEnd('\')
 if(!$full.StartsWith($rootFull+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Unsafe test output path'}
 Remove-Item -LiteralPath $full -Recurse -Force
}
New-Item -ItemType Directory -Force $out | Out-Null
$sources=@(
 (Join-Path $module 'src\dev\deepal\toolbox\hud\LrcLyrics.java'),
 (Join-Path $module 'src\dev\deepal\toolbox\hud\HudTrack.java'),
 (Join-Path $root 'LrcAndTrackTests.java')
)
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'HUD lyric host tests failed to compile'}
& "$JavaDirectory\bin\java.exe" -classpath $out dev.deepal.toolbox.hud.LrcAndTrackTests
if($LASTEXITCODE -ne 0){throw 'HUD lyric host tests failed'}
