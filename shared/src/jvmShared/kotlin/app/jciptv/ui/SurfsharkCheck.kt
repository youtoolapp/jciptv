package app.jciptv.ui

import app.jciptv.core.text
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Asks Surfshark's public status page whether this connection is theirs, and where it comes out. Only used while a VPN is on. */
object SurfsharkCheck {
    private val client by lazy { OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build() }
    fun ask(): VpnState? = try {
        client.newCall(Request.Builder().url("https://surfshark.com/api/v1/server/user").build()).execute().use { r ->
            val j = JsonParser.parseString(r.body.string()).asJsonObject
            VpnState(true, j.text("secured") == "true", listOf(j.text("city"), j.text("country")).filter { it.isNotEmpty() }.joinToString(", "))
        }
    } catch (e: Exception) { null } finally { client.connectionPool.evictAll() }
}
