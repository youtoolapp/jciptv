package app.jciptv.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class BlockedByVpnGuard : IOException("Paused because your VPN is off")

/** Every connection to the provider, for lists, pictures and video, goes through here, so the VPN guard covers all of it. */
class Net(/** What video requests call the app: many providers only accept players they know. */ val videoName: () -> String = { UA }, private val allowed: () -> Boolean) {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).followSslRedirects(true)
        .addInterceptor { c -> if (!allowed()) throw BlockedByVpnGuard(); c.proceed(if (c.request().header("User-Agent") != null) c.request() else c.request().newBuilder().header("User-Agent", UA).build()) }
        // Checked again on each hop, after any redirect.
        .addNetworkInterceptor { c -> if (!allowed()) throw BlockedByVpnGuard(); c.proceed(c.request()) }
        .build()

    /** Cuts every open connection straight away, used when the VPN drops. */
    fun cutAll() { client.dispatcher.cancelAll(); client.connectionPool.evictAll() }

    fun open(url: String, slow: Boolean = false): Response {
        val c = if (slow) client.newBuilder().readTimeout(4, TimeUnit.MINUTES).build() else client
        var last: IOException = IOException("Could not reach your provider")
        for (attempt in 0..2) {
            try {
                val r = c.newCall(Request.Builder().url(url).build()).execute()
                if (r.isSuccessful) return r
                val code = r.code; r.close()
                last = IOException(if (code == 401 || code == 403) "Your provider refused the login" else "Your provider answered with error $code")
                if (code in 400..499) break
            } catch (e: BlockedByVpnGuard) { throw e } catch (e: IOException) { last = IOException("Could not reach your provider", e) }
            Thread.sleep(1200L * (attempt + 1))
        }
        throw last
    }
    companion object {
        const val UA = "JCIPTV/1.0 (IPTV player)"
        /** True for the message of a 401 or 403: asking again at once won't help, and can get you blocked. */
        fun refused(message: String?) = message?.startsWith("Your provider refused to play") == true
        /** Why a video was turned down, in words. */
        fun refusal(code: Int) = when (code) {
            401, 403 -> "Your provider refused to play this (error $code). If nobody else is watching on your account, try another VPN location, or another player name in Settings."
            404 -> "Your provider no longer has this."
            else -> "Your provider answered with error $code."
        }
    }
}

/** type is "xtream" or "m3u". For m3u the private link itself is kept in [password]. */
class Account(val id: Long, val type: String, val name: String, val server: String, val username: String, val password: String, val info: JsonObject, val lastSync: Long, val tidied: Boolean) {
    val isXtream get() = type == "xtream"
    private fun user(k: String) = info.obj("user").text(k)
    val expires: Long get() = user("exp_date").toLongOrNull() ?: 0
    val maxConnections: Int get() = user("max_connections").toIntOrNull() ?: 0
    val status: String get() = user("status")
    val timezone: String get() = info.obj("server").text("timezone")
}

class Xtream(private val a: Account, private val net: Net) {
    private fun base(file: String) = "${a.server}/$file".toHttpUrl().newBuilder().addQueryParameter("username", a.username).addQueryParameter("password", a.password)
    fun api(action: String? = null, vararg q: Pair<String, String>): String =
        base("player_api.php").apply { action?.let { addQueryParameter("action", it) }; q.forEach { addQueryParameter(it.first, it.second) } }.build().toString()
    fun guide() = base("xmltv.php").build().toString()

    private fun media(vararg parts: String) = a.server.toHttpUrl().newBuilder().apply { parts.forEach { addPathSegment(it) } }.build().toString()
    fun live(id: String, hls: Boolean) = media("live", a.username, a.password, id + if (hls) ".m3u8" else ".ts")
    /** The address without "live" in it, which some older providers still need. */
    fun plain(id: String) = media(a.username, a.password, id)
    fun movie(id: String, ext: String) = media("movie", a.username, a.password, "$id.${ext.ifEmpty { "mp4" }}")
    fun episode(id: String, ext: String) = media("series", a.username, a.password, "$id.${ext.ifEmpty { "mp4" }}")

    /** Catch-up addresses use the provider's own clock. */
    fun catchUp(id: String, start: Long, minutes: Int): String {
        val tz = TimeZone.getTimeZone(a.timezone.ifEmpty { "UTC" })
        val c = Calendar.getInstance(tz).apply { timeInMillis = start * 1000 }
        fun p(v: Int) = v.toString().padStart(2, '0')
        val at = "${c[Calendar.YEAR]}-${p(c[Calendar.MONTH] + 1)}-${p(c[Calendar.DAY_OF_MONTH])}:${p(c[Calendar.HOUR_OF_DAY])}-${p(c[Calendar.MINUTE])}"
        return media("timeshift", a.username, a.password, "$minutes", at, "$id.ts")
    }

    /** The password exactly as the provider has it. Lists often forgive a wrong capital or stray space where video doesn't. */
    var password = a.password; private set

    fun signIn(): JsonObject {
        val body = net.open(api()).use { it.body.string() }
        val j = try { JsonParser.parseString(body).asJsonObject } catch (e: Exception) { throw IOException("That server answered, but not like an Xtream provider. Check the address.") }
        val user = j.obj("user_info")
        if (user.size() == 0 || user.text("auth") == "0") throw IOException("Your provider didn't accept that username and password.")
        val theirs = user.text("password"); user.remove("password")
        // Only whether they agree is kept, never the password itself.
        user.addProperty("password_check", when { theirs.isBlank() -> "not given"; theirs == a.password -> "same"; theirs.trim().equals(a.password.trim(), true) -> "corrected"; else -> "different" })
        user.addProperty("password_plain", a.password.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' })
        if (theirs.isNotBlank() && theirs.trim().equals(a.password.trim(), true)) password = theirs
        return JsonObject().apply { add("user", user); add("server", j.obj("server_info")) }
    }
    fun json(action: String, vararg q: Pair<String, String>): JsonObject =
        net.open(api(action, *q)).use { r -> try { JsonParser.parseReader(r.body.charStream()).takeIf { it.isJsonObject }?.asJsonObject } catch (e: RuntimeException) { null } ?: JsonObject() }
}

// Providers are loose with types: a number may be text, an object may be an empty list.
fun JsonObject.obj(k: String): JsonObject = get(k)?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
fun JsonElement?.textOr(d: String = ""): String = if (this != null && isJsonPrimitive) asString else d
fun JsonObject.text(k: String): String = get(k).textOr()
