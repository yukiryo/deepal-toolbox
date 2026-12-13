[CmdletBinding()]
param([string]$ApkPath, [switch]$IdentityOnly)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Get-Sha256Hex([string]$Path) {
    $stream = [System.IO.File]::OpenRead($Path)
    try {
        $sha = [System.Security.Cryptography.SHA256]::Create()
        try {
            $hash = $sha.ComputeHash($stream)
            return ([System.BitConverter]::ToString($hash) -replace '-', '').ToLowerInvariant()
        }
        finally { $sha.Dispose() }
    }
    finally { $stream.Dispose() }
}
function Invoke-Utf8Tool {
    param([string]$Exe, [string[]]$Arguments)
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Exe
    $psi.Arguments = (($Arguments | ForEach-Object {
        if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
    }) -join ' ')
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [Text.Encoding]::UTF8
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    [void]$proc.Start()
    $errTask = $proc.StandardError.ReadToEndAsync()
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $errTask.Result
    $proc.WaitForExit()
    $code = $proc.ExitCode
    $proc.Dispose()
    return [pscustomobject]@{
        ExitCode = $code
        Output = (@($stdout, $stderr) -join "`n").Trim()
    }
}

$projectRoot = Split-Path $PSScriptRoot -Parent
$cacheRoot = if ($env:DEEPAL_TOOLBOX_CACHE) {
    [IO.Path]::GetFullPath($env:DEEPAL_TOOLBOX_CACHE)
} else {
    Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
}
$javaSdk = Join-Path $cacheRoot 'tools\jdk-21'
if ((-not $env:JAVA_HOME) -or (-not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe')))) {
    $env:JAVA_HOME = $javaSdk
}
$aapt2 = Join-Path $cacheRoot 'tools\android-sdk\build-tools\36.0.0\aapt2.exe'
$apksigner = Join-Path $cacheRoot 'tools\android-sdk\build-tools\36.0.0\apksigner.bat'
if (-not (Test-Path -LiteralPath $aapt2)) { throw "缺少 aapt2：$aapt2" }
if (-not (Test-Path -LiteralPath $ApkPath)) { throw "找不到 APK：$ApkPath" }
$badgingResult = Invoke-Utf8Tool -Exe $aapt2 -Arguments @('dump', 'badging', $ApkPath)
if ($badgingResult.ExitCode -ne 0) { throw "aapt2 读取 APK 失败：$($badgingResult.Output)" }
$text = $badgingResult.Output
if ($text -cnotmatch "(?m)^package: name='dev\.deepal\.toolbox'" -or $text -match '(?m)^application-debuggable') {
    throw '只接受包名为 dev.deepal.toolbox 的非调试安装包。'
}
if (-not (Test-Path -LiteralPath $apksigner)) { throw '缺少 apksigner，无法验证发行签名。' }
$verify = & $apksigner verify --verbose --print-certs $ApkPath 2>&1
$certificate = '361c01c0b0899958b81aaea42ee2c69aa165d5355638a28d195bad71ba350aa0'
if ($LASTEXITCODE -ne 0 -or
    -not ($verify -match '^Verified using v2 scheme .*: true$') -or
    -not ($verify -match '^Verified using v3 scheme .*: true$') -or
    -not ($verify -match '^Number of signers: 1$') -or
    -not ($verify -contains "Signer #1 certificate SHA-256 digest: $certificate")) {
    throw 'APK 未通过原发行证书和 v2/v3 签名校验。'
}
'通过：dev.deepal.toolbox，原发行证书及 v2/v3 签名'
if ($IdentityOnly) { return }
$gradleText = Get-Content -Raw -Encoding UTF8 (Join-Path $projectRoot 'android\app\build.gradle.kts')
$expectedCode = [regex]::Match($gradleText, 'versionCode\s*=\s*(\d+)').Groups[1].Value
$expectedName = [regex]::Match($gradleText, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
if (-not $expectedCode -or -not $expectedName) { throw '无法从 android\app\build.gradle.kts 读取预期版本' }
$checks = [ordered]@{
    '应用名称 深蓝L06工具箱' = $text -match "application-label:'深蓝L06工具箱'"
    "versionCode $expectedCode" = $text -match "versionCode='$expectedCode'"
    "versionName $expectedName" = $text -match "versionName='$([regex]::Escape($expectedName))'"
    'minSdk 26' = $text -match "sdkVersion:'26'"
    'targetSdk 36' = $text -match "targetSdkVersion:'36'"
    '主图标' = $text -match "application:.*icon='res/[^']+\.xml'"
    '不含 Mono 运行库' = -not ($text -match 'libmonosgen|libmonodroid')
}
foreach ($item in $checks.GetEnumerator()) {
    if (-not $item.Value) { throw "APK 静态核对失败：$($item.Key)" }
    "通过：$($item.Key)"
}

# 主页媒体卡片：模板、校验值、槽位清单必须一起打进来，且模板身份保持不变。
$zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
$tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("deepal-mediacard-verify-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tempDir | Out-Null
try {
    $requiredEntries = @(
        'assets/bridge/template.apk',
        'assets/bridge/template.sha256',
        'assets/bridge/slots.json'
    )
    $entryNames = @($zip.Entries | ForEach-Object { $_.FullName })
    foreach ($name in $requiredEntries) {
        if ($entryNames -notcontains $name) { throw "APK 静态核对失败：缺少 $name" }
    }
    $templatePath = Join-Path $tempDir 'template.apk'
    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('assets/bridge/template.apk'), $templatePath, $true)
    $shaEntry = $zip.GetEntry('assets/bridge/template.sha256')
    $shaReader = New-Object System.IO.StreamReader($shaEntry.Open())
    try { $expectedTemplateSha = $shaReader.ReadToEnd().Trim().ToLowerInvariant() } finally { $shaReader.Dispose() }
    $actualTemplateSha = Get-Sha256Hex $templatePath
    if ($expectedTemplateSha -notmatch '^[0-9a-f]{64}$') { throw 'APK 静态核对失败：template.sha256 格式不正确' }
    if ($expectedTemplateSha -ne $actualTemplateSha) { throw 'APK 静态核对失败：template.apk 与 template.sha256 不一致' }
    $slotsEntry = $zip.GetEntry('assets/bridge/slots.json')
    $slotsReader = New-Object System.IO.StreamReader($slotsEntry.Open())
    try { $slotsJson = $slotsReader.ReadToEnd() | ConvertFrom-Json } finally { $slotsReader.Dispose() }
    if ($slotsJson.templatePackage -ne 'dev.deepal.medicard.bridge.tpl') { throw 'APK 静态核对失败：slots.json 模板包名不正确' }
    if ($slotsJson.authority -ne 'dev.deepal.medicard.bridge') { throw 'APK 静态核对失败：slots.json 通道标识不正确' }
    if (@($slotsJson.slots).Count -ne 26) { throw 'APK 静态核对失败：slots.json 槽位数量不是 26' }
    if (@($slotsJson.slots | Select-Object -ExpandProperty package -Unique).Count -ne 26) { throw 'APK 静态核对失败：slots.json 槽位包名重复' }
    $templateBadging = & $aapt2 dump badging $templatePath 2>&1
    if ($LASTEXITCODE -ne 0) { throw "aapt2 读取模板 APK 失败：$templateBadging" }
    $templateText = $templateBadging -join "`n"
    if ($templateText -notmatch "package: name='dev\.deepal\.medicard\.bridge\.tpl'") { throw 'APK 静态核对失败：模板包名不是 dev.deepal.medicard.bridge.tpl' }
    if ($templateText -match 'launchable-activity:') { throw 'APK 静态核对失败：模板不应有 launchable-activity' }
    $templateManifest = & $aapt2 dump xmltree --file AndroidManifest.xml $templatePath 2>&1
    if ($LASTEXITCODE -ne 0) { throw "aapt2 读取模板清单失败：$templateManifest" }
    if (-not (($templateManifest -join "`n") -match 'authorities\(0x01010018\)="dev\.deepal\.medicard\.bridge"')) {
        throw 'APK 静态核对失败：模板 Provider authority 不是 dev.deepal.medicard.bridge'
    }
    '通过：assets/bridge/template.apk 与 template.sha256 一致'
    '通过：模板包名固定、Provider authority 固定、无 launchable-activity'
    '通过：slots.json 26 个槽位与模板标识一致'

    # 包可见性：targetSdk 36 下 <queries> 没列出的包对 getPackageInfo 不可见，会导致“装完却查不到卡片来源”。
    $manifestTree = & $aapt2 dump xmltree --file AndroidManifest.xml $ApkPath 2>&1
    if ($LASTEXITCODE -ne 0) { throw "aapt2 读取 APK 清单失败：$manifestTree" }
    $treeLines = @($manifestTree | ForEach-Object { "$_" })
    $treeText = $treeLines -join "`n"
    $queriesIndex = -1
    for ($i = 0; $i -lt $treeLines.Count; $i++) {
        if ($treeLines[$i].Trim() -match '^E: queries(\s|\(|$)') { $queriesIndex = $i; break }
    }
    if ($queriesIndex -lt 0) { throw 'APK 静态核对失败：Manifest 缺少 <queries>' }
    $queriesIndent = $treeLines[$queriesIndex].Length - $treeLines[$queriesIndex].TrimStart().Length
    $declaredPackages = New-Object 'System.Collections.Generic.HashSet[string]'
    for ($i = $queriesIndex + 1; $i -lt $treeLines.Count; $i++) {
        $line = $treeLines[$i]
        if ($line.Trim().Length -eq 0) { continue }
        $indent = $line.Length - $line.TrimStart().Length
        if ($indent -le $queriesIndent) { break }
        $match = [regex]::Match($line, 'name\(0x01010003\)="([^"]+)"')
        if ($match.Success) { [void]$declaredPackages.Add($match.Groups[1].Value) }
    }
    $requiredPackages = @($slotsJson.slots | Select-Object -ExpandProperty package) + 'dev.deepal.medicard.bridge.tpl'
    foreach ($required in $requiredPackages) {
        if (-not $declaredPackages.Contains($required)) { throw "APK 静态核对失败：Manifest <queries> 缺少 $required" }
    }
    if ($treeText -match 'android\.permission\.QUERY_ALL_PACKAGES') { throw 'APK 静态核对失败：不应申请全量包可见性权限' }
    '通过：Manifest <queries> 覆盖 26 个槽位包与桥模板包（未申请 QUERY_ALL_PACKAGES）'
}
finally {
    $zip.Dispose()
    Remove-Item -LiteralPath $tempDir -Recurse -Force -ErrorAction SilentlyContinue
}
$verify | Select-String -Pattern 'Verified using|Signer #1 certificate DN|SHA-256 digest' | ForEach-Object { $_.Line }
(Get-Sha256Hex $ApkPath).ToUpperInvariant()
