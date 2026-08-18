package dev.nodeterm.android.net

import dev.nodeterm.android.crypto.Crypto
import dev.nodeterm.android.crypto.fromB64
import dev.nodeterm.android.crypto.toB64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

private val json = Json { ignoreUnknownKeys = true }

/** The QR payload built by the desktop's `buildPairingPayload` (src/main/pairing-core.ts). */
data class PairingPayload(
    val host: String,
    val port: Int,
    val user: String,
    val token: String,
    val pairPort: Int,
    val hostName: String?,
    /** Host NaCl box public key (std base64); absent ⇒ plaintext /pair. */
    val hostKeyB64: String?,
    val relay: RelayBlock?
) {
    data class RelayBlock(val hostId: String, val hostPublicKeyB64: String, val relayEndpoint: String)

    companion object {
        fun parse(text: String): PairingPayload {
            val o = json.parseToJsonElement(text.trim()).jsonObject
            require(o["nodeterm"]?.jsonPrimitive?.content == "true") { "not a nodeterm pairing code" }
            val relay = (o["relay"] as? JsonObject)?.let {
                RelayBlock(
                    hostId = it["hostId"]!!.jsonPrimitive.content,
                    hostPublicKeyB64 = it["hostPublicKeyB64"]!!.jsonPrimitive.content,
                    relayEndpoint = it["relayEndpoint"]!!.jsonPrimitive.content
                )
            }
            return PairingPayload(
                host = o["host"]!!.jsonPrimitive.content,
                port = o["port"]?.jsonPrimitive?.content?.toIntOrNull() ?: 22,
                user = o["user"]?.jsonPrimitive?.content ?: "",
                token = o["token"]!!.jsonPrimitive.content,
                pairPort = o["pairPort"]!!.jsonPrimitive.content.toInt(),
                hostName = o["name"]?.jsonPrimitive?.content,
                hostKeyB64 = o["hostKey"]?.jsonPrimitive?.content,
                relay = relay
            )
        }
    }
}

/** What /pair hands back (decrypted if the exchange was sealed). */
data class PairResult(
    val deviceId: String,
    val agentToken: String,
    val relay: PairingPayload.RelayBlock?,
    val relayDeviceToken: String?
)

class PairingClient(private val http: OkHttpClient = defaultHttp()) {

    /**
     * POST http://host:pairPort/pair. When the QR carried `hostKey`, the body is sealed:
     * `{"epk": <ephemeral box pub b64>, "box": b64(nonce ‖ ct ‖ mac)}` under
     * shared = box.before(hostKey, ephemeralSecret); the response `{"box": ...}` is sealed
     * with the same shared key. Plaintext otherwise.
     */
    suspend fun pair(
        payload: PairingPayload,
        sshPublicKeyLine: String,
        deviceName: String,
        deviceId: String,
        priorDeviceToken: String? = null
    ): PairResult = withContext(Dispatchers.IO) {
        val plainBody = buildJsonObject {
            put("token", payload.token)
            put("publicKey", sshPublicKeyLine)
            put("deviceName", deviceName)
            put("deviceId", deviceId)
            if (priorDeviceToken != null) put("priorDeviceToken", priorDeviceToken)
        }.toString()

        val hostKey = payload.hostKeyB64
        var shared: ByteArray? = null
        val wire = if (hostKey != null) {
            val eph = Crypto.genBoxKeyPair()
            shared = Crypto.sharedKey(hostKey.fromB64(), eph.secretKey)
            buildJsonObject {
                put("epk", eph.publicKey.toB64())
                put("box", Crypto.encrypt(plainBody.toByteArray(), shared!!).toB64())
            }.toString()
        } else plainBody

        val req = Request.Builder()
            .url("http://${payload.host}:${payload.pairPort}/pair")
            .post(wire.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val bodyText = res.body?.string() ?: ""
            if (!res.isSuccessful) throw PairingException("pairing failed (${res.code}): $bodyText")
            var o = json.parseToJsonElement(bodyText).jsonObject
            if (shared != null && o.containsKey("box")) {
                val opened = Crypto.decrypt(o["box"]!!.jsonPrimitive.content.fromB64(), shared!!)
                    ?: throw PairingException("could not decrypt pairing response")
                o = json.parseToJsonElement(String(opened)).jsonObject
            }
            if (o["ok"]?.jsonPrimitive?.content != "true") {
                throw PairingException("pairing rejected: $bodyText")
            }
            val relay = (o["relay"] as? JsonObject)?.let {
                PairingPayload.RelayBlock(
                    hostId = it["hostId"]!!.jsonPrimitive.content,
                    hostPublicKeyB64 = it["hostPublicKeyB64"]!!.jsonPrimitive.content,
                    relayEndpoint = it["relayEndpoint"]!!.jsonPrimitive.content
                )
            }
            PairResult(
                deviceId = o["deviceId"]!!.jsonPrimitive.content,
                agentToken = o["agentToken"]!!.jsonPrimitive.content,
                relay = relay,
                relayDeviceToken = o["relayDeviceToken"]?.jsonPrimitive?.content
            )
        }
    }
}

class PairingException(message: String) : Exception(message)

fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()
