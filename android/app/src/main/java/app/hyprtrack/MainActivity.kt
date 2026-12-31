package app.hyprtrack

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        destination.value = savedInstanceState?.getString("tab") ?: intent.entryPage()
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent {
            val model by tracker.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
            Dashboard(model, destination.value) { destination.value = it }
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
        super.onSaveInstanceState(outState)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        destination.value = intent.entryPage()
    }
}
