package app.jciptv.core

import com.google.gson.JsonParser
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

class Update(val version: String, val notes: String, val name: String, val size: Long, val sha256: String)

/**
 * Looks for a new version on the project's own page. What it finds must be signed with the private release key, whose public half is below,
 * so even someone who got into that page couldn't send out a fake.
 */
class Updates(private val net: Net, private val home: String = HOME, private val key: String = KEY) {
    /** [kind] is "android" or "windows". */
    fun latest(kind: String): Update {
        val lines = get("$home/latest/download/update.json") { it.string() }.lines()
        val signed = runCatching { Signature.getInstance("SHA256withRSA").run {
            initVerify(KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decode64(key)))); update(lines[0].toByteArray()); verify(decode64(lines[1].trim()))
        } }.getOrDefault(false)
        if (!signed) throw IOException("The update couldn't be verified, so it was ignored.")
        val j = JsonParser.parseString(lines[0]).asJsonObject; val f = j.obj(kind)
        val u = Update(j.text("version"), j.text("notes"), f.text("name"), f.text("size").toLongOrNull() ?: 0, f.text("sha256"))
        if (!Regex("[\\w.-]+").matches(u.name) || !Regex("[\\d.]+").matches(u.version)) throw IOException("The update couldn't be read.")
        return u
    }

    /** Downloads into [dir], unless it's already there, and checks every byte before handing it over. */
    fun download(u: Update, dir: File, progress: (Float) -> Unit): File {
        dir.mkdirs(); val to = File(dir, "${u.version}-${u.name}")
        dir.listFiles()?.forEach { if (it != to) it.delete() }
        if (to.exists() && to.length() == u.size && hash(to) == u.sha256) return to
        get("$home/download/v${u.version}/${u.name}") { body ->
            to.outputStream().use { out -> body.byteStream().use { from ->
                val b = ByteArray(1 shl 16); var n = 0L
                while (true) { val r = from.read(b); if (r < 0) break; out.write(b, 0, r); n += r; if (n > u.size) break; progress(n.toFloat() / u.size) }
            } }
        }
        if (to.length() != u.size || hash(to) != u.sha256) { to.delete(); throw IOException("The download didn't arrive in one piece. Try again.") }
        return to
    }

    private fun <T> get(url: String, use: (okhttp3.ResponseBody) -> T): T = try {
        net.client.newCall(Request.Builder().url(url).build()).execute().use { r -> if (!r.isSuccessful) throw IOException("The update page answered with error ${r.code}."); use(r.body) }
    } catch (e: java.net.UnknownHostException) { throw IOException("Couldn't reach the update page.") }
    private fun hash(f: File) = MessageDigest.getInstance("SHA-256").run { f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val r = i.read(b); if (r < 0) break; update(b, 0, r) } }; digest().joinToString("") { "%02x".format(it) } }

    companion object {
        const val HOME = "https://github.com/youtoolapp/jciptv/releases"
        private const val KEY = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAuNCcZCcQ+RO5MRTauxsZA6d9m6g0znofyrcOMG/utscj69uRLqD3WHvGEZm0xkmO5ZwVFsyQf5qIHuw0UGx8aJfA7CA09REKP/aeUde6poPmcSlszFNHAsFWA64vPm4g9xLiNwtVo1xPK3a4NlYab+axJkUyzuD7OqyaiG3Lze88kEhaFBpMIDiHpnhL2kr/Ru32iTIFAxC+vUM69/AZ/eTeGk5tZVmVOnhcf5NYEkNjGnzjR2UbreZe2c+5XahIiN20bILLQUvQOWvz1mJxYEXPFQsitxeZ0YyAFZVlceuVGJGMou/EJq5sQ/Y3p7g7sAsEKFV4Cux92DfXe765gwIEJZ1rqOvBvsMSkbT39zKO5vEWDdTOtNr5FuAtrWeq2elojEHuKNqkYUmtllTOnXm/N0v7xW9FcLqEe17u6f8dK332NsuiqYYf+1Boy7UUaeF4wbTPT5bEFhfbdMV3BExVQRX3c5XgKHgLosD/v3cQ4H/6xrPBytS9nWa7vHtPAgMBAAE="
        fun newer(a: String, than: String): Boolean {
            val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = than.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0); if (d != 0) return d > 0 }
            return false
        }
    }
}
