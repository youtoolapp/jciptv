package app.jciptv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jciptv.core.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private val Screen.icon: ImageVector get() = when (this) {
    Screen.Home -> Icons.Rounded.Home; Screen.Live -> Icons.Rounded.LiveTv; Screen.Guide -> Icons.Rounded.CalendarViewDay; Screen.Movies -> Icons.Rounded.Movie
    Screen.Series -> Icons.Rounded.VideoLibrary; Screen.Search -> Icons.Rounded.Search; Screen.Matches -> Icons.Rounded.SportsSoccer; Screen.Tidy -> Icons.Rounded.AutoFixHigh; Screen.Settings -> Icons.Rounded.Settings
}

@Composable
fun JcApp(app: AppState) {
    MaterialTheme(darkColorScheme(primary = C.gold, background = C.bg, surface = C.panel)) {
        CompositionLocalProvider(LocalApp provides app, LocalFonts provides (app.platform.display to app.platform.body)) {
            BoxWithConstraints(Modifier.fillMaxSize().background(C.bg)) {
                val wide = maxWidth >= 720.dp
                CompositionLocalProvider(LocalWide provides wide) {
                    val saved = rememberSaveableStateHolder()
                    val a = app.account; val play = app.playing
                    when {
                        !app.ready -> {}
                        a == null || app.adding -> SignIn()
                        !a.tidied -> FirstTidy(a)
                        play != null -> PlayerScreen(play)
                        app.choosing -> FirstTidy(a)
                        else -> Shell(wide) {
                            val d = app.detail
                            if (d != null) key(d.kind + d.id) { Details(d) }
                            else saved.SaveableStateProvider("${a.id}${app.screen}") {
                                when (app.screen) {
                                    Screen.Home -> Home(); Screen.Live -> Live(); Screen.Guide -> Guide()
                                    Screen.Movies -> Browse("movie"); Screen.Series -> Browse("series")
                                    Screen.Search -> Search(); Screen.Matches -> MatchFinder(); Screen.Tidy -> Tidy(); Screen.Settings -> Settings()
                                }
                            }
                        }
                    }
                    app.message?.let { Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = if (wide) 28.dp else 84.dp, start = 20.dp, end = 20.dp).clip(round).background(C.text).padding(18.dp, 12.dp)) { T(it, color = C.bg, bold = true, lines = 3) } }
                    app.fetching?.let { f -> Column(Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(20.dp).width(260.dp).clip(round).background(C.raised).padding(16.dp, 12.dp)) { T("Downloading the update, ${(f * 100).toInt()}%", Modifier.padding(bottom = 8.dp), bold = true); Bar(f, Modifier.fillMaxWidth(), C.good) } }
                    app.menu?.let { m -> MenuSheet(m) { if (app.menu === m) app.menu = null } }
                    app.prompt?.let { p -> PromptSheet(p) { if (app.prompt === p) app.prompt = null } }
                }
            }
        }
    }
}

/** A signal wedge: three rising bars cut on the slant. */
@Composable fun Mark(size: Dp = 26.dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height; val b = w * .24f
    listOf(C.live, C.gold, C.good).forEachIndexed { i, c ->
        val x = i * (w - b) / 2; val top = h * (.58f - i * .26f)
        drawPath(Path().apply { moveTo(x, top + h * .12f); lineTo(x + b, top); lineTo(x + b, h); lineTo(x, h); close() }, c)
    }
}

@Composable private fun Shell(wide: Boolean, content: @Composable () -> Unit) {
    val app = LocalApp.current
    if (wide) Row(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.width(96.dp).fillMaxHeight().background(C.panel).padding(6.dp, 6.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Mark(22.dp); Spacer(Modifier.height(2.dp))
            Screen.entries.forEach { NavItem(it, app) }
            Spacer(Modifier.height(4.dp)); Status(app)
            Press({ app.leave() }, Modifier.fillMaxWidth(), color = Color.Transparent, pad = PaddingValues(4.dp)) { Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(22.dp), C.text); T("Exit", Modifier.padding(top = 1.dp), 12.sp, C.soft)
            } }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) { content() }
    } else Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark(22.dp); Spacer(Modifier.weight(1f))
            VpnBadge(app)
            for (s in listOf(Screen.Search, Screen.Matches, Screen.Tidy, Screen.Settings)) IconBtn(s.icon, s.label, { app.go(s) }, tint = if (app.screen == s) C.gold else C.text)
        }
        app.sync?.let { Bar(it.fraction ?: .08f, Modifier.fillMaxWidth(), C.good) }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        Row(Modifier.fillMaxWidth().background(C.panel).padding(4.dp), Arrangement.SpaceAround) { listOf(Screen.Home, Screen.Live, Screen.Guide, Screen.Movies, Screen.Series).forEach { NavItem(it, app, Modifier.weight(1f)) } }
    }
}

@Composable private fun NavItem(s: Screen, app: AppState, modifier: Modifier = Modifier) {
    val on = app.screen == s
    Press({ if (s == Screen.Search) app.search("all") else app.go(s) }, modifier.then(Modifier.fillMaxWidth()), color = if (on) C.raised else Color.Transparent, pad = PaddingValues(4.dp, if (LocalWide.current) 1.dp else 8.dp)) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(s.icon, null, Modifier.size(22.dp), if (on) C.gold else C.text)
            T(s.label, Modifier.padding(top = 1.dp), 12.sp, if (on) C.gold else C.soft, bold = on)
        }
    }
}

/** The whole of what a refresh shows: a small line and a few words, out of the way. */
@Composable private fun Status(app: AppState) {
    app.sync?.let { p ->
        Column(Modifier.padding(4.dp, 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Bar(p.fraction ?: .1f, Modifier.fillMaxWidth(), C.good)
            T(p.step, Modifier.padding(top = 6.dp), 11.sp, C.soft, lines = 3, align = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    VpnBadge(app)
    if (app.update != null && app.fetching == null) Press({ app.checkUpdate(true) }, color = Color.Transparent, pad = PaddingValues(4.dp)) { T("Update", size = 12.sp, color = C.gold, bold = true) }
}
@Composable private fun VpnBadge(app: AppState) {
    val v by app.platform.vpn.collectAsState()
    Press({ if (v.on || v.aside) app.go(Screen.Settings) else if (!app.platform.openSurfshark()) app.say("Surfshark isn't installed on this device") }, color = Color.Transparent, pad = PaddingValues(4.dp)) { Row(Modifier.padding(2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(if (v.on) Icons.Rounded.Shield else Icons.Rounded.GppBad, null, Modifier.size(16.dp), if (v.on) C.good else C.live)
        T(if (v.on) "VPN on" else if (v.aside) "Not in VPN" else "VPN off", size = 12.sp, color = if (v.on) C.good else C.live, bold = true)
    } }
}

// ---- Signing in ----

@Composable private fun SignIn() {
    val app = LocalApp.current; val wide = LocalWide.current; val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf("") }; var user by remember { mutableStateOf("") }; var pass by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    val go = { if (!busy) { busy = true; error = null; scope.launch { error = app.signIn(server, user, pass, name); busy = false } }; Unit }
    val tv = app.platform.isTv
    val link = remember { if (tv) runCatching { PhoneLink { f -> runBlocking(app.scope.coroutineContext.minusKey(kotlinx.coroutines.Job)) { app.signIn(f["server"].orEmpty(), f["user"].orEmpty(), f["pass"].orEmpty(), f["name"].orEmpty()) } } }.getOrNull() else null }
    DisposableEffect(Unit) { onDispose { link?.close() } }
    var typeHere by remember { mutableStateOf(false) }
    val linkText = runCatching { Parse.server(server) }.getOrNull()?.username != null

    val form: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(14.dp)) {
            Field(server, { server = it }, "Server address, or your full playlist link", focusFirst(enabled = link?.address == null), open = typeHere, hint = "http://example.com:8080", url = true)
            if (linkText) T("Your username and password are in that link, so you can go straight on.", size = 14.sp, color = C.good, lines = 2)
            else { Field(user, { user = it }, "Username"); Field(pass, { pass = it }, "Password", secret = true) }
            Field(name, { name = it }, "Name for this playlist (optional)", hint = "Home", last = true, done = go)
            error?.let { T(it, color = C.live, lines = 4) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn(if (busy) "Signing in…" else "Sign in", go, main = true)
                if (app.account != null) Btn("Cancel", { app.adding = false })
                if (app.blocked) Btn("Open Surfshark", { app.platform.openSurfshark() })
            }
            T("Your login is encrypted and stays on this device.", size = 13.sp, color = C.soft, lines = 2)
        }
    }
    val intro: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Mark(36.dp); Head("JCIPTV", Modifier.padding(start = 12.dp), 34.sp) }
            T("Sign in with the Xtream Codes details or M3U playlist link from your provider.", size = 17.sp, color = C.soft, lines = 4)
            link?.address?.let { url ->
                Head("Or use your phone", Modifier.padding(top = 8.dp), 20.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Qr(url, 132.dp); Column(Modifier.weight(1f)) { T("Scan this with your phone on the same Wi-Fi, or open:", color = C.soft, lines = 3); T(url.removePrefix("http://"), Modifier.padding(top = 6.dp), 18.sp, C.gold, true, 2) } }
                Btn("Type it with the remote instead", { typeHere = true }, focusFirst())
                T("If the page won't open and Surfshark is on, pause it on one device for a moment.", size = 13.sp, color = C.soft, lines = 2)
            }
        }
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.Center) {
        if (wide) Row(Modifier.padding(40.dp).widthIn(max = 1000.dp), Arrangement.spacedBy(56.dp), Alignment.CenterVertically) { intro(Modifier.weight(1f)); form(Modifier.weight(1f).verticalScroll(rememberScrollState())) }
        else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(22.dp), Arrangement.spacedBy(26.dp)) { intro(Modifier); form(Modifier) }
    }
}

@Composable private fun Qr(text: String, size: Dp) {
    val m = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0) }
    Canvas(Modifier.size(size).clip(round).background(C.text)) { val u = this.size.width / m.width; for (x in 0 until m.width) for (y in 0 until m.height) if (m[x, y]) drawRect(C.bg, Offset(x * u, y * u), Size(u + .5f, u + .5f)) }
}

// ---- First tidy: pick your countries, lose the rest ----

@Composable private fun FirstTidy(a: Account) {
    val app = LocalApp.current; val rev by app.lib.rev.collectAsState()
    val regions by produceState(emptyList<Library.RegionCount>(), rev) { value = app.io { app.lib.regions(a.id) } }
    BackWhen(app.choosing) { app.choosing = false }
    val picked = remember { mutableStateListOf<String>().apply { addAll(app.lib.kept(a.id).orEmpty() - "MULTI") } }; var adult by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(if (LocalWide.current) 40.dp else 20.dp), Arrangement.spacedBy(14.dp)) {
        Head("What do you actually watch?", size = 30.sp, lines = 2)
        if (regions.isEmpty()) {
            T(if (app.syncError != null) app.syncError!! else "Fetching your channels. Big playlists take a minute the first time; after this, updates happen in the background.", color = if (app.syncError != null) C.live else C.soft, lines = 4)
            app.sync?.let { T(it.step, color = C.gold); Bar(it.fraction ?: .15f, Modifier.width(260.dp)) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (app.sync == null) Btn("Try again", app::refresh, focusFirst(), main = true)
                Btn(if (app.sync == null) "Go to the app" else "Skip this", { app.finishTidy(null, false) })
            }
            return@Column
        }
        T("The rest disappears from channels, movies and series, and stays away when your playlist updates. Titles marked Multi are kept. Nothing is deleted, and you can change it any time in Tidy.", color = C.soft, lines = 4)
        Btn("English only", { app.finishTidy(Parse.english, adult) }, focusFirst(), main = picked.isEmpty())
        T("Or pick your own countries:", color = C.soft)
        LazyVerticalGrid(GridCells.Adaptive(170.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(regions.filter { it.code != "MULTI" }, key = { it.code }) { r ->
                val on = r.code in picked
                Press({ if (on) picked.remove(r.code) else picked.add(r.code) }, Modifier.fillMaxWidth(), color = if (on) C.raised else C.panel, pad = PaddingValues(14.dp, 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { T(r.name, size = 16.sp, bold = true, color = if (on) C.gold else C.text); T(if (r.channels > 0) "${count(r.channels)} channels" else "${count(r.total)} titles", size = 13.sp, color = C.soft) }
                        if (on) Icon(Icons.Rounded.Check, "Picked", tint = C.gold)
                    }
                }
            }
        }
        Press({ adult = !adult }, pad = PaddingValues(10.dp)) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Toggle(adult); T("Hide adult categories") } }
        Strip(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (picked.isNotEmpty()) item { Btn("Keep ${picked.size} and hide the rest", { app.finishTidy(picked.toSet(), adult) }, main = true) }
            item { Btn(if (a.tidied) "Leave it as it is" else "Keep everything", { app.finishTidy(null, false) }) }
        }
    }
}
