package app.hyprtrack

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Launcher extras are untrusted. Only accept routes used by a widget or reminder.
// Opening the scanner always requires deliberate navigation inside the app.
private fun Intent.entryPage() = getStringExtra("page")?.takeIf {
    it in listOf(TODAY, INSIGHTS, FLOW, APPS, FOCUS, "Limits")
} ?: TODAY

class MainActivity : ComponentActivity() {
    private val destination = mutableStateOf(TODAY)
    private var updates: Job? = null
    private val widgetPeriod = mutableStateOf<String?>(null)
    private val entry = mutableIntStateOf(0)

    private fun Intent.widgetRange(): String? {
        val kind = WidgetKind.entries.firstOrNull { it.name == getStringExtra("fromWidget") } ?: return null
        return if (kind == WidgetKind.Week) "Last 7 days" else TODAY
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        destination.value = savedInstanceState?.getString("tab") ?: intent.entryPage()
        widgetPeriod.value = savedInstanceState?.getString("widgetPeriod") ?: intent.widgetRange()
        enableEdgeToEdge()
        setContent {
            prefVersion()
            val secure = tracker.prefs.getBoolean("secureScreen", false)
            androidx.compose.runtime.LaunchedEffect(secure) {
                val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
                if (secure) window.addFlags(flag) else window.clearFlags(flag)
                if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!secure)
            }
            val model by tracker.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
            // A widget tap opens this phone, even if a live desktop report was in front.
            key(entry.intValue) {
                Dashboard(model, destination.value, widgetPeriod.value) { destination.value = it }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        updates = lifecycleScope.launch {
            while (true) {
                tracker.refresh()
                delay(MINUTE)
            }
        }
    }
    override fun onPause() {
        updates?.cancel()
        super.onPause()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("tab",destination.value)
        outState.putString("widgetPeriod",widgetPeriod.value)
        super.onSaveInstanceState(outState)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        destination.value = intent.entryPage()
        widgetPeriod.value = intent.widgetRange()
        if (widgetPeriod.value != null) entry.intValue++
    }
}
