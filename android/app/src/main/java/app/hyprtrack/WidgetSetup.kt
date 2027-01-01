package app.hyprtrack

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID
import android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.core.graphics.withScale
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val KIND = "kind"
private const val LOOK = "look"
private const val PINNED = "app.hyprtrack.widget.PINNED"
private const val START = "app.hyprtrack.widget.START"
private const val ADD = "app.hyprtrack.widget.ADD"

internal fun Context.openWidgetEditor(kind: WidgetKind, id: Int = INVALID_APPWIDGET_ID) {
    launchSafely(Intent(this,WidgetSetupActivity::class.java)
        .setAction(if (id == INVALID_APPWIDGET_ID) ADD else AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
        .putExtra(KIND,kind.name).putExtra(EXTRA_APPWIDGET_ID,id))
}

/** Only the foreground editor draws an editable preview. The system picker uses static examples. */
@Composable internal fun WidgetPreview(
    kind: WidgetKind, look: WidgetLook, width: Int, height: Int, modifier: Modifier,
    placement: Int = INVALID_APPWIDGET_ID
) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val app = context.tracker
    val state by app.widgetState.collectAsStateWithLifecycle()
    val version = prefVersion()
    val settings = remember(state, version, config) { app.widgetSettings() }
    val resume = resumeVersion()
    val reading = remember(state, settings, kind, placement, resume, look, width, height) {
        readWidget(kind, app.widgetSnapshot(kind, state), settings, app.widgetHidden(placement))
    }
    val identities by app.identities.collectAsStateWithLifecycle()
    val icons by produceState<Map<String, Bitmap>>(emptyMap(), reading.apps, identities) {
        value = withContext(Dispatchers.IO) { app.widgetIcons(reading) }
    }
    val art = remember(settings, look, reading, icons, config) {
        WidgetArt(context, reading, look, settings, icons, allowStart = false)
    }
    Canvas(modifier.semantics { contentDescription = reading.description }) {
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            // Scale the finished layout to the editor, not the layout breakpoints.
            // A tall preview on a short screen must still show the tall widget.
            canvas.withScale(size.width / width, size.height / height) {
                art.draw(this, width.toFloat(), height.toFloat())
            }
        }
    }
}

// Android 12+ can provide a list of exact host sizes. Older launchers give a
// portrait and landscape range, normalized by Glance. Avoid guessing a grid size.
internal suspend fun Context.placementSize(id: Int): DpSize? = withContext(Dispatchers.IO) {
    val manager = GlanceAppWidgetManager(this@placementSize)
    val options = AppWidgetManager.getInstance(this@placementSize).getAppWidgetOptions(id)
    val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val width = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
        else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
    val height = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
        else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
    manager.getAppWidgetSizes(manager.getGlanceIdBy(id))
        .filter { it.width.value in 32f..1200f && it.height.value in 32f..1200f }
        .minByOrNull { kotlin.math.abs(it.width.value - width) + kotlin.math.abs(it.height.value - height) }
}

/** The launcher owns the ID. Until Save succeeds, back, dismissal and errors change nothing. */
class WidgetSetupActivity : ComponentActivity() {
    private var saving by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(EXTRA_APPWIDGET_ID,INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(EXTRA_APPWIDGET_ID,id)
        setResult(RESULT_CANCELED,result)
        val adding = intent.action == ADD && id == INVALID_APPWIDGET_ID
        val kind = if (adding) WidgetKind.entries.firstOrNull { it.name == intent.getStringExtra(KIND) }
            else if (id > 0) WidgetKind.find(this,id) else null
        if (kind == null || (kind == WidgetKind.Focus && !tracker.prefs.getBoolean("focusEnabled",false))) {
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        lifecycleScope.launch {
            if (!tracker.widgetState.value.ready) tracker.refresh()
        }
        setContent {
            HyprTheme {
                val initial by produceState<Pair<WidgetLook,DpSize?>?>(null, id) {
                    try {
                        value = if (adding) WidgetLook() to null else widgetLook(id) to placementSize(id)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        Toast.makeText(this@WidgetSetupActivity,"Couldn't open this widget.",Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
                BackHandler(saving) { }
                Surface(Modifier.fillMaxSize(),color=base) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.Center) {
                        val look = initial
                        if (look == null) CircularProgressIndicator()
                        else WidgetEditor(kind,look.first,!adding,saving,error, actualSize = look.second, placement = id,
                            onCancel = { if (!saving) finish() },
                            onSave = { chosen ->
                                if (!saving) lifecycleScope.launch {
                                    saving = true
                                    error = null
                                    try {
                                        if (adding) {
                                            if (requestPin(kind,chosen)) finish()
                                            else error = "Long press the home screen and choose Widgets, then HyprTrack."
                                        } else {
                                            saveWidgetLook(kind,id,chosen)
                                            setResult(RESULT_OK,result)
                                            finish()
                                        }
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) {
                                        error = if (adding) "Couldn’t open the launcher. Try adding it from Widgets."
                                            else "Couldn’t update this widget. Check it’s still on your home screen."
                                    } finally { saving = false }
                                }
                            })
                    }
                }
            }
        }
    }

    private suspend fun requestPin(kind: WidgetKind, look: WidgetLook): Boolean {
        val host = AppWidgetManager.getInstance(this)
        if (!host.isRequestPinAppWidgetSupported) return false
        val preview = withContext(Dispatchers.IO) {
            val settings = tracker.widgetSettings()
            val data = readWidget(kind, tracker.widgetSnapshot(kind, tracker.widgetState.value), settings)
            widgetViews(INVALID_APPWIDGET_ID, data, look, settings, widgetIcons(data),kind.columns * 84f - 16f,152f)
        }
        // The system supplies the new appWidgetId. One explicit, one-shot callback per pin
        // avoids sharing or applying an abandoned draft to the next placement.
        val callback = Intent(this, WidgetActions::class.java).setAction(PINNED)
            .setData(("hyprtrack://pin/" + UUID.randomUUID()).toUri())
            .putExtra(KIND,kind.name).putExtra(LOOK,look.encoded())
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(this,0,callback,PendingIntent.FLAG_ONE_SHOT or mutable)
        val extras = Bundle().apply { putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW,preview) }
        return host.requestPinAppWidget(kind.component(this),extras,pending).also { if (!it) pending.cancel() }
    }
}

class WidgetActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_APPWIDGET_ID,INVALID_APPWIDGET_ID)
        if (id <= 0) return
        val kind = WidgetKind.find(context,id) ?: return
        val app = context.tracker
        val result = goAsync()
        app.scope.launch {
            try {
                when (intent.action) {
                    PINNED -> if (intent.getStringExtra(KIND) == kind.name) {
                        app.saveWidgetLook(kind,id,WidgetLook.decode(intent.getStringExtra(LOOK)))
                    }
                    START -> if (kind == WidgetKind.Focus && !app.widgetHidden(id)) {
                        // A stale host tap cannot silently start a different preset.
                        // Tracker serializes starts and rechecks the timer and break.
                        val minutes = intent.getIntExtra("minutes", 0)
                        if (minutes == app.prefs.getInt("focusMinutes", 25).coerceIn(1, 180)) {
                            app.startFocus(minutes).join()
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(app,"Couldn’t update the widget. Open HyprTrack to try again.",Toast.LENGTH_LONG).show()
                }
            } finally { result.finish() }
        }
    }

    companion object {
        fun start(context: Context, id: Int, minutes: Int): PendingIntent {
            val action = Intent(context, WidgetActions::class.java).setAction(START)
                .setIdentifier("focus-$id-$minutes").putExtra(EXTRA_APPWIDGET_ID, id).putExtra("minutes", minutes)
            return PendingIntent.getBroadcast(context,id,action,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
