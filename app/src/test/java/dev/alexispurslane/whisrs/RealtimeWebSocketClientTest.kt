package dev.alexispurslane.whisrs

import dev.alexispurslane.whisrs.core.ServerSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class RealtimeWebSocketClientTest {

    private class LoopbackWsServer(
        private val onConnected: (OutputStream, BufferedReader) -> Unit,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0)
        val url: String = "ws://127.0.0.1:${serverSocket.localPort}/realtime"
        private val worker: Thread = thread(isDaemon = true, name = "test-ws-server") {
            try {
                serverSocket.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                    var wsKey: String? = null
                    while (true) {
                        val line = reader.readLine() ?: return@use
                        if (line.isEmpty()) break
                        if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) {
                            wsKey = line.substringAfter(':').trim()
                        }
                    }
                    val accept = computeAccept(wsKey ?: return@use)
                    val out = socket.getOutputStream()
                    val handshake = "HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $accept\r\n\r\n"
                    out.write(handshake.toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    onConnected(out, reader)
                }
            } catch (_: Exception) {
            }
        }

        override fun close() {
            try {
                serverSocket.close()
            } catch (_: Exception) {
            }
            worker.join(1000)
        }

        companion object {
            private fun computeAccept(key: String): String {
                val sha1 = MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII))
                return Base64.getEncoder().encodeToString(sha1)
            }

            fun writeTextFrame(out: OutputStream, payload: String) {
                val bytes = payload.toByteArray(StandardCharsets.UTF_8)
                out.write(0x81) // FIN + text frame
                when {
                    bytes.size < 126 -> out.write(bytes.size)
                    else -> {
                        out.write(126)
                        out.write((bytes.size shr 8) and 0xFF)
                        out.write(bytes.size and 0xFF)
                    }
                }
                out.write(bytes)
                out.flush()
            }

            fun writeCloseFrame(out: OutputStream, code: Int, reason: String = "") {
                val reasonBytes = reason.toByteArray(StandardCharsets.UTF_8)
                val payloadLen = 2 + reasonBytes.size
                out.write(0x88) // FIN + close frame
                out.write(payloadLen)
                out.write((code shr 8) and 0xFF)
                out.write(code and 0xFF)
                out.write(reasonBytes)
                out.flush()
            }
        }
    }

    @Test
    fun cleanServerClose1000InvokesOnFailurePromptly() {
        val opened = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val failureReason = AtomicReference<String>()
        val client = RealtimeWebSocketClient()

        LoopbackWsServer { out, _ ->
            // Immediately initiate a clean 1000 close from the server side.
            Thread.sleep(40)
            LoopbackWsServer.writeCloseFrame(out, 1000, "idle shutdown")
            Thread.sleep(500)
        }.use { server ->
            try {
                client.connect(
                    url = server.url,
                    onOpen = { opened.countDown() },
                    onMessage = {},
                    onFailure = { reason ->
                        failureReason.set(reason)
                        failed.countDown()
                    },
                )
                assertTrue("Expected socket open", opened.await(3, TimeUnit.SECONDS))
                assertTrue("Expected onFailure on server-initiated 1000 close", failed.await(3, TimeUnit.SECONDS))
                assertEquals("idle shutdown", failureReason.get())
            } finally {
                client.shutdown()
            }
        }
    }

    @Test
    fun probeConnectionSucceedsOnSessionUpdatedAndFailsFastOnServerClose() = runBlocking {
        // Success path
        val client1 = RealtimeWebSocketClient()
        LoopbackWsServer { out, _ ->
            Thread.sleep(30)
            LoopbackWsServer.writeTextFrame(out, """{"type":"session.updated","session":{"model":"lfm3-audio-tidy"}}""")
            Thread.sleep(200)
        }.use { server ->
            try {
                val result = client1.probeConnection(ServerSettings(url = server.url, model = "lfm3-audio-tidy"))
                assertTrue("Expected Connected but got $result", result is RealtimeWebSocketClient.ProbeResult.Connected)
                assertEquals("lfm3-audio-tidy", (result as RealtimeWebSocketClient.ProbeResult.Connected).model)
            } finally {
                client1.shutdown()
            }
        }

        // Fast-fail path when server closes right after handshake
        val client2 = RealtimeWebSocketClient()
        LoopbackWsServer { out, _ ->
            Thread.sleep(30)
            LoopbackWsServer.writeCloseFrame(out, 1008, "unauthorized")
            Thread.sleep(300)
        }.use { server ->
            try {
                val startNs = System.nanoTime()
                val result = client2.probeConnection(
                    ServerSettings(url = server.url, model = "lfm3-audio-tidy"),
                )
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertTrue("Expected Failed but got $result", result is RealtimeWebSocketClient.ProbeResult.Failed)
                assertTrue("Probe should fail fast (<2500ms), took ${elapsedMs}ms", elapsedMs < 2500L)
            } finally {
                client2.shutdown()
            }
        }
    }
}
