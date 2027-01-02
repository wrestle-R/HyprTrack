package app.hyprtrack

import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

private val methods = linkedMapOf("off" to "Off", "local" to "Local network", "direct" to "Direct internet")
private val explanations = mapOf(
    "off" to "Keep pairings, stop sharing.",
    "local" to "Shared Wi-Fi, hotspot or system Tailscale.",
    "direct" to if (BuildConfig.DIRECT_CONFIGURED)
        "Encrypted across networks. Cloudflare can see IPs and connection times."
    else "Unavailable in this build."
)

internal fun decodePairCode(text: String): String {
    val code = text.trim()
    require(code.length in 5..5500 && code.startsWith("HT1."))
    return String(java.util.Base64.getUrlDecoder().decode(code.substring(4)), Charsets.UTF_8)
}

internal fun checkedInvite(raw: String, now: Long = System.currentTimeMillis()): JSONObject {
    require(raw.length in 1..4096)
    val offer = JSONObject(raw)
    require(offer.getInt("version") == 1 && offer.getLong("expires") in (now / 1000 + 1)..(now / 1000 + 150))
    require(offer.getString("mode") in listOf("local","direct"))
    val token = Regex("[A-Za-z0-9_-]{43}")
    require(token.matches(offer.getString("id")) && token.matches(offer.getString("nonce")))
    val name = offer.getString("name")
    require(name.isNotBlank() && name.length <= 96 && name.none { it.isISOControl() || it in '\u202A'..'\u202E' })
    return offer
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ConnectPage(scan: Boolean, close: () -> Unit, preferences: Boolean = false) {
    val context = LocalContext.current
    val status by Connect.state.collectAsState(context = Dispatchers.Main.immediate)
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var routeChange by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<Peer?>(null) }
    var launched by rememberSaveable { mutableStateOf(false) }

    fun change(cmd: JSONObject, paired: Boolean = false, startLocal: Boolean = false) {
        if (busy) return
        busy = true
        routeChange = cmd.optString("op") == "mode"
        message = if (paired) "Approve this phone on your desktop before the code expires." else null
        scope.launch {
            try {
                val ok = (!startLocal || Connect.enableFirstLocal()) && Connect.change(cmd)
                message = when {
                    ok && paired -> "Paired. Choose the desktop above your report."
                    ok -> null
                    paired && status.mode == "direct" -> "Pairing failed. Check internet access and approve a fresh code on the desktop."
                    paired -> "Can’t reach the desktop. Check Wi-Fi or Tailscale on both devices, or choose Direct internet on both. Use a fresh code."
                    else -> "Couldn’t change the connection. Check network access and try again."
                }
                if (ok && paired && scan) close()
            } finally { busy = false }
        }
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        pending = runCatching { checkedInvite(raw) }.getOrNull()
        message = if (pending == null) "This code is invalid or expired. Show a new code in desktop Settings → Devices." else null
    }
    fun launchScanner() {
        denied = false
        routeChange = false
        message = null
        scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setOrientationLocked(false).setBeepEnabled(false).setBarcodeImageEnabled(false)
            .setPrompt("Scan the QR code in desktop Settings → Devices"))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) launchScanner() else denied = true
    }
    fun requestCamera() {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            launchScanner()
        else camera.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(scan) {
        if (scan && !launched) { launched = true; requestCamera() }
    }

    @Composable fun feedback() {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Gap(8); Note(it, color = accent) }
    }

    @Composable fun routes() {
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            for ((key, label) in methods) {
                val enabled = !busy && !status.error && available(key)
                Row(Modifier.fillMaxWidth().selectable(selected = key == status.mode, enabled = enabled,
                    role = Role.RadioButton, onClick = { change(operation("mode").put("mode",key)) })
                    .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.titleMedium, color = if (enabled) ink else hint)
                        Note(explanations.getValue(key))
                    }
                    RadioButton(key == status.mode, null, enabled = enabled, modifier = Modifier.padding(start = 14.dp))
                }
            }
        }
        if (status.mode != "off" && status.devices.any { !it.paused }) {
            val enabled by SharingService.enabled.collectAsState()
            SettingSwitch("Background sync", "Keep paired devices connected with a notification. Uses mobile data when needed.", enabled) {
                if (it) SharingService.enable(context.tracker) else SharingService.disable(context.tracker)
            }
            if (SharingService.blocked.collectAsState().value) Note("Android blocked background sync. Try again with the app open.")
        }
        if (routeChange) feedback()
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Title(if (preferences) "Connection preferences" else "Connected devices", 22,
                    modifier = Modifier.weight(1f).semantics { heading() })
            }
            if (preferences) {
                routes()
                Rule()
                Title("Connected devices", 19, modifier = Modifier.semantics { heading() })
            }
            Gap()
            Note("Desktop → Settings → Devices → Pair a phone")
            Gap()
            Button(onClick = { requestCamera() }, enabled = !busy && !status.error,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Scan desktop QR code") }
            OutlinedButton(onClick = { paste = true }, enabled = !busy && !status.error,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Paste pairing code") }
            if (denied) SettingAction("Open camera settings", "Allow Camera, then scan the desktop code again.") {
                context.launchSafely(context.appDetails())
            }
            if (!routeChange) feedback()
            if (status.error) {
                SettingAction("Reset connections", "Secure pairing storage is unavailable. Reset to pair again.", true) {
                    remove = "reset"
                }
            }
            Gap(10)
            Note(stringResource(R.string.sharing_availability))
            for (peer in status.devices) key(peer.id) {
                Gap()
                HorizontalDivider()
                Gap()
                Title(peer.name, 19)
                val system = when (peer.platform) {
                    "darwin" -> "macOS"
                    "linux" -> "Linux"
                    "windows" -> "Windows"
                    else -> "Desktop"
                }
                Note(system + " · " + when {
                    peer.paused -> "Disconnected by you"
                    peer.online -> "Connected · " + (methods[peer.route] ?: peer.route) + " · " + peer.latency + " ms"
                    status.mode == "off" -> "Paired · Sync off"
                    else -> "Offline · Waiting for the desktop"
                }, color = if (peer.online) accent else hint)
                if (!peer.online && peer.lastConnected > 0) {
                    val stamp = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    Note("Last connected " + stamp.format(Date(peer.lastConnected)))
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !busy && status.mode != "off", onClick = {
                        change(operation(if (peer.online) "disconnect" else "reconnect", peer.id))
                    }) { Text(if (peer.online) "Disconnect" else "Reconnect") }
                    TextButton(onClick = { rename = peer }) { Text("Rename") }
                    TextButton(onClick = { remove = peer.id }) { Text("Revoke") }
                }
            }
            if (status.devices.isNotEmpty()) {
                SettingAction("Disconnect all", "Pause access until you reconnect each desktop.") {
                    change(operation("disconnect","*"))
                }
                SettingAction("Revoke all devices", "Require new pairing codes for every desktop.", true) { remove = "*" }
            }
            if (!preferences) {
                Rule()
                Title("Connection preferences", 19, modifier = Modifier.semantics { heading() })
                Gap(6)
                routes()
            }
            Gap()
        }
    }
    if (paste) {
        var code by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { paste = false }, title = { Title("Paste pairing code") },
            text = { Column {
                OutlinedTextField(code, { code = it.take(5501); invalid = false },
                    label = { Text("One-time code") }, singleLine = true, isError = invalid,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Password))
                if (invalid) Note("Invalid or expired. Copy a fresh code.")
            } },
            confirmButton = { TextButton(enabled = code.isNotBlank(), onClick = {
                pending = runCatching { checkedInvite(decodePairCode(code)) }.getOrNull()
                invalid = pending == null
                if (!invalid) { paste = false; message = null }
            }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { paste = false }) { Text("Cancel") } })
    }
    pending?.let { offer ->
        InviteConfirmation(offer, status, dismiss = { pending = null }) { startLocal ->
            pending = null
            change(operation("pair").put("qr", offer.toString()), paired = true, startLocal = startLocal)
        }
    }
    rename?.let { peer ->
        var name by remember(peer) { mutableStateOf(peer.name) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Title("Rename desktop") },
            text = { OutlinedTextField(name, { name = it.take(48) }, label = { Text("Device name") }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(),onClick = {
                rename = null
                change(operation("rename",peer.id).put("name",name.trim()))
            }) { Text("Save") } }, dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } })
    }
    remove?.let { id ->
        Confirmation(if (id == "reset") "Reset connections?" else "Revoke access?",
            "You’ll need a new code to connect again. Your local history stays on this phone.",
            if (id == "reset") "Reset" else "Revoke", { remove = null }) {
            if (id == "reset") scope.launch { Connect.reset() } else change(operation("revoke", id))
        }
    }
}

private fun available(mode: String) = mode != "direct" || BuildConfig.DIRECT_CONFIGURED

// Keep the scanned code in this live dialog only. An existing route or saved
// desktop always requires a separate, deliberate change in preferences.
@Composable internal fun InviteConfirmation(
    offer: JSONObject, status: LinkState, dismiss: () -> Unit, pair: (Boolean) -> Unit
) {
    val mode = offer.getString("mode")
    val firstLocal = mode == "local" && status.mode == "off" && status.devices.isEmpty()
    val route = methods.getValue(mode)
    val expires = offer.getLong("expires") * 1000
    var expired by remember(offer) { mutableStateOf(System.currentTimeMillis() >= expires) }
    LaunchedEffect(offer) {
        delay((expires - System.currentTimeMillis()).coerceAtLeast(0L))
        expired = true
    }
    val problem = when {
        expired -> "This code has expired. Show a new code on your desktop."
        status.error -> "Secure pairing storage is unavailable. Reset connections before pairing."
        !available(mode) -> "$route is unavailable in this build. Choose another method on both devices."
        mode != status.mode && !firstLocal -> "Choose $route in Connection preferences, then use a fresh code."
        else -> null
    }
    AlertDialog(
        onDismissRequest = dismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Title("Pair with ${offer.getString("name")}?", 21, modifier = Modifier.semantics { heading() })
                Gap()
                Text(route, style = MaterialTheme.typography.titleMedium)
                if (!expired) {
                    val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(expires))
                    Note("One-time code expires at $time.")
                }
                Gap()
                if (firstLocal && problem == null) {
                    Text("Enable sharing over Wi-Fi or your system tunnel.")
                    Gap()
                }
                Text(problem ?: "Approve on the desktop to share reports both ways.")
            }
        },
        confirmButton = {
            if (problem == null) TextButton(onClick = {
                // Also check at the tap, including after returning from the background.
                if (System.currentTimeMillis() >= expires) expired = true else pair(firstLocal)
            }) { Text(if (firstLocal) "Enable local sharing and pair" else "Pair") }
            else TextButton(onClick = dismiss) { Text("Got it") }
        },
        dismissButton = {
            if (problem == null) TextButton(onClick = dismiss) { Text("Cancel") }
        }
    )
}
