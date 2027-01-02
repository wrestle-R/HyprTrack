"""Exercise the public shell entry point in disposable homes without downloading a binary."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).parents[1] / "public/install.sh"
# Same path, spaces and executable permissions as a real first launch.
APP = b"""#!/usr/bin/env bash
set -eu
if [[ -e "$HOME/already-open" ]]; then exit 0; fi
dir="$HOME/.local/bin/hyprtrack/collector"
mkdir -p "$dir"
cat > "$dir/hyprtrack-monitor.py" <<'WORKER'
#!/bin/bash
exec 8>"${0%/*}/hyprtrack.db.lock"
flock -n 8 || exit 1
echo running >> "$HOME/runs"
exec sleep 60
WORKER
chmod 755 "$dir/hyprtrack-monitor.py"
echo "HyprTrack collector script is available at $dir/hyprtrack-monitor.py." >&2
"""
CURL = """#!/usr/bin/env bash
set -eu
[[ "$*" = *"/releases/download/v2.8.1/HyprTrack.Desktop_2.8.1_amd64.AppImage"* ]]
echo hit >> "$HOME/downloads"
cp "$HOME/fixture" "${!#}"
"""

class Install(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="test home ")
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.bin = self.root / ".local/bin/hyprtrack-desktop.AppImage"
        self.entry = self.root / ".config/autostart/hyprtrack-recorder.desktop"
        self.env = dict(HOME=folder.name, PATH=folder.name + ":/usr/bin:/bin",
                        DISPLAY=":99", XDG_CURRENT_DESKTOP="GNOME")
        (self.root/'curl').write_text(CURL)
        (self.root/'curl').chmod(0o755)
        (self.root/'fixture').write_bytes(APP)
        self.script = SOURCE.read_text().replace(
            "ca54145cd70e96d1118edad3685bcd085479e11aa1861cdf1bbeec1bd7added8",
            hashlib.sha256(APP).hexdigest())

    def install(self, *options, ok=True):
        import signal
        proc = subprocess.Popen(["bash","-s","--", *options], env=self.env, cwd=self.root,
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                text=True, start_new_session=True)
        def close_group():
            try:
                os.killpg(proc.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
        self.stop_session = close_group
        self.addCleanup(close_group)
        out, err = proc.communicate(self.script, timeout=15)
        self.assertEqual(proc.returncode == 0, ok, out + err)
        return out + err

    def test_xdg_login_and_second_install(self):
        self.install()
        self.assertIn(f'Exec="{self.bin.parent}/hyprtrack/collector/hyprtrack-monitor.py"', self.entry.read_text())
        if shutil.which("desktop-file-validate"):
            subprocess.run(["desktop-file-validate",self.entry], check=True)
        (self.root/"already-open").touch()
        self.install("--autostart")
        self.assertEqual((self.root/"runs").read_text(),"running\n")
        self.assertEqual((self.root/"downloads").read_text(),"hit\n")
        self.install("--disable-autostart")
        self.assertFalse(self.entry.exists())
        self.assertTrue(self.bin.exists())

    def test_xdg_command_restarts_recorder_at_next_login(self):
        import shlex
        import time
        self.install()
        command = next(line[5:] for line in self.entry.read_text().splitlines() if line.startswith("Exec="))
        # End the disposable install session before launching the saved command.
        self.stop_session()
        # Wait for the old process to release the recorder lock before login.
        import fcntl
        with (self.bin.parent / "hyprtrack/collector/hyprtrack.db.lock").open() as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
        runs = self.root / "runs"
        self.assertEqual(runs.read_text(), "running\n")
        worker = subprocess.Popen(shlex.split(command), env=self.env, cwd=self.root)
        try:
            deadline = time.monotonic() + 5
            while worker.poll() is None and time.monotonic() < deadline:
                if runs.read_text() == "running\nrunning\n":
                    break
                time.sleep(0.05)
            self.assertIsNone(worker.poll())
            self.assertEqual(runs.read_text(), "running\nrunning\n")
        finally:
            worker.terminate()
            worker.wait(timeout=5)

    def test_native_startup_and_removal(self):
        for backend, path, marker in (
            ("sway","sway/config",'exec "'),
            ("niri","niri/config.kdl", r'spawn-at-startup "sh" "-c" "exec \"'),
            ("Hyprland","hypr/hyprland.conf","exec-once = "),
            ("Hyprland","hypr/hyprland.lua","hl.on("),
        ):
            with self.subTest(desktop=path):
                self.env['XDG_CURRENT_DESKTOP'] = backend
                config = self.root / '.config' / path
                config.parent.mkdir(parents=True, exist_ok=True)
                initial = '-- original' if path.endswith('.lua') else ''
                config.write_text(initial)
                self.install("--autostart")
                self.install("--autostart")
                self.assertEqual(config.read_text().count('hyprtrack-monitor.py'),1)
                self.assertIn(marker,config.read_text())
                if path.endswith('.lua') and shutil.which("luac"):
                    subprocess.run(["luac","-p",config], check=True)
                self.assertFalse(self.entry.exists())
                self.install("--disable-autostart")
                self.assertEqual(config.read_text(),initial)

    def test_existing_lua_and_linked_file_survive(self):
        self.env.update(HYPRLAND_INSTANCE_SIGNATURE="test")
        config = self.root/'.config/hypr/hyprland.lua'
        extra = config.parent/'custom/execs.lua'
        extra.parent.mkdir(parents=True)
        config.write_text("require('custom.execs')")
        original = 'hl.exec_cmd("$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py")'
        extra.write_text(original)
        self.install("--autostart")
        self.install("--disable-autostart")
        self.assertEqual(config.read_text(),"require('custom.execs')")
        self.assertEqual(extra.read_text(),original)
        extra.write_text('-- user file')
        config.unlink()
        config.symlink_to(extra)
        self.install("--autostart",ok=False)
        self.assertTrue(config.is_symlink())
        self.assertEqual(extra.read_text(),'-- user file')

    def test_upgrade_waits_for_the_new_recorder_and_its_companions(self):
        self.bin.parent.mkdir(parents=True)
        self.bin.write_text("old AppImage")
        script = self.bin.parent / "hyprtrack/collector/hyprtrack-monitor.py"
        script.parent.mkdir(parents=True)
        script.write_text('#!/bin/bash\necho started > "$HOME/old"\nexec sleep 10\n')
        script.chmod(0o755)
        log = self.root / ".local/state/hyprtrack/desktop.log"
        log.parent.mkdir(parents=True)
        log.write_text(f"HyprTrack collector script is available at {script}.\n")
        delayed = APP.replace(b"set -eu", b"set -eu\nsleep 0.7")
        self.script = self.script.replace(hashlib.sha256(APP).hexdigest(), hashlib.sha256(delayed).hexdigest())
        (self.root/"fixture").write_bytes(delayed)
        self.install("--replace", "--autostart")
        self.assertFalse((self.root/"old").exists())
        self.assertEqual((self.root/"runs").read_text(), "running\n")

    def test_failed_upgrade_does_not_start_stale_recorder(self):
        self.install("--no-autostart")
        failed = b"#!/bin/bash\nexit 1\n"
        self.script = self.script.replace(hashlib.sha256(APP).hexdigest(), hashlib.sha256(failed).hexdigest())
        (self.root/"fixture").write_bytes(failed)
        self.assertIn("could not export", self.install("--replace", "--autostart", ok=False))
        self.assertIn("could not export", self.install("--autostart", ok=False))
        self.assertFalse((self.root/"runs").exists())
        self.assertFalse(self.entry.exists())

    def test_checksum_failure_preserves_old_file(self):
        self.bin.parent.mkdir(parents=True)
        self.bin.write_text("previous")
        self.install(ok=False)
        self.assertFalse((self.root/'downloads').exists())
        (self.root/'fixture').write_text('truncated')
        self.assertIn("Checksum failed",self.install("--replace",ok=False))
        self.assertEqual(self.bin.read_text(),"previous")
        self.assertFalse(self.entry.exists())

    def test_dashboard_only_and_repeat_install_respect_opt_out(self):
        self.install("--no-autostart")
        self.install()
        self.assertFalse(self.entry.exists())
        self.assertFalse((self.root/'runs').exists())
        self.entry.parent.mkdir(parents=True)
        self.entry.write_text("custom")
        self.install("--autostart",ok=False)
        self.install("--disable-autostart")
        self.assertEqual(self.entry.read_text(),"custom")

    def mac(self, cpu="arm64", system="15.3"):
        self.env.update(HYPRTRACK_ALLOW_UNSIGNED_MAC="1", TMPDIR=str(self.root))
        for name, body in {
            "uname": f'if [ "$1" = -s ]; then echo Darwin; else echo {cpu}; fi',
            "sw_vers": f'echo {system}',
            "shasum": "exec sha256sum",
            "curl": '''echo "$*" >> "$HOME/downloads"
case "${!#}" in
  */SHA256SUMS) cp "$HOME/sums" "${!#}" ;;
  *.dmg) cp "$HOME/fixture" "${!#}" ;;
  *) exit 99 ;;
esac''',
        }.items():
            path = self.root / name
            path.write_text("#!/bin/bash\nset -eu\n" + body + "\n")
            path.chmod(0o755)

    def test_mac_requires_explicit_consent_before_downloading(self):
        self.mac()
        del self.env["HYPRTRACK_ALLOW_UNSIGNED_MAC"]
        self.assertIn("HYPRTRACK_ALLOW_UNSIGNED_MAC=1", self.install("--autostart", ok=False))
        self.assertFalse((self.root/"downloads").exists())
        self.assertFalse((self.root/"Applications").exists())

    def test_unsupported_mac_stops_before_downloading(self):
        self.mac(cpu="ppc")
        self.assertIn("Intel or Apple Silicon", self.install(ok=False))
        self.mac(system="12.5")
        self.assertIn("macOS 13", self.install(ok=False))
        self.assertFalse((self.root/"downloads").exists())

    def test_mac_checksums_and_architecture(self):
        app = self.root / "Applications/HyprTrack Desktop.app"
        app.mkdir(parents=True)
        sentinel = app / "sentinel"
        sentinel.write_text("original")
        for cpu, arch in [("arm64", "aarch64"), ("x86_64", "x64")]:
            self.mac(cpu=cpu)
            name = f"HyprTrack.Desktop_2.8.1_{arch}.dmg"
            entry = f"{hashlib.sha256(APP).hexdigest()}  {name}\n"
            for manifest in ("", entry + entry, entry.replace("2.8.1", "2.5.0"), f"{'0'*64}  {name}\n"):
                with self.subTest(cpu=cpu, manifest=manifest):
                    (self.root/"sums").write_text(manifest)
                    self.assertIn("Checksum failed", self.install("--replace", ok=False))
                    downloads = (self.root/"downloads").read_text().splitlines()
                    url = "https://github.com/wrestle-R/HyprTrack/releases/download/macos-v2.8.1/"
                    self.assertIn(url + "SHA256SUMS", downloads[-2])
                    self.assertIn(url + name, downloads[-1])
                    self.assertEqual(sentinel.read_text(), "original")
                    self.assertEqual(list(self.root.glob("hyprtrack.*")), [])

    def test_mac_preserves_linked_app(self):
        self.mac()
        app = self.root / "Applications/HyprTrack Desktop.app"
        app.parent.mkdir()
        app.symlink_to(self.root/"unrelated")
        self.assertIn("linked app", self.install("--replace", ok=False))
        self.assertTrue(app.is_symlink())
        self.assertFalse((self.root/"downloads").exists())

if __name__ == "__main__":
    unittest.main()
