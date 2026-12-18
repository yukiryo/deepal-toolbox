[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$ApkPath,
    [Parameter(Mandatory = $true)][string]$Version,
    [Parameter(Mandatory = $true)][string]$Tag,
    [Parameter(Mandatory = $true)][string]$NotesFile,
    [string]$Title = '',
    [string]$HtmlUrl = '',
    [string]$AssetName = '',
    [string]$OutputPath = ''
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$resolvedApk = [IO.Path]::GetFullPath($ApkPath)
if (-not (Test-Path -LiteralPath $resolvedApk -PathType Leaf)) { throw "找不到 APK：$resolvedApk" }
$resolvedNotes = [IO.Path]::GetFullPath($NotesFile)
if (-not (Test-Path -LiteralPath $resolvedNotes -PathType Leaf)) { throw "找不到更新说明：$resolvedNotes" }
if ($Version.StartsWith('v') -or $Version.StartsWith('V')) { $Version = $Version.Substring(1) }
if ($Tag.StartsWith('v') -or $Tag.StartsWith('V')) { $Tag = 'v' + $Tag.Substring(1) } else { $Tag = 'v' + $Tag }
if (-not $AssetName) { $AssetName = "deepal-l06-toolbox-$Version.apk" }
if (-not $AssetName.EndsWith('.apk', [StringComparison]::OrdinalIgnoreCase)) { throw "AssetName 必须以 .apk 结尾：$AssetName" }
if (-not $Title) { $Title = $Tag }
if (-not $HtmlUrl) { $HtmlUrl = "https://github.com/yukiryo/deepal-toolbox/releases/tag/$Tag" }
if (-not $OutputPath) { $OutputPath = Join-Path $projectRoot 'outputs\update.json' }
$OutputPath = [IO.Path]::GetFullPath($OutputPath)

$apkItem = Get-Item -LiteralPath $resolvedApk
$sha256 = (Get-FileHash -LiteralPath $resolvedApk -Algorithm SHA256).Hash.ToLowerInvariant()
$notes = Get-Content -LiteralPath $resolvedNotes -Raw -Encoding UTF8
$downloadUrl = "https://github.com/yukiryo/deepal-toolbox/releases/download/$Tag/$AssetName"
$manifest = [ordered]@{
    schema = 1
    tag = $Tag
    version = $Version
    title = $Title
    notes = $notes
    htmlUrl = $HtmlUrl
    assetName = $AssetName
    assetSize = $apkItem.Length
    sha256 = $sha256
    downloadUrls = @($downloadUrl)
}
$json = $manifest | ConvertTo-Json -Depth 5
[IO.File]::WriteAllText($OutputPath, $json, [Text.UTF8Encoding]::new($false))
Get-Item -LiteralPath $OutputPath | Select-Object FullName, Length
Write-Output "tag=$Tag version=$Version assetName=$AssetName size=$($apkItem.Length) sha256=$sha256"
