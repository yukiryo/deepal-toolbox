$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$taskRoot = $PSScriptRoot
$workspaceRoot = Split-Path (Split-Path $taskRoot -Parent) -Parent
$licenseRoot = Join-Path $taskRoot 'licenses'
$utf8 = [Text.UTF8Encoding]::new($false)
$retrieved = [DateTimeOffset]::Now.ToString('o')
$records = [Collections.Generic.List[object]]::new()
$sourceGaps = [Collections.Generic.List[string]]::new()

function Write-Utf8([string]$path, [string]$text) {
    [IO.Directory]::CreateDirectory((Split-Path $path -Parent)) | Out-Null
    [IO.File]::WriteAllText($path, $text, $utf8)
}

function Get-RemoteBytes([string]$url) {
    $lastFailure = $null
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        try {
            $response = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 30
            return ,$response.RawContentStream.ToArray()
        } catch {
            $lastFailure = $_
        }
    }
    throw $lastFailure
}

function Hash-Bytes([byte[]]$bytes) {
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes))
}

function Add-Record([string]$path, [string]$url, [string]$kind, [string]$version,
                    [string]$commit, [string]$license, [string]$sourcePath = '') {
    $bytes = [IO.File]::ReadAllBytes($path)
    $records.Add([ordered]@{
        path = [IO.Path]::GetRelativePath($taskRoot, $path).Replace('\', '/')
        absolutePath = $path
        kind = $kind
        version = $version
        sourceUrl = $url
        sourceCommit = $commit
        originalLocalPath = $sourcePath
        size = $bytes.Length
        sha256 = Hash-Bytes $bytes
        license = $license
    })
}

function Save-Remote([string]$relative, [string]$url, [string]$kind, [string]$version,
                    [string]$commit, [string]$license, [string]$expectedHash = '') {
    $bytes = Get-RemoteBytes $url
    $hash = Hash-Bytes $bytes
    if ($expectedHash -and $hash -ne $expectedHash) {
        throw "SHA256 mismatch for $relative : $hash"
    }
    $destination = Join-Path $taskRoot $relative
    [IO.Directory]::CreateDirectory((Split-Path $destination -Parent)) | Out-Null
    [IO.File]::WriteAllBytes($destination, $bytes)
    Add-Record $destination $url $kind $version $commit $license
}

function Resolve-AospCommit([string]$repository, [string]$ref) {
    $url = 'https://android.googlesource.com/' + $repository + '/+/' + $ref + '?format=JSON'
    $bytes = Get-RemoteBytes $url
    $json = [Text.Encoding]::UTF8.GetString($bytes)
    ($json.Substring(4) | ConvertFrom-Json).commit
}

function Save-AospText([string]$relative, [string]$repository, [string]$commit,
                       [string]$upstreamPath, [string]$kind, [string]$version, [string]$license) {
    $url = 'https://android.googlesource.com/' + $repository + '/+/' + $commit + '/' + $upstreamPath + '?format=TEXT'
    $bytes = Get-RemoteBytes $url
    $decoded = [Convert]::FromBase64String([Text.Encoding]::UTF8.GetString($bytes))
    $destination = Join-Path $taskRoot $relative
    [IO.Directory]::CreateDirectory((Split-Path $destination -Parent)) | Out-Null
    [IO.File]::WriteAllBytes($destination, $decoded)
    Add-Record $destination $url $kind $version $commit $license
}

[IO.Directory]::CreateDirectory($licenseRoot) | Out-Null
$ladbCommit = 'e11b862cb4a984c6b3eccadf765b1e4dc2ab9cdd'
$ladbBase = 'https://raw.githubusercontent.com/tytydraco/LADB/' + $ladbCommit + '/app/src/main/jniLibs/'
Save-Remote 'android/arm64-v8a/libadb.so' ($ladbBase + 'arm64-v8a/libadb.so') 'android-adb-executable' '34.0.0' $ladbCommit 'Apache-2.0 and statically linked third-party licenses; see licenses/README.md' '47EA035FA5ED57F6149A2B025BBBD4B21584C355C05D0400416804715E4C12DE'
Save-Remote 'android/x86_64/libadb.so' ($ladbBase + 'x86_64/libadb.so') 'android-adb-executable' '34.0.0' $ladbCommit 'Apache-2.0 and statically linked third-party licenses; see licenses/README.md' '62CC0F7707C83C98AA4DE699492C61091EDA9D68B3DB9EA2A185B179DA505BFA'
Save-Remote 'licenses/LADB-native-Apache-2.0.txt' ($ladbBase + 'LICENSE') 'upstream-license' '34.0.0' $ladbCommit 'Apache-2.0'

$windowsSource = Join-Path $workspaceRoot 'work/tools/android-sdk/platform-tools'
foreach ($name in @('adb.exe', 'AdbWinApi.dll', 'AdbWinUsbApi.dll', 'libwinpthread-1.dll', 'NOTICE.txt', 'source.properties')) {
    $original = Join-Path $windowsSource $name
    $destination = Join-Path $taskRoot ('windows/' + $name)
    [IO.Directory]::CreateDirectory((Split-Path $destination -Parent)) | Out-Null
    Copy-Item -LiteralPath $original -Destination $destination -Force
    $originalHash = (Get-FileHash -LiteralPath $original -Algorithm SHA256).Hash
    $copiedHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash
    if ($originalHash -ne $copiedHash) { throw "Copied hash mismatch: $name" }
    Add-Record $destination 'https://dl.google.com/android/repository/platform-tools_r36.0.0-windows.zip' 'windows-platform-tools' '36.0.0' '' 'See windows/NOTICE.txt (unaltered Google aggregate notices)' $original
}
$windowsNotice = Join-Path $taskRoot 'windows/NOTICE.txt'
$notice36 = Join-Path $licenseRoot 'Google-platform-tools-36.0.0-NOTICE.txt'
Copy-Item -LiteralPath $windowsNotice -Destination $notice36 -Force
Add-Record $notice36 'https://dl.google.com/android/repository/platform-tools_r36.0.0-windows.zip' 'aggregate-notice' '36.0.0' '' 'Multiple third-party licenses; unaltered upstream aggregate NOTICE' $windowsNotice

$google34Url = 'https://dl.google.com/android/repository/platform-tools_r34.0.0-windows.zip'
$google34ZipBytes = Get-RemoteBytes $google34Url
$google34ZipHash = Hash-Bytes $google34ZipBytes
$zipMemory = [IO.MemoryStream]::new($google34ZipBytes)
$archive = [IO.Compression.ZipArchive]::new($zipMemory, [IO.Compression.ZipArchiveMode]::Read)
try {
    $noticeEntry = $archive.Entries | Where-Object { $_.FullName -match '(^|/)NOTICE\.txt$' } | Select-Object -First 1
    if (-not $noticeEntry) { throw 'Google 34.0.0 ZIP contains no NOTICE.txt' }
    $noticeStream = $noticeEntry.Open()
    $noticeMemory = [IO.MemoryStream]::new()
    try { $noticeStream.CopyTo($noticeMemory) } finally { $noticeStream.Dispose() }
    $notice34 = Join-Path $licenseRoot 'Google-platform-tools-34.0.0-NOTICE.txt'
    [IO.File]::WriteAllBytes($notice34, $noticeMemory.ToArray())
    $noticeMemory.Dispose()
    Add-Record $notice34 $google34Url 'aggregate-notice' '34.0.0' '' 'Multiple third-party licenses; unaltered Google aggregate NOTICE'
} finally {
    $archive.Dispose()
    $zipMemory.Dispose()
}

$platformTag = 'refs/tags/platform-tools-34.0.0'
$licenseSpecs = @(
    @('libusb', 'platform/external/libusb', 'COPYING', 'LGPL-2.1'),
    @('libsepol', 'platform/external/selinux', 'libsepol/LICENSE', 'LGPL-2.1'),
    @('libselinux', 'platform/external/selinux', 'libselinux/LICENSE', 'Public-Domain'),
    @('BoringSSL', 'platform/external/boringssl', 'src/LICENSE', 'ISC, OpenSSL, SSLeay, MIT and embedded notices'),
    @('Openscreen', 'platform/external/openscreen', 'LICENSE', 'BSD-3-Clause'),
    @('mDNSResponder', 'platform/external/mdnsresponder', 'LICENSE', 'Apache-2.0 and embedded notices'),
    @('Brotli', 'platform/external/brotli', 'LICENSE', 'MIT'),
    @('LZ4', 'platform/external/lz4', 'lib/LICENSE', 'BSD-2-Clause'),
    @('Zstd', 'platform/external/zstd', 'LICENSE', 'BSD-3-Clause'),
    @('Protobuf', 'platform/external/protobuf', 'LICENSE', 'BSD-3-Clause'),
    @('Abseil', 'platform/external/abseil-cpp', 'LICENSE', 'Apache-2.0'),
    @('PCRE2', 'platform/external/pcre', 'LICENCE', 'BSD-3-Clause'),
    @('zlib', 'platform/external/zlib', 'LICENSE', 'Zlib'),
    @('libcxx', 'platform/external/libcxx', 'LICENSE.TXT', 'Apache-2.0 WITH LLVM-exception and embedded notices')
)
$repoCommits = @{}
foreach ($spec in $licenseSpecs) {
    try {
        if (-not $repoCommits.ContainsKey($spec[1])) { $repoCommits[$spec[1]] = Resolve-AospCommit $spec[1] $platformTag }
        Save-AospText ('licenses/aosp-34/' + $spec[0] + '-LICENSE.txt') $spec[1] $repoCommits[$spec[1]] $spec[2] 'upstream-license' 'platform-tools-34.0.0' $spec[3]
    } catch {
        $sourceGaps.Add('Individual license retrieval failed for ' + $spec[0] + ': ' + $_.Exception.Message + '. The Google 34.0.0 aggregate NOTICE is present, but exact Android vendor build license inventory still requires confirmation.')
    }
}

$sourceSpecs = @(
    @('adb', 'platform/packages/modules/adb'),
    @('libusb', 'platform/external/libusb'),
    @('selinux-including-libsepol', 'platform/external/selinux')
)
foreach ($spec in $sourceSpecs) {
    try {
        if (-not $repoCommits.ContainsKey($spec[1])) { $repoCommits[$spec[1]] = Resolve-AospCommit $spec[1] $platformTag }
        $commit = $repoCommits[$spec[1]]
        $url = 'https://android.googlesource.com/' + $spec[1] + '/+archive/' + $commit + '.tar.gz'
        Save-Remote ('licenses/sources/aosp-' + $spec[0] + '-platform-tools-34.0.0.tar.gz') $url 'upstream-source-archive' 'platform-tools-34.0.0' $commit 'See source archive license files and licenses/aosp-34/'
    } catch {
        $sourceGaps.Add('Source archive retrieval failed for ' + $spec[1] + ': ' + $_.Exception.Message + '. Canonical source is https://android.googlesource.com/' + $spec[1] + '/+/' + $platformTag + '/ .')
    }
}

$rendiixCommit = '4ba03b2422a50f626eae58f99977bef0424020a1'
foreach ($fileName in @('README.md', 'LICENSE')) {
    try {
        Save-Remote ('licenses/sources/rendiix-termux-adb-fastboot-' + $fileName) ('https://raw.githubusercontent.com/rendiix/termux-adb-fastboot/' + $rendiixCommit + '/' + $fileName) 'binary-distributor-provenance' '34.0.0' $rendiixCommit 'Apache-2.0 for distributor material; embedded native third-party licenses remain applicable'
    } catch {
        $sourceGaps.Add('Rendiix provenance document retrieval failed: ' + $fileName + ': ' + $_.Exception.Message)
    }
}

$evidenceRef = 'refs/tags/android-16.0.0_r1'
$evidenceCommit = Resolve-AospCommit 'platform/packages/modules/adb' $evidenceRef
foreach ($path in @('adb_utils.cpp', 'client/auth.cpp', 'client/adb_wifi.cpp')) {
    Save-AospText ('licenses/sources/windows-key-path-evidence/' + $path) 'platform/packages/modules/adb' $evidenceCommit $path 'source-evidence-snapshot' 'android-16.0.0_r1' 'Apache-2.0'
}

$sourceGaps.Add('The LADB native binaries are fixed, hash-verified vendor prebuilts. Original AOSP platform-tools-34.0.0 sources are not proof of the exact vendor modifications, link command, or relinkable objects used to produce those binaries. Full corresponding-source/relinking compliance for statically linked LGPL components has NOT been established. Obtain the complete exact vendor build source and recipe, or replace these binaries with reproducible builds whose complete corresponding source is retained before redistribution.')

$manifest = [ordered]@{
    schemaVersion = 1
    retrievedAt = $retrieved
    purpose = 'Pinned ADB executables and license/source material for isolated integration testing; no product source changed.'
    android = [ordered]@{
        version = '34.0.0'
        distributor = 'tytydraco/LADB native-library directory only; no LADB App business code copied'
        fixedCommit = $ladbCommit
        packagingEvidence = 'LADB same commit minSdk 26 and useLegacyPackaging=true; CLI executed from applicationInfo.nativeLibraryDir/libadb.so. Must run our own API26/ABI tests.'
        runtimeNeeded = @('libm.so', 'libdl.so', 'libc.so')
        minimumPackagingApi = 26
        keyIsolation = 'HOME is respected by the Android/POSIX branch. Set HOME and TMPDIR only on the child process to application-private existing directories.'
        licenseReadiness = 'REVIEW_REQUIRED: aggregate notices and original upstream sources collected; exact vendor LGPL corresponding source not established.'
    }
    windows = [ordered]@{
        version = '36.0.0'
        sourceDirectory = $windowsSource
        serverIsolation = 'Private -L tcp:127.0.0.1:<port> isolates the server socket, not key/known-host files.'
        keyIsolation = 'ANDROID_USER_HOME, ANDROID_SDK_HOME, HOME and ADB_VENDOR_KEYS do not override the default user key/known-host path in the verified upstream call chain. ADB_VENDOR_KEYS adds keys after default load/generate. Do not start the Windows server for no-user-profile-write tests.'
        sourceEvidenceCommit = $evidenceCommit
        sourceEvidenceRef = $evidenceRef
        sourceEvidenceLimitation = 'platform-tools-36.0.0 tag was unavailable on the public AOSP adb repository when checked. Android16 release and main call chains agree; local 36.0.0 PE lacks both environment-variable strings and imports SHGetFolderPathW. This is not an asserted exact source-to-binary build match.'
    }
    additionalSourcePackages = [ordered]@{
        googlePlatformTools34WindowsArchive = [ordered]@{url=$google34Url;sha256=$google34ZipHash;retained='Only unmodified aggregate NOTICE.txt retained, not old Windows executables.'}
        aosp34RepositoryCommits = $repoCommits
    }
    files = $records.ToArray()
    gaps = $sourceGaps.ToArray()
}
Write-Utf8 (Join-Path $taskRoot 'deps.json') ($manifest | ConvertTo-Json -Depth 12)

$gapText = '# Source and redistribution gaps' + "`n`n" + (($sourceGaps | ForEach-Object { '- ' + $_ }) -join "`n") + "`n"
Write-Utf8 (Join-Path $licenseRoot 'SOURCE-GAPS.md') $gapText

Write-Output ([ordered]@{manifest=(Join-Path $taskRoot 'deps.json');files=$records.Count;gaps=$sourceGaps.Count;androidVersion='34.0.0';windowsVersion='36.0.0'} | ConvertTo-Json)
