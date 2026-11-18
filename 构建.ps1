[CmdletBinding()]
param([ValidateSet('Windows','Android','Dpi','Tests','Preview')][string]$Target = 'Windows')
$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
$cacheRoot = Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
$dotnet = Join-Path $cacheRoot 'tools\dotnet\dotnet.exe'
$androidSdk = Join-Path $cacheRoot 'tools\android-sdk'
$javaSdk = Join-Path $cacheRoot 'tools\jdk-21'
if (-not (Test-Path -LiteralPath $dotnet)) { throw "Local .NET SDK is missing from $cacheRoot. Read docs\维护说明.md." }
$savedDotnetRoot = [Environment]::GetEnvironmentVariable('DOTNET_ROOT','Process')
$savedTelemetry = [Environment]::GetEnvironmentVariable('DOTNET_CLI_TELEMETRY_OPTOUT','Process')
$savedVsTelemetry = [Environment]::GetEnvironmentVariable('VSTEL_TELEMETRY_OPTOUT','Process')
Push-Location -LiteralPath $projectRoot
try {
    $env:DOTNET_ROOT = Split-Path $dotnet -Parent
    $env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
    $env:VSTEL_TELEMETRY_OPTOUT = '1'
    switch ($Target) {
        'Windows' {
            & $dotnet publish '.\work\src\Deepal.Toolbox.App\Deepal.Toolbox.App.csproj' -c Release -o '.\work\publish\windows-next' --nologo
        }
        'Android' {
            & '.\work\shizuku-diagnostics\build.ps1' -JavaDirectory $javaSdk -AndroidSdkDirectory $androidSdk
            if ($LASTEXITCODE -ne 0) { throw "The diagnostic logger build failed with exit code $LASTEXITCODE." }
            & '.\work\hud-lyrics-bridge\build.ps1' -JavaDirectory $javaSdk -AndroidSdkDirectory $androidSdk
            if ($LASTEXITCODE -ne 0) { throw "The HUD lyric bridge build failed with exit code $LASTEXITCODE." }
            & '.\work\shizuku-auto-scale\build.ps1' -JavaDirectory $javaSdk -AndroidSdkDirectory $androidSdk
            if ($LASTEXITCODE -ne 0) { throw "The Shizuku auto-scale bridge build failed with exit code $LASTEXITCODE." }
            & '.\work\shizuku-apk-install\build.ps1' -JavaDirectory $javaSdk -AndroidSdkDirectory $androidSdk
            if ($LASTEXITCODE -ne 0) { throw "The Shizuku APK install bridge build failed with exit code $LASTEXITCODE." }
            & '.\work\build-android.ps1' -JavaSdkDirectory $javaSdk
        }
        'Dpi' {
            & '.\work\dpi-runtime\build.ps1' -JavaDirectory $javaSdk -AndroidSdkDirectory $androidSdk
            Copy-Item -LiteralPath '.\work\dpi-runtime\runtime.dex' -Destination '.\work\src\Deepal.Toolbox.Core\Dpi\runtime.dex' -Force
            Copy-Item -LiteralPath '.\work\dpi-runtime\runtime.sha256' -Destination '.\work\src\Deepal.Toolbox.Core\Dpi\runtime.sha256' -Force
        }
        'Tests' {
            & '.\work\apk-editor-tests\generate-fixtures.ps1'
            & $dotnet run --project '.\work\apk-editor-tests\ApkEditorTests.csproj' -c Release
        }
        'Preview' {
            & '.\work\fluent-preview\run-preview.ps1' -Workspace $projectRoot -TimeoutSeconds 120
        }
    }
    if ($LASTEXITCODE -ne 0) { throw "The $Target operation failed with exit code $LASTEXITCODE." }
}
finally {
    Pop-Location
    [Environment]::SetEnvironmentVariable('DOTNET_ROOT',$savedDotnetRoot,'Process')
    [Environment]::SetEnvironmentVariable('DOTNET_CLI_TELEMETRY_OPTOUT',$savedTelemetry,'Process')
    [Environment]::SetEnvironmentVariable('VSTEL_TELEMETRY_OPTOUT',$savedVsTelemetry,'Process')
}
