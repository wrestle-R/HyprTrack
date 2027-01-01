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
replace(main / "res/values/strings.xml", '>HyprTrack<', '>HyprTrack Demo<')
shutil.copy("app/src/androidTest/java/app/hyprtrack/SyntheticHistory.kt", code)
replace(code / "MainActivity.kt", "while (true) {", """
            if (!tracker.prefs.getBoolean("synthetic", false)) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    // Include a full year even when the walkthrough crosses New Year's Day.
                    tracker.prefs.edit().putString("retention", Retention.ALL.name).commit()
                    SyntheticHistory.seed(tracker, 367, wellbeing = true)
                    tracker.prefs.edit().putBoolean("synthetic", true)
                        .putBoolean("setupComplete", true).putString("theme", "original").commit()
                }
            }
            while (true) {""")
# The launcher and editor consume the same local State as the dashboard. Restrict
# the fixture to this package and the isolated build above, including after a process restart.
replace(code / "Tracker.kt", "val labels = state.value.labels.ifEmpty { appLabels() }",
        "val labels = SyntheticHistory.labels")
replace(code / "Tracker.kt", "val next = State(allowed = hasUsageAccess(),",
        'val next = State(allowed = prefs.getBoolean("synthetic", false),')
# Do not flip the display back to the absent system grant during a refresh.
# The private demo can only show seeded data. Keep the actual collection guard
# below this assignment tied to the real Android permission.
replace(code / "Tracker.kt", "state.value.copy(refreshing = true, allowed = allowed)",
        'state.value.copy(refreshing = true, allowed = prefs.getBoolean("synthetic", false))')
# The recorded laptop is a local example. Never weaken the live report's secure
# window or pretend there is a paired peer. Keep this code outside every APK
# built by the normal pipeline.
shutil.copy("ci/WalkthroughReport.kt", code)
replace(code / "LiveReports.kt", "DeviceRange(s,from,through,null,content)",
        "WalkthroughReport(s,from,through,content)")
replace(code / "LiveReports.kt",
        "DeviceRange(s, LocalDate.of(year,1,1), minOf(s.today, LocalDate.of(year,12,31)),year)",
        "WalkthroughReport(s, LocalDate.of(year,1,1), minOf(s.today, LocalDate.of(year,12,31)))")
replace(code / "DesktopTimeline.kt", "    return key(source.peer, date, source.phone != null) {", """
    if (source.peer == "walkthrough") return remember(desktop, local, expected, source.phone != null) {
        val result = TimelineDetail(desktop, desktop = desktop)
        if (source.phone == null) result else result.withPhone(local, expected)
    }
    return key(source.peer, date, source.phone != null) {""")
