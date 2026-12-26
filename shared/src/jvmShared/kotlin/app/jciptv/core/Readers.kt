package app.jciptv.core

import java.io.BufferedReader

/** A 64-bit fingerprint, used to spot changed entries and to give playlist links a stable id. */
fun fingerprint(s: String): Long {
    var h = -0x340d631b7bdddcdbL
    for (c in s) { h = h xor c.code.toLong(); h *= 0x100000001b3L }
    return h
}

object M3u {
    class Entry(val kind: String, val name: String, val group: String, val logo: String, val tvgId: String, val url: String, val ext: String, val show: String, val season: Int, val episode: Int)

    private val attr = Regex("([a-zA-Z0-9-]+)=\"([^\"]*)\"")
    private val ep = Regex("^(.*?)[\\s._-]*\\bS(\\d{1,3})\\s*[.\\s]?E(\\d{1,4})\\b", RegexOption.IGNORE_CASE)
    private val video = setOf("mp4", "mkv", "avi", "mov", "m4v", "wmv", "flv", "mpg", "webm")

    fun read(r: BufferedReader, guide: (String) -> Unit, entry: (Entry) -> Unit) {
        var info: String? = null
        var group = ""
        while (true) {
            val line = r.readLine()?.trim()?.removePrefix("\uFEFF") ?: break
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTM3U") -> attr.findAll(line).firstOrNull { it.groupValues[1].lowercase() in setOf("x-tvg-url", "url-tvg") }?.let { guide(it.groupValues[2]) }
                line.startsWith("#EXTINF") -> { info = line; group = "" }
                line.startsWith("#EXTGRP:") -> group = line.substring(8).trim()
                line.startsWith("#") -> {}
                else -> { info?.let { entry(parse(it, group, line)) }; info = null }
            }
        }
    }

    private fun parse(info: String, grp: String, line: String): Entry {
        val url = line.substringBefore('|') // "|User-Agent=..." endings are not part of the address
        val at = attr.findAll(info).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
        val name = info.substring(info.lastIndexOf('"') + 1).substringAfter(',', "").trim().ifEmpty { at["tvg-name"].orEmpty() }.ifEmpty { "Untitled" }
        val path = url.substringBefore('?')
        val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val e = ep.find(name)
        val file = ext in video
        val kind = when {
            "/series/" in path || (file && e != null) -> "series"
            "/movie/" in path || file -> "movie"
            else -> "live"
        }
        val show = e?.groupValues?.get(1)?.trim()?.ifEmpty { name } ?: name
        val number = e?.groupValues?.get(3)?.toInt() ?: Math.floorMod(fingerprint(url), 100000L).toInt()
        return Entry(kind, name, at["group-title"].orEmpty().ifEmpty { grp }.ifEmpty { "Uncategorised" }, at["tvg-logo"].orEmpty(), at["tvg-id"].orEmpty(), url, ext, show, e?.groupValues?.get(2)?.toInt() ?: 1, number)
    }
}

/** Reads a TV guide as it arrives, so a 200 MB file never sits in memory. */
object Xmltv {
    class Entry(val channel: String, val start: String, val stop: String, private val body: String) {
        fun title() = tag("title")
        fun desc() = tag("desc")
        private fun tag(n: String): String {
            val a = body.indexOf("<$n"); if (a < 0) return ""
            val s = body.indexOf('>', a) + 1
            val e = body.indexOf("</$n>", s)
            return if (s <= 0 || e < 0) "" else unescape(body.substring(s, e))
        }
    }

    fun read(r: BufferedReader, each: (Entry) -> Unit) {
        val buf = StringBuilder()
        val chunk = CharArray(32768)
        while (true) {
            val n = r.read(chunk); if (n < 0) break
            buf.append(chunk, 0, n)
            var at = 0
            while (true) {
                val s = buf.indexOf("<programme", at)
                if (s < 0) { at = maxOf(at, buf.length - 12); break }
                val e = buf.indexOf("</programme>", s)
                if (e < 0) { at = s; break }
                val h = buf.indexOf(">", s)
                val head = buf.substring(s, h)
                each(Entry(unescape(attr(head, "channel")), attr(head, "start"), attr(head, "stop"), buf.substring(minOf(h + 1, e), e)))
                at = e + 12
            }
            buf.delete(0, at)
        }
    }

    private fun attr(h: String, n: String): String {
        val i = h.indexOf(" $n="); if (i < 0) return ""
        val s = i + n.length + 3
        val e = h.indexOf(h[s - 1], s)
        return if (e < 0) "" else h.substring(s, e)
    }

    private val ent = Regex("&(#x?[0-9a-fA-F]+|\\w+);")
    private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")
    fun unescape(raw: String): String {
        val s = raw.replace("<![CDATA[", "").replace("]]>", "").trim()
        if ('&' !in s) return s
        return ent.replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let(::char)
                e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::char)
                else -> named[e]
            } ?: m.value
        }
    }
    private fun char(c: Int) = if (Character.isValidCodePoint(c)) String(Character.toChars(c)) else ""
}

/** java.util.Base64 needs Android 8. This also works on older Fire Sticks. */
fun decode64(s: String): ByteArray {
    val out = java.io.ByteArrayOutputStream(s.length)
    var acc = 0; var bits = 0
    for (c in s) {
        val v = when (c) {
            in 'A'..'Z' -> c - 'A'; in 'a'..'z' -> c - 'a' + 26; in '0'..'9' -> c - '0' + 52
            '+', '-' -> 62; '/', '_' -> 63; '=', '\n', '\r', ' ' -> continue
            else -> throw IllegalArgumentException("not base64")
        }
        acc = (acc shl 6) or v; bits += 6
        if (bits >= 8) { bits -= 8; out.write((acc shr bits) and 0xff); acc = acc and ((1 shl bits) - 1) }
    }
    return out.toByteArray()
}
