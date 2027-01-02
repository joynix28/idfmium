// SPDX-License-Identifier: MIT
package io.github.joynix28.around

import io.github.joynix28.around.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.random.Random

/** Un trajet simulé d'un bout à l'autre, avec un GPS imparfait. */
class GuidanceTest {
    @Before fun french() { Lang.forced = "fr" }
    private val t0 = 1_798_570_000_000L
    private val bus = Line("C01127", "96", Mode.BUS, 0xFF6ECA97.toInt(), 0xFF000000.toInt())
    private val a = Pt(48.86000, 2.34000); private val corner = Geo.move(a, 0.0, 200.0); private val stop = Geo.move(corner, 90.0, 150.0); private val mid = Geo.move(stop, 45.0, 700.0); private val off = Geo.move(mid, 45.0, 700.0); private val goal = Geo.move(off, 180.0, 120.0)
    private fun call(n: String, p: Pt, t: Long) = Call(n, p.lat, p.lon, arr = t, dep = t, arrPlan = t, depPlan = t)
    private fun trip(): Journey {
        val w = Leg(Mode.WALK, call("Maison", a, t0), call("Mairie", stop, t0 + 300_000), t0, t0 + 300_000, path = listOf(a, corner, stop), meters = 350, steps = listOf(Step(Turn.STRAIGHT, "Rue A", 200, 0), Step(Turn.RIGHT, "Rue B", 150, 200)))
        val s = t0 + 420_000; val e = s + 240_000
        val r = Leg(Mode.BUS, call("Mairie", stop, s), call("Gare", off, e), s, e, line = bus, toward = "Gare", calls = listOf(call("Mairie", stop, s), call("Milieu", mid, s + 120_000), call("Gare", off, e)), path = listOf(stop, mid, off))
        val z = Leg(Mode.WALK, call("Gare", off, e), call("Nation", goal, e + 110_000), e, e + 110_000, path = listOf(off, goal), meters = 120)
        return Journey(listOf(w, r, z), Source.PRIM, t0)
    }

    @Test fun `du depart a l arrivee avec un gps qui tremble`() {
        val g = Guidance(trip()); val s = Smoother(); val rnd = Random(4); var now = t0; val phases = ArrayList<Phase>(); val said = LinkedHashSet<String>()
        fun step(p: Pt, v: Float, acc: Float = 12f) { now += 1000; s.push(Fix(Geo.move(p, rnd.nextDouble() * 360, rnd.nextDouble() * acc * 0.7), acc, v, now))?.let(g::locate); val c = g.tick(now); if (phases.lastOrNull() != c.phase) phases += c.phase; c.say?.let { said += c.key } }
        val w = Track(listOf(a, corner, stop)); var m = 0.0; while (m < w.length) { step(w.at(m), 1.3f); m += 1.3 }
        repeat(40) { step(stop, 0f) }
        val r = Track(listOf(stop, mid, off)); m = 0.0; while (m < r.length) { step(r.at(m), 9f, 18f); m += 9 }; repeat(6) { step(off, 0.5f) }
        val z = Track(listOf(off, goal)); m = 0.0; while (m < z.length) { step(z.at(m), 1.3f); m += 1.3 }; repeat(5) { step(goal, 0f) }
        assertEquals(listOf(Phase.WALK, Phase.WAIT, Phase.RIDE, Phase.WALK, Phase.DONE), phases)
        assertTrue(said.toString(), said.containsAll(listOf("marche0", "tourne0-200", "ici0-200", "attente1a", "route1c", "marche2")))
    }

    @Test fun `sans position l horloge avance`() { val g = Guidance(trip()); assertEquals(Phase.WALK, g.tick(t0 + 5_000).phase); assertEquals(Phase.WAIT, g.tick(t0 + 380_000).phase); val r = g.tick(t0 + 470_000); assertEquals(Phase.RIDE, r.phase); assertEquals(2, r.hops); assertEquals(1, g.tick(t0 + 600_000).hops); assertEquals(Phase.WALK, g.tick(t0 + 690_000).phase); assertEquals(Phase.DONE, g.tick(t0 + 900_000).phase) }

    @Test fun `un saut du gps ne deplace pas le marcheur`() { val s = Smoother(); s.push(Fix(a, 8f, 1f, t0)); assertNull(s.push(Fix(Geo.move(a, 90.0, 3000.0), 20f, 1f, t0 + 1000))); assertNull(s.push(Fix(Geo.move(a, 200.0, 2500.0), 900f, null, t0 + 2000))); val b = s.push(Fix(Geo.move(a, 0.0, 2.0), 8f, 1f, t0 + 3000)); assertNotNull(b); assertTrue(Geo.meters(a, b!!.pt) < 4) }

    @Test fun `hors du chemin on le dit et un nouveau chemin repart de zero`() {
        val g = Guidance(trip()); for (i in 1..5) g.locate(Fix(Geo.move(a, 270.0, 60.0 + 5 * i), 10f, 1.3f, t0 + i * 1000L)); assertTrue(g.astray); assertTrue(g.tick(t0 + 6000).off)
        val here = Geo.move(a, 270.0, 85.0); g.reroute(Leg(Mode.WALK, call("Ici", here, t0), call("Mairie", stop, t0), t0, t0 + 300_000, path = listOf(here, stop), meters = 300)); assertFalse(g.astray); g.locate(Fix(here, 10f, 1f, t0 + 7000)); assertFalse(g.tick(t0 + 7000).off)
    }

    @Test fun `reste a l arret apres le depart le bus est rate le suivant decale la suite`() {
        val g = Guidance(with(trip(), 1) { it.copy(live = true) }); g.next(); assertEquals(1, g.leg); val s = trip().legs[1].start
        g.locate(Fix(stop, 10f, 0f, s + 90_000)); assertTrue(g.missed)
        g.retake(Departure(bus, "Gare", s + 600_000, s + 600_000, true)); assertFalse(g.missed); assertEquals(s + 600_000, g.journey.legs[1].start); assertEquals(trip().end + 600_000, g.journey.end)
    }

    @Test fun `la personne peut toujours passer a la suite`() { val g = Guidance(trip()); g.next(); assertEquals(Phase.WAIT, g.tick(t0).phase); g.next(); assertEquals(Phase.RIDE, g.tick(t0).phase); g.back(); assertEquals(Phase.WAIT, g.tick(t0).phase); g.next(); g.next(); g.next(); assertTrue(g.done) }

    @Test fun `le reseau se tait tant que le gps repond`() { val g = Gate(); assertTrue(g.lets(Fix(a, 900f, null, t0, rough = true))); assertTrue(g.lets(Fix(a, 8f, 1f, t0 + 1_000)))
        assertFalse(g.lets(Fix(a, 20f, null, t0 + 2_500, rough = true))); assertFalse("trop vague face au GPS", g.lets(Fix(a, 90f, null, t0 + 6_000, rough = true))); assertTrue(g.lets(Fix(a, 40f, null, t0 + 6_000, rough = true))); assertTrue("le GPS est muet depuis longtemps", g.lets(Fix(a, 900f, null, t0 + 30_000, rough = true))) }

    @Test fun `la consigne annonce aussi la suite`() { val g = Guidance(trip()); g.next(); val w = g.tick(t0); assertEquals(Phase.WAIT, w.phase); assertTrue(w.after!!.text, w.after!!.text.startsWith("Puis descendez à")); g.next(); assertNotNull(g.tick(t0).after) }

    @Test fun `dans le mauvais vehicule on le sait`() { val g = Guidance(trip()); g.next(); g.next(); repeat(5) { i -> g.locate(Fix(Geo.move(a, 180.0, 4_000.0 + 300 * i), 12f, 14f, t0 + i * 1_000L)) }; assertTrue(g.strayed) }

    private fun with(j: Journey, i: Int, f: (Leg) -> Leg) = j.copy(legs = j.legs.mapIndexed { k, l -> if (k == i) f(l) else l })

    @Test fun `une heure seulement prevue ne fait pas dire que le bus est parti`() {
        val j = with(trip(), 1) { it.copy(live = false) }; val s = j.legs[1].start; val g = Guidance(j); g.next()
        g.locate(Fix(stop, 10f, 0f, s + 90_000)); assertFalse(g.missed); assertFalse(g.overdue); assertNull(g.trouble(g.tick(s + 90_000)))
        g.locate(Fix(stop, 10f, 0f, s + 300_000)); assertFalse(g.missed); assertTrue(g.overdue); val q = g.tick(s + 300_000); assertNotNull(g.trouble(q)); assertFalse("personne ne sait s'il est passé : on propose, on n'impose pas", g.dead(q, s + 300_000))
    }

    @Test fun `en direct un bus parti sans nous se remplace tout seul`() {
        val j = with(trip(), 1) { it.copy(live = true) }; val s = j.legs[1].start; val g = Guidance(j); g.next(); g.locate(Fix(stop, 10f, 0f, s + 90_000)); assertTrue(g.missed); assertTrue(g.dead(g.tick(s + 90_000), s + 90_000)); assertSame(g.journey.legs[1], g.culprit)
    }

    @Test fun `une correspondance perdue de peu se propose perdue de loin se remplace`() {
        val metro = Line("m", "1", Mode.METRO, 0, -1); val b = trip().legs[1]; fun next(gap: Long) = trip().let { t -> t.copy(legs = listOf(t.legs[0], b.copy(live = true), Leg(Mode.METRO, b.to, b.to.copy(name = "Fin"), b.end - gap, b.end - gap + 600_000, line = metro))) }
        val near = Guidance(next(60_000)); near.next(); near.next(); val q = near.tick(b.start + 60_000); assertNotNull(near.trouble(q)); assertFalse(near.dead(q, b.start + 60_000)); assertEquals("c'est le métro que l'on manque, pas le bus où l'on est", "1", near.culprit!!.line!!.name)
        val lost = Guidance(next(300_000)); lost.next(); lost.next(); assertTrue(lost.dead(lost.tick(b.start + 60_000), b.start + 60_000))
        val fine = Guidance(next(-120_000)); fine.next(); fine.next(); assertNull(fine.trouble(fine.tick(b.start + 60_000)))
    }

    @Test fun `le vehicule attendu se suit d arret en arret`() {
        fun call(n: String, m: Int, d: Double) = Geo.move(stop, 200.0, d).let { Call(n, it.lat, it.lon, arr = t0 + m * 60_000L, dep = t0 + m * 60_000L + 20_000, arrPlan = t0 + m * 60_000L, depPlan = t0 + m * 60_000L + 20_000) }
        val calls = listOf(call("Dépôt", 0, 3_000.0), call("École", 5, 2_000.0), call("Poste", 8, 1_000.0), call("Arrêt", 10, 0.0), call("Après", 13, 4_000.0)); val leg = trip().legs[1].copy(from = calls[3], start = t0 + 620_000, planStart = t0 + 620_000)
        val c = Coming.of(leg, "x", calls, true)!!; assertEquals(4, c.calls.size)
        assertTrue(c.parked(t0)); assertTrue(c.words(t0)!!, "Dépôt" in c.words(t0)!!); val at = t0 + 6 * 60_000L; assertEquals(2, c.away(at)); assertEquals("École", c.past(at)!!.name); assertEquals("À 2 arrêts d'ici, après École", c.words(at)); assertEquals("À 2 arrêts du vôtre, après École", c.words(at, false)); assertTrue(c.place(at) > 1.0 && c.place(at) < 2.0)
        assertEquals("Prochain arrêt : le vôtre", c.words(t0 + 9 * 60_000L)); assertNull("passé : on n'en dit plus rien", c.words(t0 + 11 * 60_000L)); assertNull("jamais d'après une heure seulement prévue", Coming.of(leg, "x", calls, false)!!.words(at)); assertNull("cet arrêt n'est pas le nôtre", Coming.of(leg.copy(from = call("Ailleurs", 10, 9_000.0)), "x", calls, true))
    }

    // --- Quand le GPS se tait

    @Test fun `le gps se tait a la porte de la station, le guidage entre quand meme`() {
        val g = Guidance(trip()); var now = t0; val w = Track(listOf(a, corner, stop)); var m = 0.0; while (m < 290) { now += 1_000; g.locate(Fix(w.at(m), 10f, 1.3f, now)); g.tick(now); m += 1.3 }
        assertEquals(Phase.WALK, g.tick(now + 40_000).phase); assertEquals("soixante mètres au même pas, et un peu de marge", Phase.WAIT, g.tick(now + 95_000).phase)
        val s = trip().legs[1].start; assertEquals(Phase.RIDE, g.tick(s + 40_000).phase); assertEquals("une marche commencée sous terre suit l'horaire", Phase.WALK, g.tick(trip().legs[1].end + 25_000).phase); assertEquals(Phase.DONE, g.tick(trip().end + 40_000).phase)
    }

    @Test fun `loin du but, sans position, il marche encore`() { val g = Guidance(trip()); g.locate(Fix(a, 10f, 1.2f, t0 + 1_000)); assertEquals(Phase.WALK, g.tick(t0 + 200_000).phase); g.locate(Fix(a, 900f, null, t0 + 230_000)); assertEquals("une position vague ne remet pas le compteur à zéro", Phase.WAIT, g.tick(t0 + 380_000).phase) }

    @Test fun `cru arrive a l arret alors qu il marche encore, on y revient`() { val late = Geo.move(a, 0.0, 30.0)
        for (at in listOf(390_000L, 460_000L)) { val g = Guidance(trip()); g.locate(Fix(a, 10f, 1.2f, t0 + 1_000)); val q = g.tick(t0 + at); assertEquals(if (at < 440_000) Phase.WAIT else Phase.RIDE, q.phase); g.locate(Fix(late, 10f, 1.2f, t0 + at + 1_000)); assertEquals(0, g.leg); assertFalse(g.aboard); assertEquals(Phase.WALK, g.tick(t0 + at + 1_000).phase) }
        val sure = Guidance(trip()); sure.next(); sure.tick(t0); sure.locate(Fix(late, 10f, 1.2f, t0 + 1_000)); assertEquals("dit par la personne, on la croit", 1, sure.leg) }

    private fun far(): Journey = with(trip(), 1) { l -> val s = l.start; l.copy(calls = listOf(call("Mairie", stop, s), call("Milieu", mid, s + 120_000), call("Gare", off, s + 1_320_000)), to = call("Gare", off, s + 1_320_000), end = s + 1_320_000, planEnd = s + 1_320_000) }

    @Test fun `apres vingt minutes sans arret, la descente se redit avant d arriver`() { val j = far(); val s = j.legs[1].start; fun aboard() = Guidance(j).also { it.next(); it.next() }
        val g = aboard(); assertEquals("route1c", g.tick(s + 130_000).key); assertEquals("route1c", g.tick(s + 1_200_000).key); val q = g.tick(s + 1_250_000); assertEquals("route1d", q.key); assertTrue(q.say!!, q.say!!.startsWith("Préparez-vous à descendre, Gare")); assertEquals(1, q.hops)
        val p = aboard(); val t = Track(listOf(stop, mid, off)); p.locate(Fix(t.at(900.0), 15f, 12f, s + 600_000)); assertEquals("la position compte plus que l'heure", "route1c", p.tick(s + 600_000).key); p.locate(Fix(t.at(1_358.0), 15f, 12f, s + 900_000)); assertEquals("route1d", p.tick(s + 900_000).key)
        val short = Guidance(trip()).also { it.next(); it.next() }; assertEquals("deux minutes : une fois suffit", "route1c", short.tick(trip().legs[1].end - 20_000).key) }

    @Test fun `a l etranger, l heure dite est celle de la-bas`() { val j = with(trip(), 1) { it.copy(from = it.from.copy(clock = "Europe/Lisbon")) }; val here = Guidance(trip()).tick(t0 + 1_000).say!!; val there = Guidance(j).tick(t0 + 1_000).say!!; assertTrue(here, "19 h 53" in here); assertTrue(there, "18 h 53" in there) }

    @Test fun `un trajet refait en route garde le vehicule ou l on est`() { val t = trip(); val j = t.copy(kept = 1, legs = t.legs.drop(1)); val g = Guidance(j); g.next(); assertTrue(g.aboard); assertEquals(Phase.RIDE, g.tick(j.legs[0].start + 30_000).phase) }
}
