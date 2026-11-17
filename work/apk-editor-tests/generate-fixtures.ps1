$ErrorActionPreference = 'Stop'
$workspace = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$cacheRoot = Join-Path (Split-Path $workspace -Parent) 'L06-build-cache'
$sdkRoot = Join-Path $cacheRoot 'tools/android-sdk'
$aapt = Join-Path $sdkRoot 'build-tools/36.0.0/aapt2.exe'
$androidJar = Join-Path $sdkRoot 'platforms/android-36/android.jar'
$fixtures = Join-Path $PSScriptRoot 'Fixtures'
[void](New-Item -ItemType Directory -Path $fixtures -Force)
$variants = [ordered]@{
    'base' = @{ Min = '16'; Target = '28'; App = ''; Root = ''; Activities = '<activity android:name="fixture.Main" android:exported="true"/><activity android:name="fixture.Remote" android:process=":remote"/>'; Extra = '' }
    'target-implicit' = @{ Min = '16'; Target = ''; App = ''; Root = ''; Activities = '<activity android:name="fixture.Main"/>'; Extra = '' }
    'no-sdk' = @{ Min = ''; Target = ''; App = ''; Root = ''; Activities = '<activity android:name="fixture.Main"/>'; Extra = '' }
    'native-no-code' = @{ Min = '16'; Target = '28'; App = 'android:hasCode="false"'; Root = ''; Activities = '<activity android:name="android.app.NativeActivity"/>'; Extra = '' }
    'max-processes' = @{ Min = '21'; Target = '28'; App = ''; Root = ''; Activities = ((0..14 | ForEach-Object { '<activity android:name="fixture.Page' + $_ + '" android:process=":p' + $_ + '"/>' }) -join ''); Extra = '' }
    'shared-uid' = @{ Min = '21'; Target = '28'; App = ''; Root = 'android:sharedUserId="android.uid.system"'; Activities = '<activity android:name="fixture.Main"/>'; Extra = '<meta-data android:name="fixture.whitespace" android:value=" "/>' }
    'shared-process' = @{ Min = '21'; Target = '28'; App = 'android:process="com.other.shared"'; Root = ''; Activities = '<activity android:name="fixture.Main"/>'; Extra = '' }
    'authority-conflict' = @{ Min = '21'; Target = '28'; App = ''; Root = ''; Activities = '<activity android:name="fixture.Main"/>'; Extra = '<provider android:name="fixture.Provider" android:authorities="fixture.editor.deepal.dpi.p0" android:exported="false"/>' }
    'unknown-runtime' = @{ Min = '21'; Target = '28'; App = ''; Root = ''; Activities = '<activity android:name="fixture.Main"/>'; Extra = '<meta-data android:name="dev.deepal.apk.dpi.RUNTIME_VERSION" android:value="999"/>' }
    'hardened' = @{ Min = '21'; Target = '28'; App = 'android:name="com.stub.StubApp"'; Root = ''; Activities = '<activity android:name="fixture.Main"/>'; Extra = '' }
    'too-many-processes' = @{ Min = '21'; Target = '28'; App = ''; Root = ''; Activities = ((0..15 | ForEach-Object { '<activity android:name="fixture.Page' + $_ + '" android:process=":p' + $_ + '"/>' }) -join ''); Extra = '' }
}
foreach ($name in $variants.Keys) {
    $variant = $variants[$name]
    $target = if ($variant.Target) { 'android:targetSdkVersion="' + $variant.Target + '"' } else { '' }
    $sdk = if ($variant.Min) { '<uses-sdk android:minSdkVersion="' + $variant.Min + '" ' + $target + '/>' } else { '' }
    $xml = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="fixture.editor" android:versionCode="1" android:versionName="1.0" ' + $variant.Root + '>' + $sdk + '<application android:label="Fixture" ' + $variant.App + '>' + $variant.Activities + $variant.Extra + '</application></manifest>'
    $source = Join-Path $fixtures ($name + '.xml')
    [System.IO.File]::WriteAllText($source, $xml, [System.Text.UTF8Encoding]::new($false))
    & $aapt link -o (Join-Path $fixtures ($name + '.apk')) --manifest $source -I $androidJar --warn-manifest-validation
    if ($LASTEXITCODE -ne 0) { throw "AAPT2 fixture generation failed: $name" }
}
Write-Output ('Generated ' + $variants.Count + ' independent AAPT2 fixtures.')
