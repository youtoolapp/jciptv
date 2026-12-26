package app.jciptv.core

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class Row(private val s: SQLiteStatement) {
    fun str(i: Int): String = if (s.isNull(i)) "" else s.getText(i)
    fun strOrNull(i: Int): String? = if (s.isNull(i)) null else s.getText(i)
    fun int(i: Int): Int = if (s.isNull(i)) 0 else s.getLong(i).toInt()
    fun long(i: Int): Long = if (s.isNull(i)) 0 else s.getLong(i)
    fun longOrNull(i: Int): Long? = if (s.isNull(i)) null else s.getLong(i)
    fun dbl(i: Int): Double = if (s.isNull(i)) 0.0 else s.getDouble(i)
    fun bool(i: Int): Boolean = int(i) != 0
}

/** One SQLite connection. Each part of the app has its own, so a background refresh never makes the screen wait. */
class Db(path: String) : AutoCloseable {
    private val conn: SQLiteConnection = BundledSQLiteDriver().open(path)
    private val lock = ReentrantLock()
    private val cache = object : LinkedHashMap<String, SQLiteStatement>(32, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, SQLiteStatement>): Boolean { if (size > 40) { e.value.close(); return true }; return false }
    }

    init { for (p in listOf("journal_mode=WAL", "synchronous=NORMAL", "busy_timeout=10000", "cache_size=-8000")) run("PRAGMA $p") }

    fun <T> query(sql: String, vararg args: Any?, map: (Row) -> T): List<T> = lock.withLock {
        val s = cache.getOrPut(sql) { conn.prepare(sql) }
        try { bind(s, args); val out = ArrayList<T>(); val r = Row(s); while (s.step()) out.add(map(r)); out } finally { s.reset(); s.clearBindings() }
    }
    fun <T> first(sql: String, vararg args: Any?, map: (Row) -> T): T? = query(sql, *args, map = map).firstOrNull()
    fun run(sql: String, vararg args: Any?) { query(sql, *args) { } }

    fun <T> tx(block: () -> T): T = lock.withLock {
        run("BEGIN IMMEDIATE")
        try { val r = block(); run("COMMIT"); r } catch (e: Throwable) { try { run("ROLLBACK") } catch (_: Throwable) {}; throw e }
    }

    private fun bind(s: SQLiteStatement, args: Array<out Any?>) {
        args.forEachIndexed { k, v ->
            when (v) {
                null -> s.bindNull(k + 1)
                is String -> s.bindText(k + 1, v)
                is Boolean -> s.bindLong(k + 1, if (v) 1 else 0)
                is Double -> s.bindDouble(k + 1, v)
                is Float -> s.bindDouble(k + 1, v.toDouble())
                is Number -> s.bindLong(k + 1, v.toLong())
                else -> error("Cannot store ${v::class}")
            }
        }
    }
    override fun close() = lock.withLock { cache.values.forEach { it.close() }; cache.clear(); conn.close() }
}

/** What the provider sends is kept apart from what the user chooses (*_prefs, history), so a refresh can't undo any tidying. */
internal val SCHEMA = listOf(
    "CREATE TABLE IF NOT EXISTS settings(k TEXT PRIMARY KEY, v TEXT)",
    "CREATE TABLE IF NOT EXISTS accounts(id INTEGER PRIMARY KEY, type TEXT, name TEXT, server TEXT, username TEXT, secret TEXT, info TEXT DEFAULT '{}', last_sync INTEGER DEFAULT 0, last_epg INTEGER DEFAULT 0, report TEXT, tidied INTEGER DEFAULT 0)",
    "CREATE TABLE IF NOT EXISTS categories(acc INTEGER, kind TEXT, id TEXT, name TEXT, title TEXT, region TEXT, adult INTEGER, pos INTEGER, is_new INTEGER DEFAULT 0, n INTEGER DEFAULT 0, PRIMARY KEY(acc,kind,id)) WITHOUT ROWID",
    "CREATE TABLE IF NOT EXISTS items(rid INTEGER PRIMARY KEY, acc INTEGER, kind TEXT, id TEXT, name TEXT, title TEXT, region TEXT, quality TEXT, rank INTEGER, base TEXT, header INTEGER, cat TEXT, art TEXT, rating REAL, year INTEGER, added INTEGER, ext TEXT, epg TEXT, archive INTEGER, pos INTEGER, hash INTEGER, url TEXT)",
    "CREATE UNIQUE INDEX IF NOT EXISTS items_id ON items(acc,kind,id)",
    "CREATE INDEX IF NOT EXISTS items_cat ON items(acc,kind,cat,pos)",
    "CREATE INDEX IF NOT EXISTS items_added ON items(acc,kind,added)",
    "CREATE INDEX IF NOT EXISTS items_title ON items(acc,kind,title COLLATE NOCASE)",
    "CREATE VIRTUAL TABLE IF NOT EXISTS fts USING fts5(title, name, content='items', content_rowid='rid', tokenize='unicode61 remove_diacritics 2')",
    "CREATE TRIGGER IF NOT EXISTS items_ai AFTER INSERT ON items BEGIN INSERT INTO fts(rowid,title,name) VALUES(new.rid,new.title,new.name); END",
    "CREATE TRIGGER IF NOT EXISTS items_ad AFTER DELETE ON items BEGIN INSERT INTO fts(fts,rowid,title,name) VALUES('delete',old.rid,old.title,old.name); END",
    "CREATE TRIGGER IF NOT EXISTS items_au AFTER UPDATE OF title,name ON items BEGIN INSERT INTO fts(fts,rowid,title,name) VALUES('delete',old.rid,old.title,old.name); INSERT INTO fts(rowid,title,name) VALUES(new.rid,new.title,new.name); END",
    "CREATE TABLE IF NOT EXISTS episodes(acc INTEGER, series TEXT, season INTEGER, ep INTEGER, id TEXT, title TEXT, url TEXT, gen INTEGER, PRIMARY KEY(acc,series,season,ep)) WITHOUT ROWID",
    "CREATE TABLE IF NOT EXISTS programmes(acc INTEGER, epg TEXT, start INTEGER, stop INTEGER, title TEXT, descr TEXT, gen INTEGER, PRIMARY KEY(acc,epg,start)) WITHOUT ROWID",
    "CREATE TABLE IF NOT EXISTS cat_prefs(acc INTEGER, kind TEXT, id TEXT, hidden INTEGER, sort INTEGER, alias TEXT, orig TEXT, PRIMARY KEY(acc,kind,id)) WITHOUT ROWID",
    "CREATE TABLE IF NOT EXISTS item_prefs(acc INTEGER, kind TEXT, id TEXT, hidden INTEGER, fav INTEGER, sort INTEGER, alias TEXT, orig TEXT, PRIMARY KEY(acc,kind,id)) WITHOUT ROWID",
    "CREATE TABLE IF NOT EXISTS history(acc INTEGER, kind TEXT, id TEXT, parent TEXT, title TEXT, sub TEXT, art TEXT, ext TEXT, pos INTEGER, dur INTEGER, done INTEGER DEFAULT 0, plays INTEGER DEFAULT 1, cat TEXT, at INTEGER, PRIMARY KEY(acc,kind,id)) WITHOUT ROWID",
    "CREATE TABLE IF NOT EXISTS info_cache(acc INTEGER, kind TEXT, id TEXT, json TEXT, at INTEGER, PRIMARY KEY(acc,kind,id)) WITHOUT ROWID",
)
fun nowSec() = System.currentTimeMillis() / 1000
