// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.guide.Guide
import io.github.joynix28.around.net.*
import io.github.joynix28.around.ui.kit.*
import io.github.joynix28.around.ui.view.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable internal fun Page0(title: String?, note: String? = null, content: @Composable ColumnScope.() -> Unit) = SheetColumn(keyboard = true) { if (title != null) Column { Txt(title, style = Ui.t.title); if (!note.isNullOrEmpty()) Txt(note, Modifier.padding(top = 3.dp), Ui.t.strong, Ui.c.ink3) }; content() }

/** Un endroit touché sur la carte. */
@Composable
fun PointSheet(first: Place, look: Boolean) { var p by remember { mutableStateOf(first) }; LaunchedEffect(first) { if (look) attempt { Places.at(first.pt) }.getOrNull()?.let { p = it.copy(lat = first.lat, lon = first.lon) } }; DisposableEffect(Unit) { onDispose { Nav.chart.pin = null } }
    Page0(p.name, p.detail.ifEmpty { "%.5f, %.5f".format(java.util.Locale.ROOT, p.lat, p.lon) }) { MainButton(tr("Y aller", "Go there"), Modifier.fillMaxWidth(), Ic.Route) { Nav.sheet = null; Nav.go(p) }; Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { QuietButton(tr("Partir d'ici", "Leave from here"), Modifier.weight(1f)) { Nav.sheet = null; Nav.search { to -> Nav.back(); Nav.go(to, p) } }; QuietButton(tr("Garder", "Keep"), Modifier.weight(1f), Ic.Star) { Nav.sheet = { NamePlace(p) } } } } }

@Composable
fun NamePlace(p: Place) { var name by remember { mutableStateOf(p.name) }
    Page0(tr("Garder ce lieu", "Keep this place"), listOf(p.name, p.detail).filter { it.isNotEmpty() }.joinToString(", ")) { Field(name, tr("Son nom : la piscine, Mamie, le sport", "Its name: the pool, Grandma, the gym"), icon = Ic.Edit) { name = it }; MainButton(tr("Garder", "Keep"), Modifier.fillMaxWidth(), Ic.Check, enabled = name.isNotBlank()) { Graph.store.keep { m -> m.copy(places = m.places.filter { it.key != p.key } + p.copy(name = name.trim(), detail = if (name.trim() != p.name) listOf(p.name, p.detail).filter { it.isNotEmpty() }.joinToString(", ") else p.detail)) }; Nav.sheet = null; Nav.tell(tr("Lieu gardé", "Place kept")) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { QuietButton(tr("C'est chez moi", "This is home"), Modifier.weight(1f), Ic.Home) { Graph.store.keep { it.copy(home = p) }; Nav.sheet = null }; QuietButton(tr("Mon travail", "My work"), Modifier.weight(1f), Ic.Work) { Graph.store.keep { it.copy(work = p) }; Nav.sheet = null } } } }

@Composable
fun PlaceMenu(p: Place) { val m = Graph.store.mine.collectAsState().value; val home = m.home?.key == p.key; val work = m.work?.key == p.key
    Page0(if (home) tr("Maison", "Home") else if (work) tr("Travail", "Work") else p.name, if (home || work) p.name else p.detail) { Card(color = Ui.c.sunk) {
        Item(Ic.Route, tr("Y aller", "Go there")) { Nav.sheet = null; Nav.go(p) }; if (p.kind == Kind.STOP) Item(Ic.Clock, tr("Voir les passages", "See departures")) { Nav.sheet = null; Nav.open(StopPage(p)) }
        Item(Ic.Edit, if (home || work) tr("Changer l'adresse", "Change the address") else tr("Renommer", "Rename")) { Nav.sheet = null; if (home) Nav.setHome() else if (work) Nav.setWork() else Nav.sheet = { NamePlace(p) } }
        Item(Ic.Trash, tr("Retirer", "Remove"), tint = Ui.c.bad, arrow = false) { Graph.store.keep { x -> if (home) x.copy(home = null) else if (work) x.copy(work = null) else x.copy(places = x.places.filter { it.key != p.key }) }; Nav.sheet = null } } } }

@Composable
fun TripMenu(t: Trip) { var name by remember { mutableStateOf(t.title) }; fun set(n: Trip) = Graph.store.keep { m -> m.copy(trips = m.trips.map { if (it.id == t.id) n else it }, alarms = m.alarms.map { if (it.trip.id == t.id) it.copy(trip = n) else it }) }
    Page0(t.title, (t.from?.name ?: tr("Ma position", "My location")) + " → " + t.to.name) { Field(name, tr("Nom du trajet", "Trip name"), icon = Ic.Edit, end = { if (name.trim() != t.title && name.isNotBlank()) IconButton(Ic.Check, tr("Enregistrer", "Save"), tint = Ui.c.accent) { set(t.copy(name = name.trim())); Nav.sheet = null } }) { name = it }
        Card(color = Ui.c.sunk) { Item(Ic.Alarm, tr("Surveiller et me prévenir", "Watch and tell me"), note = tr("Chaque matin, ou toutes les 2 heures", "Every morning, or every 2 hours")) { Nav.sheet = null; Nav.open(AlarmPage(t, Graph.store.mine.value.alarms.firstOrNull { it.trip.id == t.id })) }; Item(Ic.Widgets, tr("En faire un widget", "Make a widget")) { Nav.sheet = null; Nav.open(WidgetsPage(io.github.joynix28.around.widget.Family.TRIP, null, t)) }; Item(Ic.Sliders, tr("Options de ce trajet", "Options for this trip")) { Nav.sheet = { WishesView(t.wishes) { w -> set(t.copy(wishes = w.copy(at = null, arrive = false))); Nav.sheet = null } } }; Item(Ic.Swap, tr("Garder aussi le retour", "Keep the way back too"), arrow = false) { val f = t.from; if (f == null) Nav.tell(tr("Ce trajet part de votre position : le retour n'a pas d'arrivée.", "This trip starts from your location: the way back has no end.")) else { Graph.store.keep { m -> m.copy(trips = m.trips + Trip(id(), "", t.to, f, t.wishes)) }; Nav.sheet = null } }
            Item(Ic.Up, tr("Mettre en premier", "Put first"), arrow = false) { Graph.store.keep { m -> m.copy(trips = listOf(t) + m.trips.filter { it.id != t.id }) }; Nav.sheet = null }; Item(Ic.Trash, tr("Retirer", "Remove"), tint = Ui.c.bad, arrow = false) { Graph.store.keep { m -> m.copy(trips = m.trips.filter { it.id != t.id }) }; Nav.sheet = null } } } }

@Composable
fun AlertSheet(a: Alert, l: Line?) = Page0(null) { val now = remember { System.currentTimeMillis() }; Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { if (l != null) Badge(l, size = 36.dp); Tagged(a.level.label(), a.level.tint(), a.level.back(), a.level.icon()) }; Txt(a.title, style = Ui.t.title)
    a.periods.filter { it[1] > now }.take(6).forEach { p -> val far = p[1] - now > 400L * 86_400_000; Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) { Icon(Ic.Calendar, null, Modifier.padding(top = 2.dp).size(16.dp), Ui.c.ink3); Txt(if (far) tr("Depuis ", "Since ") + Times.point(p[0], now) + tr(", jusqu'à nouvel ordre", ", until further notice") else Times.point(p[0], now) + " → " + Times.point(p[1], now), style = Ui.t.label, color = Ui.c.ink2) } }
    if (a.stops.isNotEmpty() && !a.whole) Txt(tr("Arrêts concernés : ", "Stops concerned: ") + a.stops.joinToString(", "), style = Ui.t.label, color = Ui.c.ink2); if (a.text.isNotEmpty()) Txt(a.text, color = Ui.c.ink2); val b = Book[l?.id]; if (b != null) QuietButton(tr("Tout sur ", "All about ") + b.words(), Modifier.fillMaxWidth()) { Nav.sheet = null; Nav.open(LinePage(b)) } }

@Composable
fun Sure(title: String, text: String, action: String, onYes: () -> Unit) = Page0(title, text) { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { QuietButton(tr("Annuler", "Cancel"), Modifier.weight(1f)) { Nav.sheet = null }; MainButton(action, Modifier.weight(1f), color = Ui.c.bad, ink = Ui.c.card) { Nav.sheet = null; onYes() } } }

/** Un passage précis : son véhicule, ses prochains arrêts. */
@Composable
fun DepartureSheet(p: Place, d: Departure) { val now = rememberNow(5_000); var run by remember { mutableStateOf<Prim.Run?>(null) }; var home by remember { mutableStateOf(true) }; var looked by remember { mutableStateOf(false) }
    LaunchedEffect(d) { while (true) { attempt { Graph.repo.run(p, d) }.getOrNull()?.let { home = aside { mainland(it.calls) }; run = it }; looked = true; delay(30_000) } }
    Page0(null) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Badge(d.line, size = 40.dp); Column(Modifier.weight(1f)) { Txt(d.toward, style = Ui.t.head); Txt(listOfNotNull(tr("à ", "at ") + d.hm, d.platform?.let { quay(d.line, it) }, d.mission.ifEmpty { null }, if (d.late >= 1) Words.late(d.late) else null, if (!d.live) tr("horaire théorique", "scheduled time") else null).joinToString(" · "), style = Ui.t.label, color = if (d.late >= 1) Ui.c.late else Ui.c.ink3) }; Wait(d, now, true) }
        // Ce que la SNCF écrit sur ce train : pourquoi il est en retard, où monter.
        val notes by produceState(emptyList<Alert>(), d) { if (d.line.mode.heavy && d.mission.isNotEmpty()) value = attempt { Sncf.about(d.mission, d.plan ?: d.time, Sncf.load(8_000)).map(Sncf::alert).sortedBy { it.level.ordinal }.take(3) }.getOrDefault(emptyList()) }; notes.forEach { x -> Notice(x.level, x.title, x.text.takeIf { it.isNotEmpty() && x.title !in it }, onClick = { Nav.sheet = { AlertSheet(x, d.line) } }) }
        VehicleArt(d.line, height = 40.dp); val r = run; val i = r?.let { x -> x.calls.indexOfFirst { p.zone != null && it.zone == p.zone }.takeIf { it >= 0 } ?: x.calls.indices.minByOrNull { Geo.meters(x.calls[it].pt, p.pt) }?.takeIf { Geo.meters(x.calls[it].pt, p.pt) < 600 } } ?: -1
        if (r != null && i >= 0) { val before = i - r.next; if (before > 0 && r.next >= 0) Txt(count(before, "arrêt avant vous", "stop before you", "arrêts avant vous", "stops before you") + tr(", prochain : ", ", next: ") + r.calls[r.next.coerceAtLeast(0)].name, style = Ui.t.strong, color = Ui.c.live); Card(color = Ui.c.sunk) { Column(Modifier.padding(vertical = 6.dp)) { r.calls.drop(i).take(24).forEach { c -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp)) { Txt(Times.hm(c.time ?: 0, c.clock), Modifier.width(54.dp), Ui.t.label, if (c.skipped) Ui.c.bad else Ui.c.ink); Txt(c.name + if (c.skipped) tr(" (non desservi)", " (skipped)") else "", Modifier.weight(1f), Ui.t.label, if (c.skipped) Ui.c.bad else Ui.c.ink2, 1) } } } } } else if (!looked) Ghost(120.dp)
        // Hors de France métropolitaine, sa course se voit sur la carte, mais pas sa place.
        if (r != null) QuietButton(if (home) tr("Le suivre sur la carte", "Follow it on the map") else tr("Voir son trajet sur la carte", "See its route on the map"), Modifier.fillMaxWidth(), Ic.Map) { Nav.sheet = null; Nav.open(RunPage(p, d)) }
        MainButton(tr("Partir avec celui-ci", "Travel with this one"), Modifier.fillMaxWidth(), Ic.Route) { Nav.sheet = null; Nav.search { to -> Nav.back(); Nav.go(to, p, Graph.store.mine.value.wishes.copy(at = d.time - 60_000, arrive = false)) } }; Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { QuietButton(tr("Voir la ligne", "See the line"), Modifier.weight(1f)) { Nav.sheet = null; Nav.open(LinePage(Book[d.line.id] ?: d.line, 1, p)) }; QuietButton(tr("Toute la journée", "Whole day"), Modifier.weight(1f), Ic.Calendar) { Nav.sheet = null; Nav.open(SheetPage(p, d.line, d.toward)) } } } }

@Composable
fun VehicleSheet(v: Vehicle, follow: Boolean = true) = Page0(null) { val now = rememberNow(5_000); var run by remember { mutableStateOf<Prim.Run?>(null) }
    // La carte ne connaît que deux arrêts de ce véhicule : la course entière, et sa vraie ligne, se demandent.
    LaunchedEffect(v.id) { if (v.calls.size < 3 && io.github.joynix28.around.net.Open.isTrip(v.id)) attempt { io.github.joynix28.around.net.Open.run(v.id, v.pt) }.onSuccess { run = it } }
    val line = run?.line ?: v.line; val toward = v.toward.ifEmpty { run?.toward.orEmpty() }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Badge(line, size = 40.dp); Column(Modifier.weight(1f)) { Txt(toward.ifEmpty { Words.cap(line.words()) }, style = Ui.t.head); Txt(listOfNotNull(v.mission.ifEmpty { null }, tr("prochain arrêt ", "next stop ") + v.next, if (v.late >= 1) Words.late(v.late) else tr("à l'heure", "on time")).joinToString(" · "), style = Ui.t.label, color = if (v.late >= 2) Ui.c.late else Ui.c.ink3) } }; VehicleArt(line, height = 40.dp)
    val l = (run?.calls ?: v.calls).filter { (it.time ?: 0) > now - 30_000 }; if (l.isNotEmpty()) Card(color = Ui.c.sunk) { Column(Modifier.padding(vertical = 6.dp)) { l.take(30).forEach { c -> Row(Modifier.fillMaxWidth().tap(give = 1f) { Nav.sheet = null; Nav.open(StopPage(c.known())) }.padding(horizontal = 16.dp, vertical = 9.dp)) { Txt(Times.hm(c.time ?: 0, c.clock), Modifier.width(54.dp), Ui.t.label); Txt(c.name, Modifier.weight(1f), Ui.t.label, Ui.c.ink2, 1); c.platform?.let { Txt(quay(line, it), style = Ui.t.small, color = Ui.c.ink3) } } } } }
    if (follow) MainButton(tr("Le suivre en direct", "Follow it live"), Modifier.fillMaxWidth(), Ic.Locate) { Nav.sheet = null; Nav.open(FleetPage(first = v)) }
    if (line.id != "?" && l.isNotEmpty()) QuietButton(tr("Voir la ligne", "See the line"), Modifier.fillMaxWidth()) { Nav.sheet = null; Nav.open(LinePage(Book[line.id] ?: line, 1, (l.first()).place())) } }

/** Toutes les étapes, pendant le guidage. */
@Composable
fun StepsSheet(s: Guide.State) { val now = rememberNow(5_000); val a = remember { object : DetailActions { override fun start() {}; override fun save() {}; override fun share() {}; override fun watch() {}; override fun take(leg: Int, d: Departure) { if (leg == s.cue.leg) Guide.take(d) }; override fun stop(c: Call) { Nav.sheet = null; Nav.open(StopPage(c.known())) }; override fun line(l: Line) { Book[l.id]?.let { Nav.sheet = null; Nav.open(LinePage(it)) } }; override fun show(i: Int) {}; override fun alert(a: Alert, l: Line?) { Nav.sheet = { AlertSheet(a, l) } } } }
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) { item { Txt(tr("Les étapes", "The steps"), Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp), Ui.t.title) }; detailSteps(DetailState(s.journey), now, a) } }

@Composable
fun OtherTrips(l: List<Option>, onPick: (Journey) -> Unit) { val now = rememberNow(5_000); LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { item { Txt(tr("D'ici, vous pouvez", "From here, you can"), Modifier.padding(horizontal = 8.dp), Ui.t.title) }; items(l.size) { i -> Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Ui.c.sunk).padding(2.dp)) { OptionCard(l[i], now, i == 0) { onPick(it) } } } } }

/** Un fond de carte, montré tel qu'il est : le bout de l'île de la Cité, dans chacun. */
@Composable
private fun Ground(s: MapStyle, on: Boolean, label: String, onClick: () -> Unit) { val c = androidx.compose.ui.platform.LocalContext.current; val name = when (s) { MapStyle.IGN -> "ign"; MapStyle.LIGHT -> "epure"; MapStyle.CARTO -> "carto"; MapStyle.POSITRON -> "carto-clair"; MapStyle.SATELLITE -> "ciel"; MapStyle.PAST -> "1950"; MapStyle.OLD -> "1850"; else -> "plan" }; val image = remember(name) { runCatching { c.assets.open("carte/vignette-$name.webp").use { android.graphics.BitmapFactory.decodeStream(it) }.asImageBitmap() }.getOrNull() }
    val ring by androidx.compose.animation.core.animateDpAsState(if (on) 3.dp else 0.6.dp, androidx.compose.animation.core.spring(0.6f, 500f), label = "choisi"); val shape = RoundedCornerShape(18.dp)
    Column(Modifier.width(84.dp).tap(label, role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onClick), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) { Box(Modifier.size(84.dp).clip(shape).background(Ui.c.sunk).border(ring, if (on) Ui.c.accent else Ui.c.rule, shape).padding(if (on) 5.dp else 0.dp).clip(RoundedCornerShape(if (on) 14.dp else 18.dp))) { if (image != null) androidx.compose.foundation.Image(image, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }; Txt(label, style = Ui.t.label.copy(fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium), color = if (on) Ui.c.ink else Ui.c.ink2, lines = 1) } }

/** Ce que montre la carte. */
@Composable
fun MapSheet() { val p by Graph.store.prefs.collectAsState()
    val land = Nav.chart.land; val home = land == "FR"; val sheet = io.github.joynix28.around.ui.map.official(land); val all = if (home) listOf(MapStyle.PLAN, MapStyle.CARTO, MapStyle.POSITRON, MapStyle.IGN, MapStyle.LIGHT, MapStyle.SATELLITE, MapStyle.PAST, MapStyle.OLD) else listOfNotNull(MapStyle.PLAN, MapStyle.CARTO, MapStyle.POSITRON, MapStyle.IGN.takeIf { sheet != null }, MapStyle.SATELLITE)
    // Une carte qui n'existe pas ici laisse sa place au plan.
    val on = p.map.takeIf { it in all } ?: MapStyle.PLAN
    Page0(tr("La carte", "The map")) { Sliding(PaddingValues(), space = 12.dp, start = (96 * all.indexOf(on) - 130).dp) { for (s in all) Ground(s, s == on, if (!home && s == MapStyle.IGN) sheet!! else s.label()) { Graph.store.set { it.copy(map = s) } } }
        if ((p.map == MapStyle.PAST || p.map == MapStyle.OLD) && Nav.chart.land == "FR") Txt(if (p.map == MapStyle.PAST) tr("Photos aériennes prises entre 1950 et 1965, avec les lignes d'aujourd'hui.", "Aerial photos taken between 1950 and 1965, with today's lines.") else tr("Carte d'état-major, levée de 1820 à 1866, avec les lignes d'aujourd'hui.", "Army map drawn from 1820 to 1866, with today's lines."), style = Ui.t.label, color = Ui.c.ink2)
        Txt(tr("Cartes : ", "Maps: ") + "© OpenStreetMap, © CARTO, © IGN", style = Ui.t.small, color = Ui.c.ink3)
        Card(color = Ui.c.sunk) { Item(Ic.Route, tr("Lignes de métro, RER, train et tram", "Metro, RER, train and tram lines"), on = p.mapLines) { Graph.store.set { it.copy(mapLines = !it.mapLines) } }; Item(Ic.Bus, tr("Véhicules en direct", "Live vehicles"), note = tr("En France métropolitaine, d'après les horaires en direct", "In mainland France, from live times"), on = p.mapVehicles) { Graph.store.set { it.copy(mapVehicles = !it.mapVehicles) } }; Item(Ic.Building, tr("Immeubles en relief", "Buildings in relief"), on = p.map3d) { Graph.store.set { it.copy(map3d = !it.map3d) } }; Item(Ic.Bike, tr("Vélos en libre-service", "Shared bikes"), note = tr("Vélib', V'Lille, vélo STAR… autour du centre de la carte", "Vélib', V'Lille, vélo STAR… around the centre of the map"), arrow = false) { val c = Nav.chart.seen?.centre ?: return@Item; Nav.sheet = null; Nav.home.scope.launchDocks(c) } } } }
fun MapStyle.label() = when (this) { MapStyle.SATELLITE -> tr("Vue du ciel", "Aerial"); MapStyle.IGN -> "Plan IGN"; MapStyle.LIGHT -> tr("IGN clair", "Light IGN"); MapStyle.CARTO -> "Carto"; MapStyle.POSITRON -> tr("Carto clair", "Light Carto"); MapStyle.PAST -> tr("En 1950", "In 1950"); MapStyle.OLD -> tr("En 1850", "In 1850"); else -> "Around" }
private fun kotlinx.coroutines.CoroutineScope.launchDocks(c: Pt) { launch { attempt { Open.bikes(Geo.move(c, 225.0, 1_900.0), Geo.move(c, 45.0, 1_900.0)).ifEmpty { if (Geo.inIdf(c)) Places.docks(c, 1_500) else emptyList() } }.onSuccess { l -> Nav.chart.docks = l.sortedBy { Geo.meters(c, Pt(it.lat, it.lon)) }.take(260); Nav.chart.go(c, 15.0); if (l.isEmpty()) Nav.tell(tr("Aucun vélo en libre-service publié ici.", "No shared bikes published here.")) }.onFailure { Nav.tell(it.say, bad = true) } } }
