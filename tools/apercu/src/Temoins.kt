// SPDX-License-Identifier: MIT
import androidx.compose.foundation.layout.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.net.Places
import io.github.joynix28.around.net.Prim
import io.github.joynix28.around.ui.kit.*
import io.github.joynix28.around.ui.view.*

/**
 * Les écrans témoins : chaque écran de l'application, avec des trajets et des passages écrits ici, toujours les mêmes.
 * Aucun réseau, aucune clé, aucune horloge : deux dessins ne diffèrent que si le code a changé. À chaque envoi, la CI
 * les refait et montre ce qui a bougé (tools/qualite/images.py).
 */
private object Told {
    /** Un mercredi, à neuf heures. */ val now = Times.iso("2026-12-30T08:00:00Z")!!; private const val M = 60_000L
    val home = Real.stop("64741"); val nation = Real.stop("71673"); val lazare = Real.stop("71370")
    val a = Book["C01742"]!!; val j = Book["C01739"]!!; val l = Book["C01740"]!!; val nine = Book["C01379"]!!; val one = Book["C01371"]!!; val bus = Line("x", "6404", Mode.BUS, 0xFF0B52C4.toInt(), -1)
    fun at(n: String, k: Int, late: Int = 0, p: Pt = home.pt) = Call(n, p.lat, p.lon, arr = now + (k + late) * M, dep = now + (k + late) * M, arrPlan = now + k * M, depPlan = now + k * M)
    fun walk(from: String, to: String, k: Int, n: Int, vararg s: Step) = Leg(Mode.WALK, at(from, k), at(to, k + n), now + k * M, now + (k + n) * M, meters = n * 70, path = listOf(home.pt, Geo.move(home.pt, 40.0, n * 70.0)), steps = s.toList())
    fun ride(line: Line, toward: String, stops: List<String>, k: Int, n: Int, late: Int = 0, board: Board? = null, track: String? = null, live: Boolean = true, off: Boolean = false, alerts: List<Alert> = emptyList(), exit: Exit? = null): Leg { val c = stops.mapIndexed { i, x -> at(x, k + n * i / (stops.size - 1), late).let { if (i == 0) it.copy(platform = track) else it } }
        return Leg(line.mode, c.first(), c.last(), now + (k + late) * M, now + (k + n + late) * M, now + k * M, now + (k + n) * M, line, toward, "NATO".takeIf { line.mode.heavy }.orEmpty(), live = live, cancelled = off, calls = c, board = board, alerts = alerts, exit = exit, long = if (line.mode.heavy) true else null) }
    val works = Alert("t", "Travaux entre Auber et Nation", "Le dernier train part à 22 h 45.", Level.WORKS, listOf(listOf(now - M, now + 600 * M))); val stuck = Alert("u", "Trafic ralenti", "Une panne de signalisation à Bécon les Bruyères. Retour à la normale vers 10 h.", Level.DISTURBED, listOf(listOf(now - 30 * M, now + 60 * M)))
    /** Une fiche finie, reconduite : cela se lit sur la carte du trajet, à l'arrêt et sur la fiche. */
    val loose = Alert(Alert.UNSURE + "reconduits", "Horaires à confirmer", "Ce réseau n'a publié ses horaires que jusqu'au 29 décembre 2026. En attendant la suite, l'application reprend ceux des mêmes jours, avant cette date. Ils changent rarement, mais vérifiez avant un trajet important.", Level.INFO)
    private val rer = listOf(home.name, "Nanterre - Préfecture", "La Défense", "Charles de Gaulle - Étoile", "Auber", "Châtelet - Les Halles", "Gare de Lyon", "Nation")
    /** Le trajet du matin, [d] minutes plus tard. */
    fun direct(d: Int, late: Int = 0, off: Boolean = false) = Journey(listOf(walk("Mairie de Houilles", home.name, d + 2, 5, Step(Turn.STRAIGHT, "Avenue Charles de Gaulle", 160), Step(Turn.LEFT, "Rue Gambetta", 190, 160)), ride(a, "Boissy-Saint-Léger", rer, d + 9, 24, late, Board(4, 10, Board.Zone.FRONT, goal = "pour la sortie 5 · 15 place de la Nation"), "B", off = off, alerts = listOf(works), exit = Exit("5", "15 place de la Nation", 48.8484, 2.3959)), walk("Nation", "Place de la Nation", d + 33 + late, 3)), Source.PRIM, now)
    /** Avec une correspondance, [d] minutes plus tard. */
    fun changed(d: Int, off: Boolean = false) = Journey(listOf(walk("Mairie de Houilles", home.name, d, 5), ride(j, "Paris Saint-Lazare", listOf(home.name, "La Garenne-Colombes", "Gare Saint-Lazare"), d + 7, 12, board = Board(zone = Board.Zone.FRONT, goal = "pour changer vers le métro 9", half = true), track = "E", off = off, alerts = listOf(stuck)), walk("Gare Saint-Lazare", "Saint-Augustin", d + 19, 6), ride(nine, "Mairie de Montreuil", listOf("Saint-Augustin", "Havre - Caumartin", "République", "Nation"), d + 27, 12, live = false, board = Board(2, 5, Board.Zone.FRONT, goal = "pour sortir au plus vite")), walk("Nation", "Place de la Nation", d + 39, 2)), Source.OPEN, now)
    val road = Journey(listOf(ride(bus, "La Défense", listOf("Mairie", "Église", "La Défense"), 21, 12, 3, alerts = listOf(loose)), walk("La Défense", "La Défense", 36, 2), ride(one, "Château de Vincennes", listOf("La Défense", "Étoile", "Châtelet", "Nation"), 39, 22, live = false), walk("Nation", "Place de la Nation", 61, 2)), Source.OPEN, now)
    val options = Rank.options(listOf(direct(0, 2), direct(15), direct(30), changed(9), road, changed(3, off = true).let { x -> x.copy(legs = x.legs.map { l -> if (l.line == j) l.copy(line = this.l) else l }) }), Wishes(at = now), now)
    fun leaving(line: Line, toward: String, k: Int, late: Int = 0, track: String? = null, live: Boolean = true, off: Boolean = false, via: List<String> = emptyList()) = Departure(line, toward, now + (k + late) * M, now + k * M, live, off, track, if (line.mode.heavy) "PALE" else "", via = via)
    val board = Table(listOf(leaving(a, "Boissy-Saint-Léger", 1, track = "B", via = listOf("Nanterre", "La Défense", "Nation")), leaving(j, "Mantes-la-Jolie", 3, 4, "C", via = listOf("Conflans Fin d'Oise", "Poissy")), leaving(bus, "Gare d'Argenteuil", 4), leaving(l, "Paris Saint-Lazare", 6, track = "E", off = true), leaving(a, "Cergy le Haut", 9, 1, "A", via = listOf("Maisons-Laffitte", "Conflans")), leaving(bus, "Plateau", 12, live = false), leaving(j, "Paris Saint-Lazare", 14, track = "E"), leaving(a, "Poissy", 19, track = "A"), leaving(l, "Cergy le Haut", 22, track = "A", live = false)).sortedBy { it.time }, Source.PRIM, now - 6_000)
    val traffic = Prim.Traffic(now - 20_000, mapOf(a.id to listOf(works), j.id to listOf(stuck), l.id to listOf(stuck), one.id to listOf(stuck), nine.id to listOf(Alert("v", "Ligne interrompue", "Entre République et Nation, jusqu'à 11 h.", Level.BLOCKED, listOf(listOf(now - M, now + 120 * M))))))
    /** Un train de la ligne A, entre deux gares. */ val train = Vehicle("v", a, home.pt, 120.0, "Boissy-Saint-Léger", "NATO", "La Défense", now + 180_000, 2, direct(0, 2).legs[1].calls)
    val mine = Mine(home = home.copy(name = "Maison", detail = "Houilles", kind = Kind.ADDRESS), work = nation.copy(name = "Travail", detail = "Nation", kind = Kind.POI), trips = listOf(Trip("a", "Nation", home, nation)), watches = listOf(Watch("w", home)), lines = listOf(a.id, j.id))
}

/** De jour, de nuit, et en grand texte : là où une petite modification casse le plus souvent. */
private fun thrice(n: String, h: Int = 915, f: @androidx.compose.runtime.Composable () -> Unit) { both(n, h, f); picture("$n-grand", h = h, big = 1.5f, content = f) }

val witnesses: List<Pair<String, (String) -> Unit>> = listOf(
    "temoin-resultats" to { n -> thrice(n, 1300) { ResultsView(ResultsState(Told.home, Told.nation, Wishes(), Told.options, false, Told.now - 4_000, listOf(Source.PRIM, Source.OPEN)), Told.now, R, bars) } },
    "temoin-trajet" to { n -> for ((x, k) in listOf("direct" to Told.direct(0, 2), "correspondance" to Told.changed(1))) thrice("$n-$x", 1900) { val s = DetailState(k, mapOf(1 to Told.board.departures.filter { it.line == k.legs[1].line }), true); TripPage(s, Told.now) } },
    "temoin-guidage" to { n -> val j = Told.direct(0, 2); val g = Guidance(j); val a = g.tick(j.start + 20_000); g.next(); val b = g.tick(j.legs[1].start - 180_000); g.next(); val c = g.tick(j.legs[1].start + 300_000); val d = g.tick(j.legs[1].end - 80_000); g.next(); g.next(); val e = g.tick(j.end)
        for ((x, q, t) in listOf(Triple("marche", a, j.start + 20_000), Triple("attente", b, j.legs[1].start - 180_000), Triple("bord", c, j.legs[1].start + 300_000), Triple("descente", d, j.legs[1].end - 80_000), Triple("fin", e, j.end))) thrice("$n-$x", 860) { GuidePage(LiveState(j, q, true, t - 9_000, Told.board.departures.filter { it.line == Told.a }), t) } },
    "temoin-accueil" to { n -> val s = HomeState(Told.mine, mapOf("a" to TripNow(Told.options.first(), Told.now, false)), mapOf("w" to StopNow(Told.board, false)), listOf(Told.home to 90), mapOf(Told.home.key to StopNow(Told.board, false)), located = true, ai = true, nokey = true, update = "9.9")
        thrice(n, 1300) { HomePage(s, Told.now) } },
    "temoin-arret" to { n -> thrice(n, 1500) { StopView(StopState(Told.home, listOf(Told.a, Told.j, Told.l, Told.bus), Told.board, false, saved = true, alerts = listOf(Told.j to Told.stuck, Told.l to Told.stuck, Told.a to Told.works, Told.bus to Told.loose), crowd = IntArray(24) { (it * 37) % 99 }, hour = 9, toilets = listOf("Quai B, avant les portiques"), exits = listOf(Exit("1", "Place André Malraux", 48.92, 2.185))), Told.now, A, bars) } },
    "temoin-ecran" to { n -> val s = ScreenState(Told.home, Told.board.departures.filter { it.line.mode.heavy }, Told.now - 6_000, false, listOf(Told.stuck.title), kinds = listOf(Show.TRAINS, Show.BUS), platforms = listOf("A", "B", "C", "E")); thrice(n) { ScreenView(s, Told.now, false, B, bars) }; picture("$n-couche", 915, 412) { ScreenView(s, Told.now, true, B, PaddingValues(12.dp)) } },
    "temoin-fiche" to { n -> val l = (-180..840 step 13).map { k -> Told.leaving(Told.a, if (k % 4 == 0) "Marne-la-Vallée Chessy" else "Boissy-Saint-Léger", k, live = k in 0..60) }
        thrice(n, 1300) { TableView(TableState(Told.a, Told.home, listOf("Boissy-Saint-Léger", "Cergy le Haut"), 0, 0, Timetable(l, null), doubt = Told.loose), Told.now, W, bars) } },
    "temoin-trafic" to { n -> thrice(n, 1500) { TrafficView(TrafficState(Told.traffic, listOf(Told.a.id, Told.j.id), false), Told.now, T, bars) } },
    "temoin-ligne" to { n -> val w = listOf("Boissy-Saint-Léger" to Told.direct(0).legs[1].calls); val v = listOf(Told.train); val s = LineState(Told.a, listOf(Told.works), w, v, listOf(Places.Sheet("Plan de la ligne A", "", true)), true, Told.now - 9_000)
        for ((k, x) in listOf("infos", "direct").withIndex()) thrice("$n-$x", 1300) { LineView(s, Told.now, k, {}, L, bars) }
        // À l'étranger, ses arrêts et ses horaires restent, sans véhicules.
        thrice("$n-etranger", 1300) { LineView(LineState(Told.bus, emptyList(), w, null, null, false, Told.now - 9_000, away = true, home = false), Told.now, 1, {}, L, bars) } },
    "temoin-vehicules" to { n -> val all = Kin.entries.toSet(); for ((x, s) in listOf("ici" to FleetState(all - Kin.BUS, null, 214, 180, false, null, null, true, false), "suivi" to FleetState(all, null, 214, 180, false, null, Follow(Told.train, Told.train.calls.drop(2)), true, false), "etranger" to FleetState(all, null, 0, 0, false, null, null, true, false, true), "ligne-etranger" to FleetState(all, Told.bus, 0, 0, false, null, null, true, false, true))) thrice("$n-$x", 330) { Fleeting(s, Told.now) } },
    "temoin-recherche" to { n -> fun st(q: String) = SearchState(TextFieldValue(q), "Où allons-nous ?", if (q.isEmpty()) null else Repo.Hits(Book.search(q), Real.open.stops.search(q, Told.home.pt, 8).map { Real.open.stops.place(it.row) }, emptyList(), false), Told.mine, near = Told.home.pt, ai = true)
        thrice(n) { SearchView(st("nation"), S, bars) }; picture("$n-faute") { SearchView(st("houiles"), S, bars) }; picture("$n-vide") { SearchView(st(""), S, bars) } },
)
