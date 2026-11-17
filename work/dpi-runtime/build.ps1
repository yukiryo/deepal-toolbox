param(
    [string]$JavaDirectory = '<JDK_HOME>',
    [string]$AndroidSdkDirectory = (Join-Path $PSScriptRoot '..\tools\android-sdk')
)
$ErrorActionPreference = 'Stop'
$runtimeRoot = [IO.Path]::GetFullPath($PSScriptRoot)
$sdkRoot = [IO.Path]::GetFullPath($AndroidSdkDirectory)
$javaTool = Join-Path $JavaDirectory 'bin\java.exe'
$javacTool = Join-Path $JavaDirectory 'bin\javac.exe'
$jarTool = Join-Path $JavaDirectory 'bin\jar.exe'
$androidJar = Join-Path $sdkRoot 'platforms\android-36\android.jar'
$buildTools = Join-Path $sdkRoot 'build-tools\36.0.0'
$d8Jar = Join-Path $buildTools 'lib\d8.jar'
$classes = Join-Path $runtimeRoot 'build\classes'
$dexDirectory = Join-Path $runtimeRoot 'build\dex'
$fixtureClasses = Join-Path $runtimeRoot 'fixture\classes'
$fixtureDex = Join-Path $runtimeRoot 'fixture\dex'
# Compile from empty owned class directories so removed anonymous classes cannot
# survive a UI change and accidentally be shipped in the standalone runtime.
foreach ($directory in @($classes, $fixtureClasses)) {
    if (Test-Path -LiteralPath $directory) {
        $resolved = (Resolve-Path -LiteralPath $directory).Path
        $prefix = $runtimeRoot + [IO.Path]::DirectorySeparatorChar
        if (-not $resolved.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -or
            ((Get-Item -LiteralPath $resolved).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Refusing to clear a class directory outside this runtime workspace.'
        }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
foreach ($directory in @($classes, $dexDirectory, $fixtureClasses, $fixtureDex)) {
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
}
$sources = @(Get-ChildItem -LiteralPath (Join-Path $runtimeRoot 'src') -Recurse -Filter '*.java' -File | ForEach-Object FullName)
& $javacTool '-J-Duser.language=en' '-J-Duser.country=US' -encoding UTF-8 -Xlint:-options -source 8 -target 8 -bootclasspath $androidJar -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'Runtime Java compilation failed.' }
$classJar = Join-Path $runtimeRoot 'build\runtime.jar'
& $jarTool --create --file $classJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'Runtime class packaging failed.' }
& $javaTool -cp $d8Jar com.android.tools.r8.D8 --release --min-api 21 --lib $androidJar --output $dexDirectory $classJar
if ($LASTEXITCODE -ne 0) { throw 'Runtime DEX conversion failed.' }
Copy-Item -LiteralPath (Join-Path $dexDirectory 'classes.dex') -Destination (Join-Path $runtimeRoot 'runtime.dex') -Force
$runtimeHash = (Get-FileHash -LiteralPath (Join-Path $runtimeRoot 'runtime.dex') -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText((Join-Path $runtimeRoot 'runtime.sha256'), $runtimeHash + "`n", [Text.UTF8Encoding]::new($false))

$fixtureSources = @(Get-ChildItem -LiteralPath (Join-Path $runtimeRoot 'fixture\src') -Recurse -Filter '*.java' -File | ForEach-Object FullName)
& $javacTool '-J-Duser.language=en' '-J-Duser.country=US' -encoding UTF-8 -Xlint:-options -source 8 -target 8 -bootclasspath $androidJar -d $fixtureClasses @fixtureSources
if ($LASTEXITCODE -ne 0) { throw 'Probe Java compilation failed.' }
$fixtureJar = Join-Path $runtimeRoot 'fixture\probe.jar'
& $jarTool --create --file $fixtureJar -C $fixtureClasses .
if ($LASTEXITCODE -ne 0) { throw 'Probe class packaging failed.' }
& $javaTool -cp $d8Jar com.android.tools.r8.D8 --release --min-api 21 --lib $androidJar --output $fixtureDex $fixtureJar
if ($LASTEXITCODE -ne 0) { throw 'Probe DEX conversion failed.' }
Copy-Item -LiteralPath (Join-Path $fixtureDex 'classes.dex') -Destination (Join-Path $runtimeRoot 'fixture\base.dex') -Force
$unpacked = Join-Path $runtimeRoot 'fixture\probe-unsigned.apk'
& (Join-Path $buildTools 'aapt2.exe') link -o $unpacked -I $androidJar --manifest (Join-Path $runtimeRoot 'fixture\AndroidManifest.xml')
if ($LASTEXITCODE -ne 0) { throw 'Probe manifest compilation failed.' }
Add-Type -AssemblyName System.IO.Compression
$zip = [IO.Compression.ZipFile]::Open($unpacked, [IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($entry in @(@('classes.dex', (Join-Path $runtimeRoot 'fixture\base.dex')), @('classes2.dex', (Join-Path $runtimeRoot 'runtime.dex')))) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $entry[1], $entry[0], [IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $zip.Dispose() }
[pscustomobject]@{
    RuntimeDex = Join-Path $runtimeRoot 'runtime.dex'
    RuntimeSha256 = $runtimeHash
    Bytes = (Get-Item -LiteralPath (Join-Path $runtimeRoot 'runtime.dex')).Length
    FixtureDex = Join-Path $runtimeRoot 'fixture\base.dex'
    FixtureUnsignedApk = $unpacked
} | ConvertTo-Json
