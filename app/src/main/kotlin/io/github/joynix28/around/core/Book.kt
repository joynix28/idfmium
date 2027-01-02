// SPDX-License-Identifier: MIT
package io.github.joynix28.around.core

/** Les lignes d'Île-de-France, telles que publiées. Sert partout où une ligne n'est connue que par son numéro. */
object Book {
    private class Pages(val all: Map<String, Line>, val soon: Set<String>, val far: Set<String>, val ease: Map<String, Ease>) { val rer = all.values.filter { it.mode == Mode.RER }.mapTo(HashSet()) { it.name } }
    @Volatile private var pages: Lazy<Pages> = lazyOf(Pages(emptyMap(), emptySet(), emptySet(), emptyMap()))
    private val all get() = pages.value.all
    val lines: Collection<Line> get() = all.values

    /** @param early à l'ouverture de l'application : lu à côté, pendant que l'écran se prépare. Celui qui en a besoin trop tôt attend la fin, et une table abîmée se signale à lui. */
    fun load(tsv: Sequence<String>, early: Boolean = false) { val n = lazy { read(tsv) }; if (early) kotlin.concurrent.thread(name = "lignes") { runCatching { n.value } } else n.value; pages = n }

    private fun read(tsv: Sequence<String>): Pages {
        val s = HashSet<String>(); val f = HashSet<String>(); val e = HashMap<String, Ease>()
        val all = tsv.filter { it.isNotEmpty() && it[0] != '#' }.mapNotNull { row ->
            val c = row.split('\t'); if (c.size < 6) return@mapNotNull null
            val mode = Mode.entries.firstOrNull { it.name == c[2] } ?: Mode.BUS; val color = Tint.hex(c[3]) ?: Tint.fallback(mode)
            if (c.getOrNull(6) == "1") s += c[0]; if (c.getOrNull(7) == "1") f += c[0]; if (c.size > 9 && (c[8].isNotEmpty() || c[9].isNotEmpty())) e[c[0]] = Ease(c[8].toIntOrNull(), c[9].toIntOrNull())
            // « 3B » s'affiche « 3bis », « T3a » reste « T3a ».
            val name = if (mode == Mode.METRO && c[1].endsWith("B")) c[1].dropLast(1) + "bis" else if (mode == Mode.FUNI) "Fun" else c[1]
            Line(c[0], name, mode, color, Tint.hex(c[4])?.takeIf { Tint.contrast(it, color) >= 2.6 } ?: Tint.inkOn(color), c[5])
        }.associateBy { it.id }
        return Pages(all, s, f, e)
    }

    /** Ce que le référentiel dit du confort : 1 oui, 0 non, 2 en partie. */
    class Ease(val cool: Int?, val wheels: Int?)
    fun ease(l: Line): Ease? = pages.value.ease[l.id]
    /** Un train régional qui ne fait que passer en Île-de-France : il ne se dessine pas sur le plan. */
    fun regional(l: Line) = l.id in pages.value.far
    fun isRer(name: String?) = name != null && name in pages.value.rer

    /** Accepte « C01742 », « 1742 », « line:IDFM:C01742 », « STIF:Line::C01742: ». */
    fun id(raw: String?): String? {
        val r = raw ?: return null; var i = r.indexOf('C')
        // Un C et cinq chiffres, où qu'ils soient : cherchés à la main, car chaque plaque de ligne à l'écran passe par ici.
        while (i >= 0 && i + 6 <= r.length) { if ((1..5).all { r[i + it] in '0'..'9' }) return if (r.length == 6) r else r.substring(i, i + 6); i = r.indexOf('C', i + 1) }
        return r.toIntOrNull()?.let { "C" + "$it".padStart(5, '0') }
    }

    operator fun get(raw: String?): Line? = id(raw)?.let { all[it] }
    fun open(l: Line) = l.id !in pages.value.soon

    /** Ce que tout le monde connaît, dans l'ordre des plans. */
    val famous: List<Line> by lazy { all.values.filter { (it.mode.rail || it.mode == Mode.CABLE || it.mode == Mode.FUNI) && !regional(it) && open(it) }.sortedWith(order) }

    val order = compareBy<Line>({ it.mode.ordinal }, { it.name.length > 4 }, { it.name.removePrefix("T").removePrefix("N").takeWhile(Char::isDigit).toIntOrNull() ?: 9999 }, { it.name })

    /** « rer a », « ligne J », « 96 », « t3a », « m14 », « noctilien 151 ». */
    fun search(q: String): List<Line> {
        val p = Words.plain(q); if (p.isEmpty()) return emptyList()
        var want: Set<Mode>? = null; val rest = ArrayList<String>()
        for (w in p.split(' ')) when (w) { "rer" -> want = setOf(Mode.RER); "metro", "m" -> want = setOf(Mode.METRO); "tram", "tramway", "t" -> want = setOf(Mode.TRAM); "bus" -> want = setOf(Mode.BUS, Mode.NIGHT); "noctilien" -> want = setOf(Mode.NIGHT); "train", "transilien" -> want = setOf(Mode.TRAIN, Mode.RER); "ligne", "la", "le" -> {}; else -> rest += w }
        val name = rest.joinToString(""); if (name.isEmpty()) return if (want == null) emptyList() else all.values.filter { it.mode in want }.sortedWith(order).take(20)
        if (name.length > 7) return emptyList()
        fun n(l: Line) = Words.plain(l.name).replace(" ", "")
        val hits = all.values.filter { l -> (want == null || l.mode in want) && open(l) }.mapNotNull { l ->
            val k = n(l); val s = when { k == name -> 3; l.mode == Mode.TRAM && "t$name" == k && want != null -> 3; l.mode == Mode.METRO && "m$k" == name -> 3; l.mode == Mode.NIGHT && want != null && k == "n$name" -> 3; name.length >= 2 && name.any(Char::isDigit) && k.startsWith(name) -> 1; else -> 0 }
            if (s == 0 || name.length == 1 && name[0].isLetter() && !l.mode.heavy) null else l to s
        }
        return hits.sortedWith(compareByDescending<Pair<Line, Int>> { it.second }.thenBy(order) { it.first }).map { it.first }.take(12)
    }
}
