param([Parameter(Mandatory)][string]$Source, [Parameter(Mandatory)][string]$Signed, [string]$ReportPath)
$ErrorActionPreference = 'Stop'
function Read-ApkEntries([string]$Path) {
    $bytes = [IO.File]::ReadAllBytes([IO.Path]::GetFullPath($Path))
    $eocd = $bytes.Length - 22
    while ($eocd -ge [Math]::Max(0, $bytes.Length - 65557)) {
        if ([BitConverter]::ToUInt32($bytes, $eocd) -eq 0x06054b50 -and $eocd + 22 + [BitConverter]::ToUInt16($bytes, $eocd + 20) -eq $bytes.Length) { break }
        $eocd--
    }
    if ($eocd -lt 0) { throw 'EOCD absent' }
    $cursor = [BitConverter]::ToUInt32($bytes, $eocd + 16)
    $count = [BitConverter]::ToUInt16($bytes, $eocd + 10)
    $entries = [Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal)
    for ($i = 0; $i -lt $count; $i++) {
        $nameLength = [BitConverter]::ToUInt16($bytes, $cursor + 28)
        $extraLength = [BitConverter]::ToUInt16($bytes, $cursor + 30)
        $commentLength = [BitConverter]::ToUInt16($bytes, $cursor + 32)
        $name = [Text.Encoding]::UTF8.GetString($bytes, $cursor + 46, $nameLength)
        $local = [BitConverter]::ToUInt32($bytes, $cursor + 42)
        $dataOffset = $local + 30 + [BitConverter]::ToUInt16($bytes, $local + 26) + [BitConverter]::ToUInt16($bytes, $local + 28)
        $compressedSize = [BitConverter]::ToUInt32($bytes, $cursor + 20)
        $sha = [Security.Cryptography.SHA256]::Create()
        try { $hash = $sha.ComputeHash($bytes, $dataOffset, $compressedSize) } finally { $sha.Dispose() }
        $entries[$name] = [PSCustomObject]@{ Name = $name; Method = [BitConverter]::ToUInt16($bytes, $cursor + 10); DataOffset = $dataOffset; CompressedLength = $compressedSize; RawPayloadSha256 = [Convert]::ToHexString($hash) }
        $cursor += 46 + $nameLength + $extraLength + $commentLength
    }
    return $entries
}
$before = Read-ApkEntries $Source
$after = Read-ApkEntries $Signed
$verified = 0
foreach ($entry in $before.Values) {
    if ($entry.Name -eq 'AndroidManifest.xml' -or $entry.Name -match '(?i)^META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]+)$') { continue }
    $new = $after[$entry.Name]
    if ($null -eq $new -or $new.Method -ne $entry.Method -or $new.RawPayloadSha256 -ne $entry.RawPayloadSha256) { throw "Payload changed: $($entry.Name)" }
    $verified++
}
$native = @($after.Values | Where-Object { $_.Name -match '^lib/[^/]+/[^/]+\.so$' } | Sort-Object Name | ForEach-Object {
    if ($_.Method -eq 0 -and $_.DataOffset % 16384 -ne 0) { throw "Native alignment failed: $($_.Name)" }
    [PSCustomObject]@{ Name = $_.Name; Abi = $_.Name.Split('/')[1]; Method = $_.Method; DataOffset = $_.DataOffset; Aligned16KiB = $_.Method -eq 0 -and $_.DataOffset % 16384 -eq 0 }
})
foreach ($entry in $after.Values) { if ($entry.Method -eq 0 -and $entry.DataOffset % 4 -ne 0) { throw "Stored alignment failed: $($entry.Name)" } }
$report = [PSCustomObject]@{
    OriginalEntries = $before.Count
    SignedEntries = $after.Count
    UnchangedRawPayloads = $verified
    NativeLibraries = $native.Count
    Abis = @($native.Abi | Sort-Object -Unique)
    AllStoredEntriesAligned4 = $true
    NativeAlignment = $native
    SignedSha256 = (Get-FileHash -LiteralPath $Signed -Algorithm SHA256).Hash
}
if ($ReportPath) { $report | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $ReportPath -Encoding utf8 }
$report | Select-Object OriginalEntries,SignedEntries,UnchangedRawPayloads,NativeLibraries,Abis,AllStoredEntriesAligned4,SignedSha256 | Format-List
