param()
$ErrorActionPreference = 'Stop'
$dotnetPath = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\tools\dotnet\dotnet.exe'))
$projectPath = Join-Path $PSScriptRoot 'ApkInstallStateTests.csproj'
$previousDotnetTelemetry = $env:DOTNET_CLI_TELEMETRY_OPTOUT
$previousVstelTelemetry = $env:VSTEL_TELEMETRY_OPTOUT
try {
    $env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
    $env:VSTEL_TELEMETRY_OPTOUT = '1'
    & $dotnetPath run --project $projectPath --configuration Release --no-launch-profile
    if ($LASTEXITCODE -ne 0) { throw "APK install state host tests failed with exit code $LASTEXITCODE." }
}
finally {
    $env:DOTNET_CLI_TELEMETRY_OPTOUT = $previousDotnetTelemetry
    $env:VSTEL_TELEMETRY_OPTOUT = $previousVstelTelemetry
}
