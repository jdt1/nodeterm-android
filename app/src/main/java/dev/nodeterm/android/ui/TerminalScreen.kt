package dev.nodeterm.android.ui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.nodeterm.android.crypto.toB64
import dev.nodeterm.android.net.ConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/** A live view of one desktop tmux session, rendered by xterm.js in a WebView. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TerminalScreen(nodeId: String, title: String, onBack: () -> Unit) {
    var statusText by remember { mutableStateOf("attaching…") }
    val scope = remember { MainScope() }
    val streamIdRef = remember { AtomicLong(-1) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(statusText, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                if ((ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                    WebView.setWebContentsDebuggingEnabled(true)
                }
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = true
                    // The WebView must hold ANDROID view focus or IME text lands in the Compose
                    // layer while xterm's textarea only *looks* focused (document.hasFocus()=false).
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setOnTouchListener { v, _ -> v.requestFocus(); false }
                    setBackgroundColor(android.graphics.Color.BLACK)
                    val web = this

                    fun runJs(js: String) = web.post { web.evaluateJavascript(js, null) }

                    val sink = object : ConnectionManager.TermSink {
                        override fun onSnapshot(text: String) {
                            runJs("ntClear(); ntWrite('${text.toByteArray().toB64()}')")
                        }
                        override fun onOutput(data: ByteArray) {
                            runJs("ntWrite('${data.toB64()}')")
                        }
                        override fun onError(exitCode: Int?) {
                            web.post { statusText = if (exitCode != null) "closed (exit $exitCode)" else "disconnected" }
                        }
                    }

                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onReady(cols: Int, rows: Int) {
                            CoroutineScope(Dispatchers.IO).launch {
                                try {
                                    val attached = ConnectionManager.attach(nodeId, cols, rows, sink)
                                    streamIdRef.set(attached.streamId)
                                    web.post { statusText = if (attached.fresh) "new session" else "live" }
                                } catch (e: Exception) {
                                    web.post { statusText = "attach failed: ${e.message}" }
                                }
                            }
                        }

                        @JavascriptInterface
                        fun onInput(b64: String) {
                            val sid = streamIdRef.get()
                            android.util.Log.d("NTterm", "onInput sid=$sid b64len=${b64.length}")
                            if (sid >= 0) ConnectionManager.input(
                                sid, android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                            )
                        }

                        @JavascriptInterface
                        fun onResize(cols: Int, rows: Int) {
                            val sid = streamIdRef.get()
                            if (sid >= 0) ConnectionManager.resize(sid, cols, rows)
                        }
                    }, "NT")

                    loadUrl("file:///android_asset/term.html")
                }
            }
        )
    }

    DisposableEffect(nodeId) {
        onDispose {
            val sid = streamIdRef.get()
            if (sid >= 0) ConnectionManager.kill(sid) // detach; the tmux session keeps running
            scope.cancel()
        }
    }
}
