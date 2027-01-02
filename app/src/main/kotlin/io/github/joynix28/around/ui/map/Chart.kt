// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.view.Gravity
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.MapStyle
import io.github.joynix28.around.data.Ride
import io.github.joynix28.around.net.Http
import io.github.joynix28.around.net.Open
import io.github.joynix28.around.net.Places
import io.github.joynix28.around.net.attempt
import io.github.joynix28.around.ui.kit.*
import io.github.joynix28.around.widget.Ink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.cos

class Seen(val a: Pt, val b: Pt, val centre: Pt, val zoom: Double)
/** Où la carte doit aller. Un nouvel objet la fait bouger de nouveau. @param up ce qui est en haut : le sens de la marche, ou le nord. */
class Aim(val points: List<Pt>, val zoom: Double = 15.0, val quick: Boolean = false, val up: Double? = null, val tilt: Double = 0.0)

/** Ce que la carte montre. Une seule carte pour toute l'application : elle ne se recharge jamais. */
@Stable
class Chart {
    var journey by mutableStateOf<Journey?>(null)
    var cue by mutableStateOf<Cue?>(null)
    var vehicles by mutableStateOf<List<Vehicle>>(emptyList()); /** Celui que l'on suit : les autres pâlissent. */ var chosen by mutableStateOf<String?>(null)
    /** Celui qui glisse d'une place à la suivante, avec ou sans la carte. */ var ride by mutableStateOf<Ride?>(null)
    var me by mutableStateOf<Fix?>(null)
    var heading by mutableStateOf<Float?>(null)
    var pin by mutableStateOf<Place?>(null)
    var line by mutableStateOf<Line?>(null)
    /** Le tracé de cette ligne, quand le téléphone ne l'a pas ; et ses arrêts, hors d'Île-de-France. */
    var shape by mutableStateOf<List<List<Pt>>>(emptyList()); var stops by mutableStateOf<List<Place>>(emptyList())
    var docks by mutableStateOf<List<Places.Dock>>(emptyList())
    /** Les arrêts du reste de la France que l'on voit en ce moment. */ @Volatile var others: List<Place> = emptyList()
    var aim by mutableStateOf<Aim?>(null)
    var seen by mutableStateOf<Seen?>(null)
    /** Le pays que l'on regarde : sa carte officielle remplace celle de l'IGN. */
    var land by mutableStateOf("FR")
    /** La personne a bougé la carte elle-même : elle ne se recentre plus toute seule. */
    var free by mutableStateOf(false)
    var moving by mutableStateOf(false)
    var frame by mutableIntStateOf(0)
    /** Marges en pixels : ce que les panneaux cachent. */
    var bottom by mutableIntStateOf(0); var top by mutableIntStateOf(0); /** Ce que cache un panneau rangé à gauche, sur un écran large. */ var left by mutableIntStateOf(0); /** La barre d'état du téléphone. */ var bar by mutableIntStateOf(0)
    /** Ce qui cache le coin du haut, sous la consigne : le bouton des crédits de la carte se range dessous. */
    var note by mutableIntStateOf(0)
    var bearing by mutableFloatStateOf(0f)
    var onStop: (Place) -> Unit = {}; var onVehicle: (Vehicle) -> Unit = {}; var onPoint: (Pt) -> Unit = {}; var onPoi: (Place) -> Unit = {}
    fun clear() { chosen = null; ride = null; journey = null; cue = null; vehicles = emptyList(); pin = null; line = null; shape = emptyList(); stops = emptyList(); docks = emptyList() }
    fun go(p: Pt, zoom: Double = 15.0, quick: Boolean = false) { free = false; aim = Aim(listOf(p), zoom, quick) }
    fun fit(l: List<Pt>, quick: Boolean = false) { free = false; if (l.isNotEmpty()) aim = Aim(l, quick = quick) }
}

private object Tiles {
    private const val MAIN = "https://tiles.openfreemap.org"; private const val SPARE = "https://data.lfmaps.fr"
    val server = mutableStateOf(MAIN); private var at = 0L
    /** OpenFreeMap, ou LFMaps, qui sert les mêmes tuiles depuis la France quand le premier ne répond pas. */
    suspend fun check() { if (System.currentTimeMillis() - at < 600_000) return; at = System.currentTimeMillis(); attempt { Http.get("$MAIN/planet", ttl = 1_800_000, timeout = 7_000) }.onSuccess { server.value = MAIN }.onFailure { attempt { Http.get("$SPARE/planet", ttl = 600_000, timeout = 7_000) }.onSuccess { server.value = SPARE } } }
    /** @param font la police que sert ce fond, pour écrire nos noms avec. @param vector un vrai plan dessiné, où nos lignes passent sous les noms de rues. */
    class Ground(val json: String, val font: String = "Noto Sans Bold", val vector: Boolean = false, val night: Boolean = false)

    private val PLANS = listOf(MapStyle.IGN, MapStyle.LIGHT, MapStyle.PAST, MapStyle.OLD)
    suspend fun ground(c: Context, s: MapStyle, dark: Boolean, server: String, land: String): Ground { fun own(n: String) = c.assets.open("carte/$n.json").bufferedReader().use { it.readText() }.replace(MAIN, server)
        // Celle de Carto est la même partout.
        if (s.carto) return carto(if (dark) "dark-matter" else if (s == MapStyle.CARTO) "voyager" else "positron")?.let { Ground(it, "Open Sans Bold", vector = true, night = dark) } ?: Ground(own(if (dark) "plan-nuit" else "plan-jour"), vector = true, night = dark)
        val sheet = Atlas.of(land)
        // Hors de France : le ciel et la carte officielle du pays où l'on est, ou à défaut notre plan.
        if (land != "FR" && s == MapStyle.SATELLITE) { val sky = sheet?.sky; val now = "\"tiles\":[\"${sky ?: Atlas.SKY}\"],\"tileSize\":256,\"maxzoom\":${if (sky != null) sheet.skyMax else 14},\"attribution\":${quote(if (sky != null) sheet.credit else Atlas.SKY_CREDIT)}"; return Ground(SKY.replace(own("satellite")) { now }, vector = true, night = true) }
        if (land != "FR" && s in PLANS) { if (sheet?.style != null) Graph.shelf.text("plan-$land.json", sheet.style, 7) { "\"layers\"" in it }?.let { j -> return Ground(if (dark) COLOR.replace(j) { night(it.groupValues[1]) } else j, sheet.font, night = dark) }
            if (sheet?.tiles != null) return Ground(raster(sheet.name, sheet.tiles, sheet.max, 4, sheet.credit, server, dark), night = dark); return Ground(own(if (dark) "plan-nuit" else "plan-jour"), vector = true, night = dark) }
        return when (s) {
            MapStyle.SATELLITE -> Ground(own("satellite"), vector = true, night = true)
            // Le plan de l'IGN vient de l'IGN : son dessin est repris chaque semaine, comme ses tuiles.
            MapStyle.IGN, MapStyle.LIGHT -> Graph.shelf.text(if (s == MapStyle.IGN) "plan-ign.json" else "plan-ign-clair.json", "https://data.geopf.fr/annexes/ressources/vectorTiles/styles/PLAN.IGN/" + (if (s == MapStyle.IGN) "standard" else "epure") + ".json", 7) { "\"layers\"" in it && "plan_ign" in it }?.let { ign(it, dark) }?.let { Ground(it, "Source Sans Pro Bold", night = dark) } ?: Ground(own("ign"))
            MapStyle.PAST -> Ground(photo("ORTHOIMAGERY.ORTHOPHOTOS.1950-1965", "BDORTHOHISTORIQUE", "png", 18, server), night = true); MapStyle.OLD -> Ground(photo("GEOGRAPHICALGRIDSYSTEMS.ETATMAJOR40", "normal", "jpeg", 15, server))
            else -> Ground(own(if (dark) "plan-nuit" else "plan-jour"), vector = true, night = dark)
        } }
    /** Le dessin de Carto, repris chez elle chaque jour. Il s'affiche sans clé ; avec la vôtre, chacune de ses adresses la porte. */
    private suspend fun carto(name: String): String? { val key = Graph.vault.keys.value.firstOrNull { it.on && it.of == io.github.joynix28.around.net.Services.CARTO.id }?.secret; val json = Graph.shelf.text("carto-$name.json", "https://basemaps.cartocdn.com/gl/$name-gl-style/style.json", 1) { "\"layers\"" in it && "cartocdn" in it } ?: return null
        return if (key == null) json else CARTO.replace(json) { it.value + (if ('?' in it.value) "&key=" else "?key=") + android.net.Uri.encode(key) } }
    private val CARTO = Regex("https://[a-z.-]*basemaps\\.cartocdn\\.com/[^\"]*")
    private fun photo(layer: String, look: String, kind: String, max: Int, server: String) = raster(layer, "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=$layer&STYLE=$look&FORMAT=image/$kind&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}", max, 6, "© <a href=\"https://geoservices.ign.fr/\">IGN</a>", server)
    private val SKY = Regex("\"tiles\":\\s*\\[\"https://data\\.geopf\\.fr[^\\]]*],\\s*\"tileSize\":\\s*256,\\s*\"maxzoom\":\\s*\\d+,\\s*\"attribution\":\\s*\"(?:[^\"\\\\]|\\\\.)*\"")
    /** Une carte faite d'images. La nuit, on la voile, faute de pouvoir la redessiner. */
    private fun raster(name: String, tiles: String, max: Int, min: Int, credit: String, server: String, dim: Boolean = false) = """{"version":8,"name":${quote(name)},"sources":{"image":{"type":"raster","tiles":[${quote(tiles)}],"tileSize":256,"minzoom":$min,"maxzoom":$max,"attribution":${quote(credit)}}},"sprite":"asset://carte/lieux","glyphs":"$server/fonts/{fontstack}/{range}.pbf","layers":[{"id":"fond","type":"background","paint":{"background-color":"${if (dim) "#1B2128" else "#8A8F94"}"}},{"id":"image","type":"raster","source":"image","paint":{${if (dim) "\"raster-brightness-max\":0.62,\"raster-saturation\":-0.35,\"raster-contrast\":-0.05" else ""}}}]}"""

    /** Le plan de l'IGN tel quel, ou sa version de nuit, calculée : chaque couleur garde sa teinte, le clair devient sombre. */
    private fun ign(s: String, dark: Boolean): String? = runCatching { val src = s.indexOf("\"plan_ign\"", s.indexOf("\"sources\"")); val from = s.indexOf('{', src); var i = from; var depth = 0; do { if (s[i] == '{') depth++ else if (s[i] == '}') depth--; i++ } while (depth > 0)
        val out = s.substring(0, from) + """{"type":"vector","tiles":["https://data.geopf.fr/tms/1.0.0/PLAN.IGN/{z}/{x}/{y}.pbf"],"minzoom":0,"maxzoom":18,"attribution":"© <a href=\"https://geoservices.ign.fr/\">IGN</a>"}""" + s.substring(i); if (dark) COLOR.replace(out) { night(it.groupValues[1]) } else out }.getOrNull()
    private val COLOR = Regex("\"(#[0-9A-Fa-f]{6}|rgba?\\([^\"]*\\))\""); private val NUMBER = Regex("[0-9.]+")
    private fun night(t: String): String { var a = 1.0; val v = if (t[0] == '#') t.drop(1).chunked(2).map { it.toInt(16) } else NUMBER.findAll(t).map { it.value.toDouble() }.toList().also { if (it.size > 3) a = it[3] }.take(3).map { it.toInt() }
        val h = FloatArray(3); androidx.core.graphics.ColorUtils.RGBToHSL(v[0], v[1], v[2], h); val grey = h[1] < 0.12f; h[2] = 0.085f + Math.pow(1.0 - h[2], 0.85).toFloat() * 0.80f; h[1] = if (grey) 0.13f else minOf(h[1] * 0.36f, 0.42f); if (grey) h[0] = 215f
        val c = androidx.core.graphics.ColorUtils.HSLToColor(h); return "\"rgba(${c shr 16 and 255},${c shr 8 and 255},${c and 255},${"%.3f".format(java.util.Locale.ROOT, a)})\"" }
}

private const val NONE = """{"type":"FeatureCollection","features":[]}"""
private fun css(c: Int) = "#%06X".format(c and 0xFFFFFF)
/** La nuit, une ligne presque noire s'éclaircit : sur la carte aussi, elle se voit. */
private fun css(c: Int, night: Boolean) = css(if (night) Tint.on(c, 0xFF101822.toInt()) else c)
private fun spot(p: Pt) = "[${Geo.six(p.lon)},${Geo.six(p.lat)}]"
private fun point(p: Pt) = """{"type":"Point","coordinates":${spot(p)}}"""
private fun path(l: List<Pt>) = """{"type":"LineString","coordinates":[${l.joinToString(",") { spot(it) }}]}"""
private fun quote(s: String) = if (s.none { it < ' ' || it == '"' || it == '\\' }) "\"$s\"" else kotlinx.serialization.json.JsonPrimitive(s).toString()
private fun feature(g: String, vararg p: Pair<String, Any>) = """{"type":"Feature","geometry":$g,"properties":{${p.joinToString(",") { (k, v) -> "${quote(k)}:${if (v is Number) v else quote("$v")}" }}}}"""
private fun set(l: List<String>) = """{"type":"FeatureCollection","features":[${l.joinToString(",")}]}"""
/** Un fond remplacé pendant que l'on dessinait ne reçoit plus rien : le suivant aura tout. */
private fun Style.put(id: String, json: String) { if (isFullyLoaded) (getSource(id) as? GeoJsonSource)?.setGeoJson(json) }

// --- Dessins posés sur la carte

/** Le fond clair d'une étiquette, et son ombre. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.paper(skin: Skin) { val b = 1.dp.toPx(); drawRoundRect(Color(0x33000000), Offset(0f, b), Size(size.width, size.height - b), CornerRadius(7.5.dp.toPx())); drawRoundRect(skin.card, Offset(b / 2, b / 2), Size(size.width - b, size.height - 2 * b), CornerRadius(7.dp.toPx())) }

/** Une gare : ses lignes, côte à côte sur un fond clair. */
private fun pill(c: Context, lines: List<Line>, dark: Boolean, small: Boolean): Bitmap { val h = if (small) 15f else 18f; val m = Ink.measure(c); val show = lines.take(if (small) 3 else 6); val more = lines.size - show.size; val skin = if (dark) Night else Day; var w = 0f
    Ink.draw(c, 1f, 1f) { val g = 3.dp.toPx(); for (l in show) w += plate(l, 0f, -500f, h.dp.toPx(), Ink.type, m) + g; if (more > 0) w += m.measure("+$more", Ink.type.small).size.width + g; w = (w - g) / density }
    return Ink.draw(c, w + 9f, h + 9f) { paper(skin); var x = 4.5.dp.toPx(); val y = 4.dp.toPx(); for (l in show) x += plate(l, x, y, h.dp.toPx(), Ink.type, m) + 3.dp.toPx(); if (more > 0) { val r = m.measure("+$more", Ink.type.small.copy(color = skin.ink2)); drawText(r, x, y + (h.dp.toPx() - r.size.height) / 2) } } }
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawText(r: androidx.compose.ui.text.TextLayoutResult, x: Float, y: Float) = with(androidx.compose.ui.text.TextPainter) { drawContext.canvas.save(); drawContext.canvas.translate(x, y); paint(drawContext.canvas, r); drawContext.canvas.restore() }

/** Un arrêt dont on ne connaît pas les lignes : ce qui y passe, en pictogrammes. */
private fun mark(c: Context, modes: List<Mode>, dark: Boolean): Bitmap { val l = modes.distinctBy { it.icon() }.take(3); val skin = if (dark) Night else Day; return Ink.draw(c, 9f + 17f * l.size, 25f) { paper(skin); l.forEachIndexed { i, m -> glyph(m.icon(), 5.dp.toPx() + i * 17.dp.toPx(), 4.dp.toPx(), 15.5.dp.toPx(), Tint.readable(Tint.fallback(m), skin.card.toArgb(), 3.6).color()) } } }

/** Un véhicule : la plaque de sa ligne dans un anneau blanc. */
private fun disc(c: Context, l: Line): Bitmap { val m = Ink.measure(c); val s = if (l.name.length > 3) 34f else 28f; return Ink.draw(c, s, 28f) { val h = size.height; val b = 2.4.dp.toPx(); val r = if (l.mode == Mode.METRO) h / 2 else 8.dp.toPx(); drawRoundRect(Color(0x40000000), Offset(0f, 1.dp.toPx()), Size(size.width, h - 1.dp.toPx()), CornerRadius(r)); drawRoundRect(Color.White, Offset(0f, 0f), Size(size.width, h - 1.5.dp.toPx()), CornerRadius(r)); drawRoundRect(l.color.color(), Offset(b, b), Size(size.width - 2 * b, h - 1.5.dp.toPx() - 2 * b), CornerRadius(r - b)); val k = if (l.name.length > 3) 0.30f else if (l.name.length > 2) 0.34f else 0.48f; val t = m.measure(l.name, Ink.type.badge.copy(fontSize = androidx.compose.ui.unit.TextUnit(28 * k, androidx.compose.ui.unit.TextUnitType.Sp), color = l.ink.color()), maxLines = 1); drawText(t, (size.width - t.size.width) / 2, (h - 1.5.dp.toPx() - t.size.height) / 2) } }
/** Le sens où il va : une pointe qui tourne autour. */
private fun nose(c: Context, color: Int): Bitmap = Ink.draw(c, 50f, 50f) { val x = size.width / 2; val p = Path().apply { moveTo(x, 1.dp.toPx()); lineTo(x + 8.dp.toPx(), 12.dp.toPx()); lineTo(x - 8.dp.toPx(), 12.dp.toPx()); close() }; drawPath(p, Color.White, style = Stroke(3.dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round)); drawPath(p, color.color()) }
/** Vers où pointe le téléphone. */
private fun cone(c: Context, color: Color): Bitmap = Ink.draw(c, 92f, 92f) { val o = Offset(size.width / 2, size.height / 2); drawArc(androidx.compose.ui.graphics.Brush.radialGradient(listOf(color.copy(alpha = 0.55f), color.copy(alpha = 0f)), o, size.width / 2), -122f, 64f, true) }
/** Nous, en guidage : une flèche posée au sol, dans le sens où l'on va. */
private fun arrow(c: Context, color: Color): Bitmap = Ink.draw(c, 58f, 58f) { val o = Offset(size.width / 2, size.height / 2); drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(listOf(color.copy(alpha = 0.34f), color.copy(alpha = 0f)), o, size.width / 2), size.width / 2, o); drawCircle(Color(0x33000000), 18.dp.toPx(), o + Offset(0f, 1.2.dp.toPx())); drawCircle(Color.White, 17.6.dp.toPx(), o)
    fun d(v: Float) = v.dp.toPx()
    val p = Path().apply { moveTo(o.x, o.y - d(11.5f)); lineTo(o.x + d(8.6f), o.y + d(8.8f)); quadraticTo(o.x + d(7.4f), o.y + d(10.4f), o.x + d(5.4f), o.y + d(9.2f)); lineTo(o.x, o.y + d(6f)); lineTo(o.x - d(5.4f), o.y + d(9.2f)); quadraticTo(o.x - d(7.4f), o.y + d(10.4f), o.x - d(8.6f), o.y + d(8.8f)); close() }; drawPath(p, color); drawPath(p, color, style = Stroke(d(1.6f), join = androidx.compose.ui.graphics.StrokeJoin.Round)) }
/** La pointe du virage. */
private fun tip(c: Context): Bitmap = Ink.draw(c, 34f, 34f) { fun d(v: Float) = v.dp.toPx()
    val p = Path().apply { moveTo(d(17f), d(5f)); lineTo(d(28f), d(21f)); lineTo(d(6f), d(21f)); close() }; drawPath(p, Color(0xFF0C1A2B), style = Stroke(d(6f), join = androidx.compose.ui.graphics.StrokeJoin.Round)); drawPath(p, Color.White, style = Stroke(d(2f), join = androidx.compose.ui.graphics.StrokeJoin.Round)); drawPath(p, Color.White) }
private fun drop(c: Context, color: Color, flag: Boolean): Bitmap = Ink.draw(c, 40f, 50f) { val x = size.width / 2; val r = 17.dp.toPx(); val y = 19.dp.toPx(); drawOval(Color(0x33000000), Offset(x - 7.dp.toPx(), size.height - 6.dp.toPx()), Size(14.dp.toPx(), 5.dp.toPx())); val p = Path().apply { moveTo(x, size.height - 3.dp.toPx()); lineTo(x - 11.dp.toPx(), y + 12.dp.toPx()); lineTo(x + 11.dp.toPx(), y + 12.dp.toPx()); close() }; drawPath(p, Color.White, style = Stroke(4.dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round)); drawCircle(Color.White, r + 2.dp.toPx(), Offset(x, y)); drawPath(p, color); drawCircle(color, r, Offset(x, y)); val s = 18.dp.toPx(); glyph(if (flag) Ic.Flag else Ic.Pin, x - s / 2, y - s / 2, s, Color.White) }
private fun bike(c: Context, n: Int): Bitmap { val m = Ink.measure(c); return Ink.draw(c, 26f, 26f) { drawCircle(Color.White); drawCircle(if (n == 0) Color(0xFF7A8798) else Color(0xFF179053), size.width / 2 - 2.dp.toPx()); val t = m.measure("$n", Ink.type.badge.copy(fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp), color = Color.White)); drawText(t, (size.width - t.size.width) / 2, (size.height - t.size.height) / 2) } }

/** Dessine une image d'après son nom, au moment où la carte la demande. */
private fun art(c: Context, id: String, dark: Boolean): Bitmap? { val v = id.substringAfter(':', ""); fun lines() = v.split(',').mapNotNull { Book[it] }
    return when (id.substringBefore(':')) {
        "m" -> mark(c, v.split(',').mapNotNull { n -> Mode.entries.firstOrNull { it.name == n } }.ifEmpty { listOf(Mode.BUS) }, dark)
        "g" -> lines().ifEmpty { null }?.let { pill(c, it, dark, false) }; "a" -> pill(c, lines().ifEmpty { listOf(Line("", "?", Mode.BUS, 0xFF6D7C90.toInt(), -1)) }, dark, true)
        "v" -> v.split('|').let { (name, mode, color, ink) -> disc(c, Line("", name, Mode.entries[mode.toInt()], color.toInt(), ink.toInt())) }; "n" -> nose(c, v.toInt()); "k" -> bike(c, v.toInt()); else -> null
    } }
private fun name(l: Line) = "v:${l.name.replace("|", "")}|${l.mode.ordinal}|${l.color}|${l.ink}"

// --- Couches

private fun dress(c: Context, s: Style, dark: Boolean, vector: Boolean, font: String) {
    for (i in listOf("reseau", "ailleurs", "gares", "arrets", "trajet", "etapes", "plaques", "velos", "vehicules", "but", "cercle", "moi", "virage", "pointe")) s.addSource(GeoJsonSource(i, NONE))
    // Celui que l'on suit se pose à l'image même où la carte bouge : sinon il tremblerait au milieu de l'écran.
    s.addSource(GeoJsonSource("suivi", NONE, GeoJsonOptions().withSynchronousUpdate(true)))
    val skin = if (dark) Night else Day; val halo = if (dark) "#0C1219" else "#FFFFFF"; val ink = if (dark) "#E4EAF3" else "#1E2D42"; val blue = if (dark) "#5B95FF" else "#1D5FD6"
    // Nos lignes passent sous les noms : ceux de notre plan, ou les derniers calques d'un autre.
    val names = if (!vector) null else s.getLayer("eau-nom")?.id ?: s.layers.let { l -> l.getOrNull(l.indexOfLast { it !is SymbolLayer } + 1)?.id }
    fun under(l: Layer) { if (names != null) s.addLayerBelow(l, names) else s.addLayer(l) }
    fun w(a: Float, b: Float, d: Float, e: Float) = interpolate(linear(), zoom(), stop(9, a), stop(12, b), stop(15, d), stop(18, e))
    under(LineLayer("reseau-b", "reseau").withProperties(lineColor(halo), lineWidth(w(1.6f, 4f, 7.5f, 11f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND), lineOpacity(0.9f)))
    under(LineLayer("reseau", "reseau").withProperties(lineColor(toColor(get("color"))), lineWidth(w(0.9f, 2.3f, 4.6f, 7.5f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND), lineOpacity(0.9f)))
    val walk = eq(get("walk"), literal(1)); val ride = eq(get("walk"), literal(0))
    under(FillLayer("cercle", "cercle").withProperties(fillColor(blue), fillOpacity(0.13f)))
    under(LineLayer("trajet-b", "trajet").withProperties(lineColor("#FFFFFF"), lineWidth(w(6.5f, 9f, 13f, 19f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)).withFilter(ride))
    under(LineLayer("trajet", "trajet").withProperties(lineColor(toColor(get("color"))), lineWidth(w(4f, 6f, 9f, 14f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND), lineOpacity(switchCase(eq(get("past"), literal(1)), literal(0.35f), literal(1f)))).withFilter(ride))
    under(LineLayer("marche-b", "trajet").withProperties(lineColor("#FFFFFF"), lineWidth(w(6f, 8f, 11f, 15f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND), lineOpacity(0.85f)).withFilter(walk))
    under(LineLayer("marche", "trajet").withProperties(lineColor(blue), lineWidth(w(3.5f, 5f, 7f, 10f)), lineCap(Property.LINE_CAP_ROUND), lineDasharray(arrayOf(0.01f, 1.7f)), lineOpacity(switchCase(eq(get("past"), literal(1)), literal(0.35f), literal(1f)))).withFilter(walk))
    // Le prochain virage, dessiné sur le chemin : on le voit avant de lire.
    s.addLayer(LineLayer("virage-b", "virage").withProperties(lineColor("#0C1A2B"), lineWidth(w(9f, 11f, 14f, 21f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND), lineOpacity(0.92f)))
    s.addLayer(LineLayer("virage", "virage").withProperties(lineColor("#FFFFFF"), lineWidth(w(5f, 6.5f, 8.5f, 13.5f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    s.addLayer(SymbolLayer("virage-pointe", "pointe").withProperties(iconImage("pointe"), iconRotate(get("cap")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true), iconSize(interpolate(linear(), zoom(), stop(14, 0.55f), stop(17, 0.95f), stop(19, 1.3f)))))
    s.addLayer(CircleLayer("gares-point", "gares").withProperties(circleColor("#FFFFFF"), circleRadius(interpolate(linear(), zoom(), stop(10, 1.4f), stop(12.6, 3f))), circleStrokeColor(if (dark) "#0C1219" else "#1E2D42"), circleStrokeWidth(interpolate(linear(), zoom(), stop(10, 0.8f), stop(12.6, 1.6f)))).apply { minZoom = 10.6f; maxZoom = 12.8f })
    fun name(size: Float, y: Float) = arrayOf(textField(get("name")), textFont(arrayOf(font)), textSize(size), textColor(ink), textHaloColor(halo), textHaloWidth(1.5f), textAnchor(Property.TEXT_ANCHOR_TOP), textOffset(arrayOf(0f, y)), textMaxWidth(9f), textOptional(true), iconImage(get("icon")), iconPadding(2f), textPadding(2f), symbolSortKey(get("rank")))
    val rail = eq(get("rail"), literal(1))
    s.addLayer(CircleLayer("ailleurs-point", "ailleurs").withProperties(circleColor("#FFFFFF"), circleRadius(interpolate(linear(), zoom(), stop(8, 1.6f), stop(12.6, 3.4f))), circleStrokeColor(if (dark) "#0C1219" else "#1E2D42"), circleStrokeWidth(interpolate(linear(), zoom(), stop(8, 0.9f), stop(12.6, 1.7f)))).withFilter(rail).apply { minZoom = 8.4f; maxZoom = 12.4f })
    s.addLayer(SymbolLayer("ailleurs", "ailleurs").withProperties(*name(11.5f, 1.05f)).apply { minZoom = 12.4f })
    s.addLayer(SymbolLayer("arrets", "arrets").withProperties(*name(11f, 1.05f)).apply { minZoom = 14.9f })
    s.addLayer(SymbolLayer("gares", "gares").withProperties(*name(12.5f, 1.15f)).apply { minZoom = 12.8f })
    s.addLayer(SymbolLayer("velos", "velos").withProperties(iconImage(get("icon")), iconAllowOverlap(false), iconSize(interpolate(linear(), zoom(), stop(14, 0.7f), stop(16.5, 1f)))).apply { minZoom = 13.8f })
    s.addLayer(CircleLayer("etapes", "etapes").withProperties(circleColor("#FFFFFF"), circleStrokeColor(switchCase(eq(get("end"), literal(1)), literal("#0C1A2B"), toColor(get("color")))), circleRadius(interpolate(linear(), zoom(), stop(9, switchCase(eq(get("end"), literal(1)), literal(4f), literal(1.2f))), stop(14, switchCase(eq(get("end"), literal(1)), literal(6.5f), literal(3.4f))))), circleStrokeWidth(switchCase(eq(get("end"), literal(1)), literal(2.8f), literal(1.4f)))))
    s.addLayer(SymbolLayer("etapes-nom", "etapes").withProperties(textField(get("name")), textFont(arrayOf(font)), textSize(interpolate(linear(), zoom(), stop(11, 11.5f), stop(16, 14f))), textColor(ink), textHaloColor(halo), textHaloWidth(1.8f), textVariableAnchor(arrayOf("left", "right", "top", "bottom")), textRadialOffset(0.95f), textMaxWidth(9f), symbolSortKey(get("rank"))))
    s.addLayer(SymbolLayer("plaques", "plaques").withProperties(iconImage(get("icon")), iconAllowOverlap(false), iconPadding(4f)))
    // Un véhicule se voit toujours, même sur un nom ou un autre véhicule.
    val always = arrayOf(iconOpacity(get("o")), iconAllowOverlap(true), iconIgnorePlacement(true), iconSize(interpolate(linear(), zoom(), stop(7, 0.42f), stop(10, 0.56f), stop(14, 0.8f), stop(16, 1f))))
    for (n in listOf("vehicules", "suivi")) { s.addLayer(SymbolLayer("$n-sens", n).withProperties(iconImage(get("nose")), iconRotate(get("cap")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), *always)); s.addLayer(SymbolLayer(n, n).withProperties(iconImage(get("icon")), *always)) }
    s.addLayer(SymbolLayer("but", "but").withProperties(iconImage(get("icon")), iconAnchor(Property.ICON_ANCHOR_BOTTOM), iconAllowOverlap(true), iconIgnorePlacement(true)))
    s.addLayer(SymbolLayer("moi-sens", "moi").withProperties(iconImage("cone"), iconRotate(get("cap")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true)).withFilter(all(has("cap"), eq(get("nav"), literal(0)))))
    s.addLayer(CircleLayer("moi-b", "moi").withProperties(circleColor("#FFFFFF"), circleRadius(10.5f), circleStrokeColor("#00000022"), circleStrokeWidth(1f)).withFilter(eq(get("nav"), literal(0))))
    s.addLayer(CircleLayer("moi", "moi").withProperties(circleColor(blue), circleRadius(7.4f)).withFilter(eq(get("nav"), literal(0))))
    s.addLayer(SymbolLayer("moi-fleche", "moi").withProperties(iconImage("fleche"), iconRotate(get("cap")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true)).withFilter(eq(get("nav"), literal(1))))
    s.addImage("fleche", arrow(c, Color(android.graphics.Color.parseColor(blue)))); s.addImage("pointe", tip(c))
    s.addImage("cone", cone(c, Color(android.graphics.Color.parseColor(blue)))); s.addImage("but", drop(c, skin.accent.let { if (dark) Color(0xFF2B6BE0) else it }, true)); s.addImage("lieu", drop(c, Color(0xFFD33B48), false))
}

private var network: Triple<String?, Boolean, String>? = null
private fun network(only: String?, night: Boolean): String { network?.takeIf { it.first == only && it.second == night }?.let { return it.third }; val r = Graph.open.rails
    val ids = if (only != null) listOf(only) else r.lines.filter { id -> Book[id]?.let { !Book.regional(it) && Book.open(it) } == true }.sortedByDescending { Book[it]!!.mode.ordinal }
    return set(ids.flatMap { id -> val l = Book[id]!!; r.segments(id).map { feature(path(it), "color" to css(l.color, night)) } }).also { network = Triple(only, night, it) } }

private fun circle(p: Pt, m: Double): String { val k = cos(Math.toRadians(p.lat)); return """{"type":"Polygon","coordinates":[[${(0..36).joinToString(",") { val a = Math.toRadians(it * 10.0); spot(Pt(p.lat + Math.cos(a) * m / 111_320, p.lon + Math.sin(a) * m / 111_320 / k)) }}]]}""" }

/** Un véhicule, à cette place. @param o à quel point on le voit. */
private fun dot(v: Vehicle, p: Pt, cap: Double, o: Double) = feature(point(p), "icon" to name(v.line), "nose" to "n:${v.line.color}", "cap" to cap.toInt(), "o" to o)

/** L'œil de la carte, quand elle suit un véhicule : il rejoint sa place en douceur, d'où qu'il parte. */
private class Eye(val pt: Pt, val zoom: Double, val up: Double, val tilt: Double, val pad: List<Double>) {
    /** Un pas vers [o] : [k] du chemin qui reste. */
    fun near(o: Eye, k: Double): Eye { fun m(a: Double, b: Double): Double { return a + (b - a) * k }; return Eye(Pt(m(pt.lat, o.pt.lat), m(pt.lon, o.pt.lon)), m(zoom, o.zoom), Geo.swing(up, o.up, k), m(tilt, o.tilt), pad.zip(o.pad) { x, y -> m(x, y) }) }
    /** Trop loin pour y glisser : on y serait dans une heure, ou à travers des cartes vides. */
    fun far(o: Eye) = Math.abs(zoom - o.zoom) > 3 || Geo.meters(pt, o.pt) > 1e8 * cos(Math.toRadians(pt.lat)) / Math.pow(2.0, minOf(zoom, o.zoom))
    fun same(o: Eye) = Geo.meters(pt, o.pt) < 0.04 && Math.abs(zoom - o.zoom) < 0.001 && Geo.turn(up, o.up) < 0.05 && Math.abs(tilt - o.tilt) < 0.05 && pad.zip(o.pad).all { (a, b) -> Math.abs(a - b) < 0.5 }
    val camera: CameraPosition get() = CameraPosition.Builder().target(LatLng(pt.lat, pt.lon)).zoom(zoom).bearing(up).tilt(tilt).padding(pad[0], pad[1], pad[2], pad[3]).build()
    companion object { fun of(c: CameraPosition): Eye? = c.target?.let { t -> Eye(Pt(t.latitude, t.longitude), c.zoom, c.bearing, c.tilt, c.padding?.toList()?.takeIf { it.size == 4 } ?: listOf(0.0, 0.0, 0.0, 0.0)) } }
}

/** Un fond sombre, où l'on écrit en clair : une photo aérienne l'est même de jour, la carte d'état-major jamais. */
fun MapStyle.night(dark: Boolean, land: String) = if (land != "FR" && this != MapStyle.SATELLITE) dark else when (this) { MapStyle.SATELLITE, MapStyle.PAST -> true; MapStyle.OLD -> false; else -> dark }

@Composable
fun ChartView(s: Chart, modifier: Modifier = Modifier, texture: Boolean = true) {
    val c = LocalContext.current; val dark = Ui.c.dark; val prefs by Graph.store.prefs.collectAsState(); val server by Tiles.server; val owner = LocalLifecycleOwner.current
    var map by remember { mutableStateOf<MapLibreMap?>(null) }; var style by remember { mutableStateOf<Style?>(null) }
    val night by rememberUpdatedState(prefs.map.night(dark, s.land)); val view = remember { MapLibre.getInstance(c); runCatching { org.maplibre.android.offline.OfflineManager.getInstance(c).setMaximumAmbientCacheSize(50L * 1_048_576, object : org.maplibre.android.offline.OfflineManager.FileSourceCallback { override fun onSuccess() {}; override fun onError(message: String) {} }) }; val h = Graph.where.fresh(3_600_000)?.pt ?: Graph.store.mine.value.home?.pt ?: Pt(48.8606, 2.3470)
        MapView(c, MapLibreMapOptions.createFromAttributes(c).textureMode(texture).compassEnabled(false).logoEnabled(false).attributionEnabled(true).maxZoomPreference(19.4).minZoomPreference(0.6).camera(CameraPosition.Builder().target(LatLng(h.lat, h.lon)).zoom(13.4).build())).apply { onCreate(null) } }
    LaunchedEffect(Unit) { Tiles.check() }
    DisposableEffect(owner) {
        // Dans la petite fenêtre du guidage, l'écran est « en pause » mais bien visible : la carte continue de se dessiner.
        var awake = false
        fun small() = (c as? android.app.Activity)?.isInPictureInPictureMode == true
        fun wake() { if (!awake) { awake = true; view.onResume() } }; fun rest() { if (awake) { awake = false; view.onPause() } }
        val o = LifecycleEventObserver { _, e -> when (e) { Lifecycle.Event.ON_START -> { view.onStart(); if (small()) wake() }; Lifecycle.Event.ON_RESUME -> wake(); Lifecycle.Event.ON_PAUSE -> if (!small()) rest(); Lifecycle.Event.ON_STOP -> { rest(); view.onStop() }; else -> {} } }
        owner.lifecycle.addObserver(o)
        view.getMapAsync { m ->
            map = m; view.addOnStyleImageMissingListener { id -> if (':' in id) runCatching { val x = m.style; if (x != null) art(c, id, night)?.let { x.addImage(id, it) } } }; m.uiSettings.apply { attributionGravity = Gravity.TOP or Gravity.START; isRotateGesturesEnabled = true; isTiltGesturesEnabled = true }
            fun tell() { val b = runCatching { m.projection.visibleRegion.latLngBounds }.getOrNull() ?: return; val p = m.cameraPosition; p.target?.let { s.seen = Seen(Pt(b.latitudeSouth, b.longitudeWest), Pt(b.latitudeNorth, b.longitudeEast), Pt(it.latitude, it.longitude), p.zoom) }; s.bearing = p.bearing.toFloat() }
            // Quand la carte suit un véhicule, elle s'arrête trente fois par seconde : ce qu'elle montre ne se redit que de temps en temps.
            var told = 0L; m.addOnCameraIdleListener { s.moving = false; s.frame++; val t = android.os.SystemClock.uptimeMillis(); if (s.ride?.zoom == null || s.free || t - told > 700) { told = t; tell() } }
            m.addOnCameraMoveStartedListener { r -> s.moving = true; if (r == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) s.free = true }; m.addOnCameraMoveListener { s.frame++; val b = m.cameraPosition.bearing.toFloat(); if (Math.abs(b - s.bearing) > 0.5f) s.bearing = b }
            m.addOnMapClickListener { p -> val at = m.projection.toScreenLocation(p); val r = 22 * c.resources.displayMetrics.density; fun far(q: Pt): Float { val x = m.projection.toScreenLocation(LatLng(q.lat, q.lon)); return (x.x - at.x) * (x.x - at.x) + (x.y - at.y) * (x.y - at.y) }
                val now = System.currentTimeMillis(); val v = (s.vehicles.map { it to far(it.pt) } + listOfNotNull(s.ride?.let { it.a to far(it.pt(now)) })).filter { it.second < r * r }.minByOrNull { it.second }; val box = RectF(at.x - r, at.y - r, at.x + r, at.y + r)
                val f = runCatching { m.queryRenderedFeatures(box, "gares", "arrets", "gares-point", "ailleurs", "ailleurs-point") }.getOrDefault(emptyList()).mapNotNull { x -> val id = x.getStringProperty("id"); Graph.open.stops.find(id)?.let(Graph.open.stops::place) ?: s.others.firstOrNull { it.key == id } }.map { it to far(it.pt) }.minByOrNull { it.second }
                val poi = runCatching { m.queryRenderedFeatures(RectF(at.x - r / 2, at.y - r / 2, at.x + r / 2, at.y + r / 2), "lieu0", "lieu1", "lieu2") }.getOrDefault(emptyList()).firstOrNull { it.hasProperty("name") }
                when { v != null && (f == null || v.second <= f.second) -> s.onVehicle(v.first); f != null -> s.onStop(f.first); poi != null -> { val g = poi.geometry() as? org.maplibre.geojson.Point; s.onPoi(Place(poi.getStringProperty("name"), "", g?.latitude() ?: p.latitude, g?.longitude() ?: p.longitude, Kind.POI)) } }; true }
            m.addOnMapLongClickListener { p -> s.onPoint(Pt(p.latitude, p.longitude)); true }
        }
        onDispose { owner.lifecycle.removeObserver(o); val st = owner.lifecycle.currentState; rest(); if (st.isAtLeast(Lifecycle.State.STARTED)) view.onStop(); map = null; style = null; view.onDestroy() }
    }
    LaunchedEffect(map, prefs.map, dark, server, prefs.map3d, if (prefs.map == MapStyle.PLAN || prefs.map == MapStyle.COLOR || prefs.map.carto) "" else s.land) { val m = map ?: return@LaunchedEffect; val g = withContext(Dispatchers.IO) { Tiles.ground(c, prefs.map, dark, server, s.land) }; style = null
        m.setStyle(Style.Builder().fromJson(g.json)) { x -> runCatching { dress(c, x, g.night, g.vector, g.font); if (!prefs.map3d) x.getLayer("bati3d")?.setProperties(visibility(Property.NONE)) }.onFailure { io.github.joynix28.around.system.Crash.note(it) }; style = x } }

    // Le pays sous nos yeux. Vu de trop loin, on n'en change pas : une frontière à l'écran ne doit pas faire clignoter la carte.
    LaunchedEffect(map) { snapshotFlow { s.seen }.collectLatest { v -> if (v == null || v.zoom < 6.5) return@collectLatest; delay(500); withContext(Dispatchers.Default) { Lands.at(v.centre) }?.let { s.land = it } } }

    // Le réseau : pâle dès qu'un trajet est montré, réduit à une ligne quand on la regarde.
    LaunchedEffect(style, s.line, s.shape, prefs.mapLines) { val x = style ?: return@LaunchedEffect; if (!prefs.mapLines && s.line == null) { x.put("reseau", NONE); return@LaunchedEffect }; val l = s.line; val own = s.shape; val j = withContext(Dispatchers.Default) { if (l != null && own.isNotEmpty()) set(own.map { feature(path(it), "color" to css(l.color, night)) }) else if (l != null && Book[l.id] == null) NONE else network(l?.id, night) }; x.put("reseau", j) }
    LaunchedEffect(style, s.journey == null, s.line) { val x = style ?: return@LaunchedEffect; val o = if (s.journey != null) 0.16f else if (s.line != null) 1f else 0.9f; val k = if (s.line != null) 1.9f else 1f; fun wide(a: Float, b: Float, d: Float, e: Float) = interpolate(linear(), zoom(), stop(9, a * k), stop(12, b * k), stop(15, d * k), stop(18, e * k))
        x.getLayer("reseau")?.setProperties(lineOpacity(o), lineWidth(wide(0.9f, 2.3f, 4.6f, 7.5f))); x.getLayer("reseau-b")?.setProperties(lineWidth(wide(1.6f, 4f, 7.5f, 11f)), lineColor(if (s.line != null && !night) "#1E2D42" else if (night) "#0C1219" else "#FFFFFF")); x.getLayer("reseau-b")?.setProperties(lineOpacity(if (s.journey != null) 0f else 0.9f)); for (n in listOf("gares", "gares-point", "arrets", "ailleurs", "ailleurs-point")) x.getLayer(n)?.setProperties(visibility(if (s.journey != null && n != "gares") Property.NONE else Property.VISIBLE)) }
    // Les bouts du trajet portent déjà leur nom : la gare du même nom, juste à côté, ne le répète pas.
    LaunchedEffect(style, s.journey) { val x = style ?: return@LaunchedEffect; val j = s.journey; val same = if (j == null) emptyList() else withContext(Dispatchers.Default) { val i = Graph.open.stops; j.rides.flatMap { listOf(it.from, it.to) }.flatMap { e -> i.near(e.pt, 400.0, 8).map { it.first }.filter { Words.alike(it.name, e.name) > 0.6 }.map { it.zone } }.distinct() }
        for (n in listOf("gares", "gares-point")) { val f = if (same.isEmpty()) literal(true) else not(`in`(get("id"), literal(same.toTypedArray()))); when (val l = x.getLayer(n)) { is SymbolLayer -> l.setFilter(f); is CircleLayer -> l.setFilter(f) } } }
    // En guidage, la carte ne montre que le chemin : les commerces s'effacent.
    LaunchedEffect(style, s.cue == null) { val x = style ?: return@LaunchedEffect; for (n in listOf("lieu0", "lieu1", "lieu2")) x.getLayer(n)?.setProperties(visibility(if (s.cue != null) Property.NONE else Property.VISIBLE)) }
    // Les arrêts de ce que l'on voit, avec leurs lignes.
    LaunchedEffect(style, s.line) { val x = style ?: return@LaunchedEffect; val only = s.line
        val rail = withContext(Dispatchers.Default) { val i = Graph.open.stops; (if (only != null) i.on(only) else i.rows.filter { i.isRail(it) }).map { r -> val l = i.lines(r).filter { it.mode.rail || it.mode == Mode.CABLE || it.mode == Mode.FUNI || it.id == only?.id }.filter { !Book.regional(it) }.sortedByDescending { it.id == only?.id }; Triple(r, l, "g:" + l.joinToString(",") { it.id }) }.filter { it.second.isNotEmpty() } }
        x.put("gares", withContext(Dispatchers.Default) { set(rail.map { (r, l, k) -> feature(point(Pt(r.lat.toDouble(), r.lon.toDouble())), "id" to r.zone, "name" to r.name, "icon" to k, "rank" to -l.size) }) })
        if (only != null) { x.put("arrets", NONE); return@LaunchedEffect }
        snapshotFlow { s.seen }.collectLatest { v -> if (v == null || v.zoom < 14.6) return@collectLatest
            x.put("arrets", withContext(Dispatchers.Default) { val i = Graph.open.stops; set(i.rows.filter { it.lat in v.a.lat - 0.004..v.b.lat + 0.004 && it.lon in v.a.lon - 0.004..v.b.lon + 0.004 && !i.isRail(it) }.take(260).map { r -> val l = i.lines(r); feature(point(Pt(r.lat.toDouble(), r.lon.toDouble())), "id" to r.zone, "name" to r.name, "icon" to "a:" + l.take(4).joinToString(",") { it.id }, "rank" to 10 - l.size) }) }) } }
    // Ailleurs en France : les gares sont dans le téléphone, les arrêts de bus, de tram et de métro se demandent.
    LaunchedEffect(style, s.line, s.stops) { val x = style ?: return@LaunchedEffect
        fun show(l: List<Place>) { s.others = l; x.put("ailleurs", set(l.map { p -> feature(point(p.pt), "id" to p.key, "name" to p.name, "icon" to "m:" + p.modes.ifEmpty { listOf(Mode.BUS) }.joinToString(",") { it.name }, "rail" to (if (p.modes.any { it.heavy }) 1 else 0), "rank" to -(p.modes.firstOrNull()?.let { 20 - it.ordinal } ?: 0)) })) }
        if (s.line != null) { show(s.stops); return@LaunchedEffect }
        snapshotFlow { s.seen }.collectLatest { v -> if (v == null || v.zoom < 8.4) { if (s.others.isNotEmpty()) show(emptyList()); return@collectLatest }
            val stations = withContext(Dispatchers.Default) { Graph.open.stations.inside(v.a, v.b, if (v.zoom < 11) 90 else 40) }; val idf = withContext(Dispatchers.Default) { Graph.open.stops.near(v.centre, 3_000.0, 1).isNotEmpty() }
            if (v.zoom < 14.2 || idf) { show(stations); return@collectLatest }
            if (s.others.isEmpty()) show(stations); delay(260); attempt { Open.stops(v.a, v.b) }.onSuccess { l -> show(l.take(400) + stations.filter { a -> l.none { it.modes.any { m -> m.heavy } && Geo.meters(it.pt, a.pt) < 500 } }) } } }
    LaunchedEffect(style, s.journey, s.cue?.leg, s.cue?.along?.let { (it / 12).toInt() }) { val x = style ?: return@LaunchedEffect; val j = s.journey; if (j == null) { x.put("trajet", NONE); return@LaunchedEffect }; val q = s.cue
        x.put("trajet", withContext(Dispatchers.Default) { set(j.legs.flatMapIndexed { i, l -> val p = l.path.ifEmpty { if (l.ride) l.calls.map { it.pt }.ifEmpty { listOf(l.from.pt, l.to.pt) } else listOf(l.from.pt, l.to.pt) }; val w = if (l.ride) 0 else 1; val col = css(l.line?.color ?: 0, night); val past = q != null && i < q.leg
            if (q != null && i == q.leg && !l.ride && q.along > 5) { val t = Track(p); listOf(feature(path(t.slice(0.0, q.along)), "walk" to w, "color" to col, "past" to 1), feature(path(t.slice(q.along, t.length)), "walk" to w, "color" to col, "past" to 0)) } else listOf(feature(path(p), "walk" to w, "color" to col, "past" to if (past) 1 else 0)) }) }) }
    // Ses arrêts et ses plaques ne changent pas à chaque pas.
    LaunchedEffect(style, s.journey) { val x = style ?: return@LaunchedEffect; val j = s.journey; if (j == null) { for (n in listOf("etapes", "plaques")) x.put(n, NONE); return@LaunchedEffect }
        val (stops, plates) = withContext(Dispatchers.Default) { val rides = j.legs.withIndex().filter { it.value.ride }
            set(rides.flatMap { (i, l) -> val n = l.calls.lastIndex; l.calls.mapIndexed { k, y -> val end = k == 0 || k == n; feature(point(y.pt), "color" to css(l.line!!.color, night), "end" to (if (end) 1 else 0), "name" to (if (end) y.name else ""), "rank" to i) } }) to
                set(rides.mapNotNull { (_, l) -> val t = Track(l.path.ifEmpty { l.calls.map { it.pt } }); if (t.pts.size < 2) null else feature(point(t.at(t.length / 2)), "icon" to name(l.line!!)) }) }
        x.put("etapes", stops); x.put("plaques", plates) }
    // Des centaines de véhicules, plusieurs fois par seconde : écrits à côté, et l'image d'après remplace celle qui n'a pas eu le temps de partir.
    LaunchedEffect(style) { val x = style ?: return@LaunchedEffect; snapshotFlow { s.vehicles to s.chosen }.conflate().collect { (l, one) -> x.put("vehicules", withContext(Dispatchers.Default) { set(l.map { v -> dot(v, v.pt, v.heading, if (one != null) { if (v.id == one) 1.0 else 0.35 } else if (v.live) 1.0 else 0.7) }) }) } }
    // Celui que l'on suit glisse, et la carte avec lui. Une image sur deux suffit à l'œil, et ménage la batterie ; à l'arrêt, plus rien ne se redessine.
    val still by remember(s) { derivedStateOf { s.ride == null } }
    LaunchedEffect(style, map, still) { val x = style ?: return@LaunchedEffect; val m = map ?: return@LaunchedEffect; if (still) { x.put("suivi", NONE); return@LaunchedEffect }
        var last = 0L; var eye: Eye? = null; var drawn: Triple<String, Pt, Double>? = null
        while (true) withFrameMillis { t -> val r = s.ride; if (r == null || style !== x || t - last < 28) return@withFrameMillis; val dt = if (last == 0L) 0L else t - last; last = t; val now = System.currentTimeMillis(); val p = r.pt(now); val cap = r.heading(now)
            if (drawn?.let { (id, q, h) -> id == r.a.id && Geo.meters(p, q) < 0.04 && Geo.turn(h, cap) < 0.5 } != true) { drawn = Triple(r.a.id, p, cap); x.put("suivi", set(listOf(dot(r.a, p, cap, 1.0)))) }
            if (r.zoom == null || s.free || view.height == 0) { eye = null; return@withFrameMillis }
            val want = Eye(p, r.zoom, if (r.aboard) cap else 0.0, if (r.aboard) 58.0 else 0.0, listOf(s.left.toDouble(), s.top.coerceAtMost((view.height * 0.3f).toInt()).toDouble(), 0.0, s.bottom.coerceAtMost((view.height * 0.72f).toInt()).toDouble()))
            val old = eye ?: Eye.of(m.cameraPosition); val new = if (old == null || old.far(want)) want else old.near(want, 1 - Math.exp(-dt / 140.0)); if (eye == null || !new.same(eye!!)) runCatching { m.moveCamera(CameraUpdateFactory.newCameraPosition(new.camera)) }; eye = new } }
    LaunchedEffect(style, s.docks) { val x = style ?: return@LaunchedEffect; x.put("velos", set(s.docks.map { d -> feature(point(Pt(d.lat, d.lon)), "icon" to "k:${d.bikes}") })) }
    // Nous : d'une position à l'autre sans saut, comme on marche. En guidage, une flèche dans le sens où l'on va.
    val shown = remember { arrayOfNulls<Pt>(1) }
    LaunchedEffect(style, s.me, s.cue?.here, s.cue == null) { val x = style ?: return@LaunchedEffect; val f = s.me; if (f == null) { x.put("moi", NONE); x.put("cercle", NONE); shown[0] = null; return@LaunchedEffect }
        x.put("cercle", if (f.accuracy < 18) NONE else set(listOf(feature(circle(f.pt, f.accuracy.toDouble())))))
        val to = s.cue?.takeIf { it.located && !it.off }?.here ?: f.pt; val from = shown[0]?.takeIf { Geo.meters(it, to) in 0.4..400.0 }; val n = if (from == null || prefs.calm) 1 else 20
        for (i in 1..n) { val t = i / n.toDouble(); val p = if (from == null) to else Pt(from.lat + (to.lat - from.lat) * t, from.lon + (to.lon - from.lon) * t); shown[0] = p; val q = s.cue; val nav = q != null && q.phase != Phase.DONE; val moving = (s.me?.speed ?: 0f) > 0.8f; val cap = (if (nav && moving) s.me?.course ?: q?.heading?.toFloat() else null) ?: s.heading ?: if (nav) q?.heading?.toFloat() else null
            x.put("moi", set(listOf(if (cap == null) feature(point(p), "nav" to 0) else feature(point(p), "cap" to cap.toInt(), "nav" to if (nav) 1 else 0)))); if (i < n) delay(48) } }
    LaunchedEffect(style, s.heading?.let { (it / 3).toInt() }) { val x = style ?: return@LaunchedEffect; val p = shown[0] ?: return@LaunchedEffect; val h = s.heading ?: return@LaunchedEffect; if (s.cue != null && (s.me?.speed ?: 0f) > 0.8f) return@LaunchedEffect; x.put("moi", set(listOf(feature(point(p), "cap" to h.toInt(), "nav" to if (s.cue != null) 1 else 0)))) }
    // Le prochain virage : vingt mètres avant, vingt mètres après, une pointe au bout.
    val bend = s.cue?.let { q -> if (q.phase == Phase.WALK && !q.off && q.turn != null && q.turn != Turn.STRAIGHT && q.turn != Turn.ARRIVE) q.leg to (q.along + q.turnIn).let { (it / 4).toInt() * 4 } else null }
    LaunchedEffect(style, bend, s.journey) { val x = style ?: return@LaunchedEffect; val l = bend?.let { s.journey?.legs?.getOrNull(it.first) }; if (bend == null || l == null || l.path.size < 2) { x.put("virage", NONE); x.put("pointe", NONE); return@LaunchedEffect }
        val w = Track(l.path).bend(bend.second.toDouble()); val t = Track(w); if (t.length < 12) { x.put("virage", NONE); x.put("pointe", NONE) } else { x.put("virage", set(listOf(feature(path(w))))); x.put("pointe", set(listOf(feature(point(w.last()), "cap" to Geo.bearing(t.at((t.length - 7).coerceAtLeast(0.0)), w.last()).toInt())))) } }
    LaunchedEffect(style, s.pin, s.journey == null) { val x = style ?: return@LaunchedEffect; val j = s.journey; x.put("but", set(listOfNotNull(s.pin?.let { feature(point(it.pt), "icon" to "lieu") }, j?.legs?.last()?.to?.let { feature(point(it.pt), "icon" to "but") }))) }

    LaunchedEffect(map, s.aim, s.bottom, s.top, s.left) { val m = map ?: return@LaunchedEffect; val a = s.aim ?: return@LaunchedEffect; if (s.free || s.ride?.zoom != null) return@LaunchedEffect; repeat(25) { if (view.width == 0) delay(40) }; val d = c.resources.displayMetrics.density; val tiny = io.github.joynix28.around.guide.Small.on; val e = ((if (tiny) 17 else 46) * d).toInt(); val h = view.height; val bottom = s.bottom.coerceAtMost((h * if (tiny) 0.2f else 0.72f).toInt()); val top = s.top.coerceAtMost((h * if (tiny) 0.55f else 0.3f).toInt())
        runCatching {
            val u = if (a.points.size == 1 || a.points.all { Geo.meters(it, a.points[0]) < 40 }) CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(a.points[0].lat, a.points[0].lon)).zoom(a.zoom).bearing(a.up ?: 0.0).tilt(a.tilt).padding(s.left.toDouble(), top.toDouble(), 0.0, bottom.toDouble()).build())
            else { m.moveCamera(CameraUpdateFactory.paddingTo(0.0, 0.0, 0.0, 0.0)); CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().apply { a.points.forEach { include(LatLng(it.lat, it.lon)) } }.build(), 0.0, 0.0, s.left + e, top + e, e, bottom + e) }
            if (a.quick) m.moveCamera(u) else m.animateCamera(u, if (a.up != null) 900 else 650)
        }.onFailure { io.github.joynix28.around.system.Crash.note(it) } }
    // Dans la petite fenêtre, il n'y a la place que du chemin : les crédits restent sur la grande.
    val tiny = io.github.joynix28.around.guide.Small.on
    LaunchedEffect(map, s.top, s.bar, s.left, s.note, tiny) { val d = c.resources.displayMetrics.density; map?.uiSettings?.run { isAttributionEnabled = !tiny; setAttributionMargins(s.left + (8 * d).toInt(), maxOf(s.top, s.bar) + s.note + (12 * d).toInt(), 0, 0) } }
    AndroidView({ view }, modifier.semantics { contentDescription = tr("Carte", "Map") })
}
