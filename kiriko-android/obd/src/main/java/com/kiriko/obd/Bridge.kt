package com.kiriko.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * ELM327 köprüsü: telefonda bir TCP sunucusu açar; diğer uygulamalar buna Wi-Fi ELM327'ye
 * bağlanır gibi bağlanır (HUD Pro'da adres "wifi://127.0.0.1:35001"). Gerçek adaptör Kiriko OBD'de
 * kalır, böylece aynı anda iki uygulama veri okuyabilir.
 */
object ElmBridge {
    const val PORT = 35001
    data class Status(val running: Boolean = false, val clients: Int = 0, val lan: Boolean = false, val error: String? = null)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    @Volatile private var server: ServerSocket? = null
    private val clients = AtomicInteger(0)
    private val sockets = java.util.Collections.synchronizedSet(HashSet<Socket>())

    /** lan: true ise aynı ağdaki diğer cihazlar (ör. teyp, tablet) da bağlanabilir. */
    fun start(lan: Boolean) {
        stop()
        try {
            val s = ServerSocket(PORT, 8, if (lan) null else InetAddress.getByName("127.0.0.1"))
            s.reuseAddress = true
            server = s
            _status.value = Status(true, 0, lan)
            thread(name = "elm-bridge", isDaemon = true) {
                while (!s.isClosed) {
                    val c = try { s.accept() } catch (_: IOException) { break }
                    sockets += c
                    thread(name = "elm-bridge-client", isDaemon = true) { serve(c) }
                }
            }
        } catch (e: IOException) {
            _status.value = Status(false, 0, lan, "Port $PORT açılamadı: ${e.message}")
        }
    }

    fun stop() {
        try { server?.close() } catch (_: IOException) {}
        server = null
        synchronized(sockets) { sockets.forEach { try { it.close() } catch (_: IOException) {} }; sockets.clear() }
        clients.set(0)
        _status.value = _status.value.copy(running = false, clients = 0, error = null)
    }

    private fun serve(c: Socket) {
        _status.value = _status.value.copy(clients = clients.incrementAndGet())
        val emu = ElmEmulator { ObdEngine.state.value }
        try {
            c.tcpNoDelay = true
            val input = c.getInputStream(); val out = c.getOutputStream()
            val line = StringBuilder()
            out.write(">".toByteArray()); out.flush()
            while (true) {
                val b = input.read()
                if (b < 0) break
                val ch = b.toChar()
                if (ch == '\r' || ch == '\n') {
                    if (line.isEmpty()) continue
                    val reply = emu.handle(line.toString())
                    line.setLength(0)
                    out.write((reply + "\r>").toByteArray(Charsets.US_ASCII)); out.flush()
                } else if (line.length < 64) line.append(ch)
            }
        } catch (_: IOException) {
        } finally {
            sockets -= c
            try { c.close() } catch (_: IOException) {}
            _status.value = _status.value.copy(clients = clients.decrementAndGet().coerceAtLeast(0))
        }
    }
}
