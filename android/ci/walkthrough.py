"""Make a single-use debug fixture inside the disposable Actions checkout.

The signing and production jobs never call this script. The fixture cannot
take over the normal package, read usage events or connect to a real peer.
"""
from pathlib import Path
import os
import shutil

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("GITHUB_WORKFLOW") != "Synthetic walkthrough":
    raise SystemExit("Only run in the dedicated disposable workflow")

main = Path("app/src/main")
code = main / "java/app/hyprtrack"

def replace(path, old, new):
    text = path.read_text()
    assert text.count(old) == 1
    path.write_text(text.replace(old, new))

replace(Path("app/build.gradle.kts"), 'applicationId = "app.hyprtrack"',
        'applicationId = "app.hyprtrack.walkthrough"')
manifest = main / "AndroidManifest.xml"
manifest.write_text("\n".join(line for line in manifest.read_text().splitlines()
                              if "PACKAGE_USAGE_STATS" not in line and "android.permission.INTERNET" not in line))
replace(manifest, "    <queries>", '    <uses-permission android:name="android.permission.INTERNET" tools:node="remove"/>\n    <queries>')
replace(manifest, 'android:authorities="app.hyprtrack.snapshot"',
        'android:authorities="app.hyprtrack.walkthrough.snapshot"')
replace(main / "res/values/strings.xml", '>HyprTrack<', '>HyprTrack Demo<')
shutil.copy("app/src/androidTest/java/app/hyprtrack/SyntheticHistory.kt", code)
replace(code / "MainActivity.kt", "while (true) {", """
            if (!tracker.prefs.getBoolean("synthetic", false)) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    SyntheticHistory.seed(tracker, 60, wellbeing = true)
                    tracker.prefs.edit().putBoolean("synthetic", true)
                        .putBoolean("setupComplete", true).putString("theme", "original").commit()
                }
            }
            while (true) {""")
replace(code / "MainActivity.kt", "Dashboard(model, destination.value, widgetPeriod.value)",
        "Dashboard(model.copy(allowed = true, labels = SyntheticHistory.labels), destination.value, widgetPeriod.value)")
