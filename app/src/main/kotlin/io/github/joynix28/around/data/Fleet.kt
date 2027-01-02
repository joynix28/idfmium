// SPDX-License-Identifier: MIT
package io.github.joynix28.around.data

import io.github.joynix28.around.core.*
import io.github.joynix28.around.net.Open

/** Ce que l'on choisit de voir rouler. */
enum class Kin(val modes: Set<Mode>) {
    METRO(setOf(Mode.METRO)), RER(setOf(Mode.RER)), TRAIN(setOf(Mode.TRAIN)), TGV(setOf(Mode.TGV)), TRAM(setOf(Mode.TRAM, Mode.CABLE, Mode.FUNI)), BUS(setOf(Mode.BUS, Mode.NIGHT, Mode.COACH));
    fun label() = when (this) { TRAIN -> tr("Trains", "Trains"); TRAM -> tr("Trams", "Trams"); else -> modes.first().label() }
    companion object { fun of(m: Mode) = entries.firstOrNull { m in it.modes } }
}

/**
 * Tout ce qui roule dans un morceau de carte. Chaque véhicule y est décrit entre deux arrêts : entre deux descriptions, il
 * est à quai, et il y reste jusqu'à son départ. Sa place se recalcule à chaque instant, sans rien redemander.
 * Seule la France métropolitaine est suivie en direct : ailleurs, rien ne se montre, et un train qui passe la frontière s'efface avec elle.
 * @param area le cadre demandé, un peu plus large que l'écran. @param depth avec quelle finesse. @param made quand.
 */
class Fleet(hops: List<Open.Hop> = emptyList(), val area: Area? = null, val depth: Pair<Double, Int>? = null, val made: Long = 0) {
    /** @param border elle passe la frontière : sa place se vérifie à chaque instant. */
    private class Trip(val hops: List<Open.Hop>, val border: Boolean)
    private val trips: Map<String, Trip> = hops.groupBy { it.id }.mapNotNull { (id, l) -> val home = l.flatMap { listOf(it.from, it.to) }.map { Lands.metropole(it.pt) }; if (home.none { it }) null else id to Trip(l.sortedBy { it.start }, !home.all { it }) }.toMap()
    private fun Trip.at(now: Long) = place(hops, now)?.takeIf { !border || Lands.metropole(it.pt) }
    fun at(now: Long): List<Vehicle> = trips.values.mapNotNull { it.at(now) }
    /** Un seul, par son numéro. */
    fun one(id: String, now: Long): Vehicle? = trips[id]?.at(now)
    private fun place(l: List<Open.Hop>, now: Long): Vehicle? {
        l.firstOrNull { now >= it.start && now < it.end }?.let { return it.at(now) }
        val next = l.firstOrNull { it.start > now }; val last = l.lastOrNull { it.end <= now }
        // Parti de nulle part ou arrivé au bout : on ne le montre qu'autour de cette heure-là.
        return if (next != null && (last != null || next.start - now < REST)) next.wait(false) else if (last != null && now - last.end < REST) last.wait(true) else null
    }
    /** Ce cadre-là se lit encore ici, sans rien redemander : il y est tout entier, aussi finement, et depuis peu. */
    fun covers(a: Area, d: Pair<Double, Int>, now: Long) = area != null && depth != null && depth.first == d.first && depth.second >= d.second && now - made in 0..FRESH && a in area
    companion object { private const val REST = 40_000L; /** Au-delà, les retards ont pu changer. */ const val FRESH = 45_000L }
}

/** Ces arrêts passent par la France métropolitaine : ce qui les dessert se suit en direct, au moins là. */
fun mainland(calls: List<Call>) = calls.any { Lands.metropole(it.pt) }

/**
 * Un véhicule qui glisse d'une place à la suivante, au lieu de sauter de l'une à l'autre. @param a où il est à [from]. @param b où il sera à [to].
 * @param zoom de quelle hauteur la carte le suit ; null, elle le regarde passer. @param aboard elle le suit au ras du sol, dans son sens.
 */
class Ride(val a: Vehicle, val b: Vehicle, private val from: Long, private val to: Long, val zoom: Double? = null, val aboard: Boolean = false) {
    private fun part(now: Long) = ((now - from).toDouble() / (to - from).coerceAtLeast(1)).coerceIn(0.0, 1.0)
    fun pt(now: Long): Pt { val k = part(now); return Pt(a.pt.lat + (b.pt.lat - a.pt.lat) * k, a.pt.lon + (b.pt.lon - a.pt.lon) * k) }
    fun heading(now: Long): Double = Geo.swing(a.heading, b.heading, part(now))
}

/** Le véhicule que l'on suit, à cet instant. @param calls ses arrêts à venir. */
class Follow(val v: Vehicle, val calls: List<Call>) {
    /** Ce qu'il fait, en une phrase. */
    fun words(now: Long): String { val t = v.nextTime ?: return v.next; val s = ((t - now) / 1000).coerceAtLeast(0); val left = if (s < 60) tr("$s s", "$s s") else Times.span(((s + 30) / 60).toInt())
        return if (v.halt) tr("À l'arrêt à ", "Stopped at ") + v.next + (if (s > 4) tr(", repart dans ", ", leaves in ") + left else "") else tr("Vers ", "To ") + v.next + if (s > 4) tr(", dans ", ", in ") + left else tr(", à l'approche", ", arriving") }
}
