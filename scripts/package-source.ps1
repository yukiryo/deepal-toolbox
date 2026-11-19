[CmdletBinding()]
param([string]$Output = "outputs\深蓝工具箱-Android-对应源码.zip")
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$cacheRoot = Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
$staging = Join-Path $cacheRoot 'source-zip-staging-20261118'
if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Recurse -Force }
New-Item -ItemType Directory -Force -Path $staging | Out-Null
$include = @('android', 'docs', 'scripts')
foreach ($name in $include) {
    Copy-Item -LiteralPath (Join-Path $projectRoot $name) -Destination (Join-Path $staging $name) -Recurse -Force
}
New-Item -ItemType Directory -Force -Path (Join-Path $staging 'outputs') | Out-Null
Copy-Item -LiteralPath (Join-Path $projectRoot 'outputs\深蓝工具箱-使用说明.md'), (Join-Path $projectRoot 'outputs\SHA256.txt') -Destination (Join-Path $staging 'outputs') -Force
Copy-Item -LiteralPath (Join-Path $projectRoot 'README.md'), (Join-Path $projectRoot 'AGENTS.md'), (Join-Path $projectRoot '项目交接.md'), (Join-Path $projectRoot 'CHANGELOG.md'), (Join-Path $projectRoot '构建.ps1'), (Join-Path $projectRoot '.gitignore'), (Join-Path $projectRoot '.gitattributes') -Destination $staging -Force
foreach ($name in @('app\build', '.gradle', '.kotlin', 'build')) {
    $path = Join-Path $staging "android\$name"
    if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Recurse -Force }
}
Remove-Item -LiteralPath (Join-Path $staging 'android\local.properties') -Force -ErrorAction SilentlyContinue
$outputPath = Join-Path $projectRoot $Output
if (Test-Path -LiteralPath $outputPath) { Remove-Item -LiteralPath $outputPath -Force }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open($outputPath, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in Get-ChildItem -LiteralPath $staging -Recurse -File) {
        $relative = [System.IO.Path]::GetRelativePath($staging, $file.FullName).Replace('\', '/')
        if ($relative -eq 'outputs/SHA256.txt') { continue }
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $relative, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
}
finally { $archive.Dispose() }
Copy-Item -LiteralPath (Join-Path $projectRoot 'outputs/SHA256.txt') -Destination (Join-Path $staging 'outputs/SHA256.txt') -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open($outputPath, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($name in @('outputs/SHA256.txt')) {
        $existing = $archive.GetEntry($name)
        if ($existing -ne $null) { $existing.Delete() }
        $file = Join-Path $staging ($name.Replace('/', '\'))
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file, $name, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
}
finally { $archive.Dispose() }
Get-Item -LiteralPath $outputPath | Select-Object FullName, Length
