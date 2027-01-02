// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.BuildConfig
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.guide.Guide
import io.github.joynix28.around.net.*
import io.github.joynix28.around.system.Links
import io.github.joynix28.around.ui.kit.*
import io.github.joynix28.around.ui.view.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class HomePage : Page(), HomeActions {
    override val map get() = true; override val tab get() = 0
    private val sheet = SheetState(1); private val chart get() = Nav.chart
    private val trips = mutableStateMapOf<String, TripNow>(); private val watches = mutableStateMapOf<String, StopNow>(); private val aroundNow = mutableStateMapOf<String, StopNow>()
    private var around by mutableStateOf<List<Pair<Place, Int>>>(emptyList()); private var from: Pt? = null; private var centred = false; private var centre: Pt? = null; private var kept: io.github.joynix28.around.ui.map.Seen? = null
    private var update by mutableStateOf<String?>(null); private var alerts by mutableStateOf<List<Pair<Line, Alert>>>(emptyList()); private var fleet: Fleet? = null

    private suspend fun trips() = coroutineScope { Graph.store.mine.value.trips.take(4).forEach { t -> launch { val old = trips[t.id]; if (old != null && System.currentTimeMillis() - old.at < 55_000) return@launch
        trips[t.id] = TripNow(old?.option, old?.at ?: 0, true); val f = t.from ?: Graph.where.now(6_000)?.let { io.github.joynix28.around.system.Locator.place(it.pt) }
        if (f == null) { trips[t.id] = TripNow(null, 0, false, tr("Position inconnue : touchez pour choisir un départ.", "Location unknown: touch to choose a start.")); return@launch }
        attempt { Graph.repo.plan(f, t.to, t.wishes.copy(at = null, arrive = false)) }.onSuccess { r -> trips[t.id] = TripNow(r.options.firstOrNull()?.let { o -> Option((o.journeys + r.options.drop(1).flatMap { it.journeys.take(1) }).sortedBy { it.start }, o.tags) }?.let { o -> val best = r.options.first().first; Option(listOf(best) + o.journeys.filter { it !== best }) }, System.currentTimeMillis(), false) }.onFailure { e -> trips[t.id] = TripNow(old?.option, System.currentTimeMillis(), false, e.say) }
    } } }
    private suspend fun stops() = coroutineScope {
        Graph.store.mine.value.watches.take(5).forEach { w -> launch { watches[w.id] = StopNow(watches[w.id]?.table, true); watches[w.id] = attempt { Graph.repo.departures(w.stop, 25_000) }.fold({ StopNow(it, false) }, { StopNow(watches[w.id]?.table, false, it.say) }) } }
        // Hors d'Île-de-France, une seule demande donne tous les arrêts proches et leurs passages.
        val far = around.isNotEmpty() && around.all { it.first.zone == null }; if (far) from?.let { p -> launch { attempt { Graph.repo.nearby(p) }.onSuccess(::spots) } }
        else around.take(if (sheet.top) 6 else 3).forEach { (p, _) -> launch { aroundNow[p.key] = StopNow(aroundNow[p.key]?.table, true); aroundNow[p.key] = attempt { Graph.repo.departures(p, 25_000) }.fold({ StopNow(it, false) }, { StopNow(aroundNow[p.key]?.table, false, it.say) }) } }
    }
    private fun spots(l: List<Repo.Spot>) { around = l.map { it.place to it.meters }; l.forEach { s -> s.table?.let { aroundNow[s.place.key] = StopNow(it, false) } } }
    private fun near(p: Pt) { if (from?.let { Geo.meters(it, p) < 60 } == true) return; from = p; scope.launch { val l = attempt { withContext(Dispatchers.Default) { Graph.repo.nearby(p) } }.getOrDefault(emptyList()); spots(l); if (l.none { it.table != null }) attempt { stops() } } }

    @Composable
    override fun Show(pad: PaddingValues) {
        val mine by Graph.store.mine.collectAsState(); val prefs by Graph.store.prefs.collectAsState(); val now = rememberNow(5_000); val going by Guide.state.collectAsState(); Graph.vault.keys.collectAsState(); Phone.turn
        LaunchedEffect(Unit) { chart.clear(); chart.onStop = { Nav.stop(it) }; chart.onPoi = { point(it) }; chart.onPoint = { p -> point(null, p) }; chart.onVehicle = { v -> Nav.open(FleetPage(first = v)) }; kept?.let { k -> chart.free = false; chart.aim = io.github.joynix28.around.ui.map.Aim(listOf(k.centre), k.zoom, quick = true) } }
        DisposableEffect(Unit) { onDispose { kept = chart.seen } }
        // Où l'on est, tant que cet écran est visible.
        Seen(Phone.turn) { if (Graph.where.allowed) Graph.where.follow(4_000).collect { f -> chart.me = f; near(f.pt); val far = centre?.let { Geo.meters(it, f.pt) > 1_500 } ?: true
            // La première fois, et après un vrai déplacement, la carte vient à nous ; jamais si l'on regarde ailleurs exprès.
            if (!centred || far && !chart.free) { centred = true; centre = f.pt; chart.go(f.pt, 15.2) } } }
        Seen(mine.trips.map { it.id to it.wishes }, Phone.turn) { while (true) { attempt { trips() }; delay(60_000) } }
        Seen(mine.watches.size) { while (true) { attempt { stops() }; delay(30_000) } }
        Seen(mine.lines) { if (mine.lines.isNotEmpty()) while (true) { attempt { Graph.repo.traffic(only = mine.lines.mapNotNull { Book[it] }) }.onSuccess { t -> val n = System.currentTimeMillis(); alerts = mine.lines.mapNotNull { id -> Book[id]?.let { l -> state(t, id, n)?.takeIf { it.level <= Level.DISTURBED }?.let { l to it } } } }; delay(120_000) } }
        LaunchedEffect(Unit) { update = io.github.joynix28.around.system.Updates.check()?.version }
        // Mode simple : ses trajets, ses arrêts, et les deux arrêts les plus proches. Rien d'autre.
        Vehicles(prefs.mapVehicles && !prefs.simple && (!sheet.top || Ui.wide))
        val s = HomeState(mine, trips, watches, if (prefs.simple) around.take(2) else around, aroundNow, going?.journey, going?.cue, from != null, prefs.ai && !prefs.simple, !Graph.repo.prim.ready && from.let { it == null || Geo.inIdf(it) }, update.takeIf { !prefs.simple }, remember(Phone.turn) { io.github.joynix28.around.system.Move.here(Graph.app) }, alerts)
        Box(Modifier.fillMaxSize()) {
            Sheet(sheet, { h -> listOf(150.dp + pad.calculateBottomPadding(), h * 0.56f, h - pad.calculateTopPadding() - 10.dp) }, onVisible = { chart.bottom = it }) {
                Column(Modifier.fillMaxWidth().background(Ui.c.card).padding(bottom = 14.dp), Arrangement.spacedBy(12.dp)) { WhereTo(s.ai, this@HomePage, Modifier.padding(horizontal = 16.dp)); Shortcuts(mine, this@HomePage) }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 10.dp, bottom = pad.calculateBottomPadding() + 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { homeItems(s, now, this@HomePage) }
            }
            androidx.compose.animation.AnimatedVisibility(!sheet.top || Ui.wide, Modifier.align(Alignment.TopEnd), androidx.compose.animation.fadeIn(), androidx.compose.animation.fadeOut()) { MapButtons(Modifier.padding(top = pad.calculateTopPadding() + 10.dp, end = 12.dp), fleet = !prefs.simple) { locate() } }
        }
    }

    /** Tout ce qui roule dans le cadre, en une seule demande, puis avancé seconde par seconde. Rien ne se cherche quand le panneau cache toute la carte. */
    @Composable
    private fun Vehicles(on: Boolean) {
        Seen(on) { if (!on) { fleet = null; chart.vehicles = emptyList(); return@Seen }
            launch { snapshotFlow { chart.seen }.collectLatest { v -> if (v == null || v.zoom < 12.2) { fleet = null; chart.vehicles = emptyList(); return@collectLatest }; delay(350)
                // Un échec se retente vite : une carte vide pendant une minute passerait pour une ville sans bus.
                while (true) { val f = attempt { Graph.repo.fleet(v.a, v.b, v.zoom) }.onSuccess { fleet = it }.getOrNull(); delay(if (f == null) 8_000 else (f.made + 50_000 - System.currentTimeMillis()).coerceAtLeast(3_000)) } } }
            while (true) { val l = fleet; val t = System.currentTimeMillis(); val v = chart.seen?.let { Area(it.a, it.b).wider(0.05) }; if (l != null) chart.vehicles = withContext(Dispatchers.Default) { l.at(t).filter { v == null || it.pt in v }.sortedBy { it.line.mode.ordinal }.take(140) }; delay(1_000) }
        }
    }

    private fun point(p: Place?, at: Pt = p!!.pt) { val first = p ?: Place(tr("Point sur la carte", "Point on the map"), "", at.lat, at.lon, Kind.ADDRESS); chart.pin = first; Nav.sheet = { PointSheet(first, p == null) } }

    override fun search() = Nav.whereTo()
    override fun mic() { Nav.whereTo(); Phone.listen { t -> (Nav.top as? SearchPage)?.set(t) } }
    override fun ask() = Nav.open(AskPage())
    override fun go(p: Place) = Nav.go(p)
    override fun setHome() = Nav.setHome()
    override fun setWork() = Nav.setWork()
    override fun addPlace() = Nav.search(tr("Un lieu à garder", "A place to keep"), here = true) { p -> Nav.back(); Nav.sheet = { NamePlace(Nav.fixed(p)) } }
    override fun edit(p: Place) { Nav.sheet = { PlaceMenu(p) } }
    override fun trip(t: Trip, j: Journey?) { val o = trips[t.id]?.option; if (j != null && o != null) { Nav.trip(t); (Nav.top as? ResultsPage)?.let { r -> Nav.open(DetailPage(j, r.to, r.wishes, r)) } } else Nav.trip(t) }
    override fun tripMenu(t: Trip) { Nav.sheet = { TripMenu(t) } }
    override fun stop(p: Place) = Nav.stop(p)
    override fun locate() = Phone.locate { ok -> if (ok) scope.launch { val f = Graph.where.now(); if (f != null) { chart.me = f; near(f.pt); chart.go(f.pt, 15.6) } else Nav.tell(tr("Position introuvable pour l'instant.", "Location not found yet."), bad = true) } }
    override fun resume() = Nav.open(LivePage())
    override fun keys() = Nav.open(KeysPage())
    override fun update() = Nav.open(UpdatePage())
    override fun move() = Nav.open(MovePage())
    override fun line(l: Line) = Nav.open(LinePage(l))
    override fun plans() = Nav.open(AlarmsPage())
    override fun lines() { val p = from ?: chart.seen?.centre ?: return; Nav.open(HerePage(Place(tr("Les lignes d'ici", "Lines around here"), "", p.lat, p.lon, Kind.HERE))) }
    fun forget(id: String) { trips.remove(id) }
    /** Montre un autre endroit que celui où l'on est, jusqu'à ce qu'on demande à se retrouver. */
    fun look(p: Pt) { kept = null; centred = true; centre = p; chart.free = true; chart.aim = io.github.joynix28.around.ui.map.Aim(listOf(p), 14.6); chart.free = false }
}

/** Les boutons posés sur la carte : se retrouver, choisir ce qu'elle montre. */
@Composable
fun MapButtons(modifier: Modifier = Modifier, layers: Boolean = true, fleet: Boolean = false, onLocate: () -> Unit) = Column(modifier, Arrangement.spacedBy(10.dp)) {
    val turned = kotlin.math.abs((Nav.chart.bearing + 180) % 360 - 180) > 4
    GlassButton(if (Nav.chart.free || !Graph.where.allowed) Ic.Locate else Ic.LocateFill, tr("Me retrouver", "Find me"), onClick = onLocate)
    if (layers) GlassButton(Ic.Layers, tr("Choisir la carte", "Choose the map")) { Nav.sheet = { MapSheet() } }
    if (fleet) GlassButton(Ic.Train, tr("Véhicules en direct", "Live vehicles")) { Nav.open(FleetPage()) }
    if (turned) GlassButton(Ic.Compass, tr("Remettre le nord en haut", "Put north up"), turn = -Nav.chart.bearing) { Nav.chart.seen?.let { Nav.chart.free = false; Nav.chart.aim = io.github.joynix28.around.ui.map.Aim(listOf(it.centre), it.zoom) } }
}

// --- Horaires

/** Les horaires : chercher un arrêt, retrouver les siens, ouvrir l'écran d'une gare. */
class TimesPage : Page() {
    override val tab get() = 1; private var around by mutableStateOf<List<Pair<Place, Int>>>(emptyList())
    @Composable
    override fun Show(pad: PaddingValues) {
        val mine by Graph.store.mine.collectAsState()
        Seen(Phone.turn) { if (Graph.where.allowed) Graph.where.now(6_000)?.let { f -> around = attempt { withContext(Dispatchers.Default) { Graph.repo.nearby(f.pt, 1_200.0, 10) } }.getOrDefault(emptyList()).map { it.place to it.meters } } }
        PageList(pad) {
            item { Txt(tr("Horaires", "Departures"), Modifier.padding(start = 8.dp, bottom = 4.dp), Ui.t.hero) }
            item { Row(Modifier.fillMaxWidth().clip(Round).background(Ui.c.card).tap { Nav.search(tr("Un arrêt, une gare, une ligne", "A stop, a station, a line"), stops = false, here = false) { p -> Nav.back(); if (p.kind == Kind.STOP) Nav.open(StopPage(p)) else Nav.go(p) } }.heightIn(min = 60.dp).padding(horizontal = 18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { Icon(Ic.Search, null, Modifier.size(22.dp), Ui.c.accent); Txt(tr("Un arrêt, une gare, une ligne", "A stop, a station, a line"), style = Ui.t.item, color = Ui.c.ink2) } }
            val near = around.filter { a -> mine.watches.none { it.stop.key == a.first.key } }
            if (mine.watches.isNotEmpty()) { item { Title(tr("Mes arrêts", "My stops")) }; item { Card { mine.watches.forEachIndexed { i, w -> if (i > 0) Rule(66.dp); Lane(w.stop, mine, null) } } } }
            item { Title(tr("Autour de moi", "Around me")) }
            if (!Graph.where.allowed) item { Card { Item(Ic.HereLine, tr("Autoriser la position", "Allow location"), note = tr("Pour voir les arrêts proches", "To see nearby stops"), tint = Ui.c.accent) { Phone.locate() } } } else if (near.isEmpty()) item { Ghost(180.dp) } else item { Card { near.forEachIndexed { i, (p, m) -> if (i > 0) Rule(66.dp); Lane(p, mine, m) } } }
            val big = Graph.repo.big; item { Title(tr("Grandes gares", "Main stations")) }; item { Card { big.forEachIndexed { i, p -> if (i > 0) Rule(66.dp); Lane(p, mine, null) } } }
        }
    }
    /** Un arrêt ; la touche de droite ouvre directement son écran. */
    @Composable private fun Lane(p: Place, mine: Mine, meters: Int?) = Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { PlaceRow(p, "", null, mine) { Nav.open(StopPage(p)) } }; if (meters != null) Txt(Geo.words(meters), Modifier.padding(end = 4.dp), Ui.t.small, Ui.c.ink3); IconButton(Ic.Screen, tr("Écran de gare", "Station screen"), Modifier.padding(end = 6.dp), tint = Ui.c.accent) { Nav.open(ScreenPage(Watch("", p))) } }
}
