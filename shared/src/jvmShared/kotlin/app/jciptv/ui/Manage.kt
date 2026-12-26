package app.jciptv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jciptv.core.*
import kotlinx.coroutines.delay

// ---- Search ----

@Composable fun Search() {
    val app = LocalApp.current; val wide = LocalWide.current; val edge = if (wide) 24.dp else 12.dp
    var text by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable { mutableStateOf<String?>(null) }; var hd by rememberSaveable { mutableStateOf(false) }; var hidden by rememberSaveable { mutableStateOf(false) }
    val regions = load(initial = emptyList<Library.RegionCount>()) { lib.regions(it.id) }
    val recent = load(initial = emptyList<String>()) { lib.get("searches").split('\n').filter { it.isNotEmpty() } }
    val rev by app.lib.rev.collectAsState(); val a = app.account ?: return
    val found by produceState(null as Library.Found?, text, region, hd, hidden, rev) { if (text.isBlank()) value = null else { delay(180); value = app.io { app.lib.search(a.id, text, hidden, region, hd) } } }
    val remember = { if (text.isNotBlank() && recent.firstOrNull() != text.trim()) app.act { app.lib.set("searches", (listOf(text.trim()) + recent.filter { it != text.trim() }).take(10).joinToString("\n")) } }
    val kind = app.searchKind
    Column(Modifier.fillMaxSize()) {
        Field(text, { text = it }, "", focusFirst(enabled = text.isNotEmpty()).padding(edge, 14.dp, edge, 8.dp), open = text.isEmpty(), hint = "Channels, films, series, or what's on", last = true, done = remember)
        Strip(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("all" to "Everything", "live" to "Channels", "movie" to "Movies", "series" to "Series", "tv" to "On TV now and later")) { (k, n) -> Chip(n, kind == k, { app.searchKind = k }) }
            item { Chip(region?.let { Parse.regions[it] } ?: "Any country", region != null, { app.menu = Menu("Country", items = listOf(MenuItem("Any country", on = region == null) { region = null }) + regions.map { r -> MenuItem(r.name, count(r.total), region == r.code) { region = r.code } }) }) }
            item { Chip("HD or better", hd, { hd = !hd }) }
            item { Chip("Include hidden", hidden, { hidden = !hidden }) }
        }
        val f = found
        if (f == null) { if (recent.isNotEmpty() && text.isBlank()) Column(Modifier.padding(edge, 20.dp)) { Head("Recent searches", Modifier.padding(bottom = 8.dp), 18.sp); recent.forEach { r -> Press({ text = r }, Modifier.fillMaxWidth(), pad = PaddingValues(10.dp)) { T(r) } } }; return@Column }
        fun on(k: String) = kind == "all" || kind == k
        val nothing = !(on("live") && f.channels.isNotEmpty() || on("movie") && f.movies.isNotEmpty() || on("series") && f.series.isNotEmpty() || on("tv") && f.onTv.isNotEmpty())
        if (nothing) return@Column Empty("Nothing found for “${text.trim()}”", if (hidden) "Try fewer words, or take off a filter." else "It might be in something you've hidden.", if (hidden) null else "Look in hidden too") { hidden = true }
        val at by app.clock.collectAsState()
        LazyColumn(contentPadding = PaddingValues(edge - 4.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            fun title(t: String) = item(t) { Head(t, Modifier.padding(6.dp, 14.dp, 0.dp, 6.dp), 19.sp) }
            if (on("live") && f.channels.isNotEmpty()) { title("Channels"); items(if (kind == "live") f.channels else f.channels.take(6), { "c" + it.id }) { c -> ChannelRow(c, { remember(); app.playing = Play.Live(c, f.channels) }, onHold = { app.channelMenu(c, f.channels) }) }
                if (kind != "live" && f.channels.size > 6) item { Btn("All ${f.channels.size} channels", { app.searchKind = "live" }) } }
            if (on("tv") && f.onTv.isNotEmpty()) { title("On TV"); items(if (kind == "tv") f.onTv else f.onTv.take(5)) { (c, p) ->
                val live = p.start <= at
                Press({ remember(); if (live) app.playing = Play.Live(c, listOf(c)) else app.menu = Menu(p.title, "${c.title}, ${dayTime(p.start)} to ${time(p.stop)}\n${p.descr}", listOf(MenuItem("Watch ${c.title} now") { app.playing = Play.Live(c, listOf(c)) })) }, Modifier.fillMaxWidth(), pad = PaddingValues(10.dp, 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Logo(c.art, c.title); Column { T(p.title, size = 16.sp, bold = true); T((if (live) "On now, until ${time(p.stop)}" else dayTime(p.start)) + " · " + c.title, size = 13.sp, color = if (live) C.live else C.soft) } }
                } } }
            for ((k, name, list) in listOf(Triple("movie", "Movies", f.movies), Triple("series", "Series", f.series))) if (on(k) && list.isNotEmpty()) {
                title(name)
                if (kind == k) items(list.chunked(if (wide) 6 else 3)) { row -> Row { row.forEach { t -> TitleCard(t, Modifier.weight(1f)) }; repeat((if (wide) 6 else 3) - row.size) { Spacer(Modifier.weight(1f)) } } }
                else item("r$k") { Strip { items(list, { it.id }) { TitleCard(it, Modifier.width(if (wide) 138.dp else 112.dp)) } } }
            }
        }
    }
}

// ---- Tidy ----

private enum class Show(val label: String) { All("All"), On("Showing"), Off("Hidden"), New("New"), Never("Never watched") }

@Composable fun Tidy() {
    val app = LocalApp.current; val wide = LocalWide.current; val a = app.account ?: return
    var kind by rememberSaveable { mutableStateOf("live") }; var show by rememberSaveable { mutableStateOf(Show.All) }; var find by rememberSaveable { mutableStateOf("") }; var region by rememberSaveable { mutableStateOf<String?>(null) }
    var inside by remember { mutableStateOf<Category?>(null) }; var moving by remember { mutableStateOf<String?>(null) }
    val cats = load(kind, initial = null as List<Category>?) { lib.categories(it.id, kind, all = true) } ?: return
    val totals = load(kind, initial = Library.Totals(0, 0)) { lib.totals(it.id, kind) }
    val canUndo by app.lib.canUndo.collectAsState()
    BackWhen(inside != null || moving != null) { if (moving != null) moving = null else inside = null }
    inside?.let { return TidyInside(a, kind, it) { inside = null } }

    val what = if (kind == "live") "channels" else if (kind == "movie") "movies" else "series"
    val list = cats.filter { c -> (show == Show.All || show == Show.On && !c.hidden || show == Show.Off && c.hidden || show == Show.New && c.isNew || show == Show.Never && !c.watched && !c.hidden) && (region == null || c.region == region) && (find.isBlank() || find.trim().lowercase() in c.name.lowercase() || find.trim().lowercase() in c.title.lowercase()) }
    val regions = cats.mapNotNull { it.region }.distinct().sortedBy { Parse.regions[it] }
    fun move(id: String, by: Int) { val ids = cats.map { it.id }.toMutableList(); val i = ids.indexOf(id); val vis = list.map { it.id }; val other = vis.getOrNull(vis.indexOf(id) + by) ?: return; ids.removeAt(i); ids.add(ids.indexOf(other) + if (by > 0) 1 else 0, id); app.act { app.lib.orderCategories(a.id, kind, ids) } }

    Column(Modifier.fillMaxSize().padding(if (wide) 20.dp else 12.dp, 12.dp, if (wide) 20.dp else 12.dp, 0.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Head("Tidy", size = 26.sp); T("Showing ${count(totals.shown)} of ${count(totals.all)} $what", color = C.soft) }
            Btn("Countries and languages", { app.choosing = true }); Spacer(Modifier.width(8.dp))
            if (canUndo) Btn("Undo", { app.act { app.lib.undo() } }, icon = Icons.Rounded.Undo)
        }
        Strip(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("live" to "Channels", "movie" to "Movies", "series" to "Series")) { (k, n) -> Chip(n, kind == k, { kind = k; region = null }, if (k == kind) focusFirst() else Modifier) }
            item { Spacer(Modifier.width(10.dp)) }
            items(Show.entries.filter { it != Show.New || cats.any { c -> c.isNew } }) { s -> Chip(if (s == Show.New) "New (${cats.count { it.isNew }})" else s.label, show == s, { show = s }) }
            item { Chip(region?.let { Parse.regions[it] } ?: "Country", region != null, { app.menu = Menu("Country", items = listOf(MenuItem("Any country", on = region == null) { region = null }) + regions.map { r -> MenuItem(Parse.regions[r] ?: r, on = r == region) { region = r } }) }) }
        }
        val bulk: @Composable () -> Unit = { Strip(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Btn("Hide these ${list.size}", { app.act { app.lib.hideCategories(a.id, kind, list.map { it.id }, true) } }) }
            item { Btn("Show these ${list.size}", { app.act { app.lib.hideCategories(a.id, kind, list.map { it.id }, false) } }) }
            item { Btn("Keep only these", { val ids = list.map { it.id }.toSet(); app.act { app.lib.keepOnly(a.id, kind, ids) } }) }
        } }
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Field(find, { find = it }, "", Modifier.width(260.dp), hint = "Find, for example sports", last = true); if (list.isNotEmpty() && list.size < cats.size) bulk() }
        else { Field(find, { find = it }, "", hint = "Find, for example sports", last = true); if (list.isNotEmpty() && list.size < cats.size) bulk() }
        if (moving != null) T(if (app.platform.isTv) "Press up or down to move it, then OK when it's in the right place." else "Use the arrows to move it, then tap Done.", color = C.gold, lines = 2)
        if (list.isEmpty()) return@Column Empty(if (cats.isEmpty()) "Nothing to tidy yet" else "No categories match", if (cats.isEmpty()) "Your playlist is still loading, or your provider has none of these." else "Try another filter.")
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(list, { it.id }) { c ->
                val mv = moving == c.id
                val toggle = { app.act { app.lib.hideCategories(a.id, kind, listOf(c.id), !c.hidden) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Press({ if (mv) moving = null else toggle() }, Modifier.weight(1f).onPreviewKeyEvent { k -> if (!mv || k.key != Key.DirectionUp && k.key != Key.DirectionDown) false else { if (k.type == KeyEventType.KeyDown) move(c.id, if (k.key == Key.DirectionUp) -1 else 1); true } }, {
                        app.menu = Menu(c.title, c.name, listOf(
                            MenuItem(if (c.hidden) "Show it" else "Hide it") { toggle() }, MenuItem("See what's inside", count(c.count)) { inside = c },
                            MenuItem("Keep only this") { app.act { app.lib.keepOnly(a.id, kind, setOf(c.id)) } }, MenuItem("Move") { moving = c.id },
                            MenuItem("Move to the top") { app.act { app.lib.orderCategories(a.id, kind, listOf(c.id) + cats.map { it.id }.filter { it != c.id }) } },
                            MenuItem("Rename") { app.prompt = Prompt("Rename category", c.title) { n -> app.act { app.lib.renameCategory(a.id, kind, c.id, n) } } }))
                    }, color = if (mv) C.raised else androidx.compose.ui.graphics.Color.Transparent, pad = PaddingValues(12.dp, 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Toggle(!c.hidden)
                            T(c.title, Modifier.weight(1f), 16.sp, if (c.hidden) C.soft else C.text, bold = !c.hidden)
                            if (c.isNew) T("New", size = 12.sp, color = C.good, bold = true); c.region?.let { T(if (wide) Parse.regions[it] ?: it else it, size = 13.sp, color = C.soft) }; T(count(c.count), Modifier.widthIn(min = 44.dp), 13.sp, C.soft)
                        }
                    }
                    if (mv && !app.platform.isTv) { IconBtn(Icons.Rounded.KeyboardArrowUp, "Move up", { move(c.id, -1) }); IconBtn(Icons.Rounded.KeyboardArrowDown, "Move down", { move(c.id, 1) }); Btn("Done", { moving = null }) }
                    else IconBtn(Icons.Rounded.ChevronRight, "See what's inside", { inside = c }, tint = C.soft)
                }
            }
        }
    }
}

/** One category opened up, to keep or hide things one by one. */
@Composable private fun TidyInside(a: Account, kind: String, c: Category, close: () -> Unit) {
    val app = LocalApp.current; val wide = LocalWide.current; val canUndo by app.lib.canUndo.collectAsState(); var find by remember { mutableStateOf("") }
    data class Item(val id: String, val name: String, val hidden: Boolean)
    val items = load(c.id, initial = null as List<Item>?) { if (kind == "live") lib.tidyChannels(it.id, c.id).map { x -> Item(x.id, x.variants[0].name, x.hidden) } else lib.titles(it.id, kind, c.id, Sort.Name, 0, 5000, true).map { x -> Item(x.id, x.title, x.hidden) } } ?: return
    val list = items.filter { find.isBlank() || find.trim().lowercase() in it.name.lowercase() }
    Column(Modifier.fillMaxSize().padding(if (wide) 20.dp else 12.dp, 12.dp, if (wide) 20.dp else 12.dp, 0.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { IconBtn(Icons.Rounded.ArrowBack, "Back", close); Column(Modifier.weight(1f)) { Head(c.title, size = 24.sp); T("Showing ${count(items.count { !it.hidden })} of ${count(items.size)}", color = C.soft) }; if (canUndo) Btn("Undo", { app.act { app.lib.undo() } }, icon = Icons.Rounded.Undo) }
        Field(find, { find = it }, "", if (wide) Modifier.width(320.dp) else Modifier, hint = "Find in this category", last = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn("Hide ${if (find.isBlank()) "all" else "these"}", { app.act { app.lib.hideItems(a.id, kind, list.map { it.id }, true) } }); Btn("Show ${if (find.isBlank()) "all" else "these"}", { app.act { app.lib.hideItems(a.id, kind, list.map { it.id }, false) } }) }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) { items(list, { it.id }) { x ->
            fun to(i: Int) = app.act { app.lib.orderItems(a.id, kind, items.map { it.id }.toMutableList().apply { val from = indexOf(x.id); removeAt(from); add(i.coerceIn(0, size), x.id) }) }
            Press({ app.act { app.lib.hideItems(a.id, kind, listOf(x.id), !x.hidden) } }, (if (x === list.first()) focusFirst() else Modifier).fillMaxWidth(), {
                val i = items.indexOf(x)
                app.menu = Menu(x.name, items = listOfNotNull(MenuItem("Rename") { app.prompt = Prompt("Rename", x.name) { n -> app.act { app.lib.renameItem(a.id, kind, x.id, n) } } }) + if (kind != "live") emptyList() else listOf(MenuItem("Move to the top") { to(0) }, MenuItem("Move up") { to(i - 1) }, MenuItem("Move down") { to(i + 1) }))
            }, pad = PaddingValues(12.dp, 10.dp)) { Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) { Toggle(!x.hidden); T(x.name, size = 16.sp, color = if (x.hidden) C.soft else C.text) } }
        } }
    }
}

@Composable fun BackWhen(active: Boolean, back: () -> Unit) {
    val app = LocalApp.current; val latest by rememberUpdatedState(back)
    if (active) DisposableEffect(Unit) { val h = { latest(); true }; app.backHandlers.add(h); onDispose { app.backHandlers.remove(h) } }
}

// ---- Settings ----

@Composable private fun Setting(name: String, text: String, value: String? = null, on: Boolean? = null, modifier: Modifier = Modifier, click: () -> Unit) = Press(click, modifier.fillMaxWidth(), pad = PaddingValues(14.dp, 12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) { Column(Modifier.weight(1f)) { T(name, size = 16.sp, bold = true); if (text.isNotEmpty()) T(text, size = 13.sp, color = C.soft, lines = 3) }; value?.let { T(it, color = C.gold, bold = true) }; on?.let { Toggle(it) } }
}

@Composable fun Settings() {
    val app = LocalApp.current; val rev by app.lib.rev.collectAsState(); val vpn by app.platform.vpn.collectAsState(); val a = app.account ?: return; val lib = app.lib
    fun pick(title: String, key: String, now: String, options: List<Pair<String, String>>) { app.menu = Menu(title, items = options.map { (v, n) -> MenuItem(n, on = v == now) { app.act { lib.set(key, v) } } }) }
    fun flip(key: String, d: Boolean = false) = app.act { lib.set(key, !lib.flag(key, d)) }
    key(rev) { }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(if (LocalWide.current) 20.dp else 8.dp, 14.dp)) {
        fun head(t: String) = item(t) { Head(t, Modifier.padding(14.dp, 20.dp, 0.dp, 6.dp), 20.sp, C.gold) }
        item { Head("Settings", Modifier.padding(14.dp, 0.dp), 26.sp) }
        item { Setting("Exit JCIPTV", "Stops anything playing and closes the app.") { app.leave() } }
        head("Playlists")
        items(app.accounts, { it.id }) { x ->
            val bits = listOfNotNull(if (x.isXtream) "Xtream Codes" else "M3U playlist", x.expires.takeIf { it > 0 }?.let { "until ${date(it)}" }, x.maxConnections.takeIf { it > 0 }?.let { if (it == 1) "1 screen at a time" else "$it screens at a time" })
            Setting(x.name, bits.joinToString(" · "), if (x.id == a.id) "In use" else null) { app.menu = Menu(x.name, items = listOf(MenuItem("Use this playlist", on = x.id == a.id) { app.switchTo(x) }, MenuItem("Remove it") { app.menu = Menu("Remove ${x.name}?", "This deletes its login, tidying, favourites and history from this device. Your subscription isn't affected.", listOf(MenuItem("Keep it") {}, MenuItem("Remove") { app.remove(x) })) })) }
        }
        item { Setting("Add another playlist", "") { app.adding = true } }
        item { Setting("Refresh now", app.sync?.step ?: app.syncError ?: if (a.lastSync > 0) "Last done ${date(a.lastSync)}, ${time(a.lastSync)}. Carry on watching while it runs." else "Carry on watching while it runs.", modifier = focusFirst()) { app.refresh() } }
        val every = lib.get("every", "12")
        item { Setting("Refresh by itself", "Happens in the background and only changes what's different.", mapOf("6" to "Every 6 hours", "12" to "Every 12 hours", "24" to "Daily", "0" to "Off")[every]) { pick("Refresh by itself", "every", every, listOf("6" to "Every 6 hours", "12" to "Every 12 hours", "24" to "Daily", "0" to "Off")) } }
        head("VPN")
        item { Setting(if (vpn.on) if (vpn.surfshark) "Surfshark is on" else "A VPN is on" else if (vpn.aside) "Your VPN leaves JCIPTV out" else "No VPN is on", if (vpn.on) vpn.place.ifEmpty { "Connected" } else if (vpn.aside) "It is connected, but JCIPTV isn't going through it. In Surfshark's settings, open Bypasser and turn it off, or take JCIPTV out of its list. Then reconnect." else "Open Surfshark and connect, then come back.", if (vpn.on) null else "Open") { if (!app.platform.openSurfshark()) app.say("Surfshark isn't installed on this device") } }
        if (app.platform.mouse) item { Setting("Open Surfshark with JCIPTV", "Starts Surfshark if no VPN is on. Turn on auto-connect in Surfshark and it connects by itself.", on = lib.flag("openVpn")) { flip("openVpn") } }
        item { Setting("Only connect through a VPN", "Lists, pictures and video all stop if the VPN drops, and carry on when it's back. Turn on Surfshark's own kill switch too for the strongest protection.", on = lib.flag("guard")) { flip("guard") } }
        head("Channels")
        item { Setting("Combine duplicates", "The same channel in SD, HD and 4K becomes one. If one version stops working, the next takes over.", on = lib.flag("merge", true)) { flip("merge", true) } }
        val q = lib.get("quality", "99"); val qs = listOf("99" to "Best available", "4" to "Up to Full HD", "3" to "Up to HD", "1" to "SD, uses least data")
        item { Setting("Picture quality to start with", "", qs.toMap()[q]) { pick("Picture quality to start with", "quality", q, qs) } }
        item { Setting("Hide new categories", "When your provider adds a category, keep it out of sight until you've checked it in Tidy.", on = lib.flag("hideNew")) { flip("hideNew") } }
        head("Watching")
        val called = lib.get("playerName", "")
        item { Setting("Player name", "What your provider sees when you play something. Some only accept names they know, so change this if everything is refused.", called.ifBlank { "Automatic" }) {
            app.menu = Menu("Player name", items = listOf(
                MenuItem("Automatic", app.platform.playerName.substringBefore(' '), on = called.isBlank()) { app.act { lib.set("playerName", "") } },
                MenuItem("JCIPTV", on = called == Net.UA) { app.act { lib.set("playerName", Net.UA) } },
                MenuItem("Type a name", "If your provider gave you one") { app.prompt = Prompt("Player name", called) { n -> app.act { lib.set("playerName", n.filter { it in ' '..'~' }.trim()) } } }))
        } }
        item { Setting("Warn when your account is in use", "Before playing, checks whether another device has taken your last screen.", on = lib.flag("screens", true)) { flip("screens", true) } }
        item { Setting("Play the next episode", "", on = lib.flag("autoNext", true)) { flip("autoNext", true) } }
        item { Setting("Playback record", "What happened when something was cut off or refused. It holds no logins, addresses or channel names.") {
            val story = app.platform.journal.story(20)
            app.menu = Menu("Playback record", if (story.isEmpty()) "Nothing yet. It fills in as you watch." else "Newest first.", story.map { (at, what) -> MenuItem(what, at) {} }.ifEmpty { listOf(MenuItem("OK") {}) })
        } }
        head("Use the same setup on every device")
        item { Setting("Copy to other devices", "Shows a code for your other devices on the same Wi-Fi.") { app.share() } }
        item { Setting("Copy from another device", "Type the code it shows. This device then matches it: tidying, favourites, names and teams.") { app.copyFrom() } }
        item { Setting("Copy my setup as text", "Copies your tidying, favourites and names as text to send to another device. Your login isn't included.") { app.act { val t = lib.export(a.id); app.platform.copy(t); app.say("Copied") } } }
        item { Setting("Paste a setup", "Replaces matching choices on this device with the copied ones.") { val t = app.platform.pasted(); if (t.isBlank()) app.say("Copy a setup first") else app.act { lib.import(a.id, t); app.say("Setup applied") } } }
        head("About")
        item { Setting("JCIPTV ${app.platform.version}", app.update?.let { "Version ${it.version} is ready to install." } ?: "Looks for new versions by itself. Press to look now.", if (app.update != null) "Update" else null) { app.checkUpdate(true) } }
        item { T("JCIPTV plays playlists you already have. It comes with no channels of its own, no ads and no tracking.", Modifier.padding(14.dp, 22.dp), 13.sp, C.soft, lines = 3) }
    }
}
