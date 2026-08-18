package dev.nodeterm.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.nodeterm.android.net.ConnectionManager
import dev.nodeterm.android.store.CredsStore
import dev.nodeterm.android.ui.PairScreen
import dev.nodeterm.android.ui.SessionsScreen
import dev.nodeterm.android.ui.TerminalScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug/automation hook: `adb shell am start ... --es pairPayloadB64 <b64>` pre-fills
        // and auto-submits the pairing payload (base64 sidesteps shell quoting entirely).
        val pairJson = intent.getStringExtra("pairPayloadB64")?.let {
            runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }.getOrNull()
        }
        setContent {
            NodetermTheme {
                Surface(modifier = Modifier.fillMaxSize()) { App(pairJson) }
            }
        }
    }
}

private sealed class Screen {
    data object Loading : Screen()
    data object Pair : Screen()
    data object Sessions : Screen()
    data class Terminal(val nodeId: String, val title: String) : Screen()
}

@Composable
private fun App(autoPairJson: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val creds = remember { CredsStore(context) }
    val paired by creds.host.collectAsState(initial = null)
    var screen by remember { mutableStateOf<Screen>(Screen.Loading) }

    LaunchedEffect(paired) {
        when {
            paired == null && screen is Screen.Loading -> screen = Screen.Pair
            paired != null -> {
                ConnectionManager.connect(paired!!)
                if (screen is Screen.Loading || screen is Screen.Pair) screen = Screen.Sessions
            }
        }
    }

    when (val s = screen) {
        is Screen.Loading -> Unit
        is Screen.Pair -> PairScreen(onPaired = { screen = Screen.Sessions }, autoPairJson = autoPairJson)
        is Screen.Sessions -> SessionsScreen(
            onOpenTerminal = { nodeId, title -> screen = Screen.Terminal(nodeId, title) },
            onUnpair = {
                scope.launch {
                    ConnectionManager.disconnect()
                    creds.clear()
                    screen = Screen.Pair
                }
            }
        )
        is Screen.Terminal -> TerminalScreen(
            nodeId = s.nodeId,
            title = s.title,
            onBack = { screen = Screen.Sessions }
        )
    }
}

@Composable
fun NodetermTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), content = content)
}
