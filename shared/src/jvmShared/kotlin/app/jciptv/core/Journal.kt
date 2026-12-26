package app.jciptv

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A short record of why videos did or didn't play. It never holds addresses, names or logins, so it is safe to share. */
class Journal(private val file: File? = null) {
    @Synchronized fun add(text: String) {
        runCatching { file?.run { if (length() > 200_000) delete(); appendText("${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())}  $text\n") } }
    }
    /** The plain-words lines (marked with a dot), newest first: when it happened, and what. */
    @Synchronized fun story(n: Int): List<Pair<String, String>> = runCatching { file!!.readLines().filter { "  • " in it }.takeLast(n).reversed().map { it.substring(5, 19) to it.substringAfter("  • ") } }.getOrDefault(emptyList())
}
