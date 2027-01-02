// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.view

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.Follow
import io.github.joynix28.around.data.Kin
import io.github.joynix28.around.ui.kit.*

/**
 * Les véhicules en direct. @param count combien on en voit, null tant que l'on cherche. @param live combien ont donné de leurs nouvelles.
 * @param far vu de trop loin pour les métros, les trams et les bus. @param held la carte suit le véhicule choisi. @param aboard on le regarde de près, dans son sens.
 * @param abroad la France métropolitaine, seule suivie en direct, n'est pas ici.
 */
class FleetState(val kinds: Set<Kin>, val line: Line?, val count: Int?, val live: Int, val far: Boolean, val error: String?, val chosen: Follow?, val held: Boolean, val aboard: Boolean, val abroad: Boolean = false)
/** Ce que l'on dit là où aucun véhicule ne se suit. */
fun onlyFrance() = tr("Les véhicules en direct ne s'affichent qu'en France métropolitaine.", "Live vehicles are only shown in mainland France.")
interface FleetActions { /** Ramener la carte en France. */ fun france() {}; fun kind(k: Kin); fun line(); fun list(); fun aboard(); fun hold(); fun stops(); fun drop(); fun page(l: Line) }

/** Ce que dit le bas de la carte : ce qui roule, ou le véhicule que l'on suit. */
@Composable
fun ColumnScope.FleetPanel(s: FleetState, now: Long, a: FleetActions) { val f = s.chosen
    if (f != null) { val v = f.v; val l = v.line
        LineTitle(l, v.toward.ifEmpty { Words.cap(l.words()) }, f.words(now), lines = 1) { IconButton(Ic.Close, tr("Ne plus le suivre", "Stop following it"), onClick = a::drop) }
        if (f.calls.isNotEmpty()) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(7.dp)) { f.calls.take(3).forEach { c -> Row(Modifier.fillMaxWidth().semantics(true) {}, verticalAlignment = Alignment.CenterVertically) { Txt(Times.hm(c.time ?: 0, c.clock), Modifier.width(54.dp), Ui.t.strong); Txt(c.name, Modifier.weight(1f), Ui.t.body, Ui.c.ink2, 1); c.platform?.let { Txt(quay(l, it), style = Ui.t.small, color = Ui.c.ink3) } } } }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { if (s.held) QuietButton(if (s.aboard) tr("Vue de haut", "View from above") else tr("Vue à bord", "On board"), Modifier.weight(1f), if (s.aboard) Ic.Map else Ic.Eye, onClick = a::aboard) else MainButton(tr("Le suivre", "Follow it"), Modifier.weight(1f), Ic.Locate, onClick = a::hold); QuietButton(tr("Ses arrêts", "Its stops"), Modifier.weight(1f), Ic.Route, onClick = a::stops) }
        Source(v.live, if (v.late >= 1) Words.late(v.late) else if (v.live) tr("à l'heure", "on time") else null)
        return }
    val n = s.count; val words = if (s.abroad) onlyFrance() else s.error ?: when { n == null -> tr("Recherche des véhicules", "Looking for vehicles"); n == 0 && s.far -> tr("Rapprochez-vous pour voir les métros, les trams et les bus.", "Zoom in to see metros, trams and buses."); n == 0 -> tr("Rien ne roule ici en ce moment.", "Nothing is running here right now."); else -> count(n, "véhicule en circulation", "vehicle running", "véhicules en circulation", "vehicles running") + if (s.live == 0) tr(", d'après les fiches horaires", ", from the timetables") else if (s.live < n) tr(", dont ${s.live} en direct", ", ${s.live} of them live") else "" }
    val l = s.line
    if (l != null) LineTitle(l, Words.cap(l.words()), words) { IconButton(Ic.Info, tr("Voir la ligne", "See the line")) { a.page(l) } }
    else { Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Live(size = 18.dp); Column(Modifier.weight(1f)) { Txt(tr("En direct", "Live"), style = Ui.t.title); Txt(words, style = Ui.t.label, color = Ui.c.ink3) } }
        if (!s.abroad) Sliding(PaddingValues()) { for (k in Kin.entries) Chip(k.label(), icon = k.modes.first().icon(), on = k in s.kinds) { a.kind(k) } } }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { if (!s.abroad) QuietButton(tr("La liste", "The list"), Modifier.weight(1f), Ic.Menu, onClick = a::list) else if (l == null) QuietButton(tr("Revenir en France", "Back to France"), Modifier.weight(1f), Ic.Map, onClick = a::france); QuietButton(if (l != null) tr("Une autre ligne", "Another line") else tr("Une ligne", "One line"), Modifier.weight(1f), Ic.Route, onClick = a::line) }
    if (n != null && n > 0) Txt(tr("Touchez un véhicule pour le suivre. Places calculées d'après ses horaires ; pâle : sans nouvelles en direct.", "Touch a vehicle to follow it. Positions computed from its times; faded: no live news."), style = Ui.t.small, color = Ui.c.ink3)
}
@Composable
private fun Source(live: Boolean, late: String?) = Txt(listOfNotNull(late, if (live) tr("place calculée d'après ses horaires en direct", "position computed from its live times") else tr("place calculée d'après la fiche horaire, sans direct", "position computed from the timetable, no live data")).joinToString(" · ").let(Words::cap), style = Ui.t.small, color = Ui.c.ink3)

/** Un véhicule dans une liste : sa ligne, où il va, son retard. */
@Composable
fun VehicleRow(v: Vehicle, onClick: () -> Unit) = TapRow(14.dp, onClick) {
    Box(Modifier.widthIn(min = 34.dp), Alignment.Center) { Badge(v.line, size = 30.dp) }
    Column(Modifier.weight(1f)) { Txt(v.toward.ifEmpty { v.mission.ifEmpty { Words.cap(v.line.words()) } }, style = Ui.t.strong, lines = 1); Txt((if (v.halt) tr("à l'arrêt à ", "stopped at ") else tr("prochain arrêt ", "next stop ")) + v.next, style = Ui.t.label, color = Ui.c.ink3, lines = 1) }
    if (v.late >= 1) Txt(Words.late(v.late), style = Ui.t.small, color = Ui.c.late) else if (v.live) Live(size = 12.dp)
}

/** Tous ceux que l'on voit, à choisir. */
@Composable
fun FleetList(l: List<Vehicle>, onPick: (Vehicle) -> Unit) = LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
    item { Txt(tr("En circulation", "Running now"), Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp), Ui.t.title) }
    itemsIndexed(l, { i, v -> v.id + i }) { i, v -> if (i > 0) Rule(64.dp); VehicleRow(v) { onPick(v) } }
}

/** Les grandes lignes d'Île-de-France, d'un geste. */
@Composable
fun FleetLines(onPick: (Line) -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
    Txt(tr("Suivre une ligne", "Follow a line"), style = Ui.t.title)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(12.dp)) { for (l in Book.famous) Box(Modifier.tap(l.words()) { onPick(l) }) { Badge(l, size = 40.dp) } }
    Txt(tr("Un bus, ou une ligne d'une autre ville ? Cherchez son numéro dans la recherche, puis touchez « En direct ».", "A bus, or a line in another city? Look up its number in the search, then touch “Live”."), style = Ui.t.label, color = Ui.c.ink2)
}
