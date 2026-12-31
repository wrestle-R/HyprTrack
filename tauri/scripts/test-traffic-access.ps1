# Ephemeral GitHub Windows runners only. Use fresh logons for each group change.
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
    foreach ($expected in @('denied', 'allowed')) {
        if ($expected -eq 'allowed') {
            Add-LocalGroupMember -SID 'S-1-5-32-559' -Member $account
        }
        $p = Start-Process -FilePath $python -ArgumentList @('-B', 'smoke-traffic.py', 'hyprtrack_traffic.dll', $expected, $env:GITHUB_SHA) -WorkingDirectory $temporary -Credential $credential -LoadUserProfile -PassThru -Wait
        Get-Content $log
        if ($p.ExitCode -ne 0) { throw "Traffic permissions test ($expected) failed with exit code $($p.ExitCode)" }
        Write-Host "Standard account with process traffic $expected passed"
    }
} finally {
    Remove-LocalUser -SID $account.SID
    Remove-Item -LiteralPath $temporary -Recurse -Force
}
