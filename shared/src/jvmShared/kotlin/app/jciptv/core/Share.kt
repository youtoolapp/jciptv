package app.jciptv.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread

/**
 * Hands this device's tidying to others on the same Wi-Fi, for as long as the code is on screen. Never includes the login.
 * The code is all anyone types: its first three digits are the end of this device's address, and the rest is a secret.
 */
class ShareHost(private val setup: () -> String, at: String? = lanAddress(), private val given: () -> Unit) : AutoCloseable {
    private val here = at ?: throw IOException("This device isn't on Wi-Fi or a home network.")
    private val secret = (1..5).map { java.security.SecureRandom().nextInt(10) }.joinToString("")
    val code = here.substringAfterLast('.').padStart(3, '0') + secret
    private val socket = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(here, Share.PORT)) }
    private var wrong = 0

    init { thread(isDaemon = true, name = "share") { while (!socket.isClosed) try { socket.accept().use { it.soTimeout = 5000; serve(it) } } catch (_: Exception) {} } }

    private fun serve(s: Socket) {
        val input = s.getInputStream().bufferedReader(); val asked = input.readLine().orEmpty().take(200).split(' ').getOrNull(1)?.trim('/')
        while (!input.readLine().isNullOrEmpty()) { /* headers */ }
        val ok = asked == secret; if (!ok && ++wrong >= 5) close()
        val body = if (ok) setup().toByteArray() else ByteArray(0)
        s.getOutputStream().apply { write("HTTP/1.1 ${if (ok) "200 OK" else "403 No"}\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
        if (ok) given()
    }
    override fun close() = socket.close()
}

object Share {
    const val PORT = 47100
    /** Fetches the setup from the device showing [code]. */
    fun fetch(code: String, here: String? = lanAddress()): String {
        val c = code.filter { it.isDigit() }
        require(c.length == 8 && c.take(3).toInt() in 1..254) { "The code has 8 digits. Check it on the other device." }
        val net = here ?: throw IOException("This device isn't on Wi-Fi or a home network.")
        val con = URL("http://${net.substringBeforeLast('.')}.${c.take(3).toInt()}:$PORT/${c.drop(3)}").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        con.connectTimeout = 5000; con.readTimeout = 15000
        try {
            if (con.responseCode != 200) throw IllegalArgumentException("That code isn't right. Check it on the other device.")
            return con.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: IOException) { throw IOException("Couldn't reach the other device. Both must be on the same Wi-Fi, with the code still showing. If a VPN is on, pause it on both for a minute.") }
        finally { con.disconnect() }
    }
}
