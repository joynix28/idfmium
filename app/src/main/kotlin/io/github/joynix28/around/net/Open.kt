// SPDX-License-Identifier: MIT
package io.github.joynix28.around.net

import io.github.joynix28.around.core.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Transitous : les horaires ouverts de toute la France et du monde, avec leur temps réel, sans clé. Il réunit
 * ce que publient les réseaux, en France sur transport.data.gouv.fr : bus, cars, trams, métros, trains, bacs.
 * Tenu par des bénévoles : on lui demande peu, et on le nomme.
 */
object Open {
    private const val HOST = "https://api.transitous.org/api"
    internal const val API = "$HOST/v6"
    private const val IDF = "fr-reseau-urbain-et-interurbain-dile-de-france-mobilites_"
    /** Ce qui distingue ses numéros d'arrêt de ceux des autres services. */
    const val OWN = "MOTIS:"

    private val trips = Regex("^\\d{8}_\\d{2}:\\d{2}_.+")
    /** Un numéro de course de ce service. Lui en demander un autre n'aurait pas de sens. */
    fun isTrip(id: String?) = id != null && trips.matches(id)

    private fun JsonElement?.stopId() = (str("parentId") ?: str("stopId"))

    /** Ce que dit Transitous, et ce que disent les réseaux que le téléphone lit lui-même. L'un des deux suffit : une panne ne se voit que si les deux se taisent. */
    private suspend fun both(own: suspend () -> List<JsonElement>, ask: suspend () -> List<JsonElement>): List<JsonElement> = coroutineScope { val a = async { attempt { ask() } }; val b = attempt { own() }.getOrDefault(emptyList()); val l = a.await(); if (b.isEmpty()) l.getOrThrow() else l.getOrDefault(emptyList()) + b }

    fun mode(m: String?, idf: Boolean = false, name: String? = null): Mode = when (m) {
        "WALK" -> Mode.WALK; "BIKE", "RENTAL" -> Mode.BIKE; "SUBWAY", "METRO" -> Mode.METRO; "SUBURBAN" -> if (idf) Mode.RER else Mode.TRAIN
        "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "RAIL", "LONG_DISTANCE", "NIGHT_RAIL" -> if (idf && Book.isRer(name)) Mode.RER else Mode.TRAIN
        "HIGHSPEED_RAIL" -> Mode.TGV; "TRAM" -> Mode.TRAM; "BUS", "FLEX", "ODM" -> Mode.BUS; "COACH" -> Mode.COACH; "FUNICULAR" -> Mode.FUNI; "AERIAL_LIFT", "AREAL_LIFT", "CABLE_CAR" -> Mode.CABLE; "FERRY" -> Mode.BOAT; else -> Mode.OTHER
    }

    /** Le nom d'usage d'un réseau, d'après le numéro d'une de ses lignes. Le catalogue national le connaît mieux que ses fichiers. */
    @Volatile var named: (String) -> String? = { null }
    /** Les réseaux qu'une région publie aussi, moins bien qu'eux : flux de la région, début des numéros. Voir doubles.tsv. */
    @Volatile var doubles: () -> Map<String, List<String>> = { emptyMap() }
    /** Cette course est la copie d'une autre : l'afficher ferait passer deux fois le même tram, ou un tram qui n'existe plus. */
    private fun copy(e: JsonElement?): Boolean { val route = e.str("routeId") ?: return false; val tag = route.substringBefore('_'); val l = doubles()[tag.removePrefix("fr-").replace(many, "")] ?: return false; val r = route.substring(tag.length + 1); val t = e.str("tripId")?.takeIf { it.startsWith(tag + "_", 15) }?.substring(16 + tag.length)
        return l.any { r.startsWith(it) || t?.startsWith(it) == true } }
    private val many = Regex("--\\d+$")
    private val years = Regex(" ?\\(?20\\d\\d ?[-/] ?(?:20)?\\d\\d\\)?$")

    private fun line(e: JsonElement?): Line {
        val route = e.str("routeId"); val idf = route?.startsWith(IDF) == true; if (idf) Book[route]?.let { return it }
        var m = mode(e.str("mode"), idf, e.str("routeShortName")); val agency = route?.let(named) ?: e.str("agencyName").orEmpty().replace(years, "")
        // Les trains régionaux de la SNCF arrivent parfois marqués « tram ».
        if (m == Mode.TRAM && agency.contains("SNCF", true)) m = Mode.TRAIN
        val said = e.str("displayName").orEmpty(); val brand = said.trimEnd { it.isDigit() || it == ' ' }.takeIf { it.isNotEmpty() && said.length - it.length > 4 }; val short = e.str("routeShortName"); val french = agency.contains("SNCF", true) || agency.contains("TER", false) || agency == "CFF" && brand != null
        // Un autocar de remplacement garde le nom du train, sans son numéro.
        val name = when {
            m.heavy && !french -> Brand.train(short, said, e.str("tripShortName"), agency, m == Mode.TGV).name
            // Des cars de très loin n'ont pas de nom de ligne : celui de la compagnie en dit plus que « Car ».
            m == Mode.COACH && short.isNullOrEmpty() && said.isEmpty() -> agency
            m == Mode.METRO && short != null -> Brand.metro(short, agency)
            else -> short?.takeUnless { it == said && brand != null } ?: when { brand != null && m.road -> brand; m == Mode.TGV -> when { (brand ?: agency).contains("OUIGO", true) -> "OUIGO"; said.contains("Lyria") -> "Lyria"; else -> "TGV" }; (brand ?: agency).contains("Intercit", true) -> "Intercités"; m == Mode.TRAIN && (brand.equals("TER", true) || french) -> "TER"; else -> said.ifEmpty { m.label() } }
        }
        val paint = Tint.hex(e.str("routeColor")); val pen = Tint.hex(e.str("routeTextColor"))
        // Le blanc, le noir et les teintes si pâles qu'elles se perdent sur une carte blanche ne disent rien : l'encre publiée avec, si elle est franche, en dit plus.
        val color = Brand.color(name, agency) ?: paint?.takeIf { it != 0xFF000000.toInt() && Tint.light(it) < 0.82 } ?: pen?.takeIf { paint != null && it != 0xFF000000.toInt() && Tint.contrast(it, -1) >= 3.0 } ?: Tint.fallback(m)
        return Line(route ?: "?", Brand.fit(name.ifEmpty { m.label() }), m, color, pen?.takeIf { it != color && Tint.contrast(it, color) >= 2.6 } ?: Tint.inkOn(color), agency)
    }

    private fun code(s: String) = s.length == 4 && s.all { it.isUpperCase() || it.isDigit() } && s.any(Char::isLetter)
    /** Où il va, et son numéro ou sa mission quand on peut le lire sur le quai. */
    private fun way(e: JsonElement?, at: String?): Pair<String, String> {
        val head = e.str("headsign").orEmpty(); val last = e["tripTo"].str("name").orEmpty(); val heavy = mode(e.str("mode")).heavy; val letters = code(head) && heavy
        fun digits(s: String?) = s?.takeIf { x -> x.length in 3..7 && x.all(Char::isDigit) }
        val number = if (heavy) Brand.number(e.str("tripShortName"), e.str("displayName").orEmpty()).ifEmpty { digits(head).orEmpty() } else ""
        return Words.stop(if (head.isEmpty() || letters || digits(head) != null || at != null && Words.plain(head) == Words.plain(at)) last.ifEmpty { head } else head).let { (n, t) -> if (t.isEmpty() || t in n) n else "$n, $t" } to if (letters) head else number
    }

    private fun call(p: JsonElement?): Call { val id = p.stopId(); val idf = id?.startsWith(IDF) == true; val (n, t) = if (idf) p.str("name").orEmpty() to "" else Words.stop(p.str("name").orEmpty())
        return Call(n, p.num("lat") ?: 0.0, p.num("lon") ?: 0.0, id?.takeIf { idf }?.substringAfterLast(':'), p.str("stopId")?.let { if (it.startsWith(IDF)) it.substringAfterLast(':') else OWN + (id ?: it) }, Times.iso(p.str("arrival")), Times.iso(p.str("departure")), Times.iso(p.str("scheduledArrival")), Times.iso(p.str("scheduledDeparture")), p.str("track"), p.yes("cancelled"), t, Times.clock(p.str("tz"))) }

    private fun turn(s: String?) = when (s) { "LEFT", "HARD_LEFT" -> Turn.LEFT; "SLIGHTLY_LEFT" -> Turn.SLIGHT_LEFT; "RIGHT", "HARD_RIGHT" -> Turn.RIGHT; "SLIGHTLY_RIGHT" -> Turn.SLIGHT_RIGHT; "STAIRS" -> Turn.STAIRS; "ELEVATOR" -> Turn.LIFT; "UTURN_LEFT", "UTURN_RIGHT" -> Turn.UTURN; else -> Turn.STRAIGHT }

    private fun alert(a: JsonElement): Alert {
        val title = Words.fromHtml(a.str("headerText").orEmpty()); val body = Words.fromHtml(a.str("descriptionText").orEmpty()); val works = a.str("cause") in setOf("CONSTRUCTION", "MAINTENANCE")
        val level = when { Prim.isLift(title) || a.str("effect") == "ACCESSIBILITY_ISSUE" -> Level.LIFT; Prim.isLighter(title) || a.str("effect") == "NO_EFFECT" -> Level.INFO; works -> Level.WORKS; a.str("effect") == "NO_SERVICE" || cut.containsMatchIn(title) -> if (part.containsMatchIn(title)) Level.DISTURBED else Level.BLOCKED; a.str("effect") in setOf("SIGNIFICANT_DELAYS", "REDUCED_SERVICE", "DETOUR", "MODIFIED_SERVICE", "STOP_MOVED") -> Level.DISTURBED; else -> Level.INFO }
        return Alert(title.hashCode().toString(), title, if (body == title) "" else body, level, Dated.periods(title, body, a.all("impactPeriod").map { listOf(Times.iso(it.str("start")) ?: 0L, Times.iso(it.str("end"))?.takeIf { t -> t > 0 } ?: Long.MAX_VALUE) }), whole = level != Level.LIFT && !part.containsMatchIn(title), stops = if (level == Level.LIFT) listOfNotNull(title.substringAfterLast(" — ", "").trim().ifEmpty { null }) else emptyList())
    }
    private val cut = Regex("(?i)trafic (?:totalement )?interrompu|traffic suspended"); private val part = Regex("(?i)arr[eê]t(?:\\(s\\)|s)?\\b|station(?:s)? (?:ferm|non)|stop\\(s\\)")
    /** « Métro 14 : … » : de quelle ligne parle vraiment cette annonce, lue à un arrêt où il en passe dix. */
    private val about = Regex("(?i)^\\W*(?:m[ée]tro|rer|tram(?:way)?|bus|noctilien|ligne|transilien|train)\\s+([A-Z]{0,2}\\d{0,4}[a-z]?(?:\\s?bis)?)\\b")

    private val kinds = mapOf(Mode.METRO to "SUBWAY", Mode.RER to "SUBURBAN,REGIONAL_RAIL,RAIL,REGIONAL_FAST_RAIL", Mode.TRAIN to "SUBURBAN,REGIONAL_RAIL,RAIL,REGIONAL_FAST_RAIL,LONG_DISTANCE", Mode.TGV to "HIGHSPEED_RAIL", Mode.TRAM to "TRAM", Mode.BUS to "BUS", Mode.NIGHT to "BUS", Mode.COACH to "COACH", Mode.CABLE to "AERIAL_LIFT", Mode.FUNI to "FUNICULAR", Mode.BOAT to "FERRY")
    /** Les annonces des réseaux sur les lignes qui passent ici, lues à dix heures du matin, quand tout roule. Vide pour une ligne : elle passe, et rien n'est annoncé. */
    suspend fun news(p: Pt, meters: Int, modes: Set<Mode> = emptySet()): Map<Line, List<Alert>> = aside {
        val ten = Times.day(System.currentTimeMillis()).atTime(10, 0).atZone(PARIS).toInstant().toEpochMilli(); val want = modes.mapNotNull { kinds[it] }.flatMap { it.split(',') }.distinct().joinToString(",")
        val out = LinkedHashMap<String, Pair<Line, LinkedHashMap<String, Alert>>>()
        for (e in parse(Http.get("$API/stoptimes?" + Http.q("center" to around(p), "radius" to meters, "exactRadius" to true, "n" to 60, "window" to 1_500, "mode" to want, "time" to Times.toIso(ten), "withAlerts" to true, "language" to Lang.code), timeout = 20_000)).all("stopTimes")) {
            val l = line(e); val box = out.getOrPut(l.id) { l to LinkedHashMap() }.second
            for (x in e["place"].all("alerts")) { val a = alert(x); val who = about.find(a.title)?.groupValues?.get(1)?.lowercase().orEmpty(); if (who.isEmpty() || who == l.name.lowercase() || "t$who" == l.name.lowercase()) box.putIfAbsent(a.title, a.copy(lines = listOf(l.id))) }
        }
        // Le réseau roule sur d'autres horaires que ceux qu'il publie : on le dit, sur chacune de ses lignes.
        for (e in Local.strange(p, meters)) { val l = line(e); out.getOrPut(l.id) { l to LinkedHashMap() }.second.let { it["jour"] = Alert(Alert.UNSURE + "jour", tr("Horaires du jour non publiés", "Today's timetable is not published"), tr("Ce réseau roule aujourd'hui sur d'autres horaires que ceux qu'il a publiés. Les passages en direct sont sûrs : ils viennent de la position de chaque bus. Les autres peuvent être faux.", "This network is running a different timetable from the one it published. Live times are safe: they come from the position of each bus. The others may be wrong."), Level.INFO, lines = listOf(l.id)) } }
        for (e in Local.lines(p, meters)) { val l = line(e); carried(l, System.currentTimeMillis())?.let { out.getOrPut(l.id) { l to LinkedHashMap() }.second["suite"] = it } }
        out.values.associate { (l, m) -> l to m.values.sortedWith(compareBy({ it.level.ordinal }, { !it.whole })) }
    }

    /** La fiche de cette ligne est finie et la suite n'est pas parue : ses heures sont celles d'avant, et cela se dit partout où elles se lisent. */
    fun carried(l: Line, at: Long): Alert? = Local.carried(l.id, at)?.let { (net, end) -> val day = Times.date(end); Alert(Alert.UNSURE + "reconduits", tr("Horaires à confirmer", "Times to be confirmed"), tr("$net n'a publié ses horaires que jusqu'au $day. En attendant la suite, l'application reprend ceux des mêmes jours, avant cette date. Ils changent rarement, mais vérifiez avant un trajet important.", "$net has only published its times until $day. Until the next ones come out, the app uses those of the same days before that date. They rarely change, but check before an important trip."), Level.INFO, lines = listOf(l.id)) }

    /** Le prochain jour de semaine, au moment où tout roule. */
    fun busy(hour: Int, clock: String? = null): Long { var d = Times.day(System.currentTimeMillis(), clock); while (d.dayOfWeek.value > 5) d = d.plusDays(1); return d.atTime(hour, 0).atZone(Times.zone(clock)).toInstant().toEpochMilli() }

    /** Les parcours d'une ligne : une course vers chaque destination, prise à un arrêt où elle passe. @param meters autour de ces points. */
    suspend fun ways(l: Line, at: List<Pt>, meters: Int = 220, clock: String? = null): List<Prim.Run> = aside { val seen = LinkedHashMap<String, Departure>()
        // Une ligne rare ne passe pas à dix heures : on regarde alors le matin, puis la fin de l'après-midi.
        for (hour in listOf(10, 7, 16)) { for (p in at) departures(Place("", "", p.lat, p.lon, Kind.STOP), meters, busy(hour, clock), setOf(l.mode)).filter { it.line.id == l.id && it.trip != null }.forEach { seen.putIfAbsent(Words.plain(it.toward), it) }; if (seen.isNotEmpty()) break }
        // Trois demandes à la fois : au-delà, ce service gratuit en laisse tomber, et une branche manquerait.
        val gate = kotlinx.coroutines.sync.Semaphore(3); coroutineScope { seen.values.take(12).map { d -> async { gate.acquire(); val x = try { attempt { run(d.trip!!, null) }.getOrNull() ?: run { kotlinx.coroutines.delay(500); attempt { run(d.trip!!, null) }.getOrNull() } } finally { gate.release() }; x?.let { r -> Prim.Run(r.id, r.line, d.toward, r.mission, r.number, r.long, r.calls, r.next, r.cancelled, r.path, r.live) } } }.awaitAll().filterNotNull() }.filter { it.calls.size > 1 }.sortedByDescending { it.calls.size } }

    // --- Trajets

    private fun leg(e: JsonElement, from: Place?, to: Place?): Leg {
        val l = if (e.str("routeId") != null || e.str("tripId") != null) line(e) else null
        fun named(c: Call, p: Place?) = if (c.name.uppercase() == "START" || c.name.uppercase() == "END") c.copy(name = p?.name ?: tr("Point choisi", "Chosen point")) else c
        val a = named(call(e["from"]), from); val b = named(call(e["to"]), to); val start = Times.iso(e.str("startTime")) ?: 0; val end = Times.iso(e.str("endTime")) ?: start
        val g = e["legGeometry"]; val path = Geo.decode(g.str("points").orEmpty(), g.int("precision") ?: 6); val (toward, mission) = if (l == null) "" to "" else way(e, a.name)
        var at = 0; val steps = ArrayList<Step>()
        for (s in e.all("steps")) { val m = s.num("distance")?.toInt() ?: 0; val t = turn(s.str("relativeDirection")); val n = s.str("streetName").orEmpty(); val last = steps.lastOrNull(); if (last != null && t == Turn.STRAIGHT && (n.isEmpty() || n == last.street)) steps[steps.lastIndex] = last.copy(meters = last.meters + m) else steps += Step(t, n, m, at); at += m }
        val now = System.currentTimeMillis()
        return Leg(l?.mode ?: mode(e.str("mode")), a, b, start, end, Times.iso(e.str("scheduledStartTime")) ?: start, Times.iso(e.str("scheduledEndTime")) ?: end, l, toward, mission, e.str("tripId"), e.yes("realTime"), l != null && e.yes("cancelled"),
            if (l == null) emptyList() else listOf(a) + e.all("intermediateStops").map(::call) + b, path.ifEmpty { listOf(a.pt, b.pt) }, book = (e.str("mode") == "ODM" || e.str("mode") == "FLEX").let { call -> if (call || e.str("reservation") == "COMPULSORY") Book2(call, e.str("agencyUrl")?.takeIf { it.startsWith("http") }.orEmpty()) else null }, meters = e.num("distance")?.toInt() ?: Track(path).length.toInt(), steps = steps, alerts = e.all("alerts").map(::alert).filter { it.during(start, end, now) }.distinctBy { it.title } + listOfNotNull(l?.let { carried(it, start) }))
    }

    fun journey(e: JsonElement, from: Place?, to: Place?): Journey? = e.all("legs").map { leg(it, from, to) }.let { l -> l.filterNot { !it.ride && it.end - it.start < 60_000 && it.meters < 40 && l.size > 1 } }.takeIf { it.isNotEmpty() }?.let { Journey(it, Source.OPEN, System.currentTimeMillis(), ref = e.str("id")) }

    private fun point(p: Place) = p.open?.takeUnless(Local::mine) ?: "${p.lat},${p.lon}"

    /** Une demande au calculateur. @param max secondes à pied au plus, à chaque bout ; @param direct pour un trajet tout à pied ; @param calm minutes de marge à chaque changement. */
    private suspend fun ask(from: Place, to: Place, w: Wishes, modes: String?, max: Int, direct: Int, at: Long?, count: Int = 6, calm: Int? = null) = parse(Http.get("$API/plan?" + Http.q("fromPlace" to point(from), "toPlace" to point(to), "time" to Times.toIso(at ?: System.currentTimeMillis()), "arriveBy" to w.arrive, "numItineraries" to count, "transitModes" to modes, "maxPreTransitTime" to max, "maxPostTransitTime" to max, "maxDirectTime" to direct, "maxTransfers" to if (w.fewChanges) 1 else null, "additionalTransferTime" to calm,
        "pedestrianSpeed" to w.pace.ms.takeIf { w.pace != Pace.NORMAL }, "pedestrianProfile" to if (w.wheelchair) "WHEELCHAIR" else null, "language" to Lang.code), ttl = 25_000, timeout = 25_000))
    /** Ce que donnent ces trajets, avec le direct des réseaux. */
    private suspend fun read(l: List<JsonElement>, from: Place, to: Place): List<Journey> = Direct.plans(l).mapIndexedNotNull { i, e -> journey(e, from, to)?.let { if (e === l[i]) it else it.settled() } }

    /** Les bus et les trams entre un point et une gare, et rien d'autre. Une seule question suffit pour tous les trains qui s'y prennent. */
    suspend fun shuttle(from: Place, to: Place, at: Long, arrive: Boolean, w: Wishes): List<Journey> { val road = listOf(Mode.BUS, Mode.TRAM, Mode.CABLE, Mode.FUNI, Mode.BOAT).filter { it !in w.avoid }.mapNotNull { kinds[it] }.ifEmpty { return emptyList() }; val walk = if (w.lessWalk) 480 else 900
        return coroutineScope { val x = async { attempt { Local.plan(from.pt, to.pt, at, arrive, walk * w.pace.ms, w.pace.ms, 1, emptySet()) }.getOrDefault(emptyList()) }; val y = async { attempt { ask(from, to, w.copy(arrive = arrive, fewChanges = true), road.joinToString(","), walk, 0, at, 16) }.getOrNull().all("itineraries") }; twins(read((y.await() + x.await()).filter { i -> i.all("legs").none(::copy) }, from, to)) }.filter { it.rides.isNotEmpty() } }

    suspend fun plan(from: Place, to: Place, w: Wishes): List<Journey> {
        val all = linkedMapOf("TRAM" to Mode.TRAM, "SUBWAY" to Mode.METRO, "FERRY" to Mode.BOAT, "BUS" to Mode.BUS, "COACH" to Mode.COACH, "HIGHSPEED_RAIL" to Mode.TGV, "LONG_DISTANCE" to Mode.TRAIN, "NIGHT_RAIL" to Mode.TRAIN, "REGIONAL_RAIL" to Mode.TRAIN, "SUBURBAN" to Mode.RER, "FUNICULAR" to Mode.FUNI, "AERIAL_LIFT" to Mode.CABLE)
        val modes = if (w.avoid.isEmpty()) null else all.filter { (_, m) -> m !in w.avoid }.keys.joinToString(",").ifEmpty { "SUBWAY" }; val walk = if (w.lessWalk) 480 else w.maxWalk.coerceIn(5, 45) * 60
        // Loin, on prend souvent un train qui n'attend pas : la même demande, avec de la marge à chaque changement, court à côté de la première.
        val wide = Geo.meters(from.pt, to.pt) > 60_000
        suspend fun ask(max: Int, direct: Int = 2_700, start: Place? = null, end: Place? = null, at: Long? = w.at, calm: Int? = null) = ask(start ?: from, end ?: to, w, modes, max, direct, at, if (Direct.near(from.pt)) 10 else 6, calm)
        // Les réseaux lus par le téléphone cherchent en même temps, et répondent même sans connexion.
        val skip = w.avoid.mapNotNull { kinds[it] }.flatMap { it.split(',') }.toSet(); val local = Local.near(from.pt) || Local.near(to.pt)
        var slow: kotlinx.coroutines.Deferred<List<JsonElement>>? = null
        val own = coroutineScope { val x = async { attempt { Local.plan(from.pt, to.pt, w.at ?: System.currentTimeMillis(), w.arrive, walk * w.pace.ms, w.pace.ms, if (w.fewChanges) 2 else 3, skip) }.getOrDefault(emptyList()) }; val y = async { attempt { ask(walk) } }
            // Jusqu'à trois quarts d'heure à pied : la gare est peut-être loin, mais un de ces bus y mène.
            val z = async { if (!local || walk >= 2_400) emptyList() else attempt { ask(2_700, 0) }.getOrNull().all("itineraries") }
            val s = async { if (!wide) emptyList() else attempt { ask(walk, 0, calm = Journey.AHEAD) }.getOrNull().all("itineraries").map(::eased) }; slow = s; Triple(x.await(), y.await(), z.await()) }
        var r = own.second.getOrElse { if (own.first.isEmpty()) throw it else JsonObject(emptyMap()) }; val feet = r.all("direct")
        // Quand marcher suffit, le service ne cherche pas plus loin que deux heures : on lui redemande sans la marche,
        // sinon le premier bus du matin ne sortirait jamais. Et à la campagne, l'arrêt est parfois loin.
        if (r.all("itineraries").isEmpty() && own.first.isEmpty()) r = attempt { ask(if (feet.isEmpty()) maxOf(walk, 2_400) else walk, 0) }.getOrDefault(r)
        val mixed = if (own.second.isFailure || !local) emptyList() else attempt { mixed(r.all("itineraries"), own.third, from.pt, to.pt, w, walk, skip) { m, d, a, b, t -> ask(m, d, a, b, t) } }.getOrDefault(emptyList())
        val every = r.all("itineraries") + slow?.await().orEmpty() + own.first + mixed; val found = every.filter { i -> i.all("legs").none(::copy) }.ifEmpty { every }; val rides = twins(read(found, from, to)); val best = rides.minOfOrNull { it.minutes } ?: Int.MAX_VALUE
        // Un bus de plus qui part plus tôt et arrive plus tard, sans marcher moins, n'apporte rien.
        val good = rides.filter { j -> j.ref?.startsWith(MIX) != true || rides.none { k -> k !== j && k.ref?.startsWith(MIX) != true && k.start >= j.start - 60_000 && k.end <= j.end + 60_000 && k.walk <= j.walk + 3 } }
        // Un train qui n'attend pas se prend en avance, même quand on y va à pied de chez soi.
        val ahead = good.map { j -> if (j.legs.size > 1 && !j.legs[0].ride && j.legs[1].sharp) j.settled() else j }.let { l -> if (w.arrive || w.at == null) l else l.filter { it.start >= w.at - 90_000 }.ifEmpty { l } }
        return ahead + feet.mapNotNull { journey(it, from, to) }.filter { rides.isEmpty() || it.minutes <= best + 20 }.take(1)
    }
    /** La marge demandée est comptée dans chaque marche entre deux véhicules : elle redevient une attente. */
    private fun eased(i: JsonElement): JsonElement { val l = i.all("legs")
        fun back(e: JsonElement, k: String) = Times.iso(e.str(k))?.let { k to kotlinx.serialization.json.JsonPrimitive(Times.toIso(it - Journey.AHEAD * 60_000L)) }
        return JsonObject((i as JsonObject) + ("legs" to JsonArray(l.mapIndexed { k, e -> if (k == 0 || k == l.lastIndex || e.str("mode") != "WALK") e else JsonObject((e as JsonObject) + listOfNotNull(back(e, "endTime"), back(e, "scheduledEndTime"))) }))) }

    // --- Un bus que seul le téléphone connaît, puis un train, un métro, un car

    private fun JsonElement?.spot() = Pt(num("lat") ?: 0.0, num("lon") ?: 0.0); private fun JsonElement?.at(k: String) = Times.iso(str(k)) ?: 0; private fun JsonElement.rides() = all("legs").filter { it.str("mode") != "WALK" }
    private const val MIX = "mixte:"
    /** Au-delà, en millisecondes, une marche vaut d'être remplacée. */ private const val FAR = 480_000L
    /** Une demande au calculateur : combien de secondes à pied au plus, jusqu'où en marchant seulement, d'où, vers où, quand. */
    private fun interface Ask { suspend fun ask(max: Int, direct: Int, start: Place?, end: Place?, at: Long?): JsonElement }
    /** Les prochains trains autour d'un point, tous ensemble. */
    private suspend fun trains(p: Pt, meters: Int, n: Int, at: Long?, modes: String = "REGIONAL_RAIL,REGIONAL_FAST_RAIL,$GREAT"): List<JsonElement> = attempt { parse(Http.get("$API/stoptimes?" + Http.q("center" to "%.3f,%.3f".format(java.util.Locale.ROOT, p.lat, p.lon), "radius" to meters, "n" to n, "mode" to modes, "time" to at?.let(Times::toIso), "language" to Lang.code), ttl = 900_000, timeout = 12_000)) }.getOrNull().all("stopTimes")
    private const val GREAT = "LONG_DISTANCE,HIGHSPEED_RAIL"
    /** Les gares d'une ville, la plus desservie d'abord : on compte les grands trains d'un matin de semaine, et les autres s'il n'en passe pas. */
    suspend fun gates(p: Pt, meters: Int, limit: Int = 4): List<Place> { val ten = busy(10)
        for (m in listOf(GREAT, "REGIONAL_RAIL,REGIONAL_FAST_RAIL")) { val l = trains(p, meters, 80, ten, m); if (l.isEmpty()) continue; val s = merge(l.mapNotNull { raw(it["place"]) }); val by = l.groupingBy { s.of[it["place"].stopId()] }.eachCount(); return s.places.sortedByDescending { by[it] ?: 0 }.take(limit) }; return emptyList() }
    /** Les gares autour d'un point, la plus desservie d'abord. */
    private suspend fun rail(p: Pt): List<Place> = trains(p, 20_000, 40, null).map { it["place"] }.groupBy { it.str("name") }.values.sortedByDescending { it.size }.map { l -> l[0].spot().let { Place(l[0].str("name").orEmpty(), "", it.lat, it.lon, Kind.ADDRESS) } }

    /** Les trajets de Transitous dont les longues marches laissent la place à ces bus-là. */
    private suspend fun mixed(l: List<JsonElement>, far: List<JsonElement>, from: Pt, to: Pt, w: Wishes, walk: Int, skip: Set<String>, q: Ask): List<JsonElement> = coroutineScope { val reach = walk * w.pace.ms; val now = w.at ?: System.currentTimeMillis()
        val all = (l + far).distinctBy { it.str("id") }.filter { it.rides().isNotEmpty() }; val lost = all.isEmpty(); val a = Local.near(from); val b = Local.near(to)
        // La gare est connue : on y va en bus, puis on redemande les trains à partir de là, on en attrape de plus tôt. Et quand rien ne passe à portée de marche, on vise la grande gare du coin.
        val gates = if (!a) emptyList() else if (lost) rail(from).take(1) else if (w.arrive) emptyList() else all.map { it.rides()[0]["from"] }.filter { Geo.meters(it.spot(), from) > 600 }.distinctBy { Words.plain(it.str("name").orEmpty()) }.take(2).map { x -> x.spot().let { Place(x.str("name").orEmpty(), "", it.lat, it.lon, Kind.ADDRESS) } }
        val doors = if (b && lost) rail(to).take(1) else emptyList(); val pairs = gates.map { it to null } + doors.map { null to it } + if (gates.isNotEmpty() && doors.isNotEmpty()) listOf(gates[0] to doors[0]) else emptyList()
        val more = pairs.map { (g, d) -> async { val t = if (g == null || w.arrive) w.at else Local.bridge(from, g.pt, now, null, reach, w.pace.ms, skip)?.at("endTime") ?: return@async emptyList(); attempt { q.ask(900, 0, g, d, t) }.getOrNull().all("itineraries").map { Triple(it, g != null, d != null) } } }.awaitAll().flatten()
        withContext(Dispatchers.Default) { (all.take(12).map { Triple(it, false, false) } + more).map { (e, g, d) -> async { weave(e, from, to, g, d, reach, w, skip) } }.awaitAll().filterNotNull() } }

    /** @param start ce trajet part d'une gare, et non de chez nous ; @param end il s'arrête à une gare : sans bus pour finir, il ne sert à rien. */
    private suspend fun weave(e: JsonElement, from: Pt, to: Pt, start: Boolean, end: Boolean, reach: Double, w: Wishes, skip: Set<String>): JsonElement? { val l = e.all("legs"); val first = l.indexOfFirst { it.str("mode") != "WALK" }; val last = l.indexOfLast { it.str("mode") != "WALK" }; if (first < 0) return null; val swaps = LinkedHashMap<Int, JsonElement>(); val v = w.pace.ms
        // Le bus vaut la peine quand il épargne plus de marche qu'il ne coûte d'attente.
        fun worth(x: JsonElement, long: Long, extra: Long): Boolean { val saved = long - x.all("legs").filter { it.str("mode") == "WALK" }.sumOf { it.at("endTime") - it.at("startTime") }; return saved >= 240_000 && (long > 1_500_000 || extra <= saved * if (w.lessWalk) 3.0 else 1.3) }
        fun foot(a: Pt, b: Pt) = (Geo.meters(a, b) * 1_250 / v).toLong()
        val gate = l[first]["from"].spot(); val go = l[first].at("startTime"); val lead = if (start) foot(from, gate) else go - minOf(go, l.first().at("startTime"))
        if (lead >= FAR) Local.bridge(from, gate, null, go, reach, v, skip)?.takeIf { worth(it, lead, go - it.at("startTime") - lead) }?.let { swaps[first - 1] = it }; if (start && lead >= FAR && swaps.isEmpty()) return null
        for (i in first + 1 until last) { val x = l[i]; val span = x.at("endTime") - x.at("startTime"); if (x.str("mode") == "WALK" && span >= FAR) Local.bridge(x["from"].spot(), x["to"].spot(), l[i - 1].at("endTime"), l[i + 1].at("startTime"), reach, v, skip)?.takeIf { worth(it, span, 0) }?.let { swaps[i] = it } }
        val door = l[last]["to"].spot(); val off = l[last].at("endTime"); val tail = if (end) foot(door, to) else maxOf(0, l.last().at("endTime") - off)
        if (tail >= FAR) { val x = Local.bridge(door, to, off, null, reach, v, skip)?.takeIf { worth(it, tail, it.at("endTime") - off - tail) }; if (x != null) swaps[last + 1] = x else if (end) return null }
        return if (swaps.isEmpty()) null else weld(e, swaps) }
    /** Soude ces bus à la place des marches. Le numéro du trajet garde de quoi le refaire aux heures de maintenant. */
    private fun weld(e: JsonElement, swaps: Map<Int, JsonElement>): JsonElement { val l = e.all("legs"); val out = ArrayList<JsonElement>()
        /** Les deux bouts d'un bus prennent le nom et la place de ce qu'ils rejoignent, et gardent leur heure. */
        fun join(x: JsonElement, before: JsonElement?, after: JsonElement?) { val n = x.all("legs"); fun put(o: JsonElement, side: String, by: JsonElement?, clock: String) = if (by == null) o else JsonObject((o as JsonObject) + (side to JsonObject((by as JsonObject) + listOfNotNull(o[side][clock]?.let { clock to it }))))
            n.forEachIndexed { i, y -> var z = y; if (i == 0) z = put(z, "from", before, "departure"); if (i == n.lastIndex) z = put(z, "to", after, "arrival"); out += z } }
        for (i in -1..l.size) { val x = swaps[i]; if (x == null) { l.getOrNull(i)?.let { out += it }; continue }; join(x, if (i <= 0) null else l[i - 1]["to"], if (i >= l.lastIndex) null else l[i + 1]["from"]) }
        val ref = MIX + "\n" + swaps.entries.joinToString("") { (i, x) -> "$i=${x.str("id")}\n" } + e.str("id").orEmpty()
        return JsonObject((e as JsonObject) + mapOf("legs" to JsonArray(out), "id" to kotlinx.serialization.json.JsonPrimitive(ref), "startTime" to (out.first()["startTime"] ?: e["startTime"]!!), "endTime" to (out.last()["endTime"] ?: e["endTime"]!!))) }

    /** Le même trajet, avec les heures de cet instant. */
    suspend fun renew(j: Journey): Journey? { val a = j.legs.first().from; val b = j.legs.last().to
        fun p(c: Call) = Place(c.name, c.town, c.lat, c.lon, Kind.ADDRESS)
        Local.again(j.ref, a.pt, b.pt, 1.15)?.let { return journey(it, p(a), p(b)) }
        val parts = j.ref?.takeIf { it.startsWith(MIX) }?.split('\n').orEmpty(); val id = parts.lastOrNull() ?: j.ref ?: return null
        val e = parse(Http.get("$API/refresh-itinerary?" + Http.q("itineraryId" to id, "language" to Lang.code), ttl = 15_000, timeout = 12_000)); val n = Direct.plans(listOf(e)).first(); if (parts.isEmpty()) return journey(n, p(a), p(b))?.let { if (n === e) it else it.settled() }
        val l = n.all("legs"); val swaps = parts.drop(1).dropLast(1).associate { x -> val i = x.substringBefore('=').toInt(); val from = if (i <= 0) a.pt else l[i - 1]["to"].spot(); val to = if (i >= l.lastIndex) b.pt else l[i + 1]["from"].spot(); i to (Local.again(x.substringAfter('='), from, to, 1.15) ?: return null) }
        return journey(weld(n, swaps), p(a), p(b))?.settled() }

    // --- Passages

    /** Le nom entier des quais d'Île-de-France, dont on ne garde ailleurs que le numéro. */
    private val quays = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun departure(e: JsonElement): Departure? { if (copy(e)) return null
        val c = e["place"]; val time = Times.iso(c.str("departure")) ?: return null; val off = e.yes("cancelled") || e.yes("tripCancelled") || c.yes("cancelled")
        if (e.str("pickupDropoffType") == "NOT_ALLOWED" && !off || c.str("pickupType") == "NOT_ALLOWED" && !off || e["tripTo"].stopId() == c.stopId() && c.stopId() != null) return null
        val (to, mission) = way(e, c.str("name")); c.str("stopId")?.takeIf { it.startsWith(IDF) }?.let { quays[it.substringAfterLast(':')] = it }; return Departure(line(e), to, time, Times.iso(c.str("scheduledDeparture")), e.yes("realTime"), off, c.str("track"), mission, quay = c.str("stopId")?.let { if (it.startsWith(IDF)) it.substringAfterLast(':') else it }, trip = e.str("tripId"), clock = Times.clock(c.str("tz")), way = e.str("directionId"))
    }

    private fun feed(l: Line) = l.id.substringBefore('_')
    private fun family(l: Line) = l.name.lowercase() + if (l.mode.road) "" else l.mode.name

    /**
     * La même ligne publiée deux fois, par son réseau et par la région qui les rassemble tous : chaque bus passerait
     * deux fois, une fois en direct et une fois non. Seule reste la source qui en sait le plus.
     */
    fun single(l: List<Departure>): List<Departure> { val drop = HashSet<Pair<String, String>>()
        for ((f, all) in l.filter { !it.line.mode.heavy }.groupBy { family(it.line) }) { val by = all.groupBy { feed(it.line) }; if (by.size < 2) continue
            val ranked = by.entries.sortedByDescending { (_, d) -> d.count { it.live } * 10 + d.size + if (named(d[0].line.id) != null) 6 else 0 }
            for (i in 1 until ranked.size) { val mine = ranked[i].value
                for (j in 0 until i) { val top = ranked[j]; if (top.key to f in drop) continue
                    val twin = mine.count { d -> val p = (d.plan ?: d.time) / 60_000; top.value.any { o -> kotlin.math.abs((o.plan ?: o.time) / 60_000 - p) <= 1 && (mine.size > 2 || o.line.network == d.line.network || Words.alike(o.toward, d.toward) > 0.45) } }
                    if (twin > 0 && twin >= mine.size * 0.6) { drop += ranked[i].key to f; break } } } }
        return if (drop.isEmpty()) l else l.filterNot { feed(it.line) to family(it.line) in drop } }

    /** Deux propositions faites des mêmes véhicules, publiés deux fois : la mieux renseignée suffit. */
    private fun twins(l: List<Journey>): List<Journey> = l.groupBy { j -> if (j.rides.isEmpty()) "${j.hashCode()}" else j.rides.joinToString("|") { "${family(it.line!!)}@${it.planStart / 60_000}>${it.planEnd / 60_000}" } }.values.map { g -> g.maxByOrNull { j -> j.rides.sumOf { (if (it.live) 10 else 0) + (if (named(it.line!!.id) != null) 1 else 0).toInt() } }!! }

    /** Le même train annoncé par deux pays n'en fait qu'un : celui dont on sait le plus, avec la voie que l'autre connaît. */
    fun once(l: List<Departure>): List<Departure> { val out = ArrayList<Departure>(l.size)
        for (d in l) { val i = if (!d.line.mode.heavy || d.mission.isEmpty()) -1 else out.indexOfFirst { o -> o.line.mode.heavy && o.mission == d.mission && kotlin.math.abs((o.plan ?: o.time) - (d.plan ?: d.time)) < 180_000 }
            if (i < 0) { out += d; continue }; val o = out[i]; fun worth(x: Departure) = (if (x.live) 4 else 0) + (if (x.platform != null) 2 else 0) + if (x.line.name.any(Char::isLetter)) 1 else 0
            val (a, b) = if (worth(d) > worth(o)) d to o else o to d; out[i] = a.copy(platform = a.platform ?: b.platform, cancelled = a.cancelled || b.cancelled && b.live) }
        return out }

    /** Ce qui part d'un arrêt. Avec son numéro, lui et ses quais ; sinon, ce qui passe autour. @param at un autre moment que maintenant. */
    suspend fun departures(p: Place, meters: Int = 250, at: Long? = null, modes: Set<Mode> = emptySet()): List<Departure> = coroutineScope {
        val back = if (at == null) back(p.pt) else null; if (back != null) launch { Direct.warm(p.pt) }
        val want = modes.mapNotNull { kinds[it] }.flatMap { it.split(',') }.toSet(); val many = if (back != null) 260 else 90
        val l = both({ Local.departures(p.pt, if (p.open != null) 110 else meters, at ?: back ?: System.currentTimeMillis(), many, stop = p.open, kinds = want) }) { parse(Http.get("$API/stoptimes?" + Http.q("mode" to want.joinToString(","), "stopId" to p.open?.takeUnless(Local::mine), "center" to "${p.lat},${p.lon}", "radius" to if (p.open != null) 110 else meters, "n" to many, "time" to (at ?: back)?.let(Times::toIso), "withAlerts" to false, "language" to Lang.code), ttl = 20_000, timeout = 20_000)).all("stopTimes") }
        now(l, back).distinctBy { listOf(it.line.name, it.toward, it.time / 60_000, it.mission) }.let(::single).let(::once) }

    /** Là où le temps réel se lit chez le réseau, un bus en retard est encore à venir après son heure : on regarde un peu avant. */
    private fun back(p: Pt): Long? = if (Direct.near(p)) (System.currentTimeMillis() - 900_000) / 60_000 * 60_000 else null
    private suspend fun now(l: List<JsonElement>, back: Long?): List<Departure> { val t = System.currentTimeMillis() - 45_000; return Direct.stops(l).mapNotNull(::departure).filter { back == null || it.time > t } }

    /** Un arrêt, sa distance, et ce qui en part. */
    class Near(val place: Place, val meters: Int, val departures: List<Departure>)

    /**
     * La fiche horaire d'un quai : tout ce qui en part dans la journée, de trois heures du matin à la fin de la nuit
     * suivante, à l'heure prévue. Ce quai seul : quelques kilo-octets, même pour le métro 1.
     * @param rail un train : toute la gare. Dès qu'il est suivi, il passe du numéro de la gare à celui de sa vraie voie, et sa fiche aurait un trou de quatre heures.
     */
    suspend fun sheet(quay: String, at: Pt, day: java.time.LocalDate, clock: String?, rail: Boolean = false): List<Departure> { val from = day.atTime(3, 0).atZone(Times.zone(clock)).toInstant().toEpochMilli()
        if (Local.mine(quay)) return Local.departures(at, 1, from, 5_000, 90_000, stop = quay, exact = true).mapNotNull(::departure)
        val id = if (quay.all(Char::isDigit)) quays[quay] ?: (IDF + "IDFM:" + quay) else quay
        return parse(Http.get("$API/stoptimes?" + Http.q("stopId" to id.takeUnless { rail }, "center" to "%.5f,%.5f".format(java.util.Locale.ROOT, at.lat, at.lon), "radius" to if (rail) 350 else 1, "exactRadius" to true, "mode" to TRAINS.takeIf { rail }, "n" to 1, "window" to 90_000, "time" to Times.toIso(from), "withAlerts" to false, "language" to Lang.code), ttl = 1_800_000, timeout = 25_000)).all("stopTimes").mapNotNull(::departure).filter { (it.plan ?: it.time) in from..from + 90_000_000L }.distinctBy { listOf(it.line.id, it.toward, it.plan ?: it.time, it.mission) } }

    private const val TRAINS = "SUBURBAN,REGIONAL_RAIL,REGIONAL_FAST_RAIL,HIGHSPEED_RAIL,LONG_DISTANCE,NIGHT_RAIL"

    /** Tout ce qui part d'ici en une heure, d'un grand pôle comme d'un village. */
    suspend fun hour(p: Place, meters: Int, at: Long): List<Departure> = both({ Local.departures(p.pt, if (p.open != null) 110 else meters, at, 1_500, 5_400, stop = p.open) }) { parse(Http.get("$API/stoptimes?" + Http.q("stopId" to p.open?.takeUnless(Local::mine), "center" to "${p.lat},${p.lon}", "radius" to if (p.open != null) 110 else meters, "n" to 1, "window" to 5_400, "time" to Times.toIso(at), "withAlerts" to false, "language" to Lang.code), ttl = 600_000, timeout = 20_000)).all("stopTimes") }.mapNotNull(::departure)

    /** Toutes les lignes qui desservent un endroit, de tous les réseaux, qu'il en passe une maintenant ou non. */
    suspend fun lines(p: Pt, meters: Int): List<Line> = aside { both({ Local.lines(p, meters) }) { parse(Http.get("$API/stop?" + Http.q("center" to around(p), "radius" to meters, "exactRadius" to true, "language" to Lang.code), ttl = 21_600_000, timeout = 15_000)).all("routes") }.filterNot(::copy).map { e -> line(e).let { l -> if (l.route.isEmpty()) l.copy(route = Words.title(e.str("routeLongName").orEmpty()).takeIf { it != l.name }.orEmpty()) else l } }
        .distinctBy { val n = Words.plain(it.name); if (it.mode.heavy) listOf(n, it.mode) else listOf(n, it.network, it.mode) } }

    /** Tout ce qui passe autour d'un point, arrêt par arrêt, en une seule demande. La nuit, ce sont les premiers du matin. */
    suspend fun around(p: Pt, meters: Int, limit: Int = 12): List<Near> = coroutineScope { val back = back(p); if (back != null) launch { Direct.warm(p) }
        val many = if (back != null) 240 else 160; val span = if (back != null) 3_300 else 2_400
        val all = both({ Local.departures(p, meters, back ?: System.currentTimeMillis(), many, span) }) { parse(Http.get("$API/stoptimes?" + Http.q("center" to around(p), "radius" to meters, "exactRadius" to true, "n" to many, "window" to span, "time" to back?.let(Times::toIso), "withAlerts" to false, "language" to Lang.code), ttl = 25_000, timeout = 20_000)).all("stopTimes") }
        val live = if (back == null) all else Direct.stops(all); val t = System.currentTimeMillis() - 45_000; val stops = merge(all.mapNotNull { raw(it["place"]) }); val by = live.groupBy { stops.of[it["place"].stopId()] }
        stops.places.map { s -> Near(s, Geo.meters(p, s.pt).toInt(), once(single(by[s].orEmpty().mapNotNull(::departure).filter { back == null || it.time > t }.distinctBy { listOf(it.line.name, it.toward, it.time / 60_000, it.mission) }))) }.filter { it.departures.isNotEmpty() }.sortedBy { it.meters }.take(limit)
    }

    private val clocks = listOf("arrival", "departure", "scheduledArrival", "scheduledDeparture")
    /** La même course, à l'heure où elle passe vraiment ici. */
    private fun moved(e: JsonElement, near: Pt, plan: Long): JsonElement { val calls = listOfNotNull(e["from"]) + e.all("intermediateStops") + listOfNotNull(e["to"])
        val gap = calls.filter { Geo.meters(Pt(it.num("lat") ?: 0.0, it.num("lon") ?: 0.0), near) < 260 }.mapNotNull { c -> Times.iso(c.str("scheduledDeparture") ?: c.str("scheduledArrival"))?.let { plan - it } }.minByOrNull { kotlin.math.abs(it) } ?: return e; if (kotlin.math.abs(gap) < 180_000) return e
        fun late(s: String?) = Times.iso(s)?.let { kotlinx.serialization.json.JsonPrimitive(Times.toIso(it + gap)) }
        fun call(c: JsonElement) = JsonObject((c as JsonObject) + clocks.mapNotNull { k -> late(c.str(k.removePrefix("scheduled").replaceFirstChar(Char::lowercaseChar).let { n -> "scheduled" + n.replaceFirstChar(Char::uppercaseChar) }))?.let { k to it } })
        return JsonObject((e as JsonObject) + mapOf("from" to call(e["from"] ?: return e), "to" to call(e["to"] ?: return e), "intermediateStops" to JsonArray(e.all("intermediateStops").map(::call)), "realTime" to kotlinx.serialization.json.JsonPrimitive(false)) + listOf("startTime", "endTime").mapNotNull { k -> late(e.str("scheduled" + k.replaceFirstChar(Char::uppercaseChar)) ?: e.str(k))?.let { k to it } }) }

    /** La course entière d'un véhicule : ses arrêts, leurs heures, son tracé. @param plan l'heure prévue du passage que l'on suit. Une ligne publiée « toutes les dix minutes » ne donne que sa première course : elle est alors décalée. */
    suspend fun run(id: String, near: Pt?, plan: Long? = null): Prim.Run? = aside {
        if (!isTrip(id)) return@aside null
        val said = if (Local.mine(id)) listOfNotNull(Local.trip(id)) else parse(Http.get("$API/trip?" + Http.q("tripId" to id, "joinInterlinedLegs" to false, "language" to Lang.code), ttl = 25_000, timeout = 15_000)).all("legs").filter { it.str("mode") != "WALK" }
            // Le même bus enchaîne parfois plusieurs courses, toute la journée : la bonne porte ce numéro.
            .let { l -> l.filter { it.str("tripId") == id }.ifEmpty { l } }
        val legs = Direct.legs(if (near == null || plan == null) said else said.map { moved(it, near, plan) }, here = near).map { leg(it, null, null) }
        val l = legs.firstOrNull { x -> near != null && x.calls.any { Geo.meters(it.pt, near) < 260 } } ?: legs.firstOrNull() ?: return@aside null; val now = System.currentTimeMillis()
        Prim.Run(id, l.line ?: return@aside null, l.toward.ifEmpty { l.to.name }, l.mission, l.mission, null, l.calls, l.calls.indexOfFirst { !it.skipped && maxOf(it.dep ?: 0, it.arr ?: 0) > now - 15_000 }, l.cancelled, l.path, l.live)
    }

    // --- Arrêts

    private class Raw(val id: String, val name: String, val town: String, val pt: Pt, val modes: Set<Mode>, val weight: Double)
    private fun raw(e: JsonElement?): Raw? { val id = e.stopId() ?: return null; val (n, t) = Words.stop(e.str("name").orEmpty()); if (n.isEmpty()) return null; return Raw(id, n, t, Pt(e.num("lat") ?: return null, e.num("lon") ?: return null), e.all("modes").mapNotNull { it.text() }.mapTo(LinkedHashSet()) { mode(it) }, e.num("importance") ?: 0.0) }

    private class Merged(val places: List<Place>, val of: Map<String, Place>)
    /** Les quais d'un même arrêt, et le même arrêt décrit par deux réseaux, n'en font qu'un. */
    private fun merge(l: List<Raw>): Merged {
        class Pile(val top: Raw) { val ids = LinkedHashSet<String>(); val modes = LinkedHashSet<Mode>(); var lat = 0.0; var lon = 0.0; var n = 0; fun add(r: Raw) { ids += r.id; modes += r.modes; lat += r.pt.lat; lon += r.pt.lon; n++ }; val pt get() = Pt(lat / n, lon / n) }
        val piles = ArrayList<Pile>(); val by = HashMap<String, Pile>(); val grid = HashMap<Long, MutableList<Pile>>()
        fun cell(p: Pt, dx: Int = 0, dy: Int = 0) = (Math.floor(p.lat / 0.002).toLong() + dy) * 1_000_003 + Math.floor(p.lon / 0.003).toLong() + dx
        for (r in l.sortedByDescending { it.weight }) {
            val near = by[r.id] ?: (-1..1).flatMap { x -> (-1..1).flatMap { y -> grid[cell(r.pt, x, y)].orEmpty() } }.filter { val d = Geo.meters(it.pt, r.pt); d < 45 || d < 170 && Words.alike(it.top.name, r.name) > 0.6 }.minByOrNull { Geo.meters(it.pt, r.pt) }
            val pile = near ?: Pile(r).also { piles += it; grid.getOrPut(cell(r.pt)) { ArrayList() } += it }; pile.add(r); by[r.id] = pile
        }
        val made = piles.associateWith { x -> Place(x.top.name, x.top.town, x.pt.lat, x.pt.lon, Kind.STOP, OWN + x.top.id, modes = x.modes.sortedBy { it.ordinal }, via = "Transitous") }
        return Merged(made.values.toList(), by.mapValues { made[it.value]!! })
    }

    /** Les arrêts d'un morceau de carte. */
    suspend fun stops(a: Pt, b: Pt): List<Place> = aside { merge(both({ Local.stops(a, b) }) { (parse(Http.get("$API/map/stops?" + Http.q(*corners(a, b), "language" to Lang.code), ttl = 600_000, timeout = 15_000)) as? JsonArray).orEmpty() }.mapNotNull(::raw)).places }
    /** Un point, à dix mètres près : assez pour chercher autour, et la même demande resservie quand on bouge à peine. */
    private fun around(p: Pt) = "%.4f,%.4f".format(java.util.Locale.ROOT, p.lat, p.lon)
    private fun corners(a: Pt, b: Pt) = Area(a, b).let { arrayOf<Pair<String, Any?>>("min" to around(it.low), "max" to around(it.high)) }


    /** L'adresse d'un point, dans n'importe quel pays. */
    suspend fun at(p: Pt): Place? = (parse(Http.get("$HOST/v1/reverse-geocode?" + Http.q("place" to "%.5f,%.5f".format(java.util.Locale.ROOT, p.lat, p.lon), "type" to "ADDRESS", "language" to Lang.code), ttl = 3_600_000, timeout = 8_000)) as? JsonArray).orEmpty().firstNotNullOfOrNull(::place)

    /** Des lieux et des arrêts, du monde entier. Les arrêts d'Île-de-France viennent du téléphone, plus vite et mieux. */
    suspend fun search(text: String, near: Pt?, close: Boolean = false): List<Place> = both({ Local.named(text, near) }) { geocode(text, near, close) }.mapNotNull(::place)
    /** @param close d'abord ce qui est tout près de ce point : un magasin, pas une ville. */
    private suspend fun geocode(text: String, near: Pt?, close: Boolean, type: String? = null) = (parse(Http.get("$HOST/v1/geocode?" + Http.q("text" to text, "type" to type, "language" to Lang.code, "place" to near?.let { "%.4f,%.4f".format(java.util.Locale.ROOT, it.lat, it.lon) }, "placeBias" to near?.let { if (close) 5 else 2 }), ttl = 600_000, timeout = 9_000)) as? JsonArray).orEmpty()
    /** L'aéroport d'une ville. */
    suspend fun airport(p: Pt): Place? = geocode(tr("aéroport", "airport"), p, true, "PLACE").filter { it.str("category")?.startsWith("aerodrome") == true }.mapNotNull(::place).filter { Geo.meters(it.pt, p) < 45_000 }.minByOrNull { Geo.meters(it.pt, p) }

    private val towns = Regex("^(place_|city|town|village)")
    private fun place(e: JsonElement): Place? {
        val type = e.str("type"); val lat = e.num("lat") ?: return null; val lon = e.num("lon") ?: return null; val modes = e.all("modes").mapNotNull { it.text() }.map { mode(it) }.distinct()
        val code = e.str("country")?.uppercase() ?: "FR"; val land = code.takeIf { it != "FR" }; val areas = e.all("areas"); val zip = e.str("zip")?.takeIf { it.length in 4..8 && land != null || it.length == 5 }.orEmpty()
        // Bruxelles s'écrit en deux langues sur la carte : une seule suffit dans une liste.
        val town = (areas.firstOrNull { it.yes("default") } ?: areas.lastOrNull { (it.num("adminLevel") ?: 99.0) <= 8.0 }).str("name").orEmpty().substringBefore(" - ").substringBefore(" / ")
        fun full(s: String) = listOf(s, land?.let(Lands::name).orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")
        val clock = Times.clock(e.str("tz"))
        if (type == "STOP") { val id = e.str("id")?.takeIf { modes.isNotEmpty() } ?: return null; val (n, t) = Words.stop(e.str("name") ?: return null); val idf = id.startsWith(IDF)
            return Place(n, full(town.ifEmpty { t }), lat, lon, Kind.STOP, if (idf) "IDFM:" + id.substringAfterLast(':') else OWN + id, modes = modes.sortedBy { it.ordinal }, via = "Transitous", clock = clock, land = land) }
        val name = if (type == "ADDRESS" && e.str("houseNumber") != null) "${e.str("houseNumber")} ${e.str("street") ?: e.str("name")}" else e.str("name") ?: return null
        // Le parking d'un magasin porte son nom ; ce n'est pas lui que l'on cherche.
        val sort = e.str("category").orEmpty(); if (sort.startsWith("parking")) return null; val city = towns.containsMatchIn(sort)
        return Place(name, if (city) full(if (land == null) areas.lastOrNull { (it.num("adminLevel") ?: 0.0) in 5.0..6.0 }.str("name").orEmpty() else "") else full("$zip $town".trim()), lat, lon, if (type == "ADDRESS") Kind.ADDRESS else if (city) Kind.TOWN else Kind.POI, via = "OpenStreetMap", clock = clock, land = land)
    }

    // --- Vélos en libre-service, dans toutes les villes qui publient les leurs

    suspend fun bikes(a: Pt, b: Pt): List<Places.Dock> = aside {
        val r = parse(Http.get("$HOST/v1/rentals?" + Http.q(*corners(a, b)), ttl = 60_000, timeout = 12_000)); val brand = r.all("providers").associate { it.str("id") to it.str("name").orEmpty() }
        r.all("stations").filter { s -> s.all("formFactors").any { it.text() == "BICYCLE" || it.text() == "CARGO_BICYCLE" } && s["isRenting"].text() != "false" }.mapNotNull { s -> Places.Dock(s.str("id") ?: return@mapNotNull null, listOf(brand[s.str("providerId")].orEmpty(), Words.title(s.str("name").orEmpty())).filter { it.isNotEmpty() }.joinToString(" · "), s.num("lat") ?: return@mapNotNull null, s.num("lon") ?: return@mapNotNull null, s.int("numVehiclesAvailable") ?: 0, 0, (s["vehicleDocksAvailable"] as? JsonObject)?.values?.sumOf { it.text()?.toIntOrNull() ?: 0 } ?: 0) }
    }

    // --- Véhicules

    /** Un véhicule entre deux arrêts. Sa place se recalcule à chaque instant, sans rien redemander. */
    class Hop(val id: String, val line: Line, private val track: Track, val start: Long, val end: Long, val from: Call, val to: Call, private val late: Int, private val live: Boolean = true, /** « TGV INOUI 8649 », tel qu'il est affiché en gare. */ val number: String = "") {
        /** Le même véhicule sur un tracé plus juste : les vraies voies, quand on les connaît. */
        fun along(p: List<Pt>?) = if (p == null || p.size < 2) this else Hop(id, line, Track(p), start, end, from, to, late, live, number)
        fun at(now: Long): Vehicle? { if (now !in start..end) return null; val m = track.length * if (line.mode.rail) glide((now - start).toDouble() / (end - start).coerceAtLeast(1)) else (now - start).toDouble() / (end - start).coerceAtLeast(1); return Vehicle(id, line, track.at(m), track.heading(m), "", number, to.name, end, late, listOf(from, to), live) }
        /** À quai : à son départ, ou au bout. */
        fun wait(end: Boolean): Vehicle { val m = if (end) track.length else 0.0; return Vehicle(id, line, track.at(m), track.heading(m), "", number, if (end) to.name else from.name, if (end) null else start, late, listOf(from, to), live, true) }
    }

    private val code = Regex("C\\d{5}")
    private val byName by lazy { Book.lines.filterNot(Book::regional).groupBy { it.name.lowercase() } }
    /** Une course d'Île-de-France porte le numéro de sa ligne, ou au moins son nom : on retrouve la vraie. Deux villes ont le même numéro de bus : la couleur tranche, sinon on ne devine pas. */
    internal fun own(trip: String?, l: Line): Line { if (trip == null || IDF !in trip) return l; code.find(trip)?.let { Book[it.value] }?.let { return it }; val same = byName[l.name.lowercase()].orEmpty().filter { if (l.mode.heavy) it.mode.heavy else if (l.mode.road) it.mode.road else it.mode == l.mode }
        return if (l.mode.rail) same.firstOrNull() ?: l else same.singleOrNull() ?: same.singleOrNull { it.color == l.color } ?: l }

    /** Tout ce qui roule dans ce cadre, sur quelques minutes. @param fine décimales des tracés : 5 pour une rue, 3 pour une région, bien plus léger. */
    suspend fun hops(a: Pt, b: Pt, zoom: Double, now: Long, fine: Int = 5): List<Hop> {
        val z = Area(a, b); val r = both({ Local.hops(a, b, now, fine) }) { (parse(Http.get("$API/map/trips?" + Http.q("precision" to fine, "zoom" to "%.1f".format(java.util.Locale.ROOT, zoom), "min" to z.low.let { "${it.lat},${it.lon}" }, "max" to z.high.let { "${it.lat},${it.lon}" }, "startTime" to Times.toIso(now - 15_000), "endTime" to Times.toIso(now + 100_000)), timeout = 20_000)) as? JsonArray).orEmpty() }
        return r.mapNotNull { e ->
            val start = Times.iso(e.str("departure")) ?: return@mapNotNull null; val end = Times.iso(e.str("arrival")) ?: return@mapNotNull null
            val trip = e.all("trips").firstOrNull { !copy(it) } ?: return@mapNotNull null; val t = Track(Geo.decode(e.str("polyline").orEmpty(), fine)); if (t.pts.size < 2) return@mapNotNull null
            val l = line(JsonObject((trip as? JsonObject).orEmpty() + mapOf("mode" to (e["mode"] ?: return@mapNotNull null)) + listOfNotNull(e["routeColor"]?.let { "routeColor" to it }))).let { own(trip.str("tripId"), it) }
            Hop(trip.str("tripId") ?: "$start", l, t, start, end, call(e["from"]).copy(dep = start, arr = null), call(e["to"]).copy(arr = end, dep = null), Math.round((start - (Times.iso(e.str("scheduledDeparture")) ?: start)) / 60_000.0).toInt(), e["realTime"].text() == "true", trip.str("displayName").orEmpty().takeIf { l.mode.heavy && it != l.name }.orEmpty())
        }.let(::alone)
    }
    /** Le même véhicule décrit par son réseau et par sa région : un seul sur la carte. */
    internal fun alone(l: List<Hop>): List<Hop> = l.groupBy { "${family(it.line)}|${it.end / 60_000}" }.values.flatMap { g -> if (g.size < 2) g else { val kept = ArrayList<Hop>()
        for (h in g.sortedByDescending { (if (it.number.isNotEmpty()) 2 else 0) + if (named(it.line.id) != null) 1 else 0 }) if (kept.none { feed(it.line) != feed(h.line) && Geo.meters(it.to.pt, h.to.pt) < (if (h.line.mode.heavy) 400 else 120) && Geo.meters(it.from.pt, h.from.pt) < (if (h.line.mode.heavy) 400 else 160) }) kept += h; kept } }
}
