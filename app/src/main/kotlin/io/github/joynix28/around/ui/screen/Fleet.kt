// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.net.*
import io.github.joynix28.around.ui.map.Aim
import io.github.joynix28.around.ui.map.Seen as View
import io.github.joynix28.around.ui.view.*
import kotlinx.coroutines.*

/**
 * Les véhicules en direct : tous, ceux d'une ligne, ou un seul que la carte suit de station en station. En France métropolitaine seulement.
 * @param l une ligne ; null, tout ce qui roule là où l'on regarde. @param near un endroit où elle passe, hors d'Île-de-France. @param first celui que l'on suit d'emblée.
 */
class FleetPage(private val l: Line? = null, private val near: Place? = null, first: Vehicle? = null) : Page(), FleetActions {
    override val map get() = true; private val chart get() = Nav.chart; private val away = l != null && Graph.repo.away(l)
    private var fleet = Fleet(); private var runs: List<Prim.Run> = emptyList(); private var at = 0L; private var rest = 0L
    private var shown by mutableStateOf<List<Vehicle>?>(null); private var far by mutableStateOf(false); private var error by mutableStateOf<String?>(null); /** La France métropolitaine n'est pas sur la carte, ou cette ligne n'y passe pas. */ private var abroad by mutableStateOf(false)
    private var chosen by mutableStateOf(first); private var run by mutableStateOf<Prim.Run?>(null); private var aboard by mutableStateOf(false); private var lost = 0L

    /** Un véhicule qu'il faut aller chercher : la vue de toute une région n'a besoin ni des bus, ni du détail des rues. */
    private suspend fun load(v: View?) { if (l == null) { if (v != null) fleet = Graph.repo.fleet(v.a, v.b, v.zoom); return }
        val r = if (Graph.repo.prim.ready && !away) attempt { Graph.repo.runs(l.id) }.getOrNull().orEmpty() else emptyList(); runs = r; if (r.isEmpty()) { val h = if (away) near?.let { Graph.repo.hops(l, it) }.orEmpty() else Graph.repo.hops(l); fleet = aside { Fleet(h) } } }
    /** Faut-il redemander ? Souvent, pour rester en direct ; tout de suite, quand on regarde ailleurs ou de bien plus près. Après un échec, le réseau souffle un peu. */
    private fun old(v: View?, now: Long): Boolean = now > rest && if (l != null) now - at > 45_000 else v != null && !fleet.covers(Area(v.a, v.b), Repo.depth(v.zoom), now)

    @Composable
    override fun Show(pad: PaddingValues) { val now = rememberNow(1_000); val prefs by Graph.store.prefs.collectAsState(); val kinds = prefs.fleet
        LaunchedEffect(Unit) { chart.hold { choose(it) }; if (l == null) { if (chosen == null) chart.seen?.let { if (it.zoom > 14.5 || it.zoom < 5) chart.go(it.centre, 13.2) }; return@LaunchedEffect }
            chart.line = l; val rail = withContext(Dispatchers.Default) { Graph.open.rails.segments(l.id).flatten() }; val fit = chosen == null; if (fit) chart.fit(rail.ifEmpty { Graph.open.stops.on(l).map { Pt(it.lat.toDouble(), it.lon.toDouble()) } })
            // Un bus, ou une ligne d'une autre ville : son tracé rue par rue vient de ses propres courses.
            if (rail.isEmpty()) attempt { Graph.repo.trace(l, near) }.onSuccess { t -> chart.shape = t.map { x -> x.path.ifEmpty { x.calls.map { it.pt } } }; if (away) { chart.stops = t.flatMap { it.calls }.map { it.place() }.distinctBy { it.key }; abroad = aside { t.isNotEmpty() && t.none { mainland(it.calls) } } }; if (fit) chart.fit(chart.shape.flatten()) }.onFailure { error = it.say } }
        // Rien ne glisse sous une page que l'on a quittée.
        DisposableEffect(Unit) { onDispose { chart.ride = null } }
        Seen { if (Graph.where.allowed) Graph.where.follow(5_000).collect { chart.me = it } }
        Seen { while (true) { val t = System.currentTimeMillis(); val v = chart.seen; if (!chart.moving && (l != null || v != null) && old(v, t)) attempt { load(v) }.onSuccess { error = null; at = t }.onFailure { error = it.say; rest = System.currentTimeMillis() + 5_000 }; delay(400) } }
        // Celui que l'on suit : sa course entière, redemandée souvent.
        Seen(chosen?.id) { val c = chosen ?: return@Seen; while (true) { val r = attempt { if (Open.isTrip(c.id)) Open.run(c.id, c.pt) else Graph.repo.runs(c.line.id).firstOrNull { it.id == c.id } }.getOrNull(); if (r != null && chosen?.id == c.id) run = r; delay(if (r == null) 8_000 else 25_000) } }
        LaunchedEffect(run) { chart.journey = run?.drawn(System.currentTimeMillis()) }
        Seen(kinds, prefs.calm, chosen?.id, aboard) { while (true) { tick(kinds, prefs.calm); delay(if (prefs.calm) 1_000 else if (chosen != null) 500 else if ((shown?.size ?: 0) < 160) 400 else 1_000) } }
        val c = chosen; val s = FleetState(kinds, l, shown?.size, shown.orEmpty().count { it.live }, far, error, c?.let { Follow(it, run?.takeIf { r -> r.id == c.id }?.calls.orEmpty().filter { x -> !x.skipped && maxOf(x.dep ?: 0, x.arr ?: 0) > now }) }, !chart.free, aboard, abroad)
        Box(Modifier.fillMaxSize()) { GlassBack(pad); MapCorner(pad) { Phone.locate { ok -> if (ok) scope.launch { Graph.where.now()?.let { drop(); chart.me = it; chart.go(it.pt, 14.5) } } } }; MapPanel(pad) { FleetPanel(s, now, this@FleetPage) } }
    }

    /** Un instant de la carte. @param one celui que l'on suit, et [next] sa place dans une seconde. */
    private class Scene(val all: List<Vehicle>, val one: Vehicle?, val next: Vehicle?, val abroad: Boolean)
    private suspend fun tick(kinds: Set<Kin>, calm: Boolean) { val t = System.currentTimeMillis(); val v = chart.seen?.let { Area(it.a, it.b) }; val c = chosen; val own = run?.takeIf { it.id == c?.id }; val rs = runs; val f = fleet
        val s = withContext(Dispatchers.Default) { val a = if (rs.isNotEmpty()) Graph.repo.place(rs, t) else f.at(t); val ride = own ?: rs.firstOrNull { it.id == c?.id }
            fun one(at: Long) = if (c == null) null else if (ride != null) Graph.repo.place(listOf(ride), at).firstOrNull()?.copy(id = c.id, live = ride.live) else f.one(c.id, at)
            Scene((if (l != null) a else a.filter { y -> Kin.of(y.line.mode) in kinds && (v == null || y.pt in v) }).sortedBy { it.line.mode.ordinal }.take(if (c != null) 220 else 600), one(t), if (calm) null else one(t + 1_000), if (l != null) abroad else v != null && Lands.mainland(v) == null) }
        shown = if (at == 0L && s.all.isEmpty()) null else s.all; far = l == null && (chart.seen?.zoom ?: 20.0) < 9.4; abroad = s.abroad
        // Pendant le calcul, on a pu en choisir un autre, ou ne plus le suivre : seul celui d'avant est concerné.
        if (c != null && chosen?.id == c.id) { val one = s.one
            if (one != null && !Lands.metropole(one.pt)) { drop(); Nav.tell(tr("Ce véhicule a quitté la France métropolitaine.", "This vehicle has left mainland France.")) }
            // Il n'est plus nulle part : sa course est finie, ou le réseau l'a oublié.
            else if (one != null) { chosen = one; lost = 0 } else if (lost == 0L) lost = t else if (t - lost > 20_000) { drop(); Nav.tell(tr("Ce véhicule a fini sa course.", "This vehicle has finished its trip.")) } }
        val now = chosen; val zoom = if (aboard) 17.0 else if (now?.line?.mode == Mode.TGV) 12.5 else 15.2; chart.chosen = now?.id; chart.vehicles = s.all.filter { it.id != now?.id }.asReversed() + listOfNotNull(now.takeIf { calm })
        // La carte sait où il est et où il sera : elle le fait glisser entre les deux. Sans animations, elle le pose, une fois par seconde.
        chart.ride = if (now == null || calm) null else Ride(now, s.next?.takeIf { it.id == now.id } ?: now, t, t + 1_000, zoom, aboard)
        if (calm && now != null && !chart.free) chart.aim = Aim(listOf(now.pt), zoom, quick = true, up = now.heading.takeIf { aboard }, tilt = if (aboard) 58.0 else 0.0) }

    private fun choose(v: Vehicle) { if (chosen?.id != v.id) run = null; chosen = v; lost = 0; chart.free = false }
    override fun leave() { chart.chosen = null; chart.ride = null; super.leave() }
    override fun step(): Boolean { if (chosen == null || Nav.stack.size < 1) return false; drop(); return true }
    override fun kind(k: Kin) { Graph.store.set { p -> p.copy(fleet = (if (k in p.fleet) p.fleet - k else p.fleet + k).ifEmpty { Kin.entries.toSet() }) } }
    override fun line() { Nav.sheet = { FleetLines { x -> Nav.sheet = null; if (l == null) Nav.open(FleetPage(x)) else Nav.swap(FleetPage(x)) } } }
    override fun list() { val m = chart.seen?.centre; val v = shown.orEmpty().sortedWith(compareBy({ it.line.mode.ordinal }, { it.line.name.padStart(6) }, { m?.let { p -> Geo.meters(p, it.pt) } ?: 0.0 })).take(300); Nav.sheet = { FleetList(v) { x -> Nav.sheet = null; choose(x) } } }
    override fun aboard() { aboard = !aboard; chart.free = false }
    override fun hold() { chart.free = false }
    override fun stops() { chosen?.let { v -> Nav.sheet = { VehicleSheet(v.copy(calls = run?.calls ?: v.calls), follow = false) } } }
    /** On ne le suit plus : la carte reste où elle est, et remet le nord en haut. */
    override fun drop() { val c = chosen; val z = chart.ride?.zoom ?: 15.0; chosen = null; run = null; aboard = false; chart.ride = null; chart.journey = null; chart.chosen = null
        if (c != null && !chart.free) chart.go(c.pt, minOf(z, 15.0)) else if (chart.bearing != 0f) chart.seen?.let { chart.go(it.centre, minOf(it.zoom, 15.0)) } }
    override fun page(l: Line) = Nav.open(LinePage(l, 1, near))
    override fun france() { chart.go(listOfNotNull(Graph.where.fresh(3_600_000)?.pt, Graph.store.mine.value.home?.pt).firstOrNull(Lands::metropole) ?: Pt(48.8606, 2.3470), 13.2) }
}
