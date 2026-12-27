import app.jciptv.core.*
import app.jciptv.ui.Track
import app.jciptv.ui.like
import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.*

class CoreTest {
    private val plain = object : Vault { override fun lock(plain: String) = plain; override fun unlock(secret: String) = secret }
    private val replies = HashMap<String, String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { x ->
            val q = x.requestURI.query.orEmpty()
            val key = if ("player_api" in x.requestURI.path) Regex("action=(\\w+)").find(q)?.groupValues?.get(1) ?: "auth" else x.requestURI.path
            val body = (replies[key] ?: "[]").toByteArray()
            x.sendResponseHeaders(200, body.size.toLong().coerceAtLeast(1)); x.responseBody.use { it.write(if (body.isEmpty()) byteArrayOf(32) else body) }
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"
    private val file = File.createTempFile("jciptv", ".db")
    private val lib = Library(file.path, plain)
    private var vpn = true
    private val net = Net { vpn }

    @AfterTest fun stop() = server.stop(0)

    private fun account() = lib.accounts().first()
    private fun sync(hideNew: Boolean = false) = Sync(file.path, account(), net, hideNew, { 0 }, {}, {}).use { it.run() }
    private fun provide(cats: List<Pair<Int, String>>, chans: List<Triple<Int, String, Int>>) {
        replies["auth"] = """{"user_info":{"auth":1,"status":"Active","password":"secret"},"server_info":{"timezone":"UTC"}}"""
        replies["get_live_categories"] = cats.joinToString(",", "[", "]") { """{"category_id":"${it.first}","category_name":"${it.second}"}""" }
        replies["get_live_streams"] = chans.joinToString(",", "[", "]") { """{"stream_id":${it.first},"name":"${it.second}","category_id":"${it.third}","epg_channel_id":"E${it.first}"}""" }
    }
    private fun basic() {
        provide(listOf(1 to "UK | NEWS", 2 to "FR | INFO", 3 to "Mixed"), listOf(Triple(10, "##### NEWS #####", 1), Triple(11, "UK| Dispatch 1 FHD", 1), Triple(12, "UK| Dispatch 1 ᴴᴰ", 1), Triple(13, "UK: Dispatch 2 SD", 1), Triple(20, "FR - Le Canal", 2), Triple(30, "Odd One", 3)))
        lib.addAccount("xtream", "t", url, "u", "p", JsonObject())
    }

    @Test fun names() {
        fun n(s: String, live: Boolean = true) = Parse.name(s, live).let { listOf(it.region, it.title, it.quality) }
        assertEquals(listOf("UK", "Dispatch One", "HD"), n("UK| Dispatch One ᴴᴰ"))
        assertEquals(listOf("US", "Touchline 2", "FHD"), n("[USA] Touchline 2 FHD"))
        assertEquals(listOf(null, "MTX - Live", null), n("MTX - Live"))
        assertEquals(listOf("DE", "Kino", "4K"), n("DE: Kino 4K HEVC"))
        assertEquals(listOf("UK", "SKYLARK MAIN EVENT", "FHD"), n("UK \u258ESKYLARK MAIN EVENT FHD").let { listOf(it[0], it[1]!!.uppercase(), it[2]) })
        assertEquals("UK", Parse.category("UK \u258E SPORT").region)
        assertTrue(Parse.name("===== SPORT =====", true).header)
        assertFalse(Parse.name("Channel 5", true).header)
        assertEquals(1999, Parse.name("EN - Paper Tide (1999)", false).year)
        assertEquals("2012", Parse.name("2012", false).title)
        assertEquals("UK", Parse.category("UK SPORTS").region); assertEquals("FR", Parse.category("FRANCE CINEMA").region); assertNull(Parse.category("Kids Corner").region)
        assertTrue(Parse.category("XXX Adults").adult); assertEquals(null, Parse.category("IN THE NEWS").region)
    }

    @Test fun passwordAsProviderHasIt() {
        fun signedIn(typed: String): Pair<String, String> {
            basic(); val x = Xtream(Account(0, "xtream", "t", url, "u", typed, JsonObject(), 0, false), net)
            val info = x.signIn(); assertFalse("secret" in info.toString().lowercase()); return x.password to info.obj("user").text("password_check")
        }
        assertEquals("secret" to "corrected", signedIn("Secret")); assertEquals("secret" to "same", signedIn("secret")); assertEquals("other" to "different", signedIn("other"))
        lib.setPassword(account().id, "Secret")
        Sync(file.path, account(), net, false, { 0 }, {}, {}, { lib.setPassword(account().id, it) }).use { it.run() }
        assertEquals("secret", account().password)
    }

    @Test fun addresses() {
        val l = Parse.server("http://tv.example.com:8080/get.php?username=ab&password=c%40d&type=m3u_plus")
        assertEquals(listOf("http://tv.example.com:8080", "ab", "c@d"), listOf(l.server, l.username, l.password))
        assertEquals("http://tv.example.com:8080", Parse.server("tv.example.com:8080/").server)
        assertFailsWith<IllegalArgumentException> { Parse.server("  ") }
    }

    @Test fun dates() {
        assertEquals(1798222800, Parse.xmltvDate("20261225190000 +0100") + 0L + (1798222800 - java.time.Instant.parse("2026-12-25T18:00:00Z").epochSecond))
        assertEquals(java.time.Instant.parse("2024-02-29T23:30:00Z").epochSecond, Parse.xmltvDate("20240229233000 +0000"))
        assertEquals(0, Parse.xmltvDate("rubbish"))
    }

    @Test fun mergesAndHidesHeaders() {
        basic(); sync()
        val c = lib.channels(account().id)
        assertEquals(listOf("Dispatch 1", "Dispatch 2", "Le Canal", "Odd One"), c.map { it.title })
        assertEquals(listOf("11", "12"), c[0].variants.map { it.id })
        assertFalse(account().info.toString().contains("secret"))
    }

    @Test fun tidyingSurvivesRefreshAndRenumbering() {
        basic(); sync(); val a = account().id
        lib.keepRegions(a, setOf("UK"), true)
        assertEquals(listOf("Dispatch 1", "Dispatch 2", "Odd One"), lib.channels(a).map { it.title })
        lib.favourite(a, "live", listOf("13"), true); lib.hideItems(a, "live", listOf("30"), true); lib.renameItem(a, "live", "13", "My News")
        // The provider changes every number and adds a category.
        provide(listOf(71 to "UK | NEWS", 72 to "FR | INFO", 3 to "Mixed", 4 to "US | NEW"), listOf(Triple(111, "UK| Dispatch 1 FHD", 71), Triple(113, "UK: Dispatch 2 SD", 71), Triple(120, "FR - Le Canal", 72), Triple(130, "Odd One", 3), Triple(140, "US: Extra", 4)))
        val rep = sync(hideNew = true)
        assertEquals(1, rep.newCategories)
        assertEquals(listOf("Dispatch 1", "My News"), lib.channels(a).map { it.title })
        assertEquals(listOf("113"), lib.favouriteChannels(a).map { it.id })
        assertEquals(listOf("4"), lib.categories(a, "live", all = true).filter { it.isNew }.map { it.id })
    }

    @Test fun labels() {
        fun c(s: String) = Parse.category(s).region
        assertEquals(listOf("EN", "MULTI", "IN", "IN", "IN", "EN", "ASIA", "FR", "AR", "UK", "SO", "LAT", "SCAN"), listOf("EN \u258ENETFLIX", "MULTI  \u258E VIAPLAY", "ASIA \u258ETAMIL", "ASIA \u258ETV SERIALS MARATHI",
            "ASIA \u258EENGLISH HINDI DUBBED", "ASIA \u258EENGLISH", "ASIA \u258ESPORTS", "CA \u258EFRENCH", "US \u258EARABIC -6", "UK \u258EMOVIES", "SOMALIA", "ARGENTINA", "SCANDINAVIA").map(::c))
        assertEquals(listOf("FR", null), listOf("UEFA LIVE 5 [FR]", "Arena [HD]").map { Parse.name(it, true).region })
        assertEquals(listOf(null, null), listOf("PPV \u258EPAY PER VIEW", "SPORTS \u258EREPLAY").map(::c))
        fun n(s: String) = Parse.name(s, false).let { it.region to it.title }
        assertEquals("EN" to "Ray Gunn", n("EN \u258E Ray Gunn")); assertEquals("MULTI" to "Proxies", n("MULTI \u258E Proxies")); assertEquals(null, n("It: Chapter Two").first); assertEquals("IN", n("MALAYALAM \u258E X").first)
    }

    @Test fun languageChoiceLasts() {
        val cats = listOf(1 to "UK \u258ENEWS", 2 to "EN \u258EFILMS", 3 to "Mixed", 4 to "NL \u258ESPORT", 5 to "MULTI \u258EX")
        val chans = listOf(Triple(1, "UK \u258E A1", 1), Triple(2, "EN \u258E B1", 2), Triple(3, "Plain", 3), Triple(4, "FR \u258E Autre", 3), Triple(5, "NL \u258E Sport1", 4), Triple(6, "MULTI \u258E M1", 5))
        provide(cats, chans); lib.addAccount("xtream", "t", url, "u", "p", JsonObject()); sync(); val a = account().id
        fun seen() = lib.channels(a).map { it.id }.sorted()
        assertEquals(6, seen().size); assertFalse(lib.asked(a))
        lib.keepRegions(a, setOf("UK", "US"), true)
        assertEquals(listOf("1", "2", "3", "6"), seen()); assertEquals(4, lib.totals(a, "live").shown); assertEquals(6, lib.totals(a, "live").all)
        // A new foreign category stays away, a new English one appears.
        provide(cats + listOf(6 to "DE \u258EKINO", 7 to "US \u258EMORE"), chans + listOf(Triple(7, "DE \u258E Eins", 6), Triple(8, "US \u258E Two", 7)))
        assertEquals(2, sync().newCategories); assertEquals(1, lib.applyKept(a, "live"))
        assertEquals(listOf("1", "2", "3", "6", "8"), seen())
        // What you bring back by hand stays back, in full.
        lib.hideCategories(a, "live", listOf("4", "3"), false); sync(); lib.applyKept(a, "live")
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "8"), seen())
        lib.undo(); lib.undo(); assertEquals(8, seen().size); assertNull(lib.kept(a))
    }

    @Test fun updateRelabelsSavedTitles() {
        provide(listOf(3 to "Mixed"), listOf(Triple(1, "EN \u258E One", 3), Triple(2, "FR \u258E Deux", 3), Triple(3, "Plain", 3)))
        lib.addAccount("xtream", "t", url, "u", "p", JsonObject()); val a = account().id
        // Saved by an older version that couldn't read these labels.
        Sync(file.path, account(), net, false, { 0 }, {}, {}, rules = Parse.RULES - 1).use { it.run() }
        Db(file.path).use { it.run("UPDATE items SET region=NULL,title=name") }
        lib.keepRegions(a, Parse.english, true); assertEquals(3, lib.channels(a).size)
        sync(); assertEquals(listOf("One", "Plain"), lib.channels(a).map { it.title })
    }

    @Test fun undoPutsEverythingBack() {
        basic(); sync(); val a = account().id
        lib.favourite(a, "live", listOf("20"), true)
        lib.hideItems(a, "live", listOf("13"), true)
        lib.keepOnly(a, "live", setOf("3"))
        assertEquals(listOf("Odd One"), lib.channels(a).map { it.title })
        lib.undo(); assertEquals(3, lib.channels(a).size)
        lib.undo(); assertEquals(4, lib.channels(a).size)
        assertEquals(1, lib.favouriteChannels(a).size); assertFalse(lib.canUndo.value)
    }

    @Test fun keepOneChannelFromHiddenCategory() {
        basic(); sync(); val a = account().id
        lib.hideCategories(a, "live", listOf("1"), true); lib.hideItems(a, "live", listOf("13"), false)
        assertTrue("Dispatch 2" in lib.channels(a).map { it.title }); assertTrue(lib.categories(a, "live").any { it.id == "1" })
        lib.hideCategories(a, "live", listOf("1"), true)
        assertFalse("Dispatch 2" in lib.channels(a).map { it.title })
    }

    @Test fun brokenRepliesKeepTheOldList() {
        basic(); sync(); val a = account().id
        for (bad in listOf("[]", "[{\"stream_id\":11,\"name\":\"UK| Disp", "<html>busy</html>", "{\"user_info\":{\"auth\":0}}")) {
            replies["get_live_streams"] = bad
            assertTrue(sync().problems.any { it.startsWith("Channels") }, bad)
            assertEquals(4, lib.channels(a).size, bad)
        }
    }

    @Test fun vpnGuardStopsEverything() {
        basic(); sync(); vpn = false
        assertFailsWith<BlockedByVpnGuard> { sync() }
        assertEquals(4, lib.channels(account().id).size)
    }

    @Test fun guideKeepsOnlyShownChannels() {
        basic()
        val f = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC); val n = java.time.Instant.now()
        fun p(c: String, t: String) = """<programme start="${f.format(n.minusSeconds(600))} +0000" stop="${f.format(n.plusSeconds(600))} +0000" channel="$c"><title lang="en">$t</title><desc><![CDATA[A & B]]></desc></programme>"""
        replies["/xmltv.php"] = "<tv>" + p("E13", "Tea &amp; Toast") + p("E20", "Le Show") + "</tv>"
        sync(); val a = account().id; lib.hideCategories(a, "live", listOf("2"), true)
        java.io.File(file.path); sync()
        assertEquals(listOf("Tea & Toast"), lib.nowAndNext(a, "e13").map { it.title }); assertEquals("A & B", lib.nowAndNext(a, "e13")[0].descr)
        assertEquals("Dispatch 2", lib.search(a, "toast", false).onTv.single().first.title)
    }

    @Test fun programmeSearchIsNotCrowdedOutByHiddenChannels() {
        basic()
        val f = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC); val n = java.time.Instant.now()
        fun p(c: String, from: Long) = """<programme start="${f.format(n.plusSeconds(from))} +0000" stop="${f.format(n.plusSeconds(from + 60))} +0000" channel="$c"><title>Quiz</title></programme>"""
        replies["/xmltv.php"] = "<tv>" + (0L until 100).joinToString("") { p("E20", it * 60) } + p("E13", 9000) + "</tv>"
        sync(); val a = account().id; lib.hideCategories(a, "live", listOf("2"), true)
        assertEquals("Dispatch 2", lib.search(a, "quiz", false).onTv.single().first.title)
        assertTrue(lib.search(a, "quiz", true).onTv.size > 1)
    }

    @Test fun searchFindsAcrossKinds() {
        basic()
        replies["get_vod_categories"] = """[{"category_id":"5","category_name":"UK | FILM"}]"""
        replies["get_vod_streams"] = """[{"stream_id":1,"name":"Dispatch from Café (2020)","category_id":"5","container_extension":"mkv"}]"""
        sync(); val a = account().id
        val f = lib.search(a, "disp", false); assertEquals(2, f.channels.size); assertEquals(1, f.movies.size)
        assertEquals(1, lib.search(a, "cafe", false).movies.size); assertTrue(lib.search(a, "\"'*", false).empty)
        lib.hideCategories(a, "movie", listOf("5"), true); assertEquals(0, lib.search(a, "cafe", false).movies.size); assertEquals(1, lib.search(a, "cafe", true).movies.size)
    }

    @Test fun m3uPlaylist() {
        replies["/list.m3u"] = """#EXTM3U url-tvg="$url/guide.xml"
#EXTINF:-1 tvg-id="E1" tvg-logo="http://x/l.png" group-title="UK | NEWS",UK| Dispatch, Late HD
http://x/live/1.ts
#EXTINF:-1 group-title="Films",Paper Tide (1999)
http://x/movie/2.mkv|User-Agent=abc
#EXTINF:-1 group-title="Shows",Night Ferry S01 E02
http://x/series/3.mp4
#EXTINF:-1 group-title="Shows",Night Ferry S01E01
http://x/series/4.mp4
"""
        lib.addAccount("m3u", "m", url, "", "$url/list.m3u", JsonObject()); sync(); val a = account()
        val c = lib.channels(a.id).single(); assertEquals("Dispatch, Late", c.title); assertEquals("http://x/live/1.ts", c.variants[0].url)
        assertEquals("http://x/movie/2.mkv", lib.titles(a.id, "movie", null, Sort.Name, 0, 10).single().url)
        val s = lib.titles(a.id, "series", null, Sort.Name, 0, 10).single(); assertEquals("Night Ferry", s.title)
        assertEquals(listOf(1, 2), lib.episodes(a, JsonObject(), s.id).map { it.number })
        assertEquals(0, sync().added["live"])
    }

    @Test fun setupMovesBetweenDevices() {
        basic(); sync(); val a = account().id
        lib.keepOnly(a, "live", setOf("3")); val saved = lib.export(a)
        lib.undo(); lib.import(a, saved); assertEquals(listOf("Odd One"), lib.channels(a).map { it.title })
        assertFailsWith<IllegalArgumentException> { lib.import(a, "nope") }
    }

    @Test fun findsMatches() {
        fun s(title: String, descr: String, from: Int, to: Int, id: String) = Matches.Showing(Programme(from * 60L, to * 60L, title, descr), listOf(Channel(id, "Ch $id", "UK", "1", "", "e$id", 0, false, false, listOf(Variant(id, id, null, 0, null)))))
        val all = listOf(s("Live: Northgate v Harbour Town", "Kick-off 3pm.", 870, 1020, "1"), s("Live Football", "Coverage as Northgate vs Harbour Town meet. K.O. 15:00", 860, 1030, "2"), s("Northgate FC v Harbour Town AFC", "", 895, 1010, "3"),
            s("Northgate v Harbour Town Highlights", "", 900, 960, "4"), s("Evening News", "Weather, travel and a visit to Northgate market.", 900, 930, "5"), s("Evening News", "Shoppers face queues in Northgate.", 900, 930, "5"), s("Live: Eastfield v Northgate", "", 5000, 5120, "1"), s("Southgate v Northgateway", "", 900, 960, "6"),
            s("Premier Cup: Millbrook v Eastfield", "", 880, 1000, "7"))
        val m = Matches.find("northgate", all)
        assertEquals(listOf("Northgate v Harbour Town", "Eastfield v Northgate"), m.filter { !it.extra }.map { it.name })
        assertEquals(listOf("1", "2", "3"), m[0].channels.map { it.id }.sorted()); assertEquals("3pm", (m[0].kickOff ?: "").replace("15:00", "3pm")); assertEquals(listOf("4"), m.filter { it.extra }.flatMap { it.channels }.map { it.id })
        // A competition covers several games at once, which must stay apart.
        val cup = Matches.find("premier cup", listOf(s("Premier Cup: Millbrook v Eastfield", "", 880, 1000, "7"), s("Premier Cup: Northgate v Harbour Town", "", 880, 1000, "8"), s("Premier Cup: Millbrook v Eastfield", "", 885, 1000, "9")))
        assertEquals(listOf(2, 1), cup.map { it.channels.size }); assertTrue(Matches.find("(", all).isEmpty())
    }

    @Test fun updatesMustBeSignedAndWhole() {
        val keys = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(); val b64 = java.util.Base64.getEncoder()
        fun sum(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        fun publish(json: String, signed: String = json) { val s = java.security.Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(signed.toByteArray()); sign() }; replies["/latest/download/update.json"] = json + "\n" + b64.encodeToString(s) + "\n" }
        val file = """{"name":"JCIPTV.apk","size":9,"sha256":"${sum("the bytes")}"}"""; val json = """{"version":"1.10.0","notes":"New things","android":$file,"windows":$file}"""
        val up = Updates(net, url, b64.encodeToString(keys.public.encoded)); val dir = java.nio.file.Files.createTempDirectory("up").toFile()
        publish(json); val u = up.latest("android"); assertEquals("1.10.0", u.version); assertTrue(Updates.newer("1.10.0", "1.9.9")); assertFalse(Updates.newer("1.1.0", "1.1.0")); assertFalse(Updates.newer("1.0.9", "1.1"))
        replies["/download/v1.10.0/JCIPTV.apk"] = "the bytes"; assertEquals("the bytes", up.download(u, dir) {}.readText())
        replies["/download/v1.10.0/JCIPTV.apk"] = "tampered"; assertEquals("the bytes", up.download(u, dir) {}.readText(), "already here and whole"); dir.listFiles()!!.forEach { it.delete() }
        assertFailsWith<java.io.IOException> { up.download(u, dir) {} }; assertTrue(dir.listFiles()!!.isEmpty())
        publish(json.replace("1.10.0", "2.0.0"), json); assertFailsWith<java.io.IOException> { up.latest("android") }
        publish(json.replace("JCIPTV.apk", "../x")); assertFailsWith<java.io.IOException> { up.latest("android") }
        assertFailsWith<java.io.IOException> { publish(json); Updates(net, url).latest("android") }   // signed, but not with the real key
    }

    @Test fun sharesSetupOverWifi() {
        basic(); sync(); val a = account().id; lib.favourite(a, "live", listOf("11"), true); lib.follow("Northgate", true); lib.hideCategories(a, "live", listOf("2"), true)
        var given = 0; val text = ShareHost({ lib.export(a) }, "127.0.0.1") { given++ }.use { h ->
            assertTrue(h.code.startsWith("001") && h.code.length == 8); val wrong = h.code.dropLast(1) + if (h.code.last() == '1') '2' else '1'
            assertFailsWith<IllegalArgumentException> { Share.fetch(wrong, "127.0.0.9") }; Share.fetch(h.code.chunked(4).joinToString(" "), "127.0.0.9").also { _ -> repeat(4) { runCatching { Share.fetch(wrong, "127.0.0.9") } }; assertFailsWith<java.io.IOException> { Share.fetch(h.code, "127.0.0.9") } } }
        assertEquals(1, given); assertFalse("secret" in text || "\"p\"" in text)
        lib.favourite(a, "live", listOf("11"), false); lib.favourite(a, "live", listOf("13"), true); lib.follow("Northgate", false); lib.hideCategories(a, "live", listOf("2"), false)
        lib.import(a, text, replace = true); assertEquals(listOf("11"), lib.favouriteChannels(a).flatMap { it.variants }.map { it.id }.filter { it == "11" || it == "13" }); assertEquals(listOf("Northgate"), lib.teams()); assertTrue(lib.categories(a, "live", true).first { it.id == "2" }.hidden)
    }

    @Test fun base64() = assertEquals("Tea & Toast", String(decode64("VGVhICYgVG9hc3Q=")))

    /** A big playlist must not block reading while it loads. */
    @Test fun staysResponsiveDuringBigRefresh() {
        provide((1..200).map { it to "UK | C$it" }, (1..20000).map { Triple(it, "UK| Station $it HD", it % 200 + 1) })
        lib.addAccount("xtream", "t", url, "u", "p", JsonObject())
        val t = Thread { sync() }.apply { start() }
        var worst = 0L; var reads = 0; val a = account().id
        while (t.isAlive) { val s = System.nanoTime(); lib.channels(a, "5"); lib.set("x", "$reads"); worst = maxOf(worst, (System.nanoTime() - s) / 1_000_000); reads++; Thread.sleep(5) }
        println("20,000 channels: $reads reads+writes during refresh, slowest ${worst} ms"); assertEquals(20000, lib.channels(a).size); assertTrue(worst < 1500)
    }

    @Test fun subtitlesPickedBefore() {
        fun pick(want: String, vararg have: String) = (have.map { Track(it, false, it, false) } + Track("sound", true, "English", true)).like(want)?.label
        assertEquals("English, SDH", pick("English, SDH", "Arabic", "English", "English, SDH"))
        assertEquals("English", pick("English, SDH", "Arabic", "English, Forced", "English"))
        assertEquals("English, SDH", pick("English", "French", "English, SDH"))
        assertNull(pick("English", "Arabic", "French")); assertNull(pick("English"))
    }
}
