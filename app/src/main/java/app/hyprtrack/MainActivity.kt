package app.hyprtrack

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val destination = mutableStateOf(TODAY)
    private var updates: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        destination.value = savedInstanceState?.getString("tab") ?: intent.getStringExtra("page") ?: TODAY
        enableEdgeToEdge()
        setContent {
            val model by tracker.state.collectAsState()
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
        destination.value = intent.getStringExtra("page") ?: TODAY
    }
}
