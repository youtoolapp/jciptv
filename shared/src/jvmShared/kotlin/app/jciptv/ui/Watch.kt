package app.jciptv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jciptv.core.*
import com.google.gson.JsonObject

@Composable fun <X> load(vararg keys: Any?, initial: X, block: AppState.(Account) -> X): X {
    val app = LocalApp.current; val rev by app.lib.rev.collectAsState(); val a = app.account ?: return initial
    return produceState(initial, a.id, rev, *keys) { value = app.io { app.block(a) } }.value
}

// ---- Home ----

private class HomeData(val resume: List<Watched> = emptyList(), val favs: List<Channel> = emptyList(), val recent: List<Channel> = emptyList(), val movies: List<Title> = emptyList(), val series: List<Title> = emptyList(), val favTitles: List<Title> = emptyList(), val loaded: Boolean = false)

@Composable fun Home() {
    val app = LocalApp.current; val wide = LocalWide.current
    val h = load(initial = HomeData()) { a -> HomeData(lib.continueWatching(a.id), lib.favouriteChannels(a.id), lib.recentChannels(a.id), lib.titles(a.id, "movie", null, Sort.Newest, 0, 24), lib.titles(a.id, "series", null, Sort.Newest, 0, 24), lib.favouriteTitles(a.id, "movie") + lib.favouriteTitles(a.id, "series"), true) }
    if (!h.loaded) return
    if (h.movies.isEmpty() && h.series.isEmpty() && h.favs.isEmpty() && h.recent.isEmpty() && h.resume.isEmpty()) {
        if (app.sync != null) return Empty("Fetching your playlist", "This runs in the background. Channels appear in Live TV as soon as they're ready.", "Open Live TV") { app.go(Screen.Live) }
        return Empty("Nothing here yet", app.syncError ?: "Your favourite channels and whatever you've been watching will be waiting here.", "Open Live TV") { app.go(Screen.Live) }
    }
    val edge = if (wide) 28.dp else 16.dp
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        item("hero") { Hero(h, edge) }
        if (h.resume.size > 1) shelf("Continue watching", edge) { items(h.resume.drop(1), { it.kind + it.id }) { w -> PosterCard(w.title, w.sub.ifEmpty { left(w) }, w.art, { app.resume(w) }, { resumeMenu(app, w) }, Modifier.width(138.dp), w.pos.toFloat() / w.dur.coerceAtLeast(1)) } }
        if (app.fixtures.isNotEmpty()) shelf("Your teams", edge) { items(app.fixtures) { MatchCard(it) } }
        if (h.favs.isNotEmpty()) shelf("Your channels", edge) { items(h.favs, { it.id }) { ChannelCard(it, h.favs) } }
        if (h.recent.isNotEmpty()) shelf("Recently watched channels", edge) { items(h.recent, { it.id }) { ChannelCard(it, h.recent) } }
        if (h.favTitles.isNotEmpty()) shelf("Your list", edge) { items(h.favTitles, { it.kind + it.id }) { TitleCard(it, Modifier.width(138.dp)) } }
        if (h.movies.isNotEmpty()) shelf("New movies", edge) { items(h.movies, { it.id }) { TitleCard(it, Modifier.width(138.dp)) } }
        if (h.series.isNotEmpty()) shelf("New and updated series", edge) { items(h.series, { it.id }) { TitleCard(it, Modifier.width(138.dp)) } }
    }
}
private fun left(w: Watched) = "${((w.dur - w.pos) / 60000).coerceAtLeast(1)} min left"
private fun resumeMenu(app: AppState, w: Watched) { app.menu = Menu(w.title, w.sub, listOf(MenuItem("Resume") { app.resume(w) }, MenuItem("Remove from this row") { app.account?.let { a -> app.act { app.lib.forget(a.id, w.kind, w.id) } } })) }
private fun LazyListScope.shelf(title: String, edge: androidx.compose.ui.unit.Dp, content: LazyListScope.() -> Unit) = item(title) {
    Column { Head(title, Modifier.padding(start = edge, bottom = 8.dp), 20.sp); Strip(contentPadding = PaddingValues(horizontal = edge - 4.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content) }
}

@Composable private fun Hero(h: HomeData, edge: androidx.compose.ui.unit.Dp) {
    val app = LocalApp.current
    val w = h.resume.firstOrNull(); val c = h.favs.firstOrNull() ?: h.recent.firstOrNull(); val t = h.movies.firstOrNull() ?: h.series.firstOrNull()
    val art = w?.art ?: if (c != null) c.art else t?.art.orEmpty()
    Box(Modifier.fillMaxWidth().height(250.dp).background(C.panel)) {
        if (w != null || c == null) Poster(art, "", Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.6f))
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(0f to C.bg, .45f to C.bg.copy(alpha = .92f), 1f to C.bg.copy(alpha = .25f)))); Box(Modifier.matchParentSize().background(fade()))
        Column(Modifier.align(Alignment.BottomStart).padding(edge, 16.dp).widthIn(max = 560.dp)) {
            if (w != null) {
                T("Pick up where you left off", color = C.gold, bold = true); Head(w.title, size = 34.sp, lines = 2); T(listOf(w.sub, left(w)).filter { it.isNotEmpty() }.joinToString(" · "), color = C.soft)
                Bar(w.pos.toFloat() / w.dur.coerceAtLeast(1), Modifier.padding(vertical = 10.dp).width(240.dp)); Btn("Resume", { app.resume(w) }, focusFirst(), Icons.Rounded.PlayArrow, true)
            } else if (c != null) {
                val on = rememberNow(c); val at by app.clock.collectAsState(); val now = on.firstOrNull()?.takeIf { it.start <= at }
                T("On now: ${c.title}", color = C.live, bold = true); Head(now?.title ?: c.title, size = 34.sp, lines = 2); now?.let { T("Until ${time(it.stop)}", color = C.soft); Bar(it.progress(at), Modifier.padding(vertical = 10.dp).width(240.dp)) } ?: Spacer(Modifier.height(12.dp))
                Btn("Watch", { app.playing = Play.Live(c, h.favs.ifEmpty { h.recent }) }, focusFirst(), Icons.Rounded.PlayArrow, true)
            } else if (t != null) { T("Just added", color = C.gold, bold = true); Head(t.title, size = 34.sp, lines = 2); Spacer(Modifier.height(12.dp)); Btn("Have a look", { app.detail = t }, focusFirst(), main = true) }
        }
    }
}

@Composable private fun ChannelCard(c: Channel, list: List<Channel>) {
    val app = LocalApp.current; val on = rememberNow(c); val at by app.clock.collectAsState(); val now = on.firstOrNull()?.takeIf { it.start <= at }
    Press({ app.playing = Play.Live(c, list) }, Modifier.width(212.dp), { app.channelMenu(c, list) }, color = C.panel, grow = true, pad = PaddingValues(12.dp)) {
        Column { Row(verticalAlignment = Alignment.CenterVertically) { Logo(c.art, c.title, 54.dp, 34.dp); T(c.title, Modifier.padding(start = 10.dp), bold = true) }
            T(now?.title ?: "No guide information", Modifier.padding(top = 10.dp, bottom = 6.dp), 14.sp, if (now == null) C.soft else C.text); Bar(now?.progress(at) ?: 0f, Modifier.fillMaxWidth()) }
    }
}
@Composable fun TitleCard(t: Title, modifier: Modifier = Modifier, onFocus: (() -> Unit)? = null) {
    val app = LocalApp.current
    PosterCard(t.title, listOfNotNull(t.year.takeIf { it > 0 }?.toString(), t.rating.takeIf { it > 0 }?.let { "★ %.1f".format(it) }, t.quality).joinToString(" · "), t.art, { app.lastId = t.id; app.detail = t }, {
        val a = app.account!!
        app.menu = Menu(t.title, items = listOf(MenuItem("Open") { app.detail = t }, MenuItem(if (t.fav) "Remove from your list" else "Add to your list") { app.star(t) }, MenuItem("Hide this") { app.act { app.lib.hideItems(a.id, t.kind, listOf(t.id), true) }; app.say("Hidden. Undo it in Tidy.") }))
    }, modifier)
}

// ---- Live TV ----

private const val FAV = "*fav"; private const val RECENT = "*recent"; private const val ALL = "*all"

@Composable private fun categoryOptions(kind: String, vararg extra: Pair<String, String>): List<Pair<String, String>> {
    val cats = load(kind, initial = emptyList<Category>()) { lib.categories(it.id, kind) }
    return remember(cats) { extra.toList() + cats.map { it.id to (if (it.region != null && Parse.regions[it.region] != it.title) "${it.region} · " else "") + it.title } }
}

/** Category list at the side on big screens, a scrolling strip on phones. */
@Composable private fun WithCategories(options: List<Pair<String, String>>, picked: String, pick: (String) -> Unit, header: @Composable () -> Unit, content: @Composable () -> Unit) {
    if (LocalWide.current) Row(Modifier.fillMaxSize()) {
        val st = rememberLazyListState()
        LazyColumn(Modifier.width(226.dp).fillMaxHeight().padding(start = 12.dp), st, contentPadding = PaddingValues(vertical = 16.dp)) {
            items(options, { it.first }) { (id, name) -> Press({ pick(id) }, Modifier.fillMaxWidth(), color = if (id == picked) C.raised else Color.Transparent, pad = PaddingValues(12.dp, 10.dp)) { T(name, color = if (id == picked) C.gold else C.text, bold = id == picked) } }
        }
        Column(Modifier.weight(1f).padding(12.dp, 12.dp, 12.dp)) { header(); content() }
    } else Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 12.dp)) { header() }
        val st = rememberLazyListState(options.indexOfFirst { it.first == picked }.coerceAtLeast(0))
        Strip(state = st, contentPadding = PaddingValues(12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(options, { it.first }) { (id, name) -> Chip(name, id == picked, { pick(id) }) } }
        Box(Modifier.padding(horizontal = 8.dp)) { content() }
    }
}

@Composable private fun Bar2(title: String, kind: String, extra: @Composable RowScope.() -> Unit = {}) {
    val app = LocalApp.current
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Head(title, Modifier.weight(1f).padding(start = 6.dp), 24.sp); extra(); IconBtn(Icons.Rounded.Search, "Search", { app.search(kind) }) }
}

@Composable fun Live() {
    val app = LocalApp.current
    val options = categoryOptions("live", FAV to "★ Favourites", RECENT to "Recent", ALL to "All channels")
    var picked by rememberSaveable { mutableStateOf("") }
    val hasFavs = load(initial = null as Boolean?) { lib.favouriteChannels(it.id).isNotEmpty() } ?: return
    val cat = picked.ifEmpty { if (hasFavs) FAV else options.getOrNull(3)?.first ?: ALL }
    val list = load(cat, initial = null as List<Channel>?) { a -> when (cat) { FAV -> lib.favouriteChannels(a.id); RECENT -> lib.recentChannels(a.id); ALL -> lib.channels(a.id); else -> lib.channels(a.id, cat) } }
    var over by remember { mutableStateOf<Channel?>(null) }
    WithCategories(options, cat, { picked = it }, { Bar2(options.firstOrNull { it.first == cat }?.second ?: "Live TV", "live") }) {
        if (list == null) return@WithCategories
        if (list.isEmpty()) return@WithCategories Empty(if (cat == FAV) "No favourites yet" else "No channels here", if (cat == FAV) "Hold OK on a channel (on a phone press and hold, on a PC right-click) and choose Add to favourites." else if (app.sync != null) "Your playlist is still loading in the background." else "Everything in this category is hidden. You can bring it back in Tidy.")
        BoxWithConstraints {
            val side = maxWidth > 560.dp; val panel = if (maxWidth > 800.dp) 300.dp else 236.dp
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val at = remember(cat, list.size) { list.indexOfFirst { it.id == app.lastId }.coerceAtLeast(0) }
                val st = key(cat) { rememberLazyListState((at - 2).coerceAtLeast(0)) }
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), st, contentPadding = PaddingValues(bottom = 20.dp)) {
                    itemsIndexed(list, { _, c -> c.id }) { i, c -> ChannelRow(c, { app.lastId = c.id; app.playing = Play.Live(c, list) }, if (i == at) focusFirst(cat) else Modifier, { app.channelMenu(c, list) }, { over = c }) }
                }
                if (side) (over?.let { o -> list.firstOrNull { it.id == o.id } } ?: list.getOrNull(at))?.let { ChannelPanel(it, Modifier.width(panel)) }
            }
        }
    }
}

@Composable private fun ChannelPanel(c: Channel, modifier: Modifier) {
    val app = LocalApp.current; val at by app.clock.collectAsState()
    LaunchedEffect(c.id) { kotlinx.coroutines.delay(700); app.ensureGuide(c) }
    val prog = load(c.id, at / 60, initial = emptyList<Programme>()) { lib.schedule(it.id, c.epg, at, at + 8 * 3600) }
    Column(modifier.fillMaxHeight().clip(round).background(C.panel).padding(16.dp), Arrangement.spacedBy(6.dp)) {
        Logo(c.art, c.title, 96.dp, 58.dp); Head(c.title, Modifier.padding(top = 6.dp), 22.sp, lines = 2)
        T(listOfNotNull(c.region?.let { Parse.regions[it] }, c.variants.mapNotNull { it.quality }.distinct().joinToString(", ").ifEmpty { null }, if (c.archive > 0) "${c.archive} days of catch-up" else null).joinToString(" · "), size = 13.sp, color = C.soft, lines = 2)
        val now = prog.firstOrNull()?.takeIf { it.start <= at }
        if (now != null) { T("On now, until ${time(now.stop)}", Modifier.padding(top = 10.dp), 13.sp, C.live, true); T(now.title, size = 17.sp, bold = true, lines = 2); Bar(now.progress(at), Modifier.fillMaxWidth()); T(now.descr, size = 13.sp, color = C.soft, lines = 5) }
        else T("Your provider hasn't sent guide information for this channel.", Modifier.padding(top = 10.dp), color = C.soft, lines = 3)
        prog.filter { it !== now }.take(5).forEach { Row(Modifier.padding(top = 4.dp)) { T(time(it.start), Modifier.width(52.dp), 13.sp, C.gold); T(it.title, size = 14.sp) } }
        Spacer(Modifier.weight(1f)); T(if (app.platform.isTv) "Hold OK for more options" else "Right-click or hold for more options", size = 12.sp, color = C.soft, lines = 2)
    }
}

// ---- TV guide ----

@Composable fun Guide() {
    val app = LocalApp.current; val wide = LocalWide.current; val at by app.clock.collectAsState()
    val options = categoryOptions("live", FAV to "★ Favourites", RECENT to "Recent")
    var picked by rememberSaveable { mutableStateOf("") }; var shift by rememberSaveable { mutableStateOf(0) }
    val hasFavs = load(initial = null as Boolean?) { lib.favouriteChannels(it.id).isNotEmpty() } ?: return
    val cat = picked.ifEmpty { if (hasFavs) FAV else options.getOrNull(2)?.first ?: RECENT }
    val span = if (wide) 9000L else 5400L; val from = at / 1800 * 1800 + shift * 1800L; val to = from + span
    val list = load(cat, initial = null as List<Channel>?) { a -> when (cat) { FAV -> lib.favouriteChannels(a.id); RECENT -> lib.recentChannels(a.id); else -> lib.channels(a.id, cat) } } ?: return
    Column(Modifier.fillMaxSize().padding(if (wide) 16.dp else 8.dp)) {
        Bar2("Guide", "live") {
            IconBtn(Icons.Rounded.ChevronLeft, "Earlier", { shift -= 2 }); if (shift != 0) Chip("Now", false, { shift = 0 }); IconBtn(Icons.Rounded.ChevronRight, "Later", { shift += 2 })
            Chip(options.firstOrNull { it.first == cat }?.second ?: "Category", true, { app.menu = Menu("Show in the guide", items = options.map { (id, n) -> MenuItem(n, on = id == cat) { picked = id } }) }, Modifier.widthIn(max = if (wide) 260.dp else 130.dp))
        }
        if (list.isEmpty()) return@Column Empty("No channels here", "Pick another category above, or star some channels to build your own guide.")
        val label = if (wide) 190.dp else 92.dp
        Row(Modifier.padding(vertical = 6.dp)) { Spacer(Modifier.width(label)); for (i in 0 until (span / 1800).toInt()) T(dayTime(from + i * 1800), Modifier.weight(1f).padding(start = 6.dp), 13.sp, C.soft, true) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            itemsIndexed(list, { _, c -> c.id }) { i, c ->
                val progs = load(c.id, from, to, initial = null as List<Programme>?) { lib.schedule(it.id, c.epg, from, to) }
                Row(Modifier.height(62.dp)) {
                    Row(Modifier.width(label).fillMaxHeight().padding(end = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { if (wide) Logo(c.art, c.title, 46.dp, 30.dp); T(c.title, size = if (wide) 14.sp else 12.sp, bold = true, lines = 2) }
                    val cells = buildList { var t = from
                        for (p in progs.orEmpty()) { val s = maxOf(p.start, t); val e = minOf(p.stop, to); if (e <= s) continue; if (s > t) add(Triple(t, s, null)); add(Triple(s, e, p)); t = e }
                        if (t < to) add(Triple(t, to, null)) }
                    val nowCell = cells.indexOfFirst { at >= it.first && at < it.second }.coerceAtLeast(0)
                    cells.forEachIndexed { n, (s, e, p) ->
                        val live = p != null && p.start <= at && p.stop > at
                        Press({ press(app, c, list, p, at) }, (if (i == 0 && n == nowCell && progs != null) focusFirst(cat) else Modifier).weight((e - s).toFloat()).fillMaxHeight().padding(end = 3.dp).onPreviewKeyEvent { k ->
                            if (k.type != KeyEventType.KeyDown) false else if (k.key == Key.DirectionRight && n == cells.lastIndex) { shift += 1; true } else if (k.key == Key.DirectionLeft && n == 0 && shift > -144 && s > at - 3 * 86400 && shift != 0) { shift -= 1; true } else false
                        }, { app.channelMenu(c, list) }, color = if (live) C.raised else C.panel, focusColor = C.line, pad = PaddingValues(10.dp, 8.dp)) {
                            Column { T(p?.title ?: if (progs == null) "" else "No information", size = 14.sp, color = if (p == null || p.stop <= at) C.soft else C.text, bold = live)
                                if (p != null && e - s >= 1500) if (live) Bar(p.progress(at), Modifier.padding(top = 8.dp).fillMaxWidth(), C.live) else T(time(p.start) + if (p.stop <= at && c.archive > 0) "  ↺" else "", size = 12.sp, color = C.soft) }
                        }
                    }
                }
            }
        }
    }
}
private fun press(app: AppState, c: Channel, list: List<Channel>, p: Programme?, now: Long) {
    if (p == null || (p.start <= now && p.stop > now)) { app.lastId = c.id; app.playing = Play.Live(c, list); return }
    app.menu = Menu(p.title, "${c.title}, ${dayTime(p.start)} to ${time(p.stop)}\n${p.descr}", buildList {
        if (p.stop <= now && c.archive > 0 && p.start > now - c.archive * 86400L) add(MenuItem("Watch from the start") { app.playing = Play.CatchUp(c, p) })
        add(MenuItem("Watch ${c.title} live") { app.playing = Play.Live(c, list) })
    })
}

// ---- Movies and series ----

@Composable fun Browse(kind: String) {
    val app = LocalApp.current; val name = if (kind == "movie") "Movies" else "Series"; val rev by app.lib.rev.collectAsState(); val a = app.account ?: return
    val options = categoryOptions(kind, ALL to "All ${name.lowercase()}", FAV to "★ Your list")
    var cat by rememberSaveable { mutableStateOf(ALL) }; var sort by rememberSaveable { mutableStateOf(Sort.Newest) }
    val items = remember(cat, sort) { mutableStateListOf<Title>() }; var done by remember(cat, sort) { mutableStateOf(false) }; var loaded by remember(cat, sort) { mutableStateOf(false) }
    val st = key(cat, sort) { rememberLazyGridState() }
    suspend fun page(offset: Int, n: Int) = app.io { if (cat == FAV) if (offset == 0) app.lib.favouriteTitles(a.id, kind) else emptyList() else app.lib.titles(a.id, kind, cat.takeIf { it != ALL }, sort, offset, n) }
    // A background refresh updates what's on screen without moving it.
    LaunchedEffect(cat, sort, rev) { val n = maxOf(items.size, st.firstVisibleItemIndex + 90); val got = page(0, n); if (got != items.toList()) { items.clear(); items.addAll(got) }; done = got.size < n; loaded = true }
    val near by remember(items, st) { derivedStateOf { (st.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > items.size - 40 } }
    LaunchedEffect(near, items.size, done, loaded) { if (near && !done && loaded) { val got = page(items.size, 120); val have = items.mapTo(HashSet()) { it.id }; items.addAll(got.filter { it.id !in have }); if (got.size < 120) done = true } }
    WithCategories(options, cat, { cat = it }, { Bar2(options.firstOrNull { it.first == cat }?.second ?: name, kind) { if (cat != FAV) Chip(sort.label, false, { app.menu = Menu("Sort by", items = Sort.entries.map { s -> MenuItem(s.label, on = s == sort) { sort = s } }) }) } }) {
        if (loaded && items.isEmpty()) return@WithCategories Empty(if (cat == FAV) "Your list is empty" else "Nothing here", if (cat == FAV) "Open a title and choose Add to your list." else if (app.sync != null) "Still loading in the background." else "Everything here is hidden, or your provider has no ${name.lowercase()}.", if (cat == FAV || app.sync != null) null else "Open Tidy") { app.go(Screen.Tidy) }
        val focusAt = remember(cat, sort, loaded) { items.indexOfFirst { it.id == app.lastId }.coerceAtLeast(0) }
        LazyVerticalGrid(GridCells.Adaptive(if (LocalWide.current) 138.dp else 106.dp), Modifier.fillMaxSize(), st, contentPadding = PaddingValues(4.dp, 4.dp, 4.dp, 24.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(items, { _, t -> t.id }) { i, t -> TitleCard(t, if (i == focusAt) focusFirst(cat) else Modifier) }
        }
    }
}

@Composable fun Details(t0: Title) {
    val app = LocalApp.current; val wide = LocalWide.current; val a = app.account ?: return
    val t = load(t0.id, initial = t0) { lib.title(it.id, t0.kind, t0.id) ?: t0 }
    var error by remember { mutableStateOf<String?>(null) }
    val info by produceState(null as JsonObject?, t0.id) { value = try { app.io { app.lib.info(a, app.net, t0.kind, t0.id) } } catch (e: java.io.IOException) { error = e.message; JsonObject() } }
    val i = info?.obj("info") ?: JsonObject()
    val eps = load(info, initial = emptyList<Episode>()) { if (t0.kind == "series" && info != null) lib.episodes(it, info!!, t0.id) else emptyList() }
    val seen = load(t0.id, initial = emptyList<Watched>()) { if (t0.kind == "series") lib.episodeProgress(it.id, t0.id) else listOfNotNull(lib.progress(it.id, "movie", t0.id)) }
    var season by rememberSaveable { mutableStateOf(-1) }
    val last = seen.firstOrNull(); val lastEp = eps.indexOfFirst { it.id == last?.id }
    val next = if (lastEp < 0) eps.firstOrNull() else if (last!!.done) eps.getOrNull(lastEp + 1) ?: eps[lastEp] else eps[lastEp]
    val shown = if (season >= 0) season else next?.season ?: 1
    val play = { restart: Boolean ->
        if (t.kind == "movie") app.playMovie(t, restart) else next?.let { app.playEpisode(t.id, t.title, t.art, eps, it, restart) }; Unit
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(Modifier.fillMaxWidth().background(C.panel)) {
                Poster(t.art, "", Modifier.matchParentSize()); Box(Modifier.matchParentSize().background(C.bg.copy(alpha = .86f))); Box(Modifier.matchParentSize().background(fade()))
                Row(Modifier.padding(if (wide) 28.dp else 16.dp), Arrangement.spacedBy(if (wide) 28.dp else 16.dp)) {
                    Poster(t.art, t.title, Modifier.width(if (wide) 190.dp else 112.dp).aspectRatio(2 / 3f))
                    Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                        Head(t.title, size = if (wide) 36.sp else 24.sp, lines = 3)
                        val mins = ((i.text("duration_secs").toDoubleOrNull() ?: 0.0) / 60).toInt()
                        T(listOfNotNull(t.year.takeIf { it > 0 }?.toString(), t.rating.takeIf { it > 0 }?.let { "★ %.1f".format(it) }, mins.takeIf { it > 0 }?.let { "$it min" }, t.quality, i.text("genre").ifEmpty { null }).joinToString(" · "), color = C.gold, lines = 2)
                        if (wide) About(i)
                        error?.let { T(it, color = C.live, lines = 3) }
                        if (wide) Buttons(app, t, last, next, play)
                    }
                }
            }
        }
        if (!wide) item { Column(Modifier.padding(16.dp, 4.dp), Arrangement.spacedBy(12.dp)) { Buttons(app, t, last, next, play); About(i) } }
        if (t.kind == "series") {
            item { Strip(contentPadding = PaddingValues(if (wide) 28.dp else 16.dp, 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(eps.map { it.season }.distinct()) { s -> Chip("Season $s", s == shown, { season = s }) } } }
            if (info != null && eps.isEmpty() && error == null) item { T("Your provider hasn't listed any episodes.", Modifier.padding(28.dp), color = C.soft) }
            items(eps.filter { it.season == shown }, { it.id }) { e ->
                val w = seen.firstOrNull { it.id == e.id }
                Press({ app.playEpisode(t.id, t.title, t.art, eps, e) }, Modifier.fillMaxWidth().padding(horizontal = if (wide) 20.dp else 8.dp), { app.menu = Menu(e.title, items = listOfNotNull(MenuItem(if (w.part) "Resume at ${length(w!!.pos)}" else "Play") { app.playEpisode(t.id, t.title, t.art, eps, e) }, if (w.part) MenuItem("Play from the start") { app.playEpisode(t.id, t.title, t.art, eps, e, true) } else null, MenuItem(if (w?.done == true) "Mark as not watched" else "Mark as watched") {
                    app.act { if (w?.done == true) app.lib.forget(a.id, "episode", e.id) else { app.lib.watched(a.id, Watched("episode", e.id, t.id, t.title, "S${e.season} E${e.number} · ${e.title}", t.art, e.ext, 0, 0, true), app.lib.catOf(a.id, "series", t.id)); app.lib.touch() } } })) }, pad = PaddingValues(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(if (wide) 150.dp else 112.dp).aspectRatio(16 / 9f)) { Poster(e.art.ifEmpty { t.art }, "", Modifier.fillMaxSize()); if (w != null && !w.done && w.dur > 0) Bar(w.pos.toFloat() / w.dur, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp)) }
                        Column(Modifier.weight(1f)) { T("${e.number}. ${e.title}", size = 16.sp, bold = true, color = if (w?.done == true) C.soft else C.text); T(listOfNotNull(e.mins.takeIf { it > 0 }?.let { "$it min" }, if (w?.done == true) "Watched" else null).joinToString(" · "), size = 12.sp, color = C.soft); if (e.descr.isNotEmpty()) T(e.descr, size = 13.sp, color = C.soft, lines = 2) }
                    }
                }
            }
        }
    }
}
@Composable private fun About(i: JsonObject) { T(i.text("plot").ifEmpty { i.text("description") }, color = C.text, lines = 6); i.text("cast").ifEmpty { null }?.let { T("With $it", size = 13.sp, color = C.soft, lines = 2) }; i.text("director").ifEmpty { null }?.let { T("Directed by $it", size = 13.sp, color = C.soft) } }
/** Part way through, and far enough in to be worth offering the start instead. */
private val Watched?.part get() = this != null && !done && pos > 30000
@Composable private fun Buttons(app: AppState, t: Title, last: Watched?, next: Episode?, play: (Boolean) -> Unit) = Strip(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    val w = if (t.kind == "movie") last else last?.takeIf { it.id == next?.id }; val part = w.part
    item { Btn(if (part) "Resume ${if (next != null) "S${next.season} E${next.number} " else ""}at ${length(w!!.pos)}" else if (next != null) "Play S${next.season} E${next.number}" else "Play", { play(false) }, focusFirst(), Icons.Rounded.PlayArrow, true) }
    if (part) item { Btn("From the start", { play(true) }) }
    item { Btn(if (t.fav) "On your list" else "Add to your list", { app.star(t) }, icon = if (t.fav) Icons.Rounded.Check else Icons.Rounded.Add) }
}
