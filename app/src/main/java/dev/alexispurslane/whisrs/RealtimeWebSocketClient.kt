package dev.alexispurslane.whisrs

import dev.alexispurslane.whisrs.core.RealtimeWire
import dev.alexispurslane.whisrs.core.ServerEvent
import dev.alexispurslane.whisrs.core.ServerSettings
import dev.alexispurslane.whisrs.core.classifyTransportFailure
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Thin OkHttp WebSocket client with short connect timeouts so unreachable LAN/VPN hosts fail fast.
 */
class RealtimeWebSocketClient {

    private class ActiveConnection(
        @Volatile var socket: WebSocket? = null,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val activeConnection = AtomicReference<ActiveConnection?>(null)

    fun connect(
        url: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val conn = ActiveConnection()
        val previous = activeConnection.getAndSet(conn)
        previous?.socket?.close(NORMAL_CLOSE_CODE, "Session superseded")

        val request = try {
            Request.Builder().url(url).build()
        } catch (e: Exception) {
            activeConnection.compareAndSet(conn, null)
            onFailure(e.message ?: "Invalid WebSocket URL.")
            return
        }

        val socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (conn.socket == null) conn.socket = webSocket
                    if (activeConnection.get() === conn) onOpen()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (activeConnection.get() === conn) onMessage(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                    if (activeConnection.compareAndSet(conn, null)) {
                        onFailure(reason.ifBlank { "Server closed connection (code $code)." })
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    // Client-initiated close()/supersede already cleared activeConnection; any
                    // remaining compareAndSet match here is an unexpected server-initiated close.
                    if (activeConnection.compareAndSet(conn, null)) {
                        onFailure(reason.ifBlank { "Server closed connection (code $code)." })
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (activeConnection.compareAndSet(conn, null)) {
                        val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                        onFailure("Could not reach server: $detail")
                    }
                }
            },
        )
        conn.socket = socket
        if (activeConnection.get() !== conn) {
            socket.close(NORMAL_CLOSE_CODE, "Session superseded")
        }
    }

    fun send(text: String) {
        activeConnection.get()?.socket?.send(text)
    }

    fun close() {
        activeConnection.getAndSet(null)?.socket?.close(NORMAL_CLOSE_CODE, "Session finished")
    }

    /** Closes any live socket and releases OkHttp's dispatcher threads and connection pool. */
    fun shutdown() {
        close()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    sealed interface ProbeResult {
        data class Connected(val latencyMs: Long, val model: String) : ProbeResult
        data class Failed(val message: String) : ProbeResult
    }

    /**
     * Performs a bounded live WebSocket handshake plus `session.update` probe for the Settings screen.
     */
    suspend fun probeConnection(settings: ServerSettings): ProbeResult =
        withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val startedNanos = System.nanoTime()
                val request = try {
                    Request.Builder().url(settings.url).build()
                } catch (e: Exception) {
                    cont.resume(ProbeResult.Failed(e.message ?: "Invalid WebSocket URL."))
                    return@suspendCancellableCoroutine
                }

                val completed = AtomicBoolean(false)
                fun finish(result: ProbeResult, ws: WebSocket?) {
                    if (!completed.compareAndSet(false, true)) return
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

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, null)
                            val detail = reason.ifBlank { "Server closed connection (code $code)." }
                            finish(ProbeResult.Failed(detail), null)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            val detail = reason.ifBlank { "Server closed connection (code $code)." }
                            finish(ProbeResult.Failed(detail), null)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                            val (_, friendly) = classifyTransportFailure(detail)
                            finish(ProbeResult.Failed(friendly), null)
                        }
                    },
                )
                cont.invokeOnCancellation { ws.cancel() }
            }
        } ?: ProbeResult.Failed("Timed out waiting for server handshake.")

    private companion object {
        const val NORMAL_CLOSE_CODE = 1000
        const val PROBE_TIMEOUT_MS = 5_000L
    }
}
