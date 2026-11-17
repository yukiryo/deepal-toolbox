param(
    [string]$JavaDirectory = '<JDK_HOME>',
    [string]$AndroidSdkDirectory = (Join-Path $PSScriptRoot '..\tools\android-sdk'),
    [string]$PackageName = 'dev.deepal.dpi.probe',
    [string]$OutputName = 'original-probe'
)
$ErrorActionPreference = 'Stop'
$fixtureRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'fixture'))
if ($PackageName -notmatch '^[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+$') { throw 'Invalid fixture package.' }
if ($OutputName -notmatch '^[a-z0-9-]+$') { throw 'Invalid fixture output name.' }
$buildTools = [IO.Path]::GetFullPath((Join-Path $AndroidSdkDirectory 'build-tools\36.0.0'))
$androidJar = [IO.Path]::GetFullPath((Join-Path $AndroidSdkDirectory 'platforms\android-36\android.jar'))
$namespace = 'http://schemas.android.com/apk/res/android'
$manifest = [xml]::new()
$manifest.PreserveWhitespace = $true
$manifest.Load((Join-Path $fixtureRoot 'AndroidManifest.xml'))
$manifest.DocumentElement.SetAttribute('package', $PackageName) | Out-Null
$application = $manifest.SelectSingleNode('/manifest/application')
foreach ($child in @($application.ChildNodes)) {
    if ($child -isnot [xml.XmlElement]) { continue }
    $name = $child.GetAttribute('name', $namespace)
    if (($child.LocalName -eq 'meta-data' -and $name.StartsWith('dev.deepal.apk.dpi.')) -or
        ($child.LocalName -eq 'provider' -and $name.StartsWith('dev.deepal.apk.dpi.'))) {
        $application.RemoveChild($child) | Out-Null
    }
}
$application.SetAttribute('resizeableActivity', $namespace, 'false') | Out-Null
foreach ($activity in @($application.SelectNodes('activity'))) {
    $activity.SetAttribute('resizeableActivity', $namespace, 'false') | Out-Null
}
$manifestPath = Join-Path $fixtureRoot ($OutputName + '-manifest.xml')
$settings = [xml.XmlWriterSettings]::new()
$settings.Encoding = [Text.UTF8Encoding]::new($false)
$writer = [xml.XmlWriter]::Create($manifestPath, $settings)
try { $manifest.Save($writer) } finally { $writer.Dispose() }

$dexPath = Join-Path $fixtureRoot 'base.dex'
$dexBytes = [IO.File]::ReadAllBytes($dexPath)
$dexText = [Text.Encoding]::ASCII.GetString($dexBytes)
if ($dexText.Contains('dev/deepal/apk/dpi') -or $dexText.Contains('dev.deepal.apk.dpi')) {
    throw 'Original fixture DEX unexpectedly references the injected runtime namespace.'
}
$dexDump = & (Join-Path $buildTools 'dexdump.exe') -f $dexPath
if ($LASTEXITCODE -ne 0) { throw 'Original fixture DEX parsing failed.' }
$descriptors = @($dexDump | Select-String -Pattern 'Class descriptor')
foreach ($descriptor in $descriptors) {
    if ($descriptor.Line -notmatch "'Lfixture/") { throw 'Unexpected non-fixture class definition.' }
}
$dexDump | Set-Content -LiteralPath (Join-Path $fixtureRoot 'original-base-dexdump.txt') -Encoding utf8
$unsigned = Join-Path $fixtureRoot ($OutputName + '-unsigned.apk')
& (Join-Path $buildTools 'aapt2.exe') link -o $unsigned -I $androidJar --manifest $manifestPath
if ($LASTEXITCODE -ne 0) { throw 'Original fixture manifest compilation failed.' }
Add-Type -AssemblyName System.IO.Compression
$zip = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexPath, 'classes.dex', [IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally { $zip.Dispose() }
$aligned = Join-Path $fixtureRoot ($OutputName + '-aligned.apk')
$signed = Join-Path $fixtureRoot ($OutputName + '.apk')
& (Join-Path $buildTools 'zipalign.exe') -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw 'Original fixture alignment failed.' }
& (Join-Path $JavaDirectory 'bin\java.exe') -jar (Join-Path $buildTools 'lib\apksigner.jar') sign --ks (Join-Path $fixtureRoot 'qa-only.keystore') --ks-pass pass:android --key-pass pass:android --ks-key-alias dpiqa --out $signed $aligned
if ($LASTEXITCODE -ne 0) { throw 'Original fixture signing failed.' }
& (Join-Path $JavaDirectory 'bin\java.exe') -jar (Join-Path $buildTools 'lib\apksigner.jar') verify --verbose $signed
if ($LASTEXITCODE -ne 0) { throw 'Original fixture signature verification failed.' }
$manifestDump = & (Join-Path $buildTools 'aapt2.exe') dump xmltree $signed --file AndroidManifest.xml
if ($LASTEXITCODE -ne 0) { throw 'Original fixture binary manifest parsing failed.' }
if (($manifestDump -join "`n") -match 'dev\.deepal\.apk\.dpi') { throw 'Runtime marker survived original fixture generation.' }
$manifestDump | Set-Content -LiteralPath (Join-Path $fixtureRoot ($OutputName + '-manifest-dump.txt')) -Encoding utf8
$zip = [IO.Compression.ZipFile]::OpenRead($signed)
try {
    $dexEntries = @($zip.Entries | Where-Object { $_.FullName -match '^classes(?:[0-9]+)?\.dex$' })
    if ($dexEntries.Count -ne 1 -or $dexEntries[0].FullName -ne 'classes.dex') { throw 'Original fixture must contain only classes.dex.' }
    $stream = $dexEntries[0].Open()
    $memory = [IO.MemoryStream]::new()
    try { $stream.CopyTo($memory); $stored = $memory.ToArray() } finally { $stream.Dispose(); $memory.Dispose() }
    if ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stored)) -ne (Get-FileHash -LiteralPath $dexPath -Algorithm SHA256).Hash) {
        throw 'Original classes.dex bytes differ from base.dex.'
    }
} finally { $zip.Dispose() }
$result = [ordered]@{
    path = $signed
    package = $PackageName
    bytes = (Get-Item -LiteralPath $signed).Length
    sha256 = (Get-FileHash -LiteralPath $signed -Algorithm SHA256).Hash.ToLowerInvariant()
    originalDexSha256 = (Get-FileHash -LiteralPath $dexPath -Algorithm SHA256).Hash.ToLowerInvariant()
    classDefinitions = $descriptors.Count
    originalDexReferencesRuntime = $false
    runtimeMetadataOrProviders = 0
    dexEntries = @('classes.dex')
    applicationAndActivitiesResizeable = $false
    signatureVerified = $true
    qaKeyAlias = 'dpiqa'
    deviceExecuted = $false
}
[IO.File]::WriteAllText((Join-Path $fixtureRoot ($OutputName + '-verification.json')), ($result | ConvertTo-Json -Depth 4) + "`n", [Text.UTF8Encoding]::new($false))
$result | ConvertTo-Json -Depth 4
