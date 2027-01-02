// SPDX-License-Identifier: MIT
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.ui.kit.*
import io.github.joynix28.around.ui.view.*

// Les gestes de chaque écran, sans effet : sur une image, personne ne touche.

val R = object : ResultsActions { override fun back() {}; override fun from() {}; override fun to() {}; override fun swap() {}; override fun time() {}; override fun wishes() {}; override fun set(w: Wishes) {}; override fun open(o: Option, j: Journey) {}; override fun later() {}; override fun earlier() {}; override fun retry() {}; override fun save() {}; override fun keys() {} }
val D = object : DetailActions { override fun start() {}; override fun save() {}; override fun share() {}; override fun watch() {}; override fun take(leg: Int, d: Departure) {}; override fun stop(c: Call) {}; override fun line(l: Line) {}; override fun show(i: Int) {}; override fun alert(a: Alert, l: Line?) {} }
val V = object : LiveActions { override fun quit() {}; override fun voice() {}; override fun next() {}; override fun back() {}; override fun steps() {}; override fun take(d: Departure) {}; override fun replan() {} }
val H = object : HomeActions { override fun search() {}; override fun mic() {}; override fun ask() {}; override fun go(p: Place) {}; override fun setHome() {}; override fun setWork() {}; override fun addPlace() {}; override fun edit(p: Place) {}; override fun trip(t: Trip, j: Journey?) {}; override fun tripMenu(t: Trip) {}; override fun stop(p: Place) {}; override fun locate() {}; override fun resume() {}; override fun keys() {}; override fun update() {}; override fun line(l: Line) {}; override fun plans() {} }
val S = object : SearchActions { override fun back() {}; override fun type(t: TextFieldValue) {}; override fun pick(p: Place) {}; override fun line(l: Line) {}; override fun here() {}; override fun map() {}; override fun mic() {}; override fun ask() {}; override fun chat() {}; override fun forget() {} }
val A = object : StopActions { override fun back() {}; override fun save() {}; override fun from() {}; override fun to() {}; override fun screen() {}; override fun only(id: String?) {}; override fun line(l: Line) {}; override fun open(d: Departure) {}; override fun retry() {}; override fun widget() {}; override fun alert(a: Alert, l: Line?) {} }
val B = object : ScreenActions { override fun back() {}; override fun only(id: String?) {}; override fun kind(k: Show) {}; override fun platform(v: String?) {}; override fun toward(t: String?) {}; override fun widget() {} }
val T = object : TrafficActions { override fun line(l: Line) {}; override fun retry() {}; override fun keys() {}; override fun find() {} }
val L = object : LineActions { override fun back() {}; override fun mine() {}; override fun stop(c: Call) {}; override fun vehicle(v: Vehicle) {}; override fun sheet(s: io.github.joynix28.around.net.Places.Sheet) {}; override fun map() {}; override fun retry() {}; override fun keys() {} }
val W = object : TableActions { override fun back() {}; override fun way(i: Int) {}; override fun day(i: Int) {}; override fun open(d: Departure) {}; override fun retry() {} }

// Trois pages que l'application assemble devant une carte : les mêmes, sans elle.

@Composable fun HomePage(s: HomeState, now: Long, modifier: Modifier = Modifier) = Column(modifier.fillMaxSize().background(Ui.c.bg)) {
    Column(Modifier.background(Ui.c.card).padding(top = 16.dp, bottom = 14.dp), Arrangement.spacedBy(12.dp)) { WhereTo(true, H, Modifier.padding(horizontal = 16.dp)); Shortcuts(s.mine, H) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) { homeItems(s, now, H) } }
@Composable fun TripPage(s: DetailState, now: Long) = LazyColumn(Modifier.fillMaxSize().background(Ui.c.card), contentPadding = PaddingValues(top = 20.dp)) { item { DetailHead(s, now, D); Spacer(Modifier.height(14.dp)) }; detailSteps(s, now, D) }
@Composable fun GuidePage(s: LiveState, now: Long, gps: Boolean = false) = Box(Modifier.fillMaxSize().background(Color(0xFFDDE6DC))) { Column { LiveSign(s, now, Modifier.padding(12.dp).padding(top = 28.dp)); if (gps) GpsChip(s.gps, s.fix, s.cue.phase == Phase.RIDE, Modifier.padding(start = 12.dp)) {} }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).background(Ui.c.card).padding(vertical = 18.dp)) { LivePanel(s, now, V) } }
val F = object : FleetActions { override fun kind(k: Kin) {}; override fun line() {}; override fun list() {}; override fun aboard() {}; override fun hold() {}; override fun stops() {}; override fun drop() {}; override fun page(l: Line) {} }

/** Le panneau des véhicules, tel qu'il se pose en bas de la carte. */
@Composable
fun Fleeting(s: FleetState, now: Long) = Column(Modifier.fillMaxSize().background(Ui.c.card).padding(16.dp), Arrangement.spacedBy(12.dp)) { FleetPanel(s, now, F) }
