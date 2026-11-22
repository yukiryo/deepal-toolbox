[CmdletBinding()]
param([string]$Output = "outputs\深蓝工具箱-Android-对应源码.zip")
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$cacheRoot = Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
$staging = Join-Path $cacheRoot 'source-zip-staging-20261119'
$stagingFull = [IO.Path]::GetFullPath($staging)
$cacheFull = [IO.Path]::GetFullPath($cacheRoot).TrimEnd('\')
if (-not $stagingFull.StartsWith($cacheFull + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Unsafe source ZIP staging path'
}
if (Test-Path -LiteralPath $stagingFull) {
    Remove-Item -LiteralPath $stagingFull -Recurse -Force
}
New-Item -ItemType Directory -Force $stagingFull | Out-Null
foreach ($name in @('android', 'docs', 'scripts')) {
    Copy-Item -LiteralPath (Join-Path $projectRoot $name) `
        -Destination (Join-Path $stagingFull $name) -Recurse -Force
}
New-Item -ItemType Directory -Force (Join-Path $stagingFull 'outputs') | Out-Null
Copy-Item -LiteralPath (Join-Path $projectRoot 'outputs\深蓝工具箱-使用说明.md') `
    -Destination (Join-Path $stagingFull 'outputs') -Force
foreach ($name in @(
    'README.md',
    'AGENTS.md',
    '项目交接.md',
    'CHANGELOG.md',
    '构建.ps1',
    '.gitignore',
    '.gitattributes'
)) {
    Copy-Item -LiteralPath (Join-Path $projectRoot $name) -Destination $stagingFull -Force
}
foreach ($name in @(
    'app\build',
    'build',
    '.gradle',
    '.kotlin'
)) {
    $path = Join-Path $stagingFull "android\$name"
    if (Test-Path -LiteralPath $path) {
        Remove-Item -LiteralPath $path -Recurse -Force
    }
}
Remove-Item -LiteralPath (Join-Path $stagingFull 'android\local.properties') `
    -Force -ErrorAction SilentlyContinue
$outputPath = Join-Path $projectRoot $Output
if (Test-Path -LiteralPath $outputPath) {
    Remove-Item -LiteralPath $outputPath -Force
}
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open(
    $outputPath,
    [System.IO.Compression.ZipArchiveMode]::Create
)
try {
    foreach ($file in Get-ChildItem -LiteralPath $stagingFull -Recurse -File) {
        $basePrefix = $stagingFull.TrimEnd('\') + '\'
        $relative = $file.FullName.Substring($basePrefix.Length).Replace('\', '/')
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $archive,
            $file.FullName,
            $relative,
            [System.IO.Compression.CompressionLevel]::Optimal
        ) | Out-Null
    }
}
finally {
    $archive.Dispose()
}
Get-Item -LiteralPath $outputPath | Select-Object FullName, Length
