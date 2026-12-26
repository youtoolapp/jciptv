package app.jciptv.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.BitSet
import java.util.zip.GZIPInputStream

class SyncProgress(val step: String, val fraction: Float?)
class SyncReport(val newCategories: Int, val added: Map<String, Int>, val problems: List<String>)

/**
 * Refreshes one playlist. Entries are read one at a time and compared with what is stored. Only differences are written,
 * in small batches with pauses between, so memory stays flat however big the list is and the app stays usable throughout.
 */
class Sync(
    dbPath: String, private val a: Account, private val net: Net, private val hideNew: Boolean, private val pauseMs: () -> Long,
    private val progress: (SyncProgress) -> Unit, private val kindDone: (String) -> Unit, private val fixPassword: (String) -> Unit = {}, private val rules: Int = Parse.RULES,
) : AutoCloseable {
    private val db = Db(dbPath)
    private val xt = Xtream(a, net)
    private var newCategories = 0
    private val added = linkedMapOf<String, Int>()
    private val problems = mutableListOf<String>()

    private class Raw(val id: String, val name: String?, val cat: String, val art: String, val rating: Double, val year: Int, val added: Long, val ext: String, val epg: String, val archive: Int, val url: String?)

    fun run(): SyncReport {
        progress(SyncProgress("Checking your account", null))
        if (a.isXtream) xtream() else m3u()
        db.run("UPDATE accounts SET last_sync=? WHERE id=?", nowSec(), a.id)
        attempt("TV guide") { guide() }
        db.run("PRAGMA wal_checkpoint(PASSIVE)")
        return SyncReport(newCategories, added, problems)
    }

    /** Notes a failed part and carries on, but still stops for the VPN guard or when cancelled. */
    private fun attempt(label: String, block: () -> Unit): Exception? = try { block(); null }
        catch (e: BlockedByVpnGuard) { throw e } catch (e: InterruptedException) { throw e }
        catch (e: Exception) { problems += "$label: ${e.message}"; e }

    private fun breathe() { if (Thread.interrupted()) throw InterruptedException(); Thread.sleep(pauseMs()) }

    // ---- Xtream Codes ----

    private class Part(val kind: String, val label: String, val cats: String, val items: String, val id: String)
    private val parts = listOf(
        Part("live", "channels", "get_live_categories", "get_live_streams", "stream_id"),
        Part("movie", "movies", "get_vod_categories", "get_vod_streams", "stream_id"),
        Part("series", "series", "get_series_categories", "get_series", "series_id"),
    )

    private fun xtream() {
        db.run("UPDATE accounts SET info=? WHERE id=?", xt.signIn().toString(), a.id)
        if (xt.password != a.password) fixPassword(xt.password)
        val failures = parts.mapNotNull { p ->
            attempt(p.label.replaceFirstChar { it.uppercase() }) {
                progress(SyncProgress("Updating ${p.label}", null))
                val w = Writer(p.kind, p.label)
                each(p.cats) { w.category(it.text("category_id"), it.text("category_name")) }
                w.saveCategories()
                each(p.items) { w.item(raw(it, p)) }
                w.finish()
                kindDone(p.kind)
            }
        }
        if (failures.size == parts.size) throw failures.last()
    }

    private fun raw(o: JsonObject, p: Part): Raw {
        val date = o.text("releaseDate").ifEmpty { o.text("release_date") }
        val cat = o.text("category_id").ifEmpty { o.get("category_ids")?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull().textOr() }
        val archive = if (o.text("tv_archive") == "1") o.text("tv_archive_duration").toIntOrNull()?.coerceAtLeast(1) ?: 1 else 0
        return Raw(o.text(p.id), o.text("name").ifEmpty { o.text("title") }, cat, o.text("stream_icon").ifEmpty { o.text("cover") }, o.text("rating").toDoubleOrNull() ?: 0.0,
            o.text("year").toIntOrNull() ?: date.take(4).toIntOrNull() ?: 0, o.text(if (p.kind == "series") "last_modified" else "added").toLongOrNull() ?: 0,
            o.text("container_extension"), o.text("epg_channel_id").lowercase(), archive, null)
    }

    private fun each(action: String, item: (JsonObject) -> Unit) = net.open(xt.api(action), slow = true).use { res ->
        @Suppress("DEPRECATION") val r = JsonReader(res.body.charStream()).apply { isLenient = true }
        fun one() { if (r.peek() == JsonToken.BEGIN_OBJECT) item(JsonParser.parseReader(r).asJsonObject) else r.skipValue() }
        try {
            // Usually a list, but some panels send numbered objects.
            when (r.peek()) {
                JsonToken.BEGIN_ARRAY -> { r.beginArray(); while (r.hasNext()) one(); r.endArray() }
                JsonToken.BEGIN_OBJECT -> { r.beginObject(); while (r.hasNext()) { if (r.nextName() == "user_info") throw IllegalStateException(); one() } }
                else -> throw IllegalStateException()
            }
        } catch (e: BlockedByVpnGuard) { throw e }
        catch (e: IOException) { throw IOException("the list was cut short, so the old one was kept", e) }
        catch (e: IllegalStateException) { throw IOException("your provider sent an unexpected reply, so the old list was kept", e) }
        catch (e: com.google.gson.JsonParseException) { throw IOException("the list was damaged, so the old one was kept", e) }
    }

    // ---- M3U playlists ----

    private fun m3u() {
        progress(SyncProgress("Updating your playlist", null))
        val writers = linkedMapOf("live" to Writer("live", "channels"), "movie" to Writer("movie", "movies"), "series" to Writer("series", "series"))
        val gen = System.currentTimeMillis()
        val eps = ArrayList<Array<Any?>>()
        val shows = HashSet<String>()
        var guideUrl = ""
        fun saveEpisodes() { db.tx { for (e in eps) db.run("INSERT OR REPLACE INTO episodes(acc,series,season,ep,id,title,url,gen) VALUES(?,?,?,?,?,?,?,?)", *e) }; eps.clear() }
        net.open(a.password, slow = true).use { res ->
            M3u.read(res.body.charStream().buffered(), { guideUrl = it }) { e ->
                val w = writers.getValue(e.kind)
                w.category(e.group, e.group)
                val id = fingerprint(e.url).toString(36)
                if (e.kind == "series") {
                    val show = fingerprint(e.group + "|" + e.show).toString(36)
                    if (shows.add(show)) w.item(Raw(show, e.show, e.group, e.logo, 0.0, 0, 0, "", "", 0, null))
                    eps.add(arrayOf(a.id, show, e.season, e.episode, id, e.name, e.url, gen))
                    if (eps.size >= 250) saveEpisodes()
                } else w.item(Raw(id, e.name, e.group, e.logo, 0.0, 0, 0, e.ext, e.tvgId.lowercase(), 0, e.url))
            }
        }
        if (writers.values.all { it.empty }) throw IOException("That link doesn't lead to a playlist.")
        saveEpisodes()
        db.run("DELETE FROM episodes WHERE acc=? AND gen<?", a.id, gen)
        for ((kind, w) in writers) { w.saveCategories(); w.finish(); kindDone(kind) }
        db.run("UPDATE accounts SET info=? WHERE id=?", JsonObject().apply { addProperty("guide", guideUrl) }.toString(), a.id)
    }

    /** Stores one kind of content, writing only what changed. */
    private inner class Writer(private val kind: String, private val label: String) {
        private val oldCats = db.query("SELECT id,name FROM categories WHERE acc=? AND kind=?", a.id, kind) { it.str(0) to it.str(1) }.toMap()
        private val oldCount = db.first("SELECT count(*) FROM items WHERE acc=? AND kind=?", a.id, kind) { it.int(0) } ?: 0
        private val cats = LinkedHashMap<String, String>()
        private val seen = BitSet()
        private val batch = ArrayList<Pair<Raw, Int>>(250)
        private var pos = 0
        private var fresh = 0
        val empty get() = pos == 0

        fun category(id: String, name: String) { if (id !in cats) cats[id] = name }

        fun item(r: Raw) {
            if (r.id.isEmpty()) return
            batch.add(r to pos++)
            if (batch.size < 250) return
            flush()
            progress(SyncProgress("Updating $label", if (oldCount > 0) (pos.toFloat() / oldCount).coerceAtMost(1f) else null))
            breathe()
        }

        private fun flush() { db.tx { for ((r, at) in batch) save(r, at) }; batch.clear() }

        private fun save(r: Raw, at: Int) {
            val old = db.first("SELECT rid,hash,pos FROM items WHERE acc=? AND kind=? AND id=?", a.id, kind, r.id) { Triple(it.int(0), it.long(1), it.int(2)) }
            if (old != null) { if (seen.get(old.first)) return; seen.set(old.first) }
            val h = fingerprint("$rules|${r.name}|${r.cat}|${r.art}|${r.rating}|${r.year}|${r.added}|${r.ext}|${r.epg}|${r.archive}|${r.url}")
            if (old != null && old.second == h) { if (old.third != at) db.run("UPDATE items SET pos=? WHERE rid=?", at, old.first); return }
            val n = Parse.name(r.name, kind == "live")
            val v = arrayOf<Any?>(n.name, n.title, n.region, n.quality, n.rank, n.base, n.header, r.cat, r.art, r.rating, n.year ?: r.year.takeIf { it > 1900 }, r.added, r.ext, r.epg, r.archive, at, h, r.url)
            if (old != null) { db.run("UPDATE items SET name=?,title=?,region=?,quality=?,rank=?,base=?,header=?,cat=?,art=?,rating=?,year=?,added=?,ext=?,epg=?,archive=?,pos=?,hash=?,url=? WHERE rid=?", *v, old.first); return }
            db.run("INSERT INTO items(name,title,region,quality,rank,base,header,cat,art,rating,year,added,ext,epg,archive,pos,hash,url,acc,kind,id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", *v, a.id, kind, r.id)
            seen.set(db.first("SELECT rid FROM items WHERE acc=? AND kind=? AND id=?", a.id, kind, r.id) { it.int(0) }!!)
            fresh++
        }

        fun saveCategories() {
            if (cats.isEmpty() && oldCats.isNotEmpty()) return
            val goneNames = oldCats.filterKeys { it !in cats }.values.toSet()
            db.tx {
                cats.entries.forEachIndexed { i, (id, raw) ->
                    val c = Parse.category(raw)
                    val isNew = oldCats.isNotEmpty() && id !in oldCats && c.name !in goneNames
                    db.run("INSERT INTO categories(acc,kind,id,name,title,region,adult,pos,is_new) VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET " +
                        "name=excluded.name,title=excluded.title,region=coalesce(excluded.region,region),adult=excluded.adult,pos=excluded.pos", a.id, kind, id, c.name, c.title, c.region, c.adult, i, isNew)
                    if (isNew) {
                        newCategories++
                        if (hideNew) db.run("INSERT OR IGNORE INTO cat_prefs(acc,kind,id,hidden,orig) VALUES(?,?,?,1,?)", a.id, kind, id, c.name)
                    }
                }
                for (id in oldCats.keys) if (id !in cats) db.run("DELETE FROM categories WHERE acc=? AND kind=? AND id=?", a.id, kind, id)
                followRenumbered("cat_prefs", "categories")
            }
        }

        fun finish() {
            flush()
            if (pos == 0 && oldCount > 0) throw IOException("the list came back empty, so the old one was kept")
            val gone = db.query("SELECT rid FROM items WHERE acc=? AND kind=?", a.id, kind) { it.int(0) }.filter { !seen.get(it) }
            for (part in gone.chunked(250)) { db.tx { for (rid in part) db.run("DELETE FROM items WHERE rid=?", rid) }; breathe() }
            if (gone.isNotEmpty()) db.tx { followRenumbered("item_prefs", "items") }
            countAndPlace()
            added[kind] = if (oldCount > 0) fresh else 0
        }

        /** Counts each category, and gives those that don't name a country the one most of their contents share. */
        private fun countAndPlace() {
            class Votes(var n: Int = 0, var top: String? = null, var most: Int = 0)
            val votes = HashMap<String, Votes>()
            db.query("SELECT cat,region,count(*) FROM items WHERE acc=? AND kind=? AND header=0 GROUP BY cat,region", a.id, kind) { Triple(it.str(0), it.strOrNull(1), it.int(2)) }
                .forEach { (cat, region, n) -> votes.getOrPut(cat) { Votes() }.let { v -> v.n += n; if (region != null && n > v.most) { v.most = n; v.top = region } } }
            db.tx {
                db.run("UPDATE categories SET n=0 WHERE acc=? AND kind=?", a.id, kind)
                for ((cat, v) in votes) {
                    if (cat !in cats) db.run("INSERT OR IGNORE INTO categories(acc,kind,id,name,title,adult,pos) VALUES(?,?,?,'Uncategorised','Uncategorised',0,99999)", a.id, kind, cat)
                    db.run("UPDATE categories SET n=?, region=coalesce(region,?) WHERE acc=? AND kind=? AND id=?", v.n, v.top.takeIf { v.most > v.n * .6 }, a.id, kind, cat)
                }
            }
        }

        /** When a provider renumbers something you tidied or starred, follow it to its new number by name. */
        private fun followRenumbered(prefs: String, table: String) {
            val lost = db.query("SELECT p.id,p.orig FROM $prefs p LEFT JOIN $table t ON t.acc=p.acc AND t.kind=p.kind AND t.id=p.id WHERE p.acc=? AND p.kind=? AND t.id IS NULL AND p.orig IS NOT NULL", a.id, kind) { it.str(1) to it.str(0) }.toMap()
            if (lost.isEmpty()) return
            val found = HashMap<String, String>()
            db.query("SELECT id,name FROM $table WHERE acc=? AND kind=?", a.id, kind) { val n = it.str(1); if (n in lost && n !in found) found[n] = it.str(0) }
            for ((name, to) in found) db.run("UPDATE OR IGNORE $prefs SET id=? WHERE acc=? AND kind=? AND id=?", to, a.id, kind, lost[name])
        }
    }

    // ---- TV guide ----

    /** Keeps programmes only for channels you still show, which is what stops a huge guide filling up a Fire Stick. */
    private fun guide() {
        val url = if (a.isXtream) xt.guide() else {
            val info = db.first("SELECT info FROM accounts WHERE id=?", a.id) { it.str(0) } ?: "{}"
            JsonParser.parseString(info).asJsonObject.text("guide").split(',').first().trim().ifEmpty { return }
        }
        progress(SyncProgress("Updating the TV guide", null))
        val want = db.query("SELECT DISTINCT i.epg FROM items i LEFT JOIN cat_prefs c ON c.acc=i.acc AND c.kind=i.kind AND c.id=i.cat LEFT JOIN item_prefs p ON p.acc=i.acc AND p.kind=i.kind AND p.id=i.id " +
            "WHERE i.acc=? AND i.kind='live' AND i.epg<>'' AND (coalesce(p.hidden,c.hidden,0)=0 OR p.fav>0)", a.id) { it.str(0) }.toHashSet()
        if (want.isEmpty()) return
        val gen = System.currentTimeMillis()
        val from = nowSec() - 3 * 86400; val to = nowSec() + 7 * 86400
        val batch = ArrayList<Array<Any?>>()
        var total = 0
        fun flush() {
            db.tx { for (r in batch) db.run("INSERT OR REPLACE INTO programmes(acc,epg,start,stop,title,descr,gen) VALUES(?,?,?,?,?,?,?)", *r) }
            total += batch.size; batch.clear(); breathe()
        }
        net.open(url, slow = true).use { res ->
            Xmltv.read(unzip(res.body.byteStream()).bufferedReader()) { p ->
                val epg = p.channel.lowercase()
                if (epg !in want) return@read
                val start = Parse.xmltvDate(p.start); val stop = Parse.xmltvDate(p.stop)
                if (start == 0L || stop < from || start > to) return@read
                batch.add(arrayOf(a.id, epg, start, stop, p.title(), p.desc().take(600), gen))
                if (batch.size >= 250) flush()
            }
        }
        flush()
        if (total > 0) db.tx {
            db.run("DELETE FROM programmes WHERE acc=? AND gen<? AND start>?", a.id, gen, nowSec())
            db.run("DELETE FROM programmes WHERE acc=? AND stop<?", a.id, from)
            db.run("UPDATE accounts SET last_epg=? WHERE id=?", nowSec(), a.id)
        }
    }

    /** Some providers send a gzip file without saying so. */
    private fun unzip(i: InputStream): InputStream {
        val b = BufferedInputStream(i, 65536)
        b.mark(4); val zipped = b.read() == 0x1f && b.read() == 0x8b; b.reset()
        return if (zipped) GZIPInputStream(b, 65536) else b
    }

    override fun close() = db.close()
}
