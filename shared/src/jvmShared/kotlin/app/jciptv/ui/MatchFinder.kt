package app.jciptv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jciptv.core.*
import kotlinx.coroutines.delay

/** Type a team, see every channel showing its games, and be reminded. */
@Composable fun MatchFinder() {
    val app = LocalApp.current; val a = app.account ?: return; val edge = if (LocalWide.current) 24.dp else 12.dp
    var text by rememberSaveable { mutableStateOf("") }; val rev by app.lib.rev.collectAsState(); val teams = remember(rev) { app.lib.teams() }
    val asked = text.trim()
    val found by produceState(null as Pair<List<Match>, List<Channel>>?, asked, app.sync == null) { value = null; if (asked.length > 1) { delay(300); value = app.io { app.lib.matches(a.id, asked) to app.lib.search(a.id, asked, false).channels.take(8) } } }
    // With a remote, Down goes to Follow or your first team rather than skipping past them to the wider rows below.
    val next = remember { FocusRequester() }; val has = asked.length > 1 || teams.isNotEmpty()
    Column(Modifier.fillMaxSize()) {
        Field(text, { text = it }, "", focusFirst().focusProperties { if (has) down = next }.padding(edge, 14.dp, edge, 8.dp), hint = "A team or competition, such as Sunderland", last = true)
        Strip(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val known = teams.any { it.equals(asked, true) }
            if (asked.length > 1) item("follow") { Btn(if (known) "Stop following $asked" else "Follow $asked", { app.follow(asked, !known) }, Modifier.focusRequester(next)) }
            itemsIndexed(teams, { _, t -> t }) { i, t -> Chip(t, t.equals(asked, true), { text = if (t.equals(asked, true)) "" else t }, if (i == 0 && asked.length < 2) Modifier.focusRequester(next) else Modifier) }
        }
        if (asked.length < 2) {
            if (app.fixtures.isEmpty()) return@Column Empty(if (teams.isEmpty()) "Find a match" else "Nothing listed yet", if (teams.isEmpty()) "Type a team to see its games, with start times and every channel showing them. Follow it and its games appear on Home too." else "None of your teams' games are in your provider's TV guide at the moment. Guides usually cover the next few days.")
            LazyColumn(contentPadding = PaddingValues(edge - 4.dp, 12.dp)) { item { Head("Your teams", Modifier.padding(6.dp, 6.dp), 19.sp) }; items(app.fixtures) { MatchRow(it) } }
            return@Column
        }
        val (games, named) = found ?: return@Column T("Looking through the guide...", Modifier.padding(edge, 20.dp), color = C.soft)
        if (games.isEmpty() && named.isEmpty()) return@Column Empty("No games found for “$asked”", "This looks at your provider's TV guide for the channels you show. Guides usually cover the next few days, so try again nearer the time.")
        LazyColumn(contentPadding = PaddingValues(edge - 4.dp, 12.dp)) {
            fun title(t: String) = item(t) { Head(t, Modifier.padding(6.dp, 14.dp, 0.dp, 6.dp), 19.sp) }
            val (extra, main) = games.partition { it.extra }
            if (main.isNotEmpty()) { title("Games"); items(main) { MatchRow(it) } }
            if (named.isNotEmpty()) { title("Channels with that name"); items(named, { "c" + it.id }) { c -> ChannelRow(c, { app.playing = Play.Live(c, named) }, onHold = { app.channelMenu(c, named) }) } }
            if (extra.isNotEmpty()) { title("Highlights and other programmes"); items(extra) { MatchRow(it) } }
        }
    }
}

private fun Match.on(now: Long) = start <= now && stop > now
private fun Match.whenText(now: Long) = (if (on(now)) "On now, until ${time(stop)}" else "Starts ${dayTime(start)}") + (kickOff?.let { ", kick-off $it" } ?: "")

@Composable private fun MatchRow(m: Match) {
    val app = LocalApp.current; val now by app.clock.collectAsState(); val rev by app.lib.rev.collectAsState(); val set = remember(rev, m) { app.reminded(m) != null }
    Press({ app.matchMenu(m) }, Modifier.fillMaxWidth(), pad = PaddingValues(10.dp, 9.dp)) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        m.channels.firstOrNull()?.let { Logo(it.art, it.title) }
        Column(Modifier.weight(1f)) { T(m.name, size = 16.sp, bold = true); T(m.whenText(now), size = 14.sp, color = if (m.on(now)) C.live else C.gold); T(m.channels.joinToString(", ") { it.title }, size = 13.sp, color = C.soft) }
        if (set) T("Reminder set", size = 12.sp, color = C.good, bold = true)
    } }
}
@Composable fun MatchCard(m: Match) {
    val app = LocalApp.current; val now by app.clock.collectAsState()
    Press({ app.matchMenu(m) }, Modifier.width(280.dp), color = C.panel, grow = true, pad = PaddingValues(14.dp)) { Column { T(m.name, size = 16.sp, bold = true); T(m.whenText(now), Modifier.padding(top = 6.dp), 13.sp, if (m.on(now)) C.live else C.gold); T(m.channels.joinToString(", ") { it.title }, size = 13.sp, color = C.soft) } }
}

fun AppState.matchMenu(m: Match) {
    val now = nowSec(); val set = reminded(m)
    menu = Menu(m.name, m.whenText(now), buildList {
        if (m.on(now)) m.channels.forEach { c -> add(MenuItem("Watch on ${c.title}", c.quality.orEmpty()) { playing = Play.Live(c, m.channels) }) }
        else if (set != null) add(MenuItem("Cancel the reminder") { unremind(set) })
        else if (m.channels.size == 1) add(MenuItem("Remind me", m.channels[0].title) { remind(m, m.channels[0]) })
        else add(MenuItem("Remind me", "Pick a channel") { menu = Menu("Which channel?", m.name, m.channels.map { c -> MenuItem(c.title, c.quality.orEmpty()) { remind(m, c) } }) })
        if (!m.on(now)) m.channels.take(8).forEach { c -> add(MenuItem("Watch ${c.title} now") { playing = Play.Live(c, m.channels) }) }
        if (isEmpty()) add(MenuItem("OK") {})
    })
}
