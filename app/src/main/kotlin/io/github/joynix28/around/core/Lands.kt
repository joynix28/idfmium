// SPDX-License-Identifier: MIT
package io.github.joynix28.around.core

import java.util.Locale

/** Un contour que l'on peut dessiner, et dont on sait dire s'il contient un point. */
class Outline(val rings: List<List<Pt>>) {
    val south = rings.minOf { r -> r.minOf { it.lat } }; val north = rings.maxOf { r -> r.maxOf { it.lat } }; val west = rings.minOf { r -> r.minOf { it.lon } }; val east = rings.maxOf { r -> r.maxOf { it.lon } }
    operator fun contains(p: Pt): Boolean { if (p.lat !in south..north || p.lon !in west..east) return false
        return rings.any { r -> var on = false; var j = r.lastIndex; for (i in r.indices) { val a = r[i]; val b = r[j]; if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) on = !on; j = i }; on } }
    /** À combien de mètres de son bord est ce point. */
    fun off(p: Pt): Double { val k = Math.cos(Math.toRadians(p.lat)) * 111_320; fun side(a: Pt, b: Pt): Double { val x = (a.lon - p.lon) * k; val y = (a.lat - p.lat) * 110_540; val u = (b.lon - p.lon) * k - x; val v = (b.lat - p.lat) * 110_540 - y; val n = u * u + v * v; val t = if (n == 0.0) 0.0 else (-(x * u + y * v) / n).coerceIn(0.0, 1.0); return Math.hypot(x + t * u, y + t * v) }
        return rings.minOf { r -> r.indices.minOf { side(r[it], r[(it + 1) % r.size]) } } }
    /** Ce contour se voit-il dans ce cadre ? */
    fun meets(a: Area) = a.low.lat <= north && a.high.lat >= south && a.low.lon <= east && a.high.lon >= west && (listOf(a.mid, a.low, a.high, Pt(a.low.lat, a.high.lon), Pt(a.high.lat, a.low.lon)).any { it in this } || rings.any { r -> r.any { it in a } })
}

/** Les pays et les régions de France, avec leurs contours. Lus dans l'application, sans réseau, la première fois qu'on les demande. */
object Lands {
    class Region(val code: String, val name: String, shape: () -> Outline) { val shape by lazy(shape) }
    @Volatile var read: (String) -> Sequence<String> = { emptySequence() }
    private fun rows(n: String) = read(n).filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }.toList()
    private fun shape(l: List<String>, fine: Int = 3) = Outline(l.map { Geo.decode(it, fine) })
    val shapes: Map<String, Outline> by lazy { rows("pays.tsv").filter { it.size > 1 }.associate { it[0] to shape(it.drop(1)) } }
    /** Le reste de la Terre, à grands traits, pour la mappemonde. L'outre-mer et les îles lointaines des pays d'Europe y sont aussi. */
    val far: Map<String, Outline> by lazy { rows("terre.tsv").filter { it.size > 1 }.associate { it[0] to shape(it.drop(1), 2) } }
    val regions: List<Region> by lazy { rows("regions.tsv").filter { it.size > 2 }.map { r -> Region(r[0], r[1]) { shape(r.drop(2)) } } }

    /** Le nom du pays dans la langue de l'application. */
    fun name(code: String): String = Locale("", code).getDisplayCountry(Lang.locale).ifEmpty { code }

    /** L'outre-mer, à grands traits : ces îles sont loin de tout voisin. */
    private fun islands(p: Pt) = p.lat in -21.6..-20.7 && p.lon in 55.1..55.95 || p.lat in -13.2..-12.4 && p.lon in 44.8..45.5 || p.lat in 14.3..16.6 && p.lon in -61.9..-60.7 || p.lat in 17.8..18.2 && p.lon in -63.2..-62.7 || p.lat in 2.0..6.0 && p.lon in -54.7..-51.5 || p.lat in 46.7..47.2 && p.lon in -56.5..-56.0 || p.lat in -23.5..-19.0 && p.lon in 163.0..168.5 || p.lat in -28.0..-7.0 && p.lon in -155.0..-134.0
    @Volatile private var last: Pair<Pt, String?>? = null
    /** Le pays de ce point. Un point en mer, tout près d'une côte simplifiée, n'en a pas : on garde alors le plus proche à dix kilomètres. */
    fun at(p: Pt): String? { last?.takeIf { Geo.meters(it.first, p) < 300 }?.let { return it.second }
        val c = when { islands(p) -> "FR"; else -> shapes.entries.firstOrNull { p in it.value }?.key ?: listOf(0.0, 90.0, 180.0, 270.0).firstNotNullOfOrNull { b -> val q = Geo.move(p, b, 6_000.0); shapes.entries.firstOrNull { q in it.value }?.key } }
        last = p to c; return c }
    fun french(p: Pt) = at(p) == "FR"
    fun region(p: Pt): Region? = regions.firstOrNull { p in it.shape }

    // --- La France métropolitaine : là où les véhicules se suivent en direct

    private val overseas = setOf("01", "02", "03", "04", "06")
    private val home: List<Outline> by lazy { regions.filter { it.code !in overseas }.map { it.shape } }
    private fun abroad(p: Pt) = shapes.any { (c, o) -> c != "FR" && p in o }
    private val told = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    /**
     * Ce point est-il en France métropolitaine, Corse et îles comprises ? Les contours des régions, ceux de l'IGN, tranchent à trois cents
     * mètres près : Kehl, Genève, Monaco et Vintimille n'en sont pas. Plus loin d'eux il n'y a que la mer : une île ou un bac en est encore,
     * tant qu'aucun autre pays n'est autour.
     */
    fun metropole(p: Pt): Boolean { if (Geo.inIdf(p)) return true; if (!Geo.inFrance(p)) return false
        // Les contours ont trois décimales : deux points à moins de cent mètres ont la même réponse, gardée une fois pour toutes.
        val la = Math.round(p.lat * 1_000).toInt(); val lo = Math.round(p.lon * 1_000).toInt(); val k = la * 20_000 + lo + 6_000; told[k]?.let { return it }; val q = Pt(la / 1_000.0, lo / 1_000.0)
        val yes = home.any { q in it } || !abroad(q) && home.minOfOrNull { it.off(q) }.let { m -> m != null && (m < 330 || m < 17_000 && (0 until 360 step 45).none { b -> abroad(Geo.move(q, b.toDouble(), 6_000.0)) || abroad(Geo.move(q, b.toDouble(), 12_000.0)) }) }
        if (told.size > 40_000) told.clear(); told[k] = yes; return yes }
    /** Ce que ce cadre montre de la métropole, avec vingt kilomètres de mer autour : rien d'autre n'est à demander. Null quand il n'en montre rien. */
    fun mainland(a: Area): Area? { val l = home.filter { it.meets(a) }; if (l.isEmpty()) return a.takeIf { metropole(it.mid) }
        return Area(Pt(maxOf(a.low.lat, l.minOf { it.south } - 0.2), maxOf(a.low.lon, l.minOf { it.west } - 0.28)), Pt(minOf(a.high.lat, l.maxOf { it.north } + 0.2), minOf(a.high.lon, l.maxOf { it.east } + 0.28))) }
}
