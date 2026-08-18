package dev.nodeterm.android.net

import dev.nodeterm.android.model.ProjectsSnapshot
import dev.nodeterm.android.store.PairedHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

sealed class ConnState {
    data object Disconnected : ConnState()
    data object Connecting : ConnState()
    data class AwaitingApproval(val sas: String) : ConnState()
    data class Ready(val sas: String) : ConnState()
    data class Failed(val reason: String) : ConnState()
}

/** Owns the relay connection and fans terminal frames out per streamId. */
object ConnectionManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val state = MutableStateFlow<ConnState>(ConnState.Disconnected)
    val snapshot = MutableStateFlow<ProjectsSnapshot?>(null)

    private var socket: RelaySocket? = null
    private var host: PairedHost? = null
    private var pollJob: Job? = null
    private var userClosed = false
    private var reconnectAttempt = 0

    interface TermSink {
        fun onSnapshot(text: String)
        fun onOutput(data: ByteArray)
        fun onError(exitCode: Int?)
    }

    private class StreamState(val sink: TermSink) {
        var snapshotBuf: java.io.ByteArrayOutputStream? = null
    }

    private val streams = ConcurrentHashMap<Long, StreamState>()

    fun connect(paired: PairedHost) {
        userClosed = false
        host = paired
        state.value = ConnState.Connecting
        scope.launch { doConnect(paired) }
    }

    private suspend fun doConnect(paired: PairedHost) {
        try {
            val token = RelayApi(paired.apiBase).join(paired.relayHostId, paired.relayDeviceToken)
            val s = RelaySocket(
                relayEndpoint = paired.relayEndpoint,
                ourKeyPair = paired.boxKeyPair(),
                hostPublicKeyB64 = paired.relayHostPublicKeyB64,
                listener = object : RelaySocket.Listener {
                    override fun onReady(sas: String) {
                        reconnectAttempt = 0
                        startApprovalPoll(sas)
                    }

                    override fun onTermFrame(frame: Framing.Frame) = dispatchFrame(frame)

                    override fun onNotify(method: String, params: JsonElement?) {
                        // canvas:state etc. — not consumed in v1
                    }

                    override fun onClosed(reason: String) {
                        streams.values.forEach { it.sink.onError(null) }
                        streams.clear()
                        pollJob?.cancel()
                        if (!userClosed) scheduleReconnect(reason)
                        else state.value = ConnState.Disconnected
                    }
                }
            )
            socket = s
            s.connect(token)
        } catch (e: Exception) {
            scheduleReconnect(e.message ?: "connect failed")
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (userClosed) return
        val paired = host ?: return
        val attempt = reconnectAttempt++
        if (attempt >= 5) {
            state.value = ConnState.Failed(reason)
            return
        }
        state.value = ConnState.Connecting
        scope.launch {
            delay(longArrayOf(1000, 2000, 4000, 8000, 15000)[attempt.coerceAtMost(4)])
            doConnect(paired) // relay tokens are single-use: every reconnect mints a fresh one
        }
    }

    /** Pre-approval, every request answers "Awaiting host approval." — poll until the human approves. */
    private fun startApprovalPoll(sas: String) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (true) {
                try {
                    refreshOnce()
                    state.value = ConnState.Ready(sas)
                    delay(8000)
                } catch (e: RpcException) {
                    if (e.awaitingApproval) {
                        state.value = ConnState.AwaitingApproval(sas)
                        delay(2500)
                    } else {
                        delay(8000)
                    }
                } catch (e: Exception) {
                    delay(8000)
                }
            }
        }
    }

    private suspend fun refreshOnce() {
        val s = socket ?: throw RpcException("not connected")
        val body = s.rpc("projects.list")
        val blob = body["output"]?.jsonPrimitive?.content ?: ""
        snapshot.value = ProjectsSnapshot.parse(blob)
    }

    fun refresh() {
        scope.launch { runCatching { refreshOnce() } }
    }

    fun disconnect() {
        userClosed = true
        pollJob?.cancel()
        socket?.close()
        socket = null
        state.value = ConnState.Disconnected
    }

    // ---- terminals ----

    data class Attached(val streamId: Long, val fresh: Boolean)

    suspend fun attach(nodeId: String, cols: Int, rows: Int, sink: TermSink): Attached {
        val s = socket ?: throw RpcException("not connected")
        val body = s.rpc("pty.attach", buildJsonObject {
            put("nodeId", nodeId)
            put("cols", cols)
            put("rows", rows)
        })
        val streamId = body["streamId"]?.jsonPrimitive?.content?.toLongOrNull()
            ?: throw RpcException("pty.attach: no streamId")
        val fresh = body["fresh"]?.jsonPrimitive?.content == "true"
        streams[streamId] = StreamState(sink)
        return Attached(streamId, fresh)
    }

    fun input(streamId: Long, data: ByteArray) {
        socket?.sendTermFrame(Framing.Op.INPUT, streamId, data)
    }

    fun resize(streamId: Long, cols: Int, rows: Int) {
        socket?.sendTermFrame(Framing.Op.RESIZE, streamId, Framing.resizePayload(cols, rows))
    }

    fun scroll(streamId: Long, up: Boolean, lines: Int) {
        scope.launch {
            runCatching {
                socket?.rpc("pty.scroll", buildJsonObject {
                    put("streamId", streamId)
                    put("dir", if (up) "up" else "down")
                    put("lines", lines)
                })
            }
        }
    }

    fun kill(streamId: Long) {
        streams.remove(streamId)
        scope.launch {
            runCatching { socket?.rpc("pty.kill", buildJsonObject { put("streamId", streamId) }) }
        }
    }

    private fun dispatchFrame(frame: Framing.Frame) {
        android.util.Log.d("NTterm", "recvFrame op=${frame.opcode} sid=${frame.streamId} len=${frame.payload.size}")
        val st = streams[frame.streamId] ?: return
        when (frame.opcode) {
            Framing.Op.SNAPSHOT_START -> st.snapshotBuf = java.io.ByteArrayOutputStream()
            Framing.Op.SNAPSHOT_CHUNK -> st.snapshotBuf?.write(frame.payload)
            Framing.Op.SNAPSHOT_END -> {
                // Reassemble bytes first: multi-byte UTF-8 sequences can span chunk boundaries.
                val text = st.snapshotBuf?.toByteArray()?.toString(Charsets.UTF_8) ?: ""
                st.snapshotBuf = null
                st.sink.onSnapshot(text)
            }
            Framing.Op.OUTPUT -> st.sink.onOutput(frame.payload)
            Framing.Op.ERROR -> {
                // ERROR payload = JSON {"exitCode": n}
                val exit = runCatching {
                    (kotlinx.serialization.json.Json.parseToJsonElement(String(frame.payload))
                        as? JsonObject)?.get("exitCode")?.jsonPrimitive?.content?.toIntOrNull()
                }.getOrNull()
                streams.remove(frame.streamId)
                st.sink.onError(exit)
            }
        }
    }
}
