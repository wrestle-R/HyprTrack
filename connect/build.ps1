param([ValidateSet('amd64','arm64')][string]$Arch = 'amd64')
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
$previous = $env:GOOS, $env:GOARCH, $env:CGO_ENABLED
try {
  $env:GOOS = 'windows'
  $env:GOARCH = $Arch
  $env:CGO_ENABLED = '0'
  $signal = $env:HYPRTRACK_SIGNAL_URL
  if ($signal -and $signal -notmatch '\Ahttps://[a-zA-Z0-9.-]+(:[0-9]+)?/?\z') { throw 'Expected an HTTPS signaling origin.' }
  $tags = 'mesh,direct,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper'
  $flags = "-s -w -H=windowsgui -X github.com/wrestle-R/HyprTrack-Android/connect/direct.SignalURL=$signal"
  go build -p 3 -mod=readonly -trimpath -buildvcs=false -tags $tags -ldflags $flags -o "dist/windows-$Arch/hyprtrack-connect.exe" .
  if ($LASTEXITCODE) { throw 'Connect build failed.' }
} finally {
  $env:GOOS, $env:GOARCH, $env:CGO_ENABLED = $previous
  Pop-Location
}
