param(
    [string]$JavaDirectory = '<JDK_HOME>',
    [string]$AndroidSdkDirectory = (Join-Path $PSScriptRoot '..\tools\android-sdk')
)
$ErrorActionPreference = 'Stop'
$runtimeRoot = [IO.Path]::GetFullPath($PSScriptRoot)
$runtimePath = Join-Path $runtimeRoot 'runtime.dex'
$runtimeHashBefore = (Get-FileHash -LiteralPath $runtimePath -Algorithm SHA256).Hash
$sdkRoot = [IO.Path]::GetFullPath($AndroidSdkDirectory)
$buildTools = Join-Path $sdkRoot 'build-tools\36.0.0'
$androidJar = Join-Path $sdkRoot 'platforms\android-36\android.jar'
$fixtureClasses = Join-Path $runtimeRoot 'fixture\classes'
$fixtureDex = Join-Path $runtimeRoot 'fixture\dex'
foreach ($directory in @($fixtureClasses, $fixtureDex)) { New-Item -ItemType Directory -Path $directory -Force | Out-Null }
$fixtureSources = @(Get-ChildItem -LiteralPath (Join-Path $runtimeRoot 'fixture\src') -Recurse -Filter '*.java' -File | ForEach-Object FullName)
& (Join-Path $JavaDirectory 'bin\javac.exe') '-J-Duser.language=en' '-J-Duser.country=US' -encoding UTF-8 -Xlint:-options -source 8 -target 8 -bootclasspath $androidJar -d $fixtureClasses @fixtureSources
if ($LASTEXITCODE -ne 0) { throw 'Probe Java compilation failed.' }
$fixtureJar = Join-Path $runtimeRoot 'fixture\probe.jar'
& (Join-Path $JavaDirectory 'bin\jar.exe') --create --file $fixtureJar -C $fixtureClasses .
if ($LASTEXITCODE -ne 0) { throw 'Probe class packaging failed.' }
& (Join-Path $JavaDirectory 'bin\java.exe') -cp (Join-Path $buildTools 'lib\d8.jar') com.android.tools.r8.D8 --release --min-api 21 --lib $androidJar --output $fixtureDex $fixtureJar
if ($LASTEXITCODE -ne 0) { throw 'Probe DEX conversion failed.' }
Copy-Item -LiteralPath (Join-Path $fixtureDex 'classes.dex') -Destination (Join-Path $runtimeRoot 'fixture\base.dex') -Force
$unsigned = Join-Path $runtimeRoot 'fixture\probe-unsigned.apk'
& (Join-Path $buildTools 'aapt2.exe') link -o $unsigned -I $androidJar --manifest (Join-Path $runtimeRoot 'fixture\AndroidManifest.xml')
if ($LASTEXITCODE -ne 0) { throw 'Probe manifest compilation failed.' }
Add-Type -AssemblyName System.IO.Compression
$zip = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($entry in @(@('classes.dex', (Join-Path $runtimeRoot 'fixture\base.dex')), @('classes2.dex', $runtimePath))) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $entry[1], $entry[0], [IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $zip.Dispose() }
if ((Get-FileHash -LiteralPath $runtimePath -Algorithm SHA256).Hash -ne $runtimeHashBefore) {
    throw 'Frozen runtime changed during fixture-only build.'
}
[pscustomobject]@{FixtureDex=Join-Path $runtimeRoot 'fixture\base.dex'; RuntimeUntouched=$true; RuntimeSha256=$runtimeHashBefore} | ConvertTo-Json
