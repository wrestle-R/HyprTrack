package app.hyprtrack

import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mobile.Host
import mobile.Mobile
import mobile.Node
import org.json.JSONObject

@Composable fun prefVersion(): Int {
    val prefs = LocalContext.current.tracker.prefs
    var version by remember(prefs) { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> version++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return version
}

internal class PairStorage(directory: File, private val alias: String = "hyprtrack.connect.1") {
    private val file = AtomicFile(File(directory, alias))
    private val vault get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(create: Boolean): SecretKey {
        (vault.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
    @Synchronized fun exists() = file.baseFile.exists()
    @Synchronized fun read(): ByteArray {
        if (!exists()) return byteArrayOf()
        val bytes = file.readFully()
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
    @Synchronized fun write(data: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        val output = file.startWrite()
        try {
            output.write(cipher.iv)
            output.write(cipher.doFinal(data))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
    @Synchronized fun clear() {
        vault.deleteEntry(alias)
        file.delete()
        check(!exists())
    }
}

internal data class Peer(val id: String, val name: String, val online: Boolean, val paused: Boolean,
    val route: String, val latency: Long, val platform: String, val lastConnected: Long)
internal data class LinkState(val mode: String = "off", val devices: List<Peer> = emptyList(),
    val auth: String = "", val error: Boolean = false, val generation: Long = 0)

internal fun operation(op: String, id: String = "") = JSONObject().put("op", op).put("id", id)
private const val unavailable = """{"error":"unavailable"}"""

/** The only persistence boundary for the Go engine. Queries never use this file. */
internal class PhoneHost(private val app: Tracker, private val store: PairStorage) : Host {
    @Volatile var failed = false
    @Volatile var retired = false
    override fun load(): ByteArray = try { store.read() } catch (_: Exception) {
        failed = true
        byteArrayOf(0) // Corruption must never silently generate a new identity.
    }
    @Synchronized override fun save(data: ByteArray) {
        if (retired || failed) return
        try { store.write(data) } catch (_: Exception) {
            failed = true
            // Fail closed even on the next process launch after a failed revocation.
            runCatching { store.clear() }
            changed()
        }
    }
    @Synchronized fun retire() { retired = true }
    override fun query(request: String): String {
        if (!Connect.serving || retired || failed) return unavailable
        return try {
            val result = runBlocking(Dispatchers.IO) {
                withTimeout(15_000L) { app.phoneReport(JSONObject(request)) }
            }
            if (Connect.serving && !retired && !failed) result else unavailable
        } catch (_: Exception) { unavailable }
    }
    override fun changed() {
        if (!retired) app.scope.launch { Connect.refresh(this@PhoneHost) }
    }
}

internal object Connect : DefaultLifecycleObserver {
    lateinit var app: Tracker
    private val storage by lazy { PairStorage(app.noBackupFilesDir) }
    private val lock = Mutex()
    private var host: PhoneHost? = null
    @Volatile private var node: Node? = null
    @Volatile var visible = false
        private set
    @Volatile private var background = false
    val serving get() = visible || background
    fun serviceRunning(running: Boolean) {
        background = running
        app.scope.launch {
            lock.withLock {
                if (serving && storage.exists()) openLocked()
                else if (!serving) {
                    state.value = state.value.copy(devices = state.value.devices.map { it.copy(online = false) })
                    closeLocked()
                } else if (background && !storage.exists()) SharingService.disable(app)
            }
        }
    }
    private var generation = 0L
    private var grace: Job? = null
    var signingIn = false
    val state = MutableStateFlow(LinkState())

    override fun onStart(owner: LifecycleOwner) {
        visible = true
        SharingService.restore(app)
        grace?.cancel()
        signingIn = false
        app.scope.launch {
            lock.withLock {
                if (visible && (node != null || storage.exists())) openLocked()
            }
        }
    }
    override fun onStop(owner: LifecycleOwner) {
        visible = false
        if (background) return
        state.value = state.value.copy(devices = state.value.devices.map { it.copy(online = false) })
        val waitForAuth = signingIn
        grace = app.scope.launch {
            if (waitForAuth) delay(120_000)
            lock.withLock { if (!serving) closeLocked() }
        }
    }

    private fun openLocked(): Node? {
        if (!serving) return null
        try {
            if (node == null) {
                val bridge = PhoneHost(app, storage)
                host = bridge
                node = Mobile.open(bridge, Build.MODEL.take(48), false)
                generation++
            }
            publishLocked()
        } catch (_: LinkageError) { fault() }
          catch (_: Exception) { fault() }
        return node
    }

    private fun closeLocked() {
        host?.retire()
        host = null
        val old = node
        node = null
        old?.close()
    }

    private fun fault() {
        closeLocked()
        SharingService.disable(app)
        ReportCache.clear()
        state.value = LinkState(error = true)
    }

    suspend fun refresh(sender: PhoneHost) = lock.withLock {
        if (sender === host && serving) {
            try { publishLocked() } catch (_: Exception) { fault() }
        }
    }

    private fun publishLocked() {
        val snapshot = JSONObject(node?.command(operation("status").toString()) ?: return)
        if (host?.failed != false || snapshot.has("error")) return fault()
        val devices = snapshot.getJSONArray("devices")
        val peers = List(devices.length()) { i ->
            val d = devices.getJSONObject(i)
            Peer(d.getString("id"), d.getString("name"), d.optBoolean("online"),
                d.optBoolean("paused"), d.optString("route"), d.optLong("latency"), d.optString("platform"), d.optLong("lastConnected"))
        }
        if (snapshot.getString("mode") == "off") ReportCache.retain(emptySet())
        else ReportCache.retain(peers.filterNot { it.paused }.map { it.id }.toSet())
        if (snapshot.getString("mode") == "off" || peers.none { !it.paused }) SharingService.disable(app)
        else if (visible) SharingService.paired(app)
        if (serving) state.value = LinkState(snapshot.getString("mode"), peers,
            snapshot.optString("authURL"), generation = generation)
    }

    suspend fun reset() = withContext(Dispatchers.IO) {
        lock.withLock {
            SharingService.disable(app)
            closeLocked()
            state.value = LinkState()
            ReportCache.clear()
            storage.clear()
        }
    }

    // Explicit consent on a first local scan only. Check the authoritative
    // snapshot again after returning from the camera, before changing mode.
    suspend fun enableFirstLocal(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = openLocked() ?: return@withLock false
            val snapshot = state.value
            if (!visible || snapshot.error || snapshot.mode != "off" || snapshot.devices.isNotEmpty())
                return@withLock false
            val result = JSONObject(current.command(operation("mode").put("mode", "local").toString()))
            publishLocked()
            visible && !result.has("error") && state.value.mode == "local"
        }
    }

    suspend fun change(command: JSONObject): Boolean = withContext(Dispatchers.IO) {
        val n = lock.withLock { openLocked() } ?: return@withContext false
        val ok = !JSONObject(n.command(command.toString())).has("error")
        lock.withLock {
            if (node !== n || !visible) return@withLock false
            publishLocked()
            ok && !state.value.error
        }
    }

    suspend fun query(id: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val target = checkNotNull(node)
        check(serving && state.value.devices.any { it.id == id && it.online })
        val token = UUID.randomUUID().toString()
        val request = operation("query", id).put("token", token).put("request", body.toString())
        suspendCancellableCoroutine { continuation ->
            val job = app.scope.launch {
                try {
                    val answer = JSONObject(target.command(request.toString()))
                    check(serving && node === target && !answer.has("error") && answer.getInt("v") == 1)
                    continuation.resumeWith(Result.success(answer))
                } catch (e: Exception) { continuation.resumeWith(Result.failure(e)) }
            }
            continuation.invokeOnCancellation {
                job.cancel()
                app.scope.launch { target.command(operation("cancel").put("token", token).toString()) }
            }
        }
    }
}

fun startConnect(app: Tracker) {
    Connect.app = app
    ProcessLifecycleOwner.get().lifecycle.addObserver(Connect)
}

suspend fun Tracker.disconnectAll() = Connect.reset()
