param([Parameter(Mandatory)][string] $Directory)
$ErrorActionPreference = 'Stop'
$source = (Resolve-Path "$PSScriptRoot/../../collector/windows_traffic.cpp").Path
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
$vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (!$vs) { throw 'Install Visual Studio Build Tools for x64 C++' }
New-Item -ItemType Directory -Path $Directory -Force | Out-Null
Push-Location $Directory
try {
    $vcvars = Join-Path $vs 'VC/Auxiliary/Build/vcvars64.bat'
    $compile = 'cl /nologo /O2 /MT /W4 /EHsc /std:c++17 "{0}" advapi32.lib' -f $source
    $dll = "$compile /LD /link /OUT:hyprtrack_traffic.dll"
    $helper = "$compile /DHT_TRAFFIC_HELPER /link /SUBSYSTEM:WINDOWS /DEPENDENTLOADFLAG:0x800 /MANIFESTUAC:level='requireAdministrator' /OUT:hyprtrack_traffic.exe"
    $command = 'call "{0}" >nul && {1} && {2}' -f $vcvars, $dll, $helper
    & cmd.exe /d /c $command
    if ($LASTEXITCODE -ne 0) { throw 'Building Windows traffic collector failed' }
} finally {
    Pop-Location
}
