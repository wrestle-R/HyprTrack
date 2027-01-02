# HyprTrack Connect for desktop

HyprTrack Desktop 2.7.0 includes phone pairing on Linux, macOS and Windows. Sharing starts off. The dashboard can record and display desktop activity without starting the connection service.

## Build

Install Go 1.27.5, Python 3, Node 22 or newer, Rust and the [Tauri prerequisites](https://v2.tauri.app/start/prerequisites/) for your OS. The desktop build runs [build-connect.py](../tauri/scripts/build-connect.py) from Cargo, builds the private engine for the target architecture and includes its licenses. The engine uses the same [transport adapters](../android/connect) as Android. For the Linux dashboard run these commands from the repository root.

```sh
cd tauri
npm ci
npm run tauri -- build
```

Use the [Mac](../.github/workflows/mac.yml) and [Windows](../.github/workflows/windows.yml) workflows to bundle the corresponding desktop recorder. The scripts in this directory also build a standalone test harness for compatibility checks. You only need the desktop installer to pair.

Direct internet needs an approved public HTTPS signaling origin at build time. Set `HYPRTRACK_SIGNAL_URL` to the same origin used by the Android build. Leave it unset to disable the option. No deployment or private relay credential is part of this build. Local network uses the existing system tunnel when available.

## Open and pair

Open **Settings → Devices → Pair a phone**. On first use this enables **Local network** and displays a single-use QR code for two minutes. Use shared Wi-Fi, a hotspot or the same reachable system tailnet. On Linux, unlock your desktop keyring first. Keep the desktop recorder running to include new desktop activity.

On Android open **Settings → Connected devices → Scan desktop QR code**. For camera-free setup, select **Copy pairing code** on desktop, transfer privately and choose **Paste pairing code** on Android. Check the computer’s name, tap **Enable local sharing and pair** or **Pair**, then choose **Confirm phone** on the computer. Keep the phone app visible while viewing its activity on desktop.

To change the connection method, choose the same option in **Settings → Devices** on desktop and **Settings → Connection preferences** on Android.

- **Off** closes sharing and keeps the encrypted pairing records. With no active setup tab, the local control process exits after two to three minutes.
- **Local network** uses private IPv4 addresses on the same Wi-Fi, Ethernet network or hotspot. Allow local connections through the firewall only on trusted networks. Guest Wi-Fi isolation can prevent pairing. No external coordinator is used.
- **Direct internet** can use local connections or contact the configured signaling service to establish an encrypted WebRTC connection. A relay may forward encrypted traffic. Infrastructure can observe addresses, connection times and traffic volume.
- Existing Tailscale connections use **Local network**. Check that the desktop tunnel permits TCP 47821. Discovery stays on LAN interfaces. The app binds the assigned tunnel IPv4 address and advertises it in new invitations and authenticated address updates. A port conflict can require a new code after restart. See [network setup](../android/guide/connect.md#away-from-home).

**Disconnect** pauses a pairing until **Reconnect**. **Revoke** removes access and requires a new scan. An awake computer can answer paired requests while locked or after the desktop window closes. Sleep pauses access. HyprTrack never blocks sleep.

## Compare the two screens

Choose **View report** for an online phone or go to **Overview**. Select the phone to read its report, or **Combined** for both screens. With more than one phone online, pick a phone first, then choose **Desktop +** its name. The same selector stays available on Insights, Applications, Dataflow and Activity while connected or holding a recent snapshot.

The first total counts minutes when either screen was active. Select a bar for the time on just the phone, just the desktop and both together. Choose a week or a month to inspect a day. Dates use this computer’s time zone. Missing readings, compacted details or mismatched clocks can prevent a reliable combined total. The device totals stay separate in that case.

Only the authenticated dashboard with an approved, connected phone can request a comparison. The service reads the desktop database in a read-only transaction. The dashboard retains up to six completed summaries on the viewing device for seven days. Offline shows the last successful read. See [snapshot lifetime](../android/guide/connect.md#when-a-device-goes-offline) and [measured traffic](../android/guide/connect.md#how-much-data-does-sharing-use).

## Start at login

Turn on **Settings → Devices → Start sharing at login**. The service starts without opening a window. This does not change the connection method or the recorder's startup preferences. Turning off login leaves the current service running. Choose **Off** to stop sharing now.

| Platform | Per-user startup entry |
| --- | --- |
| Linux | XDG autostart file `autostart/hyprtrack-connect.desktop` in the config directory |
| macOS | `~/Library/LaunchAgents/com.hyprtrack.connect.plist` |
| Windows | `HyprTrack Connect` value under `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` |

If you used Connect 2.5.0 separately, turn off its startup option, quit it or sign out, then open **Settings → Devices** in the new desktop app. HyprTrack uses the existing encrypted store. You can turn **Start sharing at login** back on there. Do the same after moving an installation.

Some Wayland compositors skip XDG autostart. In that case you can launch the installed AppImage with `--connect-login` in the compositor's startup configuration. Keep the AppImage at a stable path. HyprTrack never edits your compositor configuration.

## Privacy and recovery

The desktop app starts the bundled service on demand. The native process verifies the local service lock and uses a one-time proof to establish an in-memory session on a loopback port. The webview receives the one-time invitation, QR image and status through typed commands. It never receives the bearer token. The bundled service does not serve a browser UI. Hiding the window removes the report from the screen. Quitting clears in-memory snapshots.

Pairings and connection settings are encrypted in `HyprTrackConnect/devices.enc` under the OS configuration directory, or under Local AppData on Windows. Linux needs an unlocked Secret Service provider. macOS uses Keychain and Windows uses Credential Manager. A missing key, incomplete saved update or decryption failure blocks access. Unlock the keyring, check free disk space and retry in Settings → Devices. Do not replace the key or discard a pending update to recover an older device list. A complete encrypted pending write is recovered on launch.

## Run isolated checks

```sh
cd connect
./build.sh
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

Official builds use the signaling origin `https://hyprtrack-connect.vidyoyo.workers.dev` for Direct internet. A local build can opt in by setting `HYPRTRACK_SIGNAL_URL` before running the desktop build. This origin is public configuration. No Worker or TURN token belongs in either application. The default user setting is Off.

A visible report can send a per-page content validator on refresh. Unchanged data returns a fresh clock and a short unchanged response. The dashboard keeps at most the current selection in memory, backs off from 15 to 120 seconds while unchanged, and discards it on navigation, loss of visibility, disconnect or error. Paired device records include operating system and last connection time, encrypted with the other connection settings.
