package app.jciptv.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import app.jciptv.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** [aside]: a VPN is connected on this device, but it leaves JCIPTV out. */
data class VpnState(val on: Boolean, val surfshark: Boolean = false, val place: String = "", val aside: Boolean = false)

data class PlayState(val playing: Boolean = false, val buffering: Boolean = false, val error: String? = null, val ended: Boolean = false, val pos: Long = 0, val dur: Long = 0, val width: Int = 0, val height: Int = 0)
data class Track(val id: String, val audio: Boolean, val label: String, val selected: Boolean)
/** The subtitles that best match an earlier choice: the very same name, or else the same language ("English" for "English, SDH"), rather than the kind that only covers foreign speech. */
fun List<Track>.like(label: String): Track? {
    val language = label.substringBefore(","); val same = filter { !it.audio && it.label.substringBefore(",") == language }
    return same.firstOrNull { it.label == label } ?: same.minByOrNull { if ("forced" in it.label.lowercase()) 1 else 0 }
}

/** The video player each device supplies. */
interface PlayerEngine {
    val state: StateFlow<PlayState>
    /** Returns once the player itself has started, so a slow start isn't mistaken for a dead channel. */
    suspend fun ready() {}
    fun load(url: String, startMs: Long, live: Boolean)
    fun play(); fun pause(); fun seekTo(ms: Long); fun stop(); fun release()
    fun speed(x: Float)
    fun tracks(): List<Track>
    fun select(audio: Boolean, id: String?)
    @Composable fun Video(modifier: Modifier, fill: Boolean)
}

/** What differs between Android and Windows. */
interface Platform {
    val isTv: Boolean
    /** Used mainly with a mouse: rows get arrows and can be dragged. */
    val mouse: Boolean get() = false
    /** Full screen, where the app runs in a window. */
    val full: MutableState<Boolean>? get() = null
    /** A pointer that can't be seen, for while a video plays. */
    val noCursor: androidx.compose.ui.input.pointer.PointerIcon? get() = null
    val vault: Vault
    val files: File
    /** A place for downloads the installer can read, if that isn't [files]. */
    val downloads: File? get() = null
    val display: FontFamily
    val body: FontFamily
    val vpn: StateFlow<VpnState>
    /** Asked before every connection, so it must be quick and up to date. */
    fun vpnNow(): Boolean = vpn.value.on
    fun player(net: Net): PlayerEngine
    /** The name of the player that really plays the video here. */
    val playerName: String get() = Net.UA
    fun openSurfshark(): Boolean
    /** The playback record. [note] adds a line that people can read in Settings. */
    val journal: app.jciptv.Journal
    fun note(text: String) = journal.add("• $text")
    fun copy(text: String)
    fun pasted(): String
    val version: String
    /** Which file of a release is for this device: "android" or "windows". */
    val updateKind: String
    /** Hands a checked download to the system's installer. */
    fun install(file: File)
    /** Where the system can remind you while JCIPTV is closed. [key] is also how to call it off. */
    fun remind(key: String, at: Long, title: String, text: String) {}
    fun unremind(key: String) {}
}

enum class Screen(val label: String) { Home("Home"), Live("Live TV"), Guide("Guide"), Movies("Movies"), Series("Series"), Search("Search"), Matches("Matches"), Tidy("Tidy"), Settings("Settings") }

sealed interface Play {
    data class Live(val channel: Channel, val list: List<Channel>) : Play
    data class CatchUp(val channel: Channel, val programme: Programme) : Play
    data class Video(val item: Watched, val url: String?, val cat: String, val queue: List<Pair<Watched, String?>> = emptyList()) : Play
}

class MenuItem(val label: String, val hint: String = "", val on: Boolean = false, val run: () -> Unit)
class Menu(val title: String, val text: String = "", val items: List<MenuItem>)
class Reminder(val at: Long, val stop: Long, val title: String, val id: String, val channel: String) { val key get() = "$at-$id" }
class Prompt(val title: String, val value: String, val digits: Boolean = false, val save: String = "Save", val done: (String) -> Unit)

class AppState(val platform: Platform) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val lib = Library(File(platform.files, "library.db").path, platform.vault)
    val net = Net({ lib.get("playerName", "").ifBlank { platform.playerName } }) { !lib.flag("guard") || platform.vpnNow() }

    var account by mutableStateOf<Account?>(null); private set
    var accounts by mutableStateOf<List<Account>>(emptyList()); private set
    var ready by mutableStateOf(false); private set
    val stack = mutableStateListOf(Screen.Home)
    val screen get() = stack.last()
    var detail by mutableStateOf<Title?>(null)
    var playing by mutableStateOf<Play?>(null)
    var menu by mutableStateOf<Menu?>(null)
    var prompt by mutableStateOf<Prompt?>(null)
    var message by mutableStateOf<String?>(null)
    /** Picture-in-picture: show the video alone. */
    var small by mutableStateOf(false)
    var adding by mutableStateOf(false)
    /** Search opens already narrowed to what you were looking at. */
    var searchKind by mutableStateOf("all")
    var sync by mutableStateOf<SyncProgress?>(null); private set
    var syncError by mutableStateOf<String?>(null); private set
    val clock = MutableStateFlow(nowSec())
    /** Closes the app; each device sets its own way. */
    var close: () -> Unit = {}
    /** On a remote it's easy to press by mistake, so a TV asks first. */
    fun leave() { val go = { playing = null; close() }; if (platform.isTv) menu = Menu("Close JCIPTV?", items = listOf(MenuItem("Close it") { go() }, MenuItem("Stay") {})) else go() }
    /** Innermost first; a screen returns true when it used the Back press. */
    val backHandlers = mutableStateListOf<() -> Boolean>()

    /** The channel or title last opened, so coming back lands on it. */
    var lastId = ""
    var sleepAt by mutableStateOf<Long?>(null); private set
    private var sleeper: Job? = null
    fun sleepIn(minutes: Int) { sleeper?.cancel(); sleepAt = if (minutes > 0) nowSec() + minutes * 60 else null; if (minutes > 0) { sleeper = scope.launch { delay(minutes * 60_000L); playing = null; sleepAt = null }; say("Stopping in $minutes minutes") } }

    /** Choosing countries and languages again, from Tidy. */
    var choosing by mutableStateOf(false)
    private var offered = false
    fun finishTidy(regions: Set<String>?, hideAdult: Boolean) { val a = account ?: return
        scope.launch {
            io { if (regions != null) lib.keepRegions(a.id, regions, hideAdult) else if (!lib.asked(a.id)) lib.keepAll(a.id); lib.setTidied(a.id) }
            choosing = false; reload(); go(Screen.Live); loadFixtures()
        }
    }
    private val asked = HashSet<String>()
    /** Asks the provider directly when the stored guide has nothing for a channel. */
    suspend fun ensureGuide(c: Channel) { val a = account ?: return
        if (c.epg.isEmpty() || c.epg in asked || io { lib.nowAndNext(a.id, c.epg) }.isNotEmpty()) return
        asked.add(c.epg); try { if (io { lib.fetchSchedule(a, net, c) }) lib.touch() } catch (_: java.io.IOException) {} }

    private val syncThread = AtomicReference<Thread?>()

    val blocked get() = lib.flag("guard") && !platform.vpn.value.on

    init {
        scope.launch { reload(); ready = true; loadFixtures(); autoRefresh(); scope.launch { delay(4000); checkUpdate(); due() }; while (isActive) { delay(30_000); clock.value = nowSec(); if (clock.value % 600 < 30) autoRefresh(); if (clock.value % 3600 < 30) loadFixtures(); if (clock.value >= nextCheck) checkUpdate(); due() } }
        scope.launch {
            var was = platform.vpn.value.on
            platform.vpn.collect { v ->
                if (was && !v.on && lib.flag("guard")) { net.cutAll(); syncThread.get()?.interrupt(); if (playing != null || sync != null) say("VPN dropped. Everything is paused until it's back.") }
                if (was != v.on) net.client.connectionPool.evictAll()   // kept connections belong to the old route
                if (!was && v.on) autoRefresh()
                was = v.on
            }
        }
    }

    suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
    fun act(block: () -> Unit) { scope.launch { try { io(block) } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.message ?: "That didn't work") } } }
    fun say(text: String) { message = text; scope.launch { delay(4500); if (message == text) message = null } }

    private suspend fun reload() {
        val list = io { lib.accounts() }
        accounts = list
        account = list.firstOrNull { it.id.toString() == lib.get("account") } ?: list.firstOrNull()
        // Someone who chose before the choice was remembered is asked again, straight away.
        account?.let { if (!offered && it.tidied && !lib.asked(it.id)) { offered = true; choosing = true } }
    }
    // ---- Matches and reminders ----

    /** Coming games of the teams you follow. */
    var fixtures by mutableStateOf<List<Match>>(emptyList()); private set
    fun loadFixtures() { val a = account ?: return; scope.launch { fixtures = io { lib.teams().flatMap { lib.matches(a.id, it) }.filter { !it.extra }.distinctBy { it.name + it.start }.sortedBy { it.start } } } }
    fun follow(team: String, on: Boolean) { scope.launch { io { lib.follow(team, on) }; loadFixtures() }; say(if (on) "Following $team. Its games appear on Home." else "Stopped following $team") }

    fun reminders(): List<Reminder> = runCatching { com.google.gson.JsonParser.parseString(lib.get("reminders", "[]")).asJsonArray.map { it.asJsonObject }.map { Reminder(it.text("at").toLong(), it.text("stop").toLong(), it.text("title"), it.text("id"), it.text("channel")) } }.getOrDefault(emptyList())
    private fun keep(list: List<Reminder>) = lib.set("reminders", com.google.gson.JsonArray().apply { list.forEach { r -> add(com.google.gson.JsonObject().apply { addProperty("at", r.at); addProperty("stop", r.stop); addProperty("title", r.title); addProperty("id", r.id); addProperty("channel", r.channel) }) } }.toString())
    fun reminded(m: Match) = reminders().firstOrNull { it.at == m.start && it.title == m.name }
    fun remind(m: Match, c: Channel) { val r = Reminder(m.start, m.stop, m.name, c.id, c.title)
        act { keep(reminders() + r); platform.remind(r.key, r.at - 300, r.title, "Starts at ${time(r.at)} on ${r.channel}") }
        say(if (platform.isTv || platform.mouse) "Reminder set. It shows while JCIPTV is open." else "Reminder set") }
    fun unremind(r: Reminder) { act { keep(reminders().filter { it.key != r.key }); platform.unremind(r.key) }; say("Reminder cancelled") }
    /** Shows the next reminder from two minutes before the start, unless something else is being asked. */
    fun due() { val now = nowSec(); val all = reminders(); if (all.isEmpty()) return
        val old = all.filter { it.stop <= now }; if (old.isNotEmpty()) act { keep(reminders().filter { it.stop > now }) }
        val r = all.firstOrNull { it.at - 120 <= now && it.stop > now } ?: return; val a = account ?: return
        if (menu != null || prompt != null || small || !a.tidied) return
        act { keep(reminders().filter { it.key != r.key }); platform.unremind(r.key) }
        if ((playing as? Play.Live)?.channel?.variants?.any { it.id == r.id } == true) return
        menu = Menu(r.title, (if (r.at > now) "Starts at ${time(r.at)}" else "Started at ${time(r.at)}") + " on ${r.channel}", listOf(
            MenuItem("Watch it") { scope.launch { val c = io { lib.channel(a.id, r.id) }; if (c == null) say("That channel is no longer in your list") else playing = Play.Live(c, listOf(c)) } }, MenuItem("Not now") {}))
    }

    // ---- New versions ----

    var updates = Updates(net); var installer: (File) -> Unit = { platform.install(it) }
    /** A newer version than this one, once found. */
    var update by mutableStateOf<Update?>(null); private set
    /** How much of it has arrived, while it downloads. */
    var fetching by mutableStateOf<Float?>(null); private set
    /** Twice a day, or ten minutes after a look that failed, such as before the VPN had connected. */
    private var nextCheck = Long.MAX_VALUE
    fun checkUpdate(asked: Boolean = false) { if (fetching != null || !asked && playing != null) return
        nextCheck = nowSec() + 600
        scope.launch {
            val u = try { io { updates.latest(platform.updateKind) } } catch (e: CancellationException) { throw e } catch (e: Exception) { if (asked) say(e.message ?: "Couldn't look for updates"); return@launch }
            nextCheck = nowSec() + 43_200; update = u.takeIf { Updates.newer(u.version, platform.version) }
            if (update == null) { if (asked) say("You have the latest version"); return@launch }
            if (asked || lib.get("later") != u.version && menu == null && playing == null && !choosing && account?.tidied == true) menu = Menu("JCIPTV ${u.version} is ready", u.notes, listOf(
                MenuItem("Update now", "${u.size / 1_000_000} MB") { getUpdate() }, MenuItem("Later", "It waits in Settings") { act { lib.set("later", u.version) } }))
        } }
    fun getUpdate() { val u = update ?: return; if (fetching != null) return
        scope.launch { fetching = 0f
            try { val f = io { updates.download(u, File(platform.files.let { platform.downloads ?: it }, "updates")) { p -> fetching = p } }; playing = null; installer(f); if (platform.updateKind == "windows") { delay(300); close() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // 4551: Smart App Control, which refuses some programs that have no paid certificate.
                if ("4551" in e.message.orEmpty()) menu = Menu("Windows blocked the update", "Smart App Control stops some apps that don't have a paid certificate. Nothing has changed, and this version of JCIPTV still works.", listOf(MenuItem("OK") {}))
                else say(e.message ?: "The update didn't download")
            }
            finally { fetching = null } } }

    // ---- Copying your setup over Wi-Fi ----

    fun share() { val a = account ?: return
        scope.launch {
            var n = 0
            val host = try { io { ShareHost({ lib.export(a.id) }) { scope.launch { n++; say(if (n == 1) "Copied to one device" else "Copied to $n devices") } } } } catch (e: Exception) { return@launch say(e.message ?: "Couldn't start sharing") }
            val m = Menu("Code: ${host.code.chunked(4).joinToString(" ")}", "On each of the other devices, open JCIPTV, go to Settings, choose “Copy from another device” and type this code. Keep this open until they're all done.\n\nIt copies your tidying, favourites, names and teams. Each device needs its own sign-in first.", listOf(MenuItem("Finished") {}))
            menu = m; try { withTimeoutOrNull(15 * 60_000L) { androidx.compose.runtime.snapshotFlow { menu }.first { it !== m } } } finally { host.close(); if (menu === m) menu = null }
        } }
    fun copyFrom() { val a = account ?: return
        prompt = Prompt("Code from the other device", "", true, "Copy") { code -> say("Copying..."); scope.launch {
            try { io { lib.import(a.id, Share.fetch(code), replace = true) }; reload(); loadFixtures(); say("Done. This device now matches the other one.") } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.message ?: "That didn't work") } } } }

    // ---- One screen at a time ----

    /** When something last played here. Just after that, the provider still counts this device. */
    var lastPlayed = 0L
    fun shouldCheckScreens() = account.let { it != null && it.isXtream && it.maxConnections > 0 } && lib.flag("screens", true) && nowSec() - lastPlayed > 120 && !blocked
    /** "2 of 2" when every screen is taken, or null when there's room or no quick answer. */
    suspend fun screensTaken(): String? { val a = account ?: return null
        val ask = scope.async(Dispatchers.IO) { runCatching { Xtream(a, net).signIn().obj("user") }.getOrNull() }
        val u = withTimeoutOrNull(2500) { ask.await() } ?: return null
        val used = u.text("active_cons").toIntOrNull() ?: 0; val most = u.text("max_connections").toIntOrNull() ?: 0
        return if (most in 1..used) "$used of $most" else null }

    fun switchTo(a: Account) { scope.launch { io { lib.set("account", a.id.toString()) }; reload(); stack.clear(); stack.add(Screen.Home); autoRefresh() } }
    fun remove(a: Account) { syncThread.get()?.interrupt(); scope.launch { io { lib.removeAccount(a.id) }; reload() } }

    /** Returns an error to show, or null when signed in. */
    suspend fun signIn(address: String, user: String, pass: String, name: String): String? = try {
        io {
            val p = Parse.server(address)
            val u = user.trim().ifEmpty { p.username.orEmpty() }; val pw = pass.trim().ifEmpty { p.password.orEmpty() }
            val label = name.trim().ifEmpty { p.server.substringAfter("://").substringBefore(':') }
            if (u.isNotEmpty() && pw.isNotEmpty()) {
                val a = Account(0, "xtream", label, p.server, u, pw, com.google.gson.JsonObject(), 0, false)
                try { val x = Xtream(a, net); val info = x.signIn(); lib.addAccount("xtream", label, p.server, u, x.password, info); return@io }
                catch (e: BlockedByVpnGuard) { throw e }
                // A full playlist link still works as a plain playlist if the provider has no Xtream login.
                catch (e: java.io.IOException) { if (p.username == null) throw e }
            } else if (p.username == null && u.isEmpty() != pw.isEmpty()) throw IllegalArgumentException("Enter both your username and password.")
            val link = address.trim().let { if (it.startsWith("http", true)) it else "http://$it" }
            require(java.net.URI(link).rawPath.orEmpty().length > 1) { "Enter your username and password, or paste a full playlist link." }
            val head = net.open(link).use { r -> r.body.source().let { it.request(64); it.buffer.snapshot(minOf(64, it.buffer.size).toInt()).utf8() } }
            require("#EXT" in head) { "That link doesn't lead to an M3U playlist." }
            lib.addAccount("m3u", label, p.server, fingerprint(link).toString(36), link, com.google.gson.JsonObject())
        }
        reload(); adding = false; stack.clear(); stack.add(Screen.Home); refresh(); null
    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "Couldn't sign in." }

    // ---- Background refresh ----

    private val NAMES = Parse.RULES.toString()
    fun autoRefresh() {
        val hours = lib.get("every", "12").toLongOrNull() ?: 12
        val a = account ?: return
        // Saved names are read again once after an update that understands them better.
        // Not while something plays: the provider may count it as another connection and cut the picture.
        if (sync == null && playing == null && !blocked && (hours > 0 && nowSec() - a.lastSync > hours * 3600 || a.lastSync > 0 && lib.get("names", "") != NAMES)) refresh()
    }

    /** Runs on its own low-priority thread, and goes gentler still while something is playing. */
    fun refresh() {
        val a = account ?: return
        if (syncThread.get() != null) return
        syncError = null; sync = SyncProgress("Starting", null)
        val slow = if (platform.isTv) 12L else 4L
        val t = Thread({
            var report: SyncReport? = null; var foreign = 0; var error: String? = null
            try {
                report = Sync(lib.path, a, net, lib.flag("hideNew"), { if (playing != null) slow * 4 else slow }, { p -> scope.launch { sync = p } }, { kind -> foreign += lib.applyKept(a.id, kind); lib.touch() }, { pw -> lib.setPassword(a.id, pw); scope.launch { reload() } }).use { it.run() }
            } catch (e: InterruptedException) { error = "Refresh stopped" } catch (e: Throwable) { error = e.message ?: "Refresh failed" }
            if (error == null) lib.set("names", NAMES)
            syncThread.set(null)
            scope.launch {
                sync = null; syncError = error ?: report?.problems?.firstOrNull()
                reload(); lib.touch(); loadFixtures()
                val fresh = (report?.newCategories ?: 0) - foreign
                if (fresh > 0) say("$fresh new ${if (fresh == 1) "category" else "categories"}${if (lib.flag("hideNew")) ", hidden until you check" else ""}. See Tidy.")
            }
        }, "refresh").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
        syncThread.set(t); t.start()
    }

    // ---- Getting around ----

    fun go(s: Screen) { detail = null; if (screen == s) return; if (s == Screen.Home) stack.clear() else stack.remove(s); stack.add(s) }
    fun search(kind: String) { searchKind = kind; go(Screen.Search) }

    /** Returns false when there is nowhere left to go back to. */
    fun back(): Boolean {
        when {
            prompt != null -> prompt = null
            menu != null -> menu = null
            backHandlers.lastOrNull()?.invoke() == true -> {}
            playing != null -> playing = null
            detail != null -> detail = null
            adding && account != null -> adding = false
            stack.size > 1 && account != null -> stack.removeAt(stack.lastIndex)
            else -> return false
        }
        return true
    }

    // ---- Common actions ----

    fun star(c: Channel) { val a = account ?: return; act { lib.favourite(a.id, "live", c.variants.map { it.id }, !c.fav) }; say(if (c.fav) "Removed from favourites" else "Added to favourites") }
    fun star(t: Title) { val a = account ?: return; act { lib.favourite(a.id, t.kind, listOf(t.id), !t.fav) } }

    fun channelMenu(c: Channel, list: List<Channel>) {
        val a = account ?: return
        menu = Menu(c.title, items = buildList {
            add(MenuItem("Watch") { playing = Play.Live(c, list) })
            add(MenuItem(if (c.fav) "Remove from favourites" else "Add to favourites") { star(c) })
            if (c.archive > 0) add(MenuItem("Catch up", "Last ${c.archive} days") { catchUpMenu(c) })
            if (c.variants.size > 1) add(MenuItem("Choose picture quality", "${c.variants.size} versions") {
                menu = Menu(c.title, items = c.variants.map { v -> MenuItem(v.quality ?: "Standard", v.name) { playing = Play.Live(c.copy(variants = listOf(v) + (c.variants - v)), list) } })
            })
            add(MenuItem("Rename") { prompt = Prompt("Rename channel", c.title) { n -> act { lib.renameItem(a.id, "live", c.variants[0].id, n) } } })
            add(MenuItem("Hide this channel") { act { lib.hideItems(a.id, "live", c.variants.map { it.id }, true) }; say("Hidden. Undo it in Tidy.") })
            add(MenuItem("Hide its whole category") { act { lib.hideCategories(a.id, "live", listOf(c.cat), true) }; say("Category hidden. Undo it in Tidy.") })
        })
    }

    fun catchUpMenu(c: Channel) {
        val a = account ?: return
        scope.launch {
            val now = nowSec()
            val past = io { lib.schedule(a.id, c.epg, now - c.archive * 86400L, now) }.filter { it.stop <= now }.reversed()
            menu = if (past.isEmpty()) Menu("Catch up", "Your provider hasn't sent guide data for what was on earlier, so there's nothing to pick from yet.", listOf(MenuItem("OK") {}))
            else Menu("Catch up: ${c.title}", items = past.map { p -> MenuItem(p.title, dayTime(p.start)) { playing = Play.CatchUp(c, p) } })
        }
    }

    fun resume(w: Watched) {
        val a = account ?: return
        scope.launch {
            if (w.kind == "movie") { val t = io { lib.title(a.id, "movie", w.id) }; playing = Play.Video(w, t?.url, io { lib.catOf(a.id, "movie", w.id) }) }
            else try {
                val eps = io { lib.episodes(a, lib.info(a, net, "series", w.parent), w.parent) }
                playEpisode(w.parent, w.title, w.art, eps, eps.firstOrNull { it.id == w.id } ?: return@launch say("That episode is no longer available"))
            } catch (e: java.io.IOException) { say(e.message ?: "Couldn't load that episode") }
        }
    }
    /** Films and episodes carry on from the saved place, looked up at the moment of playing: what the screen shows may not have loaded yet. */
    fun playMovie(t: Title, restart: Boolean = false) {
        val a = account ?: return
        scope.launch { val from = if (restart) 0 else io { lib.progress(a.id, "movie", t.id) }.place(); playing = Play.Video(Watched("movie", t.id, "", t.title, "", t.art, t.ext, from, 0), t.url, "*") }
    }
    fun playEpisode(series: String, title: String, art: String, eps: List<Episode>, ep: Episode, restart: Boolean = false) {
        val a = account ?: return
        val at = eps.indexOf(ep)
        scope.launch {
            val seen = io { lib.episodeProgress(a.id, series) }.associateBy { it.id }
            val all = eps.drop(at).map { Watched("episode", it.id, series, title, "S${it.season} E${it.number} · ${it.title}", art, it.ext, if (restart && it == ep) 0 else seen[it.id].place(), 0) to it.url }
            playing = Play.Video(all[0].first, all[0].second, io { lib.catOf(a.id, "series", series) }, all.drop(1))
        }
    }
    private fun Watched?.place() = if (this == null || done) 0 else pos
}
