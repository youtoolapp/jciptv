package app.jciptv.core

import java.net.URI
import java.net.URLDecoder
import java.text.Normalizer

/** Understands the messy names providers use: "UK| BBC ONE ᴴᴰ", "US: ESPN FHD", "##### SPORTS #####". */
object Parse {
    /** Raise this whenever names are read differently: every saved list is then fetched and labelled again, once. */
    const val RULES = 5

    val regions: Map<String, String> = ("UK=United Kingdom;US=United States;CA=Canada;IE=Ireland;AU=Australia;NZ=New Zealand;FR=France;DE=Germany;" +
        "AT=Austria;CH=Switzerland;ES=Spain;IT=Italy;PT=Portugal;NL=Netherlands;BE=Belgium;SE=Sweden;NO=Norway;DK=Denmark;FI=Finland;IS=Iceland;" +
        "PL=Poland;CZ=Czechia;SK=Slovakia;HU=Hungary;RO=Romania;BG=Bulgaria;GR=Greece;AL=Albania;TR=Turkey;RU=Russia;UA=Ukraine;RS=Serbia;HR=Croatia;" +
        "BA=Bosnia;SI=Slovenia;MK=North Macedonia;EXYU=Ex-Yugoslavia;IL=Israel;IR=Iran;AF=Afghanistan;KU=Kurdish;AR=Arabic;AE=UAE;SA=Saudi Arabia;" +
        "EG=Egypt;MA=Morocco;DZ=Algeria;TN=Tunisia;IN=India;PK=Pakistan;BD=Bangladesh;LK=Sri Lanka;NP=Nepal;CN=China;HK=Hong Kong;TW=Taiwan;JP=Japan;" +
        "KR=South Korea;TH=Thailand;VN=Vietnam;PH=Philippines;ID=Indonesia;MY=Malaysia;SG=Singapore;BR=Brazil;MX=Mexico;LAT=Latin America;CO=Colombia;" +
        "CL=Chile;PE=Peru;VE=Venezuela;ZA=South Africa;NG=Nigeria;KE=Kenya;GH=Ghana;LT=Lithuania;LV=Latvia;EE=Estonia;LU=Luxembourg;MT=Malta;CY=Cyprus;AFR=Africa;CAR=Caribbean;EN=English;MULTI=Multi-language;" +
        "ASIA=Other Asian;SCAN=Scandinavia;SO=Somalia;SR=Suriname;HT=Haiti;AM=Armenia;AZ=Azerbaijan;GE=Georgia;BY=Belarus;KZ=Kazakhstan;UZ=Uzbekistan;TJ=Tajikistan")
        .split(';').associate { it.substringBefore('=') to it.substringAfter('=') }

    /** Places whose channels are mainly in English, and titles simply marked English. */
    val english = setOf("EN", "UK", "US", "IE", "CA", "AU", "NZ", "CAR")

    private val alias = ("MUTLI=MULTI;ALB=AL;FRQ=FR;SW=SE;TA=IN;TL=IN;TE=IN;ML=IN;KN=IN;MH=IN;PJ=IN;GJ=IN;BN=BD;KO=KR;SU=SR;ARG=LAT;ARM=AM;AZE=AZ;AFG=AF;KURD=KU;KD=KU;LATIN=LAT;" +
        "SRB=RS;BIH=BA;IQ=AR;SY=AR;LB=AR;JO=AR;YE=AR;LY=AR;PS=AR;GB=UK;ENG=UK;USA=US;IRE=IE;GER=DE;FRA=FR;ESP=ES;ITA=IT;TUR=TR;POL=PL;ARA=AR;ARAB=AR;SWE=SE;NOR=NO;DEN=DK;FIN=FI;POR=PT;IND=IN;PAK=PK;BRA=BR;CAN=CA;AUS=AU;LATAM=LAT;LATINO=LAT")
        .split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
    private val byName = regions.entries.associate { it.value.uppercase() to it.key } + ("ENGLAND=UK;ENGLISH=EN;FRENCH=FR;GERMAN=DE;SPANISH=ES;ITALIAN=IT;TURKISH=TR;TURKIYE=TR;POLISH=PL;INDIAN=IN;DUTCH=NL;PORTUGUESE=PT;LATINO=LAT;EX-YU=EXYU;EX YU=EXYU;ALBANIAN=AL;RUSSIAN=RU;GREEK=GR;SWEDISH=SE;BRASIL=BR;" +
        "HINDI=IN;TAMIL=IN;TELUGU=IN;TELEGU=IN;MALAYALAM=IN;KANNADA=IN;MARATHI=IN;PUNJABI=IN;GUJARATI=IN;BHOJPURI=IN;BOLLYWOOD=IN;BANGLA=BD;BENGALI=BD;PHILIPPINE=PH;KOREAN=KR;KOREA=KR;JAPANESE=JP;CHINESE=CN;" +
        "HUNGARIAN=HU;ROMANIAN=RO;BULGARIAN=BG;CZECH=CZ;DANISH=DK;NORWEGIAN=NO;FINNISH=FI;PERSIAN=IR;CZECH REPUBLIC=CZ;SURINAM=SR;" +
        "WEST AFRICA=AFR;EAST AFRICA=AFR;CENTRAL AFRICA=AFR;SENEGAL=AFR;ARGENTINA=LAT;PANAMA=LAT;URUGUAY=LAT;ECUADOR=LAT;BOLIVIA=LAT;CUBA=LAT;DOMINICAN REPUBLIC=LAT;PUERTO RICO=LAT;COSTA RICA=LAT;" +
        "CA FR=FR;IN EU=IN;PK EU=PK")
        .split(';').associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun known(c: String) = alias[c] ?: c.takeIf { it in regions }

    private val i = RegexOption.IGNORE_CASE
    private val quality = listOf(
        Triple("8K", 6, Regex("\\b8K\\b", i)), Triple("4K", 5, Regex("\\b(4K|UHD|2160P)\\b", i)),
        Triple("FHD", 4, Regex("\\b(FHD|1080[PI]?|FULL ?HD)\\b", i)), Triple("HD", 3, Regex("\\b(HD|720P)\\b", i)),
        Triple("SD", 1, Regex("\\b(SD|480P|576P|LQ|LOW)\\b", i)),
    )
    private val noise = Regex("\\b(8K|4K|UHD|2160P|FHD|FULL ?HD|1080[PI]?|HD|720P|SD|480P|576P|LQ|HQ|LOW|RAW|HEVC|H\\.?26[45]|X26[45]|\\d{2}\\s?FPS|VIP|BACKUP|MULTI|DOLBY)\\b", i)
    private val adultRe = Regex("\\b(xxx|adults?|porn\\w*|erotic\\w*)\\b|18\\+", i)
    private val emptyBrackets = Regex("[\\[(]\\s*[])]")
    private val bars = Regex("[|\u2502\u2503\u2758-\u275A\u2588-\u258F\u2590\u23AA\u01C0\u2016\uFF5C•●★☆✦✪◉]+")
    private val spaces = Regex("\\s{2,}")
    private val edges = Regex("^[\\s:\\-–_.]+|[\\s:\\-–_]+$")
    private val prefixed = Regex("^[\\[(|\u2502\u2503\u2758-\u275A\u2588-\u258F\u2590\u23AA\u01C0\u2016\uFF5C\\s]*([A-Za-z]{2,6})\\s*[])|\u2502\u2503\u2758-\u275A\u2588-\u258F\u2590\u23AA\u01C0\u2016\uFF5C:✦★•]+\\s*(.+)$")
    /** Longer labels ("MALAYALAM | x", "CA FR | x"), trusted only with a bar after them. */
    private val worded = Regex("^[\\[(|\u2502\u2588-\u2590\\s]*([A-Za-z]{2,12}(?: [A-Za-z]{2,8})?)\\s*[|\u2502\u2503\u2758-\u275A\u2588-\u2590\u23AA\u2016\uFF5C]+\\s*(.+)$")
    private val dashed = Regex("^([A-Z]{2,5})\\s*[-–]\\s+(.+)$")
    private val headerRe = Regex("^\\s*([#=*\\-_~•●★▬─━|]{2,}).*|.*[#=*▬─━]{3,}\\s*$")
    private val headerMarks = Regex("[#=*▬─━~_]+")
    private val yearRe = Regex("[\\[(\\-–\\s]+((?:19|20)\\d{2})[])]?\\s*(?:[\\[(].*)?$")
    private val tagRe = Regex("[\\[(](4K|UHD|HD|FHD|HEVC|MULTI|SUBS?|DUB|[A-Z]{2})[])]", i)
    private val tailRe = Regex("\\s(4K|UHD|FHD|HEVC)$", i)
    private val lastRe = Regex("\\[([A-Z]{2,4})]\\s*$")
    private val baseRe = Regex("[^\\p{L}\\p{N}+&]")

    private fun norm(s: String) = if (s.all { it.code < 128 }) s.trim() else Normalizer.normalize(s, Normalizer.Form.NFKC).trim()
    private fun tidy(s: String) = s.replace(emptyBrackets, " ").replace(bars, " ").replace(spaces, " ").replace(edges, "").trim()

    fun splitRegion(raw: String): Pair<String?, String> {
        val s = norm(raw)
        prefixed.find(s)?.let { m ->
            val c = m.groupValues[1].uppercase()
            // A film called "It: Chapter Two" isn't Italian: before a colon only capitals count.
            val film = c != m.groupValues[1] && s.substring(m.groups[1]!!.range.last + 1).trimStart().startsWith(':')
            if (!film) (known(c) ?: byName[c])?.let { return it to m.groupValues[2] }
        }
        worded.find(s)?.let { m -> byName[m.groupValues[1].uppercase()]?.let { return it to m.groupValues[2] } }
        // "UK - x" is only trusted for codes we recognise, so "MTV - Live" is left alone.
        dashed.find(s)?.let { m -> known(m.groupValues[1])?.let { return it to m.groupValues[2] } }
        return null to s
    }

    /** "ENTERTAINMENT" to "Entertainment", leaving short codes such as PPV alone. */
    private fun calm(s: String) = if (s.any { it.isLowerCase() }) s else s.split(' ').joinToString(" ") { w -> if (w.length < 4 || w.any { it.isDigit() }) w else w.take(1) + w.drop(1).lowercase() }

    class Category(val name: String, val title: String, val region: String?, val adult: Boolean)

    fun category(raw: String?): Category {
        val name = raw?.trim().orEmpty().ifEmpty { "Uncategorised" }
        var (region, rest) = splitRegion(name)
        fun words(s: String) = norm(s).uppercase().split(Regex("[^A-Z-]+")).filter { it.isNotEmpty() }
        if (region == "ASIA") {
            // "ASIA | TAMIL", "ASIA | TV SERIALS TAMIL", "ASIA | ENGLISH HINDI DUBBED": the last language or country named.
            val w = words(rest); region = (listOf(w.take(2).joinToString(" ")) + w.reversed()).firstNotNullOfOrNull { byName[it] } ?: region
        } else if (region in english) {
            // "CA | FRENCH" and "US | ARABIC" are named after a country but aren't in English.
            words(rest).firstOrNull()?.let { byName[it] }?.let { region = it }
        }
        if (region == null) {
            val words = words(name)
            region = byName[words.take(2).joinToString(" ")] ?: words.firstOrNull()?.let { w -> byName[w] ?: w.takeIf { it in setOf("UK", "USA", "US", "EXYU") }?.let(::known) }
        }
        return Category(name, calm(tidy(rest).ifEmpty { name }), region, adultRe.containsMatchIn(name))
    }

    class Name(val name: String, val title: String, val region: String?, val quality: String?, val rank: Int, val base: String, val header: Boolean, val year: Int?)

    fun name(raw: String?, live: Boolean): Name {
        val name = raw?.trim().orEmpty().ifEmpty { "Untitled" }
        val header = live && headerRe.matches(name)
        val (front, rest) = splitRegion(name)
        // Sports feeds often put it last: "ARENA LIVE 5 [FR]".
        val region = front ?: if (live) lastRe.find(rest)?.let { known(it.groupValues[1]) } else null
        val q = quality.firstOrNull { it.third.containsMatchIn(rest) }
        if (live) {
            val title = if (header) tidy(rest.replace(headerMarks, " ")).ifEmpty { name } else tidy(rest.replace(noise, " ")).ifEmpty { tidy(rest).ifEmpty { name } }
            return Name(name, title, region, q?.first, q?.second ?: 2, (region ?: "") + ":" + title.lowercase().replace(baseRe, ""), header, null)
        }
        var title = rest
        val y = yearRe.find(rest)?.takeIf { it.range.first > 0 }
        if (y != null) title = rest.substring(0, y.range.first)
        title = tidy(title.replace(tagRe, " ").replace(tailRe, "")).ifEmpty { name }
        return Name(name, title, region, q?.first, q?.second ?: 2, "", false, y?.groupValues?.get(1)?.toInt())
    }

    /** "20261219183000 +0100" to epoch seconds, or 0. */
    fun xmltvDate(s: String): Long {
        if (s.length < 12) return 0
        fun n(a: Int, b: Int): Int { var v = 0; for (k in a until b) { val d = s[k] - '0'; if (d !in 0..9) return -1; v = v * 10 + d }; return v }
        val y = n(0, 4); val mo = n(4, 6); val d = n(6, 8); val h = n(8, 10); val mi = n(10, 12)
        if (y < 0 || mo !in 1..12 || d !in 1..31 || h < 0 || mi < 0) return 0
        val sec = if (s.length >= 14) n(12, 14).coerceAtLeast(0) else 0
        // Days since 1970 (civil calendar), avoiding java.time which old Android lacks.
        val yy = if (mo <= 2) y - 1 else y; val era = yy / 400; val yoe = yy - era * 400
        val doy = (153 * (mo + (if (mo > 2) -3 else 9)) + 2) / 5 + d - 1; val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        var t = (era * 146097L + doe - 719468) * 86400 + h * 3600 + mi * 60 + sec
        val sign = s.indexOfAny(charArrayOf('+', '-'), 12)
        if (sign > 0 && s.length >= sign + 5) {
            val hh = n(sign + 1, sign + 3); val mm = n(sign + 3, sign + 5)
            if (hh >= 0 && mm >= 0) t -= (if (s[sign] == '-') -1 else 1) * (hh * 3600L + mm * 60)
        }
        return t
    }

    class Login(val server: String, val username: String?, val password: String?)

    /** Accepts "host:port", a full address, or a whole M3U link with the login inside it. */
    fun server(input: String): Login {
        var s = input.trim()
        require(s.isNotEmpty()) { "Enter your server address." }
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
        val u = try { URI(s) } catch (e: Exception) { throw IllegalArgumentException("That address doesn't look right. It should be like http://example.com:8080") }
        require(!u.host.isNullOrEmpty()) { "That address doesn't look right. It should be like http://example.com:8080" }
        val q = u.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val path = u.rawPath.orEmpty().replace(Regex("/(get|player_api|xmltv|panel_api)\\.php.*$", i), "").replace(Regex("/(c|index\\.html?)?/?$", i), "").trimEnd('/')
        return Login(u.scheme.lowercase() + "://" + u.host + (if (u.port > 0) ":${u.port}" else "") + path, q["username"], q["password"])
    }
}
