// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.screen

import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.net.*
import io.github.joynix28.around.ui.kit.*
import io.github.joynix28.around.ui.view.*
import io.github.joynix28.around.widget.Family
import kotlinx.coroutines.*

// --- Un arrêt

class StopPage(private val p: Place) : Page(), StopActions {
    private var table by mutableStateOf<Table?>(null); private var busy by mutableStateOf(false); private var error by mutableStateOf<String?>(null); private var only by mutableStateOf<String?>(null); private var alerts by mutableStateOf<List<Pair<Line, Alert>>>(emptyList()); private var lifts by mutableStateOf<List<Alert>>(emptyList())
    private val row = Graph.open.stops.find(p.zone); private var lines by mutableStateOf(row?.let(Graph.open.stops::lines).orEmpty().distinctBy { if (Book.regional(it)) it.name else it.id }); private val known = lines.isNotEmpty(); private var toilets by mutableStateOf<List<String>>(emptyList()); private var exits by mutableStateOf<List<Exit>>(emptyList()); private var crowd by mutableStateOf<IntArray?>(null)
    init {
        scope.launch(Dispatchers.Default) {
            if (lines.any { it.mode.rail }) toilets = Graph.open.comforts.filter { it.toilets && Geo.meters(p.pt, it.pt) < 260 }.map { it.note }.filter { it.isNotEmpty() }.distinct()
            row?.let { r -> exits = Graph.open.exitsOf(Graph.open.stops.quays(r)) }
            p.zone?.let { z -> crowd = Graph.open.crowd(z, dayKind()) }
        }
    }
    private fun dayKind(): Int { val d = System.currentTimeMillis().paris().dayOfWeek.value; return if (d == 7) 2 else if (d == 6) 1 else 0 }
    private suspend fun load(ttl: Long = 20_000) { busy = true; attempt { Graph.repo.departures(p, ttl) }.onSuccess { table = it; error = null }.onFailure { error = it.say }; busy = false }
    @Composable
    override fun Show(pad: PaddingValues) { val now = rememberNow(5_000); val mine by Graph.store.mine.collectAsState()
        Seen { while (true) { load(); delay(30_000) } }
        // Hors d'Île-de-France, le service ouvert connaît aussi les lignes qui ne passent pas en ce moment.
        Seen { if (!known && lines.isEmpty()) attempt { Open.lines(p.pt, 140) }.onSuccess { l -> lines = l.sortedWith(compareBy({ it.mode.ordinal }, { it.name.length }, { it.name })) } }
        Seen { if (!known) attempt { Open.news(p.pt, 220) }.onSuccess { m -> val n = System.currentTimeMillis(); alerts = m.mapNotNull { (l, a) -> a.filter { it.active(n) && it.level != Level.LIFT }.minByOrNull { it.level.ordinal }?.takeIf { troubled(it) || it.unsure }?.let { l to it } }.sortedBy { it.second.level }; lifts = m.values.flatten().filter { it.level == Level.LIFT && it.active(n) }.distinctBy { it.title } }
            else attempt { Graph.repo.traffic(only = lines) }.onSuccess { t -> val n = System.currentTimeMillis(); alerts = lines.mapNotNull { l -> state(t, l.id, n)?.takeIf(::troubled)?.let { l to it } }.sortedBy { it.second.level }; lifts = lines.flatMap { t.by[it.id].orEmpty() }.filter { it.level == Level.LIFT && it.active(n) && it.stops.any { s -> Words.alike(s, p.name) > 0.8 } }.distinctBy { it.title } } }
        StopView(StopState(p, all(), table, busy, error, mine.watches.any { it.stop.key == p.key }, only, alerts, crowd, now.paris().hour, toilets, exits, lifts), now, this, pad)
    }
    /** Celles que le téléphone connaît, ou celles que l'on voit passer, puis toutes les autres. */
    private fun all(): List<Line> = if (known) lines else (table?.departures?.map { it.line }.orEmpty() + lines).distinctBy { if (it.mode.heavy) it.name else it.id }
    override fun sheet() { val l = all().filter { only == null || it.id == only }; when { l.size == 1 -> Nav.open(SheetPage(p, l[0])); l.isNotEmpty() -> Nav.sheet = { PickLine(p, l) } } }
    override fun back() { Nav.back() }
    override fun save() { val old = Graph.store.mine.value.watches.filter { it.stop.key == p.key }; if (old.isNotEmpty()) Graph.store.keep { it.copy(watches = it.watches - old.toSet()) } else { Graph.store.keep { it.copy(watches = it.watches + Watch(id(), p, only)) }; Nav.tell(tr("Ajouté à vos arrêts", "Added to your stops")) } }
    override fun from() = Nav.search { to -> Nav.back(); Nav.go(to, p) }
    override fun to() = Nav.go(p)
    override fun screen() = Nav.open(ScreenPage(Watch("", p, only)))
    override fun only(id: String?) { only = id }
    override fun line(l: Line) = Nav.open(LinePage(Book[l.id] ?: l, near = p))
    override fun open(d: Departure) { Nav.sheet = { DepartureSheet(p, d) } }
    override fun retry() { scope.launch { load(4_000) } }
    override fun widget() = Nav.open(WidgetsPage(Family.STOP, Watch(id(), p, only)))
    override fun alert(a: Alert, l: Line?) { Nav.sheet = { AlertSheet(a, l) } }
}

/** L'écran de la gare. Reste allumé ; se tourne en largeur. */
class ScreenPage(private var w: Watch) : Page(), ScreenActions { private val p = w.stop; override val full get() = true; override val night get() = true
    private var table by mutableStateOf<Table?>(null); private var via by mutableStateOf<Map<String, List<String>>>(emptyMap()); private var only by mutableStateOf(w.line); private var toward by mutableStateOf(w.toward); private var kind by mutableStateOf(w.kind); private var platform by mutableStateOf(w.platform); private var messages by mutableStateOf<List<String>>(emptyList()); private val lines = Graph.open.stops.find(p.zone)?.let(Graph.open.stops::lines).orEmpty()
    @Composable
    override fun Show(pad: PaddingValues) { val now = rememberNow(1_000); val view = LocalView.current; val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
        DisposableEffect(Unit) { view.keepScreenOn = true; val a = Phone.activity; a?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER; onDispose { view.keepScreenOn = false; a?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
        Seen { while (true) { attempt { Graph.repo.departures(p, 20_000) }.onSuccess { table = it }; delay(25_000) } }
        // Les gares desservies par chaque train, d'après la marche de toute la ligne.
        Seen(table == null, only) { val t = table ?: return@Seen; val l = t.departures.filter { it.line.mode.heavy && (only == null || it.line.id == only) }.map { it.line.id }.distinct().take(3); while (true) { l.forEach { id -> attempt { Graph.repo.runs(id) }.onSuccess { r -> via = via + r.mapNotNull { x -> val i = x.calls.indexOfFirst { it.zone == p.zone }.takeIf { it >= 0 } ?: return@mapNotNull null; x.id to x.calls.drop(i + 1).filter { !it.skipped }.map { it.name } } + r.mapNotNull { x -> val i = x.calls.indexOfFirst { it.zone == p.zone }.takeIf { it >= 0 } ?: return@mapNotNull null; "${x.line.id}@${x.mission}@${(x.calls[i].depPlan ?: x.calls[i].arrPlan ?: 0) / 60_000}" to x.calls.drop(i + 1).filter { !it.skipped }.map { it.name } } } }; delay(60_000) } }
        Seen { if (lines.isNotEmpty()) attempt { Graph.repo.traffic(only = lines) }.onSuccess { t -> val n = System.currentTimeMillis(); messages = lines.mapNotNull { l -> state(t, l.id, n)?.takeIf(::troubled)?.let { Words.cap(l.words()) + " : " + it.title } } } }
        val raw = table?.departures.orEmpty(); val kinds = Boards.kinds(Boards.modes(lines, raw)); val show = kind ?: raw.firstOrNull { it.line.id == only }?.let { d -> kinds.firstOrNull { it.has(d.line.mode) } } ?: Boards.first(Boards.modes(lines, raw))
        val all = Boards.pick(raw, null, show, now); val rows = Boards.pick(all, Watch("", p, only, toward, platform = platform), null, now).map { d -> val v = via[d.trip] ?: via["${d.line.id}@${d.mission}@${(d.plan ?: d.time) / 60_000}"]; if (v.isNullOrEmpty()) d else d.copy(via = v) }
        ScreenView(ScreenState(p, rows, table?.at ?: now, table?.stale == true, messages, all.map { it.line }.distinctBy { it.id }.sortedWith(Book.order), only, kinds, show, Boards.platforms(all, null), platform, toward, table != null), now, wide, this, pad)
    }
    override fun back() { Nav.back() }
    override fun only(id: String?) { only = id; toward = null }
    override fun kind(k: Show) { kind = k; only = null; toward = null; platform = null }
    override fun platform(v: String?) { platform = v }
    override fun toward(t: String?) { toward = t }
    override fun widget() = Nav.open(WidgetsPage(Family.BOARD, Watch(id(), p, only, toward, kind, platform)))
}

// --- Trafic

class TrafficPage : Page(), TrafficActions {
    override val tab get() = 2; private var t by mutableStateOf<Prim.Traffic?>(Graph.repo.lastTraffic); private var busy by mutableStateOf(false); private var error by mutableStateOf<String?>(null)
    private suspend fun load(force: Boolean = false) { busy = true; attempt { Graph.repo.traffic(force) { x -> if (t == null || t?.open == true) t = x } }.onSuccess { t = it; error = null }.onFailure { error = it.say }; busy = false }
    @Composable
    override fun Show(pad: PaddingValues) { val now = rememberNow(20_000); val mine by Graph.store.mine.collectAsState(); val turn by Graph.vault.keys.collectAsState(); Seen(turn) { while (true) { load(); delay(120_000) } }; TrafficView(TrafficState(t, mine.lines, busy, error, !Graph.repo.prim.ready), now, this, pad) }
    override fun line(l: Line) = Nav.open(LinePage(l))
    override fun retry() { scope.launch { load(true); if (error == null) Nav.tell(tr("Trafic à jour", "Traffic up to date")) } }
    override fun keys() = Nav.open(KeysPage())
    override fun papers() = Nav.open(PapersPage())
    override fun fleet() = Nav.open(FleetPage())
    override fun find() = Nav.search(tr("Numéro de ligne, arrêt", "Line number, stop"), here = false) { p -> Nav.back(); Nav.stop(p) }
}

/** @param near un endroit où elle passe : hors d'Île-de-France, c'est par là qu'on la retrouve. */
class LinePage(private val l: Line, start: Int = 0, private val near: Place? = null) : Page(), LineActions { private val away = Graph.repo.away(l); /** Ses véhicules ne se suivent qu'en France métropolitaine ; une ligne qui n'y passe pas garde tout le reste. */ private var home by mutableStateOf(near == null || !away || Lands.metropole(near.pt))
    /** Où sont ses véhicules, à tout instant : leurs heures se redemandent de temps en temps, leurs places se recalculent entre deux. */
    private suspend fun look(): (Long) -> List<Vehicle> { val r = if (Graph.repo.prim.ready && !away) attempt { Graph.repo.runs(l.id) }.getOrNull() else null; if (r != null) return { t -> Graph.repo.place(r, t) }
        val h = if (!away) Graph.repo.hops(l) else if (near != null) Graph.repo.hops(l, near) else emptyList(); return { t -> h.mapNotNull { it.at(t) }.distinctBy { it.id }.filter { Lands.metropole(it.pt) } } }
    private var part by mutableIntStateOf(start); private var alerts by mutableStateOf<List<Alert>?>(null); private var ways by mutableStateOf<List<Pair<String, List<Call>>>?>(null); private var vehicles by mutableStateOf<List<Vehicle>?>(null); private var sheets by mutableStateOf<List<Places.Sheet>?>(null); private var at by mutableLongStateOf(System.currentTimeMillis()); private val errors = mutableStateMapOf<String, String>(); private var turn by mutableIntStateOf(0)
    @Composable
    override fun Show(pad: PaddingValues) { val now = rememberNow(5_000); val mine by Graph.store.mine.collectAsState()
        Seen(turn) { while (true) { attempt { if (away && near != null) Graph.repo.news(l, near) else Graph.repo.traffic(only = listOf(l)) }.onSuccess { alerts = it.by[l.id].orEmpty().sortedWith(compareBy({ x -> x.level }, { x -> !x.whole })); at = it.at; errors -= "trafic" }.onFailure { errors["trafic"] = it.say }; delay(120_000) } }
        Seen(part, turn, home) { if (part == 1 || part == 3) { launch { if (ways == null) attempt { if (away && near != null) Graph.repo.ways(l, near) else Graph.repo.ways(l) }.onSuccess { w -> if (away) home = aside { w.any { mainland(it.second) } }; ways = w; errors -= "plan" }.onFailure { errors["plan"] = it.say } }
            if (part == 1 && home) while (true) { val f = attempt { look() }.getOrNull(); if (f == null) { delay(10_000); continue }; at = System.currentTimeMillis(); repeat(6) { vehicles = aside { f(System.currentTimeMillis()) }; delay(5_000) } } } else if (part == 2 && sheets == null) sheets = attempt { Places.sheets(l.id) }.getOrDefault(emptyList()) }
        LineView(LineState(l, alerts, ways, vehicles, sheets, l.id in mine.lines, at, errors, away = away, home = home), now, part, { part = it }, this, pad)
    }
    override fun back() { Nav.back() }
    override fun mine() { val on = l.id in Graph.store.mine.value.lines; Graph.store.keep { it.copy(lines = if (on) it.lines - l.id else it.lines + l.id) }; io.github.joynix28.around.notify.Planner.set(Graph.app); if (!on) { Nav.tell(tr("Vous serez prévenu si la ligne est perturbée.", "You will be told if the line is disrupted.")); if (!io.github.joynix28.around.notify.Notices.allowed(Graph.app) && android.os.Build.VERSION.SDK_INT >= 33) Phone.ask("android.permission.POST_NOTIFICATIONS") } }
    override fun stop(c: Call) = Nav.open(StopPage(c.known()))
    override fun times(c: Call, toward: String) = Nav.open(SheetPage(c.known(), l, toward))
    override fun vehicle(v: Vehicle) = Nav.open(FleetPage(l, near, v))
    override fun sheet(s: Places.Sheet) = Nav.open(PaperPage(Papers.Paper(s.name, s.url)))
    override fun map() = Nav.open(FleetPage(l, near))
    override fun retry() { turn++ }
    override fun keys() = Nav.open(KeysPage())
}

/** La course entière d'un véhicule, telle que la carte dessine un trajet. */
suspend fun Prim.Run.drawn(at: Long): Journey { val path = path.ifEmpty { withContext(Dispatchers.Default) { Graph.open.rails.along(line.id, calls.map { it.pt }) } ?: calls.map { it.pt } }
    return Journey(listOf(Leg(line.mode, calls.first(), calls.last(), calls.first().time ?: at, calls.last().time ?: at, line = line, toward = toward, calls = calls, path = path)), Source.OPEN, at) }

/** Un véhicule suivi sur la carte, arrêt après arrêt, dans n'importe quelle ville. */
class RunPage(private val p: Place, private val d: Departure) : Page() {
    override val map get() = true; private val chart get() = Nav.chart; private var run by mutableStateOf<Prim.Run?>(null); private var error by mutableStateOf<String?>(null); private var seen = false
    /** Il roule en France métropolitaine. Ailleurs, sa course se lit, mais sa place ne se montre pas. */ private var home by mutableStateOf(true)
    @Composable
    override fun Show(pad: PaddingValues) { val now = rememberNow(1_000); val calm = Graph.store.prefs.collectAsState().value.calm
        LaunchedEffect(Unit) { chart.hold { v -> Nav.sheet = { VehicleSheet(v) } }; chart.go(p.pt, 14.5) }; DisposableEffect(Unit) { onDispose { chart.ride = null } }
        Seen { if (Graph.where.allowed) launch { Graph.where.follow(5_000).collect { chart.me = it } }; while (true) { attempt { Graph.repo.run(p, d) }.onSuccess { r -> run = r; error = if (r == null) tr("Le réseau ne dit pas où est ce véhicule.", "The network does not say where this vehicle is.") else null }.onFailure { error = it.say }; delay(25_000) } }
        LaunchedEffect(run) { val r = run ?: return@LaunchedEffect; chart.journey = r.drawn(d.time)
            if (!seen) { seen = true; val i = r.calls.indices.minByOrNull { Geo.meters(r.calls[it].pt, p.pt) } ?: 0; chart.fit(r.calls.subList(minOf(i, r.next.coerceAtLeast(0)), minOf(r.calls.size, maxOf(i, r.next) + 4)).map { it.pt }) } }
        // Il glisse d'une seconde à l'autre ; sans animations, il se pose.
        Seen(run, calm) { val r = run ?: return@Seen; while (true) { val t = System.currentTimeMillis(); val (a, b) = aside { Graph.repo.place(listOf(r), t).firstOrNull() to Graph.repo.place(listOf(r), t + 2_000).firstOrNull() }; home = aside { if (a == null) mainland(r.calls) else Lands.metropole(a.pt) }; val v = a.takeIf { home }; chart.vehicles = listOfNotNull(v.takeIf { calm }); chart.ride = if (v == null || calm) null else Ride(v, b ?: v, t, t + 2_000); delay(1_000) } }
        val r = run; val i = r?.calls?.indices?.minByOrNull { Geo.meters(r.calls[it].pt, p.pt) } ?: -1; val left = if (r == null || r.next < 0) -1 else i - r.next
        Box(Modifier.fillMaxSize()) {
            GlassBack(pad)
            MapCorner(pad) { chart.go((chart.ride?.a ?: chart.vehicles.firstOrNull())?.pt ?: p.pt, 15.4) }
            MapPanel(pad) {
                LineTitle(d.line, d.toward, error ?: when { r == null -> tr("Recherche du véhicule", "Looking for the vehicle"); left > 0 -> count(left, "arrêt avant ", "stop before ", "arrêts avant ", "stops before ") + p.name + tr(", prochain : ", ", next: ") + r.calls[r.next].name; left == 0 -> tr("Prochain arrêt : ", "Next stop: ") + p.name; r.next >= 0 -> tr("Passé à ", "Has passed ") + p.name + tr(", prochain : ", ", next: ") + r.calls[r.next].name; else -> tr("Course terminée", "Trip finished") }, lines = 2) { Wait(d, now, true) }
                if (r != null) Txt(if (!home) onlyFrance() else if (r.live) tr("Place calculée d'après ses horaires en direct", "Position computed from its live times") else tr("Place calculée d'après la fiche horaire : ce réseau n'envoie pas de temps réel", "Position computed from the timetable: this network sends no live data"), style = Ui.t.small, color = Ui.c.ink3)
            }
        }
    }
}
