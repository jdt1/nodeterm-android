package dev.nodeterm.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.nodeterm.android.crypto.Crypto
import dev.nodeterm.android.crypto.toB64
import dev.nodeterm.android.net.PairingClient
import dev.nodeterm.android.net.PairingPayload
import dev.nodeterm.android.store.CredsStore
import dev.nodeterm.android.store.PairedHost
import dev.nodeterm.android.store.newBoxIdentity
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun PairScreen(onPaired: () -> Unit, autoPairJson: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pasted by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun pairWith(text: String) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val payload = PairingPayload.parse(text)
                val deviceId = UUID.randomUUID().toString()
                val (sshLine, sshSecret) = Crypto.genSshEd25519("nodeterm-android-$deviceId")
                val (boxPk, boxSk) = newBoxIdentity()
                val result = PairingClient().pair(
                    payload = payload,
                    sshPublicKeyLine = sshLine,
                    deviceName = android.os.Build.MODEL ?: "Android",
                    deviceId = deviceId
                )
                val relay = result.relay ?: payload.relay
                    ?: throw Exception("Host has no relay enabled — enable Phone access in nodeterm Settings.")
                val relayToken = result.relayDeviceToken
                    ?: throw Exception("Pairing succeeded but no relay device token was issued.")
                CredsStore(context).save(
                    PairedHost(
                        hostName = payload.hostName ?: payload.host,
                        deviceId = result.deviceId,
                        agentToken = result.agentToken,
                        relayHostId = relay.hostId,
                        relayHostPublicKeyB64 = relay.hostPublicKeyB64,
                        relayEndpoint = relay.relayEndpoint,
                        relayDeviceToken = relayToken,
                        boxPublicKeyB64 = boxPk,
                        boxSecretKeyB64 = boxSk,
                        sshPublicKeyLine = sshLine,
                        sshSecretKeyB64 = sshSecret.toB64()
                    )
                )
                onPaired()
            } catch (e: Exception) {
                error = e.message ?: "pairing failed"
            } finally {
                busy = false
            }
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { pairWith(it) }
    }

    androidx.compose.runtime.LaunchedEffect(autoPairJson) {
        if (!autoPairJson.isNullOrBlank()) {
            pasted = autoPairJson
            pairWith(autoPairJson)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center
    ) {
        Text("nodeterm", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Pair with your desktop: open the phone-pairing popover in nodeterm " +
                "(Settings → Phone) and scan the QR code. Your phone must be on the same network to pair.",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(24.dp))
        if (busy) {
            CircularProgressIndicator()
        } else {
            Button(onClick = {
                scanLauncher.launch(ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt("Scan the nodeterm pairing QR")
                    setBeepEnabled(false)
                    setOrientationLocked(false)
                })
            }, modifier = Modifier.fillMaxWidth()) { Text("Scan pairing QR") }
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it },
                label = { Text("…or paste the pairing JSON") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { pairWith(pasted) },
                enabled = pasted.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Pair") }
        }
        error?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
    }
}
