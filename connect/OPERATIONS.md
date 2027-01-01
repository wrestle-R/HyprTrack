# HyprTrack Connect for desktop

Connect is optional. It starts with sharing off and leaves the recorder, desktop database, settings and startup command alone.

## Build

Use Go 1.27.5 and a single HyprTrack checkout. The shared engine and both transport adapters live in [android/connect](../android/connect). Run these commands from `connect/` at the repository root.

```sh
./build.sh linux/amd64 linux/arm64 darwin/amd64 darwin/arm64 windows/amd64 windows/arm64
```

With no arguments the shell script builds for the host. On Windows run `.\build.ps1` or `.\build.ps1 -Arch arm64`. The scripts place the binary under `dist/<os>-<arch>/`. They do not install or start it.

Direct internet needs an approved public HTTPS signaling origin at build time. Set `HYPRTRACK_SIGNAL_URL` to the same origin used by the Android build. Leave it unset to disable the option. No deployment or private relay credential is part of this build. Use the scripts to include embedded Tailscale with log upload, network flow logging, network map caching and port mapping disabled.

## Open and pair

For Desktop 2.5.0 and Android 1.2.0, [download Connect for your computer](https://gethyprtrack.vercel.app/docs/connect#download). Compare the archive with the matching line in [SHA256SUMS](https://gethyprtrack.vercel.app/connect/checksums). The Mac and Windows binaries have no publisher signature. macOS may block this unnotarized build.

Extract the archive to a folder you plan to keep. On Windows launch `hyprtrack-connect.exe`. On Linux or Mac open a terminal in that folder and run `./hyprtrack-connect open`. The controls open in your default browser. The Linux build needs an unlocked desktop keyring. Keep the desktop recorder running to include desktop activity.

Choose the same method in the desktop companion and **Settings → Connection preferences** on your phone. Select **Pair a phone** on your computer, then open **Settings → Connected devices → Scan desktop QR code** in HyprTrack on Android. Scan the code, check the computer's name and confirm. Approve the phone on your computer. The code is single use and expires after two minutes. Keep the phone app open to view its activity from the desktop.

- **Off** closes sharing and keeps the encrypted pairing records. With no active setup tab, the local control process exits after two to three minutes.
- **Local network only** uses private IPv4 addresses on the same Wi-Fi, Ethernet network or hotspot. Allow local connections through the firewall only on trusted networks. Guest Wi-Fi isolation can prevent pairing. No external coordinator is used.
- **Direct internet** can use local connections or contact the configured signaling service to establish an encrypted WebRTC connection. A relay may forward encrypted traffic. Infrastructure can observe addresses, connection times and traffic volume.
- **Embedded Tailscale** needs interactive sign-in on both devices and permission for the phone to reach the desktop on tailnet TCP 47159. Tailscale sees the node identity and network metadata. Turning this mode off stops the adapter. Removing the node from the Tailscale account is a separate action.

**Disconnect** pauses a pairing until **Reconnect**. **Revoke** removes access and requires a new scan. An awake computer can answer paired requests while locked and after both windows close. Sleep pauses access. Connect never blocks sleep.

## Compare the two screens

In the companion, choose **View activity** on an online phone, then **Combined**. On desktop builds with the optional native integration you can also select **Combined** in **Overview**. The regular release still uses the standalone companion. With sharing off or no phone online, the desktop continues to work on its own.

The first total counts minutes when either screen was active. Select a bar for the time on just the phone, just the desktop and both together. Choose a week or a month to inspect a day. Dates use this computer’s time zone. Missing readings, compacted details or mismatched clocks can prevent a reliable combined total. The device totals stay separate in that case.

Only an authenticated local dashboard with an approved, connected phone can request a comparison. The companion reads the desktop database in a read-only transaction. Closing the report drops the comparison and disconnecting removes the phone’s results.

## Start at login

Use **Start Connect at login** or the commands `hyprtrack-connect enable-login` and `hyprtrack-connect disable-login`. The opt-in entry runs `serve` without opening the browser. It never changes the selected mode. Turning off login leaves the current service running. Choose **Off** to stop sharing now.

| Platform | Per-user startup entry |
| --- | --- |
| Linux | XDG autostart file `autostart/hyprtrack-connect.desktop` in the config directory |
| macOS | `~/Library/LaunchAgents/com.hyprtrack.connect.plist` |
| Windows | `HyprTrack Connect` value under `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` |

If you move the executable, turn **Start Connect at login** off and back on from the new copy. On Linux, do the same if a previous build registered a path containing `%` or `=`. The Linux test runs the generated file with GIO, including folders containing those characters.

Some bare Wayland compositors skip XDG autostart. For those sessions run the absolute path to the binary with `serve` from the compositor's startup configuration, and remove that command to opt out. Connect never edits a compositor configuration. Keep the installation path stable across updates. After moving it, disable and re-enable login at the new path.

## Privacy and recovery

The dashboard uses an ephemeral IPv4 loopback port. Opening it issues a one-use, one-minute code in the URL fragment. The page clears the fragment and exchanges it for an in-memory session lasting up to eight hours. Reopen from Settings after a reload or expiry. The server requires an exact Host, a same-origin JSON POST and a bearer token for dashboard actions. It serves bundled scripts, fonts and QR images without a CDN. Phone reports are read only while visible and cleared when hidden or disconnected.

Pairings and connection settings are encrypted in `HyprTrackConnect/devices.enc` under the OS configuration directory, or under Local AppData on Windows. Linux needs an unlocked Secret Service provider. macOS uses Keychain and Windows uses Credential Manager. A missing key, incomplete saved update or decryption failure blocks access. Unlock the keyring, check free disk space and reopen Connect. Do not replace the key or discard a pending update to recover an older device list. A complete encrypted pending write is recovered on launch.

## Run isolated checks

```sh
node --test tests/combined-data.mjs
go vet ./...
go test -race ./...
python3 tests/cli-smoke.py dist/linux-amd64/hyprtrack-connect
```

Install zbarimg for the QR test. The test pairs two real engine instances through a loopback-only transport, exercises authorization in both directions and uses a disposable credential store. The Linux smoke test substitutes a private home directory and browser opener.

On hosted Windows and Mac runners, [the login check](tests/packaged-login.py) runs the built companion from a path containing spaces. It reads the per-user Windows startup command or the Mac launch agent, replays it before pairing, checks that no listener or credentials remain, then removes the test entry. It checks both Mac architectures. A full desktop sign-out and restart still needs a separate test.

The optional browser test requires Node, playwright-core, Chromium and zbarimg. Use an installed Playwright package or set `NODE_PATH` to its node_modules directory. Set `CONNECT_CHROMIUM` if Chromium is outside Playwright's default location.

```sh
tags=mesh,direct,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper
CONNECT_BROWSER_TEST=1 go test -count=1 -tags "$tags" -run '^TestBrowser$' .
```

The test uses synthetic reports, scans a generated PNG, checks pagination, disconnect cleanup, reconnect, rename, revoke, startup controls and session expiry. It does not contact the real keyring, personal database, tailnet or a public signaling service.

## Integrated build

This branch pins the matching Android transport in the desktop Actions workflow. Its official CI build enables the public signaling origin at `https://hyprtrack-connect.vidyoyo.workers.dev`. A local build can opt in with `HYPRTRACK_SIGNAL_URL=https://hyprtrack-connect.vidyoyo.workers.dev ./build.sh`. The origin is public configuration. No Worker or TURN token belongs in either application. The default user setting is Off.

A visible report can send a per-page content validator on refresh. Unchanged data returns a fresh clock and a short unchanged response. The browser keeps at most the current selection in memory, backs off from 15 to 120 seconds while unchanged, and discards it on navigation, loss of visibility, disconnect or error. Paired device records include operating system and last connection time, encrypted with the other connection settings.
