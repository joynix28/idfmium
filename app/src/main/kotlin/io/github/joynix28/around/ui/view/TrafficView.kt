// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.view

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.core.*
import io.github.joynix28.around.net.Places
import io.github.joynix28.around.net.Prim
import io.github.joynix28.around.ui.kit.*

/** L'état d'une ligne à cet instant : le plus grave de ce qui la concerne en entier. */
fun state(t: Prim.Traffic?, id: String, now: Long): Alert? = t?.by?.get(id).orEmpty().filter { it.active(now) && it.level != Level.LIFT }.minByOrNull { it.level.ordinal * 2 + if (it.whole) 0 else 1 }
/** Une ligne n'est « perturbée » que si le message la concerne vraiment, pas pour un simple mot d'information. */
fun troubled(a: Alert?) = a != null && a.level.ordinal <= Level.WORKS.ordinal

class TrafficState(val traffic: Prim.Traffic?, val mine: List<String>, val busy: Boolean, val error: String? = null, val nokey: Boolean = false)
interface TrafficActions { /** Les plans à lire, à agrandir et à garder. */ fun papers() {}; /** Tout ce qui roule, sur la carte. */ fun fleet() {}; fun line(l: Line); fun retry(); fun keys(); fun find() }

@Composable
fun TrafficView(s: TrafficState, now: Long, a: TrafficActions, pad: PaddingValues = PaddingValues()) = PageList(pad) {
    val t = s.traffic
    fun fleet() = item("vehicules") { Card { Item(Ic.Train, tr("Véhicules en direct", "Live vehicles"), note = tr("Métros, RER, trains, trams et bus de France, qui avancent sur la carte", "Metros, RER, trains, trams and buses of France, moving on the map"), tint = Ui.c.accent, onClick = a::fleet) } }
    item("titre") { Row(Modifier.padding(start = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) { Txt(tr("Trafic", "Traffic"), Modifier.weight(1f), Ui.t.hero); IconButton(Ic.Map, tr("Plans officiels", "Official maps"), onClick = a::papers); IconButton(Ic.Search, tr("Chercher une ligne", "Find a line"), onClick = a::find); IconButton(Ic.Refresh, tr("Actualiser", "Refresh"), onClick = a::retry) } }
    fleet()
    if (t == null) { if (s.nokey && s.error != null) item { Empty(Ic.Key, tr("La clé est nécessaire ici", "The key is needed here"), tr("L'état du réseau vient d'Île-de-France Mobilités. Ajoutez votre clé, elle est gratuite.", "Network status comes from Île-de-France Mobilités. Add your key, it is free."), action = tr("Ajouter ma clé", "Add my key"), onAction = a::keys) } else pending(s.error, Ic.Offline, tr("Trafic indisponible", "Traffic unavailable"), 4, 130.dp, a::retry); return@PageList }
    val famous = Book.famous; val bad = famous.mapNotNull { l -> state(t, l.id, now)?.takeIf(::troubled)?.let { l to it } }.sortedBy { it.second.level.ordinal }
    item("resume") { Row(Modifier.fillMaxWidth().clip(Round).background(if (bad.none { it.second.level == Level.BLOCKED || it.second.level == Level.DISTURBED }) Ui.c.liveSoft else Ui.c.lateSoft).padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { val ok = bad.isEmpty(); Icon(if (ok) Ic.Ok else Ic.Warn, null, Modifier.size(28.dp), if (ok) Ui.c.live else Ui.c.late); Column(Modifier.weight(1f)) { Txt(if (ok) tr("Tout roule", "All good") else count(bad.size, "ligne à surveiller", "line to watch", "lignes à surveiller", "lines to watch") , style = Ui.t.item); Txt(famous.count { !t.open || it.id in t.by }.let { n -> tr("sur $n lignes de métro, RER, train et tram", "of $n metro, RER, train and tram lines") } + " · " + Times.ago(t.at, now) + if (t.open) tr(" · annonces officielles relayées par Transitous", " · official notices relayed by Transitous") else "", style = Ui.t.label.copy(fontWeight = FontWeight.Normal), color = Ui.c.ink2) } } }
    val mine = s.mine.mapNotNull { Book[it] }; if (mine.isNotEmpty()) { item { Title(tr("Mes lignes", "My lines")) }; items(mine, { "m" + it.id }) { l -> LineRow(l, state(t, l.id, now)) { a.line(l) } } }
    for ((name, modes) in listOf(tr("Métro", "Metro") to setOf(Mode.METRO), tr("RER et trains", "RER and trains") to setOf(Mode.RER, Mode.TRAIN), tr("Tram et câble", "Tram and cable car") to setOf(Mode.TRAM, Mode.CABLE, Mode.FUNI))) item(name) { Card { Column(Modifier.padding(16.dp)) { Txt(name, Modifier.padding(bottom = 12.dp), Ui.t.item); FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) { famous.filter { it.mode in modes }.forEach { l -> Box(Modifier.graphicsLayer { alpha = if (t.open && s.busy && l.id !in t.by) 0.4f else 1f }) { Pastille(l, state(t, l.id, now)) { a.line(l) } } } } } } }
    if (bad.isNotEmpty()) { item { Title(tr("En ce moment", "Right now")) }; items(bad.filter { b -> mine.none { it.id == b.first.id } }.shared(), { "b" + it.first.first().id }) { (l, x) -> if (l.size == 1) LineRow(l.first(), x) { a.line(l.first()) } else SharedRow(l, x, a::line) } }
    item { Card { Item(Ic.Search, tr("Chercher un bus ou une autre ligne", "Find a bus or another line"), tint = Ui.c.accent, onClick = a::find); Rule(); Item(Ic.Map, tr("Plans officiels", "Official maps"), note = tr("Métro, RER, nuit, quartier : lisibles sans réseau", "Metro, RER, night, area: readable offline"), tint = Ui.c.accent, onClick = a::papers) } }
}

@Composable
private fun Pastille(l: Line, a: Alert?, onClick: () -> Unit) { val bad = troubled(a); val c = Ui.c; val words = l.words() + ", " + (a?.level?.label() ?: tr("trafic normal", "normal service"))
    Box(Modifier.semantics(true) { contentDescription = words }.clip(RoundedCornerShape(14.dp)).tap(onClick = onClick, give = 0.94f).padding(4.dp)) { Box(Modifier.padding(end = 5.dp, top = 5.dp)) { Badge(l, size = 38.dp) }; if (bad) Box(Modifier.align(Alignment.TopEnd).size(19.dp).clip(CircleShape).background(c.card), Alignment.Center) { Icon(a!!.level.icon(), null, Modifier.size(15.dp), a.level.tint()) } } }

@Composable
private fun LineRow(l: Line, a: Alert?, onClick: () -> Unit) = Card(onClick = onClick) { Row(Modifier.padding(horizontal = 14.dp, vertical = 13.dp).semantics(true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { val c = Ui.c; Box(Modifier.widthIn(min = 36.dp), Alignment.Center) { Badge(l, size = 34.dp) }; Column(Modifier.weight(1f)) { Mark(a); if (a != null) Txt(a.title, style = Ui.t.label.copy(fontWeight = FontWeight.Normal), color = c.ink2, lines = 2) }; Icon(Ic.Next, null, Modifier.size(15.dp), c.ink3) } }

/** À quel point une ligne est touchée. */
@Composable
private fun Mark(a: Alert?) = Row(Modifier, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) { val ok = !troubled(a); val tint = if (ok) Ui.c.live else a!!.level.tint(); Icon(if (ok) Ic.Ok else a!!.level.icon(), null, Modifier.size(15.dp), tint); Txt(if (ok) tr("Trafic normal", "Normal service") else a!!.level.label() + if (a.whole) "" else tr(" par endroits", " in places"), style = Ui.t.strong, color = tint) }

/** La même annonce pour plusieurs lignes : dite une fois, et chaque plaque mène à la sienne. */
@Composable
private fun SharedRow(l: List<Line>, x: Alert, onLine: (Line) -> Unit) = Card { Column(Modifier.padding(horizontal = 14.dp, vertical = 13.dp)) { Mark(x); Txt(x.title, Modifier.padding(top = 2.dp, bottom = 8.dp), Ui.t.label.copy(fontWeight = FontWeight.Normal), Ui.c.ink2, 2); FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { l.forEach { x -> Box(Modifier.semantics(true) { contentDescription = x.words() }.clip(RoundedCornerShape(12.dp)).tap(give = 0.94f) { onLine(x) }.padding(4.dp)) { Badge(x, size = 32.dp) } } } } }

// --- Une ligne

/** @param ways les arrêts, dans l'ordre, pour chaque direction. */
class LineState(val line: Line, val alerts: List<Alert>?, val ways: List<Pair<String, List<Call>>>?, val vehicles: List<Vehicle>?, val sheets: List<Places.Sheet>?, val mine: Boolean, val at: Long, val errors: Map<String, String> = emptyMap(), val nokey: Boolean = false, /** Hors d'Île-de-France. */ val away: Boolean = false, /** Elle passe par la France métropolitaine : ses véhicules se suivent. */ val home: Boolean = true)
interface LineActions { fun back(); fun mine(); fun stop(c: Call); /** La fiche horaire de la ligne à cet arrêt. */ fun times(c: Call, toward: String) {}; fun vehicle(v: Vehicle); fun sheet(s: Places.Sheet); fun map(); fun retry(); fun keys() }

/** Les directions d'une ligne, à choisir. */
private fun LazyListScope.ways(w: List<Pair<String, List<Call>>>, now: Int, onPick: (Int) -> Unit) = item { FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { w.forEachIndexed { i, x -> Chip("→ " + x.first, on = i == now) { onPick(i) } } } }

@Composable
fun LineView(s: LineState, now: Long, tab: Int, onTab: (Int) -> Unit, a: LineActions, pad: PaddingValues = PaddingValues()) = Column(Modifier.fillMaxSize().background(Ui.c.bg)) {
    val l = s.line; val c = Ui.c; val color = c.line(l.color).color(); var way by remember { mutableIntStateOf(0) }
    PageTop(pad, a::back, actions = { IconButton(Ic.Map, tr("Voir sur la carte", "See on the map"), onClick = a::map); if (!s.away) StarButton(s.mine, tr("Suivre cette ligne", "Follow this line"), tr("Retirer de mes lignes", "Remove from my lines"), a::mine) }) {
        LineTitle(l, Words.cap(l.words()), listOf(l.route, l.network.takeUnless { it in setOf("RER", "Transilien") }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), Modifier.padding(horizontal = 20.dp), 52.dp, Ui.t.title)
        // Le véhicule de la ligne, sur sa voie.
        Canvas(Modifier.fillMaxWidth().padding(top = 10.dp).height(56.dp)) { val h = 9.dp.toPx(); val y = size.height - h; val d = Drawings.of(l.mode); val k = 44.dp.toPx() / 40f; drawRect(color, Offset(0f, y), androidx.compose.ui.geometry.Size(size.width, h)); vehicle(d, l.color, c.dark, size.width - d.width * k - 28.dp.toPx(), y - 39.6f * k, k); for (i in 0..5) drawCircle(Color.White, 2.6.dp.toPx(), Offset(26.dp.toPx() + i * 30.dp.toPx(), y + h / 2)) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) { Choices(if (s.away) listOf(0, 1, 3) else listOf(0, 1, 3, 2), tab, { listOf(tr("Trafic", "Traffic"), if (s.home) tr("En direct", "Live") else tr("Arrêts", "Stops"), tr("Plans", "Maps"), tr("Horaires", "Times"))[it] }, onPick = onTab) }
    }
    UnderList(pad) {
        if (s.nokey && s.alerts == null && s.errors.isNotEmpty() && tab < 2) item { Empty(Ic.Key, tr("La clé est nécessaire ici", "The key is needed here"), tr("Le trafic et les véhicules en direct viennent d'Île-de-France Mobilités. Ajoutez votre clé, elle est gratuite.", "Traffic and live vehicles come from Île-de-France Mobilités. Add your key, it is free."), action = tr("Ajouter ma clé", "Add my key"), onAction = a::keys) }
        else when (tab) {
            0 -> {
                val all = s.alerts; val live = all.orEmpty().filter { it.active(now) && it.level != Level.LIFT }; val soon = all.orEmpty().filter { !it.active(now) && it.next(now) != null && it.level != Level.LIFT }.sortedBy { it.next(now) }; val lifts = all.orEmpty().filter { it.level == Level.LIFT && it.active(now) }
                if (all == null) pending(s.errors["trafic"], Ic.Offline, tr("Trafic indisponible", "Traffic unavailable"), 3, 90.dp, a::retry)
                else {
                    if (live.none(::troubled)) item { Row(Modifier.fillMaxWidth().clip(Round).background(c.liveSoft).padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Icon(Ic.Ok, null, Modifier.size(24.dp), c.live); Column { Txt(tr("Trafic normal", "Normal service"), style = Ui.t.item); Txt(Times.ago(s.at, now), style = Ui.t.small, color = c.ink2) } } }
                    items(live, { "v" + it.id + it.whole }) { AlertCard(it, now) }
                    if (soon.isNotEmpty()) { item { Title(tr("À venir", "Coming up")) }; items(soon.take(20), { "s" + it.id + it.whole }) { AlertCard(it, now) } }
                    if (lifts.isNotEmpty()) { item { Title(tr("Ascenseurs en panne", "Lifts out of order")) }; items(lifts, { "l" + it.id }) { AlertCard(it, now) } }
                }
            }
            1 -> {
                val w = s.ways; val n = s.vehicles
                if (!s.home) item { Txt(onlyFrance(), Modifier.padding(horizontal = 8.dp), Ui.t.label, c.ink2) }
                else if (n != null) item { Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Live(size = 12.dp); Txt(count(n.size, "véhicule en circulation", "vehicle running", "véhicules en circulation", "vehicles running") + tr(" · places estimées d'après les horaires en direct, ", " · positions estimated from live times, ") + Times.ago(s.at, now), style = Ui.t.small, color = c.ink3, lines = 2) } }
                item { QuietButton(if (s.home) tr("Les voir avancer sur la carte", "Watch them move on the map") else tr("Voir la ligne sur la carte", "See the line on the map"), Modifier.fillMaxWidth(), Ic.Map, onClick = a::map) }
                if (w == null) pending(s.errors["plan"], Ic.Route, tr("Plan indisponible", "Map unavailable"), 3, 120.dp, a::retry)
                else if (w.isNotEmpty()) {
                    val k = way.coerceIn(0, w.lastIndex); ways(w, k) { way = it }
                    item { Card { Plan(l, w[k].second, n.orEmpty(), w[k].first, now, a) } }
                }
            }
            3 -> { val w = s.ways
                if (w == null) pending(s.errors["plan"], Ic.Clock, tr("Arrêts indisponibles", "Stops unavailable"), 3, 120.dp, a::retry)
                else if (w.isNotEmpty()) { val k = way.coerceIn(0, w.lastIndex)
                    item { Txt(tr("Choisissez un arrêt : ses horaires, toute la journée, pour les trente prochains jours.", "Pick a stop: its times, all day long, for the next thirty days."), Modifier.padding(horizontal = 8.dp), Ui.t.label, c.ink2) }
                    ways(w, k) { way = it }
                    item { Card { w[k].second.dropLast(1).forEachIndexed { i, x -> if (i > 0) Rule(16.dp); Row(Modifier.fillMaxWidth().tap(give = 1f, onClick = { a.times(x, w[k].first) }).heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Icon(Ic.Clock, null, Modifier.size(18.dp), color); Txt(x.name, Modifier.weight(1f), Ui.t.body, lines = 2); Icon(Ic.Next, null, Modifier.size(16.dp), c.ink3) } } } } } }
            else -> { val d = s.sheets; if (d == null) items(2) { Ghost(70.dp) } else if (d.isEmpty()) item { Empty(Ic.Doc, tr("Aucun document", "No document"), tr("Île-de-France Mobilités ne publie pas de fiche pour cette ligne.", "Île-de-France Mobilités publishes nothing for this line.")) } else item { Card { d.forEachIndexed { i, x -> if (i > 0) Rule(); Item(if (x.map) Ic.Map else Ic.Doc, x.name, note = if (x.map) tr("Plan de la ligne", "Line map") else tr("Fiche horaire, PDF", "Timetable, PDF"), onClick = { a.sheet(x) }) } } } }
        }
    }
}

@Composable
private fun AlertCard(x: Alert, now: Long) { var open by remember { mutableStateOf(false) }; val c = Ui.c
    Card(onClick = { open = !open }) { Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) { Icon(x.level.icon(), x.level.label(), Modifier.padding(top = 1.dp).size(20.dp), x.level.tint()); Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
        Txt(x.title, style = Ui.t.strong.copy(fontWeight = FontWeight.Bold)); val p = x.periods.firstOrNull { now in it[0]..it[1] } ?: x.periods.filter { it[0] > now }.minByOrNull { it[0] }
        if (p != null) Txt(period(p, now) + if (x.periods.size > 1) tr(" · et ${x.periods.size - 1} autres dates", " · and ${x.periods.size - 1} more dates") else "", style = Ui.t.label, color = x.level.tint())
        if (!x.whole && x.stops.isNotEmpty()) Txt(tr("Arrêts : ", "Stops: ") + x.stops.take(if (open) 40 else 4).joinToString(", ") + if (!open && x.stops.size > 4) "…" else "", style = Ui.t.label, color = c.ink2)
        if (x.text.isNotEmpty()) Txt(x.text, style = Ui.t.label.copy(fontWeight = FontWeight.Normal, lineHeight = Ui.t.body.lineHeight), color = c.ink2, lines = if (open) 60 else 3)
    } } } }

private fun period(p: List<Long>, now: Long): String { val far = p[1] == Long.MAX_VALUE || p[1] - now > 400L * 86_400_000; return if (now in p[0]..p[1]) (if (far) tr("Jusqu'à nouvel ordre", "Until further notice") else Times.until(p[1], now)) else tr("Dès ", "Starting ") + Times.point(p[0], now) }

/** Les arrêts de haut en bas, et les véhicules entre eux. */
@Composable
private fun Plan(l: Line, calls: List<Call>, all: List<Vehicle>, toward: String, now: Long, a: LineActions) {
    val c = Ui.c; val color = c.line(l.color).color(); val index = remember(calls) { calls.withIndex().associate { (it.value.zone ?: it.value.name) to it.index } }
    // Seulement ceux qui vont dans ce sens : leur prochain arrêt vient avant leur suivant sur cette liste.
    val here = remember(all, calls) { all.mapNotNull { v -> val i = v.calls.indexOfFirst { it.time != null && it.time!! > now - 15_000 }.takeIf { it >= 0 } ?: return@mapNotNull null; val n = index[v.calls[i].zone ?: v.calls[i].name] ?: return@mapNotNull null; val m = v.calls.drop(i + 1).firstNotNullOfOrNull { index[it.zone ?: it.name] }; if (m != null && m < n || m == null && Words.alike(v.toward, toward) < 0.4 && n != calls.lastIndex) null else n to v }.groupBy({ it.first }, { it.second }) }
    Column(Modifier.padding(vertical = 8.dp)) { calls.forEachIndexed { i, x ->
        here[i].orEmpty().take(2).forEach { v -> val m = v.nextTime?.let { Times.left(it, now) } ?: 0; Row(Modifier.fillMaxWidth().tap(give = 1f, onClick = { a.vehicle(v) }).height(IntrinsicSize.Min).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.width(118.dp).heightIn(min = 42.dp).fillMaxHeight().drawBehind { if (i > 0) drawLine(color, Offset(98.dp.toPx(), 0f), Offset(98.dp.toPx(), size.height), 8.dp.toPx()) }, Alignment.CenterStart) { VehicleArt(l, Modifier.padding(start = 10.dp), height = 25.dp) }; Column(Modifier.weight(1f)) { Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { Txt(listOf(v.mission, v.toward).filter { it.isNotEmpty() }.joinToString(" · "), Modifier.weight(1f), Ui.t.label, lines = 1); if (v.late >= 2) Txt(Words.late(v.late), style = Ui.t.label, color = c.late, lines = 1) }; Txt(tr("prochain arrêt ", "next stop ") + v.next + (if (m <= 0) tr(" maintenant", " now") else tr(" dans $m min", " in $m min")), style = Ui.t.small, color = if (v.late >= 2) c.late else c.live, lines = 2) } } }
        Row(Modifier.fillMaxWidth().tap(give = 1f, onClick = { a.stop(x) }).height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) { val end = i == 0 || i == calls.lastIndex; val card = c.card; val ink = c.ink; Box(Modifier.width(118.dp).heightIn(min = if (end) 46.dp else 40.dp).fillMaxHeight().drawBehind { val px = 98.dp.toPx(); val y = size.height / 2; if (i > 0) drawLine(color, Offset(px, 0f), Offset(px, y), 8.dp.toPx()); if (i < calls.lastIndex) drawLine(color, Offset(px, y), Offset(px, size.height), 8.dp.toPx()); if (end) { drawCircle(ink, 8.dp.toPx(), Offset(px, y)); drawCircle(card, 4.6.dp.toPx(), Offset(px, y)) } else drawCircle(Color.White, 2.6.dp.toPx(), Offset(px, y)) }); Txt(x.name, Modifier.weight(1f).padding(end = 14.dp, top = 6.dp, bottom = 6.dp), if (end) Ui.t.item else Ui.t.body, lines = 2) }
    } }
}
