package app.hyprtrack

import android.graphics.BitmapFactory
import android.os.Build
import android.util.JsonReader
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

// Copied into androidTest only for the disposable Linux dashboard check.
class DashboardProbe {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val desktop = "Linux fixture"
    private val editor = "DeskEditor"

    private fun await(label: String, timeout: Long = 15_000, ready: () -> Boolean) {
        try {
            ui.waitUntil(timeout, ready)
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $label", e)
        }
    }

    private fun present(matcher: SemanticsMatcher) =
        ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun tab(label: String) = ui.onNode(hasClickAction() and hasText(label))

    private fun secure(expected: Boolean) {
        val flags = ui.runOnIdle { ui.activity.window.attributes.flags }
        check((flags and FLAG_SECURE != 0) == expected) { "Expected FLAG_SECURE=$expected" }
    }

    private fun overview(label: String, total: String) {
        await("$label screen time") { present(hasText("Screen time")) }
        ui.onNodeWithText("Yesterday").assertIsDisplayed()
        ui.onNodeWithText("Screen time").assertIsDisplayed()
        // A one-app desktop also shows the same duration in Top apps and Longest session.
        ui.onAllNodes(hasTextExactly(total)).onFirst().assertIsDisplayed()
    }

    private fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.onNode(hasScrollToIndexAction() and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(matcher)
        return ui.onNode(matcher).performScrollTo().assertIsDisplayed()
    }

    private fun invitation(image: File): String {
        val bitmap = checkNotNull(BitmapFactory.decodeFile(image.path)) { "Missing fixture QR" }
        check(image.delete())
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        bitmap.recycle()
        val qr = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels))),
            mapOf(DecodeHintType.PURE_BARCODE to true)).text
        val invite = runCatching { checkedInvite(qr) }.getOrNull() ?: error("Invalid fixture invitation")
        check(invite.optString("name") == desktop && invite.optString("mode") == "local" &&
            invite.optString("remote").isEmpty() && invite.optString("local").matches(Regex("10\\.0\\.2\\.2:[0-9]{1,5}")))
        return qr
    }

    // Match the engine's fingerprint of the public DER certificate.
    private fun phoneId(storage: PairStorage): String {
        val bytes = storage.read()
        try {
            JsonReader(bytes.inputStream().reader()).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "Cert") {
                        val der = Base64.getDecoder().decode(reader.nextString())
                        val hash = MessageDigest.getInstance("SHA-256").digest(der)
                        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
                    }
                    reader.skipValue()
                }
            }
            error("Missing public phone certificate")
        } finally {
            bytes.fill(0)
        }
    }

    // The runner polls these files. Never expose a partial line.
    private fun File.publish(line: String) {
        val tmp = resolveSibling("$name.tmp")
        tmp.writeText("$line\n")
        check(tmp.renameTo(this))
    }

    private fun checkLocalStorage(app: Tracker, storage: PairStorage) {
        val state = app.state.value
        check(state.labels.values.none { editor in it } && state.days.none { day ->
            day.apps.keys.any { it.startsWith("desktop:") }
        }) { "Remote activity leaked into the phone state" }
        val settings = storage.read()
        try {
            check(settings.isNotEmpty()) { "Pairing settings missing before cleanup" }
            check(Collections.indexOfSubList(settings.asList(), editor.toByteArray().asList()) < 0) {
                "Remote app label persisted in pairing settings"
            }
        } finally {
            settings.fill(0)
        }
        val dirs = listOf(app.filesDir, app.cacheDir, app.noBackupFilesDir,
            app.dataDir.resolve("databases"), app.dataDir.resolve("shared_prefs"))
        for (dir in dirs) for (file in dir.walk().filter { it.isFile }) {
            check(file.useLines(Charsets.ISO_8859_1) { lines -> lines.none { editor in it } }) {
                "Remote app label persisted on the phone"
            }
        }
    }

    @Test fun androidToLinux() {
        val args = InstrumentationRegistry.getArguments()
        check(BuildConfig.DEBUG && args.getString("disposable") == "true" && args.getString("route") == "local")
        check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.tracker
        val storage = PairStorage(app.noBackupFilesDir)
        val identity = app.filesDir.resolve("identity")
        val measurements = app.filesDir.resolve("measurements")
        await("foreground tracker") { app.state.value.ready && Connect.visible }
        check(!app.hasUsageAccess() && !app.prefs.getBoolean("setupComplete", false))
        check(!storage.exists() && Connect.state.value.devices.isEmpty() && runBlocking { app.years() }.isEmpty())
        check(!identity.exists() && !measurements.exists())
        val qr = invitation(app.cacheDir.resolve("probe.png"))
        SyntheticHistory.seed(app, 2)
        check(app.prefs.edit().putBoolean("setupComplete", true).putString("range", "Yesterday").commit())
        runBlocking { app.refresh(force = true) }
        val date = app.state.value.today.minusDays(1)
        val original = runBlocking { app.range(date, date) }.single()
        // Yesterday's synthetic Maps session starts at 08:05 and lasts 8 or 23 minutes.
        // Linux runs from 08:00 to 08:23, so 8 or 18 minutes overlap.
        val weekend = date.dayOfWeek.value >= 6
        val phone = if (weekend) 196 else 208
        val shared = if (weekend) 8 else 18
        val combined = phone + 23 - shared
        check(original.total == phone * MINUTE)
        val localTime = duration(phone * MINUTE)
        try {
            runBlocking {
                check(Connect.change(operation("mode").put("mode", "local"))) { "Local mode failed" }
                identity.publish(JSONObject().put("id", phoneId(storage)).put("date", date.toString())
                    .put("zone", ZoneId.systemDefault().id).toString())
                check(withTimeoutOrNull(60_000L) { Connect.change(operation("pair").put("qr", qr)) } == true) {
                    "Linux pairing failed or timed out"
                }
            }
            await("paired Linux selector") {
                val peer = Connect.state.value.devices.singleOrNull()
                peer != null && peer.online && peer.route == "local" && peer.name == desktop &&
                    present(hasText(desktop) and hasClickAction())
            }
            tab("This phone").assertIsSelected()
            overview("phone", localTime)
            secure(false)

            tab(desktop).assertIsDisplayed().performClick().assertIsSelected()
            overview("Linux", "23m")
            secure(true)
            reveal(hasText(editor) and hasText("23m"))

            // A range outside the protocol budget must drop the previous
            // report immediately and offer local access without a retry loop.
            val longer = "${date.minusDays(366)}/$date"
            check(app.prefs.edit().putString("range", longer).commit())
            await("connected range guidance") { present(hasText("Connected reports cover up to 366 days", substring = true)) }
            ui.onNodeWithText(editor).assertDoesNotExist()
            ui.onNodeWithText("Try again").assertDoesNotExist()
            tab("This phone").assertIsDisplayed().performClick().assertIsSelected()
            await("local custom range") { present(hasText("Custom")) && present(hasText("Screen time")) }
            secure(false)
            check(app.prefs.edit().putString("range", "Yesterday").commit())
            await("original date") { present(hasText("Yesterday")) && present(hasTextExactly(localTime)) }
            overview("reselected phone", localTime)
            ui.onNodeWithText(editor).assertDoesNotExist()
            secure(false)

            tab("Combined").assertIsDisplayed().performClick().assertIsSelected()
            await("verified combined intervals") { present(hasTestTag("combined-total")) }
            ui.onNodeWithTag("combined-total").assertIsDisplayed().assertTextEquals(duration(combined * MINUTE))
            ui.onNode(hasText("Phone") and hasText(localTime)).assertIsDisplayed()
            ui.onNode(hasText("Desktop") and hasText("23m")).assertIsDisplayed()
            reveal(hasText("Both") and hasText("${shared}m"))
            reveal(hasTestTag("combined-app-desktop-0")).assertTextContains(editor).assertTextContains("23m")
            secure(true)
            measurements.publish("dashboard=verified phone_min=$phone desktop_min=23 overlap_min=$shared combined_min=$combined secure=1")

            val disconnected = "Desktop disconnected. Showing this phone."
            await("Linux revocation and phone fallback", 30_000) {
                val status = Connect.state.value
                !status.error && status.mode == "local" && status.devices.none { it.online } && present(hasText(disconnected))
            }
            ui.onNodeWithText(disconnected).assertIsDisplayed()
            overview("restored phone", localTime)
            secure(false)
            for (label in listOf(desktop, editor, "Combined", "Combined screen time")) {
                ui.onNodeWithText(label, useUnmergedTree = true).assertDoesNotExist()
            }
            ui.onNodeWithTag("combined-total").assertDoesNotExist()
            ui.onNodeWithTag("combined-chart").assertDoesNotExist()
            check(!app.hasUsageAccess() && runBlocking { app.range(date, date) }.single() == original) {
                "Phone history changed after revocation"
            }
            checkLocalStorage(app, storage)
        } finally {
            identity.delete()
            runBlocking { app.disconnectAll() }
        }
    }
}
