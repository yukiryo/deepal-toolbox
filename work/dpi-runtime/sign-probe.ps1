param(
    [string]$JavaDirectory = '<JDK_HOME>',
    [string]$AndroidSdkDirectory = (Join-Path $PSScriptRoot '..\tools\android-sdk')
)
$ErrorActionPreference = 'Stop'
$fixtureRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'fixture'))
$buildTools = [IO.Path]::GetFullPath((Join-Path $AndroidSdkDirectory 'build-tools\36.0.0'))
$qaKey = Join-Path $fixtureRoot 'qa-only.keystore'
if (-not (Test-Path -LiteralPath $qaKey)) {
    & (Join-Path $JavaDirectory 'bin\keytool.exe') -genkeypair -keystore $qaKey -storepass android -keypass android -alias dpiqa -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=Deepal DPI QA,OU=Disposable Fixture,O=Deepal,C=CN'
    if ($LASTEXITCODE -ne 0) { throw 'QA key creation failed.' }
}
$aligned = Join-Path $fixtureRoot 'probe-aligned.apk'
$signed = Join-Path $fixtureRoot 'probe.apk'
& (Join-Path $buildTools 'zipalign.exe') -f 4 (Join-Path $fixtureRoot 'probe-unsigned.apk') $aligned
if ($LASTEXITCODE -ne 0) { throw 'Probe alignment failed.' }
& (Join-Path $JavaDirectory 'bin\java.exe') -jar (Join-Path $buildTools 'lib\apksigner.jar') sign --ks $qaKey --ks-pass pass:android --key-pass pass:android --ks-key-alias dpiqa --out $signed $aligned
if ($LASTEXITCODE -ne 0) { throw 'Probe signing failed.' }
& (Join-Path $JavaDirectory 'bin\java.exe') -jar (Join-Path $buildTools 'lib\apksigner.jar') verify --verbose $signed
if ($LASTEXITCODE -ne 0) { throw 'Probe signature verification failed.' }
Get-FileHash -LiteralPath $signed -Algorithm SHA256
