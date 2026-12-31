package app.hyprtrack.upgrade;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AppOpsManager;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.os.Debug;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * Run after replacing the debug app with the optimized APK on a disposable emulator.
 * Only use platform APIs to interact with the target. R8 can rename or remove
 * anything from its classpath, including the Compose test hooks.
 */
public final class OptimizedUpgrade extends Instrumentation {
    private static final int NO_APP_WINDOW = -1;
    private static final int DATAFLOW = 1;
    private static final int SETTINGS = 2;
    private static final int BOTH_TABS = DATAFLOW | SETTINGS;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        require(args != null && "true".equals(args.getString("disposable")), "Expected CI fixture");
        start();
    }

    @Override public void onStart() {
        Bundle results = new Bundle();
        try {
            waitForIdleSync();
            dashboardAfterUpgrade();
        } catch (Throwable failure) {
            Log.e("HTUpgrade", "Optimized dashboard test failed", failure);
            results.putString("failure", failure.toString());
            finish(Activity.RESULT_CANCELED, results);
            return;
        }
        results.putString("upgrade", "passed");
        finish(Activity.RESULT_OK, results);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static int visibleTabs(AccessibilityNodeInfo node) {
        int tabs = 0;
        if (node.isVisibleToUser() && node.getText() != null) {
            if ("Dataflow".contentEquals(node.getText())) tabs |= DATAFLOW;
            if ("Settings".contentEquals(node.getText())) tabs |= SETTINGS;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                tabs |= visibleTabs(child);
            } finally {
                child.recycle();
            }
            if (tabs == BOTH_TABS) break;
        }
        return tabs;
    }

    // Android's active accessibility window can differ from the input-focused
    // app window, particularly after a tablet has just rebooted. Inspect only
    // the focused app and never combine observations from separate frames.
    private static int dashboardTabs(UiAutomation reader, String pkg) {
        List<AccessibilityWindowInfo> windows = reader.getWindows();
        try {
            for (AccessibilityWindowInfo window : windows) {
                if (!window.isFocused() || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                try {
                    if (root.getPackageName() != null && pkg.contentEquals(root.getPackageName())) {
                        return visibleTabs(root);
                    }
                } finally {
                    root.recycle();
                }
            }
            return NO_APP_WINDOW;
        } finally {
            for (AccessibilityWindowInfo window : windows) window.recycle();
        }
    }

    private static void sample(String screen) {
        // The instrumentation process stays alive. Include the test runner
        // in both measurements and leave the app's normal job schedule alone.
        SystemClock.sleep(2_000);
        long start = SystemClock.elapsedRealtime();
        long cpu = Process.getElapsedCpuTime();
        SystemClock.sleep(15_000);
        Log.i("HTMetrics", "optimized=" + screen +
                " elapsed_ms=" + (SystemClock.elapsedRealtime() - start) +
                " cpu_ms=" + (Process.getElapsedCpuTime() - cpu) + " pss_kib=" + Debug.getPss());
    }

    private void dashboardAfterUpgrade() {
        Context app = getTargetContext();
        String pkg = app.getPackageName();
        require("app.hyprtrack".equals(pkg), "Wrong package");
        require((app.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0, "Still debug");
        SharedPreferences settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE);
        require(settings.getBoolean("setupComplete", false) && settings.getLong("testStart", 0) > 0,
                "Upgrade lost the settings from the reboot test");
        require(app.getDatabasePath("history.db").length() > 0, "History file missing");
        require(app.getSystemService(AppOpsManager.class).unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkg) == AppOpsManager.MODE_ALLOWED,
                "Usage Access did not survive the update");
        require(app.getPackageManager().resolveContentProvider(pkg + ".snapshot", 0) != null,
                "Wrapped sharing unavailable");

        UiAutomation reader = getUiAutomation();
        AccessibilityServiceInfo service = reader.getServiceInfo();
        service.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        reader.setServiceInfo(service);
        Intent home = app.getPackageManager().getLaunchIntentForPackage(pkg);
        require(home != null, "No launcher activity");
        Activity activity = startActivitySync(home);
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        int tabs = NO_APP_WINDOW;
        while (SystemClock.elapsedRealtime() < deadline) {
            tabs = dashboardTabs(reader, pkg);
            if (tabs == BOTH_TABS && activity.hasWindowFocus()) break;
            SystemClock.sleep(150);
        }
        // Record only display and assertion flags. Never dump the contents of
        // the dashboard or any other window into a diagnostic log.
        require(tabs == BOTH_TABS && activity.hasWindowFocus() && !activity.isFinishing(), "Optimized dashboard did not appear" +
                " interactive=" + app.getSystemService(PowerManager.class).isInteractive() +
                " locked=" + app.getSystemService(KeyguardManager.class).isKeyguardLocked() +
                " focused=" + activity.hasWindowFocus() + " target=" + (tabs >= 0) +
                " dataflow=" + (tabs >= 0 && (tabs & DATAFLOW) != 0) +
                " settings=" + (tabs >= 0 && (tabs & SETTINGS) != 0));
        JobInfo job = app.getSystemService(JobScheduler.class).getPendingJob(104);
        require(job != null && job.isPersisted(), "Missing background refresh after update");

        sample("dashboard");
        runOnMainSync(activity::finish);
        waitForIdleSync();
        sample("closed");

        // Initializing the public gomobile entry loads its JNI bridge. Never
        // connect to a network or create a pairing just to verify packaging.
        try {
            Class.forName("mobile.Mobile", true, app.getClassLoader());
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("Connect binding missing", missing);
        }
    }
}
