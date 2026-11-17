param([string]$DotnetPath='<BUILD_CACHE>\tools\dotnet\dotnet.exe')
$ErrorActionPreference='Stop'
$taskSavedRoot=[Environment]::GetEnvironmentVariable('DOTNET_ROOT','Process')
$taskSavedTelemetry=[Environment]::GetEnvironmentVariable('DOTNET_CLI_TELEMETRY_OPTOUT','Process')
$taskSavedVsTelemetry=[Environment]::GetEnvironmentVariable('VSTEL_TELEMETRY_OPTOUT','Process')
try {
    $env:DOTNET_ROOT=Split-Path $DotnetPath -Parent
    $env:DOTNET_CLI_TELEMETRY_OPTOUT='1'
    $env:VSTEL_TELEMETRY_OPTOUT='1'
    & $DotnetPath run --project (Join-Path $PSScriptRoot 'MultiAppAutoScaleTests.csproj') -c Release --nologo
    if($LASTEXITCODE -ne 0){throw "Multi-app C# tests failed with exit code $LASTEXITCODE"}
}
finally {
    [Environment]::SetEnvironmentVariable('DOTNET_ROOT',$taskSavedRoot,'Process')
    [Environment]::SetEnvironmentVariable('DOTNET_CLI_TELEMETRY_OPTOUT',$taskSavedTelemetry,'Process')
    [Environment]::SetEnvironmentVariable('VSTEL_TELEMETRY_OPTOUT',$taskSavedVsTelemetry,'Process')
}
