package dev.alexispurslane.whisrs

import dev.alexispurslane.whisrs.core.RealtimeWire
import dev.alexispurslane.whisrs.core.ServerEvent
import dev.alexispurslane.whisrs.core.ServerSettings
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Thin OkHttp WebSocket client with short connect timeouts so unreachable Tailscale hosts fail fast.
 */
class RealtimeWebSocketClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private var activeSocket: WebSocket? = null

    fun connect(
        url: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        close()
        val request = Request.Builder().url(url).build()
        val socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (activeSocket === webSocket) onOpen()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (activeSocket === webSocket) onMessage(text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (activeSocket === webSocket) {
                        activeSocket = null
                        if (code != NORMAL_CLOSE_CODE) {
                            onFailure(reason.ifBlank { "Server closed connection (code $code)." })
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (activeSocket === webSocket) {
                        activeSocket = null
                        val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                        onFailure("Could not reach server: $detail")
                    }
                }
            },
        )
        activeSocket = socket
    }

    fun send(text: String) {
        activeSocket?.send(text)
    }

    fun close() {
        val current = activeSocket
        activeSocket = null
        current?.close(NORMAL_CLOSE_CODE, "Session finished")
    }

    sealed interface ProbeResult {
        data class Connected(val latencyMs: Long, val model: String) : ProbeResult
        data class Failed(val message: String) : ProbeResult
    }

    /**
     * Performs a live WebSocket handshake plus `session.update` probe for the Settings screen.
     */
    suspend fun probeConnection(settings: ServerSettings): ProbeResult =
        suspendCancellableCoroutine { cont ->
            val startedNanos = System.nanoTime()
            val request = try {
                Request.Builder().url(settings.url).build()
            } catch (e: Exception) {
                cont.resume(ProbeResult.Failed(e.message ?: "Invalid WebSocket URL."))
                return@suspendCancellableCoroutine
            }

            var completed = false
            fun finish(result: ProbeResult, ws: WebSocket?) {
                if (completed) return
                completed = true
                ws?.close(NORMAL_CLOSE_CODE, "Probe complete")
                if (cont.isActive) cont.resume(result)
            }

            val ws = client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(RealtimeWire.encodeSessionUpdate(settings.model))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        when (val event = RealtimeWire.decodeServerEvent(text)) {
                            is ServerEvent.SessionUpdated -> {
                                val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
                                finish(ProbeResult.Connected(elapsedMs, settings.model), webSocket)
                            }
                            is ServerEvent.Error -> finish(ProbeResult.Failed(event.message), webSocket)
                            else -> Unit
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                        finish(ProbeResult.Failed("Connection failed: $detail"), null)
                    }
                },
            )
            cont.invokeOnCancellation { ws.cancel() }
        }

    private companion object {
        const val NORMAL_CLOSE_CODE = 1000
    }
}
