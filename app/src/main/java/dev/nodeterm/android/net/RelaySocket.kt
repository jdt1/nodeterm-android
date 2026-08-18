package dev.nodeterm.android.net

import dev.nodeterm.android.crypto.Crypto
import dev.nodeterm.android.crypto.fromB64
import dev.nodeterm.android.crypto.toB64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private val json = Json { ignoreUnknownKeys = true }

/**
 * The relay leg: E2EE WebSocket speaking the legacy opcode dialect
 * (desktop host: src/main/remote/host-service.ts via relay-socket.ts).
 *
 * Sealed frame layout (inside each binary WS message, after decryption):
 *   [0]     sender role: host = 1, client = 2
 *   [1..5)  seq high 32 bits, uint32 LE
 *   [5..9)  seq low 32 bits, uint32 LE
 *   [9]     tag: 0x01 RPC json, 0x02 terminal frame
 *   [10..]  body
 */
class RelaySocket(
    private val relayEndpoint: String,
    private val ourKeyPair: Crypto.KeyPair,
    private val hostPublicKeyB64: String,
    private val listener: Listener,
    private val http: OkHttpClient = defaultHttp()
) {
    interface Listener {
        fun onReady(sas: String)
        fun onTermFrame(frame: Framing.Frame)
        fun onNotify(method: String, params: JsonElement?)
        fun onClosed(reason: String)
    }

    companion object {
        const val ROLE_HOST: Byte = 1
        const val ROLE_CLIENT: Byte = 2
        const val TAG_RPC: Byte = 0x01
        const val TAG_FRAME: Byte = 0x02
        const val KEEPALIVE_MS = 25_000L
        const val RPC_TIMEOUT_MS = 30_000L
    }

    private var ws: WebSocket? = null
    private val baseShared: ByteArray = Crypto.sharedKey(hostPublicKeyB64.fromB64(), ourKeyPair.secretKey)
    private var sessionKey: ByteArray? = null
    private val clientNonce = Crypto.randomBytes(Crypto.SESSION_NONCE_LEN)
    @Volatile private var ready = false
    private val sendSeq = AtomicLong(0)
    private var recvSeq = -1L
    private val rpcSeq = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private var keepalive: Timer? = null
    @Volatile private var closed = false

    /** Connect with a fresh single-use pairing token (never reuse one across connects). */
    fun connect(pairingToken: String) {
        val sep = if (relayEndpoint.contains('?')) "&" else "?"
        val url = "$relayEndpoint$sep" + "token=" + java.net.URLEncoder.encode(pairingToken, "UTF-8")
        val req = Request.Builder().url(url).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val hello = buildJsonObject {
                    put("type", "e2ee_hello")
                    put("publicKeyB64", ourKeyPair.publicKey.toB64())
                    put("nonceB64", clientNonce.toB64())
                }
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // Plaintext control frames are only meaningful before `ready`; once the
                // session is up, any re-key attempt is ignored (never close the socket).
                if (ready) return
                val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                if (o["type"]?.jsonPrimitive?.content == "e2ee_ready") {
                    val hostNonce = o["nonceB64"]?.jsonPrimitive?.content?.fromB64() ?: return
                    if (hostNonce.size != Crypto.SESSION_NONCE_LEN) return
                    sessionKey = Crypto.deriveSessionKey(baseShared, hostNonce, clientNonce)
                    sendSealed(TAG_RPC, "{\"type\":\"e2ee_auth\"}".toByteArray())
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleSealed(bytes.toByteArray())
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                teardown("closed: $code $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                teardown("failure: ${t.message}")
            }
        })
    }

    fun close() {
        closed = true
        keepalive?.cancel()
        ws?.close(1000, "bye")
        teardown("client closed")
    }

    private fun teardown(reason: String) {
        if (closed && reason != "client closed") return
        keepalive?.cancel()
        keepalive = null
        val wasReady = ready
        ready = false
        pending.values.forEach { it.completeExceptionally(RpcException("disconnected: $reason")) }
        pending.clear()
        if (!closed || wasReady) listener.onClosed(reason)
        closed = true
    }

    private fun handleSealed(box: ByteArray) {
        val key = sessionKey ?: return
        val plain = Crypto.decrypt(box, key) ?: return
        if (plain.size < 10) return
        if (plain[0] != ROLE_HOST) return // anti-reflection: sender role must be the peer's
        val seqHigh = Framing.readU32LE(plain, 1)
        val seqLow = Framing.readU32LE(plain, 5)
        val seq = (seqHigh shl 32) or seqLow
        if (seq <= recvSeq) return // strictly increasing
        recvSeq = seq
        val tag = plain[9]
        val body = plain.copyOfRange(10, plain.size)
        when (tag) {
            TAG_RPC -> handleRpc(body)
            TAG_FRAME -> Framing.decode(body)?.let { listener.onTermFrame(it) }
        }
    }

    private fun handleRpc(body: ByteArray) {
        val o = runCatching { json.parseToJsonElement(String(body)).jsonObject }.getOrNull() ?: return
        if (!ready && o["type"]?.jsonPrimitive?.content == "e2ee_authenticated") {
            ready = true
            startKeepalive()
            listener.onReady(Crypto.sasFromSharedKey(baseShared))
            return
        }
        when (o["kind"]?.jsonPrimitive?.content) {
            "res" -> {
                val id = o["id"]?.jsonPrimitive?.content ?: return
                pending.remove(id)?.complete(o)
            }
            "notify" -> listener.onNotify(
                o["method"]?.jsonPrimitive?.content ?: return, o["params"]
            )
            "keepalive" -> Unit // ignore inbound keepalives
        }
    }

    @Synchronized
    private fun sendSealed(tag: Byte, body: ByteArray): Boolean {
        val key = sessionKey ?: return false
        val socket = ws ?: return false
        val seq = sendSeq.getAndIncrement()
        val plain = ByteArray(10 + body.size)
        plain[0] = ROLE_CLIENT
        Framing.writeU32LE(plain, 1, seq ushr 32)
        Framing.writeU32LE(plain, 5, seq and 0xFFFFFFFFL)
        plain[9] = tag
        System.arraycopy(body, 0, plain, 10, body.size)
        return socket.send(Crypto.encrypt(plain, key).toByteString())
    }

    private fun startKeepalive() {
        keepalive?.cancel()
        keepalive = Timer("relay-keepalive", true).apply {
            scheduleAtFixedRate(object : TimerTask() {
                override fun run() {
                    sendSealed(TAG_RPC, "{\"kind\":\"keepalive\"}".toByteArray())
                }
            }, KEEPALIVE_MS, KEEPALIVE_MS)
        }
    }

    // ---- application surface ----

    /** RPC over TAG_RPC. Throws [RpcException] on error responses (incl. "Awaiting host approval."). */
    suspend fun rpc(method: String, params: JsonObject? = null): JsonObject {
        check(ready) { "socket not ready" }
        val id = "client-rpc-${rpcSeq.incrementAndGet()}-${System.currentTimeMillis()}"
        val env = buildJsonObject {
            put("kind", "req")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val waiter = CompletableDeferred<JsonObject>()
        pending[id] = waiter
        if (!sendSealed(TAG_RPC, env.toString().toByteArray())) {
            pending.remove(id)
            throw RpcException("send failed")
        }
        val res = kotlinx.coroutines.withTimeoutOrNull(RPC_TIMEOUT_MS) { waiter.await() }
            ?: run { pending.remove(id); throw RpcException("rpc timeout: $method") }
        if (res["ok"]?.jsonPrimitive?.content != "true") {
            val msg = (res["body"] as? JsonObject)?.get("message")?.jsonPrimitive?.content ?: "unknown error"
            throw RpcException(msg)
        }
        return (res["body"] as? JsonObject) ?: buildJsonObject { }
    }

    fun sendNotify(method: String, params: JsonObject?) {
        val env = buildJsonObject {
            put("kind", "notify")
            put("method", method)
            if (params != null) put("params", params)
        }
        sendSealed(TAG_RPC, env.toString().toByteArray())
    }

    fun sendTermFrame(opcode: Int, streamId: Long, payload: ByteArray = ByteArray(0)): Boolean {
        val ok = sendSealed(TAG_FRAME, Framing.encode(opcode, streamId, 0, payload))
        android.util.Log.d("NTterm", "sendTermFrame op=$opcode sid=$streamId len=${payload.size} ok=$ok")
        return ok
    }

    val isReady: Boolean get() = ready
}

class RpcException(message: String) : Exception(message) {
    val awaitingApproval: Boolean get() = message?.contains("Awaiting host approval") == true
}
