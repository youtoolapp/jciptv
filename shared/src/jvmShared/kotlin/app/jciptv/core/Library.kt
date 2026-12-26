package app.jciptv.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/** Scrambles passwords with whatever the device offers (Android Keystore, or Windows' own data protection). */
interface Vault { fun lock(plain: String): String; fun unlock(secret: String): String }

data class Variant(val id: String, val name: String, val quality: String?, val rank: Int, val url: String?)
data class Channel(val id: String, val title: String, val region: String?, val cat: String, val art: String, val epg: String, val archive: Int, val fav: Boolean, val hidden: Boolean, val variants: List<Variant>) {
    val quality get() = variants.first().quality
}
data class Title(val kind: String, val id: String, val title: String, val year: Int, val rating: Double, val art: String, val ext: String, val quality: String?, val fav: Boolean, val hidden: Boolean, val url: String?)
data class Category(val kind: String, val id: String, val title: String, val name: String, val region: String?, val count: Int, val hidden: Boolean, val isNew: Boolean, val adult: Boolean, val watched: Boolean)
data class Programme(val start: Long, val stop: Long, val title: String, val descr: String) {
    fun progress(now: Long) = ((now - start).toFloat() / (stop - start).coerceAtLeast(1)).coerceIn(0f, 1f)
}
data class Watched(val kind: String, val id: String, val parent: String, val title: String, val sub: String, val art: String, val ext: String, val pos: Long, val dur: Long, val done: Boolean = false)
data class Episode(val id: String, val season: Int, val number: Int, val title: String, val descr: String, val art: String, val ext: String, val url: String?, val mins: Int)

enum class Sort(val label: String, internal val sql: String) {
    Newest("Newest", "i.added DESC, i.rid DESC"), Rating("Top rated", "i.rating DESC, i.rid"), Year("Release year", "i.year DESC, i.rid DESC"),
    Name("A to Z", "i.title COLLATE NOCASE, i.rid"), Provider("Provider order", "i.pos")
}

class Library(val path: String, private val vault: Vault) {
    private val w = Db(path).also { w -> w.tx { SCHEMA.forEach { w.run(it) } } }
    private val r = Db(path)

    /** Goes up whenever lists change, so open screens reload. */
    val rev = MutableStateFlow(0)
    fun touch() = rev.update { it + 1 }

    // ---- Settings ----

    private val settings = ConcurrentHashMap(r.query("SELECT k,v FROM settings") { it.str(0) to it.str(1) }.toMap())
    fun get(k: String, d: String = "") = settings[k] ?: d
    fun flag(k: String, d: Boolean = false) = settings[k]?.let { it == "1" } ?: d
    fun set(k: String, v: String) { settings[k] = v; w.run("INSERT OR REPLACE INTO settings VALUES(?,?)", k, v); touch() }
    fun set(k: String, v: Boolean) = set(k, if (v) "1" else "0")

    // ---- Accounts ----

    fun accounts(): List<Account> = r.query("SELECT id,type,name,server,username,secret,info,last_sync,tidied FROM accounts ORDER BY id") {
        Account(it.long(0), it.str(1), it.str(2), it.str(3), it.str(4), vault.unlock(it.str(5)), JsonParser.parseString(it.str(6).ifEmpty { "{}" }).asJsonObject, it.long(7), it.bool(8))
    }
    fun addAccount(type: String, name: String, server: String, username: String, password: String, info: JsonObject): Long {
        val old = w.first("SELECT id FROM accounts WHERE type=? AND server=? AND username=?", type, server, username) { it.long(0) }
        if (old != null) w.run("UPDATE accounts SET name=?,secret=?,info=? WHERE id=?", name, vault.lock(password), info.toString(), old)
        else w.run("INSERT INTO accounts(type,name,server,username,secret,info) VALUES(?,?,?,?,?,?)", type, name, server, username, vault.lock(password), info.toString())
        val id = old ?: w.first("SELECT max(id) FROM accounts") { it.long(0) }!!
        set("account", id.toString())
        return id
    }
    fun setPassword(acc: Long, password: String) = w.run("UPDATE accounts SET secret=? WHERE id=?", vault.lock(password), acc)
    fun removeAccount(id: Long) {
        w.tx {
            for (t in listOf("items", "categories", "episodes", "programmes", "cat_prefs", "item_prefs", "history", "info_cache")) w.run("DELETE FROM $t WHERE acc=?", id)
            w.run("DELETE FROM accounts WHERE id=?", id)
        }
        set("keep$id", ""); undo.clear(); canUndo.value = false; touch()
    }
    fun setTidied(acc: Long) { w.run("UPDATE accounts SET tidied=1 WHERE id=?", acc); touch() }

    // ---- Browsing ----

    private val joins = " LEFT JOIN cat_prefs c ON c.acc=i.acc AND c.kind=i.kind AND c.id=i.cat LEFT JOIN item_prefs p ON p.acc=i.acc AND p.kind=i.kind AND p.id=i.id "
    private val favJoins = " FROM item_prefs p JOIN items i ON i.acc=p.acc AND i.kind=p.kind AND i.id=p.id LEFT JOIN cat_prefs c ON c.acc=i.acc AND c.kind=i.kind AND c.id=i.cat "

    /** The countries and languages you keep, or null when you keep everything or haven't said. */
    fun kept(acc: Long): Set<String>? = get("keep$acc").takeIf { '|' in it }?.substringBefore('|')?.split(',')?.filter { c -> c.isNotEmpty() && c.all { it in 'A'..'Z' } }?.toSet()?.ifEmpty { null }
    fun asked(acc: Long) = get("keep$acc").isNotEmpty()
    /** Your own choice for an item or its category wins. Otherwise it hides if it's labelled with a language you don't keep. */
    private fun hid(acc: Long) = "coalesce(p.hidden,c.hidden,${kept(acc)?.let { k -> "i.region IS NOT NULL AND i.region NOT IN (${k.joinToString(",") { "'$it'" }})" } ?: "0"})"
    private fun shown(acc: Long) = " AND ${hid(acc)}=0 AND i.header=0 "

    /** [all] includes hidden categories. Otherwise a hidden one still appears if you kept something from it. */
    fun categories(acc: Long, kind: String, all: Boolean = false): List<Category> {
        val seen = r.query("SELECT DISTINCT cat FROM history WHERE acc=? AND kind=?", acc, if (kind == "series") "episode" else kind) { it.str(0) }.toSet()
        val kept = r.query("SELECT DISTINCT i.cat FROM item_prefs p JOIN items i ON i.acc=p.acc AND i.kind=p.kind AND i.id=p.id WHERE p.acc=? AND p.kind=? AND p.hidden=0", acc, kind) { it.str(0) }.toSet()
        return r.query("SELECT t.id,coalesce(c.alias,t.title),t.name,t.region,t.n,coalesce(c.hidden,0),t.is_new,t.adult FROM categories t LEFT JOIN cat_prefs c ON c.acc=t.acc AND c.kind=t.kind AND c.id=t.id " +
            "WHERE t.acc=? AND t.kind=? AND t.n>0 ORDER BY coalesce(c.sort,t.pos+100000)", acc, kind) {
            Category(kind, it.str(0), it.str(1), it.str(2), it.strOrNull(3), it.int(4), it.bool(5), it.bool(6), it.bool(7), it.str(0) in seen)
        }.filter { all || !it.hidden || it.id in kept }
    }

    private class ChRow(val c: Channel, val base: String)
    private fun chCols(acc: Long) = "i.id,coalesce(p.alias,i.title),i.region,i.cat,i.art,i.epg,i.archive,coalesce(p.fav,0),${hid(acc)},i.name,i.quality,i.rank,i.base,i.url"
    private fun ch(q: Row) = ChRow(Channel(q.str(0), q.str(1), q.strOrNull(2), q.str(3), q.str(4), q.str(5), q.int(6), q.bool(7), q.bool(8), listOf(Variant(q.str(0), q.str(9), q.strOrNull(10), q.int(11), q.strOrNull(13)))), q.str(12))

    /** The same station in several qualities becomes one entry that can switch between them. */
    private fun merge(rows: List<ChRow>): List<Channel> {
        if (!flag("merge", true)) return rows.map { it.c }
        val max = get("quality").toIntOrNull() ?: 99
        return rows.groupBy { if (it.base.length > 3) it.base else it.c.id }.values.map { g ->
            if (g.size == 1) return@map g[0].c
            val v = g.map { it.c.variants[0] }.sortedByDescending { if (it.rank <= max) it.rank + 100 else -it.rank }
            val main = g.first { it.c.id == v[0].id }.c
            main.copy(title = g[0].c.title, art = main.art.ifEmpty { g.firstOrNull { it.c.art.isNotEmpty() }?.c?.art.orEmpty() }, epg = main.epg.ifEmpty { g.firstOrNull { it.c.epg.isNotEmpty() }?.c?.epg.orEmpty() },
                archive = g.maxOf { it.c.archive }, fav = g.any { it.c.fav }, variants = v)
        }
    }

    fun channels(acc: Long, cat: String? = null): List<Channel> = merge(
        if (cat != null) r.query("SELECT ${chCols(acc)} FROM items i $joins WHERE i.acc=? AND i.kind='live' AND i.cat=? ${shown(acc)} ORDER BY coalesce(p.sort,i.pos+1000000)", acc, cat, map = ::ch)
        else r.query("SELECT ${chCols(acc)} FROM items i $joins LEFT JOIN categories t ON t.acc=i.acc AND t.kind=i.kind AND t.id=i.cat WHERE i.acc=? AND i.kind='live' ${shown(acc)} ORDER BY coalesce(c.sort,t.pos+100000), coalesce(p.sort,i.pos+1000000)", acc, map = ::ch)
    )
    fun favouriteChannels(acc: Long) = merge(r.query("SELECT ${chCols(acc)} $favJoins WHERE p.acc=? AND p.kind='live' AND p.fav>0 ORDER BY p.fav", acc, map = ::ch))
    fun recentChannels(acc: Long) = merge(r.query("SELECT ${chCols(acc)} FROM history h JOIN items i ON i.acc=h.acc AND i.kind='live' AND i.id=h.id $joins WHERE h.acc=? AND h.kind='live' ORDER BY h.at DESC LIMIT 30", acc, map = ::ch))
    /** For Tidy: every channel in a category, hidden ones included, nothing merged. */
    fun tidyChannels(acc: Long, cat: String): List<Channel> = r.query("SELECT ${chCols(acc)} FROM items i $joins WHERE i.acc=? AND i.kind='live' AND i.cat=? AND i.header=0 ORDER BY coalesce(p.sort,i.pos+1000000)", acc, cat) { ch(it).c }

    private fun tCols(acc: Long) = "i.kind,i.id,coalesce(p.alias,i.title),i.year,i.rating,i.art,i.ext,i.quality,coalesce(p.fav,0),${hid(acc)},i.url"
    private fun ti(q: Row) = Title(q.str(0), q.str(1), q.str(2), q.int(3), q.dbl(4), q.str(5), q.str(6), q.strOrNull(7), q.bool(8), q.bool(9), q.strOrNull(10))
    fun titles(acc: Long, kind: String, cat: String?, sort: Sort, offset: Int, limit: Int, hiddenToo: Boolean = false): List<Title> {
        val where = "SELECT ${tCols(acc)} FROM items i $joins WHERE i.acc=? AND i.kind=? ${if (hiddenToo) "" else shown(acc)}"; val end = "ORDER BY ${sort.sql} LIMIT ? OFFSET ?"
        return if (cat == null) r.query("$where $end", acc, kind, limit, offset, map = ::ti) else r.query("$where AND i.cat=? $end", acc, kind, cat, limit, offset, map = ::ti)
    }
    fun favouriteTitles(acc: Long, kind: String) = r.query("SELECT ${tCols(acc)} $favJoins WHERE p.acc=? AND p.kind=? AND p.fav>0 ORDER BY p.fav DESC", acc, kind, map = ::ti)
    fun title(acc: Long, kind: String, id: String) = r.first("SELECT ${tCols(acc)} FROM items i $joins WHERE i.acc=? AND i.kind=? AND i.id=?", acc, kind, id, map = ::ti)
    fun catOf(acc: Long, kind: String, id: String) = r.first("SELECT cat FROM items WHERE acc=? AND kind=? AND id=?", acc, kind, id) { it.str(0) }.orEmpty()

    class Found(val channels: List<Channel> = emptyList(), val movies: List<Title> = emptyList(), val series: List<Title> = emptyList(), val onTv: List<Pair<Channel, Programme>> = emptyList()) {
        val empty get() = channels.isEmpty() && movies.isEmpty() && series.isEmpty() && onTv.isEmpty()
    }
    /** [region] is a country code. [hdOnly] keeps HD and better. */
    fun search(acc: Long, text: String, hiddenToo: Boolean, region: String? = null, hdOnly: Boolean = false): Found {
        val words = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return Found()
        val q = words.joinToString(" ") { "\"$it\"*" }
        val from = "FROM fts f JOIN items i ON i.rid=f.rowid $joins LEFT JOIN categories t ON t.acc=i.acc AND t.kind=i.kind AND t.id=i.cat WHERE fts MATCH ?1 AND i.acc=?2"
        val vis = (if (hiddenToo) " AND i.header=0 " else shown(acc)) + " AND (?3 IS NULL OR coalesce(i.region,t.region)=?3) AND i.rank>=?4 "
        val min = if (hdOnly) 3 else 0
        fun titles(kind: String) = r.query("SELECT ${tCols(acc)} $from $vis AND i.kind=?5 ORDER BY length(i.title) LIMIT 60", q, acc, region, min, kind, map = ::ti)
        val chans = merge(r.query("SELECT ${chCols(acc)} $from $vis AND i.kind='live' ORDER BY length(i.title) LIMIT 80", q, acc, region, min, map = ::ch))
        // Only programmes on channels that can be shown: a provider's guide covers thousands that can't.
        val on1 = "FROM items i $joins LEFT JOIN categories t ON t.acc=i.acc AND t.kind=i.kind AND t.id=i.cat WHERE i.acc=?2 AND i.kind='live' $vis"
        val progs = r.query("SELECT start,stop,title,descr,epg FROM programmes WHERE acc=?2 AND stop>?5 AND title LIKE ?1 AND epg IN (SELECT i.epg $on1) ORDER BY start LIMIT 60", "%${text.trim()}%", acc, region, min, nowSec()) { pr(it) to it.str(4) }
        val on = progs.map { it.second }.distinct().associateWith { e -> merge(r.query("SELECT ${chCols(acc)} $on1 AND i.epg=?1 LIMIT 12", e, acc, region, min, map = ::ch)).firstOrNull() }
        return Found(chans, titles("movie"), titles("series"), progs.mapNotNull { (p, e) -> on[e]?.let { it to p } })
    }

    /** Everything coming up, or on now, that involves [text]: a team, a competition or a player. Only channels you show. */
    fun matches(acc: Long, text: String): List<Match> {
        val q = text.trim(); if (q.length < 2) return emptyList()
        val on = "FROM items i $joins WHERE i.acc=?2 AND i.kind='live' ${shown(acc)}"
        val rows = r.query("SELECT start,stop,title,descr,epg FROM programmes WHERE acc=?2 AND stop>?3 AND (title LIKE ?1 OR descr LIKE ?1) AND epg IN (SELECT i.epg $on) ORDER BY start LIMIT 500", "%$q%", acc, nowSec()) { pr(it) to it.str(4) }
        val by = rows.map { it.second }.distinct().associateWith { e -> merge(r.query("SELECT ${chCols(acc)} $on AND i.epg=?1 LIMIT 24", e, acc, map = ::ch)) }
        return Matches.find(q, rows.map { (p, e) -> Matches.Showing(p, by[e].orEmpty()) })
    }
    fun channel(acc: Long, id: String) = merge(r.query("SELECT ${chCols(acc)} FROM items i $joins WHERE i.acc=? AND i.kind='live' AND i.id=?", acc, id, map = ::ch)).firstOrNull()
    /** Teams you follow. */
    fun teams() = get("teams").split('\n').filter { it.isNotBlank() }
    fun follow(team: String, on: Boolean) { val t = team.trim(); set("teams", (teams().filter { !it.equals(t, true) } + if (on && t.isNotEmpty()) listOf(t) else emptyList()).joinToString("\n")) }

    // ---- Tidying ----

    private val undo = ArrayDeque<() -> Unit>()
    val canUndo = MutableStateFlow(false)
    fun undo() { undo.removeLastOrNull()?.let { w.tx(it); touch() }; canUndo.value = undo.isNotEmpty() }

    private fun snapshot(table: String, acc: Long, kind: String): () -> Unit {
        val cols = listOf("id", "hidden", "sort", "alias", "orig") + if (table == "item_prefs") listOf("fav") else emptyList()
        val rows = w.query("SELECT ${cols.joinToString(",")} FROM $table WHERE acc=? AND kind=?", acc, kind) { q -> cols.indices.map { q.strOrNull(it) } }
        return {
            w.run("DELETE FROM $table WHERE acc=? AND kind=?", acc, kind)
            for (x in rows) w.run("INSERT INTO $table(acc,kind,${cols.joinToString(",")}) VALUES(?,?${",?".repeat(cols.size)})", acc, kind, *x.toTypedArray())
        }
    }
    private fun change(acc: Long, kinds: List<String>, block: () -> Unit) {
        val back = kinds.flatMap { listOf(snapshot("cat_prefs", acc, it), snapshot("item_prefs", acc, it)) }
        w.tx(block)
        undo.addLast { back.forEach { it() } }
        if (undo.size > 25) undo.removeFirst()
        canUndo.value = true; touch()
    }
    private fun pref(table: String, acc: Long, kind: String, id: String, col: String, v: Any?) {
        val source = if (table == "cat_prefs") "categories" else "items"
        w.run("INSERT INTO $table(acc,kind,id,$col,orig) VALUES(?,?,?,?,(SELECT name FROM $source WHERE acc=? AND kind=? AND id=?)) ON CONFLICT DO UPDATE SET $col=excluded.$col, orig=coalesce(excluded.orig,orig)", acc, kind, id, v, acc, kind, id)
    }
    private fun setHidden(acc: Long, kind: String, id: String, hide: Boolean) {
        pref("cat_prefs", acc, kind, id, "hidden", hide)
        // Hiding a whole category means all of it, including anything kept back one by one earlier.
        if (hide) w.run("UPDATE item_prefs SET hidden=NULL WHERE acc=? AND kind=? AND hidden=0 AND id IN (SELECT id FROM items WHERE acc=? AND kind=? AND cat=?)", acc, kind, acc, kind, id)
        w.run("UPDATE categories SET is_new=0 WHERE acc=? AND kind=? AND id=?", acc, kind, id)
    }

    fun hideCategories(acc: Long, kind: String, ids: Collection<String>, hide: Boolean) = change(acc, listOf(kind)) { ids.forEach { setHidden(acc, kind, it, hide) } }
    fun keepOnly(acc: Long, kind: String, ids: Set<String>) = change(acc, listOf(kind)) { w.query("SELECT id FROM categories WHERE acc=? AND kind=?", acc, kind) { it.str(0) }.forEach { setHidden(acc, kind, it, it !in ids) } }
    /**
     * Shows only these countries and languages, now and as new things arrive. Anything without a label is kept, so nothing vanishes by surprise.
     * Multi-language titles always stay, and English ones do if you picked an English-speaking country.
     */
    fun keepRegions(acc: Long, regions: Set<String>, hideAdult: Boolean) {
        val before = get("keep$acc")
        val all = regions + "MULTI" + (if (regions.any { it in Parse.english }) setOf("EN") else emptySet())
        change(acc, listOf("live", "movie", "series")) {
            set("keep$acc", all.joinToString(",") + "|" + if (hideAdult) "1" else "0")
            w.run("UPDATE cat_prefs SET hidden=NULL WHERE acc=?", acc)
            for (k in listOf("live", "movie", "series")) hideForeign(acc, k)
            w.run("UPDATE categories SET is_new=0 WHERE acc=?", acc)
        }
        val last = undo.removeLast(); undo.addLast { last(); set("keep$acc", before) }
    }
    fun keepAll(acc: Long) = set("keep$acc", "all")
    /** Applies your choice to categories you haven't decided on yourself. Returns how many new ones it hid. */
    fun applyKept(acc: Long, kind: String): Int = w.tx { hideForeign(acc, kind) }
    private fun hideForeign(acc: Long, kind: String): Int {
        val keep = kept(acc) ?: return 0; val adults = get("keep$acc").endsWith("1")
        return w.query("SELECT t.id,t.region,t.adult,t.is_new FROM categories t LEFT JOIN cat_prefs c ON c.acc=t.acc AND c.kind=t.kind AND c.id=t.id WHERE t.acc=? AND t.kind=? AND c.hidden IS NULL", acc, kind) { q -> Triple(q.str(0), q.strOrNull(1).let { it != null && it !in keep } || adults && q.bool(2), q.bool(3)) }
            .filter { it.second }.onEach { setHidden(acc, kind, it.first, true) }.count { it.third }
    }
    fun hideItems(acc: Long, kind: String, ids: Collection<String>, hide: Boolean) = change(acc, listOf(kind)) { ids.forEach { pref("item_prefs", acc, kind, it, "hidden", hide) } }
    fun renameCategory(acc: Long, kind: String, id: String, name: String) = change(acc, listOf(kind)) { pref("cat_prefs", acc, kind, id, "alias", name.trim().ifEmpty { null }) }
    fun renameItem(acc: Long, kind: String, id: String, name: String) = change(acc, listOf(kind)) { pref("item_prefs", acc, kind, id, "alias", name.trim().ifEmpty { null }) }
    fun orderCategories(acc: Long, kind: String, ids: List<String>) = change(acc, listOf(kind)) { ids.forEachIndexed { i, id -> pref("cat_prefs", acc, kind, id, "sort", i) } }
    fun orderItems(acc: Long, kind: String, ids: List<String>) = change(acc, listOf(kind)) { ids.forEachIndexed { i, id -> pref("item_prefs", acc, kind, id, "sort", i) } }
    fun reviewedNew(acc: Long, kind: String) { w.run("UPDATE categories SET is_new=0 WHERE acc=? AND kind=?", acc, kind); touch() }

    class RegionCount(val code: String, val name: String, val channels: Int, val total: Int)
    fun regions(acc: Long) = r.query("SELECT region,sum(CASE WHEN kind='live' THEN n ELSE 0 END),sum(n) FROM categories WHERE acc=? AND region IS NOT NULL AND n>0 GROUP BY region", acc) { RegionCount(it.str(0), Parse.regions[it.str(0)] ?: it.str(0), it.int(1), it.int(2)) }
        // Your own country first, then by name, so nothing moves about while more of the list arrives.
        .sortedWith(compareBy({ it.code != home }, { it.code != "EN" }, { it.name }))
    private val home = java.util.Locale.getDefault().country.let { if (it == "GB") "UK" else it }

    class Totals(val shown: Int, val all: Int)
    fun totals(acc: Long, kind: String): Totals = r.first("SELECT coalesce(sum(${hid(acc)}=0),0),count(*) FROM items i $joins WHERE i.acc=? AND i.kind=? AND i.header=0", acc, kind) { Totals(it.int(0), it.int(1)) }!!

    /** The star number doubles as the order, so favourites stay in the order they were added. */
    fun favourite(acc: Long, kind: String, ids: List<String>, on: Boolean) {
        w.tx {
            if (on) pref("item_prefs", acc, kind, ids.first(), "fav", (w.first("SELECT max(fav) FROM item_prefs WHERE acc=? AND kind=?", acc, kind) { it.long(0) } ?: 0) + 1)
            else ids.forEach { pref("item_prefs", acc, kind, it, "fav", null) }
        }
        touch()
    }

    // ---- TV guide ----

    private fun pr(q: Row) = Programme(q.long(0), q.long(1), q.str(2), q.str(3))
    fun nowAndNext(acc: Long, epg: String, at: Long = nowSec()): List<Programme> = if (epg.isEmpty()) emptyList() else
        r.query("SELECT start,stop,title,descr FROM programmes WHERE acc=? AND epg=? AND start>? AND stop>? ORDER BY start LIMIT 2", acc, epg, at - 86400, at, map = ::pr)
    fun schedule(acc: Long, epg: String, from: Long, to: Long): List<Programme> = if (epg.isEmpty()) emptyList() else
        r.query("SELECT start,stop,title,descr FROM programmes WHERE acc=? AND epg=? AND start>? AND start<? AND stop>? ORDER BY start", acc, epg, from - 86400, to, from, map = ::pr)

    /** For channels the stored guide knows nothing about, for instance just after un-hiding one. */
    fun fetchSchedule(a: Account, net: Net, c: Channel): Boolean {
        if (!a.isXtream || c.epg.isEmpty()) return false
        val list = Xtream(a, net).json("get_short_epg", "stream_id" to c.id, "limit" to "12").get("epg_listings")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        fun plain(s: String) = try { String(decode64(s), Charsets.UTF_8) } catch (e: IllegalArgumentException) { s }
        w.tx {
            for (e in list) {
                val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val start = o.text("start_timestamp").toLongOrNull() ?: continue
                val stop = o.text("stop_timestamp").toLongOrNull() ?: continue
                w.run("INSERT OR IGNORE INTO programmes VALUES(?,?,?,?,?,?,0)", a.id, c.epg, start, stop, plain(o.text("title")), plain(o.text("description")))
            }
        }
        return list.size() > 0
    }

    // ---- Watching ----

    private val wCols = "kind,id,parent,title,sub,art,ext,pos,dur,done"
    private fun wa(q: Row) = Watched(q.str(0), q.str(1), q.str(2), q.str(3), q.str(4), q.str(5), q.str(6), q.long(7), q.long(8), q.bool(9))
    fun watched(acc: Long, e: Watched, cat: String) {
        val done = e.done || (e.dur > 0 && e.pos > e.dur * .94)
        w.run("INSERT INTO history(acc,kind,id,parent,title,sub,art,ext,pos,dur,done,cat,at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET title=excluded.title,sub=excluded.sub,art=excluded.art,pos=excluded.pos,dur=excluded.dur,done=excluded.done,at=excluded.at",
            acc, e.kind, e.id, e.parent, e.title, e.sub, e.art, e.ext, e.pos, e.dur, done, cat, nowSec())
    }
    fun progress(acc: Long, kind: String, id: String) = r.first("SELECT $wCols FROM history WHERE acc=? AND kind=? AND id=?", acc, kind, id, map = ::wa)
    fun episodeProgress(acc: Long, series: String) = r.query("SELECT $wCols FROM history WHERE acc=? AND kind='episode' AND parent=? ORDER BY at DESC", acc, series, map = ::wa)
    fun continueWatching(acc: Long) = r.query("SELECT $wCols FROM history WHERE acc=? AND kind IN('movie','episode') AND done=0 AND pos>30000 ORDER BY at DESC LIMIT 40", acc, map = ::wa).distinctBy { it.parent.ifEmpty { it.id } }
    fun forget(acc: Long, kind: String, id: String) { w.run("DELETE FROM history WHERE acc=? AND kind=? AND id=?", acc, kind, id); touch() }

    // ---- Details ----

    fun info(a: Account, net: Net, kind: String, id: String): JsonObject {
        if (!a.isXtream) return JsonObject()
        val old = r.first("SELECT json,at FROM info_cache WHERE acc=? AND kind=? AND id=?", a.id, kind, id) { it.str(0) to it.long(1) }
        if (old != null && nowSec() - old.second < 12 * 3600) return JsonParser.parseString(old.first).asJsonObject
        return try {
            val x = Xtream(a, net)
            val j = if (kind == "movie") x.json("get_vod_info", "vod_id" to id) else x.json("get_series_info", "series_id" to id)
            if (j.size() > 0) w.run("INSERT OR REPLACE INTO info_cache VALUES(?,?,?,?,?)", a.id, kind, id, j.toString(), nowSec())
            j
        } catch (e: java.io.IOException) { if (old != null) JsonParser.parseString(old.first).asJsonObject else throw e }
    }

    private val epTitle = Regex("S\\d+\\s*E\\d+\\s*[-–:]*\\s*(.*)$", RegexOption.IGNORE_CASE)
    fun episodes(a: Account, info: JsonObject, series: String): List<Episode> {
        if (!a.isXtream) return r.query("SELECT id,season,ep,title,url FROM episodes WHERE acc=? AND series=? ORDER BY season,ep", a.id, series) { Episode(it.str(0), it.int(1), it.int(2), it.str(3), "", "", "", it.str(4), 0) }
        val e = info.get("episodes") ?: return emptyList()
        // Panels send either {"1":[...]} or [[...],[...]].
        val lists = if (e.isJsonObject) e.asJsonObject.entrySet().map { it.value } else if (e.isJsonArray) e.asJsonArray.toList() else emptyList()
        return lists.filter { it.isJsonArray }.flatMap { it.asJsonArray }.filter { it.isJsonObject }.mapIndexed { n, x ->
            val o = x.asJsonObject; val i = o.obj("info")
            val num = o.text("episode_num").toIntOrNull() ?: (n + 1)
            val t = o.text("title").let { s -> epTitle.find(s)?.groupValues?.get(1) ?: s }
            Episode(o.text("id"), o.text("season").toIntOrNull() ?: 1, num, t.ifBlank { "Episode $num" }, i.text("plot"), i.text("movie_image"), o.text("container_extension"), null, (i.text("duration_secs").toDoubleOrNull() ?: 0.0).toInt() / 60)
        }.sortedWith(compareBy({ it.season }, { it.number }))
    }

    // ---- Moving your setup to another device ----

    private val backup = listOf("categories" to ("cat_prefs" to listOf("kind", "id", "hidden", "sort", "alias", "orig")), "items" to ("item_prefs" to listOf("kind", "id", "hidden", "sort", "alias", "orig", "fav")))

    /** Everything you tidied, starred and renamed. Never includes the login. */
    fun export(acc: Long): String = JsonObject().apply {
        addProperty("jciptv", 1); if (asked(acc)) addProperty("keep", this@Library.get("keep$acc"))
        for (k in moved) if (this@Library.get(k).isNotEmpty()) addProperty("set_$k", this@Library.get(k))
        for ((key, t) in backup) add(key, JsonArray().apply {
            r.query("SELECT ${t.second.joinToString(",")} FROM ${t.first} WHERE acc=?", acc) { q -> add(JsonObject().apply { t.second.forEachIndexed { i, c -> q.strOrNull(i)?.let { addProperty(c, it) } } }) }
        })
    }.toString()

    private val moved = listOf("teams", "merge", "quality", "hideNew")

    /** [replace] makes this device match the other one exactly, instead of adding to what is here. Undo puts it back. */
    fun import(acc: Long, text: String, replace: Boolean = false) {
        val j = try { JsonParser.parseString(text).asJsonObject } catch (e: RuntimeException) { throw IllegalArgumentException("That isn't a JCIPTV setup.") }
        require(j.has("jciptv")) { "That isn't a JCIPTV setup." }
        change(acc, listOf("live", "movie", "series")) {
            if (replace) for ((_, t) in backup) w.run("DELETE FROM ${t.first} WHERE acc=?", acc)
            for ((key, t) in backup) for (e in j.getAsJsonArray(key)) {
                val values = t.second.map { e.asJsonObject.text(it).ifEmpty { null } }
                w.run("INSERT OR REPLACE INTO ${t.first}(acc,${t.second.joinToString(",")}) VALUES(?${",?".repeat(values.size)})", acc, *values.toTypedArray())
            }
        }
        j.text("keep").let { if (it.isNotEmpty()) set("keep$acc", it) }
        for (k in moved) j.text("set_$k").let { if (it.isNotEmpty()) set(k, it) }
        setTidied(acc)
    }
}
