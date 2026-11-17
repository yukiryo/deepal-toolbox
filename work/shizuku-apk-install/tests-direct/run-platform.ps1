param([string]$JavaDirectory='<REPO_ROOT>\work\tools\jdk-21')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$out=Join-Path $root 'build\direct-platform-tests'
$cache=Join-Path $root 'build\direct-host-cache'
$outFull=[IO.Path]::GetFullPath($out)
if($outFull -ne (Join-Path ([IO.Path]::GetFullPath($root)) 'build\direct-platform-tests')){throw 'Unexpected direct platform test output'}
if(Test-Path -LiteralPath $outFull){
 if((Get-Item -LiteralPath $outFull -Force).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Refusing linked direct platform test output'}
 Remove-Item -LiteralPath $outFull -Recurse -Force
}
New-Item -ItemType Directory -Force $out,$cache | Out-Null
$sources=@(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'platform') -Filter *.java -Recurse | ForEach-Object FullName)
foreach($name in @('android\os\IBinder.java','android\os\Binder.java','android\os\Parcel.java','android\os\RemoteException.java','android\os\Build.java','android\os\Process.java','android\os\SystemClock.java','android\os\ParcelFileDescriptor.java','android\app\Activity.java','android\content\Context.java','android\content\pm\PackageManager.java','android\content\pm\ApplicationInfo.java','android\system\Os.java','android\system\OsConstants.java','android\system\StructStat.java','org\json\JSONObject.java')){
 $sources+=Join-Path $root "tests\bridge\$name"
}
foreach($name in @('DirectInstallEngine.java','DirectApkInstallBridge.java','AndroidDirectInstallPort.java')){$sources+=Join-Path $root "src\dev\deepal\toolbox\installer\$name"}
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d $out $sources
if($LASTEXITCODE -ne 0){throw 'Direct platform-boundary compilation failed'}
& "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dinstaller.test.dir=$cache" -cp $out dev.deepal.toolbox.installer.DirectPlatformTests
if($LASTEXITCODE -ne 0){throw 'Direct platform-boundary behavior tests failed'}
$optionalOut=Join-Path $root 'build\direct-optional-diagnostics-tests'
New-Item -ItemType Directory -Force $optionalOut | Out-Null
$optionalSources=@(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'optional-diagnostics') -Filter *.java -Recurse | ForEach-Object FullName)
& "$JavaDirectory\bin\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -classpath $out -d $optionalOut $optionalSources
if($LASTEXITCODE -ne 0){throw 'Optional diagnostics boundary fixture failed to compile'}
foreach($mode in @('throws','hangs','records')){
 & "$JavaDirectory\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dinstaller.test.dir=$cache" "-Ddirect.logger.mode=$mode" -cp "$out;$optionalOut" dev.deepal.toolbox.installer.DirectPlatformTests
 if($LASTEXITCODE -ne 0){throw "Optional diagnostics $mode affected the direct installation contract"}
}
