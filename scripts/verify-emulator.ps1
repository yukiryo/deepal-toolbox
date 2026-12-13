<#
.SYNOPSIS
    MuMu 模拟器验收：按 L06 车机规格（2560x1440 / 1280dpi）跑一遍「装包 - 启动 - 截图 - 日志检查」。
.DESCRIPTION
    模拟器实测约束：
      - 只用 MuMuManager 的 info / control 子命令；禁用 adb / sh 子命令（它们走默认 5037）。
      - adb 固定走独立 server 端口 5041，全程不碰 5037。
      - adb 端口从 MuMuManager info 的 adb_host_ip / adb_port 读取，不硬编码。
      - 两段等待：先等 player_state=start_finished，再等 adb devices=device；
        等待期间绝不 disconnect / reconnect（实测反复重连会让设备永远回不到 device）。
      - 不发起 shutdown -> launch：launch 对运行中实例幂等，直接 launch 即可。
      - 不信 $LASTEXITCODE（adb connect 失败也返回 0、wm 永远返回 0），只认输出文本与 adb devices 状态。
      - 不使用 logcat -c（会让 MuMu 内部 adbd 离线），只读用 logcat -d -t。
      - 无论成功失败都复位 wm size / wm density 并回读确认。
.PARAMETER MuMuIndex
    模拟器实例编号，从 0 开始，默认 1（可通过环境变量 DEEPAL_TOOLBOX_CACHE / MUMU_MANAGER 覆盖工具路径）。
.PARAMETER ApkPath
    待装 APK。默认 outputs\深蓝L06工具箱-Android.apk。
.PARAMETER ReportDir
    Markdown 报告目录。默认系统临时目录。
.PARAMETER KeepInstalled
    测完是否保留已安装应用，默认 $true（保留安装与偏好，验收看到的就是用户真实状态）。
    要测完卸载用 -KeepInstalled:$false（只在 PowerShell 会话内有效；powershell -File 不能给开关赋 false）。
.PARAMETER CleanInstall
    干净安装：装包前先卸载旧安装，清空应用偏好后再全新安装。默认不走（保留现场）。
.NOTES
    退出码：0 = 全绿；1 = 某步失败（报告写明失败步骤与原始输出）；2 = 实例起不来。
#>
[CmdletBinding()]
param(
    [int]$MuMuIndex = 1,
    [string]$ApkPath = '',
    [string]$ReportDir = '',
    [int]$BootTimeoutSec = 120,
    [int]$AdbTimeoutSec = 90,
    [int]$AppStartTimeoutSec = 60,
    [switch]$KeepInstalled = $true,
    [switch]$CleanInstall
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path $PSScriptRoot -Parent
$cacheRoot = if ($env:DEEPAL_TOOLBOX_CACHE) {
    [IO.Path]::GetFullPath($env:DEEPAL_TOOLBOX_CACHE)
} else {
    Join-Path (Split-Path $projectRoot -Parent) 'L06-build-cache'
}
$script:AdbPath = Join-Path $cacheRoot 'tools\android-sdk\platform-tools\adb.exe'
$script:MuMuPath = if ($env:MUMU_MANAGER) {
    $env:MUMU_MANAGER
} elseif ($env:ProgramFiles) {
    Join-Path $env:ProgramFiles 'Netease\MuMu\nx_main\MuMuManager.exe'
} else {
    Join-Path 'C:\Program Files' 'Netease\MuMu\nx_main\MuMuManager.exe'
}
$script:AdbServerPort = 5041
$script:TargetSize = '1440x2560'
$script:TargetDensity = 1280
$script:ExpectAppDisplay = '2560x1440'
$script:PackageName = 'dev.deepal.toolbox'
$script:Serial = ''
$script:ExitCode = 1
$script:AppDisplayBefore = $null
$script:Steps = New-Object System.Collections.ArrayList
$script:Failure = $null
$script:LogScan = $null
$script:DeviceInfo = $null
$script:Screenshot = ''

if (-not $ApkPath) { $ApkPath = Join-Path $projectRoot 'outputs\深蓝L06工具箱-Android.apk' }
if (-not $ReportDir) { $ReportDir = $env:TEMP }
$ApkPath = [IO.Path]::GetFullPath($ApkPath)
$ReportDir = [IO.Path]::GetFullPath($ReportDir)
if (-not (Test-Path -LiteralPath $ReportDir)) { New-Item -ItemType Directory -Force -Path $ReportDir | Out-Null }

# adb 只连独立 server，绝不落到 5037。
$env:ANDROID_ADB_SERVER_PORT = [string]$script:AdbServerPort

function Add-Step {
    param([string]$Name, [bool]$Ok, [double]$Seconds, [string]$Detail = '')
    [void]$script:Steps.Add([pscustomobject]@{
        Name = $Name; Ok = $Ok; Seconds = $Seconds; Detail = $Detail
    })
}

function Invoke-Native {
    param([string]$Exe, [string[]]$Arguments, [switch]$AllowFail)
    # adb 与 MuMuManager 的输出都是 UTF-8；用管道捕获会按控制台代码页(GBK)解码，中文会变成乱码，
    # 也会让 stderr 变成 ErrorRecord 被 Stop 偏好当成终止错误。这里自己起进程并按 UTF-8 解码。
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
    $text = (@($stdout, $stderr) -join "`n").Trim()
    if (-not $AllowFail -and $code -ne 0) {
        throw ("{0} {1} 失败（退出码 {2}）：`n{3}" -f (Split-Path $Exe -Leaf), ($Arguments -join ' '), $code, $text)
    }
    return $text
}

function Invoke-MuMu {
    param([string[]]$Arguments)
    return Invoke-Native -Exe $script:MuMuPath -Arguments $Arguments
}

function Get-MuMuInfo {
    $text = Invoke-MuMu @('info', '-v', "$MuMuIndex")
    if (-not $text) { return $null }
    try { return ($text | ConvertFrom-Json) } catch { return $null }
}

function Invoke-Adb {
    param([string[]]$Arguments, [switch]$AllowFail)
    return Invoke-Native -Exe $script:AdbPath -Arguments $Arguments -AllowFail:$AllowFail
}

function Invoke-DeviceAdb {
    param([string[]]$Arguments, [switch]$AllowFail)
    if (-not $script:Serial) { throw '尚未确定 adb serial' }
    return Invoke-Native -Exe $script:AdbPath -Arguments (@('-s', $script:Serial) + $Arguments) -AllowFail:$AllowFail
}

function Get-Sha256 {
    param([string]$Path)
    # 不用 Get-FileHash：本机 PSModulePath 被 PS7 的模块目录占用，PS5.1 下该 cmdlet 可能不可见。
    $sha = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($Path)
    try { $hash = $sha.ComputeHash($stream) } finally { $stream.Dispose(); $sha.Dispose() }
    return ([BitConverter]::ToString($hash) -replace '-', '').ToLowerInvariant()
}

function Get-DeviceState {
    param([string]$Serial)
    $text = Invoke-Adb -Arguments @('devices') -AllowFail
    foreach ($line in ($text -split "`n")) {
        $trim = $line.Trim()
        if ($trim -match ('^' + [regex]::Escape($Serial) + '\s+(\S+)$')) { return $Matches[1] }
    }
    return 'none'
}

function Get-WmValue {
    param([string]$Kind)
    $text = Invoke-DeviceAdb -Arguments @('shell', 'wm', $Kind) -AllowFail
    return $text
}

function Get-Physical {
    param([string]$Text, [string]$Label)
    # 有些字段是 `Physical size: 1080x1920`，dumpsys 里是 `cur=2560x1440`，两种分隔符都要认。
    $m = [regex]::Match($Text, $Label + '[:=]\s*(\S+)')
    if ($m.Success) { return $m.Groups[1].Value }
    return ''
}

# ---------------------------------------------------------------- 主流程
try {
    # 1) 预检：工具与 APK
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $preflight = New-Object System.Collections.ArrayList
    if (-not (Test-Path -LiteralPath $script:AdbPath)) { [void]$preflight.Add("缺少 adb：$($script:AdbPath)") }
    if (-not (Test-Path -LiteralPath $script:MuMuPath)) { [void]$preflight.Add("缺少 MuMuManager：$($script:MuMuPath)") }
    if (-not (Test-Path -LiteralPath $ApkPath)) { [void]$preflight.Add("找不到 APK：$ApkPath") }
    if ($preflight.Count -eq 0) {
        try {
            & (Join-Path $PSScriptRoot 'verify-android.ps1') -ApkPath $ApkPath -IdentityOnly | Out-Null
        } catch {
            [void]$preflight.Add($_.Exception.Message)
        }
    }
    $sw.Stop()
    if ($preflight.Count -gt 0) {
        Add-Step '预检（adb / MuMuManager / APK）' $false $sw.Elapsed.TotalSeconds ($preflight -join '；')
        throw ($preflight -join '；')
    }
    $apkItem = Get-Item -LiteralPath $ApkPath
    Add-Step '预检（adb / MuMuManager / APK）' $true $sw.Elapsed.TotalSeconds ("APK {0:N2} MB" -f ($apkItem.Length / 1MB))

    # 2) 启动实例（幂等，不 shutdown）
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
        $launchText = Invoke-MuMu @('control', '-v', "$MuMuIndex", 'launch')
        $launchJson = $null
        try { $launchJson = ($launchText | ConvertFrom-Json) } catch { }
        if ($null -eq $launchJson -or "$($launchJson.errcode)" -ne '0') {
            throw ("MuMu launch 返回异常：{0}" -f $launchText)
        }
    } catch {
        $sw.Stop()
        Add-Step '启动 MuMu 实例' $false $sw.Elapsed.TotalSeconds $_.Exception.Message
        $script:ExitCode = 2
        throw
    }
    $sw.Stop()
    Add-Step '启动 MuMu 实例' $true $sw.Elapsed.TotalSeconds ($launchText -replace "`n", ' ')

    # 3) 第一段等待：player_state=start_finished，同时拿到 adb 端口
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $info = $null
    $booted = $false
    $deadline = (Get-Date).AddSeconds($BootTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $info = Get-MuMuInfo
        if ($null -ne $info -and "$($info.is_android_started)" -eq 'True' -and "$($info.player_state)" -eq 'start_finished') {
            $booted = $true
            break
        }
        Start-Sleep -Seconds 2
    }
    $sw.Stop()
    if (-not $booted) {
        Add-Step "等待实例启动（player_state=start_finished，${BootTimeoutSec}s 上限）" $false $sw.Elapsed.TotalSeconds '超时；最后一份 info 见报告附录'
        $script:ExitCode = 2
        throw ("实例在 ${BootTimeoutSec}s 内没有进入 start_finished")
    }
    # 停机时 JSON 没有 adb_port / player_state 这两个键，这里必须空值兜底。
    $adbHost = '127.0.0.1'
    if ($info.PSObject.Properties.Name -contains 'adb_host_ip' -and $info.adb_host_ip) { $adbHost = [string]$info.adb_host_ip }
    $adbPort = 0
    if ($info.PSObject.Properties.Name -contains 'adb_port' -and $info.adb_port) { $adbPort = [int]$info.adb_port }
    if ($adbPort -le 0) {
        Add-Step '等待实例启动（player_state=start_finished）' $false $sw.Elapsed.TotalSeconds 'info 未提供 adb_port，无法确定连接端口'
        $script:ExitCode = 2
        throw 'MuMuManager info 未返回 adb_port'
    }
    $script:Serial = "${adbHost}:${adbPort}"
    Add-Step '等待实例启动（player_state=start_finished）' $true $sw.Elapsed.TotalSeconds ("serial=" + $script:Serial)

    # 4) 连接 + 第二段等待：adb devices 到 device（只 connect 一次，之后只轮询）
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $connectText = Invoke-Adb -Arguments @('connect', $script:Serial) -AllowFail
    $online = $false
    $state = 'none'
    $deadline = (Get-Date).AddSeconds($AdbTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $state = Get-DeviceState -Serial $script:Serial
        if ($state -eq 'device') { $online = $true; break }
        Start-Sleep -Seconds 1
    }
    $sw.Stop()
    if (-not $online) {
        Add-Step "等待 adb online（${AdbTimeoutSec}s 上限，期间不重连）" $false $sw.Elapsed.TotalSeconds ("超时；最后状态 $state。如需人工处理：adb -P $($script:AdbServerPort) disconnect $($script:Serial)")
        $script:ExitCode = 2
        throw ("adb 在 ${AdbTimeoutSec}s 内没有连上 $($script:Serial)（状态 $state）")
    }
    Add-Step '连接 adb 并等到 device' $true $sw.Elapsed.TotalSeconds ("connect: " + ($connectText -replace "`n", ' '))

    # 5) 读设备信息 + 记录 wm 原值
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $props = @{}
    foreach ($key in @('ro.product.model', 'ro.product.brand', 'ro.build.version.release', 'ro.build.version.sdk', 'ro.product.cpu.abi')) {
        $props[$key] = (Invoke-DeviceAdb -Arguments @('shell', 'getprop', $key) -AllowFail).Trim()
    }
    $wmSizeBefore = Get-WmValue -Kind 'size'
    $wmDensityBefore = Get-WmValue -Kind 'density'
    $origSize = Get-Physical -Text $wmSizeBefore -Label 'Physical size'
    $origDensity = Get-Physical -Text $wmDensityBefore -Label 'Physical density'
    $script:AppDisplayBefore = Get-Physical -Text (Invoke-DeviceAdb -Arguments @('shell', 'dumpsys', 'window', 'displays') -AllowFail) -Label 'cur'
    $sw.Stop()
    $script:DeviceInfo = [pscustomobject]@{
        Serial = $script:Serial
        Model = $props['ro.product.model']
        Brand = $props['ro.product.brand']
        Release = $props['ro.build.version.release']
        Sdk = $props['ro.build.version.sdk']
        Abi = $props['ro.product.cpu.abi']
        OriginalSize = $origSize
        OriginalDensity = $origDensity
    }
    Add-Step '读取设备信息与 wm 原值' $true $sw.Elapsed.TotalSeconds ("{0} / Android {1} (API {2}) / 原值 {3}@{4}dpi" -f $props['ro.product.model'], $props['ro.build.version.release'], $props['ro.build.version.sdk'], $origSize, $origDensity)

    # 6) 干净安装前先卸载旧安装（-CleanInstall）：会清空应用偏好
    if ($CleanInstall) {
        $sw = [Diagnostics.Stopwatch]::StartNew()
        $delText = Invoke-DeviceAdb -Arguments @('uninstall', $script:PackageName) -AllowFail
        $sw.Stop()
        $delOk = ($delText -match 'Success') -or ($delText -match 'not installed')
        Add-Step '干净安装：卸载旧安装（-CleanInstall）' $delOk $sw.Elapsed.TotalSeconds ($delText -replace "`n", ' ')
        if (-not $delOk) { throw ("-CleanInstall 卸载失败：`n$delText") }
    }

    # 7) 装包
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $installText = Invoke-DeviceAdb -Arguments @('install', '-r', $ApkPath) -AllowFail
    $sw.Stop()
    if ($installText -notmatch '(?m)^Success' -or $installText -match 'Failure') {
        $hint = ''
        if ($installText -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') {
            $hint = "（已安装的是另一种签名，例如 debug 与正式包混装；先 adb uninstall $($script:PackageName)）"
        }
        Add-Step '安装 APK' $false $sw.Elapsed.TotalSeconds (($installText -replace "`n", ' ') + $hint)
        throw ("adb install 未成功$hint：`n$installText")
    }
    Add-Step '安装 APK' $true $sw.Elapsed.TotalSeconds (($installText -replace "`n", ' ') + '；' + ("{0:N2} MB" -f ($apkItem.Length / 1MB)))

    # 8) 切车机规格（wm size / wm density），断言 Override 与 dumpsys 的 cur 同时成立
    $sw = [Diagnostics.Stopwatch]::StartNew()
    [void](Invoke-DeviceAdb -Arguments @('shell', 'wm', 'size', $script:TargetSize) -AllowFail)
    [void](Invoke-DeviceAdb -Arguments @('shell', 'wm', 'density', [string]$script:TargetDensity) -AllowFail)
    $wmSizeAfter = Get-WmValue -Kind 'size'
    $wmDensityAfter = Get-WmValue -Kind 'density'
    $displaysText = Invoke-DeviceAdb -Arguments @('shell', 'dumpsys', 'window', 'displays') -AllowFail
    $sw.Stop()
    $overrideSizeOk = $wmSizeAfter -match ('Override size:\s*' + [regex]::Escape($script:TargetSize))
    $overrideDensityOk = $wmDensityAfter -match ('Override density:\s*' + [regex]::Escape([string]$script:TargetDensity))
    $baseOk = $displaysText -match ('base=' + [regex]::Escape($script:TargetSize) + '\s+' + [regex]::Escape([string]$script:TargetDensity) + 'dpi')
    $curOk = $displaysText -match ('cur=' + [regex]::Escape($script:ExpectAppDisplay) + '\b')
    $curActual = Get-Physical -Text $displaysText -Label 'cur'
    if (-not ($overrideSizeOk -and $overrideDensityOk -and $baseOk -and $curOk)) {
        Add-Step '切换车机规格（wm size/density）' $false $sw.Elapsed.TotalSeconds ("Override写入了={0}/{1}；dumpsys base命中={2}；cur={3}（期望 {4}）" -f $overrideSizeOk, $overrideDensityOk, $baseOk, $curActual, $script:ExpectAppDisplay)
        throw ("wm 规格未真正生效：cur=$curActual")
    }
    Add-Step '切换车机规格（wm size/density）' $true $sw.Elapsed.TotalSeconds ("Override {0}@{1}dpi；app 实际 {2}" -f $script:TargetSize, $script:TargetDensity, $curActual)

    # 9) 启动应用（am start -W）
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $component = $script:PackageName + '/.MainActivity'
    $resolved = Invoke-DeviceAdb -Arguments @('shell', 'cmd', 'package', 'resolve-activity', '--brief', $script:PackageName) -AllowFail
    $resolvedLine = ($resolved -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '/\.' } | Select-Object -Last 1)
    if ($resolvedLine) { $component = $resolvedLine }
    [void](Invoke-DeviceAdb -Arguments @('shell', 'am', 'force-stop', $script:PackageName) -AllowFail)
    $startText = Invoke-DeviceAdb -Arguments @('shell', 'am', 'start', '-W', '-n', $component) -AllowFail
    $startOk = $startText -match 'Status:\s*ok'
    $totalTime = ''
    $m = [regex]::Match($startText, 'TotalTime:\s*(\d+)')
    if ($m.Success) { $totalTime = $m.Groups[1].Value + 'ms' }
    $alive = $false
    $deadline = (Get-Date).AddSeconds($AppStartTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $pidText = (Invoke-DeviceAdb -Arguments @('shell', 'pidof', $script:PackageName) -AllowFail).Trim()
        if ($pidText) { $alive = $true; break }
        Start-Sleep -Seconds 1
    }
    $sw.Stop()
    if (-not ($startOk -and $alive)) {
        Add-Step '启动应用（am start -W）' $false $sw.Elapsed.TotalSeconds ($startText -replace "`n", ' ')
        throw ("应用启动失败或进程不在：$startText")
    }
    Add-Step '启动应用（am start -W）' $true $sw.Elapsed.TotalSeconds ("{0}；TotalTime {1}；pid {2}" -f $component, $totalTime, $pidText)

    # 10) 截图（先等界面稳定，避免截到启动帧）
    $sw = [Diagnostics.Stopwatch]::StartNew()
    Start-Sleep -Seconds 3
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $shotPath = Join-Path $ReportDir ("deepal-emu-{0}-{1}.png" -f $MuMuIndex, $stamp)
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $script:AdbPath
    $psi.Arguments = ('-s ' + $script:Serial + ' exec-out screencap -p')
    $psi.RedirectStandardOutput = $true
    $psi.UseShellExecute = $false
    $proc = [System.Diagnostics.Process]::Start($psi)
    $fs = [IO.File]::Create($shotPath)
    try { $proc.StandardOutput.BaseStream.CopyTo($fs) } finally { $fs.Dispose() }
    $proc.WaitForExit()
    $sw.Stop()
    $script:Screenshot = $shotPath
    $shotItem = Get-Item -LiteralPath $shotPath -ErrorAction SilentlyContinue
    if (-not $shotItem -or $shotItem.Length -lt 1024) {
        Add-Step '截图' $false $sw.Elapsed.TotalSeconds '截图文件为空或不存在'
        throw '截图失败'
    }
    $bytes = [IO.File]::ReadAllBytes($shotPath)
    $isPng = ($bytes.Length -gt 24 -and $bytes[0] -eq 0x89 -and $bytes[1] -eq 0x50 -and $bytes[2] -eq 0x4E -and $bytes[3] -eq 0x47)
    $imgW = 0; $imgH = 0
    if ($isPng) {
        $imgW = [int]$bytes[16] * 16777216 + [int]$bytes[17] * 65536 + [int]$bytes[18] * 256 + [int]$bytes[19]
        $imgH = [int]$bytes[20] * 16777216 + [int]$bytes[21] * 65536 + [int]$bytes[22] * 256 + [int]$bytes[23]
    }
    $expectW, $expectH = ($script:ExpectAppDisplay -split 'x')
    if (-not $isPng -or $imgW -ne [int]$expectW -or $imgH -ne [int]$expectH) {
        Add-Step '截图' $false $sw.Elapsed.TotalSeconds ("PNG={0}，尺寸 {1}x{2}（期望 {3}）" -f $isPng, $imgW, $imgH, $script:ExpectAppDisplay)
        throw '截图尺寸与车机规格不一致'
    }
    Add-Step '截图' $true $sw.Elapsed.TotalSeconds ("{0}x{1}，{2:N0} 字节" -f $imgW, $imgH, $shotItem.Length)

    # 11) 日志扫描（不执行 logcat -c）
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $logText = Invoke-DeviceAdb -Arguments @('logcat', '-d', '-t', '400') -AllowFail
    $logLines = @($logText -split "`n" | Where-Object { $_ })
    $fatalLines = @($logLines | Where-Object { $_ -match 'FATAL EXCEPTION' })
    $runtimeLines = @($logLines | Where-Object { $_ -match 'AndroidRuntime' })
    $appLines = @($logLines | Where-Object { $_ -match [regex]::Escape($script:PackageName) })
    $alarmLines = @($logLines | Where-Object { $_ -match 'AlarmManager' -and $_ -match 'exact alarms' })
    $houdiniLines = @($logLines | Where-Object { $_ -match 'libnb|houdini|native_bridge' })
    $sw.Stop()
    $script:LogScan = [pscustomobject]@{
        Total = $logLines.Count
        Fatal = $fatalLines
        Runtime = $runtimeLines
        App = $appLines
        Alarm = $alarmLines
        Houdini = $houdiniLines
    }
    if ($fatalLines.Count -gt 0) {
        Add-Step '扫描 logcat（crash 判定）' $false $sw.Elapsed.TotalSeconds ("命中 FATAL EXCEPTION {0} 条" -f $fatalLines.Count)
        throw 'logcat 中存在 FATAL EXCEPTION'
    }
    Add-Step '扫描 logcat（crash 判定）' $true $sw.Elapsed.TotalSeconds ("{0} 行；FATAL 0 条；AndroidRuntime {1} 条；应用相关 {2} 条" -f $logLines.Count, $runtimeLines.Count, $appLines.Count)
}
catch {
    $script:Failure = $_.Exception.Message
}
finally {
    # 复位：无论成功失败都执行
    $resetDetail = ''
    $resetOk = $false
    $sw = [Diagnostics.Stopwatch]::StartNew()
    if ($script:Serial) {
        try {
            [void](Invoke-DeviceAdb -Arguments @('shell', 'wm', 'size', 'reset') -AllowFail)
            [void](Invoke-DeviceAdb -Arguments @('shell', 'wm', 'density', 'reset') -AllowFail)
            $sizeAfter = Get-WmValue -Kind 'size'
            $densityAfter = Get-WmValue -Kind 'density'
            $restoredSize = Get-Physical -Text $sizeAfter -Label 'Physical size'
            $restoredDensity = Get-Physical -Text $densityAfter -Label 'Physical density'
            $resetOk = ($sizeAfter -notmatch 'Override') -and ($densityAfter -notmatch 'Override')
            if ($script:DeviceInfo) {
                $resetOk = $resetOk -and ($restoredSize -eq $script:DeviceInfo.OriginalSize) -and ($restoredDensity -eq $script:DeviceInfo.OriginalDensity)
            }
            $resetDetail = "wm size/density 已复位：{0}@{1}dpi（Override 已清除={2}）" -f $restoredSize, $restoredDensity, ($sizeAfter -notmatch 'Override')
        } catch {
            $resetDetail = '复位失败：' + $_.Exception.Message
        }
    } else {
        $resetDetail = '未建立设备连接，无需复位'
        $resetOk = $true
    }
    $sw.Stop()
    Add-Step '复位 wm size / wm density' $resetOk $sw.Elapsed.TotalSeconds $resetDetail

    if ($script:Serial) {
        $uninstallDetail = ''
        $uninstallOk = $true
        $sw = [Diagnostics.Stopwatch]::StartNew()
        if ($KeepInstalled) {
            $pkgText = Invoke-DeviceAdb -Arguments @('shell', 'pm', 'list', 'packages', $script:PackageName) -AllowFail
            $uninstallOk = $pkgText -match [regex]::Escape($script:PackageName)
            $uninstallDetail = '按 -KeepInstalled 保留安装与偏好；已安装=' + $uninstallOk
        } else {
            $del = Invoke-DeviceAdb -Arguments @('uninstall', $script:PackageName) -AllowFail
            $uninstallOk = $del -match 'Success'
            $uninstallDetail = ($del -replace "`n", ' ')
        }
        $sw.Stop()
        Add-Step '确认安装保留 / 卸载' $uninstallOk $sw.Elapsed.TotalSeconds $uninstallDetail
    }

    if ($script:ExitCode -eq 2 -and -not $script:Failure) { $script:Failure = '实例未就绪' }
    if ($script:Failure -and $script:ExitCode -ne 2) { $script:ExitCode = 1 }
}

# ---------------------------------------------------------------- 报告
$reportPath = Join-Path $ReportDir ("deepal-verify-emulator-{0}.md" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
$allOk = ($script:Steps | Where-Object { -not $_.Ok }).Count -eq 0 -and -not $script:Failure
$policyInstall = if ($CleanInstall) { '干净安装（-CleanInstall：装前已卸载旧安装，应用偏好被清空）' } else { '沿用模拟器上已装的版本与偏好（保留现场）' }
$policyAfter = if ($KeepInstalled) { '测完保留安装' } else { '测完卸载' }
$policyText = $policyInstall + '；' + $policyAfter
$lines = New-Object System.Collections.ArrayList
[void]$lines.Add('# MuMu 模拟器验收报告')
[void]$lines.Add('')
[void]$lines.Add(('- 时间：{0}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss')))
[void]$lines.Add(('- 结论：**{0}**' -f $(if ($allOk) { '全绿' } else { '未通过（退出码 ' + $script:ExitCode + '）' })))
if ($script:Failure) { [void]$lines.Add(('- 失败原因：{0}' -f $script:Failure)) }
if (-not $allOk -and $script:ExitCode -eq 0) { $script:ExitCode = 1 }
$apkExists = Test-Path -LiteralPath $ApkPath
$apkBytes = if ($apkExists) { (Get-Item -LiteralPath $ApkPath).Length } else { 0 }
$apkHash = '（文件不存在）'
if ($apkExists) { try { $apkHash = Get-Sha256 -Path $ApkPath } catch { $apkHash = '（计算失败）' } }
[void]$lines.Add(('- APK：`{0}`（{1:N2} MB，SHA256 {2}）' -f $ApkPath, ($apkBytes / 1MB), $apkHash))
[void]$lines.Add(('- MuMu 实例：index {0}（`{1}`）' -f $MuMuIndex, $script:Serial))
[void]$lines.Add(('- 现场策略：**{0}**' -f $policyText))
[void]$lines.Add('')
[void]$lines.Add('- 截图说明：布局与「界面大小」等应用偏好相关，跨报告对比截面前先核对上一行的现场策略。')
[void]$lines.Add('')
[void]$lines.Add('## 设备信息')
[void]$lines.Add('')
if ($script:DeviceInfo) {
    [void]$lines.Add(('- 设备行：`{0} | {1} ({2}) | Android {3} (API {4}) | {5}@{6}dpi（物理 {7}）| abi {8}`' -f `
        $script:DeviceInfo.Serial, $script:DeviceInfo.Model, $script:DeviceInfo.Brand, `
        $script:DeviceInfo.Release, $script:DeviceInfo.Sdk, $script:ExpectAppDisplay, $script:TargetDensity, `
        $script:DeviceInfo.OriginalSize, $script:DeviceInfo.Abi))
} else {
    [void]$lines.Add('- 未能读取设备信息（未建立连接）')
}
[void]$lines.Add('')
[void]$lines.Add('## 步骤结果')
[void]$lines.Add('')
[void]$lines.Add('| 步骤 | 结果 | 耗时 | 备注 |')
[void]$lines.Add('|---|---|---|---|')
$totalSeconds = 0
foreach ($step in $script:Steps) {
    $totalSeconds += $step.Seconds
    $mark = if ($step.Ok) { '通过' } else { '**失败**' }
    $detail = ($step.Detail -replace '\|', '\|' -replace "`n", ' ')
    if ($detail.Length -gt 400) { $detail = $detail.Substring(0, 400) + '…' }
    [void]$lines.Add(('| {0} | {1} | {2:N2}s | {3} |' -f $step.Name, $mark, $step.Seconds, $detail))
}
[void]$lines.Add('')
[void]$lines.Add(('- 步骤耗时合计：{0:N2}s' -f $totalSeconds))
[void]$lines.Add('')
[void]$lines.Add('## 截图')
[void]$lines.Add('')
if ($script:Screenshot -and (Test-Path -LiteralPath $script:Screenshot)) {
    [void]$lines.Add(('- `{0}`' -f $script:Screenshot))
} else {
    [void]$lines.Add('- 未生成截图')
}
[void]$lines.Add('')
[void]$lines.Add('## logcat 结论')
[void]$lines.Add('')
if ($script:LogScan) {
    if ($script:LogScan.Fatal.Count -gt 0) {
        [void]$lines.Add(('- **存在 FATAL EXCEPTION（{0} 条）**：' -f $script:LogScan.Fatal.Count))
        foreach ($l in $script:LogScan.Fatal) { [void]$lines.Add('  - `' + ($l -replace '`', "'") + '`') }
    } else {
        [void]$lines.Add('- 无崩溃：`FATAL EXCEPTION` 0 条。')
    }
    [void]$lines.Add(('- 扫描范围：`logcat -d -t 400`，共 {0} 行；`AndroidRuntime` 命中 {1} 条；应用相关 {2} 条。' -f $script:LogScan.Total, $script:LogScan.Runtime.Count, $script:LogScan.App.Count))
    if ($script:LogScan.Runtime.Count -gt 0) {
        [void]$lines.Add('- `AndroidRuntime` 命中明细（不一定代表崩溃）：')
        foreach ($l in ($script:LogScan.Runtime | Select-Object -First 10)) { [void]$lines.Add('  - `' + ($l -replace '`', "'") + '`') }
    }
} else {
    [void]$lines.Add('- 未执行日志扫描（流程在之前失败）')
}
[void]$lines.Add('')
[void]$lines.Add('## 本结论的适用边界')
[void]$lines.Add('')
[void]$lines.Add('- **精确闹钟限制**：Android 15 会给应用 `AlarmManager: ... lost permission to set exact alarms!`，会影响「后台与开机」类定时行为的结论，不能当成 L06 实车行为。')
[void]$lines.Add('- **ARM 翻译层**：APK 带 arm64 native 库，在 x86_64 模拟器上经 `libhoudini` / `native_bridge` 转译运行；渲染与功能结论可用，性能与时序结论不可用。')
[void]$lines.Add('- **覆盖范围**：本脚本只验证「装包 / 启动 / 车机规格 / 截图 / 无崩溃」五项，不代表本机 ADB 静默安装、ADB 远程配对、HUD DSI、开机恢复已通过。')
[void]$lines.Add('- **实车未验**：模拟器通过不等于 L06 实车通过。')
if ($script:LogScan) {
    [void]$lines.Add('')
    [void]$lines.Add('### 本次实际抓到的边界噪声')
    [void]$lines.Add('')
    if ($script:LogScan.Alarm.Count -gt 0) {
        foreach ($l in ($script:LogScan.Alarm | Select-Object -First 3)) { [void]$lines.Add('- `' + ($l -replace '`', "'") + '`') }
    } else {
        [void]$lines.Add('- 未抓到 AlarmManager 精确闹钟告警')
    }
    if ($script:LogScan.Houdini.Count -gt 0) {
        [void]$lines.Add(('- 抓到 {0} 条 ARM 翻译层相关行（示例：`{1}`）' -f $script:LogScan.Houdini.Count, ($script:LogScan.Houdini[0] -replace '`', "'")))
    } else {
        [void]$lines.Add('- 未抓到 ARM 翻译层相关行')
    }
}
[void]$lines.Add('')
[void]$lines.Add('## 附录：MuMuManager info 快照')
[void]$lines.Add('')
[void]$lines.Add('```json')
$snapshot = ''
try { $snapshot = Invoke-MuMu @('info', '-v', "$MuMuIndex") } catch { $snapshot = '（读取失败）' }
[void]$lines.Add($snapshot)
[void]$lines.Add('```')
try {
    $lines -join "`n" | Set-Content -LiteralPath $reportPath -Encoding UTF8
} catch {
    Write-Warning ('报告写入失败：' + $_.Exception.Message)
    $reportPath = ''
}

Write-Host ''
Write-Host '================ MuMu 模拟器验收 ================'
foreach ($step in $script:Steps) {
    $mark = if ($step.Ok) { '[通过]' } else { '[失败]' }
    Write-Host ('{0} {1}  ({2:N2}s)' -f $mark, $step.Name, $step.Seconds)
    if (-not $step.Ok -and $step.Detail) { Write-Host ('        ' + $step.Detail) }
}
Write-Host '------------------------------------------------'
if ($script:Screenshot -and (Test-Path -LiteralPath $script:Screenshot)) {
    Write-Host ('截图：' + $script:Screenshot)
}
Write-Host ('报告：' + $reportPath)
Write-Host ('现场策略：' + $policyText)
if ($allOk) {
    Write-Host '结论：全绿'
} else {
    Write-Host ('结论：未通过 - ' + $script:Failure)
}
Write-Host '================================================'

if ($allOk) { exit 0 }
exit $script:ExitCode
