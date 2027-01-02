// SPDX-License-Identifier: MIT
package io.github.joynix28.around

import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.net.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** Les véhicules en direct ne se suivent qu'en France métropolitaine : jusqu'à la frontière, et pas au-delà. */
class FranceTest {
    private fun asset(n: String) = File("src/main/assets/$n").useLines { it.toList() }.asSequence()
    @Before fun tables() { Lang.forced = "fr"; Lands.read = { asset("monde/$it") } }
    @After fun clean() { Http.carrier = null; Http.forget() }

    @Test fun `les villes de metropole en sont, jusqu au bord`() {
        for ((n, p) in listOf("Paris" to Pt(48.8566, 2.3522), "Lille" to Pt(50.6365, 3.0706), "Tourcoing" to Pt(50.7167, 3.1686), "Strasbourg" to Pt(48.5850, 7.7350), "le pont du Rhin" to Pt(48.5731, 7.7912), "Saint-Louis" to Pt(47.5906, 7.5570), "Huningue" to Pt(47.5930, 7.5850), "Annemasse" to Pt(46.1995, 6.2367), "Évian, sa gare" to Pt(46.39791, 6.57746), "Évian, son port" to Pt(46.4010, 6.5900), "Menton" to Pt(43.7745, 7.4933), "Cap-d'Ail" to Pt(43.7227, 7.4012), "Beausoleil" to Pt(43.7425, 7.4230), "Hendaye" to Pt(43.3530, -1.7817), "Cerbère" to Pt(42.4430, 3.1630), "Forbach" to Pt(49.1890, 6.9010), "Givet" to Pt(50.1380, 4.8250), "Longwy" to Pt(49.5260, 5.7650), "Dunkerque" to Pt(51.0300, 2.3680), "Brest" to Pt(48.3881, -4.4799), "Le Havre" to Pt(49.4850, 0.1000), "Arcachon" to Pt(44.6610, -1.1710), "le Mont-Saint-Michel" to Pt(48.6360, -1.5110)))
            assertTrue(n, Lands.metropole(p)) }

    @Test fun `la Corse et les iles aussi, et la mer qui y mene`() {
        for ((n, p) in listOf("Ajaccio" to Pt(41.9276, 8.7400), "Bastia" to Pt(42.7028, 9.4486), "Bonifacio" to Pt(41.3874, 9.1593), "Ouessant" to Pt(48.4580, -5.0950), "Belle-Île" to Pt(47.3460, -3.1530), "Houat" to Pt(47.3910, -2.9600), "Hoëdic" to Pt(47.3400, -2.8770), "Sein" to Pt(48.0370, -4.8500), "Yeu" to Pt(46.7250, -2.3500), "Porquerolles" to Pt(43.0000, 6.2040), "Port-Cros" to Pt(43.0070, 6.3800), "entre Quiberon et Belle-Île" to Pt(47.4200, -3.1400), "l'estuaire de la Gironde" to Pt(45.5000, -0.9500)))
            assertTrue(n, Lands.metropole(p)) }

    @Test fun `les voisins n en sont pas, ni l outre-mer`() {
        for ((n, p) in listOf("Kehl" to Pt(48.5757, 7.8083), "Breisach" to Pt(48.0290, 7.5800), "Weil am Rhein" to Pt(47.5940, 7.6110), "Bâle" to Pt(47.5476, 7.5896), "Bâle, Saint-Jean" to Pt(47.5706, 7.5722), "Genève" to Pt(46.2102, 6.1424), "l'aéroport de Genève" to Pt(46.2310, 6.1090), "Lausanne" to Pt(46.5170, 6.6290), "Monaco" to Pt(43.7384, 7.4196), "Vintimille" to Pt(43.7922, 7.6094), "Bardonnèche" to Pt(45.0780, 6.7030), "Irun" to Pt(43.3390, -1.8000), "Portbou" to Pt(42.4250, 3.1580), "Puigcerdà" to Pt(42.4300, 1.9280), "Andorre" to Pt(42.5070, 1.5220), "Mouscron" to Pt(50.7416, 3.2287), "La Panne" to Pt(51.0980, 2.5930), "Luxembourg" to Pt(49.6000, 6.1340), "Sarrebruck" to Pt(49.2410, 6.9910), "Folkestone" to Pt(51.0810, 1.1690), "Jersey" to Pt(49.1860, -2.1080), "Guernesey" to Pt(49.4550, -2.5370),
            "Berlin" to Pt(52.5200, 13.4050), "Lisbonne" to Pt(38.7139, -9.1394), "Montréal" to Pt(45.5017, -73.5673), "Fort-de-France" to Pt(14.6037, -61.0672), "Saint-Denis de La Réunion" to Pt(-20.8820, 55.4500), "Cayenne" to Pt(4.9370, -52.3260), "nulle part" to Pt(0.0, 0.0)))
            assertFalse(n, Lands.metropole(p)) }

    /** Toutes les gares que l'application connaît : les contours ne doivent en oublier aucune. */
    @Test fun `chaque gare de France en est`() { val abroad = setOf("Monaco – Monte-Carlo"); val lost = asset("donnees/gares.tsv").filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }.filter { !Lands.metropole(Pt(it[2].toDouble(), it[3].toDouble())) }.map { it[1] }.toList()
        assertEquals(emptyList<String>(), lost.filter { it !in abroad }) }

    @Test fun `un cadre se reduit a ce qu il montre de la metropole`() {
        fun part(a: Pt, b: Pt) = Lands.mainland(Area(a, b))
        val near = part(Pt(48.80, 2.20), Pt(48.90, 2.40))!!; assertEquals("tout entier en France, rien ne change", listOf(48.80, 48.90, 2.20, 2.40), listOf(near.low.lat, near.high.lat, near.low.lon, near.high.lon))
        assertNull("Berlin", part(Pt(52.4, 13.2), Pt(52.6, 13.6))); assertNull("Genève, sans la frontière", part(Pt(46.20, 6.135), Pt(46.215, 6.15))); assertNull("l'Espagne", part(Pt(39.0, -6.0), Pt(41.0, -1.0))); assertNotNull("une île, au milieu de la mer", part(Pt(47.33, -2.90), Pt(47.35, -2.86)))
        val all = part(Pt(35.0, -12.0), Pt(60.0, 20.0))!!; assertTrue("l'Europe entière : la France seule", all.low.lat > 40.5 && all.high.lat < 52 && all.low.lon > -6 && all.high.lon < 10.5)
        assertNotNull("Strasbourg et Kehl", part(Pt(48.56, 7.77), Pt(48.59, 7.84))) }

    // --- De part et d'autre du Rhin

    private val t0 = 1_800_000_000_000L; private val west = Pt(48.5731, 7.7800); private val east = Pt(48.5757, 7.8083); private val tram = Line("fr-strasbourg_D", "D", Mode.BUS, 0xFF00A651.toInt(), -1, "CTS")
    private fun hop(id: String, a: Pt, b: Pt, start: Int = 0, end: Int = 100) = Open.Hop(id, tram, Track(listOf(a, b)), t0 + start * 1000L, t0 + end * 1000L, Call("A", a.lat, a.lon), Call("B", b.lat, b.lon), 0)
    private fun Fleet.seen(s: Int) = at(t0 + s * 1000L).map { it.id }

    @Test fun `un tram s efface a la frontiere, dans les deux sens`() {
        val out = Fleet(listOf(hop("x", west, east))); assertEquals(listOf("x"), out.seen(10)); assertEquals("trois cents mètres après le pont", emptyList<String>(), out.seen(99)); assertEquals("arrivé à Kehl, il n'y attend pas sur la carte", emptyList<String>(), out.seen(110))
        val back = Fleet(listOf(hop("y", east, west))); assertEquals(emptyList<String>(), back.seen(1)); assertEquals("avant de partir non plus", emptyList<String>(), back.seen(-10)); assertEquals(listOf("y"), back.seen(90)); assertEquals(listOf("y"), back.seen(110))
        assertNull(out.one("x", t0 + 99_000)); assertEquals("x", out.one("x", t0 + 10_000)!!.id); assertNull(out.one("z", t0 + 10_000)) }

    @Test fun `ce qui ne roule qu a l etranger n existe pas`() { val berlin = Pt(52.52, 13.40); val f = Fleet(listOf(hop("b", berlin, Geo.move(berlin, 90.0, 900.0)), hop("k", east, Geo.move(east, 90.0, 900.0)), hop("s", west, Geo.move(west, 270.0, 900.0)))); for (s in listOf(-10, 0, 50, 99, 120)) assertEquals("$s s", listOf("s"), f.seen(s)) }

    @Test fun `une ligne se suit si elle passe par la France`() { fun c(p: Pt) = Call("", p.lat, p.lon)
        assertTrue(mainland(listOf(c(east), c(west)))); assertFalse(mainland(listOf(c(east), c(Pt(52.52, 13.40))))); assertFalse(mainland(emptyList())) }

    // --- Ce que l'on demande au service

    private fun repo() = Repo(OpenData { asset("donnees/$it") }, { emptyList() }, null)
    private val asked = java.util.Collections.synchronizedList(ArrayList<Pair<Pt, Pt>>())
    private fun listen() { asked.clear(); Http.carrier = { u, _, _ -> val q = java.net.URLDecoder.decode(u, "UTF-8"); fun pt(k: String) = q.substringAfter("$k=").substringBefore('&').split(',').let { Pt(it[0].toDouble(), it[1].toDouble()) }
        if ("/map/trips" in q) asked += pt("min") to pt("max"); 200 to "[]" } }

    @Test fun `hors de France on ne demande rien, a la frontiere que notre cote`() = runBlocking { listen(); val r = repo()
        r.fleet(Pt(52.40, 13.20), Pt(52.60, 13.60), 13.0); r.fleet(Pt(39.0, -6.0), Pt(41.0, -1.0), 8.0); assertEquals("Berlin, Madrid : aucune demande", 0, asked.size)
        r.fleet(Pt(35.0, -12.0), Pt(60.0, 20.0), 5.0); assertEquals(1, asked.size); assertTrue("de toute l'Europe, la France", asked[0].let { (a, b) -> a.lat > 40.5 && b.lat < 52 && a.lon > -6 && b.lon < 10.5 })
        r.trains("9576"); assertTrue(asked.last().let { (a, b) -> a.lat > 41 && b.lon < 10 }) }

    @Test fun `un petit geste sur la carte ne redemande rien`() = runBlocking { listen(); val r = repo(); val a = Pt(45.740, 4.820); val b = Pt(45.780, 4.880)
        val f = r.fleet(a, b, 14.0); assertEquals(1, asked.size); assertTrue("le cadre demandé déborde un peu", asked[0].first.lat < a.lat && asked[0].second.lon > b.lon)
        assertSame(f, r.fleet(Pt(45.743, 4.824), Pt(45.783, 4.884), 14.0)); assertEquals(1, asked.size)
        assertSame("la même finesse, vue d'un peu plus loin", f, r.fleet(a, b, 13.0)); r.fleet(Pt(45.840, 4.820), Pt(45.880, 4.880), 14.0); assertEquals("plus loin, oui", 2, asked.size); r.fleet(Pt(45.840, 4.820), Pt(45.880, 4.880), 16.0); assertEquals("de bien plus près aussi", 3, asked.size)
        assertFalse("trop vieux", f.covers(Area(a, b), Repo.depth(14.0), f.made + Fleet.FRESH + 1)); assertFalse("une horloge qui recule ne fige rien", f.covers(Area(a, b), Repo.depth(14.0), f.made - 5_000)) }

    // --- Celui que l'on suit glisse

    @Test fun `entre deux places il glisse, et tourne par le plus court`() { val a = Pt(48.86, 2.30); val b = Geo.move(a, 90.0, 20.0); fun v(p: Pt, h: Double) = Vehicle("x", tram, p, h, "", "", "", null, 0, emptyList())
        val r = Ride(v(a, 350.0), v(b, 20.0), t0, t0 + 1_000)
        assertEquals(a, r.pt(t0)); assertEquals(a, r.pt(t0 - 500)); assertEquals(10.0, Geo.meters(a, r.pt(t0 + 500)), 0.05); assertEquals(0.0, Geo.meters(b, r.pt(t0 + 1_000)), 0.001); assertEquals("au-delà, il attend la suite", 0.0, Geo.meters(b, r.pt(t0 + 9_000)), 0.001)
        assertEquals(350.0, r.heading(t0), 1e-9); assertEquals("par le nord", 5.0, r.heading(t0 + 500), 1e-9); assertEquals(20.0, r.heading(t0 + 1_000), 1e-9)
        var last = -1.0; for (ms in 0..1_000 step 33) { val m = Geo.meters(a, r.pt(t0 + ms)); assertTrue(m >= last); last = m } }

    // --- Ce qui vient d'ailleurs

    @Test fun `un lien geo mal forme n arrete rien`() {
        fun read(s: String) = GeoLink.read(s).let { Triple(it.pt, it.name, it.query) }
        assertEquals(Triple(Pt(48.8584, 2.2945), null, ""), read("48.8584,2.2945")); assertEquals(Triple(Pt(48.8584, 2.2945), "Tour Eiffel", "48.8584,2.2945(Tour Eiffel)"), read("0,0?q=48.8584,2.2945(Tour+Eiffel)")); assertEquals(Triple(null, null, "gare de Lyon"), read("0,0?q=gare%20de%20Lyon&z=12"))
        assertEquals("un pour cent tout seul n'est pas un code : le texte reste tel quel", "100%", read("0,0?q=100%").third); assertEquals("%zz", read("0,0?q=%zz").third)
        for (s in listOf("", "?", "?q=", "q=()", "999.9,2.35", "48.85,-181.2", "?q=-91.5,0.5", "0.0,0.0", "1e9.9,3")) assertNull(s, read(s).first); assertTrue(read("0,0?q=" + "a".repeat(9_000)).third.length <= 200) }

    @Test fun `une ligne se retrouve sous toutes ses ecritures`() { repo(); for (s in listOf("C01742", "1742", "line:IDFM:C01742", "STIF:Line::C01742:", "IDFM:C01742", "CC01742", "xC1C01742C")) assertEquals(s, "C01742", Book.id(s)); for (s in listOf("", "C", "C0174", "ligne A", "C01 42", null)) assertNull("$s", Book.id(s)); assertEquals("C00007", Book.id("7")); assertEquals("A", Book["STIF:Line::C01742:"]!!.name)
        val old = Regex("C\\d{5}"); for (l in Book.lines.take(400)) for (s in listOf(l.id, "fr-x_IDFM:${l.id}", "${l.id}:${l.id}")) assertEquals(old.find(s)!!.value, Book.id(s)) }

    @Test fun `les lignes lues a cote sont la des qu on les demande, et une table abimee se signale`() { val rows = asset("donnees/lignes.tsv").toList(); repo(); val all = Book.lines.map { it.id }
        Book.load(sequence { Thread.sleep(60); yieldAll(rows) }, early = true); assertEquals("celui qui les demande trop tôt attend", all, Book.lines.map { it.id }); assertEquals("1", Book["C01371"]!!.name)
        Book.load(sequence { Thread.sleep(20); error("abîmée") }, early = true); try { Book.lines; fail("rien ne l'a dit") } catch (e: IllegalStateException) { assertEquals("abîmée", e.message) } finally { repo() }; assertEquals(all, Book.lines.map { it.id }) }

    @Test fun `un nombre s ecrit pour la carte comme un format l ecrirait`() { val rnd = kotlin.random.Random(3); for (d in listOf(0.0, 1.0, -1.0, 2.352214, -0.000001, 0.0000004, -0.0000004, 0.1, 48.8566, -179.999999, 90.0, 9.9999995) + (0 until 20_000).map { rnd.nextDouble(-180.0, 180.0) }) { val s = Geo.six(d); assertEquals("$d", d, s.toDouble(), 5.1e-7); assertTrue(s, Regex("-?\\d{1,3}\\.\\d{6}").matches(s)) }; assertEquals("2.352214", Geo.six(2.352214)); assertEquals("0.000000", Geo.six(-0.0000004)); assertEquals("-0.000123", Geo.six(-0.000123)) }
}
