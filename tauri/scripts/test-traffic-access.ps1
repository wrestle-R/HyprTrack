# Ephemeral GitHub Windows runners only. Exercise both ends of the approval boundary.
param([Parameter(Mandatory)][string] $Directory)
$ErrorActionPreference = 'Stop'
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or $env:GITHUB_ACTIONS -ne 'true') {
    throw 'Run only on a disposable GitHub runner'
}
$name = "ht" + [guid]::NewGuid().ToString("N").Substring(0, 12)
$secret = ConvertTo-SecureString ("HT!" + [guid]::NewGuid().ToString("N") + "a7") -AsPlainText -Force
$temporary = Join-Path $env:PUBLIC $name
$account = New-LocalUser -Name $name -Password $secret
try {
    New-Item -ItemType Directory -Path $temporary | Out-Null
    Copy-Item "$Directory/hyprtrack_traffic.dll" $temporary
    Copy-Item collector/windows_traffic.py,tauri/scripts/smoke-traffic.py,assets/dashboard.png $temporary
    Add-LocalGroupMember -SID 'S-1-5-32-545' -Member $account
    $credential = [pscredential]::new("$env:COMPUTERNAME\$name", $secret)
    $python = (Get-Command python.exe).Source
    $log = Join-Path $temporary 'trace.log'
    New-Item -ItemType File -Path $log | Out-Null
    & icacls.exe $log /grant ("${name}:M")
    $p = Start-Process -FilePath $python -ArgumentList @('-B', 'smoke-traffic.py', 'hyprtrack_traffic.dll', $env:GITHUB_SHA) -WorkingDirectory $temporary -Credential $credential -LoadUserProfile -PassThru
    $deadline = (Get-Date).AddSeconds(60)
    while (!(Select-String -Path $log -Pattern 'Waiting for approved helper' -Quiet)) {
        if ($p.HasExited -or (Get-Date) -gt $deadline) { throw 'Standard account did not open the counter pipe' }
        Start-Sleep -Milliseconds 200
    }
    # Run the exact approved binary under the runner's administrator token.
    $helper = Start-Process -FilePath "$Directory/hyprtrack_traffic.exe" -ArgumentList @([string]$p.Id) -PassThru
    if (!$p.WaitForExit(45000) -or $p.ExitCode -ne 0) { throw 'Standard account did not receive its transfer counters' }
    if (!$helper.WaitForExit(5000) -or $helper.ExitCode -ne 0) { throw "Helper exit code $($helper.ExitCode)" }
    Write-Host 'Standard account denied by default, attributed download after approval, helper stopped'
} finally {
    if ($p -and !$p.HasExited) { $p.Kill() }
    if (Test-Path $log) { Get-Content $log }
    Remove-LocalUser -SID $account.SID
    Remove-Item -LiteralPath $temporary -Recurse -Force
}
