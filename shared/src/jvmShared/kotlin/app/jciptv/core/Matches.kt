package app.jciptv.core

/** A game, and every channel showing it. [extra] marks highlights, repeats and programmes that only mention the team. */
class Match(val name: String, val start: Long, val stop: Long, val kickOff: String?, val channels: List<Channel>, val extra: Boolean)

/** Works out from the guide's loose wording which programmes are the same game. */
object Matches {
    class Showing(val p: Programme, val channels: List<Channel>)

    private val versus = Regex("\\b(v|vs|versus|against|hosts?|faces?|takes? on|travels? to|entertains?|meets?|at home to|away to|away at|visits)\\b", RegexOption.IGNORE_CASE)
    private val sport = Regex("\\b(football|soccer|league|cup|championship|match|fixture|kick[- ]?off|rugby|cricket|coverage|derby|play-?off|friendly|stadium)\\b", RegexOption.IGNORE_CASE)
    private val old = Regex("\\b(highlights?|classics?|replay|repeat|rerun|rewind|review|preview|greatest|goals of|best of|match of the day|motd|documentary|retro)\\b", RegexOption.IGNORE_CASE)
    private const val side = "(?:\\p{Lu}[\\p{L}\\p{N}'’&.]*(?:\\s(?=\\p{Lu}))?){1,4}"
    private val pair = Regex("($side)\\s+(?:v|vs|V|VS|versus)\\.?\\s+($side)")
    private val kick = Regex("\\b(?:kick[- ]?off|k\\.?o\\.?)\\s*(?:is\\s|at\\s|:|-|\\s)*\\s*(\\d{1,2}(?:[.:]\\d{2})?\\s*(?:am|pm)?)", RegexOption.IGNORE_CASE)
    private val common = setOf("the", "and", "live", "city", "united", "town", "rovers", "county", "afc", "football", "league", "premier", "championship", "cup", "sports", "sport")
    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 && it !in common }.toSet()

    fun find(text: String, showings: List<Showing>): List<Match> {
        val team = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(text.trim())}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE); val asked = words(text)
        class One(val s: Showing, val name: String?, val extra: Boolean)
        val ones = showings.mapNotNull { s ->
            val t = s.p.title; val d = s.p.descr; val inTitle = team.containsMatchIn(t)
            // In a description, the team has to be playing someone, not just mentioned.
            val near = pair.findAll(d).any { team.containsMatchIn(it.value) } || sport.containsMatchIn("$t $d") && team.findAll(d).any { m -> versus.containsMatchIn(d.substring((m.range.first - 45).coerceAtLeast(0), (m.range.last + 46).coerceAtMost(d.length))) }
            if (!inTitle && !near) return@mapNotNull null
            val name = (pair.findAll(t) + pair.findAll(d)).map { "${it.groupValues[1].trim()} v ${it.groupValues[2].trim()}".trimEnd('.') }.let { all -> all.firstOrNull { team.containsMatchIn(it) } ?: if (inTitle) all.firstOrNull() else null }
            One(s, name, old.containsMatchIn(t) || !near && !versus.containsMatchIn(t))
        }.sortedBy { it.s.p.start }
        val groups = ArrayList<MutableList<One>>()
        for (o in ones) {
            val g = groups.firstOrNull { g -> g[0].extra == o.extra && g.any { x -> o.s.p.start < x.s.p.stop && x.s.p.start < o.s.p.stop } && g.any { x ->
                if (o.extra) x.s.p.title.equals(o.s.p.title, true) else x.name == null || o.name == null || (words(x.name) - asked).intersect(words(o.name) - asked).isNotEmpty() || words(x.name) == words(o.name) } }
            if (g != null) g.add(o) else groups.add(mutableListOf(o))
        }
        return groups.map { g ->
            val first = g.minByOrNull { it.s.p.start }!!.s.p
            Match(g.firstNotNullOfOrNull { it.name.takeIf { _ -> !it.extra } } ?: first.title, first.start, g.maxOf { it.s.p.stop }, g.firstNotNullOfOrNull { kick.find(it.s.p.descr)?.groupValues?.get(1)?.trim() },
                g.flatMap { it.s.channels }.distinctBy { it.id }, g[0].extra)
        }.sortedWith(compareBy({ it.extra }, { it.start }))
    }
}
