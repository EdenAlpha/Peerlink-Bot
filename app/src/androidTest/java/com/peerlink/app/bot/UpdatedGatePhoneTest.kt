package com.peerlink.app.bot

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in server probe on the disposable test app; never uses the owner's account. */
@RunWith(AndroidJUnit4::class)
class UpdatedGatePhoneTest {
    @Test(timeout = 90_000)
    fun disposableBotCanCreateAndLogIn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".enginetest"))
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGate") == "true")
        val version = InstrumentationRegistry.getArguments().getString("testClientVersion") ?: GateCodec.CLIENT_VERSION
        check(version in setOf("6.1.1", "6.2.0"))
        val keyword = testKeyword(version)
        val existing = BotIdentity.load(context)
        if (existing != null) {
            verifyLogin(existing, version, keyword)
            return
        }
        val create = GateCaptures.decodeBody(GateCaptures.CREATE_USER_BODY_HEX)
        assertTrue("The existing bot account template was unavailable", create.isNotEmpty())
        val random = SecureRandom()
        val device = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val roster = LinkedHashMap<String, Any?>()
        (create["pes_user_info"] as? Map<*, *>)?.forEach { (k, v) -> if (k is String) roster[k] = v }
        roster["user_name"] = "PLinkBot%04d".format(random.nextInt(10_000))
        val hardware = LinkedHashMap<String, Any?>()
        (create["device"] as? Map<*, *>)?.forEach { (k, v) -> if (k is String) hardware[k] = v }
        hardware["device_identifier"] = device
        create["pes_user_info"] = roster
        create["device"] = hardware
        create["user_id"] = 0L
        create["session_id"] = ""
        create["rqid"] = 1_000_000L + random.nextInt(4_000_000)
        create["client_version"] = version
        create["s_keyword"] = keyword
        val response = if (version == GateCodec.CLIENT_VERSION) KgsGate(BotIdentity(0, "")).sendRaw(create)
            else sendCandidate(create, version)
        val result = safeResult(response["result"])
        Log.i("PeerlinkUpdatedGateTest", "BOT_ACCOUNT_CREATE_RESULT $result")
        assertEquals("The server did not accept the existing bot creation method", "NOERR", result)
        val user = (response["pes_user_info"] as? Map<*, *>)?.get("user_id") as? Number
        val auth = response["auth_code"] as? String
        assertTrue("The new test bot did not receive an account", user != null && user.toLong() > 0 && !auth.isNullOrBlank())
        val entryInfo = response["entry_info"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val identity = BotIdentity(userId = user!!.toLong(), authCode = auth!!,
            hash = (create["hash"] as? String).orEmpty(),
            entryInfoJson = if (entryInfo.isEmpty()) "" else BotSquad.mapToJson(entryInfo))
        // Keep this test-only identity even if login needs further work.
        BotIdentity.save(context, identity)
        verifyLogin(identity, version, keyword)
    }

    /** The updated value is opt-in and exists only in this disposable test. */
    private fun testKeyword(version: String): String {
        val enabled = InstrumentationRegistry.getArguments().getString("testUpdatedKeyword") == "true"
        if (!enabled) return GateCodec.sKeyword(version)
        check(version == "6.2.0")
        val constant = "4tuVmmFB".toByteArray(Charsets.US_ASCII)
        val input = version.toByteArray(Charsets.US_ASCII)
        return String(ByteArray(constant.size) { i ->
            (constant[i].toInt() xor input[i % input.size].toInt()).toByte()
        }, Charsets.ISO_8859_1)
    }

    private fun verifyLogin(identity: BotIdentity, version: String, keyword: String) {
        val loggedIn = try {
            if (version == GateCodec.CLIENT_VERSION) KgsGate(identity).login()["result"] == "NOERR"
            else {
                val login = GateCaptures.decodeBody(GateCaptures.LOGIN_BODY_HEX)
                login["rqid"] = 1_000_000L + SecureRandom().nextInt(4_000_000)
                login["client_version"] = version
                login["s_keyword"] = keyword
                login["user_id"] = identity.userId
                login["auth_code"] = identity.authCode
                login["session_id"] = ""
                if (identity.hash.isNotBlank()) login["hash"] = identity.hash
                val response = sendCandidate(login, version)
                response["result"] == "NOERR" && !(response["session_id"] as? String).isNullOrBlank()
            }
        } catch (_: Exception) {
            false
        }
        Log.i("PeerlinkUpdatedGateTest", "BOT_ACCOUNT_LOGIN_RESULT ${if (loggedIn) "NOERR" else "FAILED"}")
        assertTrue("The disposable bot could not log in with the previous method", loggedIn)
    }

    /** Candidate protocol is confined to the disposable test APK. */
    private fun sendCandidate(message: Map<String, Any?>, version: String): Map<*, *> {
        val body = GateCodec.encode(message)
        val connection = URL("https://${GateCodec.HOST}/pes22/gate/gate_${message["msgid"]}.php")
            .openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 25_000
            connection.readTimeout = 25_000
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept-Language", "jp")
            connection.setRequestProperty("User-Agent", GateCodec.userAgent(clientVersion = version, build = "11.2.0"))
            connection.setRequestProperty("pes-custom-encrypt", "AES256")
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("Content-Encoding", "gzip")
            connection.setRequestProperty("Cookie", "sign=${GateCodec.makeSign(body)};")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Connection", "close")
            connection.outputStream.use { it.write(body) }
            val bytes = connection.inputStream.use { it.readBytes() }
            GateCodec.decode(bytes) as? Map<*, *> ?: emptyMap<String, Any?>()
        } finally {
            connection.disconnect()
        }
    }

    private fun safeResult(value: Any?): String {
        val text = value as? String ?: return "UNAVAILABLE"
        return if (text.matches(Regex("[A-Z0-9_]{1,64}"))) text else "UNRECOGNIZED"
    }
}
