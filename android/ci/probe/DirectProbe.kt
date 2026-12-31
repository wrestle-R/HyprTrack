package app.hyprtrack

import android.graphics.BitmapFactory
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.*
import mobile.Mobile
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.time.LocalDate

// Copied into the instrumented build only by the manual connection check.
class DirectProbe {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun androidToLinux() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.tracker
        check(BuildConfig.DEBUG && BuildConfig.DIRECT_CONFIGURED)
        check(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        ui.waitUntil(15000) { app.state.value.ready && Connect.visible }
        check(!app.hasUsageAccess() && !app.prefs.getBoolean("setupComplete", false))
        val image = app.cacheDir.resolve("probe.png")
        val bitmap = requireNotNull(BitmapFactory.decodeFile(image.path))
        image.delete()
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        bitmap.recycle()
        val qr = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w,h,pixels))),
            mapOf(DecodeHintType.PURE_BARCODE to true)).text
        val invite = checkedInvite(qr)
        val mode = requireNotNull(InstrumentationRegistry.getArguments().getString("route"))
        check(invite.getString("mode") == mode)
        if (mode == "local") {
            check(invite.optString("local").startsWith("10.0.2.2:") && invite.optString("remote").isEmpty())
        } else check(mode == "direct" && invite.optString("local").isEmpty())
        val server = invite.getString("id")
        check(app.prefs.edit().putBoolean("setupComplete", true).commit())
        SyntheticHistory.seed(app, 2)
        runBlocking { app.refresh(force = true) }
        val storage = PairStorage(app.noBackupFilesDir, "test.hyprtrack.probe")
        val bridge = PhoneHost(app, storage)
        val node = Mobile.open(bridge, "Android fixture", false)
        fun cmd(q: JSONObject) = JSONObject(node.command(q.toString()))
        fun status() = cmd(operation("status"))
        val metrics = app.filesDir.resolve("measurements")
        try {
            val expected = JSONObject().put("id", status().getString("id"))
                .put("date", app.state.value.today.minusDays(1).toString())
                .put("zone", ZoneId.systemDefault().id)
            app.filesDir.resolve("identity").writeText(expected.toString())
            val handshakeStart = SystemClock.elapsedRealtime()
            check(!cmd(operation("mode").put("mode",mode)).has("error"))
            check(!cmd(operation("pair").put("qr",qr)).has("error")) { "Pairing failed" }
            val elapsed = SystemClock.elapsedRealtime() - handshakeStart
            check(status().getJSONArray("devices").getJSONObject(0).getString("route") == mode)
            val request = JSONObject().put("kind","day").put("from","2025-01-05")
                .put("through","2025-01-05").put("v",1).put("zone","UTC")
            val query = operation("query",server).put("request",request.toString())
            var bytes = 0
            val cpu = Process.getElapsedCpuTime()
            val samples = List(21) {
                val before = SystemClock.elapsedRealtimeNanos()
                val reply = cmd(query)
                val us = (SystemClock.elapsedRealtimeNanos() - before) / 1000
                check(reply.getJSONArray("days").getJSONObject(0).getLong("ms") == 23 * MINUTE)
                check("never transmit" !in reply.toString())
                bytes = reply.toString().toByteArray().size
                us
            }.sorted()
            val used = Process.getElapsedCpuTime() - cpu
            val pss = Debug.getPss()
            val day = Day(LocalDate.parse("2025-01-05"), zoneId = "UTC")
            val timeline = runBlocking(Dispatchers.IO) {
                readTimeline(day) { q ->
                    val response = cmd(operation("query",server).put("request",q.toString()))
                    check("never transmit" !in response.toString())
                    response
                }
            }
            val session = requireNotNull(timeline.day?.sessions).single()
            check(session.id == "desktop:editor" && session.duration == 23 * MINUTE)
            check(timeline.day?.hours?.get(8) == 23 * MINUTE)

            // Linux recorded 08:00–08:23. Exercise the production dashboard
            // decoder and interval reducer with a partially overlapping phone.
            val zone = ZoneId.of("UTC")
            val start = day.date.start(zone) + 8 * 60 * MINUTE
            val phone = day.withSessions(listOf(
                AppSession("study", start - 5 * MINUTE, start + 11 * MINUTE),
                AppSession("read", start + 60 * MINUTE, start + 66 * MINUTE)
            ))
            val pages = mutableMapOf<String, JSONObject>()
            val sizes = mutableListOf<Int>()
            val combined = runBlocking(Dispatchers.IO) {
                List(2) { attempt ->
                    var received = 0
                    val before = SystemClock.elapsedRealtimeNanos()
                    val report = loadPeer(day.date, day.date, listOf(phone), pages, zone) { q ->
                        val response = cmd(operation("query", server).put("request", q.toString()))
                        check("never transmit" !in response.toString())
                        check(response.optBoolean("unchanged") == (attempt > 0))
                        received += response.toString().toByteArray().size
                        response
                    }
                    val us = (SystemClock.elapsedRealtimeNanos() - before) / 1000
                    check(report.overlap == Overlap(22 * MINUTE, 23 * MINUTE, 11 * MINUTE, 34 * MINUTE))
                    check(report.series?.get(8) == Overlap(11 * MINUTE, 23 * MINUTE, 11 * MINUTE, 23 * MINUTE))
                    check(pages.size == 2)
                    sizes.add(received)
                    us
                }
            }
            pages.clear()
            check(sizes[1] in 1 until sizes[0] && sizes[1] < 1024)
            metrics.writeText("setup_ms=$elapsed n=21 bytes=$bytes median_us=" + samples[10] +
                " p95_us=" + samples[19] + " cpu_ms=$used pss_kib=$pss" +
                " combined_us=${combined[0]} combined_bytes=${sizes[0]}" +
                " repeat_us=${combined[1]} repeat_bytes=${sizes[1]}")
            ui.waitUntil(30000) { !status().getJSONArray("devices").getJSONObject(0).getBoolean("online") }
            check(cmd(query).has("error"))
        } finally {
            node.close()
            bridge.retire()
            storage.clear()
        }
    }
}
