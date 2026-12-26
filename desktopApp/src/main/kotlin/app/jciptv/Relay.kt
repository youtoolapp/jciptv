package app.jciptv

import app.jciptv.core.BlockedByVpnGuard
import app.jciptv.core.Net
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * VLC makes its own connections, which would go around the VPN guard. So it is only ever given addresses on this computer,
 * and everything it asks for is fetched here through the app's own guarded connection.
 */
class Relay(private val client: OkHttpClient, private val log: Journal = Journal(), private val name: () -> String = { Net.UA }) {
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "relay").apply { isDaemon = true } }
    private val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    /** Why the provider's last answer was no use, if it was. */
    @Volatile var problem: String? = null; private set
    @Volatile private var session = 0
    @Volatile private var live = false
    /** An address the provider has just refused. VLC asks twice; the provider needn't hear it twice. */
    @Volatile private var no: Pair<String, Int>? = null
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 0).apply { executor = threads; createContext("/$secret/") { serve(it) }; start() }

    /** Starts afresh: drops whatever the last video still had open, as providers count every connection. */
    fun start(url: String, live: Boolean = false): String { stop(); problem = null; no = null; this.live = live; return local(url) }
    fun stop() { session++; calls.forEach { it.cancel() } }
    fun close() { stop(); server.stop(0); threads.shutdownNow() }

    private fun local(url: String): String {
        val ext = runCatching { URI(url).path.substringAfterLast('/').substringAfterLast('.', "") }.getOrDefault("").takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
        return "http://127.0.0.1:${server.address.port}/$secret/$session/" + Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray()) + (ext?.let { ".$it" } ?: "")
    }

    private fun serve(x: HttpExchange) {
        val parts = x.requestURI.path.removePrefix("/$secret/").split('/')
        var call: Call? = null; var sent = 0L; val began = System.currentTimeMillis()
        fun note(s: String) = log.add("  ${parts.last().substringAfterLast('.', "")}: $s, ${System.currentTimeMillis() - began} ms")
        // VLC always asks for a part of a file, which makes no sense for live TV and some providers refuse.
        val range = x.requestHeaders.getFirst("Range").takeUnless { live && it == "bytes=0-" }
        try {
            if (parts.size != 2 || parts[0] != session.toString()) { note("out of date, ignored"); x.sendResponseHeaders(410, -1); return }
            val url = String(Base64.getUrlDecoder().decode(parts[1].substringBefore('.')))
            no?.let { (u, code) -> if (u == url) { x.sendResponseHeaders(code, -1); return } }
            call = client.newCall(Request.Builder().url(url).header("User-Agent", name()).apply { range?.let { header("Range", it) } }.build())
            calls.add(call)
            if (parts[0] != session.toString()) call.cancel()
            call.execute().use { r ->
                note("answer ${r.code} ${r.header("Content-Type").orEmpty().take(40)}, length ${r.body.contentLength()}, ${generateSequence(r.priorResponse) { it.priorResponse }.count()} redirects, ${r.protocol}, range ${range ?: "none"}")
                if (!r.isSuccessful) {
                    problem = Net.refusal(r.code); if (r.code == 401 || r.code == 403) no = url to r.code
                    note("asked as ${name().substringBefore('/')}, provider's words: ${words(r.peekBody(4000).string(), url)}")
                    x.sendResponseHeaders(r.code, -1); return
                }
                val src = r.body.source()
                if (src.request(7) && src.buffer.snapshot(7).utf8() == "#EXTM3U") {
                    val out = playlist(src.readUtf8(), r.request.url.toString()).toByteArray()
                    x.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                    x.sendResponseHeaders(200, out.size.toLong()); x.responseBody.write(out); return
                }
                for (h in listOf("Content-Type", "Content-Range", "Accept-Ranges")) r.header(h)?.let { x.responseHeaders.add(h, it) }
                val size = r.body.contentLength()
                x.sendResponseHeaders(r.code, if (size > 0) size else if (size == 0L) -1 else 0)
                val buf = ByteArray(64 * 1024); val out = x.responseBody
                while (true) { val n = src.read(buf); if (n < 0) break; if (sent == 0L) note("first bytes ${buf.take(4).joinToString(" ") { "%02x".format(it) }}"); out.write(buf, 0, n); sent += n; if (size < 0) out.flush() }
                note("finished after $sent bytes"); if (sent == 0L) problem = "Your provider answered but sent no video."
            }
        } catch (e: BlockedByVpnGuard) {
            note("stopped by the VPN guard"); problem = "Paused because your VPN is off."; runCatching { x.sendResponseHeaders(503, -1) }
        } catch (e: IOException) {
            note("stopped after $sent bytes, ${e.javaClass.simpleName}${if (call?.isCanceled() == true) ", cancelled by the app" else ""}")
            // Once an answer has begun, a break is either VLC moving elsewhere or the stream dropping; the player notices that itself.
            if (x.responseCode < 0) { if (call?.isCanceled() == false) problem = "Couldn't reach your provider."; runCatching { x.sendResponseHeaders(502, -1) } }
        } catch (e: RuntimeException) { note("bad request, ${e.javaClass.simpleName}"); runCatching { x.sendResponseHeaders(400, -1) } }
        finally { call?.let { calls.remove(it) }; x.close() }
    }

    /** The text of an error page, without anything that could identify the account or provider. */
    private fun words(page: String, url: String): String {
        var t = page.replace(Regex("(?is)<(script|style).*?</\\1>|<[^>]*>"), " ").replace(Regex("\\S*(://|@|\\w\\.\\w)\\S*|\\S*\\d{3}\\S*"), "*")
        runCatching { URI(url) }.getOrNull()?.let { u -> (u.path.split('/') + u.host.orEmpty()).filter { it.length > 2 }.forEach { t = t.replace(it, "*", true) } }
        return t.replace(Regex("\\s+"), " ").trim().take(160).ifEmpty { "none" }
    }

    /** Points every address inside an HLS playlist back here too. */
    private fun playlist(text: String, base: String) = text.lineSequence().joinToString("\n") { l ->
        fun fix(u: String) = runCatching { URI(base).resolve(u.trim()).toString() }.getOrNull()?.takeIf { it.startsWith("http") }?.let { local(it) } ?: ""
        if (l.startsWith("#")) Regex("URI=\"([^\"]*)\"").replace(l) { "URI=\"${fix(it.groupValues[1])}\"" } else if (l.isBlank()) l else fix(l)
    }
}
