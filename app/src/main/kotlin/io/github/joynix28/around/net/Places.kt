// SPDX-License-Identifier: MIT
package io.github.joynix28.around.net

import io.github.joynix28.around.core.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.util.Locale

/** Adresses, commerces et chemins à pied, par les services publics de l'État. Sans clé. */
object Places {
    private const val GEO = "https://data.geopf.fr"
    private const val REGISTER = "https://recherche-entreprises.api.gouv.fr"; private const val FIRMS = "$REGISTER/search"

    suspend fun addresses(text: String, near: Pt?): List<Place> = if (near != null && !Lands.french(near)) emptyList() else read(parse(Http.get("$GEO/geocodage/search?" + Http.q("q" to text.take(120), "limit" to 6, "index" to "address", "autocomplete" to 1, "lat" to near?.lat, "lon" to near?.lon), ttl = 600_000, timeout = 8_000)))

    fun read(r: JsonElement): List<Place> = r.all("features").mapNotNull { f ->
        val p = f["properties"]; val c = f["geometry"]["coordinates"]; val lon = c.at(0).text()?.toDoubleOrNull() ?: return@mapNotNull null; val lat = c.at(1).text()?.toDoubleOrNull() ?: return@mapNotNull null
        val town = p.str("city").orEmpty(); val name = p.str("name") ?: p.str("label") ?: return@mapNotNull null
        // « 65, Hautes-Pyrénées, Occitanie » : une commune entière se situe par son département.
        if (p.str("type") == "municipality") return@mapNotNull Place(name, p.str("context").orEmpty().split(", ").getOrNull(1).orEmpty(), lat, lon, Kind.TOWN, via = "IGN")
        Place(name, "${p.str("postcode").orEmpty()} $town".trim(), lat, lon, Kind.ADDRESS, via = "IGN")
    }

    /** L'adresse d'un point : là où l'on est, ou un doigt posé sur la carte. */
    suspend fun at(p: Pt): Place? = if (!Lands.french(p)) Open.at(p) else read(parse(Http.get("$GEO/geocodage/reverse?" + Http.q("lat" to "%.5f".format(java.util.Locale.ROOT, p.lat), "lon" to "%.5f".format(java.util.Locale.ROOT, p.lon), "limit" to 1, "index" to "address"), ttl = 3_600_000, timeout = 8_000))).firstOrNull()

    /**
     * Les établissements, d'après le registre national.
     * @param code le numéro d'une commune, ou d'un département : on n'y garde que ce qui reçoit du public, plutôt que des sièges et des holdings.
     */
    suspend fun firms(text: String, near: Pt? = null, code: String? = null): List<Place> { if (near != null && !Lands.french(near)) return emptyList()
        suspend fun ask(q: String) = parse(Http.get("$FIRMS?" + Http.q("q" to q.take(80), "code_commune" to code?.takeIf { it.length == 5 }, "departement" to code?.takeIf { it.length < 5 }, "per_page" to if (code == null) 6 else 12, "page" to 1, "minimal" to true, "include" to "matching_etablissements", "etat_administratif" to "A"), ttl = 600_000, timeout = 8_000)).all("results").flatMap { f -> f.all("matching_etablissements").filter { it.str("etat_administratif") != "F" }.take(if (code == null) 3 else 6).map { f to it } }
        // « eleclerc » : le registre ne connaît que « E LECLERC ».
        val all = ask(text).ifEmpty { if (code != null && glued.matches(text.trim())) ask(text.trim().let { it.take(1) + " " + it.drop(1) }) else emptyList() }
        return all.mapNotNull { (f, e) -> val sign = e.all("liste_enseignes").firstOrNull().text() ?: e.str("nom_commercial"); val naf = e.str("activite_principale").orEmpty(); val name = f.str("nom_raison_sociale") ?: f.str("nom_complet") ?: ""
            // Beaucoup d'enseignes sont inscrites comme de l'immobilier : ce sont pourtant des magasins, ouverts sous ce nom-là.
            val own = if (sign != null || !naf.startsWith("68.20")) null else brand(name, text); if (code != null && sign == null && own == null && !open(naf)) null else firm(e, (sign ?: own ?: name).let { if (Words.plain(it).replace(" ", "") == Words.plain(text).replace(" ", "") && text.any(Char::isUpperCase)) text else it }) } }
    /** « MCDONALD'S SYSTEM OF FRANCE », quand on cherche McDonald's : le début du nom suffit. */
    private fun brand(name: String, text: String): String? { val q = Words.list(text); val w = name.split(' '); return (1..minOf(4, w.size)).map { w.take(it).joinToString(" ") }.firstOrNull { x -> Words.list(x).let { l -> l.isNotEmpty() && Words.found(q, l).all { it > 0.9f } && Words.found(l, q).all { it > 0.9f } } } }
    private val glued = Regex("\\p{L}{5,}")
    /** Commerces, garages, hôtels, restaurants, boulangeries, banques, postes, cinémas, soins, écoles, sport, coiffeurs, services publics. */
    private val public = Regex("^(10\\.71|45|47|53|55|56|59\\.14|64\\.19|75|77|79|8[4-8]|9[0-36]|95)"); private fun open(naf: String) = public.containsMatchIn(naf)
    private val elided = Regex("\\b([DL]) (?=[AEIOUYHÉÈ])")
    private val legal = Regex("^(?:SNC|SARL|SELARL|SELAS|SELEURL|SASU?|EURL|SCM|SCP|SA) +(?=\\p{L}{3})")
    /** « SNC PHARMACIE DE L ASSEMBLEE » → « Pharmacie de l'Assemblee » : sans sa forme de société, avec son apostrophe. */
    private fun neat(raw: String) = Words.title(if (raw.any { it.isLowerCase() }) raw else elided.replace(legal.replace(raw, ""), "$1'"))
    private suspend fun firm(e: JsonElement, raw: String): Place? { if (raw.isEmpty()) return null; val town = Words.title(e.str("libelle_commune").orEmpty()); val zip = e.str("code_postal").orEmpty()
        // « AU PAIN D ANTAN » : le registre écrit tout en capitales, sans apostrophe.
        val name = neat(raw); val road = e.str("adresse").orEmpty().substringBefore(zip.ifEmpty { "\u0000" }).trim(); val at = Pt(e.num("latitude") ?: 0.0, e.num("longitude") ?: 0.0)
        // Il manque parfois l'endroit : son adresse le donne.
        val p = if (at.valid) at else if (road.isEmpty() || zip.isEmpty()) return null else attempt { addresses("$road $zip $town", null) }.getOrNull()?.firstOrNull { it.detail.startsWith(zip) }?.pt ?: return null
        return Place(name, listOf(street(road), "$zip $town".trim()).filter { it.isNotBlank() }.joinToString(", "), p.lat, p.lon, Kind.POI, via = "Annuaire des entreprises") }

    /**
     * Les lieux d'un même genre autour d'un point, du plus proche au plus lointain, d'après le registre national. Il
     * les rend en vrac : on resserre le cercle en pleine ville, on l'élargit à la campagne, pour n'en manquer aucun de près.
     */
    suspend fun around(t: Trade, p: Pt): List<Place> { if (!Lands.french(p)) return emptyList(); if (t == Trade.HOSPITAL) return hospitals(p); var km = 0.7; var tight = false; var best = emptyList<Place>()
        suspend fun ask(page: Int) = parse(Http.get("$REGISTER/near_point?" + Http.q("lat" to p.lat, "long" to p.lon, "radius" to km, "activite_principale" to t.codes, "per_page" to 25, "page" to page, "minimal" to true, "include" to "matching_etablissements"), ttl = 600_000, timeout = 8_000))
        for (i in 0..5) { val r = ask(1); val n = r.num("total_results")?.toInt() ?: 0
            if (n > 100 && km > 0.1) { km /= 2; tight = true; continue }
            val rest = if (n > 25) coroutineScope { (2..((n + 24) / 25).coerceAtMost(4)).map { async { attempt { ask(it) }.getOrNull() } }.awaitAll().filterNotNull() } else emptyList()
            best = shops(t, listOf(r) + rest, p); if (best.size >= 4 || tight || km > 20) break; km *= 4 }
        return best.take(20) }
    /** Une seule fois chaque adresse, même quand trois sociétés s'y sont succédé, sous son enseigne plutôt que sous le nom de son gérant. */
    internal fun shops(t: Trade, pages: List<JsonElement>, p: Pt): List<Place> { val codes = t.codes.split(',').mapTo(HashSet()) { it.take(5) }
        val all = pages.flatMap { it.all("results") }.flatMap { f -> f.all("matching_etablissements").filter { it.str("etat_administratif") != "F" }.mapNotNull { e -> val at = Pt(e.num("latitude") ?: return@mapNotNull null, e.num("longitude") ?: return@mapNotNull null); if (!at.valid) return@mapNotNull null
            val sign = e.all("liste_enseignes").firstOrNull().text() ?: e.str("nom_commercial"); if (sign == null && e.str("activite_principale").orEmpty().take(5) !in codes) return@mapNotNull null
            val firm = f.str("nom_raison_sociale"); val known = sign ?: f.str("nom_complet")?.substringAfterLast('(', "")?.removeSuffix(")")?.takeIf { firm != null && t.told(it) } ?: firm?.takeIf { f.str("nature_juridique") != "1000" && (!t.strict || t.told(it)) }
            val zip = e.str("code_postal").orEmpty(); val town = Words.title(e.str("libelle_commune").orEmpty()); val road = e.str("adresse").orEmpty().substringBefore(zip.ifEmpty { "\u0000" }).trim()
            Triple(if (sign != null) 2 else if (known != null) 1 else 0, Geo.meters(p, at), Place(known?.let(::neat) ?: t.label(), listOf(street(road), "$zip $town".trim()).filter { it.isNotBlank() }.joinToString(", "), at.lat, at.lon, Kind.POI, via = "Annuaire des entreprises")) } }
        return all.groupBy { "%.4f %.4f".format(Locale.ROOT, it.third.lat, it.third.lon) }.values.flatMap { g -> val top = g.maxOf { it.first }; if (top < 2) listOf(g.maxBy { it.first }) else g.filter { it.first == top }.distinctBy { Words.plain(it.third.name) } }.sortedBy { it.second }.map { it.third } }

    /** Les hôpitaux et les cliniques que l'IGN dessine sur ses cartes : le registre y mêle foyers et cabinets de consultation. */
    private suspend fun hospitals(p: Pt): List<Place> { val la = 0.14; val lo = la / kotlin.math.cos(Math.toRadians(p.lat)); return clinics(parse(Http.get("$GEO/wfs/ows?" + Http.q("SERVICE" to "WFS", "VERSION" to "2.0.0", "REQUEST" to "GetFeature", "TYPENAMES" to "BDTOPO_V3:zone_d_activite_ou_d_interet", "OUTPUTFORMAT" to "application/json", "COUNT" to 300, "PROPERTYNAME" to "nature_detaillee,toponyme,geometrie", "CQL_FILTER" to "nature='Hôpital' AND BBOX(geometrie,${fmt5(p.lat - la)},${fmt5(p.lon - lo)},${fmt5(p.lat + la)},${fmt5(p.lon + lo)})"), ttl = 3_600_000, timeout = 12_000)), p) }
    /** Un grand hôpital a dix pavillons : on garde celui qui porte son nom, une fois. */
    internal fun clinics(e: JsonElement, p: Pt): List<Place> = e.all("features").mapNotNull { f -> val name = f["properties"].str("toponyme") ?: return@mapNotNull null; if (f["properties"].str("nature_detaillee") == "Hôpital spécialisé") return@mapNotNull null
        var ring = f["geometry"]["coordinates"]; while (ring.at(0).at(0) is JsonArray) ring = ring.at(0); val l = (ring as? JsonArray).orEmpty(); if (l.isEmpty()) return@mapNotNull null
        Place(Words.cap(name), "", l.mapNotNull { it.at(1).text()?.toDoubleOrNull() }.average(), l.mapNotNull { it.at(0).text()?.toDoubleOrNull() }.average(), Kind.POI, via = "IGN") }.sortedBy { Geo.meters(p, it.pt) }.distinctBy { it.name }.take(20)

    /** Ce que la carte nomme aussi, et où personne ne va : un lieu-dit, un quartier, un château d'eau. Les gares viennent d'ailleurs, avec leurs trains. */
    private val dull = listOf("lieu-dit", "quartier", "administratif", "réservoir", "gare")
    /** Mairies, écoles, hôpitaux, piscines, monuments : les lieux que l'IGN dessine sur ses cartes. */
    suspend fun sights(text: String, near: Pt?, code: String? = null): List<Place> = if (near == null || !Lands.french(near)) emptyList() else parse(Http.get("$GEO/geocodage/search?" + Http.q("q" to text.take(120), "limit" to 8, "index" to "poi", "autocomplete" to 1, "citycode" to code?.takeIf { it.length == 5 }, "lat" to near.lat, "lon" to near.lon), ttl = 600_000, timeout = 8_000)).all("features").mapNotNull { f ->
        val p = f["properties"]; val c = f["geometry"]["coordinates"]; val sort = p.all("category").mapNotNull { it.text() }; if (sort.any { s -> dull.any(s::startsWith) }) return@mapNotNull null
        val name = p.all("name").firstOrNull().text() ?: return@mapNotNull null; val town = p.all("city").firstOrNull().text().orEmpty()
        Place(Words.cap(name), "${p.all("postcode").firstOrNull().text().orEmpty()} $town".trim(), c.at(1).text()?.toDoubleOrNull() ?: return@mapNotNull null, c.at(0).text()?.toDoubleOrNull() ?: return@mapNotNull null, Kind.POI, via = "IGN") }

    /** « 48.8484, 2.3959 », comme le copient les cartes. */
    fun coordinates(s: String): Pt? = Regex("""^\s*(-?\d{1,2}[.,]\d{2,})\s*[,; ]\s*(-?\d{1,2}[.,]\d{2,})\s*$""").matchEntire(s)?.let { m -> Pt(m.groupValues[1].replace(',', '.').toDouble(), m.groupValues[2].replace(',', '.').toDouble()) }?.takeIf { it.lat in -85.0..85.0 && it.lon in -180.0..180.0 }

    // --- À pied

    private val kinds = mapOf("R" to "Rue", "AV" to "Avenue", "BD" to "Boulevard", "PL" to "Place", "CHE" to "Chemin", "CH" to "Chemin", "ALL" to "Allée", "IMP" to "Impasse", "RTE" to "Route", "SQ" to "Square", "QU" to "Quai", "QUAI" to "Quai", "PAS" to "Passage", "PASS" to "Passage", "CRS" to "Cours", "VLA" to "Villa", "SEN" to "Sentier", "SENT" to "Sentier", "RPT" to "Rond-point", "ESP" to "Esplanade", "PRV" to "Parvis", "RES" to "Résidence", "CITE" to "Cité", "FG" to "Faubourg", "PROM" to "Promenade", "GR" to "Grande")
    /** « AV DU GAL DE GAULLE » → « Avenue du Général de Gaulle ». */
    fun street(s: String): String { if (s.isBlank() || s.any { it.isLowerCase() }) return s.trim(); val w = s.trim().split(' ').toMutableList(); val i = if (w.size > 2 && w[0][0].isDigit()) 1 else 0; kinds[w[i]]?.let { w[i] = it }; return Words.title(w.joinToString(" ") { when (it) { "GAL", "GENERAL" -> "GÉNÉRAL"; "MAL", "MARECHAL" -> "MARÉCHAL"; "REPUBLIQUE" -> "RÉPUBLIQUE"; "LIBERATION" -> "LIBÉRATION"; "RESISTANCE" -> "RÉSISTANCE"; "EGLISE" -> "ÉGLISE"; "CHATEAU" -> "CHÂTEAU"; "HOTEL" -> "HÔTEL"; "MARCHE" -> "MARCHÉ"; "PRESIDENT" -> "PRÉSIDENT"; "ST" -> "SAINT"; "STE" -> "SAINTE"; "DR" -> "DOCTEUR"; "PDT" -> "PRÉSIDENT"; "PROF" -> "PROFESSEUR"; else -> it } }.uppercase()) }

    /** « pl. de l'Europe » → « place de l'Europe ». Un nom qui ne dit rien (« Entrée / Sortie ») disparaît. */
    fun sign(s: String): String { val t = s.trim(); if (Words.plain(t).let { it == "entree sortie" || it == "entree" || it == "sortie" }) return ""; val short = mapOf("pl" to "place", "av" to "avenue", "bd" to "boulevard", "bld" to "boulevard", "r" to "rue", "sq" to "square", "q" to "quai", "all" to "allée"); val m = Regex("^([A-Za-z]{1,4})\\.? +(.+)$").matchEntire(t) ?: return Words.cap(t); return Words.cap((short[m.groupValues[1].lowercase()]?.let { "$it " + m.groupValues[2] }) ?: t) }

    private fun turn(type: String?, side: String?): Turn = when { type == "arrive" -> Turn.ARRIVE; side == "uturn" -> Turn.UTURN; side == "left" || side == "sharp left" -> Turn.LEFT; side == "right" || side == "sharp right" -> Turn.RIGHT; side == "slight left" -> Turn.SLIGHT_LEFT; side == "slight right" -> Turn.SLIGHT_RIGHT; else -> Turn.STRAIGHT }

    /** Un chemin à pied, rue par rue. IGN d'abord ; OpenStreetMap, tenu par des bénévoles, en secours. */
    suspend fun walk(from: Pt, to: Pt, toName: String, pace: Pace, start: Long): Leg = aside {
        fun fmt(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
        val a = if (!Lands.french(from)) Result.failure(Fault(Fault.Kind.NOTHING)) else attempt { parse(Http.get("$GEO/navigation/itineraire?" + Http.q("resource" to "bdtopo-osrm", "start" to "${fmt(from.lon)},${fmt(from.lat)}", "end" to "${fmt(to.lon)},${fmt(to.lat)}", "profile" to "pedestrian", "optimization" to "fastest", "getSteps" to true, "getBbox" to false, "distanceUnit" to "meter", "timeUnit" to "second", "crs" to "EPSG:4326"), ttl = 60_000, timeout = 8_000)) }
        val steps = ArrayList<Step>(); val path = ArrayList<Pt>(); var at = 0
        fun add(t: Turn, name: String, m: Int) { val last = steps.lastOrNull(); if (last != null && t == Turn.STRAIGHT && (name.isEmpty() || name == last.street)) steps[steps.lastIndex] = last.copy(meters = last.meters + m) else steps += Step(t, name, m, at); at += m }
        val ign = a.getOrNull()
        if (ign != null && ign.all("portions").isNotEmpty()) {
            ign["geometry"].all("coordinates").mapNotNullTo(path) { c -> Pt(c.at(1).text()?.toDoubleOrNull() ?: return@mapNotNullTo null, c.at(0).text()?.toDoubleOrNull() ?: return@mapNotNullTo null) }
            ign.all("portions").flatMap { it.all("steps") }.forEach { s -> add(turn(s["instruction"].str("type"), s["instruction"].str("modifier")).let { if (s["instruction"].str("type") == "depart") Turn.STRAIGHT else it }, street(s["attributes"].let { it["name"].let { n -> n.str("nom_1_droite") ?: n.str("nom_1_gauche") ?: n.text() } }.orEmpty()), s.num("distance")?.toInt() ?: 0) }
        } else {
            val r = parse(Http.get("https://routing.openstreetmap.de/routed-foot/route/v1/foot/${fmt(from.lon)},${fmt(from.lat)};${fmt(to.lon)},${fmt(to.lat)}?overview=full&geometries=polyline&steps=true", ttl = 60_000, timeout = 8_000)).all("routes").firstOrNull() ?: throw Fault(Fault.Kind.NOTHING)
            path += Geo.decode(r.str("geometry").orEmpty(), 5)
            r.all("legs").flatMap { it.all("steps") }.forEach { s -> val m = s["maneuver"]; add(turn(m.str("type"), m.str("modifier")).let { if (m.str("type") == "depart") Turn.STRAIGHT else it }, s.str("name").orEmpty(), s.num("distance")?.toInt() ?: 0) }
        }
        if (path.size < 2) { path.clear(); path += from; path += to }
        val meters = Track(path).length.toInt(); val end = start + (meters / pace.ms * 1000).toLong()
        Leg(Mode.WALK, Call(tr("Ma position", "My location"), from.lat, from.lon, dep = start), Call(toName, to.lat, to.lon, arr = end), start, end, path = path, meters = meters, steps = steps)
    }

    // --- Documents d'une ligne

    class Sheet(val name: String, val url: String, val map: Boolean)
    suspend fun sheets(line: String): List<Sheet> = parse(Http.get("https://data.iledefrance-mobilites.fr/api/explore/v2.1/catalog/datasets/fiches-horaires-et-plans/records?" + Http.q("where" to "id_line=\"${line.filter { it.isLetterOrDigit() }}\"", "limit" to 20), ttl = 3_600_000)).all("results").mapNotNull { e -> Sheet(e.str("document_name") ?: return@mapNotNull null, e.str("url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null, e.str("type") == "PLAN") }.distinctBy { it.url }.sortedByDescending { it.map }

    // --- Vélos en libre-service

    class Dock(val id: String, val name: String, val lat: Double, val lon: Double, val bikes: Int, val electric: Int, val free: Int)
    suspend fun docks(p: Pt, meters: Int): List<Dock> = parse(Http.get("https://opendata.paris.fr/api/explore/v2.1/catalog/datasets/velib-disponibilite-en-temps-reel/records?" + Http.q("where" to "within_distance(coordonnees_geo, geom'POINT(${fmt5(p.lon)} ${fmt5(p.lat)})', ${meters}m)", "limit" to 100), ttl = 60_000, timeout = 9_000)).all("results").mapNotNull { e -> Dock(e.str("stationcode") ?: return@mapNotNull null, e.str("name").orEmpty(), e["coordonnees_geo"].num("lat") ?: return@mapNotNull null, e["coordonnees_geo"].num("lon") ?: return@mapNotNull null, e.int("numbikesavailable") ?: 0, e.int("ebike") ?: 0, e.int("numdocksavailable") ?: 0) }
    private fun fmt5(d: Double) = "%.5f".format(java.util.Locale.ROOT, d)
}
