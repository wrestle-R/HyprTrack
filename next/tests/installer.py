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
"""
CURL = """#!/usr/bin/env bash
set -eu
[[ "$*" = *"/releases/download/v2.4.0/HyprTrack.Desktop_2.4.0_amd64.AppImage"* ]]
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
            "64168ef394a571a36129fa7110f427f27a7f197794dc23a21ff950faffb9d145",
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
        self.addCleanup(close_group)
        out, err = proc.communicate(self.script, timeout=15)
        self.assertEqual(proc.returncode == 0, ok, out + err)
        return out + err

    def test_xdg_login_and_second_install(self):
        self.install("--autostart")
        self.assertIn(f'Exec="{self.bin.parent}/hyprtrack/collector/hyprtrack-monitor.py"', self.entry.read_text())
        if shutil.which("desktop-file-validate"):
            subprocess.run(["desktop-file-validate",self.entry], check=True)
        self.install("--autostart")
        self.assertEqual((self.root/"runs").read_text(),"running\n")
        self.assertEqual((self.root/"downloads").read_text(),"hit\n")
        self.install("--disable-autostart")
        self.assertFalse(self.entry.exists())
        self.assertTrue(self.bin.exists())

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

    def test_checksum_failure_preserves_old_file(self):
        self.bin.parent.mkdir(parents=True)
        self.bin.write_text("previous")
        self.install(ok=False)
        self.assertFalse((self.root/'downloads').exists())
        (self.root/'fixture').write_text('truncated')
        self.assertIn("Checksum failed",self.install("--replace",ok=False))
        self.assertEqual(self.bin.read_text(),"previous")
        self.assertFalse(self.entry.exists())

    def test_no_implicit_recording_or_unrequested_replacement(self):
        self.install()
        self.assertFalse(self.entry.exists())
        self.assertFalse((self.root/'runs').exists())
        self.entry.parent.mkdir(parents=True)
        self.entry.write_text("custom")
        self.install("--autostart",ok=False)
        self.install("--disable-autostart")
        self.assertEqual(self.entry.read_text(),"custom")

    def test_unavailable_platform(self):
        (self.root/'uname').write_text('#!/bin/sh\necho Darwin\n')
        (self.root/'uname').chmod(0o755)
        self.assertIn('Mac build', self.install(ok=False))
        self.assertFalse(self.bin.parent.exists())

if __name__ == "__main__":
    unittest.main()
