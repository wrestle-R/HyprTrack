package app.hyprtrack

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mobile.Host
import mobile.Mobile
import mobile.Node
import org.json.JSONObject
import org.junit.Test

// Real Android secure storage and native commands, with synthetic reports only.
class MeshProbe {
    private class Fixture(app: Tracker, store: PairStorage, val side: String) : Host by PhoneHost(app, store) {
        override fun changed() {}
        override fun query(request: String): String = JSONObject()
            .put("marker", "mesh-sample-$side")
            .put("seq", JSONObject(request).getInt("seq")).toString()
    }

    private fun Node.send(request: JSONObject) = JSONObject(command(request.toString()))
    private fun Node.status() = send(operation("status"))
    private fun Node.query(id: String, seq: Int) =
        send(operation("query", id).put("request", JSONObject().put("seq", seq).toString()))

    private fun Node.online(id: String): Boolean {
        val devices = status().getJSONArray("devices")
        if (devices.length() != 1) return false
        val peer = devices.getJSONObject(0)
        return peer.getString("id") == id && peer.getBoolean("online") && peer.getString("route") == "tailscale"
    }

    private suspend fun awaitState(ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline)
            delay(50)
        }
    }

    @Test fun embeddedNodes() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.tracker
        check(BuildConfig.DEBUG && InstrumentationRegistry.getArguments().getString("disposable") == "true")
        check(Process.isApplicationUid(Process.myUid()) && Process.myUid() == app.applicationInfo.uid)
        check(!app.hasUsageAccess() && !app.prefs.getBoolean("setupComplete", false))
        val dir = app.noBackupFilesDir
        val alias = "test.hyprtrack.mesh.phone"
        val laptop = PairStorage(dir, "test.hyprtrack.mesh.desktop")
        val handset = PairStorage(dir, alias)
        check(!laptop.exists() && !handset.exists())
        val result = app.filesDir.resolve("meshprobe")
        fun stage(name: String) = result.writeText("stage=$name\n")
        stage("start")
        val baseline = Debug.getPss()
        val start = SystemClock.elapsedRealtime()
        val probe = Mobile.startMeshProbe()
        val desktop = probe.open(Fixture(app, laptop, "desktop"), "Test laptop", true)
        fun openPhone(store: PairStorage) = probe.open(Fixture(app, store, "phone"), "Test phone", false)
        var phone = openPhone(handset)
        try {
            suspend fun enroll(node: Node, side: String) {
                stage(side)
                check(node.status().getString("mode") == "off")
                check(!node.send(operation("mode").put("mode", "tailscale")).has("error"))
                awaitState { node.status().getString("authURL").isNotEmpty() }
                check(probe.approve(node.status().getString("authURL")))
                awaitState { node.status().getString("authURL").isEmpty() }
            }
            enroll(desktop, "desktop")
            enroll(phone, "phone")
            stage("invite")
            val server = desktop.status().getString("id")
            val client = phone.status().getString("id")
            check(server != client && phone.query(server, 0).has("error"))
            var qr = ""
            awaitState {
                qr = desktop.send(operation("invite")).optString("qr")
                qr.isNotEmpty()
            }
            val offer = checkedInvite(qr)
            check(offer.getString("id") == server && offer.getString("mode") == "tailscale")
            check(!offer.has("local") && offer.getString("remote").startsWith("ts1-"))
            stage("pair")
            val joining = async(Dispatchers.IO) { phone.send(operation("pair").put("qr", qr)) }
            awaitState {
                check(!joining.isCompleted)
                desktop.status().getJSONArray("pending").optJSONObject(0)?.getString("id") == client
            }
            check(desktop.query(client, 0).has("error"))
            check(!desktop.send(operation("accept", client)).has("error") && !joining.await().has("error"))
            awaitState { phone.online(server) && desktop.online(client) }
            val setup = SystemClock.elapsedRealtime() - start

            stage("traffic")
            fun sample(node: Node, peer: String, side: String, seq: Int): Long {
                val before = SystemClock.elapsedRealtimeNanos()
                val reply = node.query(peer, seq)
                val micros = (SystemClock.elapsedRealtimeNanos() - before) / 1000
                check(reply.getString("marker") == "mesh-sample-$side" && reply.getInt("seq") == seq)
                return micros
            }
            val cpu = Process.getElapsedCpuTime()
            val forward = List(21) { sample(phone, server, "desktop", it) }.sorted()
            val reverse = List(21) { sample(desktop, client, "phone", it) }.sorted()
            val used = Process.getElapsedCpuTime() - cpu
            val pss = Debug.getPss()

            // Reopen immediately. Waiting for the old peer's disconnect
            // here would hide races between the old connection and its replacement.
            var resumed = 0L
            repeat(3) { cycle ->
                fun mark(step: String) = stage("restore-$cycle-$step")
                mark("close")
                phone.close()
                check(phone.status().has("error"))
                mark("storage")
                val saved = handset.read()
                check(saved.isNotEmpty() && laptop.exists() && !dir.resolve(alias).readBytes().contentEquals(saved))
                check("mesh-sample-" !in saved.decodeToString() && "mesh-sample-" !in laptop.read().decodeToString())

                mark("open")
                val reopen = SystemClock.elapsedRealtime()
                phone = openPhone(PairStorage(dir, alias))
                mark("identity")
                val status = phone.status()
                check(status.getString("id") == client && status.getString("mode") == "tailscale")
                mark("online")
                awaitState {
                    if (phone.status().getString("authURL").isNotEmpty()) {
                        mark("reauth")
                        error("Restoring a paired device requested another login")
                    }
                    phone.online(server) && desktop.online(client)
                }
                if (cycle == 0) resumed = SystemClock.elapsedRealtime() - reopen
                mark("nodes")
                check(probe.nodes() == 2L)
                mark("forward")
                sample(phone, server, "desktop", 42 + 2 * cycle)
                mark("reverse")
                sample(desktop, client, "phone", 43 + 2 * cycle)
            }

            stage("revoke")
            check(!desktop.send(operation("revoke", client)).has("error"))
            awaitState { !phone.online(server) }
            check(desktop.status().getJSONArray("devices").length() == 0)
            check(phone.query(server, 48).has("error") && desktop.query(client, 49).has("error"))
            result.writeText("setup_ms=$setup resume_ms=$resumed n_per_direction=21 " +
                "phone_median_us=${forward[10]} phone_p95_us=${forward[19]} " +
                "desktop_median_us=${reverse[10]} desktop_p95_us=${reverse[19]} " +
                "cpu_ms=$used baseline_pss_kib=$baseline active_pss_kib=$pss\n")
        } finally {
            phone.close()
            desktop.close()
            probe.close()
            handset.clear()
            laptop.clear()
        }
    }
}
