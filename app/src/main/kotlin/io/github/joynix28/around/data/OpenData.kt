// SPDX-License-Identifier: MIT
package io.github.joynix28.around.data

import io.github.joynix28.around.core.*

/** Les données ouvertes embarquées : tout ce que l'application sait sans réseau. Lues une fois, quand on en a besoin. */
class OpenData private constructor(early: Boolean, private val read: (String) -> Sequence<String>) {
    constructor(read: (String) -> Sequence<String>) : this(false, read)
    init { Book.load(read("lignes.tsv"), early) }
    val stops by lazy { StopIndex(read("arrets.tsv")) }
    val stations by lazy { Stations(read("gares.tsv")) }
    val rails by lazy { Rails(read("rails.tsv")) }
    val day by lazy { read("date.tsv").firstOrNull { it.isNotEmpty() && it[0] != '#' }.orEmpty() }

    private fun rows(name: String) = read(name).filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }

    // --- Où monter

    private class Seat(val target: String, val car: Int, val of: Int, val by: String)
    private val seats: Map<String, List<Seat>> by lazy { rows("voitures.tsv").filter { it.size >= 4 }.groupBy({ it[0] }, { Seat(it[1], it[2].toIntOrNull() ?: 0, it[3].toIntOrNull() ?: 0, it.getOrElse(4) { "" }) }) }
    private val exits: Map<String, Exit> by lazy { rows("sorties.tsv").filter { it.size >= 5 }.associate { it[0] to Exit(it[1], it[2], it[3].toDouble(), it[4].toDouble(), it[0]) } }
    fun exit(id: String): Exit? = exits[id]

    private fun board(s: Seat): Board? = if (s.of < 2) null else Board(s.car, s.of, when { s.car <= (s.of + 2) / 3 -> Board.Zone.FRONT; s.car > s.of - (s.of + 2) / 3 -> Board.Zone.BACK; else -> Board.Zone.MIDDLE }, s.by)

    private class Side(val quay: String, val way: Double)
    /** Les quais de RER dont on sait dans quel sens les trains y passent, gare par gare. */
    private val sides: Map<String, List<Side>> by lazy { rows("quais.tsv").filter { it.size >= 3 }.groupBy({ it[1] }, { Side(it[0], it[2].toDouble()) }) }
    /** Le quai lui-même ; ou, quand le service ne donne que la gare, celui où l'on arrive dans ce sens. */
    private fun quays(id: String, way: Double?): Set<String> = if (id in seats) setOf(id) else if (way == null) emptySet() else sides[id].orEmpty().filter { Geo.turn(it.way, way) < 60 }.mapTo(HashSet()) { it.quay }

    /** @param quay où l'on descend, et [way] le cap du train. @param next le quai du véhicule suivant et [nextWay] son cap, sinon on va vers [goal]. */
    fun seat(quay: String?, way: Double?, next: String?, nextWay: Double?, goal: Pt?, wheelchair: Boolean): Pair<Board, Exit?>? {
        val all = quays(quay ?: return null, way).flatMap { seats[it].orEmpty() }.let { l -> if (wheelchair) l.filter { it.by == "A" }.ifEmpty { l } else l }; if (all.isEmpty()) return null
        if (next != null) { val to = (quays(next, nextWay) + next).map { "s$it" }; val l = all.filter { it.target in to }.mapNotNull(::board); return l.firstOrNull()?.takeIf { a -> l.all { it.zone == a.zone } }?.let { it to null } }
        val g = goal ?: return null
        val best = all.mapNotNull { s -> if (s.target[0] == 'a') exits[s.target.substring(1)]?.let { s to it } else null }.minByOrNull { (_, e) -> Geo.meters(g, Pt(e.lat, e.lon)) } ?: return null
        return board(best.first)?.let { it to best.second }
    }

    fun exitsOf(quays: Collection<String>): List<Exit> = quays.flatMap { seats[it].orEmpty() }.mapNotNull { if (it.target[0] == 'a') exits[it.target.substring(1)] else null }.distinct().sortedBy { it.number.toIntOrNull() ?: 99 }

    // --- Où monter, là où personne ne le publie

    /** Un quai de train, dessiné par OpenStreetMap (tools/donnees/portes.py). @param way le cap de son axe. @param drawn ses issues, en mètres depuis son début ; aucune : on ne le connaît pas assez. @param end le bout où la voie finit, -1 son début, 1 sa fin. */
    private class Deck(val pt: Pt, val way: Double, val long: Double, val ids: Set<String>, val tracks: Set<String>, drawn: List<Double>, val end: Int) {
        /** Un quai en impasse dont rien d'autre n'est dessiné se quitte par le bout où la voie finit. */
        val gates = drawn.ifEmpty { if (end == 0) drawn else listOf(if (end > 0) long else 0.0) }
        private val ux = Math.sin(Math.toRadians(way)); private val uy = Math.cos(Math.toRadians(way)); private val k = 111_195 * Math.cos(Math.toRadians(pt.lat))
        /** À combien de mètres d'un point, vu depuis la place [at] de son axe ; du quai entier si elle manque. */
        fun away(p: Pt, at: Double? = null): Double { val x = (p.lon - pt.lon) * k; val y = (p.lat - pt.lat) * 111_195; val d = (at?.minus(long / 2)) ?: (x * ux + y * uy).coerceIn(-long / 2, long / 2); return Math.hypot(x - d * ux, y - d * uy) }
        fun along(w: Double, most: Double) = minOf(Geo.turn(way, w), Geo.turn(way + 180, w)) < most
        /** Où la bonne issue peut tomber le long du train, de 0 en tête à 1 en queue : selon l'endroit où il s'arrête, et sa longueur. @param w le cap du train. */
        fun spots(w: Double, goal: Pt, sizes: List<Int>, link: Boolean): List<Double> { val fore = Geo.turn(way, w) < 90; val dead = end != 0 && (end > 0) == fore
            // Vers une sortie, l'issue la plus proche ; deux presque aussi proches comptent toutes les deux. Pour une correspondance, on ne sait pas laquelle y mène : toutes, sauf dans un terminus, où le hall est au bout.
            val best = gates.minOf { away(goal, it) }; val near = if (link && !dead) gates else gates.filter { away(goal, it) <= best + if (link) 60 else 12 }
            return near.flatMap { g -> val p = if (fore) long - g else g; sizes.flatMap { s -> val t = minOf(s.toDouble(), long); val spare = long - t; (if (dead) listOf(0.0, minOf(30.0, spare)) else listOf(0.0, spare / 2, spare)).map { f -> ((p - f) / t).coerceIn(0.0, 1.0) } } } }
    }
    companion object { /** Un peu plus que la moitié : une voiture d'écart n'égare personne. */ private const val HALF = 0.55
        /** À l'ouverture de l'application : les lignes se lisent à côté, pendant que l'écran se prépare. */ fun early(read: (String) -> Sequence<String>) = OpenData(true, read) }
    /** Ce que toutes ces places permettent de dire : un tiers du train, sinon une moitié, sinon rien. */
    private fun advice(l: List<Double>): Board? { val a = l.minOrNull() ?: return null; val b = l.max()
        return if (b <= 0.38) Board(zone = Board.Zone.FRONT) else if (a >= 0.62) Board(zone = Board.Zone.BACK) else if (a > 0.38 && b < 0.62) Board(zone = Board.Zone.MIDDLE) else if (b <= HALF) Board(zone = Board.Zone.FRONT, half = true) else if (a >= 1 - HALF) Board(zone = Board.Zone.BACK, half = true) else null }
    private val decks: List<Deck> by lazy { rows("portes.tsv").filter { it.size >= 7 }.map { c -> fun set(s: String) = if (s.isEmpty()) emptySet() else s.split(',').toSet()
        Deck(Pt(c[0].toDouble(), c[1].toDouble()), c[2].toDouble(), c[3].toDouble(), set(c[4]), set(c[5]), c[6].split(',').mapNotNull(String::toDoubleOrNull), when (c.getOrElse(7) { "" }) { "<" -> -1; ">" -> 1; else -> 0 }) }.toList() }
    /**
     * À l'avant, au milieu ou à l'arrière : la partie du train qui s'arrête devant la bonne issue ; ou la moitié où elle tombe à coup
     * sûr. Rien si la réponse change trop avec l'endroit où le train s'arrête, avec sa longueur, ou avec le quai quand on ne sait pas lequel ce sera.
     * @param at la gare où l'on descend. @param way le cap du train en y entrant. @param goal où l'on va en sortant, ou l'arrêt du véhicule suivant si c'est une correspondance [link]. @param sizes les longueurs possibles du train.
     */
    fun deck(at: Pt, quay: String?, track: String?, way: Double, goal: Pt, sizes: List<Int>, link: Boolean = false): Board? {
        val here = decks.filter { kotlin.math.abs(it.pt.lat - at.lat) < 0.006 && it.along(way, 30.0) }; fun tracked(l: List<Deck>) = l.filter { track != null && track.uppercase() in it.tracks }.ifEmpty { l }
        // Le quai lui-même ; sinon ceux de sa gare ; sinon ceux d'ici. La voie annoncée départage. Dans un terminus, dont le nom est parfois loin des voies, les quais qui finissent parlent pour les autres.
        fun stubs(l: List<Deck>) = l.filter { it.end != 0 }.takeIf { it.size >= 3 && it.size >= l.size * 0.7 }
        val all = here.filter { quay != null && quay in it.ids }.ifEmpty { tracked(here.filter { quay != null && "z$quay" in it.ids }).let { stubs(it) ?: it } }.ifEmpty { tracked(here.filter { it.away(at) < 120 }).let { stubs(it) ?: it } }.ifEmpty { stubs(here.filter { it.away(at) < 350 }).orEmpty().let(::tracked) }
        return if (all.any { it.gates.isEmpty() }) null else advice(all.flatMap { it.spots(way, goal, sizes, link) }) }

    // --- Confort

    class Comfort(val toilets: Boolean, val pt: Pt, val note: String)
    val comforts: List<Comfort> by lazy { rows("confort.tsv").filter { it.size >= 3 }.map { Comfort(it[0] == "T", Pt(it[1].toDouble(), it[2].toDouble()), it.getOrElse(3) { "" }) }.toList() }

    /** L'affluence habituelle à l'entrée, heure par heure, de 0 à 99. @param day 0 ouvré, 1 samedi, 2 dimanche. */
    private val crowds: Map<String, List<String>> by lazy { rows("affluence.tsv").filter { it.size >= 4 }.associate { it[0] to it.drop(1) } }
    fun crowd(zone: String, day: Int): IntArray? = crowds[zone]?.getOrNull(day)?.takeIf { it.length == 48 }?.let { s -> IntArray(24) { s.substring(it * 2, it * 2 + 2).toInt() } }?.takeIf { a -> a.count { it > 0 } > 8 }
}
