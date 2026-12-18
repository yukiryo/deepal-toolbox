[CmdletBinding()]
param([string]$Output = "outputs\深蓝L06工具箱-Android-对应源码.zip")
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$stagingRoot = Join-Path ([IO.Path]::GetTempPath()) 'DeepalToolboxSource'
$staging = Join-Path $stagingRoot ('staging-' + [guid]::NewGuid().ToString('N'))
$stagingFull = [IO.Path]::GetFullPath($staging)
New-Item -ItemType Directory -Force $stagingRoot | Out-Null
$stagingRootFull = [IO.Path]::GetFullPath($stagingRoot).TrimEnd('\')
if (-not $stagingFull.StartsWith($stagingRootFull + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Unsafe source ZIP staging path'
}
New-Item -ItemType Directory -Force $stagingFull | Out-Null
$partialPath = $null
try {
# 只复制 Git 跟踪的公开源码目录文件，包含工作区中本轮已修改的打包规则。
$trackedPaths = & git -C $projectRoot -c core.quotepath=false ls-files -- android scripts THIRD_PARTY_NOTICES .github docs/screenshots
if ($LASTEXITCODE -ne 0) { throw "无法读取公开源码文件清单，退出码 $LASTEXITCODE。" }
foreach ($relativePath in $trackedPaths) {
    $sourcePath = Join-Path $projectRoot $relativePath
    if (-not (Test-Path -LiteralPath $sourcePath -PathType Leaf)) { continue }
    $destinationPath = Join-Path $stagingFull $relativePath
    $destinationDirectory = Split-Path -Parent $destinationPath
    New-Item -ItemType Directory -Force $destinationDirectory | Out-Null
    Copy-Item -LiteralPath $sourcePath -Destination $destinationPath -Force
}
New-Item -ItemType Directory -Force (Join-Path $stagingFull 'outputs') | Out-Null
Copy-Item -LiteralPath (Join-Path $projectRoot 'outputs\深蓝L06工具箱-使用说明.md') `
    -Destination (Join-Path $stagingFull 'outputs') -Force
foreach ($name in @('README.md', 'PRERELEASE.md', 'CHANGELOG.md', 'LICENSE', '构建.ps1', '.gitignore', '.gitattributes', 'proxy-nodes.json')) {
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
$outputPath = if ([IO.Path]::IsPathRooted($Output)) {
    [IO.Path]::GetFullPath($Output)
} else {
    Join-Path $projectRoot $Output
}
$outputDirectory = Split-Path -Parent $outputPath
if (-not (Test-Path -LiteralPath $outputDirectory -PathType Container)) {
    throw "输出目录不存在：$outputDirectory"
}
$partialPath = $outputPath + '.partial-' + [guid]::NewGuid().ToString('N')
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open(
    $partialPath,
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
$partialItem = Get-Item -LiteralPath $partialPath
if ($partialItem.Length -eq 0) { throw '源码 ZIP 为空，保留原输出文件。' }
Move-Item -LiteralPath $partialPath -Destination $outputPath -Force
Get-Item -LiteralPath $outputPath | Select-Object FullName, Length
}
finally {
    if (Test-Path -LiteralPath $stagingFull) {
        Remove-Item -LiteralPath $stagingFull -Recurse -Force
    }
    if ($partialPath -and (Test-Path -LiteralPath $partialPath)) {
        Remove-Item -LiteralPath $partialPath -Force
    }
    if ((Test-Path -LiteralPath $stagingRoot -PathType Container) -and
        [IO.Directory]::GetFileSystemEntries($stagingRoot).Length -eq 0) {
        [IO.Directory]::Delete($stagingRoot, $false)
    }
}
