package app.jciptv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jciptv.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Seconds to wait before each try at reconnecting. */
private val gaps = listOf(3, 5, 8, 12, 20, 30, 30, 30)
/** The same, when something is turned down before it ever played. */
private val firstGaps = listOf(2, 4, 8, 12)

@Composable fun PlayerScreen(play: Play) {
    val app = LocalApp.current; val a = app.account ?: return; val wide = LocalWide.current
    val engine = remember { app.platform.player(app.net) }
    DisposableEffect(Unit) { onDispose { engine.release() } }
    val st by engine.state.collectAsState(); val vpn by app.platform.vpn.collectAsState(); val blocked = remember(vpn) { app.blocked }
    val x = remember(a) { Xtream(a, app.net) }
    // Before the first thing plays: is someone else using the account?
    var cleared by remember { mutableStateOf(!app.shouldCheckScreens()) }; var taken by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (!cleared) { taken = app.screensTaken(); if (taken == null) cleared = true else app.platform.note("Not started: screens in use $taken") } }

    // ---- What to open, and what to try when it fails ----
    var quality by remember(play) { mutableStateOf(0) }           // which version of a channel
    var attempt by remember(play) { mutableStateOf(0) }           // goes up after each failure
    var again by remember(play) { mutableStateOf(0) }
    var tries by remember(play) { mutableStateOf(0) }             // failures since it last ran well
    var settled by remember(play) { mutableStateOf(false) }       // it has been running well
    var failed by remember(play) { mutableStateOf<String?>(null) }
    var why by remember(play) { mutableStateOf<String?>(null) }   // the last reason given
    var skipped by remember(play) { mutableStateOf(0L) }          // catch-up can only be re-opened on whole minutes
    val sources = remember(play, quality) { when (play) {
        is Play.Live -> { val n = play.channel.variants.size; val order = (0 until n).map { (it + quality) % n }; val v = play.channel.variants
            order.map { it to (v[it].url ?: x.live(v[it].id, false)) } + order.filter { v[it].url == null }.map { it to x.live(v[it].id, true) } + order.filter { v[it].url == null }.take(1).map { it to x.plain(v[it].id) } }   // every version first, then every version in the other format
        else -> emptyList() } }
    var ran by remember(play) { mutableStateOf(false) }           // it has played, so this connection and login were fine
    var waits by remember(play) { mutableStateOf(0) }             // how many times we've waited to reconnect
    var cutAt by remember(play) { mutableStateOf(0L) }            // when it was cut off; 0 while all is well
    var last by remember(play) { mutableStateOf(0L) }             // the last place shown, to carry on from
    var refused by remember(play) { mutableStateOf(false) }       // turned down by the provider, rather than broken
    fun way() = app.platform.vpn.value.let { v -> "VPN " + if (v.on) "on" + (if (v.place.isNotEmpty()) " through ${v.place}" else "") else if (v.aside) "leaves this app out" else "off" }
    /** One small question about the account tells "in use elsewhere" from "doesn't like this connection". */
    suspend fun refusal() {
        val gaveUp = cutAt > 0; cutAt = 0; refused = true; failed = "Your provider refused to play this. Checking why..."
        val user = if (a.isXtream) app.io { runCatching { x.signIn().obj("user") }.getOrNull() } else null
        val used = user?.text("active_cons")?.toIntOrNull() ?: 0; val most = user?.text("max_connections")?.toIntOrNull() ?: 0
        val v = app.platform.vpn.value; val good = app.lib.get("goodPlace")
        app.platform.note("${if (gaveUp) "Gave up reconnecting" else "Refused"}. Screens in use $used of $most, ${way()}, login ${if (user != null) "accepted" else "not checked"}")
        val then = if (app.platform.mouse) "It tries again by itself." else "Then come back and open this again."
        val where = if (good.isNotEmpty() && good != v.place) "connect to $good, which worked last time" else if (v.on) "disconnect and connect again, or pick another location" else "connect to any location"
        failed = (if (gaveUp) "This was playing, then your provider cut it off and refused every try since. " else "") + if (most in 1..used) "Your account is already playing on another screen, and your plan allows $most at a time. Stop it there, wait a minute, then try again."
            else if (v.aside) "Your VPN is connected, but it leaves JCIPTV out, so your provider sees your own connection. In Surfshark's settings, open Bypasser and turn it off, or take JCIPTV out of its list. Then reconnect and try again."
            else "Your login is ${if (user != null) "fine" else "saved"}, but your provider turned this down. ${if (gaveUp) "Wait a minute and try again first. If that fails, it may no longer accept" else "It most likely doesn't accept"} ${if (v.on) "this VPN connection" + (if (v.place.isNotEmpty()) " (${v.place})" else "") else "your connection without a VPN"}. In Surfshark, $where. $then"
    }
    fun load() { failed = null; refused = false; when (play) {
        is Play.Live -> engine.load(sources[attempt % sources.size].second, 0, true)
        is Play.CatchUp -> { val p = play.programme; val id = play.channel.variants[0].id; engine.load(x.catchUp(id, p.start + skipped / 1000, (((p.stop - p.start) - skipped / 1000) / 60 + 5).toInt()), 0, false) }
        is Play.Video -> engine.load(play.url ?: if (play.item.kind == "movie") x.movie(play.item.id, play.item.ext) else x.episode(play.item.id, play.item.ext), if (last > 0) last else play.item.pos, false)
    } }
    LaunchedEffect(play, quality, attempt, again, blocked, skipped, cleared) { if (blocked) engine.stop() else if (cleared) load() }
    LaunchedEffect(st.playing) { if (st.playing) while (true) { app.lastPlayed = nowSec(); delay(30_000) } }

    /** Opens the same thing again, where it left off. */
    fun reopen() { val m = if (play is Play.CatchUp) (skipped + last) / 60_000 * 60_000 else skipped; if (m != skipped) { last = 0; skipped = m } else again++ }
    val scope = rememberCoroutineScope()
    /**
     * It was playing and got cut off. The provider may refuse for a while, often because it still counts the connection that was lost,
     * so keep trying the same one with growing gaps: over two minutes in all, and never so fast that it looks like an attack.
     */
    suspend fun reconnect(): Boolean {
        if (!ran || waits >= gaps.size) return false
        delay(gaps[waits] * 1000L); waits++; tries = 0; reopen(); return true
    }
    /**
     * Turned down before it played. That is often over in seconds: the last film or channel, or a dropped VPN connection, can still count as a screen.
     * So ask a few more times, slowly, before saying so. The last tries use the channel's other versions, in case only this one is turned down.
     */
    var noes by remember(play) { mutableStateOf(0) }
    suspend fun askAgain(): Boolean {
        if (ran || noes >= firstGaps.size) return false
        if (noes == 0) app.platform.note("Refused at first, asking again. ${way()}")
        noes++; delay(firstGaps[noes - 1] * 1000L); if (noes > 2 && sources.size > 1) attempt++ else again++; return true
    }
    var checked by remember(play) { mutableStateOf(false) }
    fun cutOff() {
        if (cutAt == 0L) { cutAt = System.currentTimeMillis(); checked = false; val reason = st.error ?: if (st.ended) "the provider ended it" else "nothing more arrived"
        app.platform.note("Cut off: ${reason.substringBefore(". If nobody")}. ${way()}") }
        // The first refusal is the moment to see whether the lost connection still counts as a screen.
        if (!checked && a.isXtream && Net.refused(st.error)) { checked = true; scope.launch { val u = app.io { runCatching { x.signIn().obj("user") }.getOrNull() } ?: return@launch; app.platform.note("Refused while reconnecting. Screens in use ${u.text("active_cons")} of ${u.text("max_connections")}") } }
    }

    // Live channels: a dropped or stuck stream moves on to the next version by itself.
    val stuck = st.buffering && !blocked
    LaunchedEffect(st.error, st.ended, stuck, play, attempt, again) {
        // After "Try again" the last error is still on show for a moment; it isn't news.
        if (blocked || failed != null) return@LaunchedEffect
        if (st.error != null && engine.state.value.error == null) { if (engine.state.first { it.error != null || it.playing }.playing) return@LaunchedEffect }
        if (play is Play.Live) {
            st.error?.let { why = it }
            if (st.error == null && !st.ended) { if (!stuck) return@LaunchedEffect; engine.ready(); delay(12_000) }
            val no = Net.refused(st.error); if (ran) cutOff()
            if (settled) { settled = false; delay(800); again++ }   // it was fine a moment ago, so reconnect to the same one first
            else if (!no && tries + 1 < sources.size) { delay(300); tries++; attempt++ } else if (reconnect()) Unit else if (no) { if (!askAgain()) refusal() } else failed = "${play.channel.title}: ${why ?: "no picture arrived."}" + if (sources.size > 1) " Every version was tried." else ""
        } else if (st.error != null && ran) { cutOff(); if (reconnect()) Unit else if (Net.refused(st.error)) refusal() else { cutAt = 0; failed = st.error } }
        else if (Net.refused(st.error)) { if (!askAgain()) refusal() } else if (st.error != null) { if (attempt < 1) { delay(1200); attempt++ } else failed = st.error }
        else if (st.ended) { val next = (play as? Play.Video)?.queue?.firstOrNull(); app.playing = if (next != null && app.lib.flag("autoNext", true)) Play.Video(next.first, next.second, play.cat, play.queue.drop(1)) else null }
    }
    // Once a channel has run well for a while, forget earlier hiccups.
    LaunchedEffect(st.playing, play) { if (st.playing && play is Play.Live) { delay(4000); settled = true; tries = 0; app.act { app.lib.watched(a.id, Watched("live", play.channel.variants[0].id, "", play.channel.title, "", play.channel.art, "", 0, 0), play.channel.cat) } } }
    LaunchedEffect(st.playing, play) { if (st.playing) {
        if (cutAt > 0) { app.platform.note("Back after ${(System.currentTimeMillis() - cutAt + 500) / 1000} seconds. ${way()}"); cutAt = 0 }
        delay(4000); if (!ran) app.platform.note("Playing a ${if (play is Play.Live) "channel" else "video"}. ${way()}"); ran = true; noes = 0
        delay(26_000); waits = 0
    } }
    LaunchedEffect(st.pos, st.playing) { if (st.playing && play !is Play.Live && st.pos > 0) last = st.pos }
    LaunchedEffect(play) { if (play is Play.Live) app.ensureGuide(play.channel) }
    // Remember where it works, and have another go once the VPN has reconnected.
    LaunchedEffect(st.playing, play) { if (st.playing) { delay(4000); val v = app.platform.vpn.value; if (v.on && v.place.isNotEmpty() && v.place != app.lib.get("goodPlace")) app.act { app.lib.set("goodPlace", v.place) } } }
    LaunchedEffect(st.playing) { if (st.playing && refused) { refused = false; failed = null } }
    var dropped by remember(play) { mutableStateOf(false) }
    val trouble = refused || cutAt > 0
    LaunchedEffect(vpn.on, trouble) { if (!trouble) dropped = false else if (!vpn.on) dropped = true else if (dropped) { delay(2500); attempt = 0; tries = 0; waits = 0; noes = 0; why = null; again++ } }

    val pos = st.pos + skipped; val dur = if (play is Play.CatchUp) (play.programme.stop - play.programme.start) * 1000 else st.dur
    val lastPos by rememberUpdatedState(st.pos); val lastDur by rememberUpdatedState(st.dur)
    if (play is Play.Video) {
        val save = { leaving: Boolean -> if (lastDur > 0 && lastPos > 5000) { val w = play.item.copy(pos = lastPos, dur = lastDur); app.act { app.lib.watched(a.id, w, if (play.cat == "*") app.lib.catOf(a.id, "movie", w.id) else play.cat); if (leaving) app.lib.touch() } } }
        LaunchedEffect(play) { while (true) { delay(10_000); save(false) } }
        DisposableEffect(play) { onDispose { save(true) } }
    }

    // Films and episodes start with the subtitles picked last time. The list can take a moment to fill in.
    LaunchedEffect(play, st.playing) { if (st.playing && play is Play.Video) for (i in 0 until 8) {
        val want = app.lib.get("subs"); if (want.isEmpty()) break
        val t = engine.tracks().filter { !it.audio }
        if (want == "off") { if (t.any { it.selected }) engine.select(false, null) } else t.like(want)?.let { if (!it.selected) engine.select(false, it.id) }
        delay(500)
    } }

    // ---- Controls ----
    var shown by remember { mutableStateOf(true) }; var touched by remember { mutableStateOf(0) }; var picker by remember { mutableStateOf(false) }; var fill by remember { mutableStateOf(false) }; var speed by remember { mutableStateOf(1f) }
    val root = remember { FocusRequester() }; var rootFocused by remember { mutableStateOf(false) }; val full = app.platform.full
    if (!app.platform.isTv) LaunchedEffect(Unit) { delay(30); runCatching { root.requestFocus() } }
    val poke = { shown = true; touched++ }
    LaunchedEffect(shown, touched, st.playing, app.menu) { if (shown && st.playing && app.menu == null) { delay(5000); shown = false } }
    LaunchedEffect(play) { poke() }
    LaunchedEffect(shown, picker, app.menu) { if (!shown && !picker && app.menu == null) { delay(30); runCatching { root.requestFocus() } } }
    BackWhen(picker || (shown && app.platform.isTv && failed == null && st.playing)) { if (picker) picker = false else shown = false }
    fun seek(to: Long) { val t = to.coerceIn(0, dur.coerceAtLeast(0)); if (play is Play.CatchUp) {
        // Round in the direction asked for, so a short hop always moves.
        val m = if (t > pos) ((t + 59_999) / 60_000 * 60_000).coerceAtMost((dur - 60_000).coerceAtLeast(0)) else t / 60_000 * 60_000
        if (m == skipped) again++ else skipped = m
    } else engine.seekTo(t); poke() }
    fun zap(by: Int) { val p = play as? Play.Live ?: return; val i = p.list.indexOfFirst { it.id == p.channel.id }; if (p.list.size > 1) p.list[Math.floorMod(i + by, p.list.size)].let { app.lastId = it.id; app.playing = Play.Live(it, p.list) } }
    fun pause() { if (st.playing || st.buffering) engine.pause() else engine.play(); poke() }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(root).onFocusChanged { rootFocused = it.isFocused }.onPreviewKeyEvent { k ->
        if (k.type != KeyEventType.KeyDown || picker) return@onPreviewKeyEvent false
        val shown = shown && !(rootFocused && app.platform.mouse)   // at a keyboard, keys drive the player until you step into the buttons
        when (k.key) {
            Key.MediaPlayPause -> { pause(); true }
            Key.MediaPlay -> { engine.play(); poke(); true }
            Key.MediaPause -> { engine.pause(); poke(); true }
            Key.ChannelUp, Key.PageUp, Key.MediaNext -> { zap(1); true }
            Key.ChannelDown, Key.PageDown, Key.MediaPrevious -> { zap(-1); true }
            Key.MediaFastForward -> { seek(pos + 30_000); true }
            Key.MediaRewind -> { seek(pos - 30_000); true }
            Key.DirectionUp, Key.DirectionDown -> if (shown) { touched++; false } else { if (play is Play.Live) zap(if (k.key == Key.DirectionUp) 1 else -1) else poke(); true }
            Key.DirectionLeft, Key.DirectionRight -> if (shown) { touched++; false } else if (play is Play.Live) { if (k.key == Key.DirectionLeft) picker = true else poke(); true } else { seek(pos + if (k.key == Key.DirectionLeft) -10_000 else 10_000); true }
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar -> if (shown) { touched++; false } else { if (play !is Play.Live || app.platform.mouse) pause() else poke(); true }
            else -> false
        }
    }.focusable()
        .then(app.platform.noCursor?.takeIf { !shown && st.playing }?.let { Modifier.pointerHoverIcon(it) } ?: Modifier)
        .pointerInput(Unit) { awaitPointerEventScope { while (true) { val c = awaitPointerEvent(PointerEventPass.Initial).takeIf { it.type == PointerEventType.Move }?.changes?.firstOrNull(); if (c != null && c.type == PointerType.Mouse && c.position != c.previousPosition) poke() } } }
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = full?.let { f -> { _ -> f.value = !f.value } }) { if (picker) picker = false else if (shown) shown = false else poke() } }) {
        engine.Video(Modifier.fillMaxSize(), fill)

        if (blocked) Panel(if (vpn.aside) "Your VPN leaves JCIPTV out" else "Your VPN is off", if (vpn.aside) "Playback stopped so nothing leaves outside the VPN. In Surfshark's settings, open Bypasser and take JCIPTV out of its list." else "Playback stopped so nothing leaves outside the VPN. It carries on by itself once you're connected.", "Open Surfshark" to { app.platform.openSurfshark(); Unit }, "Go back" to { app.playing = null })
        else if (taken != null && !cleared) Panel("Another screen is using your account", "Your provider says $taken in use. If you watch here too, one of you may be cut off. If you've only just stopped watching on another device, give it a minute: the count can lag.", "Go back" to { app.playing = null }, "Watch here anyway" to { taken = null; cleared = true })
        else failed?.let { f -> if (refused) Panel("Your provider said no", f, "Try again" to { attempt = 0; tries = 0; waits = 0; noes = 0; why = null; again++ }, "Open Surfshark" to { if (!app.platform.openSurfshark()) app.say("Surfshark isn't installed on this device") }, "Go back" to { app.playing = null }) else Panel("This isn't playing", f, "Try again" to { attempt = 0; tries = 0; why = null; again++; failed = null }, if (play is Play.Live && play.list.size > 1) "Next channel" to { zap(1) } else "Go back" to { app.playing = null }) }
            ?: if (!cleared || cutAt > 0 || stuck || (noes > 0 && !st.playing) || (!st.playing && st.pos == 0L && st.error != null)) Column(Modifier.align(Alignment.Center).then(if (cutAt > 0) Modifier.clip(RoundedCorner).background(C.panel.copy(alpha = .9f)).padding(26.dp, 18.dp) else Modifier), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(color = C.gold); if (cutAt > 0) T("Reconnecting…", Modifier.padding(top = 12.dp), bold = true) else if (noes > 0) T("Your provider said no at first. Trying again…", Modifier.padding(top = 12.dp)) else if (tries > 0) T("Trying another version", Modifier.padding(top = 12.dp)) } else Unit

        // Lambdas, not ::seek and friends: references to local functions compare equal, so Compose would keep the first with its out-of-date values.
        if (shown && !app.small && !picker && !blocked && failed == null && taken == null) Controls(app, play, engine, st, pos, dur, wide, { seek(it) }, { zap(it) }, { pause() }, { picker = true }, fill, { fill = !fill }, speed, { speed = it; engine.speed(it) }, { quality = it; attempt = 0; tries = 0 }, if (sources.isEmpty()) quality else sources[attempt % sources.size].first)
        if (picker && play is Play.Live) Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().widthIn(max = 420.dp).fillMaxWidth(.92f).background(C.bg.copy(alpha = .95f)).safeDrawingPadding().padding(8.dp)) {
            val at = play.list.indexOfFirst { it.id == play.channel.id }.coerceAtLeast(0); val ls = rememberLazyListState((at - 3).coerceAtLeast(0))
            LazyColumn(state = ls) { itemsIndexed(play.list, { _, c -> c.id }) { i, c -> ChannelRow(c, { picker = false; app.lastId = c.id; app.playing = Play.Live(c, play.list) }, if (i == at) focusFirst("picker") else Modifier, { app.channelMenu(c, play.list) }, active = i == at) } }
        }
    }
}

@Composable private fun BoxScope.Panel(title: String, text: String, first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>, third: Pair<String, () -> Unit>? = null) = Column(Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 460.dp).clip(RoundedCorner).background(C.panel).padding(22.dp), Arrangement.spacedBy(12.dp)) {
    Head(title, size = 22.sp); T(text, color = C.soft, lines = 8)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Btn(first.first, first.second, focusFirst(title), main = true); Btn(second.first, second.second); third?.let { Btn(it.first, it.second) } }
}
private val RoundedCorner = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)

@Composable private fun BoxScope.Controls(app: AppState, play: Play, engine: PlayerEngine, st: PlayState, pos: Long, dur: Long, wide: Boolean, seek: (Long) -> Unit, zap: (Int) -> Unit, pause: () -> Unit, openList: () -> Unit,
                                          fill: Boolean, toggleFill: () -> Unit, speed: Float, setSpeed: (Float) -> Unit, setQuality: (Int) -> Unit, quality: Int) {
    val edge = if (wide) 36.dp else 16.dp
    val subs = { t: Track? -> if (play is Play.Video) app.act { app.lib.set("subs", t?.label ?: "off") }; engine.select(false, t?.id) }
    Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color(0xA6000000), .3f to Color.Transparent, .5f to Color.Transparent, 1f to Color(0xE6000000))))
    val channel = (play as? Play.Live)?.channel ?: (play as? Play.CatchUp)?.channel
    Row(Modifier.align(Alignment.TopStart).fillMaxWidth().safeDrawingPadding().padding(edge - 12.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(Icons.Rounded.ArrowBack, "Back", { app.playing = null })
        if (channel != null) { Spacer(Modifier.width(6.dp)); Logo(channel.art, channel.title) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Head((play as? Play.Video)?.item?.title ?: channel!!.title, size = 22.sp); T((play as? Play.Video)?.item?.sub ?: if (play is Play.CatchUp) "${play.programme.title}, ${dayTime(play.programme.start)}" else channel?.variants?.getOrNull(quality)?.quality.orEmpty() + if (st.height > 0) "  ${st.width}×${st.height}" else "", size = 13.sp, color = C.soft) }
        Btn(when { play is Play.Live -> "Exit channel"; play is Play.Video && play.item.kind == "movie" -> "Exit film"; else -> "Exit show" }, { app.playing = null }, icon = Icons.Rounded.Close)
    }
    Column(Modifier.align(Alignment.BottomStart).safeDrawingPadding().fillMaxWidth().padding(edge, 16.dp), Arrangement.spacedBy(8.dp)) {
        if (play is Play.Live) {
            val on = rememberNow(play.channel); val at by app.clock.collectAsState(); val now = on.firstOrNull()?.takeIf { it.start <= at }
            if (now != null) { T("On now, until ${time(now.stop)}", size = 13.sp, color = C.live, bold = true); Head(now.title, size = if (wide) 28.sp else 21.sp, lines = 2); if (wide && now.descr.isNotEmpty()) T(now.descr, Modifier.widthIn(max = 720.dp), color = C.soft, lines = 2); Bar(now.progress(at), Modifier.fillMaxWidth()) }
            on.firstOrNull { it.start > at }?.let { T("Next at ${time(it.start)}: ${it.title}", color = C.soft) }
        } else Timeline(pos, dur, seek)
        Strip(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            item { Press(pause, focusFirst("controls").size(56.dp), color = C.gold, focusColor = Color(0xFFFFD27A)) { androidx.compose.material3.Icon(if (st.playing || st.buffering) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (st.playing) "Pause" else "Play", Modifier.align(Alignment.Center).size(30.dp), C.onGold) } }
            if (play is Play.Live) {
                item { IconBtn(Icons.Rounded.KeyboardArrowDown, "Previous channel", { zap(-1) }) }; item { IconBtn(Icons.Rounded.KeyboardArrowUp, "Next channel", { zap(1) }) }; item { IconBtn(Icons.Rounded.FormatListBulleted, "Channel list", openList) }
                item { IconBtn(if (play.channel.fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Favourite", { app.star(play.channel); app.playing = play.copy(channel = play.channel.copy(fav = !play.channel.fav)) }, tint = if (play.channel.fav) C.gold else C.text) }
                if (play.channel.variants.size > 1) item { Btn(play.channel.variants[quality].quality ?: "Quality", { app.menu = Menu("Picture quality", items = play.channel.variants.mapIndexed { i, v -> MenuItem(v.quality ?: "Standard", v.name, i == quality) { setQuality(i) } }) }) }
                if (play.channel.archive > 0) item { IconBtn(Icons.Rounded.Replay, "Catch up", { app.catchUpMenu(play.channel) }) }
            } else { item { IconBtn(Icons.Rounded.Replay10, "Back 10 seconds", { seek(pos - 10_000) }) }; item { IconBtn(Icons.Rounded.Forward30, "Forward 30 seconds", { seek(pos + 30_000) }) }
                (play as? Play.Video)?.queue?.firstOrNull()?.let { n -> item { Btn("Next episode", { app.playing = Play.Video(n.first, n.second, play.cat, play.queue.drop(1)) }, icon = Icons.Rounded.SkipNext) } }
                item { Btn(if (speed == 1f) "Speed" else "${speed}×", { app.menu = Menu("Speed", items = listOf(.75f, 1f, 1.25f, 1.5f, 2f).map { s -> MenuItem(if (s == 1f) "Normal" else "$s×", on = s == speed) { setSpeed(s) } }) }) } }
            item { IconBtn(Icons.Rounded.Audiotrack, "Sound track", { val t = engine.tracks().handy(true); app.menu = Menu("Sound", if (t.isEmpty()) "There's only one sound track." else "", t.map { MenuItem(it.label, on = it.selected) { engine.select(true, it.id) } }.ifEmpty { listOf(MenuItem("OK") {}) }) }) }
            item { IconBtn(Icons.Rounded.Subtitles, "Subtitles", { val t = engine.tracks().handy(false); app.menu = Menu("Subtitles", if (t.isEmpty()) "This doesn't come with subtitles." else "", if (t.isEmpty()) listOf(MenuItem("OK") {}) else listOf(MenuItem("Off", on = t.none { it.selected }) { subs(null) }) + t.map { MenuItem(it.label, on = it.selected) { subs(it) } }) }) }
            item { IconBtn(Icons.Rounded.AspectRatio, if (fill) "Fit the whole picture" else "Fill the screen", toggleFill, tint = if (fill) C.gold else C.text) }
            app.platform.full?.let { f -> item { IconBtn(if (f.value) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (f.value) "Leave full screen" else "Full screen", { f.value = !f.value }) } }
            item { IconBtn(Icons.Rounded.Bedtime, "Sleep timer", { app.menu = Menu("Sleep timer", app.sleepAt?.let { "Stopping at ${time(it)}" } ?: "Stops playback after a while.", listOf(15, 30, 60, 90).map { m -> MenuItem("$m minutes") { app.sleepIn(m) } } + MenuItem("Off", on = app.sleepAt == null) { app.sleepIn(0) }) }, tint = if (app.sleepAt != null) C.gold else C.text) }
        }
    }
}

/** The one in use, then your own language, then the rest: films can come with dozens. */
private fun List<Track>.handy(audio: Boolean): List<Track> { val mine = java.util.Locale.getDefault().displayLanguage; return filter { it.audio == audio }.sortedBy { if (it.selected) 0 else if (it.label.startsWith(mine, true)) 1 else 2 } }

@Composable private fun Timeline(pos: Long, dur: Long, seek: (Long) -> Unit) {
    var focused by remember { mutableStateOf(false) }; var drag by remember { mutableStateOf<Float?>(null) }
    val p by rememberUpdatedState(pos); val d by rememberUpdatedState(dur); val go by rememberUpdatedState(seek)
    val at = drag ?: if (dur > 0) pos.toFloat() / dur else 0f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        T(length(drag?.let { (it * dur).toLong() } ?: pos), bold = true)
        Box(Modifier.weight(1f).height(36.dp).onFocusChanged { focused = it.isFocused }.onKeyEvent { k -> if (k.type != KeyEventType.KeyDown) false else when (k.key) { Key.DirectionLeft -> { go(p - 15_000); true }; Key.DirectionRight -> { go(p + 15_000); true }; else -> false } }.focusable()
            .pointerInput(Unit) { detectTapGestures { go((it.x / size.width * d).toLong()) } }
            .pointerInput(Unit) { detectHorizontalDragGestures({ drag = (it.x / size.width).coerceIn(0f, 1f) }, { drag?.let { f -> go((f * d).toLong()) }; drag = null }, { drag = null }) { c, _ -> drag = (c.position.x / size.width).coerceIn(0f, 1f) } }, Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(if (focused || drag != null) 10.dp else 5.dp).clip(round).background(Color(0x55FFFFFF))) { Box(Modifier.fillMaxHeight().fillMaxWidth(at.coerceIn(0f, 1f)).background(C.gold)) }
        }
        T(length(dur), color = C.soft)
    }
}
