param(
    [string]$JavaSdkDirectory
)
$ErrorActionPreference = 'Stop'
$taskWork = $PSScriptRoot
$taskProjectRoot = Split-Path $taskWork -Parent
$taskCacheRoot = Join-Path (Split-Path $taskProjectRoot -Parent) 'L06-build-cache'
$taskProject = Join-Path $taskWork 'src\Deepal.Toolbox.Android\Deepal.Toolbox.Android.csproj'
$taskDotnet = Join-Path $taskCacheRoot 'tools\dotnet\dotnet.exe'
$taskAndroidSdk = Join-Path $taskCacheRoot 'tools\android-sdk'
if ([string]::IsNullOrWhiteSpace($JavaSdkDirectory)) { $JavaSdkDirectory = Join-Path $taskCacheRoot 'tools\jdk-21' }
$taskSigning = Get-Content -LiteralPath (Join-Path $taskWork 'tools\android-app-signing\signing.json') -Raw | ConvertFrom-Json
$taskKeyStore = [string]$taskSigning.KeyStore
$taskAlias = [string]$taskSigning.Alias
$env:DEEPAL_STORE_PASSWORD = $taskSigning.Password
try {
    & $taskDotnet publish $taskProject -c Release -p:AndroidSdkDirectory=$taskAndroidSdk -p:JavaSdkDirectory=$JavaSdkDirectory -p:AndroidKeyStore=True -p:AndroidSigningKeyStore=$taskKeyStore -p:AndroidSigningKeyAlias=$taskAlias -p:AndroidSigningStorePass=env:DEEPAL_STORE_PASSWORD -p:AndroidSigningKeyPass=env:DEEPAL_STORE_PASSWORD --nologo -v minimal
    exit $LASTEXITCODE
}
finally {
    Remove-Item Env:\DEEPAL_STORE_PASSWORD
}
