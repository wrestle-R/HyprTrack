param(
    [Parameter(Mandatory)]
    [string] $ArtifactDirectory
)

$ErrorActionPreference = 'Stop'
if (!$IsWindows -or [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64') {
    throw 'Run the Windows package build on a native x64 Windows host'
}

$artifactPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($ArtifactDirectory)
$desktop = Split-Path $PSScriptRoot
$repo = Split-Path $desktop
$target = Join-Path $desktop 'src-tauri/target'
$recorderBuild = Join-Path $target 'windows-recorder'
$bundle = Join-Path $target 'release/bundle/nsis'

Push-Location $repo
try {
    python -c "import struct, sys; assert sys.version_info[:2] == (3, 12) and struct.calcsize('P') == 8"
    if ($LASTEXITCODE -ne 0) { throw 'Python 3.12 x64 is required' }
    & "$PSScriptRoot/build-traffic.ps1" -Directory $recorderBuild
    python -m PyInstaller --noconfirm --clean --onedir --windowed --name hyprtrack-recorder `
        --distpath "$recorderBuild/dist" --workpath "$recorderBuild/work" --specpath "$recorderBuild" `
        --add-binary "$recorderBuild/hyprtrack_traffic.dll;." `
        --add-binary "$recorderBuild/hyprtrack_traffic.exe;." `
        --paths "$repo/collector" --add-data "$repo/collector/network-schema.sql;." `
        "$repo/collector/hyprtrack-monitor.py"
    if ($LASTEXITCODE -ne 0) { throw 'Recorder packaging failed' }

    $recorder = "$recorderBuild/dist/hyprtrack-recorder"
    foreach ($binary in 'hyprtrack_traffic.dll', 'hyprtrack_traffic.exe') {
        if (!(Test-Path "$recorder/_internal/$binary" -PathType Leaf)) {
            throw "Missing bundled traffic collector _internal/$binary"
        }
    }
    $recordedFiles = Get-ChildItem $recorder -Recurse -File
    if (@($recordedFiles | Where-Object Name -eq 'network-schema.sql').Count -ne 1 -or
        @($recordedFiles | Where-Object Name -match '\.(db|sqlite3?)(-|$)').Count -ne 0) {
        throw 'Unexpected recorder resource contents'
    }

    Push-Location $desktop
    try {
        if (Test-Path $bundle) { Remove-Item $bundle -Recurse -Force }
        npm run tauri -- build --bundles nsis --ci --no-sign -- --locked
        if ($LASTEXITCODE -ne 0) { throw 'Tauri packaging failed' }
    } finally {
        Pop-Location
    }

    $installer = @(Get-ChildItem $bundle -File -Filter '*_x64-setup.exe')
    if ($installer.Count -ne 1) { throw 'Expected exactly one x64 NSIS installer' }
    $version = (Get-Content 'tauri/src-tauri/tauri.conf.json' -Raw | ConvertFrom-Json).version
    New-Item -ItemType Directory -Path $artifactPath -Force | Out-Null
    Copy-Item $installer[0].FullName (Join-Path $artifactPath "HyprTrack.Desktop_${version}_x64_setup.exe")
} finally {
    Pop-Location
}
