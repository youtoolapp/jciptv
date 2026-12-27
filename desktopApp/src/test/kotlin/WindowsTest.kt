import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import app.jciptv.Journal
import app.jciptv.VlcEngine
import app.jciptv.WindowsPlatform
import app.jciptv.core.Net
import app.jciptv.core.Updates
import app.jciptv.core.nowSec
import app.jciptv.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.URI
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*

/** Runs the real app off-screen against the pretend provider (node scripts/mock-server.mjs). Skipped when that isn't running. */
@OptIn(ExperimentalTestApi::class)
class WindowsTest {
    // Set this late and Java calls this computer ::1, which once left VLC unable to reach the relay.
    init { System.setProperty("java.net.preferIPv4Stack", "true") }
    private val host = "http://127.0.0.1:8099"
    private fun ask(path: String) = runCatching { URI(host + path).toURL().readText() }.getOrNull()
    private val provider = ask("/_broken/0") != null
    private val shots = System.getProperty("jciptv.shots")?.let { File(it).apply { mkdirs() } }

    private fun wait(what: String, seconds: Int = 20, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { if (System.currentTimeMillis() > end) fail("Timed out: $what"); Thread.sleep(50) }
    }

    @Test fun tunnelNames() {
        assertTrue(WindowsPlatform.isTunnel("SurfsharkWireGuard Tunnel", false)); assertTrue(WindowsPlatform.isTunnel("TAP-Surfshark Windows Adapter V9", true))
        assertFalse(WindowsPlatform.isTunnel("Intel(R) Wi-Fi 6 AX201 160MHz", true)); assertFalse(WindowsPlatform.isTunnel("Realtek PCIe GbE Family Controller", true))
        assertFalse(WindowsPlatform.isTunnel("Generic Mobile Broadband Adapter", false))
    }

    @Test fun loginIsEncrypted() {
        System.setProperty("jciptv.data", Files.createTempDirectory("jciptv-vault").toString())
        val v = WindowsPlatform().vault; val s = v.lock("secret word")
        assertFalse("secret" in s); assertEquals("secret word", v.unlock(s)); assertEquals("", v.unlock("AAAA"))
    }

    @Test fun videoEngine() {
        if (!provider) return
        var allowed = true
        var name = WindowsPlatform().playerName
        val record = Files.createTempFile("jciptv", ".log").toFile()
        val e = VlcEngine(Net({ name }) { allowed }, Journal(record))
        try {
            e.load("$host/movie/demo/demo/1.mkv", 120_000, false)
            wait("film plays") { e.state.value.let { it.playing && it.pos > 120_000 } }
            assertEquals(1280, e.state.value.width); assertTrue(e.state.value.dur > 590_000)
            val t = e.tracks(); println("tracks: ${t.map { it.label }}")
            assertEquals(2, t.count { it.audio }); assertEquals(1, t.count { !it.audio })
            e.select(true, t.filter { it.audio }[1].id); wait("sound track changes") { e.tracks().filter { it.audio }[1].selected }
            val sub = t.first { !it.audio }.id
            e.select(false, sub); wait("subtitles on") { e.tracks().any { !it.audio && it.selected } }
            e.select(false, null); wait("subtitles off") { e.tracks().none { !it.audio && it.selected } }
            e.seekTo(400_000); wait("seek") { e.state.value.let { it.playing && it.pos in 399_000..420_000 } }
            e.pause(); wait("pause") { !e.state.value.playing && !e.state.value.buffering }
            e.play(); wait("play again") { e.state.value.playing }
            e.seekTo(597_000); wait("reaches the end") { e.state.value.ended }
            e.load("$host/movie/demo/nobody/1.mkv", 0, false); wait("refusal explained") { e.state.value.error?.contains("refused") == true }
            e.load("$host/live/demo/demo/1000.ts", 0, true); wait("live plays") { e.state.value.playing }
            // Some providers turn away players they don't know.
            ask("/_broken/4")
            try {
                e.load("$host/live/demo/demo/1002.ts", 0, true); wait("accepted as VLC") { e.state.value.playing }
                name = Net.UA; e.load("$host/live/demo/demo/1003.ts", 0, true); wait("turned away otherwise") { e.state.value.error?.contains("player name") == true }
                val words = record.readLines().last { "provider's words" in it }; assertTrue("Player not allowed" in words, words)
                for (s in listOf("demo", "10.1", "secret", "http:")) assertFalse(s in words, words)
            } finally { ask("/_broken/0") }
            // The guard must cover video too: nothing may reach the provider once it says no.
            allowed = false; e.load("$host/live/demo/demo/1001.ts", 0, true); wait("guard stops video") { e.state.value.error?.contains("VPN") == true }
        } finally { e.release() }
    }

    @Test fun wholeApp() = runDesktopComposeUiTest(1280, 800) {
        if (!provider) return@runDesktopComposeUiTest
        System.setProperty("jciptv.data", Files.createTempDirectory("jciptv-app").toString())
        val app = runBlocking(Dispatchers.Main) { AppState(WindowsPlatform()) }
        setContent { JcApp(app) }
        var n = 0
        fun shot(name: String) { shots?.let { ImageIO.write(captureToImage().toAwtImage(), "png", File(it, "${++n}-$name.png")) } }
        fun see(text: String, ms: Long = 40_000) = waitUntil("see $text", ms) { onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty() }
        fun tap(text: String) { see(text); onAllNodes(hasText(text) or hasContentDescription(text)).onFirst().performMouseInput { click() } }

        see("Sign in"); shot("signin")
        onAllNodes(hasSetTextAction())[0].performTextInput("$host/get.php?username=demo&password=demo&type=m3u_plus")
        tap("Sign in"); see("United Kingdom"); shot("countries")
        onAllNodes(hasText("United Kingdom")).onFirst().performClick()
        waitUntil("step", 15_000) { onAllNodes(hasText("Keep 1", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasText("Keep 1", substring = true)).onFirst().performClick()
        see("Lantern 1"); waitUntil("refresh ends", 120_000) { app.sync == null }; shot("live")

        tap("Lantern 2"); waitUntil("channel plays", 20_000) { app.playing is Play.Live }; Thread.sleep(2500)
        // Moving the mouse brings the controls back. (The test clock runs fast, so they hide again almost at once.)
        var x = 300f; fun nudge() { x = if (x > 900) 300f else x + 7; onRoot().performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(x, 300f)) } }
        fun controls() = waitUntil("controls appear", 20_000) { nudge(); onAllNodes(hasContentDescription("Pause")).fetchSemanticsNodes().isNotEmpty() }
        controls(); shot("channel")
        // The picture really moves: look at the middle of the screen, where no controls are.
        fun middle() = captureToImage().toAwtImage().getRGB(200, 150, 800, 350, null, 0, 800).contentHashCode()
        val first = middle(); waitUntil("the picture moves", 20_000) { Thread.sleep(100); middle() != first }; controls(); shot("moving")
        controls(); tap("Full screen"); waitUntil("step", 15_000) { app.platform.full!!.value }
        val was = (app.playing as Play.Live).channel.title
        waitUntil("controls hide", 15_000) { onAllNodes(hasContentDescription("Full screen") or hasContentDescription("Leave full screen")).fetchSemanticsNodes().isEmpty() }
        onRoot().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionUp) }
        waitUntil("up arrow changes channel", 15_000) { (app.playing as Play.Live).channel.title != was }
        // The way out hides with the other controls, comes back with the mouse, and leaves full screen too.
        try { controls() } catch (e: Throwable) { shot("stuck"); println("STUCK " + onAllNodes(hasClickAction() or hasText("", substring = true)).fetchSemanticsNodes().map { it.config.toString().take(160) }); println(File(System.getProperty("jciptv.data"), "playback.log").readText().takeLast(1500)); throw e }; shot("exit"); controls(); tap("Exit channel"); waitUntil("channel closes", 15_000) { app.playing == null }
        tap("Movies"); see("Newest"); Thread.sleep(800); shot("movies")
        tap("Home"); see("New movies"); Thread.sleep(800); shot("home")
        tap("Scroll on"); shot("scrolled")
        tap("Guide"); see("Lantern 3"); shot("guide")
        tap("Live TV"); see("Lantern 3"); onAllNodes(hasText("Lantern 3")).onFirst().performMouseInput { rightClick() }; see("Add to favourites"); shot("rightclick")
        runOnIdle { app.menu = null }; tap("Tidy"); tap("Countries and languages"); see("English only"); shot("choose")
        tap("English only"); see("Lantern 1"); waitUntil("foreign categories go", 15_000) { app.lib.categories(app.account!!.id, "live").none { it.region == "FR" } && app.lib.categories(app.account!!.id, "live").any { it.region == "US" } }
        // Refused: asked once only, with the likely reason, and playing again when the provider relents.
        // Turned down twice when opened: carries on by itself. Turned down every time: says so, after a few slow tries and no more.
        ask("/_refusals"); ask("/_cut/2"); tap("Live TV"); tap("Lantern 2"); see("Your provider said no at first. Trying again…"); controls(); tap("Exit channel"); waitUntil("closes", 15_000) { app.playing == null }; assertEquals("2", ask("/_refusals")?.trim())
        ask("/_broken/5"); tap("Lantern 2")
        waitUntil("refusal explained", 45_000) { onAllNodes(hasText("Your login is fine", substring = true)).fetchSemanticsNodes().isNotEmpty() }; shot("refused")
        Thread.sleep(1500); assertEquals("5", ask("/_refusals")?.trim(), "a refusal is repeated four times, no more")
        ask("/_broken/6"); tap("Try again"); waitUntil("other screen explained", 45_000) { onAllNodes(hasText("already playing on another screen", substring = true)).fetchSemanticsNodes().isNotEmpty() }; shot("elsewhere")
        ask("/_broken/0"); tap("Try again"); controls(); tap("Exit channel"); waitUntil("closes", 15_000) { app.playing == null }
        // Held still, the clock can't hide the controls again before we look.
        fun paused() = onAllNodes(hasContentDescription("Pause")).fetchSemanticsNodes().isNotEmpty()
        fun click(at: String): Boolean {
            waitUntil("controls hide", 20_000) { !paused() }; mainClock.autoAdvance = false
            onRoot().performMouseInput { click(androidx.compose.ui.geometry.Offset(400f, 300f)) }; mainClock.advanceTimeBy(1000); return paused().also { println("CLICK $at: controls $it") }
        }
        // Cut off in the middle and refused a few times: comes back by itself, with no error in the way.
        tap("Lantern 2"); controls(); val story = { app.platform.journal.story(20).map { it.second } }
        waitUntil("has played", 30_000) { story().firstOrNull()?.startsWith("Playing a channel") == true }; assertTrue(click("before")); mainClock.autoAdvance = true; Thread.sleep(1500); val before = story().size
        ask("/_refusals"); ask("/_cut/3"); see("Reconnecting…"); shot("reconnecting")
        waitUntil("back by itself", 60_000) { assertTrue(onAllNodes(hasText("Your provider said no")).fetchSemanticsNodes().isEmpty(), "gave up"); story().first().startsWith("Back after") }
        assertEquals("3", ask("/_refusals")?.trim())
        assertTrue(click("after"), "a click brings the controls back")
        shot("back"); mainClock.autoAdvance = true; assertTrue(story().size == before + 3, story().toString())
        runOnIdle { app.playing = null }
        tap("Settings"); onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Playback record")); tap("Playback record"); see("Newest first."); shot("record"); println("STORY\n" + story().joinToString("\n")); runOnIdle { app.menu = null }
        // The match finder: one game, two channels that word it differently, and a reminder.
        tap("Matches"); see("Find a match"); onAllNodes(hasSetTextAction())[0].performTextInput("Northgate"); see("Northgate v Harbour Town"); shot("matches")
        tap("Follow Northgate"); waitUntil("follows", 15_000) { app.fixtures.isNotEmpty() }; assertEquals(2, app.fixtures.single().channels.size); assertEquals("3pm", app.fixtures.single().kickOff)
        onAllNodes(hasText("Northgate v Harbour Town")).onFirst().performClick(); tap("Remind me"); see("Which channel?"); runOnIdle { app.menu!!.items[0].run(); app.menu = null }; waitUntil("saved", 15_000) { app.reminders().size == 1 }; see("Reminder set"); shot("reminder")
        tap("Home"); see("Your teams"); shot("teams")
        val r = app.reminders().single(); val soon = nowSec() + 60
        app.lib.set("reminders", """[{"at":$soon,"stop":${soon + 3600},"title":"${r.title}","id":"${r.id}","channel":"${r.channel}"}]"""); runOnIdle { app.due() }; see("Watch it"); shot("due")
        // Someone else is watching: warned first, and nothing is asked of the provider until you say so.
        ask("/_busy/2"); app.lastPlayed = 0; ask("/_refusals"); tap("Watch it"); see("Another screen is using your account"); shot("busy"); assertFalse("opening" in app.platform.files.resolve("playback.log").readLines().last())
        tap("Watch here anyway"); waitUntil("plays after all", 30_000) { story().first().startsWith("Playing") }; ask("/_busy/0"); runOnIdle { app.playing = null }
        // A new version: offered, downloaded, checked and handed to the installer.
        val keys = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(); val b64 = java.util.Base64.getEncoder(); val bytes = ByteArray(3_000_000) { it.toByte() }
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }; val part = """{"name":"JCIPTV-Setup.exe","size":${bytes.size},"sha256":"$sum"}"""
        val note = """{"version":"99.0.0","notes":"Something new.","android":$part,"windows":$part}"""; val signed = java.security.Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(note.toByteArray()); b64.encodeToString(sign()) }
        val page = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> val b = if (x.requestURI.path.endsWith(".json")) "$note\n$signed\n".toByteArray() else bytes; x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }; start() }
        var got: File? = null; var shut = false; app.updates = Updates(app.net, "http://127.0.0.1:${page.address.port}", b64.encodeToString(keys.public.encoded)); app.close = { shut = true }
        app.installer = { throw java.io.IOException("CreateProcess error=4551, An Application Control policy has blocked this file") }; runOnIdle { app.checkUpdate(true) }; tap("Update now"); see("Windows blocked the update"); assertFalse(shut, "stays open"); tap("OK"); app.installer = { got = it }
        runOnIdle { app.checkUpdate(true) }; see("JCIPTV 99.0.0 is ready"); shot("update"); tap("Update now"); waitUntil("handed over", 20_000) { got != null && shut }; assertEquals(bytes.size.toLong(), got!!.length()); page.stop(0)
        // Coming from a version that forgot the choice: asked at once, even while the list is being read again.
        val id = app.account!!.id; app.lib.undo(); app.lib.set("keep$id", ""); app.lib.set("names", "")
        runOnIdle { app.switchTo(app.account!!) }; see("English only"); assertNotNull(app.sync, "asked before the refresh ends")
        tap("English only"); see("Lantern 1"); waitUntil("gone at once", 15_000) { app.lib.categories(id, "live").none { it.region == "FR" } }
        waitUntil("refresh ends", 120_000) { app.sync == null }; assertTrue(app.lib.categories(id, "live").none { it.region == "FR" })
        var closed = false; app.close = { closed = true }; tap("Exit"); waitUntil("app closes", 15_000) { closed }
        // The playback record is useful, and safe to share.
        val log = File(System.getProperty("jciptv.data"), "playback.log").readText()
        for (s in listOf("opening a channel", "answer 200", "first bytes 47", "range none", "picture 1280x720")) assertTrue(s in log, "record lacks: $s\n$log")
        for (s in listOf("http:", "127.0.0.1", "localhost", "demo", "Lantern")) assertFalse(s in log, "record leaks: $s\n$log")
        assertEquals(1, log.lines().takeWhile { "picture" !in it }.count { "opening" in it }, "the first try should work\n$log")
        println("RECORD\n" + log.lines().take(8).joinToString("\n"))
    }
}
