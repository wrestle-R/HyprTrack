package app.hyprtrack

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.util.JsonReader
import android.util.Log
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.client.android.Intents
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.CaptureActivity
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.runBlocking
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

    private fun startStandalone(app: Tracker) {
        for (action in listOf("Get started", "Continue", "Skip for now", "Finish setup")) {
            await(action) { present(hasText(action) and hasClickAction()) }
            tab(action).assertIsDisplayed().performClick()
        }
        await("standalone onboarding") {
            app.prefs.getBoolean("setupComplete", false) && present(hasText("Tracking is off"))
        }
        check(!app.hasUsageAccess() && Connect.state.value.devices.isEmpty())
    }

    private fun pairFromSettings(app: Tracker, qr: String, ready: () -> Unit) {
        ui.onNodeWithTag("tab-Settings").assertIsDisplayed().performClick()
        tab("Connected devices").performScrollTo().assertIsDisplayed().performClick()
        check(Connect.state.value.mode == "off")
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        await("camera permission") {
            app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        }
        // This emulator has no rear camera. Only substitute the capture result,
        // decoded from this Linux peer's PNG. Leave the permission gate, scanner
        // contract, confirmation, device identity and two-way network path intact.
        val captured = Intent().putExtra(Intents.Scan.RESULT, qr)
            .putExtra(Intents.Scan.RESULT_FORMAT, "QR_CODE")
        val result = Instrumentation.ActivityResult(Activity.RESULT_OK, captured)
        val monitor = inst.addMonitor(CaptureActivity::class.java.name, result, true)
        try {
            fun scan() {
                tab("Scan desktop QR code").performScrollTo().assertIsEnabled().assertIsDisplayed().performClick()
                await("desktop identity") { present(hasText("Pair with $desktop?")) }
                ui.onNodeWithText("Pair with $desktop?").assertIsDisplayed()
            }
            scan()
            tab("Cancel").assertIsDisplayed().performClick()
            ui.onNodeWithText("Pair with $desktop?").assertDoesNotExist()
            check(Connect.state.value.mode == "off" && Connect.state.value.devices.isEmpty())
            // Scanning or canceling must not create a local identity. The
            // desktop pins the certificate saved only after explicit opt-in.
            val storage = PairStorage(app.noBackupFilesDir)
            check(!storage.exists())
            scan()
            check(monitor.hits == 2)
            tab("Enable local sharing and pair").assertIsDisplayed().performClick()
            await("local network enabled") { Connect.state.value.mode == "local" && storage.exists() }
            ready()
            await("desktop confirmation", 55_000) {
                present(hasText("Paired. Choose the desktop above your report.")) &&
                    Connect.state.value.devices.singleOrNull()?.online == true
            }
        } finally {
            inst.removeMonitor(monitor)
            captured.removeExtra(Intents.Scan.RESULT)
        }
        ui.onNodeWithContentDescription("Back").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithTag("tab-Today").assertIsDisplayed().performClick()
    }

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
        val dirs = listOf(app, app.createDeviceProtectedStorageContext()).flatMap { context ->
            listOf("files", "cache", "no_backup", "databases", "shared_prefs").map { context.dataDir.resolve(it) }
        } + listOfNotNull(app.getExternalFilesDir(null), app.externalCacheDir)
        for (dir in dirs) for (file in dir.walk().filter { it.isFile }) {
            // The ASCII marker can occur in UTF-8, or interleaved with zero
            // bytes in either byte order of a UTF-16 preference or database.
            check(file.useLines(Charsets.ISO_8859_1) { lines ->
                lines.none { line -> editor in line.filterNot { it == '\u0000' } }
            }) {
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
        startStandalone(app)
        SyntheticHistory.seed(app, 2)
        check(app.prefs.edit().putString("range", "Yesterday").commit())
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
            Log.i("HTPrivacy", "Begin pairing check")
            pairFromSettings(app, qr) {
                identity.publish(JSONObject().put("id", phoneId(storage)).put("date", date.toString())
                    .put("zone", ZoneId.systemDefault().id).toString())
            }
            await("paired Linux selector") {
                val peer = Connect.state.value.devices.singleOrNull()
                peer != null && peer.online && peer.route == "local" && peer.name == desktop &&
                    present(hasText(desktop) and hasClickAction())
            }
            tab("This phone").assertIsSelected()
            overview("phone", localTime)
            secure(false)
            // Phone app details can survive a change of dates but must never
            // leak into a different source or return after a live disconnect.
            val notes = app.state.value.label(SyntheticHistory.NOTES)
            reveal(hasText(notes) and hasClickAction()).performClick()
            await("phone app details") { present(hasContentDescription("Back to report")) }

            tab(desktop).assertIsDisplayed().performClick().assertIsSelected()
            overview("Linux", "23m")
            ui.onNodeWithContentDescription("Back to report").assertDoesNotExist()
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

            ui.onNodeWithTag("tab-Insights").performClick()
            await("combined insights") { present(hasText("Time by device")) }
            ui.onNodeWithText("Compare sessions").assertDoesNotExist()
            runBlocking { app.setFocusEnabled(true).join() }
            await("opt-in comparison") { present(hasText("Compare sessions")) }
            reveal(hasText("Compare sessions") and hasClickAction()).performClick()
            val portion = if (weekend) 35 else 78
            val note = "$portion% of that time was on both screens. Wake times unavailable."
            await("verified desktop app session") { present(hasText(note)) }
            reveal(hasText(note))
            ui.onNodeWithText("1 session").assertExists()
            ui.onNodeWithText("23m").assertExists()
            // Exercise the actual wire negotiation. The synthetic desktop's
            // only network reading is on the final day of the second page.
            val peerId = Connect.state.value.devices.single().id
            val history = runBlocking {
                loadPeer(date.minusDays(31), date, listOf(original), mutableMapOf(), wrapped = true) { request ->
                    Connect.query(peerId, request)
                }
            }
            check(history.desktop.size == 32 && history.desktop.last().total == 23 * MINUTE)
            check(history.desktop.last().networks == 4)
            check(Report(history.desktop).bytes == Transfer(100003, 497))
            check(Report(history.days).bytes == Report(listOf(original)).bytes + Transfer(100003, 497))
            check(history.labels.none { "OnlyNetworkProbe" in it.key || "OnlyNetworkProbe" in it.value })
            checkLocalStorage(app, storage)
            tab("Hide comparison").performScrollTo().performClick()
            ui.onNodeWithText(note).assertDoesNotExist()
            runBlocking { app.setFocusEnabled(false).join() }
            ui.onNodeWithTag("tab-Today").performClick()
            await("combined day after insights") { present(hasTestTag("combined-total")) }
            secure(true)
            measurements.publish("dashboard=verified phone_min=$phone desktop_min=23 overlap_min=$shared combined_min=$combined secure=1 skipped=1 cancelled=1 paired_from_settings=1 focus_phone_min=$shared wrapped_days=32 detail_reset=1")

            val disconnected = "Desktop disconnected. Showing this phone."
            await("Linux revocation and phone fallback", 30_000) {
                val status = Connect.state.value
                !status.error && status.mode == "local" && status.devices.none { it.online } && present(hasText(disconnected))
            }
            ui.onNodeWithText(disconnected).assertIsDisplayed()
            overview("restored phone", localTime)
            ui.onNodeWithContentDescription("Back to report").assertDoesNotExist()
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
            Log.i("HTPrivacy", "Finished revocation check")
        } finally {
            identity.delete()
            runBlocking { app.disconnectAll() }
        }
    }
}
