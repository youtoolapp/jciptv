package app.jciptv.core

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * Typing a login with a TV remote is miserable, so the TV shows an address and a code, and the form opens on your phone.
 * Runs only while that screen is open, only on the home network, and needs the code shown on the TV.
 */
class PhoneLink(private val receive: (Map<String, String>) -> String?) : AutoCloseable {
    val code = (1..6).map { "23456789"[java.security.SecureRandom().nextInt(8)] }.joinToString("")
    private val socket = ServerSocket(0)
    private var wrong = 0
    val address: String? = lanAddress()?.let { "http://$it:${socket.localPort}/$code" }

    init {
        thread(isDaemon = true, name = "phone-link") {
            while (!socket.isClosed) try { socket.accept().use { it.soTimeout = 8000; serve(it) } } catch (_: Exception) {}
        }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered()
        fun line(): String { val b = StringBuilder(); while (b.length < 4096) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
        val first = line().split(' '); if (first.size < 2) return
        var length = 0
        while (true) { val h = line(); if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) length = h.substringAfter(':').trim().toIntOrNull() ?: 0 }
        if (first[1].trim('/') != code || wrong > 20) { wrong++; return reply(s, 404, page("<h1>Wrong code</h1><p>Open the address shown on your TV, including the code at the end.</p>")) }
        if (first[0] != "POST") return reply(s, 200, page(form()))
        if (length !in 1..5_000_000) return reply(s, 400, page("<h1>Nothing arrived</h1>"))
        val body = ByteArray(length); var n = 0
        while (n < length) { val r = input.read(body, n, length - n); if (r < 0) break; n += r }
        val fields = String(body, 0, n).split('&').filter { '=' in it }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val error = receive(fields)
        reply(s, 200, page(if (error == null) "<h1>Done</h1><p>Look at your TV. You can close this page.</p>" else "<h1>That didn't work</h1><p>${esc(error)}</p>" + form(fields)))
    }

    private fun reply(s: Socket, status: Int, html: String) {
        val b = html.toByteArray()
        s.getOutputStream().apply { write("HTTP/1.1 $status OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
    }
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    private fun form(v: Map<String, String> = emptyMap()) = """<h1>Send your login to the TV</h1><form method="post">
<label>Server address, or your full playlist link<input name="server" required autocapitalize="off" autocorrect="off" value="${esc(v["server"].orEmpty())}"></label>
<label>Username<input name="user" autocapitalize="off" autocorrect="off" value="${esc(v["user"].orEmpty())}"></label>
<label>Password<input name="pass" type="password"></label>
<label>Name for this playlist (optional)<input name="name" value="${esc(v["name"].orEmpty())}"></label>
<button>Sign in on the TV</button></form><p>This goes straight to your TV over your own Wi-Fi.</p>"""
    private fun page(body: String) = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><title>JCIPTV</title><style>
body{background:#0b1918;color:#f5efdf;font:17px system-ui;margin:0;padding:28px 20px;max-width:460px}h1{font-size:26px;line-height:1.15}label{display:block;margin:16px 0;color:#a6b8b1}
input{display:block;width:100%;box-sizing:border-box;margin-top:6px;padding:13px;font-size:17px;border-radius:10px;border:2px solid #2b4844;background:#122624;color:#f5efdf}
button{width:100%;padding:15px;font-size:17px;font-weight:700;border:0;border-radius:10px;background:#ffb52e;color:#221700}p{color:#a6b8b1}</style>$body"""

    override fun close() = socket.close()

}

/** This device's address on the home network, never the VPN's. */
fun lanAddress(): String? = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !Regex("tun|ppp|wg|vpn").containsMatchIn(it.name.lowercase()) }
        .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
