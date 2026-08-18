package dev.nodeterm.android.store

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.nodeterm.android.crypto.Crypto
import dev.nodeterm.android.crypto.fromB64
import dev.nodeterm.android.crypto.toB64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore(name = "nodeterm")
private val KEY_HOST = stringPreferencesKey("pairedHost")
private val json = Json { ignoreUnknownKeys = true }

/**
 * Persisted pairing state. NOTE (v1): stored in plain DataStore; move the box/SSH secret
 * keys into Android Keystore-wrapped encryption before any public release.
 */
@Serializable
data class PairedHost(
    val hostName: String,
    val deviceId: String,
    val agentToken: String,
    val relayHostId: String,
    val relayHostPublicKeyB64: String,
    val relayEndpoint: String,
    val relayDeviceToken: String,
    /** Our persistent NaCl box identity — pin-once on the desktop depends on this being stable. */
    val boxPublicKeyB64: String,
    val boxSecretKeyB64: String,
    val sshPublicKeyLine: String,
    val sshSecretKeyB64: String,
    val apiBase: String = "https://api.nodeterm.dev"
) {
    fun boxKeyPair(): Crypto.KeyPair =
        Crypto.KeyPair(boxPublicKeyB64.fromB64(), boxSecretKeyB64.fromB64())
}

class CredsStore(private val context: Context) {
    val host: Flow<PairedHost?> = context.dataStore.data.map { prefs ->
        prefs[KEY_HOST]?.let { runCatching { json.decodeFromString<PairedHost>(it) }.getOrNull() }
    }

    suspend fun current(): PairedHost? = host.first()

    suspend fun save(host: PairedHost) {
        context.dataStore.edit { it[KEY_HOST] = json.encodeToString(host) }
    }

    suspend fun clear() {
        context.dataStore.edit { it.remove(KEY_HOST) }
    }
}

fun newBoxIdentity(): Pair<String, String> {
    val kp = Crypto.genBoxKeyPair()
    return Pair(kp.publicKey.toB64(), kp.secretKey.toB64())
}
