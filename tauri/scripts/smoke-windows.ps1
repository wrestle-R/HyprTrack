param(
    [Parameter(Mandatory)]
    [string] $Installer
)

$ErrorActionPreference = 'Stop'
$installerPath = (Resolve-Path -LiteralPath $Installer).Path
$installRoot = Join-Path $env:LOCALAPPDATA 'HyprTrack Desktop'
$desktop = Join-Path $installRoot 'hyprtrack-desktop.exe'
$connect = Join-Path $installRoot 'hyprtrack-connect.exe'
$connectDir = Join-Path $env:LOCALAPPDATA 'HyprTrackConnect'
$connectPid = Join-Path $connectDir 'service.pid'
$connectPort = Join-Path $connectDir 'port'
$connectCommand = '"' + $connect + '" serve'
$recorder = Join-Path $installRoot 'collector/hyprtrack-recorder.exe'
$schema = Join-Path $installRoot 'collector/_internal/network-schema.sql'
$uninstaller = Join-Path $installRoot 'uninstall.exe'
$db = Join-Path $env:LOCALAPPDATA 'com.hyprtrack.desktop/hyprtrack.db'
$runKey = 'HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Run'
$runName = 'HyprTrack Recorder'
$menu = Join-Path ([Environment]::GetFolderPath('Programs')) 'HyprTrack Desktop.lnk'

# Process.MainWindowHandle can become zero for both a hidden and a destroyed
# window. Keep the original HWND and check its state directly instead.
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class DashboardWindow {
    [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr hwnd);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hwnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern IntPtr FindWindow(string className, IntPtr title);
}
'@

function Get-RunCommand {
    [Microsoft.Win32.Registry]::GetValue($runKey, $runName, $null)
}

function Get-ConnectCommand {
    [Microsoft.Win32.Registry]::GetValue($runKey, 'HyprTrack Connect', $null)
}

function Get-ConnectProcess([string] $Path = $connect) {
    Get-Process -Name 'hyprtrack-connect' -ErrorAction SilentlyContinue |
        Where-Object Path -eq $Path
}

function Wait-ConnectReady([string] $Path) {
    Wait-For 'one silent service with a published PID and port' {
        $service = @(Get-ConnectProcess $Path)
        $service.Count -eq 1 -and $service[0].MainWindowHandle -eq [IntPtr]::Zero -and
            (Test-Path -LiteralPath $connectPid) -and (Test-Path -LiteralPath $connectPort) -and
            [IO.File]::ReadAllText($connectPid) -eq [string]$service[0].Id
    }
}

function Start-InstalledConnect {
    if (!(Get-ConnectProcess)) {
        Start-Process -FilePath $connect -ArgumentList 'dashboard'
    }
    Wait-ConnectReady $connect
    $service = Get-ConnectProcess
    # Keep a handle so ExitCode remains available after the installer returns.
    $null = $service.Handle
    return $service
}

function Assert-ConnectStopped([System.Diagnostics.Process] $Service) {
    try {
        if (!$Service.WaitForExit(15000) -or $Service.ExitCode -ne 0) {
            throw 'Installer did not shut down the original service cleanly'
        }
    } finally {
        $Service.Dispose()
    }
    Wait-For 'inactive service to stay off and release its files' {
        !(Get-ConnectProcess) -and !(Test-Path $connectPid) -and !(Test-Path $connectPort)
    }
}

function Test-ForeignConnect {
    $otherRoot = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
    $other = Join-Path $otherRoot.FullName 'hyprtrack-connect.exe'
    $otherCommand = '"' + $other + '" serve'
    $service = $null
    try {
        Copy-Item -LiteralPath $connect -Destination $other
        Invoke-Checked $other @('enable-login')
        Invoke-Checked $connect @('disable-login') 1
        Invoke-Checked $connect @('enable-login') 1
        if ((Get-ConnectCommand) -ne $otherCommand) { throw 'Login toggle changed another install' }
        $service = Start-Process -FilePath $other -ArgumentList 'dashboard' -PassThru
        Wait-ConnectReady $other
        Invoke-Checked $uninstaller @('/S') -WaitForTree
        if ((Test-Path $connect) -or $service.HasExited -or (Get-ConnectCommand) -ne $otherCommand) {
            throw 'Uninstall interfered with another installation or left the bundled file'
        }
        Invoke-Checked $installerPath @('/S', '/HYPRTRACKLOGIN')
        Invoke-Recorder status
        if (!(Get-RunCommand)) { throw 'Installer did not register the recorder' }
        if ($service.HasExited -or (Get-ConnectProcess) -or (Get-ConnectCommand) -ne $otherCommand) {
            throw 'Install interfered with another installation'
        }
        Write-Host 'Separate service and login entry survived uninstall and reinstall'
    } finally {
        if ($service -and !$service.HasExited) {
            $event = [Threading.EventWaitHandle]::OpenExisting("Local\HyprTrack.Connect.Stop.$($service.Id)")
            try { $null = $event.Set() } finally { $event.Dispose() }
            if (!$service.WaitForExit(15000)) { throw 'Fixture service did not stop' }
        }
        if ((Get-ConnectCommand) -eq $otherCommand) { Invoke-Checked $other @('disable-login') }
        Remove-Item -LiteralPath $otherRoot.FullName -Force -Recurse
    }
}

function Wait-For([string] $Description, [scriptblock] $Condition, [int] $Seconds = 60) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    do {
        if (& $Condition) { return }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for $Description"
}

function Invoke-Checked(
    [string] $Path, [string[]] $Arguments, [int] $ExpectedExit = 0, [switch] $WaitForTree
) {
    $process = Start-Process -FilePath $Path -ArgumentList $Arguments -PassThru -Wait:$WaitForTree
    try {
        if (!$process.WaitForExit(180000)) {
            $process.Kill()
            throw "Timed out running $(Split-Path -Leaf $Path)"
        }
        if ($process.ExitCode -ne $ExpectedExit) {
            throw "$(Split-Path -Leaf $Path) returned $($process.ExitCode), expected $ExpectedExit"
        }
    } finally {
        $process.Dispose()
    }
}

function Invoke-Recorder([string] $Action, [int] $ExpectedExit = 0) {
    Invoke-Checked $recorder @('--login', $Action) $ExpectedExit
}

function Get-RecorderProcess {
    Get-CimInstance Win32_Process -Filter "Name = 'hyprtrack-recorder.exe'" |
        Where-Object ExecutablePath -eq ([IO.Path]::GetFullPath($recorder))
}

function Stop-SmokeDashboard([System.Diagnostics.Process] $Process) {
    if ($Process -and !$Process.HasExited) {
        $Process.Kill()
        if (!$Process.WaitForExit(15000)) { throw 'Dashboard did not stop before cleanup' }
    }
}

function Test-DashboardTray([System.Diagnostics.Process] $Dashboard) {
    $Dashboard.Refresh()
    $window = $Dashboard.MainWindowHandle
    if (![DashboardWindow]::IsWindowVisible($window)) { throw 'Dashboard was not visible before close' }
    $hasTaskbar = [DashboardWindow]::FindWindow('Shell_TrayWnd', [IntPtr]::Zero) -ne [IntPtr]::Zero
    if (!$Dashboard.CloseMainWindow()) { throw 'Could not close the dashboard window' }
    if (!$hasTaskbar) {
        Wait-For 'normal dashboard exit without a Windows taskbar' { $Dashboard.HasExited }
        if ($Dashboard.ExitCode -ne 0) { throw 'Dashboard failed on close without a tray' }
        Write-Warning 'No Windows taskbar in this session. Verified close without a tray, skipped tray restore.'
        return
    }

    Wait-For 'dashboard hidden in the tray' {
        if ($Dashboard.HasExited -or ![DashboardWindow]::IsWindow($window)) {
            throw 'Close destroyed the dashboard instead of hiding it'
        }
        ![DashboardWindow]::IsWindowVisible($window)
    }
    $second = Start-Process -FilePath $desktop -PassThru
    try {
        Wait-For 'second launch to restore the original dashboard' {
            $Dashboard.Refresh()
            if ($Dashboard.HasExited) { throw 'Original dashboard exited during restore' }
            $second.HasExited -and $Dashboard.MainWindowHandle -eq $window -and
                [DashboardWindow]::IsWindowVisible($window) -and ![DashboardWindow]::IsIconic($window)
        }
        if ($second.ExitCode -ne 0) { throw 'Second dashboard launch failed' }
    } finally {
        Stop-SmokeDashboard $second
        $second.Dispose()
    }
    Write-Host 'Close to tray and single-instance dashboard restore passed'
}

function Get-DatabaseState {
    $result = @'
import contextlib
import json
from pathlib import Path
import sqlite3
import sys

try:
    with contextlib.closing(sqlite3.connect(Path(sys.argv[1]).as_uri() + "?mode=ro", uri=True)) as db:
        coverage = db.execute(
            "SELECT COALESCE(MAX(ended_at), 0), COALESCE(SUM(ended_at-started_at), 0), COUNT(*) FROM network_coverage"
        ).fetchone()
        activity = db.execute(
            "SELECT COALESCE(MAX(id), 0), COUNT(*) FROM activity_samples "
            "WHERE lower(app_class) = 'hyprtrack-desktop' AND lower(trim(window_title)) = 'hyprtrack desktop app'"
        ).fetchone()
        total = db.execute("SELECT COUNT(*) FROM activity_samples").fetchone()[0]
        status = db.execute("SELECT COUNT(*), COALESCE(MAX(updated_at), 0) FROM network_status").fetchone()
        attributed = db.execute("SELECT COALESCE(SUM(rx_bytes), 0) FROM network_samples "
                                "WHERE app_id='windows:python.exe' AND scope='app'").fetchone()[0]
        print(json.dumps(dict(python_rx=attributed, end=coverage[0], seconds=coverage[1], coverage=coverage[2],
                              activity=activity[0], dashboard_rows=activity[1], activity_rows=total,
                              network_status_rows=status[0], network_status_updated_at=status[1],
                              integrity=db.execute("PRAGMA integrity_check").fetchall() == [("ok",)],
                              sqlite_error=0)))
except sqlite3.Error as error:
    print(json.dumps(dict(end=0, seconds=0, coverage=0, activity=0, dashboard_rows=0,
                          activity_rows=0, network_status_rows=0, network_status_updated_at=0,
                          integrity=False, sqlite_error=getattr(error, "sqlite_errorcode", -1))))
'@ | python - $db
    if ($LASTEXITCODE -ne 0) { throw 'Could not query smoke database' }
    $result | ConvertFrom-Json
}

if ((Test-Path $installRoot) -or (Test-Path (Split-Path $db)) -or
    (Test-Path $connectDir) -or ($null -ne (Get-ConnectCommand)) -or (Get-ConnectProcess) -or
    (Test-Path $menu) -or (Get-RunCommand) -or (Get-RecorderProcess)) {
    throw 'Run this smoke test on a clean Windows test account'
}
$shell = New-Object -ComObject WScript.Shell
$dashboard = $null
try {
    Invoke-Checked $installerPath @('/S')
    $installedHelper = Join-Path $installRoot 'collector/_internal/hyprtrack_traffic.exe'
    $installedDll = Join-Path $installRoot 'collector/_internal/hyprtrack_traffic.dll'
    foreach ($path in @($desktop, $connect, $recorder, $schema, $uninstaller, $menu, $installedHelper, $installedDll)) {
        if (!(Test-Path -LiteralPath $path -PathType Leaf)) {
            throw "Missing installed file $(Split-Path -Leaf $path)"
        }
    }
    if ($shell.CreateShortcut($menu).TargetPath -ne $desktop) { throw 'Incorrect Start menu shortcut target' }
    if (@(Get-ChildItem $installRoot -Recurse -File | Where-Object Name -match '\.(db|sqlite3?)(-|$)').Count) {
        throw 'Installer contains a database'
    }
    Invoke-Recorder status 2
    if ((Get-RunCommand) -or (Get-RecorderProcess)) { throw 'Recording was enabled on first installation' }
    Write-Host 'Per-user install, packaged recorder, shortcut and opt-in default passed'

    if ((Get-ConnectCommand) -or (Get-ConnectProcess) -or (Test-Path $connectDir)) {
        throw 'Fresh install started the background service or enabled login'
    }
    Test-ForeignConnect
    if (Get-ConnectCommand) { throw 'Foreign fixture login cleanup failed' }

    # The installer already started recording. A continuously focused window
    # updates one row, so take the baseline before that row can exist.
    $before = Get-DatabaseState
    $dashboard = Start-Process -FilePath $desktop -PassThru
    Wait-For 'installed dashboard window and WebView2 child' {
        $dashboard.Refresh()
        if ($dashboard.HasExited) { throw 'Installed dashboard exited during launch' }
        $dashboard.MainWindowHandle -ne [IntPtr]::Zero -and
            [bool](Get-CimInstance Win32_Process -Filter "ParentProcessId = $($dashboard.Id) AND Name = 'msedgewebview2.exe'")
    }
    if ([Environment]::UserInteractive) { $null = $shell.AppActivate([int] $dashboard.Id) }
    # Probe the same desktop/session gates the recorder uses, without collecting titles in logs.
    $collectorSource = Join-Path (Split-Path (Split-Path $PSScriptRoot)) 'collector'
    $foreground = (@'
import sys
sys.path.insert(0, sys.argv[1])
from windows_recorder import read_focus

focus = read_focus()
print(int(bool(focus and focus[1].casefold() == "hyprtrack-desktop")))
'@ | python - $collectorSource) -eq '1'
    if ($LASTEXITCODE -ne 0) { throw 'Foreground availability probe failed' }
    if (!$foreground) {
        Write-Warning 'Dashboard and WebView2 launched, but foreground capture could not be tested in this runner session'
    }

    Invoke-Recorder enable
    Invoke-Recorder status
    $savedCommand = Get-RunCommand
    if ($savedCommand -ne ('"' + [IO.Path]::GetFullPath($recorder) + '"')) {
        throw 'Unexpected recorder Run command'
    }
    Invoke-Recorder enable
    Invoke-Recorder status
    Wait-For 'single installed recorder process' { @(Get-RecorderProcess).Count -eq 1 }
    if ((Get-RunCommand) -ne $savedCommand) {
        throw 'Repeated enable changed the Run value'
    }
    try {
        Wait-For 'fresh network coverage and foreground activity when available' {
            $state = Get-DatabaseState
            if ($foreground -and $state.activity -le $before.activity) {
                $null = $shell.AppActivate([int] $dashboard.Id)
            }
            $state.integrity -and $state.seconds -gt $before.seconds -and
                $state.end -gt $before.end -and (!$foreground -or $state.activity -gt $before.activity)
        } 120
    } catch {
        $snapshot = Get-DatabaseState | ConvertTo-Json -Compress
        Write-Host "Recorder database snapshot $snapshot"
        throw
    }
    if ($env:GITHUB_ACTIONS -eq 'true') {
        $prior = (Get-DatabaseState).python_rx
        python -c "import os, urllib.request; data=urllib.request.urlopen('https://raw.githubusercontent.com/wrestle-R/HyprTrack/'+os.environ['GITHUB_SHA']+'/assets/dashboard.png', timeout=25).read(); assert len(data) > 100000; import time; time.sleep(3)"
        if ($LASTEXITCODE -ne 0) { throw 'Traffic fixture download failed' }
        Wait-For 'a process-attributed download in the installed recorder database' {
            (Get-DatabaseState).python_rx -ge $prior + 100000
        } 30
        Write-Host 'Installed recorder attributed a known download to python.exe'
    }
    $first = Get-DatabaseState
    Write-Host 'Recorder opt-in, repeated enable and live network coverage passed'
    if ($foreground) { Write-Host 'Live foreground dashboard activity passed' }

    Invoke-Recorder stop
    Wait-For 'recorder shutdown' { !(Get-RecorderProcess) }
    if ((Get-RunCommand) -ne $savedCommand) { throw 'Stop changed the startup command' }
    # The verified stored value consists of a quoted executable with no arguments.
    Start-Process -FilePath ($savedCommand.Trim('"'))
    Wait-For 'network coverage after relaunch from the stored Run command' {
        (Get-DatabaseState).end -gt $first.end
    } 120

    $recorderId = (Get-RecorderProcess).ProcessId
    Test-DashboardTray $dashboard
    # Close now hides the dashboard. Release the installed executable before NSIS runs.
    Stop-SmokeDashboard $dashboard
    if (!$recorderId -or (Get-RecorderProcess).ProcessId -ne $recorderId) {
        throw 'Dashboard cleanup interrupted the independent recorder'
    }
    Invoke-Checked $connect @('enable-login')
    Invoke-Checked $connect @('enable-login')
    if ((Get-ConnectCommand) -ne $connectCommand) { throw 'Unexpected service login command' }
    $beforeConnect = Start-InstalledConnect
    $beforeUpdate = Get-DatabaseState
    Invoke-Checked $installerPath @('/S', '/UPDATE')
    Assert-ConnectStopped $beforeConnect
    if (!(Test-Path $connect) -or (Get-ConnectCommand) -ne $connectCommand) {
        throw 'Update lost the service or changed its login command'
    }
    Invoke-Recorder status
    if ((Get-RunCommand) -ne $savedCommand) { throw 'Update changed the startup command' }
    Wait-For 'network coverage after installer update' {
        $state = Get-DatabaseState
        $state.integrity -and $state.end -gt $beforeUpdate.end -and $state.activity -ge $first.activity
    } 120
    Write-Host 'Stored Run command relaunch and in-place installer update passed'

    Invoke-Recorder disable
    Invoke-Recorder status 2
    Wait-For 'recorder shutdown after disable' { !(Get-RecorderProcess) }
    if (Get-RunCommand) { throw 'Disable left a Run entry' }
    # Re-enable so uninstall must clean up a running recorder and its Run entry.
    Invoke-Recorder enable
    Invoke-Recorder status
    Wait-For 'recorder before uninstall' { [bool](Get-RecorderProcess) }
    Invoke-Checked $connect @('disable-login')
    if (Get-ConnectCommand) { throw 'Disable left the service login entry' }
    Invoke-Checked $connect @('enable-login')
    $beforeUninstall = Start-InstalledConnect
    # Write a synthetic sentinel only after startup so no keyring lookup occurs.
    $pairings = Join-Path $connectDir 'devices.enc'
    if (Test-Path $pairings) { throw 'Unexpected device data on the test account' }
    [IO.File]::WriteAllText($pairings, 'synthetic-pairing')
    # NSIS copies itself to a temporary directory and runs the copy.
    Invoke-Checked $uninstaller @('/S') -WaitForTree
    Assert-ConnectStopped $beforeUninstall
    if ((Test-Path $connect) -or (Get-ConnectCommand) -or
        [IO.File]::ReadAllText($pairings) -cne 'synthetic-pairing') {
        throw 'Service uninstall failed to clean up or changed the saved pairing file'
    }
    Remove-Item -LiteralPath $pairings
    Write-Host 'Service update, login ownership, clean shutdown and pairing preservation passed'
    Wait-For 'uninstaller cleanup' {
        !(Test-Path $desktop) -and !(Test-Path $recorder) -and !(Test-Path $uninstaller) -and
            !(Test-Path $menu) -and
            !(Get-RunCommand) -and !(Get-RecorderProcess)
    }
    $after = Get-DatabaseState
    if (!$after.integrity -or $after.seconds -lt $first.seconds -or $after.activity -lt $first.activity) {
        throw 'Uninstall did not preserve the recorded database'
    }
    Write-Host 'Disable, active-recorder uninstall and SQLite history preservation passed'
} finally {
    Stop-SmokeDashboard $dashboard
    if ((Test-Path $uninstaller) -and (Test-Path $recorder)) {
        try {
            Invoke-Checked $uninstaller @('/S') -WaitForTree
        } catch {
            Write-Warning 'Cleanup could not uninstall the smoke installation'
        }
    }
}
