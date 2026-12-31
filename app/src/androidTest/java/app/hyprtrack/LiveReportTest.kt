package app.hyprtrack

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import mobile.Host
import mobile.Mobile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LiveReportTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.tracker

    @Test fun activeConnectionAndDisposal() {
        check(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        check(!app.hasUsageAccess())
        check(Connect.state.value.devices.isEmpty())
        ui.waitUntil(15000) { app.state.value.ready }
        runBlocking { app.erase(reset = true).join() }
        app.prefs.edit().putBoolean("setupComplete",true).apply()
        SyntheticHistory.seed(app, 1)
        runBlocking { app.refresh(force = true) }
        val today = app.state.value.today
        val local = runBlocking { app.range(today,today) }.single()
        val first = requireNotNull(local.sessions).first()
        val time = first.duration + 3 * MINUTE
        val marker = "SyntheticRemoteOnly"
        val hours = MutableList(24) { 0L }.apply { this[7] = time }
        val row = JSONObject().put("date",today.toString()).put("ms",time).put("hours", JSONArray(hours))
            .put("apps",JSONObject().put(marker,time)).put("longest",time).put("detail",true)
            .put("traffic",JSONObject()).put("network",false)
        val memory = object : Host {
            override fun load() = byteArrayOf()
            override fun save(data: ByteArray) {}
            override fun changed() {}
            override fun query(request: String): String {
                val reply = JSONObject().put("v",1).put("now",System.currentTimeMillis()).put("more",false)
                return if (JSONObject(request).getString("kind") == "intervals")
                    reply.put("detail",true).put("intervals", JSONArray().put(
                        JSONArray().put(first.start).put(first.start + time))).toString()
                else reply.put("zone",ZoneId.systemDefault().id).put("days",JSONArray().put(row)).toString()
            }
        }
        val server = Mobile.open(memory, "Test laptop", true)
        fun rpc(q: JSONObject) = JSONObject(server.command(q.toString()))
        fun shown(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        fun select(label: String) {
            ui.waitUntil(15000) { shown(label) }
            ui.onNodeWithText(label).performClick()
        }
        try {
            runBlocking {
                check(Connect.change(operation("mode").put("mode","local")))
                rpc(operation("mode").put("mode","local"))
                val invite = rpc(operation("invite")).getString("qr")
                val joining = async(Dispatchers.IO) { Connect.change(operation("pair").put("qr",invite)) }
                val phoneId = withTimeout(12000L) {
                    var offers = rpc(operation("status")).getJSONArray("pending")
                    while (offers.length() == 0) {
                        delay(50)
                        offers = rpc(operation("status")).getJSONArray("pending")
                    }
                    offers.getJSONObject(0).getString("id")
                }
                rpc(operation("accept",phoneId))
                check(joining.await())
                val body = JSONObject().put("v",1).put("kind","day").put("zone",ZoneId.systemDefault().id)
                    .put("from",today.toString()).put("through",today.toString()).toString()
                val q = operation("query", phoneId).put("request",body)
                val baseline = rpc(q)
                check(baseline.getJSONArray("days").getJSONObject(0).getLong("ms") == local.total)
                val tagged = JSONObject(body).put("tag","")
                val firstPage = rpc(operation("query",phoneId).put("request",tagged.toString()))
                tagged.put("tag",firstPage.getString("tag"))
                val repeatPage = rpc(operation("query",phoneId).put("request",tagged.toString()))
                check(repeatPage.getBoolean("unchanged") && !repeatPage.has("days") && repeatPage.toString().length < 100)
                val cpu = Process.getElapsedCpuTime()
                val times = List(21) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    check(rpc(q).has("days"))
                    TimeUnit.NANOSECONDS.toMicros(SystemClock.elapsedRealtimeNanos() - start)
                }.sorted()
                val used = Process.getElapsedCpuTime() - cpu
                Log.i("HTMetrics", "paired_calls=21 median_us=" + times[10] + " p95_us=" + times[19] +
                    " json_bytes=" + baseline.toString().toByteArray().size + " cpu_ms=" + used + " pss_kib=" + Debug.getPss())
            }
            select("Test laptop")
            ui.waitUntil(15000) { shown(marker) }
            select("All devices")
            ui.waitUntil(15000) { shown("Combined screen time") }
            ui.onNodeWithText(duration(local.total + 3 * MINUTE)).assertExists()
            rpc(operation("revoke","*"))
            ui.waitUntil(15000) { !shown(marker) && shown("Desktop disconnected. Showing this phone.") }
            assertTrue(app.state.value.days.none { marker in it.apps })
            val settings = PairStorage(app.noBackupFilesDir).read()
            assertFalse(String(settings).contains(marker))
            val dirs = listOf(app.filesDir, app.cacheDir, app.noBackupFilesDir,
                app.dataDir.resolve("shared_prefs"), app.dataDir.resolve("databases"))
            for (dir in dirs) for (file in dir.walk().filter { it.isFile && it.length() <= 8*1024*1024 }) {
                assertFalse("Remote label retained in " + file.name, file.readBytes().toString(Charsets.ISO_8859_1).contains(marker))
            }
        } finally {
            server.close()
            runBlocking { app.disconnectAll(); app.erase(reset = true).join() }
        }
    }
}
