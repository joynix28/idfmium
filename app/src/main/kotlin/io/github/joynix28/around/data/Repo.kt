// SPDX-License-Identifier: MIT
package io.github.joynix28.around.data

import io.github.joynix28.around.core.*
import io.github.joynix28.around.net.*
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Les deux calculateurs officiels, avec la clé que chacun attend. */
fun idfm(k: Ring) = Navitia("https://prim.iledefrance-mobilites.fr/marketplace/v2/navitia", Source.PRIM, k) { mapOf("apikey" to it) }
fun trains(k: Ring) = Navitia("https://api.sncf.com/v1/coverage/sncf", Source.SNCF, k) { mapOf("Authorization" to "Basic " + java.util.Base64.getEncoder().encodeToString("$it:".toByteArray())) }

/** Ce qui part d'un arrêt. @param stale faute de réseau, ce sont les derniers horaires connus. @param why pourquoi le service officiel n'a pas répondu. */
@Serializable
data class Table(val departures: List<Departure>, val source: Source, val at: Long, val stale: Boolean = false, val why: String? = null)

/** Des trajets, et d'où ils viennent. */
/** @param note un souhait qui n'a pas pu être respecté. */
class Found(val options: List<Option>, val at: Long, val sources: List<Source>, val why: String? = null, val note: String? = null)

/** Le même chemin à plusieurs heures : une seule proposition, avec ses départs suivants. */
data class Option(val journeys: List<Journey>, val tags: Set<Tag> = emptySet()) {
    val first get() = journeys.first()
    val key get() = first.legs.filter { it.ride }.joinToString(">") { it.line!!.id + "@" + (it.from.zone ?: it.from.name) }.ifEmpty { first.legs.first().mode.name }
}
enum class Tag { FAST, WALK, DIRECT, FIRST }

/**
 * Une question, plusieurs services. L'officiel d'abord ; l'ouvert complète, et prend le relais quand
 * l'officiel manque. Celui qui a répondu est toujours nommé.
 */
class Repo(first: OpenData, keys: () -> List<Key>, private val shelf: File?, val ai: Ai = Ai(keys), private val towns: () -> Towns = { Towns.NONE }) {
    /** Les données ouvertes : celles livrées avec l'application, puis de plus fraîches dès qu'elles sont là. */
    @Volatile var open: OpenData = first
    private val official = Ring { keys().filter { it.on && it.of == Services.PRIM.id }.map { it.secret } }
    val prim = Prim(official)
    val nav = idfm(official)
    val sncf = trains(Ring { keys().filter { it.on && it.of == Services.SNCF.id }.map { it.secret } })

    // --- Trajets

    /** @param early ce qui est déjà trouvé, pendant que le reste se cherche. */
    suspend fun plan(from: Place, to: Place, w: Wishes, early: (Found) -> Unit = {}): Found { val home = caller(); return aside {
        if (Geo.meters(from.pt, to.pt) < 20) throw Fault(Fault.Kind.SAME)
        val local = Geo.inIdf(from.pt) && Geo.inIdf(to.pt); val far = Geo.meters(from.pt, to.pt) > 25_000
        val free = async { attempt { val near = async { if (w.localBus) attempt { feeders(from, to, w) }.getOrDefault(emptyList()) else emptyList() }; val l = attempt { Open.plan(from, to, w) }; near.await().let { m -> if (m.isEmpty()) l.getOrThrow() else l.getOrDefault(emptyList()) + m } } }
        val official = async { attempt { if (local) official(from, to, w) else emptyList() } }
        val a = official.await(); val main = a.getOrNull().orEmpty(); val now = System.currentTimeMillis(); val close = (w.at ?: now) - now < 5_400_000
        suspend fun ready(l: List<Journey>) = l.map { enrich(it, to, w) }.let { if (close) tell(rails(refresh(it, now), now)) else it }
        // L'officiel s'affiche dès qu'il est là ; le service ouvert le complète ensuite.
        fun small(l: List<Journey>) = if (w.localBus) l.filter { j -> j.legs.none { it.bigBus } } else l
        val first = if (main.isEmpty()) emptyList() else ready(main).also { l -> if (!free.isCompleted) small(l).takeIf { it.isNotEmpty() }?.let { l -> Found(Rank.options(l, w, now), now, listOf(Source.PRIM)).let { withContext(home) { early(it) } } } }
        val b = if (main.isEmpty()) free.await() else withTimeoutOrNull(6_000) { free.await() } ?: Result.success(emptyList<Journey>()).also { free.cancel() }
        val more = b.getOrDefault(emptyList())
        // La SNCF nomme mal ses lignes : elle ne sert que si le service ouvert n'a rien trouvé hors d'Île-de-France.
        val rail = if (first.isEmpty() && more.isEmpty() && !local && far && sncf.ready) attempt { sncf.plan(from, to, w) }.getOrDefault(emptyList()) else emptyList()
        val every = Links.safe(first + if (more.isEmpty()) rail else ready(stay(more, w))); val fit = small(every); val all = fit.ifEmpty { every }
        if (all.isEmpty()) throw (if (local) a.exceptionOrNull() else null) ?: b.exceptionOrNull() ?: Fault(Fault.Kind.NOTHING)
        Found(Rank.options(all, w, now), now, listOfNotNull(Source.PRIM.takeIf { main.isNotEmpty() }, Source.OPEN.takeIf { more.isNotEmpty() }, Source.SNCF.takeIf { rail.isNotEmpty() }), if (local) a.exceptionOrNull()?.say else null,
            if (w.localBus && fit.isEmpty()) tr("Aucun trajet avec seulement un bus de quartier. Voici les autres.", "No trip with only a local bus. Here are the others.") else null)
    } }

    /** Le calculateur officiel ne sait pas ce qu'est un grand bus : on lui redemande sans ceux qu'il vient de proposer, deux fois au plus. */
    private suspend fun official(from: Place, to: Place, w: Wishes): List<Journey> { var out = nav.plan(from, to, w); val skip = HashSet<String>()
        repeat(2) { val more = if (w.localBus) out.flatMap { it.legs }.filter { it.bigBus }.map { it.line!!.id }.count(skip::add) else 0; if (more == 0) return out; out = out + attempt { nav.plan(from, to, w, skip) }.getOrDefault(emptyList()) }; return out }

    /**
     * Les trains d'abord, sans aucun bus ; puis, à la place d'une longue marche, le bus de quartier qui mène à la gare.
     * Un express direct cacherait ces trajets-là.
     */
    private suspend fun feeders(from: Place, to: Place, w: Wishes): List<Journey> = coroutineScope {
        val most = if (w.lessWalk) 8 else w.maxWalk; val at = w.at ?: System.currentTimeMillis()
        // Le bus va plus vite que les pieds : on regarde aussi les trains que l'on manquerait en marchant.
        val rail = Open.plan(from, to, w.copy(at = at + if (w.arrive) 1_200_000 else -1_200_000, avoid = w.avoid + setOf(Mode.BUS, Mode.NIGHT, Mode.COACH), maxWalk = 45, lessWalk = false, localBus = false)).filter { it.rides.isNotEmpty() }.let { l -> if (w.arrive) l.sortedByDescending { it.end } else l.sortedBy { it.start } }.take(6)
        // Les trains qui se suivent partagent la même question : les bus d'une heure et demie, d'un coup.
        fun buses(l: List<Leg>, gate: (Leg) -> Place, time: (Leg) -> Long, ask: suspend (Place, Long, Long) -> List<Journey>) = l.groupBy { gate(it).name }.values.take(2).flatMap { g -> Links.batches(g, 5_400_000, time).take(3).map { b -> async { attempt { ask(gate(b[0]), time(b.first()), time(b.last())) }.getOrDefault(emptyList()).filter { j -> j.legs.none { it.bigBus } } } } }
        val there = buses(rail.filter { Links.far(it.legs.first()) }.map { it.rides.first() }, { it.from.place() }, { it.start }) { g, _, last -> Open.shuttle(from, g, last - 60_000, true, w) }
        val back = buses(rail.filter { Links.far(it.legs.last()) }.map { it.rides.last() }, { it.to.place() }, { it.end }) { g, first, _ -> Open.shuttle(g, to, first, false, w) }
        val a = there.awaitAll().flatten(); val b = back.awaitAll().flatten()
        rail.map { Links.fed(it, a, b) }.filter { j -> listOf(j.legs.first(), j.legs.last()).none { !it.ride && it.minutes > most } && if (w.arrive) j.end <= at else j.start >= at - 60_000 }
    }

    /** Un métro que l'on quitte trop tôt, pour finir à pied jusqu'au train suivant : on y reste jusqu'à l'arrêt le plus proche. Une seule question par changement, quelle que soit l'heure. */
    private suspend fun stay(l: List<Journey>, w: Wishes): List<Journey> = coroutineScope {
        val all = l.flatMap { j -> j.legs.indices.filter { Links.walksOn(j, it) }.map { Links.spot(j, it) to j.legs[it] } }.distinctBy { it.first }.take(4); if (all.isEmpty()) return@coroutineScope l
        val next = all.map { (k, a) -> async { k to attempt { Open.run(a.trip!!, a.to.pt, a.planEnd) }.getOrNull()?.let { r -> val i = r.calls.indexOfFirst { Geo.meters(it.pt, a.to.pt) < 150 && it.name == a.to.name }; val t = r.calls.getOrNull(i)?.let { it.arrPlan ?: it.depPlan ?: it.time }; if (t == null) null else r.calls.drop(i + 1).take(8).mapNotNull { c -> (c.arrPlan ?: c.depPlan ?: c.time)?.let { c to it - t } } }.orEmpty() } }.awaitAll().toMap()
        l.map { j -> j.legs.indices.fold(j) { x, i -> if (Links.walksOn(x, i)) next[Links.spot(x, i)]?.let { Links.stay(x, i, it, w.pace) } ?: x else x } }
    }

    /** Le vrai tracé des voies, la voiture où monter, la sortie à prendre. */
    fun enrich(j: Journey, to: Place?, w: Wishes): Journey = j.copy(legs = j.legs.mapIndexed { i, l ->
        if (!l.ride) return@mapIndexed l
        val stops = l.calls.map { it.pt }; val track = if (l.mode.rail || l.mode == Mode.FUNI || l.mode == Mode.CABLE) open.rails.along(l.line!!.id, stops) else null
        val next = j.legs.drop(i + 1).firstOrNull { it.ride }; val walkOut = j.legs.drop(i + 1).none { it.ride }
        val seat = if (l.mode == Mode.METRO || l.mode.heavy) open.seat(l.to.quay, way(track ?: stops, true), next?.from?.quay, next?.let { n -> way(open.rails.along(n.line!!.id, n.calls.take(2).map { it.pt }) ?: n.calls.map { it.pt }, false) }, if (walkOut) to?.pt ?: j.legs.last().to.pt else null, w.wheelchair) else null
        val exit = (seat?.second ?: l.exit?.let { e -> open.exit(e.id)?.let { o -> o.copy(name = Places.sign(o.name).ifEmpty { e.name }) } ?: e })?.takeIf { walkOut && it.words().isNotEmpty() }
        val goal = if (next != null) tr("pour changer vers ", "to change to ") + next.line!!.words() else exit?.let { tr("pour la sortie ", "for exit ") + it.words() } ?: tr("pour sortir au plus vite", "for the quickest way out")
        // Le meilleur d'abord : la voiture que publie la RATP, puis ce que dit le calculateur, puis le dessin des quais.
        val board = (seat?.first ?: l.board ?: deck(l, way(track ?: l.path.takeIf { it.size > 2 } ?: stops, true), next?.from?.pt ?: to?.pt ?: j.legs.last().to.pt, next != null))?.copy(goal = goal)
        l.copy(path = track ?: l.path.ifEmpty { stops }, board = board, exit = exit, alerts = l.alerts.filter { it.level != Level.LIFT || w.wheelchair })
    })

    /** Là où personne ne publie la voiture : ce que le dessin des quais permet d'affirmer. Un TGV a ses places numérotées. En Île-de-France, une rame est courte ou longue ; ailleurs, elle peut tout être. */
    private fun deck(l: Leg, way: Double?, goal: Pt, link: Boolean): Board? = if (way == null || l.mode != Mode.RER && l.mode != Mode.TRAIN) null else open.deck(l.to.pt, l.to.quay, l.to.platform, way, goal, if (!Geo.inIdf(l.to.pt)) listOf(50, 110, 220) else when (l.long) { true -> listOf(200, 225); false -> listOf(95, 130); null -> listOf(95, 130, 225) }, link)

    /** Le cap d'un train quand il arrive, ou quand il part. */
    private fun way(p: List<Pt>, end: Boolean): Double? { if (p.size < 2) return null; val t = Track(p); val m = minOf(160.0, t.length); return if (end) Geo.bearing(t.at(t.length - m), t.at(t.length)) else Geo.bearing(t.at(0.0), t.at(m)) }

    /** Les heures de cet instant, d'après les passages aux arrêts où l'on monte. Peu de demandes : trois arrêts au plus. */
    suspend fun refresh(l: List<Journey>, now: Long): List<Journey> = aside {
        if (!prim.ready) return@aside l
        val zones = l.flatMap { j -> j.rides.filter { it.start in now - 120_000..now + 4_500_000 }.mapIndexed { i, r -> (r.from.zone ?: "") to (r.start + i * 1_800_000L) } }.filter { it.first.isNotEmpty() }.groupBy { it.first }.entries.sortedBy { e -> e.value.minOf { it.second } }.map { it.key }.take(3)
        val tables = zones.map { z -> async { z to attempt { prim.departures(z, 25_000) }.getOrNull() } }.awaitAll().toMap()
        l.map { j -> adjust(j, tables, now) }
    }

    fun adjust(j: Journey, tables: Map<String, List<Departure>?>, now: Long): Journey = adjust(j, now) { l -> tables[l.from.zone]?.let { match(l, it) } }

    private fun adjust(j: Journey, now: Long, find: (Leg) -> Departure?): Journey {
        val legs = j.legs.toMutableList(); var changed = false
        for (i in legs.indices) {
            val l = legs[i]; if (!l.ride || l.end < now) continue
            val d = find(l) ?: continue
            val shift = d.time - l.planStart
            if (abs(shift) > 5_400_000) continue
            val m = l.moved(shift, d.live || l.live); legs[i] = m.copy(end = if (l.live && l.end != l.planEnd && abs((l.end - l.planEnd) - shift) < 120_000) l.end else m.end, cancelled = l.cancelled || d.cancelled, mission = l.mission.ifEmpty { d.mission }, long = d.long ?: l.long, toward = l.toward.ifEmpty { d.toward }, from = m.from.copy(platform = d.platform ?: l.from.platform))
            changed = true
        }
        return if (changed) settle(j.copy(legs = legs, made = now)) else j
    }

    /** Les trains du reste de la France : la voie et le retard que la SNCF publie, gare de départ par gare de départ. */
    private suspend fun rails(l: List<Journey>, now: Long): List<Journey> = coroutineScope {
        fun uic(x: Leg) = if (x.ride && x.mode.heavy && x.from.zone == null && x.start in now - 300_000..now + 10_000_000) open.stations.uic(x.from.pt) else null
        val all = l.flatMap { it.legs }.mapNotNull(::uic).distinct().take(3); if (all.isEmpty()) return@coroutineScope l
        val rows = all.map { u -> async { u to attempt { Nomade.station(u) }.getOrDefault(emptyList()) } }.awaitAll().toMap()
        l.map { j -> adjust(j, now) { x -> val r = rows[uic(x)].orEmpty(); (r.firstOrNull { it.number.isNotEmpty() && it.number == x.mission } ?: r.firstOrNull { abs(it.plan - x.planStart) < 45_000 && Words.alike(it.toward, x.toward) > 0.6 })?.let { Departure(x.line!!, x.toward, it.time, it.plan, true, it.cancelled, it.platform, x.mission.ifEmpty { it.number }) } } }
    }

    /** Ce que la SNCF écrit sur les trains de ces trajets. */
    private suspend fun tell(l: List<Journey>): List<Journey> { if (l.none { j -> j.legs.any(Sncf::mine) }) return l; val n = Sncf.load(); return if (n.isEmpty()) l else l.map { j -> j.copy(legs = j.legs.map { Sncf.tell(it, n) }) } }

    /** Ce trajet-là, aux heures de maintenant, chez le service qui l'a trouvé. */
    suspend fun renew(j: Journey): Journey = aside { again(j) }
    private suspend fun again(j: Journey): Journey {
        val now = System.currentTimeMillis(); if (j.source != Source.OPEN) return refresh(listOf(j), now).first()
        // Un trajet assemblé ici, un bus puis un train : personne d'autre ne le connaît en entier, chaque véhicule se relit donc à part.
        if (j.ref == null) return tell(rails(refresh(listOf(settle(j.copy(made = now, legs = coroutineScope { j.legs.map { l -> async { if (l.ride && l.trip != null && l.end > now && l.start < now + 4_500_000) aboard(l, true) else l } }.awaitAll() }))), now), now)).first()
        val tail = j.legs.drop(j.kept); val head = j.legs.take(j.kept).map { if (it.ride) aboard(it) else it }
        val n = attempt { Open.renew(j.copy(legs = tail)) }.getOrNull()?.takeIf { x -> x.legs.size == tail.size && x.legs.zip(tail).all { (a, b) -> a.ride == b.ride && a.line?.id == b.line?.id } } ?: return tell(rails(refresh(listOf(j.copy(legs = head + tail)), now), now)).first()
        val m = j.copy(made = now, legs = head + tail.zip(n.legs) { a, b -> if (!a.ride) a.copy(start = b.start, end = b.start + (a.end - a.start), planStart = b.planStart, planEnd = b.planStart + (a.planEnd - a.planStart)) else if (Geo.meters(a.to.pt, b.to.pt) > 200) a.moved(b.start - b.planStart, b.live) else b.copy(path = a.path, board = a.board, exit = a.exit, toward = a.toward, mission = a.mission.ifEmpty { b.mission }, from = b.from.copy(platform = b.from.platform ?: a.from.platform), to = b.to.copy(platform = b.to.platform ?: a.to.platform)) })
        return tell(rails(refresh(listOf(settle(m)), now), now)).first()
    }

    /** Les marches se recalent sur les véhicules qui les entourent. */
    fun settle(j: Journey): Journey = j.settled()

    /** Un véhicule, aux heures de sa propre course : l'arrivée de celui où l'on est assis. @param soon il n'est pas encore là, et son départ compte aussi. */
    private suspend fun aboard(l: Leg, soon: Boolean = false): Leg { val r = attempt { run(l.from.place(), l.departure()) }.getOrNull()?.takeIf { it.live } ?: return l
        val calls = l.calls.map { c -> r.calls.firstOrNull { x -> (x.zone != null && x.zone == c.zone || Geo.meters(x.pt, c.pt) < 90) && abs((x.arrPlan ?: x.depPlan ?: x.time ?: 0) - (c.arrPlan ?: c.depPlan ?: c.time ?: 0)) < 600_000 }?.let { x -> c.copy(arr = x.arr ?: c.arr, dep = x.dep ?: c.dep) } ?: c }
        val end = calls.lastOrNull()?.arr ?: return l; val start = if (soon) calls.first().dep ?: l.start else l.start; return l.copy(calls = calls, from = l.from.copy(dep = start), to = l.to.copy(arr = end), start = start, end = end, live = true) }

    /** Où en est le véhicule de cette étape, avant de nous prendre. */
    suspend fun coming(l: Leg): Pair<Prim.Run, Coming?>? = aside { run(l.from.place(), l.departure())?.let { r -> r to Coming.of(l, r.id, r.calls, r.live && !r.cancelled) } }

    /** Ce véhicule-là, dans la liste des passages : même ligne, même heure prévue, même mission ou même direction. */
    fun match(l: Leg, all: List<Departure>): Departure? {
        val same = all.filter { it.line.id == l.line!!.id }; if (same.isEmpty()) return null
        fun near(d: Departure) = (if (l.mission.isNotEmpty() && d.mission == l.mission) 1.0 else 0.0) + Words.alike(l.toward, d.toward) + (if (l.from.quay != null && d.quay == l.from.quay) 0.6 else 0.0)
        val exact = same.filter { d -> d.plan != null && abs(d.plan - l.planStart) <= 60_000 || abs(d.time - l.start) <= 45_000 }
        exact.filter { near(it) > 0.35 }.maxByOrNull(::near)?.let { return it }
        // Métro et tram roulent à la fréquence, sans horaire affiché : le premier qui passe après l'arrivée à quai.
        if (l.mode == Mode.METRO || l.mode == Mode.TRAM) return same.filter { it.time >= l.start - 60_000 && it.time <= l.start + 900_000 && near(it) > 0.5 }.minByOrNull { it.time }
        return null
    }

    /** Les autres départs qui feraient l'affaire à la place de [l], relus à l'instant. Null quand on n'a pas pu les lire. @param from les premiers qui comptent. */
    suspend fun others(l: Leg, from: Long, most: Int): List<Departure>? = aside { attempt { departures(l.from.place(), 25_000).departures }.getOrNull()?.let { all -> others(l, all).filter { !it.cancelled && it.time > from && abs(it.time - l.start) > 45_000 }.take(most) } }

    /** Les prochains véhicules qui font le même chemin que [l]. */
    fun others(l: Leg, all: List<Departure>): List<Departure> { val same = all.filter { it.line.id == l.line!!.id }; val q = same.filter { l.from.quay != null && it.quay == l.from.quay }; return (if (l.mode.road && q.isNotEmpty()) q else same).filter { Words.alike(l.toward, it.toward) > 0.45 || l.mission.isNotEmpty() && it.mission == l.mission || l.mode.road && q.isNotEmpty() }.sortedBy { it.time } }

    // --- Passages

    private fun file(p: Place) = shelf?.let { File(it, "arret_" + p.key.filter { c -> c.isLetterOrDigit() } + ".json") }

    /** Le numéro d'arrêt d'Île-de-France de cet endroit, même décrit par un autre service. */
    fun zone(p: Place): String? = p.zone ?: if (p.kind == Kind.STOP && p.open == null && p.uic == null && Geo.inIdf(p.pt)) open.stops.near(p.pt, 300.0).filter { Words.alike(p.name, it.first.name) > 0.6 }.minByOrNull { it.second }?.first?.zone else null

    /** Les derniers passages gardés servent hors connexion : ceux des soixante derniers arrêts regardés suffisent. */
    fun tidy() { runCatching { shelf?.listFiles { f -> f.name.startsWith("arret_") }.orEmpty().sortedByDescending { it.lastModified() }.drop(60).forEach { it.delete() }; shelf?.listFiles { f -> f.name.startsWith(NEW) && System.currentTimeMillis() - f.lastModified() > 60_000 }?.forEach { it.delete() } } }
    /** Écrit d'abord à côté, puis remplace d'un coup : une coupure ne laisse jamais la moitié d'un arrêt à lire hors connexion. */
    private fun keep(p: Place, t: Table) { runCatching { file(p)?.let { f -> val n = File(shelf, NEW + System.nanoTime() + f.name); n.writeText(Jx.encodeToString(Table.serializer(), t.copy(departures = t.departures.take(120)))); if (!n.renameTo(f)) n.delete() } } }

    suspend fun departures(p: Place, ttl: Long = 20_000): Table = aside {
        val r = attempt { ask(p, ttl) }
        r.getOrNull()?.let { t -> if (t.departures.isNotEmpty()) keep(p, t); return@aside t }
        val now = System.currentTimeMillis(); val old = runCatching { file(p)?.readText()?.let { Jx.decodeFromString(Table.serializer(), it) } }.getOrNull()
        val left = old?.takeIf { now - it.at < 4 * 3_600_000L }?.departures?.filter { it.time > now }.orEmpty()
        if (left.isNotEmpty()) return@aside old!!.copy(departures = left.map { it.copy(live = false, atStop = false) }, stale = true, why = r.exceptionOrNull()?.say)
        throw r.exceptionOrNull()!!
    }

    /** Hors d'Île-de-France : tous les réseaux ouverts et, pour les trains, ce que la SNCF dit elle-même en direct. */
    private suspend fun far(p: Place): Table = coroutineScope {
        val now = System.currentTimeMillis(); val uic = p.uic ?: if (p.modes.isEmpty() || p.modes.any { it.heavy }) open.stations.uic(p.pt) else null
        val rows = async { if (uic == null) emptyList() else attempt { Nomade.station(uic) }.getOrDefault(emptyList()) }
        val l = attempt { Open.departures(p, 300) }; val r = rows.await(); if (l.isFailure && r.isEmpty()) throw l.exceptionOrNull()!!
        Table(Nomade.mix(l.getOrDefault(emptyList()), r).filter { it.time > now - 45_000 }.sortedBy { it.time }, Source.OPEN, now, why = l.exceptionOrNull()?.say)
    }

    private suspend fun ask(p: Place, ttl: Long): Table = coroutineScope {
        val z = zone(p); val now = System.currentTimeMillis(); var why: String? = null; if (z == null) return@coroutineScope far(p)
        fun keep(l: List<Departure>) = l.filter { it.time > now - 45_000 || it.atStop }.sortedBy { it.time }
        val live = attempt { prim.departures(z, ttl) }
        live.onSuccess { l -> if (l.any { it.time > now }) return@coroutineScope Table(keep(l), Source.PRIM, now) }.onFailure { why = if ((it as? Fault)?.kind == Fault.Kind.NOTHING) null else it.say }
        // Arrêt sans temps réel : la fiche horaire, présentée comme telle.
        if (nav.ready) attempt { nav.departures(z, now) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@coroutineScope Table(keep(it), Source.PRIM, now, why = why) }
        val all = keep(Open.departures(p, 200)); val own = open.stops.find(z)?.let(open.stops::lines)?.mapTo(HashSet()) { it.id }.orEmpty()
        // Le service ouvert répond pour tout un quartier : seules restent les lignes de cet arrêt-là.
        Table(all.filter { it.line.id in own }.ifEmpty { all }, Source.OPEN, now, why = why)
    }

    /**
     * La course d'un véhicule, arrêt par arrêt. Le temps réel officiel d'abord, puis le calculateur, puis le
     * service ouvert. Un numéro n'est demandé qu'au service qui l'a donné.
     */
    suspend fun run(p: Place, d: Departure): Prim.Run? = aside { ride(p, d) }
    private suspend fun ride(p: Place, d: Departure): Prim.Run? {
        if (d.line.id.startsWith("C") && prim.ready) attempt { runs(d.line.id) }.getOrNull()?.let { l -> (l.firstOrNull { it.id == d.trip } ?: l.filter { r -> r.calls.any { it.zone == p.zone && abs((it.dep ?: it.arr ?: 0) - d.time) < 90_000 } }.maxByOrNull { Words.alike(it.toward, d.toward) })?.let { return it } }
        if (nav.isTrip(d.trip)) (if (d.line.id.startsWith("C")) nav else sncf).let { s -> if (s.ready) attempt { s.run(d.trip!!, d, p) }.getOrNull()?.let { return it } }
        if (Open.isTrip(d.trip)) attempt { Open.run(d.trip!!, p.pt, d.plan ?: d.time) }.getOrNull()?.let { return it }
        // Aucun numéro utilisable : la même ligne, à la même minute, chez le service ouvert.
        val same = attempt { Open.departures(p, 250, d.time - 300_000) }.getOrNull().orEmpty().filter { it.line.id == d.line.id || it.line.name == d.line.name && it.line.mode == d.line.mode }.minByOrNull { minOf(abs(it.time - d.time), abs((it.plan ?: it.time) - (d.plan ?: d.time))) + if (Words.alike(it.toward, d.toward) > 0.5) 0 else 600_000 } ?: return null
        return if (minOf(abs(same.time - d.time), abs((same.plan ?: same.time) - (d.plan ?: d.time))) > 180_000) null else attempt { Open.run(same.trip.orEmpty(), p.pt, same.plan ?: same.time) }.getOrNull()
    }

    // --- Recherche

    /** @param towns les villes de ce nom ; [far] quand c'est d'elles que l'on parle, avant tout arrêt d'ici. @param shop un magasin ou un lieu dans une ville : il passe avant les arrêts. */
    class Hits(val lines: List<Line>, val stops: List<Place>, val places: List<Place>, val busy: Boolean, val failed: String? = null, val towns: List<Place> = emptyList(), val far: Boolean = false, val shop: Boolean = false) { val none get() = lines.isEmpty() && stops.isEmpty() && places.isEmpty() && towns.isEmpty()
        /** Ce que l'on choisirait en validant sans rien toucher. */
        val first: Place? get() = if (far) towns.firstOrNull() else if (shop) places.firstOrNull() ?: stops.firstOrNull() else stops.firstOrNull() ?: towns.firstOrNull() ?: places.firstOrNull() }

    private val roadless = Regex("\\d{4,5} [^,]*")
    /** Les arrêts et les villes tout de suite, sans réseau ; les adresses et les commerces dès qu'ils arrivent. */
    fun search(text: String, near: Pt?, kept: List<Place>, stopsOnly: Boolean = false): Flow<Hits> = channelFlow {
        val q = text.trim(); if (q.isEmpty()) { send(Hits(emptyList(), emptyList(), emptyList(), false)); return@channelFlow }
        Places.coordinates(q)?.let { p -> val a = attempt { Places.at(p) }.getOrNull(); send(Hits(emptyList(), emptyList(), listOf(Place(a?.name ?: "%.5f, %.5f".format(java.util.Locale.ROOT, p.lat, p.lon), a?.detail.orEmpty(), p.lat, p.lon, Kind.ADDRESS, via = a?.via.orEmpty())), false)); return@channelFlow }
        val known = kept.mapNotNullTo(HashSet()) { it.zone }
        val found = open.stops.search(q, near, 24, known); val best = found.firstOrNull()?.score ?: 0f
        val own = found.filter { it.score >= best - if (best > 1.2f) 0.42f else 0.55f }.map { it.score to open.stops.place(it.row) } + open.stations.search(q).filter { it.second > 0.85f }.map { it.second to it.first }
        // Une ville dite en entier, ou une ville et ce que l'on y cherche. Un arrêt d'ici qui porte exactement ce nom reste devant : Rome est aussi un métro.
        val top = own.maxByOrNull { it.first }; val sure = top != null && top.first > 1.2f && top.second.modes.any { it.rail } && Words.says(top.second.name, q)
        // « Hôpital » est aussi un bourg de Moselle : un genre de lieu, tout seul, se cherche autour de soi.
        val sort = if (stopsOnly) null else Trade.of(q); val cities = if (sort != null) emptyList() else towns().named(q, near).filter { !sure || it.first.people >= 10_000 }
        // Un village du Doubs s'appelle Venise : s'il est loin d'ici, il laisse sa place à l'autre.
        val city = cities.firstOrNull()?.takeIf { it.second > 0.99f && (it.first.people >= 5_000 || near != null && Geo.meters(near, it.first.pt) < 50_000) }?.first; val far = city != null && !sure && (!city.french || city.people >= 100_000 || top == null || top.first < 1.1f)
        /** Trop loin pour y aller en bus : c'est de la ville que l'on parle. */
        fun away(p: Pt) = near == null || Geo.meters(near, p) > 60_000
        val quests = if (city != null || sure) emptyList() else towns().split(q, near)
        // « Pharmacie », tout court ou à Tarbes : ce n'est pas un nom, ce sont toutes celles d'autour.
        val trade = sort?.let { t -> near?.let { t to it } } ?: if (stopsOnly) null else quests.firstNotNullOfOrNull { x -> Trade.of(x.what)?.let { it to x.town.pt } }; var shops = emptyList<Place>()
        fun score(p: Place) = maxOf(stopScore(q, p, near, known), quests.filter { it.near(p.pt) }.maxOfOrNull { if (it.gate) (if (p.modes.any { m -> m.heavy }) 1f else 0f) else it.names.maxOf { n -> stopScore(n, p, it.town.pt, known) } - 0.05f } ?: 0f)
        fun pick(more: List<Place>) = (own + more.map { score(it) to it }).sortedByDescending { it.first }.fold(ArrayList<Place>()) { l, (s, p) -> if (s > 0.5f) { val i = l.indexOfFirst { o -> o.key == p.key || Geo.meters(o.pt, p.pt) < 450 && o.modes.any { it.heavy } == p.modes.any { it.heavy } && (o.uic != null || p.uic != null || o.open != null && p.open != null) && Words.alike(o.name + " " + o.detail, p.name + " " + p.detail) >= 0.5 }
            // La même gare, vue par deux services : celui qui dit sa ville, son métro et ses bus la garde.
            if (i < 0) l += p else if (l[i].uic != null && p.open != null) l[i] = p }; l }.take(if (stopsOnly) 30 else 12)
        val mine = kept.filter { it.kind != Kind.STOP && Words.alike(q, it.name + " " + it.detail) > 0.55 }
        val lines = if (stopsOnly) emptyList() else Book.search(q).take(4); val more = q.length >= 3
        // Tout ce qui arrive se range à mesure : les gares de la ville, les arrêts, les villes, puis le reste.
        var gates = if (far && city!!.french) (big + open.stations.near(city.pt, city.reach)).filter { Geo.meters(it.pt, city.pt) < city.reach / 2 }.take(6) else emptyList(); var wing: Place? = null; val stops = ArrayList<Place>(); val there = ArrayList(cities.map { it.first.place }); val all = ArrayList(mine); val m = Mutex(); var failed: String? = null; var left = 0
        fun sum(done: List<Place>? = null): Hits { val s = pick(stops); val places = done ?: (listOfNotNull(wing) + shops + rank(q, all, near, quests).filter { r -> shops.none { Geo.meters(it.pt, r.pt) < 60 } && (trade == null || Geo.meters(trade.second, r.pt) < 40_000) }).distinctBy { it.key }; val abroad = far || !sure && there.firstOrNull()?.let { it.land != null && away(it.pt) } == true
            // La ville est nommée : quelques arrêts suffisent, pour que ses gares, son aéroport et ses rues se voient sans chercher.
            val few = if (trade != null) s.filter { Geo.meters(trade.second, it.pt) < 5_000 }.take(3) else if (city == null && !abroad) s else s.take(if (abroad) 3 else 4); return Hits(lines, (if (abroad) gates + few else few + gates).distinctBy { it.key }, places, left > 0, failed.takeIf { all.isEmpty() && left == 0 }, if (stopsOnly) emptyList() else there.take(3), abroad, shops.isNotEmpty() || quests.any { !it.gate } && places.isNotEmpty() && s.none { score(it) > 1.1f }) }
        left = if (more) 1 else 0; send(sum(mine)); if (!more) return@channelFlow
        kotlinx.coroutines.delay(260)
        // Une petite ville n'a que ses gares : celle du village voisin, ou de l'autre côté de la frontière, n'est pas à elle.
        suspend fun gates(name: String, land: String, p: Pt, people: Int = 0) = Open.gates(p, if (people >= 400_000) 8_000 else if (people >= 100_000) 5_000 else 3_000).filter { Lands.at(it.pt).let { c -> c == null || c == land } }.map { it.copy(detail = listOf(name, Lands.name(land)).joinToString(", "), land = land) }
        suspend fun visit(name: String, land: String, p: Pt, people: Int = 0) { gates(name, land, p, people).let { l -> m.withLock { gates = l } }; if (!stopsOnly) attempt { Open.airport(p) }.getOrNull()?.let { a -> m.withLock { wing = a } } }
        val asks = buildList<suspend () -> List<Place>> { val here = near != null && Lands.french(near)
            if (trade != null) add { Places.around(trade.first, trade.second).let { l -> m.withLock { shops = l } }; emptyList() }
            if (city != null && !city.french) add { visit(city.name, city.land, city.pt, city.people); emptyList() }
            // Une ville lointaine que l'on ne connaissait pas : elle arrive avec les lieux, puis ses gares à leur tour.
            add { Open.search(q, near).also { l -> if (city == null && !sure && quests.isEmpty()) l.firstOrNull { it.kind == Kind.TOWN && it.land != null && away(it.pt) && Words.plain(it.name) == Words.plain(q) }?.let { t -> m.withLock { left++ }; this@channelFlow.launch { attempt { visit(t.name, t.land!!, t.pt) }; m.withLock { left--; send(sum()) } } } } }
            // Une ville est nommée : on cherche chez elle, dans les magasins d'OpenStreetMap, le registre national et les cartes de l'IGN.
            for (x in quests) if (x.gate) { if (!x.town.french) add { gates(x.town.name, x.town.land, x.town.pt, x.town.people) } } else { for (w in x.names) add { Open.search(w, x.town.pt, true) }; if (x.town.french && !stopsOnly) { for (w in x.names) add { Places.firms(w, x.town.pt, x.town.let { if (it.people > 400_000) it.code.take(2) else it.code }) }; if (q.length >= 4) add { Places.sights(x.what, x.town.pt, x.town.code) } } }
            if (!stopsOnly) { add { Places.addresses(q, near) }; if (quests.isEmpty() && city == null && !sure && q.length >= 4 && !Towns.street(q)) { add { Places.firms(q, near) }; if (near != null) for (w in Towns.names(q)) add { Open.search(w, near, true) }; if (here) add { Places.sights(q, near) } } } }
        left = asks.size
        coroutineScope { asks.forEach { f -> launch { val r = attempt { f() }; m.withLock { left--; r.onSuccess { l -> for (p in l) when (p.kind) { Kind.STOP -> if (p.zone == null && stops.none { it.key == p.key }) stops += p
            // Une ville que l'on ne connaissait pas. Celles de France sont toutes dans le téléphone ; d'ailleurs, une seule suffit, la plus connue.
            Kind.TOWN -> if (city == null && !sure && p.land != null && Words.plain(p.name) == Words.plain(q) && there.none { it.land != null }) there.add(0, p); else -> all += p } }.onFailure { failed = it.say }; send(sum()) } } } }
        // Quatre magasins du même nom dans la même ville : leur rue les distingue.
        val done = sum(); val vague = done.places.groupBy { it.name to it.detail }.values.filter { l -> l.size > 1 || l[0].detail.isEmpty() || done.shop && roadless.matches(l[0].detail) }.flatten().take(6); if (vague.isEmpty() || stopsOnly) return@channelFlow
        val named = vague.map { p -> async { p.key to attempt { withTimeoutOrNull(2_500) { Places.at(p.pt) } }.getOrNull() } }.awaitAll().toMap(); send(sum(done.places.map { p -> named[p.key]?.let { a -> p.copy(detail = listOf(a.name, a.detail).filter { it.isNotBlank() }.joinToString(", ")) } ?: p }))
    }.flowOn(Dispatchers.Default) // Des dizaines de milliers de noms : le clavier ne doit pas les attendre.

    /** Le lieu que ces mots désignent le plus sûrement : l'un des siens, un arrêt, puis une adresse. */
    suspend fun best(text: String, near: Pt?, m: Mine): Place? = withContext(Dispatchers.Default) {
        val t = text.trim(); val w = Words.plain(t); if (w.isEmpty()) return@withContext null
        if (w in setOf("maison", "la maison", "chez moi", "home", "domicile")) m.home?.let { return@withContext it }; if (w in setOf("travail", "le travail", "boulot", "bureau", "au travail", "work")) m.work?.let { return@withContext it }
        m.places.firstOrNull { Words.alike(it.name, t) > 0.85 }?.let { return@withContext it }
        // « la gare », sans dire laquelle : la plus proche.
        if (near != null && Phrase.bare(t)) (if (Geo.inIdf(near)) open.stops.near(near, 9_000.0, 200).firstOrNull { (r, _) -> open.stops.modes(r).any { it.heavy } }?.first?.let(open.stops::place) else null).let { it ?: open.stations.near(near, 30_000.0).firstOrNull() }?.let { return@withContext it }
        val digits = t.any(Char::isDigit); open.stops.search(t, near, 1, m.known.mapNotNullTo(HashSet()) { it.zone }).firstOrNull()?.takeIf { h -> h.score > 1.32f && !digits && (Words.says(h.row.name, t) || towns().named(t, near).none { it.second > 0.99f && it.first.people >= 100_000 }) }?.let { return@withContext open.stops.place(it.row) }
        var last: Hits? = null; withTimeoutOrNull(5_000) { search(t, near, m.known).collect { last = it } }; val h = last ?: return@withContext null
        return@withContext if (digits) h.places.firstOrNull() ?: h.stops.firstOrNull() else h.first
    }

    /** Note un arrêt d'ailleurs comme [StopIndex] note ceux d'Île-de-France, pour les ranger ensemble. */
    private fun stopScore(q: String, p: Place, near: Pt?, known: Set<String>): Float {
        val t = Words.list(q); val name = Words.list(p.name); val town = Words.list(p.detail); if (t.isEmpty()) return 0f
        val own = Words.found(t, name); val hits = t.mapIndexed { i, x -> maxOf(own[i], 0.82f * (town.maxOfOrNull { Words.match(x, it) }?.takeIf { it > 0.7f } ?: 0f), if (x == "gare" && p.modes.any { it.heavy }) 0.78f else 0f) }; if (hits.any { it == 0f }) return 0f
        var s = hits.average().toFloat() + 0.22f * name.count { n -> t.any { Words.match(it, n) > 0.7f } } / name.size.coerceAtLeast(1) + (if (p.modes.any { it.heavy }) 0.13f else if (p.modes.any { it.rail }) 0.10f else 0f)
        // Un arrêt d'un autre pays passe après ceux d'ici, sauf s'il est nommé mieux qu'eux ; à Lisbonne, Belém n'est pas au Brésil.
        if (p.land != null && (near == null || Lands.french(near))) s -= 0.16f
        if (near != null) { val m = Geo.meters(near, p.pt); s += closeness(m) - when { m < 400_000 -> 0f; m < 1_500_000 -> 0.05f; else -> 0.3f } }
        return if (p.key in known) s + 0.3f else s
    }

    fun rank(q: String, all: List<Place>, near: Pt?, quests: List<Quest> = emptyList()): List<Place> {
        val digits = q.any(Char::isDigit); val tokens = Words.list(q); val wants = quests.filter { !it.gate }.flatMap { x -> x.names.map { x to Words.list(it) } }; val nick = Towns.names(q).map(Words::list)
        // « Lidl Tarbes » : le nom doit dire Lidl, et l'endroit être à Tarbes.
        fun asked(p: Place): Double = wants.filter { it.first.near(p.pt) }.maxOfOrNull { (x, l) -> val name = Words.list(p.name); val hits = Words.found(l, name); if (hits.any { it < 0.5f }) 0.0 else hits.average() + 0.12 + 0.1 * (1 - Geo.meters(p.pt, x.town.pt) / x.town.reach) + (if (Words.plain(x.town.name) in Words.plain(p.detail)) 0.12 else 0.0) - name.size * 0.01 } ?: 0.0
        fun usual(p: Place): Double {
            val name = Words.list(p.name); if (nick.size > 1 || nick[0] != tokens) nick.maxOf { l -> Words.found(l, name).minOrNull() ?: 0f }.takeIf { it > 0.9f }?.let { return 1.1 + (near?.let { closeness(Geo.meters(it, p.pt)) } ?: 0f) }
            val rest = Words.list(p.detail); val own = Words.found(tokens, name); val hits = tokens.mapIndexed { i, t -> maxOf(own[i], 0.8f * (rest.maxOfOrNull { Words.match(t, it) } ?: 0f)) }
            val km = near?.let { Geo.meters(it, p.pt) / 1000 }
            return hits.average() - 0.35 * hits.count { it < 0.3f } + (if (digits && p.kind == Kind.ADDRESS) 0.25 else 0.0) + (if (!digits && p.kind == Kind.POI && name.firstOrNull() == tokens.firstOrNull()) 0.15 else 0.0) + when { km == null -> 0.0; km < 3 -> 0.22; km < 15 -> 0.14; km < 60 -> 0.05; else -> -0.05 } - (if (p.land != null && (near == null || Lands.french(near))) 0.12 else 0.0) - name.size * 0.01
        }
        fun score(p: Place) = maxOf(usual(p), asked(p))
        val out = ArrayList<Place>()
        for ((p, s) in all.map { it to score(it) }.sortedByDescending { it.second }) { if (s < if (wants.isEmpty()) 0.42 else 0.6) continue
            // Le même endroit, vu par deux services : on garde le premier, avec l'adresse la plus précise des deux.
            val i = out.indexOfFirst { o -> val d = Geo.meters(o.pt, p.pt); d < 160 && Words.alike(o.name, p.name) > 0.5 || o.name == p.name && o.detail == p.detail && d < 400 }
            if (i < 0) out += p else if (out[i].kind == Kind.POI && p.kind == Kind.POI && p.detail.length > out[i].detail.length) out[i] = out[i].copy(detail = p.detail) }
        return out.take(10)
    }

    /** Les plus grandes gares. */
    val big: List<Place> get() = open.stops.big.map(open.stops::place)

    // --- Autour

    /** Un arrêt proche. @param table ce qui en part, quand le service l'a donné d'un coup. */
    class Spot(val place: Place, val meters: Int, val table: Table? = null)

    /** Les arrêts autour d'un point, partout en France. En Île-de-France, sans réseau. */
    suspend fun nearby(p: Pt, meters: Double = 700.0, limit: Int = 12): List<Spot> = aside { spots(p, meters, limit) }
    private suspend fun spots(p: Pt, meters: Double, limit: Int): List<Spot> {
        if (Geo.inIdf(p) && open.stops.near(p, 2_500.0, 1).isNotEmpty()) return around(p, meters, limit).map { Spot(it.first, it.second) }
        val now = System.currentTimeMillis(); var l = emptyList<Open.Near>(); var fail: Throwable? = null
        for (m in listOf(meters.toInt(), 1_600, 4_000)) { attempt { Open.around(p, m, limit) }.onSuccess { l = it }.onFailure { fail = it }; if (l.size >= 3 || fail != null) break }
        if (l.isEmpty()) return around(p, meters, limit).map { Spot(it.first, it.second) }.ifEmpty { fail?.let { throw it }; emptyList() }
        return l.map { Spot(it.place, it.meters, Table(it.departures, Source.OPEN, now)) }
    }

    fun around(p: Pt, meters: Double = 700.0, limit: Int = 12): List<Pair<Place, Int>> = if (!Geo.inIdf(p) || open.stops.near(p, 2_500.0, 1).isEmpty()) open.stations.near(p, 3_000.0).take(limit).map { it to Geo.meters(p, it.pt).toInt() } else (open.stops.near(p, meters, 40).ifEmpty { open.stops.near(p, 2_500.0, 6) }).map { open.stops.place(it.first) to it.second.toInt() }.take(limit)

    // --- Véhicules

    /** Où sont les véhicules d'une ligne, d'après leurs horaires en direct. C'est une estimation, et elle se dit. */
    suspend fun runs(line: String): List<Prim.Run> = aside { prim.runs(line, open.stops::find) }
    suspend fun vehicles(line: String): List<Vehicle> = aside { place(runs(line), System.currentTimeMillis()) }
    private val ways = object : LinkedHashMap<String, Track>(64, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Track>?) = size > 600 }
    private fun way(l: String, a: Call, b: Call): Track { val k = "$l${a.lat}${a.lon}${b.lat}${b.lon}"; synchronized(ways) { ways[k] }?.let { return it }; return Track(open.rails.along(l, listOf(a.pt, b.pt)) ?: listOf(a.pt, b.pt)).also { synchronized(ways) { ways[k] = it } } }

    /** Le morceau de sa route entre deux arrêts, quand le service a donné la route entière. */
    private fun part(r: Prim.Run, a: Call, b: Call): Track { val k = r.id + a.arr + b.arr + a.name; synchronized(ways) { ways[k] }?.let { return it }; val t = Track(r.path); val x = t.snap(a.pt); val y = t.snap(b.pt, x?.along ?: 0.0)
        return (if (x == null || y == null || y.along - x.along < 5) Track(listOf(a.pt, b.pt)) else Track(t.slice(x.along, y.along))).also { synchronized(ways) { ways[k] = it } } }

    fun place(runs: List<Prim.Run>, now: Long): List<Vehicle> = runs.mapNotNull { r ->
        if (r.next < 0 || r.cancelled) return@mapNotNull null
        // Son prochain arrêt change en route : celui qu'il n'a pas encore quitté à cet instant.
        val at = r.calls.indexOfFirst { !it.skipped && maxOf(it.dep ?: 0, it.arr ?: 0) > now }; if (at < 0) return@mapNotNull null
        val n = r.calls[at]; val t = n.arr ?: n.dep ?: return@mapNotNull null; val prev = r.calls.take(at).lastOrNull { !it.skipped }; val halt = now >= t && n.dep != null; val late = ((t - (n.arrPlan ?: n.depPlan ?: t)) / 60_000).toInt(); val id = r.id
        fun v(p: Pt, h: Double) = Vehicle(id, r.line, p, h, r.toward, r.mission, n.name, if (halt) n.dep else t, late, r.calls, r.live, halt)
        if (prev == null) {
            // Pas encore parti de son terminus : il ne roule pas.
            val gone = at > 0; val wait = t - now; if (!gone && wait > (if (r.line.mode == Mode.METRO || r.line.mode == Mode.TRAM || r.line.mode.road) 150_000 else 0)) return@mapNotNull null
            val speed = when (r.line.mode) { Mode.METRO -> 9.0; Mode.TRAM -> 6.5; Mode.BUS, Mode.NIGHT -> 5.0; else -> 14.0 }; val after = r.calls.getOrNull(at + 1)
            val back = open.rails.before(r.line.id, n.pt, after?.pt, (wait / 1000.0).coerceAtLeast(0.0) * speed)
            return@mapNotNull if (back != null) v(back.first, back.second) else if (after != null) v(n.pt, Geo.bearing(n.pt, after.pt)) else v(n.pt, 0.0)
        }
        val left = prev.dep ?: prev.arr ?: return@mapNotNull null; val share = ((now - left).toDouble() / (t - left).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        val way = if (r.path.size > 1) part(r, prev, n) else way(r.line.id, prev, n); val m = way.length * if (r.line.mode.rail) glide(share) else share; v(way.at(m), way.heading(m))
    }

    /** Tout ce qui roule dans ce cadre. Les voies d'Île-de-France sont dans le téléphone : on y pose ses trains. */
    suspend fun moving(a: Pt, b: Pt, zoom: Double): List<Open.Hop> = aside { val (z, fine) = depth(zoom); val h = Open.hops(a, b, z, System.currentTimeMillis(), fine)
        // Un car de nuit sans arrêt pendant des heures : sa place ne serait qu'une supposition.
        h.filter { !it.line.mode.road || it.end - it.start < 1_500_000 }.map { x -> if (x.line.mode.rail && x.line.id.startsWith("C")) x.along(way(x.line.id, x.from, x.to).pts) else x } }
    @Volatile private var look = Fleet()
    /**
     * Les véhicules que l'on voit ici, et un peu autour : un petit geste sur la carte, ou la page des véhicules ouverte depuis l'accueil,
     * ne redemande rien. Seule la France métropolitaine est suivie : quand la carte n'en montre pas, personne n'est interrogé.
     */
    suspend fun fleet(a: Pt, b: Pt, zoom: Double): Fleet = aside { val see = Area(a, b); val d = depth(zoom); val t = System.currentTimeMillis(); look.takeIf { it.covers(see, d, t) }?.let { return@aside it }
        val wide = see.wider(0.15); Fleet(Lands.mainland(wide)?.let { moving(it.low, it.high, zoom) }.orEmpty(), wide, d, t).also { look = it } }
    /** Un train d'aujourd'hui, par son numéro, partout en France. */
    suspend fun trains(number: String): List<Vehicle> = aside { val h = Open.hops(Pt(41.2, -5.3), Pt(51.6, 9.7), 8.0, System.currentTimeMillis(), 2).filter { x -> x.number.split(' ').last().let { it == number || number.length > 2 && it.startsWith(number) } }; Fleet(h).at(System.currentTimeMillis()).sortedBy { it.mission.length }.take(6) }

    // --- Trafic

    @Volatile private var kept: Prim.Traffic? = null
    val lastTraffic get() = kept
    /** @param only ces lignes suffisent. Sans clé officielle, cela évite d'écouter tout le réseau. */
    suspend fun traffic(force: Boolean = false, only: Collection<Line>? = null, part: (Prim.Traffic) -> Unit = {}): Prim.Traffic { val now = System.currentTimeMillis(); kept?.takeIf { !force && now - it.at < 90_000 }?.let { return it }; val home = caller(); var why: Throwable? = null
        return aside { if (prim.ready) attempt { prim.traffic(if (force) 0 else 60_000) }.onSuccess { kept = it; return@aside it }.onFailure { why = it }
            val r = attempt { listen(only ?: Book.famous) { sum -> withContext(home) { part(sum()) } } }.getOrElse { throw why ?: it }; if (only == null) kept = r; r } }

    private val heard = HashMap<String, Pair<Long, Map<Line, List<Alert>>>>()
    /** Les mêmes annonces officielles sans clé : lues dans le service ouvert, aux quelques gares où passent toutes ces lignes. */
    private suspend fun listen(lines: Collection<Line>, part: suspend (() -> Prim.Traffic) -> Unit): Prim.Traffic = coroutineScope { val now = System.currentTimeMillis(); val gate = kotlinx.coroutines.sync.Semaphore(6); val i = open.stops
        // Une seule ligne : à ses deux bouts et au milieu, pour entendre aussi ce qui n'en concerne qu'un morceau.
        val spots = lines.singleOrNull()?.let { l -> i.on(l).let { s -> listOfNotNull(s.firstOrNull(), s.getOrNull(s.size / 2), s.lastOrNull()).distinct() } } ?: i.cover(lines); val modes = lines.mapTo(HashSet()) { it.mode }
        val by = HashMap<String, LinkedHashMap<String, Alert>>(); val good = java.util.concurrent.atomic.AtomicInteger()
        fun sum() = Prim.Traffic(now, synchronized(by) { by.mapValues { (_, a) -> a.values.sortedWith(compareBy({ it.level.ordinal }, { !it.whole })) } }, open = true)
        // Chaque gare entendue s'affiche aussitôt, sans attendre les autres.
        spots.map { s -> async { gate.acquire(); try { val k = s.zone + modes.sorted().joinToString(); (synchronized(heard) { heard[k] }?.takeIf { now - it.first < 420_000 }?.second ?: attempt { Open.news(Pt(s.lat.toDouble(), s.lon.toDouble()), if (i.isRail(s)) 380 else 130, modes) }.getOrNull()?.also { synchronized(heard) { heard[k] = now to it } })?.let { m ->
            good.incrementAndGet(); synchronized(by) { m.forEach { (l, a) -> val box = by.getOrPut(l.id) { LinkedHashMap() }; a.forEach { box.putIfAbsent(it.title, it) } } }; part(::sum) } } finally { gate.release() } } }.awaitAll()
        if (spots.isNotEmpty() && good.get() == 0) throw Fault(Fault.Kind.OFFLINE); sum() }

    /** Une ligne que le téléphone ne connaît pas d'avance : n'importe quel réseau hors d'Île-de-France. */
    fun away(l: Line) = Book[l.id] == null

    /** Ses parcours, trouvés autour de l'endroit où on l'a vue passer. */
    suspend fun ways(l: Line, near: Place): List<Pair<String, List<Call>>> = aside { for (m in listOf(90, 400, 1_500)) { val w = Open.ways(l, listOf(near.pt), m, near.clock); if (w.isNotEmpty()) { kept2[l.id] = w; return@aside w.map { it.toward to it.calls } } }; throw Fault(Fault.Kind.NOTHING) }
    private val kept2 = java.util.concurrent.ConcurrentHashMap<String, List<Prim.Run>>()
    /** Le tracé de ces parcours, pour la carte. */
    fun paths(l: Line): List<List<Pt>> = kept2[l.id].orEmpty().map { r -> r.path.ifEmpty { r.calls.map { it.pt } } }

    /** Ce qui roule sur elle, dans la partie française de ses parcours. */
    suspend fun hops(l: Line, near: Place): List<Open.Hop> = aside { if (kept2[l.id] == null) ways(l, near); val p = kept2[l.id].orEmpty().flatMap { r -> r.calls.map { it.pt } }; val z = if (p.isEmpty()) null else Lands.mainland(Area(Pt(p.minOf { it.lat } - 0.004, p.minOf { it.lon } - 0.004), Pt(p.maxOf { it.lat } + 0.004, p.maxOf { it.lon } + 0.004)))
        if (z == null) emptyList() else Open.hops(z.low, z.high, if (l.mode.heavy) 8.0 else if (l.mode == Mode.METRO || l.mode == Mode.TRAM) 9.0 else 14.0, System.currentTimeMillis(), if (l.mode.heavy) 3 else 4).filter { it.line.name == l.name && it.line.mode == l.mode && (it.line.color == l.color || it.line.network == l.network) } }

    /** Ce que son réseau annonce sur elle, entendu là où elle passe. */
    suspend fun news(l: Line, near: Place): Prim.Traffic = aside { Prim.Traffic(System.currentTimeMillis(), Open.news(near.pt, 250, setOf(l.mode)).entries.associate { (a, b) -> a.id to b.sortedWith(compareBy({ it.level.ordinal }, { !it.whole })) }, open = true) }

    /** Un quai où une ligne s'arrête, dans un sens. @param toward où elle va de là, le plus souvent d'abord. */
    class Quay(val id: String, val way: String?, val toward: List<String>) { val words get() = toward.take(2).joinToString(" / ") }
    suspend fun quays(p: Place, l: Line): List<Quay> = aside { val seen = ArrayList<Departure>(); var fail: Throwable? = null
        // La nuit, ou pour une ligne rare, on regarde aussi un matin et une fin d'après-midi de semaine.
        for (t in listOf(Open.busy(8, p.clock), System.currentTimeMillis(), Open.busy(17, p.clock), Open.busy(12, p.clock))) { attempt { Open.hour(p, 200, t) }.onSuccess { d -> seen += d.filter { it.line.id == l.id && it.quay != null } }.onFailure { fail = it }; if (seen.map { it.way }.distinct().size > 1) break }
        if (seen.isEmpty()) fail?.let { throw it }
        // Un même quai, un même sens. Deux abris du même côté de la rue n'en font qu'un : celui où il passe le plus.
        seen.groupBy { it.quay!! to it.way }.map { (k, d) -> Quay(k.first, k.second, d.groupingBy { it.toward }.eachCount().entries.sortedByDescending { it.value }.map { it.key }) to d.size }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.way to it.words } }

    /** Sa fiche horaire à ce quai, ce jour-là. */
    suspend fun sheet(p: Place, l: Line, q: Quay, day: java.time.LocalDate): List<Departure> = aside { val rail = l.mode.heavy && q.way != null; Open.sheet(q.id, p.pt, day, p.clock, rail).filter { it.line.id == l.id && (it.way == q.way || !rail && (q.way == null || it.way == null)) } }

    companion object {
        /** Un fichier pas encore à sa place. */ private const val NEW = "neuf_"
        /** Ce que l'on demande selon le recul : les grands trains, puis ceux des régions, puis tout, de plus en plus fin. */
        fun depth(zoom: Double) = when { zoom < 7.2 -> 6.0 to 2; zoom < 9.4 -> 8.0 to 3; zoom < 11.5 -> 10.0 to 3; zoom < 15.3 -> 14.0 to 4; else -> 14.0 to 5 }
    }
    /** De quel zoom, et avec quelle finesse, regarder une ligne entière : un métro se voit de loin, un bus de près. */
    fun mesh(l: Line) = if (l.mode.heavy) 8.0 to 3 else if (l.mode == Mode.METRO || l.mode == Mode.TRAM) 9.0 to 3 else 14.0 to 4
    /** Tout ce qui roule sur une ligne, sans clé : ce que le service ouvert voit dans son cadre, réduit à elle. */
    suspend fun hops(l: Line): List<Open.Hop> = aside { val s = open.stops.on(l); if (s.isEmpty()) return@aside emptyList(); val (z, fine) = mesh(l)
        // Des tracés grossiers suffisent, dix fois plus légers : les vraies voies sont dans le téléphone.
        Open.hops(Pt(s.minOf { it.lat }.toDouble() - 0.004, s.minOf { it.lon }.toDouble() - 0.004), Pt(s.maxOf { it.lat }.toDouble() + 0.004, s.maxOf { it.lon }.toDouble() + 0.004), z, System.currentTimeMillis(), fine).filter { it.line.id == l.id }.map { it.along(open.rails.along(l.id, listOf(it.from.pt, it.to.pt))) } }

    /** Les parcours d'une ligne, de bout en bout : l'officiel, sinon le service ouvert. */
    suspend fun ways(l: Line): List<Pair<String, List<Call>>> = aside { if (prim.ready) attempt { nav.ways(l.id, System.currentTimeMillis()).map { it.toward to it.calls } }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@aside it }
        trace(l).map { it.toward to it.calls }.ifEmpty { throw Fault(Fault.Kind.NOTHING) } }

    /** Ses courses types d'après le service ouvert, avec leur tracé rue par rue. */
    suspend fun trace(l: Line, near: Place? = null): List<Prim.Run> = aside { kept2[l.id]?.let { return@aside it }; if (away(l)) { if (near != null) ways(l, near); return@aside kept2[l.id].orEmpty() }
        val s = open.stops.on(l); if (s.isEmpty()) return@aside emptyList() // Là où il passe peu d'autres lignes, on voit loin dans la journée ; et loin les uns des autres, pour n'oublier aucune branche.
        val calm = s.sortedBy { it.lines.size }.take((s.size / 2).coerceAtLeast(6)).map { Pt(it.lat.toDouble(), it.lon.toDouble()) }; val at = arrayListOf(calm.first()); val want = if (l.mode.heavy) 4 else 2
        while (at.size < minOf(want, calm.size)) at += calm.filter { it !in at }.maxByOrNull { p -> at.minOf { Geo.meters(it, p) } } ?: break
        Open.ways(l, at).also { if (it.isNotEmpty()) kept2[l.id] = it } }
}

/** L'arrêt de ce passage, tel qu'on peut l'ouvrir ou l'interroger. */
fun Call.place() = Place(name, town, lat, lon, Kind.STOP, zone?.let { "IDFM:$it" } ?: quay?.takeIf { it.startsWith(Open.OWN) }, clock = clock)
