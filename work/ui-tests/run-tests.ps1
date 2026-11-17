[CmdletBinding()]
param(
    [string]$Workspace = (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent),
    [ValidateSet('mutant', 'production')][string[]]$Variants = @('production'),
    [switch]$GenerateOnly
)
$ErrorActionPreference = 'Stop'
$testRoot = [IO.Path]::GetFullPath($PSScriptRoot)
$workspaceRoot = [IO.Path]::GetFullPath($Workspace)
$sourceRoot = Join-Path $workspaceRoot 'work/src'
$dotnetPath = Join-Path $workspaceRoot 'work/tools/dotnet/dotnet.exe'
$packagesPath = Join-Path $workspaceRoot 'work/nuget-packages'
$apkPath = Join-Path $workspaceRoot 'work/apk-analysis/DiPlay-0.2.22-official.apk'
$generatedRoot = Join-Path $testRoot 'generated'
$outputRoot = Join-Path $testRoot 'output'
New-Item -ItemType Directory -Path $generatedRoot, $outputRoot -Force | Out-Null

function Get-SourceFiles {
    foreach ($projectName in @('Deepal.Toolbox.App', 'Deepal.Toolbox.Core')) {
        $projectRoot = Join-Path $sourceRoot $projectName
        Get-ChildItem -LiteralPath $projectRoot -File -Recurse | Where-Object {
            $relative = [IO.Path]::GetRelativePath($projectRoot, $_.FullName)
            $relative -notmatch '^(bin|obj)[\\/]'
        }
    }
}

$sourceSnapshot = @(Get-SourceFiles | ForEach-Object {
    [ordered]@{
        path = [IO.Path]::GetRelativePath($sourceRoot, $_.FullName)
        sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
        length = $_.Length
    }
})
$sourceSnapshot | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $testRoot 'source-snapshot.json') -Encoding utf8
$runs = @()
foreach ($variant in $Variants) {
    $variantRoot = Join-Path $generatedRoot $variant
    $variantOutput = Join-Path $outputRoot $variant
    New-Item -ItemType Directory -Path $variantRoot, $variantOutput -Force | Out-Null
    foreach ($source in Get-SourceFiles) {
        $relative = [IO.Path]::GetRelativePath($sourceRoot, $source.FullName)
        $destination = Join-Path $variantRoot $relative
        New-Item -ItemType Directory -Path (Split-Path $destination -Parent) -Force | Out-Null
        Copy-Item -LiteralPath $source.FullName -Destination $destination -Force
    }
    $props = @"
<Project><PropertyGroup>
  <Nullable>enable</Nullable><ImplicitUsings>enable</ImplicitUsings><LangVersion>latest</LangVersion>
  <RestorePackagesPath>$([System.Security.SecurityElement]::Escape($packagesPath))</RestorePackagesPath>
  <Deterministic>true</Deterministic><DebugType>embedded</DebugType><NuGetAudit>false</NuGetAudit>
</PropertyGroup></Project>
"@
    $props | Set-Content -LiteralPath (Join-Path $variantRoot 'Directory.Build.props') -Encoding utf8
    $appRoot = Join-Path $variantRoot 'Deepal.Toolbox.App'
    Copy-Item -LiteralPath (Join-Path $testRoot 'App.test.cs') -Destination (Join-Path $appRoot 'App.xaml.cs') -Force
    Copy-Item -LiteralPath (Join-Path $testRoot 'RegressionHost.cs') -Destination (Join-Path $appRoot 'RegressionHost.cs') -Force
    Copy-Item -LiteralPath (Join-Path $testRoot 'TestHostExtensions.cs') -Destination (Join-Path $appRoot 'TestHostExtensions.cs') -Force
    $projectPath = Join-Path $appRoot 'Deepal.Toolbox.App.csproj'
    $projectText = [IO.File]::ReadAllText($projectPath)
    $projectText = $projectText.Replace('<AssemblyName>深蓝工具箱</AssemblyName>', '<AssemblyName>Deepal.UiComponentTests</AssemblyName>')
    $projectText = $projectText.Replace('<PublishSingleFile>true</PublishSingleFile>', '<PublishSingleFile>false</PublishSingleFile>')
    $projectText = $projectText.Replace('<EnableCompressionInSingleFile>true</EnableCompressionInSingleFile>', '<EnableCompressionInSingleFile>false</EnableCompressionInSingleFile>')
    [IO.File]::WriteAllText($projectPath, $projectText)
    if ($variant -eq 'mutant') {
        $mainPath = Join-Path $appRoot 'MainWindow.xaml.cs'
        $mainText = [IO.File]::ReadAllText($mainPath)
        $guard = '        if (closeDialogOpen) return;'
        if (($mainText.Split($guard).Count - 1) -ne 1) { throw 'Expected exactly one close-dialog guard in production source.' }
        $mainText = $mainText.Replace($guard, '        // MUTANT: only the duplicate-dialog guard is removed.')
        [IO.File]::WriteAllText($mainPath, $mainText)
    }
    if ($GenerateOnly) { continue }
    $buildLog = Join-Path $variantOutput 'build.log'
    # WinUI's XBF/PRI targets require the normal build OutDir. Copy the completed host afterwards.
    & $dotnetPath build $projectPath -c Release -p:Platform=x64 -p:RestoreIgnoreFailedSources=true --disable-build-servers -v minimal *> $buildLog
    $buildExit = $LASTEXITCODE
    if ($buildExit -ne 0) { Get-Content -LiteralPath $buildLog -Tail 70; throw "$variant host build failed: $buildExit" }
    $appOutput = Join-Path $variantOutput 'app'
    New-Item -ItemType Directory -Path $appOutput -Force | Out-Null
    $normalBin = Join-Path $appRoot 'bin/x64/Release/net10.0-windows10.0.26100.0/win-x64'
    Get-ChildItem -LiteralPath $normalBin -Force | Copy-Item -Destination $appOutput -Recurse -Force
    $resultPath = Join-Path $variantOutput 'result.json'
    foreach ($oldResult in @($resultPath, ($resultPath + '.trace.json'))) {
        if (Test-Path -LiteralPath $oldResult) { Remove-Item -LiteralPath $oldResult -Force }
    }
    $config = [ordered]@{ variant = $variant; inputPath = $apkPath; resultPath = $resultPath; sandboxPath = (Join-Path $variantOutput 'test-data') }
    $config | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $appOutput 'test-config.json') -Encoding utf8
    $testExecutable = Join-Path $appOutput 'Deepal.UiComponentTests.exe'
    $process = $null
    try {
        $process = Start-Process -FilePath $testExecutable -WorkingDirectory $appOutput -WindowStyle Hidden -PassThru
        $timedOut = -not $process.WaitForExit(45000)
        if ($timedOut) { Stop-Process -InputObject $process -Force; $process.WaitForExit(5000) | Out-Null }
        $process.Refresh()
        $hostResult = if (Test-Path -LiteralPath $resultPath) { Get-Content -LiteralPath $resultPath -Raw | ConvertFrom-Json } else { $null }
        $runs += [ordered]@{
            variant = $variant; processId = $process.Id; buildExitCode = $buildExit; processExitCode = $process.ExitCode
            timedOut = $timedOut; hasExited = $process.HasExited; result = $hostResult
        }
    }
    finally {
        if ($process -and -not $process.HasExited) {
            Stop-Process -InputObject $process -Force
            $process.WaitForExit(5000) | Out-Null
        }
    }
}

$unchanged = $true
foreach ($entry in $sourceSnapshot) {
    $path = Join-Path $sourceRoot $entry.path
    if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $entry.sha256) { $unchanged = $false }
}
$production = $runs | Where-Object variant -eq 'production'
$mutant = $runs | Where-Object variant -eq 'mutant'
$summary = [ordered]@{
    generatedAt = [DateTimeOffset]::Now.ToString('o')
    kind = 'Off-screen non-activating copied-production WinUI component host; not the released EXE desktop test'
    sourceFilesUnchanged = $unchanged
    sourceFileCount = $sourceSnapshot.Count
    closeRegressionStatus = 'not completed: first ContentDialog.ShowAsync activated own window despite Show(false)+WS_EX_NOACTIVATE; immediately hidden and test stopped; no second close or mutant close was attempted'
    closeProbeEvidence = 'output/close-containment-attempt.trace.json'
    expectedMutantFailureObserved = $false
    productionInfoBarPassed = [bool]($production.result -and $production.result.passed -and $production.result.scope -eq 'InfoBarOnly' -and $production.processExitCode -eq 0 -and -not $production.timedOut)
    allCreatedProcessesStopped = [bool](-not ($runs | Where-Object { -not $_.hasExited }))
    runs = $runs
}
$summary | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath (Join-Path $testRoot 'summary.json') -Encoding utf8
[pscustomobject]$summary | Select-Object generatedAt, sourceFilesUnchanged, productionInfoBarPassed, closeRegressionStatus, allCreatedProcessesStopped | ConvertTo-Json
if (-not $GenerateOnly -and (-not $summary.productionInfoBarPassed -or -not $summary.sourceFilesUnchanged)) { exit 1 }
