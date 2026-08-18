package dev.nodeterm.android.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val json = Json { ignoreUnknownKeys = true }

/**
 * nodeterm backend API (default https://api.nodeterm.dev). The desktop repo does not
 * contain the phone-side join endpoint, so the response parsing is tolerant about the
 * token field name (`pairingToken` per the host-token mint's shape).
 */
class RelayApi(
    private val apiBase: String = "https://api.nodeterm.dev",
    private val http: OkHttpClient = defaultHttp()
) {
    /** Mint a fresh single-use relay join token (~120 s TTL). One token per connect attempt. */
    suspend fun join(hostId: String, deviceToken: String): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("hostId", hostId)
            put("deviceToken", deviceToken)
        }.toString()
        val req = Request.Builder()
            .url("$apiBase/v1/relay/join")
            .header("Authorization", "Bearer $deviceToken")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val text = res.body?.string() ?: ""
            if (!res.isSuccessful) throw RelayApiException("relay join failed (${res.code}): $text")
            val o = json.parseToJsonElement(text).jsonObject
            val token = o["pairingToken"] ?: o["token"] ?: o["joinToken"]
            token?.jsonPrimitive?.content
                ?: throw RelayApiException("relay join: no token in response: $text")
        }
    }
}

class RelayApiException(message: String) : Exception(message)
