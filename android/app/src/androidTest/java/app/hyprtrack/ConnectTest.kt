package app.hyprtrack

import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*
import mobile.Host
import mobile.Mobile
import mobile.Node
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ConnectTest {
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private class Synthetic(val label: String) : Host {
        @Volatile var settings = byteArrayOf()
        override fun load() = settings.clone()
        override fun save(data: ByteArray) { settings = data.clone() }
        override fun changed() {}
        override fun query(request: String) = JSONObject().put("v", 1).put("label",label).toString()
    }

    @Test fun androidKeystoreAndTamperDetection() {
        val alias = "test.hyprtrack.pair"
        val store = PairStorage(target.noBackupFilesDir,alias)
        val file = File(target.noBackupFilesDir, alias)
        val sentinel = "synthetic identity, never written in the clear"
        try {
            store.write(sentinel.toByteArray())
            assertArrayEquals(sentinel.toByteArray(), PairStorage(target.noBackupFilesDir,alias).read())
            assertFalse(file.readText().contains(sentinel))
            val bytes = file.readBytes()
            bytes[15] = (bytes[15].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertTrue(runCatching { store.read() }.isFailure)
        } finally { store.clear() }
        assertFalse(file.exists())
    }

    private fun Node.commandJson(request: JSONObject) = JSONObject(command(request.toString()))
    private fun Node.status() = commandJson(operation("status"))
    private fun Node.enable() {
        assertFalse(commandJson(operation("mode").put("mode","local")).has("error"))
    }
    private fun Node.request(peer: String) =
        commandJson(operation("query",peer).put("request","""{"v":1,"kind":"summary"}"""))

    @Test fun nativePairingAndRevocation() = runBlocking {
        check(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        val laptop = Synthetic("synthetic-laptop-history")
        val handset = Synthetic("synthetic-phone-history")
        val server = Mobile.open(laptop,"Computer",true)
        var phone = Mobile.open(handset,"Phone",false)
        try {
            assertEquals("off", phone.status().getString("mode"))
            server.enable()
            phone.enable()
            val id = server.status().getString("id")
            val client = phone.status().getString("id")
            assertTrue(phone.request(id).has("error"))
            val invite = server.commandJson(operation("invite")).getString("qr")
            val qr = QRCodeWriter().encode(invite,BarcodeFormat.QR_CODE,640,640)
            val pixels = IntArray(640 * 640) { if (qr[it%640, it/640]) -16777216 else -1 }
            // This fixture is an exact, unrotated raster. Avoid camera finder heuristics
            // that can misidentify patterns in a high-density random invitation.
            val scan = com.google.zxing.qrcode.QRCodeReader().decode(
                BinaryBitmap(HybridBinarizer(RGBLuminanceSource(640,640,pixels))),
                mapOf(DecodeHintType.PURE_BARCODE to true)
            ).text
            assertEquals(invite, scan)
            assertEquals(id, checkedInvite(scan).getString("id"))
            assertTrue(runCatching { checkedInvite(scan,System.currentTimeMillis()+180000) }.isFailure)
            val copy = "HT1." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(invite.toByteArray())
            assertEquals(scan, decodePairCode(copy))
            assertTrue(runCatching { decodePairCode("invalid") }.isFailure)
            val pairing = operation("pair").put("qr",decodePairCode(copy))
            val pending = async(Dispatchers.IO) { phone.commandJson(pairing) }
            withTimeout(12000L) {
                while (server.status().getJSONArray("pending").length() == 0) delay(50)
            }
            assertTrue(server.request(client).has("error"))
            assertFalse(server.commandJson(operation("accept",client)).has("error"))
            assertFalse(pending.await().has("error"))
            assertEquals(laptop.label,phone.request(id).getString("label"))
            assertEquals(handset.label,server.request(client).getString("label"))
            assertFalse(String(handset.settings).contains(laptop.label))
            assertFalse(String(laptop.settings).contains(handset.label))
            phone.close()
            phone = Mobile.open(handset,"Phone",false)
            withTimeout(15000L) {
                while (!phone.status().getJSONArray("devices").getJSONObject(0).getBoolean("online")) delay(100)
            }
            assertEquals(laptop.label,phone.request(id).getString("label"))
            assertFalse(server.commandJson(operation("revoke",client)).has("error"))
            assertTrue(phone.request(id).has("error"))
            assertTrue(phone.commandJson(pairing).has("error"))
        } finally { phone.close(); server.close() }
    }
}
