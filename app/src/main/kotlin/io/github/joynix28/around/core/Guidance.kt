// SPDX-License-Identifier: MIT
package io.github.joynix28.around.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Une position du téléphone. @param speed en mètres par seconde, si le téléphone la connaît. @param rough donnée par les bornes Wi-Fi et les antennes, pas par le GPS. @param course vers où l'on se déplace, en degrés, si le téléphone le sait. */
class Fix(val pt: Pt, val accuracy: Float, val speed: Float?, val at: Long, val rough: Boolean = false, val course: Float? = null)

/**
 * Trie les sources. Le réseau répond vite, mais vague, et parfois à cent mètres de là : il ne parle que si le
 * GPS se tait depuis trois secondes, et jamais pour dire beaucoup moins bien que lui.
 */
class Gate(private val quiet: Long = 3_000) {
    private var sharp = 0L; private var good = 60f
    fun lets(f: Fix): Boolean {
        if (!f.rough) { if (f.accuracy <= 60) { sharp = f.at; good = f.accuracy }; return true }
        val since = f.at - sharp
        return since > quiet && (since > 20_000 || f.accuracy < good * 3 + 30)
    }
}

/** Ce que l'on sait de la position, dit simplement. */
enum class Gps { GOOD, WEAK, LOST, OFF, DENIED }

/**
 * Nettoie les positions brutes. Le téléphone en donne parfois une vieille, une très vague, ou une qui saute
 * à l'autre bout de la ville : elles ne doivent jamais déplacer le marcheur.
 */
class Smoother {
    private var last: Fix? = null; private var variance = 0.0; private var doubt: Fix? = null; private var doubts = 0

    fun push(f: Fix): Fix? {
        val p = last
        if (p == null || f.at - p.at > 60_000) { if (f.accuracy > 250) return null; last = f; variance = f.accuracy.toDouble() * f.accuracy; doubts = 0; return f }
        if (f.at < p.at) return null
        // Une position vague n'efface pas une position précise et récente.
        if (f.accuracy > 80 && p.accuracy < 40 && f.at - p.at < 15_000) return null
        val dt = max(0.2, (f.at - p.at) / 1000.0); val d = Geo.meters(p.pt, f.pt); val reach = max(f.accuracy, p.accuracy) + dt * max(12.0, (f.speed ?: 0f) * 1.8)
        if (d > reach) {
            // Un saut ne compte que si plusieurs positions de suite sont d'accord entre elles.
            val q = doubt; doubts = if (q != null && Geo.meters(q.pt, f.pt) < 40 + f.accuracy) doubts + 1 else 1; doubt = f
            if (doubts < 3) return null
            last = f; variance = f.accuracy.toDouble() * f.accuracy; doubts = 0; return f
        }
        doubts = 0
        // Filtre de Kalman à une dimension : on bouge d'autant plus que la mesure est sûre.
        val drift = max(1.4, (f.speed ?: 1.4f).toDouble()); variance += dt * drift * drift; val r = max(3.0, f.accuracy.toDouble()).let { it * it }; val k = variance / (variance + r); variance *= 1 - k
        val pt = Pt(p.pt.lat + (f.pt.lat - p.pt.lat) * k, p.pt.lon + (f.pt.lon - p.pt.lon) * k)
        return Fix(pt, f.accuracy, f.speed, f.at, f.rough, f.course).also { last = it }
    }
    fun reset() { last = null; doubts = 0 }
}

enum class Phase { SOON, WALK, WAIT, RIDE, DONE }

/** Ce qui vient après la consigne du moment. */
class After(val text: String, val turn: Turn? = null, val line: Line? = null, val exit: Boolean = false)

/**
 * Ce qu'il faut savoir maintenant.
 * @param say une phrase, dite une seule fois par [key].
 * @param margin minutes d'avance sur le prochain véhicule ; négatif, il partira sans nous.
 */
class Cue(
    val leg: Int, val phase: Phase, val title: String, val text: String, val turn: Turn? = null, val turnIn: Int = 0, val street: String = "", val nextStop: Call? = null, val hops: Int = 0, val until: Long = 0, val arrive: Long = 0,
    val metersLeft: Int = 0, val progress: Float = 0f, val here: Pt? = null, val heading: Double? = null, val along: Double = 0.0, val off: Boolean = false, val margin: Int? = null, val say: String? = null, val key: String = "", val located: Boolean = false,
    val after: After? = null,
)

/**
 * Le guidage. Il démarre toujours, avec ou sans position, avec ou sans réseau : la position l'avance quand
 * elle est sûre, l'horloge prend le relais sous terre, et la personne peut toujours passer à la suite.
 */
class Guidance(start: Journey, private val pace: Pace = Pace.NORMAL) {
    var journey: Journey = start; private set
    var leg = 0; private set
    private var riding = false
    private var along = 0.0; private var off = 0; private var lost = 0; private var fix: Fix? = null; private var moved = false; private var tracks = HashMap<Int, Track>()
    private var stayed = 0L
    /** La dernière position sûre. */ private var good: Fix? = null
    /** Cette étape a commencé à l'estime, sans position : la première qui dit le contraire ramène à la marche. */ private var guessed = false
    private val marks = HashMap<Int, DoubleArray>()
    /** Quand on demande un nouveau chemin à pied : trop loin du tracé depuis plusieurs positions. */
    val astray get() = off >= 3
    /** Dans un véhicule qui ne va pas où l'on croit. */
    val strayed get() = lost >= 4
    /** Toujours à l'arrêt alors que le véhicule est parti, et c'est sûr : son heure de départ est en direct. */
    var missed = false; private set
    /** Toujours à l'arrêt, bien après une heure seulement prévue : en retard ou déjà passé, personne ne le sait. */
    var overdue = false; private set
    /** Assis dans un véhicule. */
    val aboard get() = riding
    val done get() = leg > journey.legs.lastIndex
    private val now0 get() = journey.legs.getOrNull(leg)

    private fun track(i: Int) = tracks.getOrPut(i) { Track(journey.legs[i].path.ifEmpty { listOf(journey.legs[i].from.pt, journey.legs[i].to.pt) }) }

    /** Où sont les arrêts de cette étape le long de son tracé. Ils ne bougent pas : comptés une fois, et non chaque seconde. */
    private fun marks(i: Int, calls: List<Call>): DoubleArray { marks[i]?.takeIf { it.size == calls.size }?.let { return it }; val t = track(i); var from = 0.0; return DoubleArray(calls.size) { k -> if (k > 0) t.snap(calls[k].pt, from)?.let { from = it.along }; from }.also { marks[i] = it } }

    private fun go(i: Int) { leg = i; along = 0.0; off = 0; lost = 0; riding = false; missed = false; overdue = false; stayed = 0; guessed = false }

    /** « Je suis dedans », « Je suis descendu », « J'y suis » : la personne sait mieux que la machine. */
    fun next() { val l = now0 ?: return; if (l.ride && !riding) { riding = true; along = 0.0; missed = false; overdue = false } else go(leg + 1) }
    fun back() { val l = now0; if (l != null && l.ride && riding) { riding = false; along = 0.0 } else if (leg > 0) { go(leg - 1); if (journey.legs[leg].ride) riding = true } }

    /** Les mêmes véhicules à de nouvelles heures. */
    fun update(j: Journey) { if (j.legs.size == journey.legs.size) { journey = j; marks.clear() } }

    /** Un nouveau chemin pour la marche en cours. */
    fun reroute(walk: Leg) {
        val l = now0 ?: return; if (l.ride) return
        val legs = journey.legs.toMutableList(); legs[leg] = walk.copy(to = l.to, from = walk.from.copy(name = l.from.name)); journey = journey.copy(legs = legs); tracks.remove(leg); along = 0.0; off = 0
    }

    /** Un autre départ de la même ligne : tout ce qui suit se décale. */
    fun retake(d: Departure) {
        val l = now0 ?: return; if (!l.ride) return
        val shift = d.time - l.start; val legs = journey.legs.toMutableList()
        for (i in leg until legs.size) { val x = legs[i]; legs[i] = x.copy(start = x.start + shift, end = x.end + shift, planStart = if (i == leg) d.plan ?: d.time else x.planStart + shift, planEnd = x.planEnd + shift, live = if (i == leg) d.live else x.live && i == leg, cancelled = false, from = x.from.copy(dep = x.from.dep?.plus(shift), depPlan = x.from.depPlan?.plus(shift), platform = if (i == leg) d.platform else x.from.platform), to = x.to.copy(arr = x.to.arr?.plus(shift), arrPlan = x.to.arrPlan?.plus(shift)), calls = x.calls.map { it.later(shift) }) }
        journey = journey.copy(legs = legs); missed = false; overdue = false
    }

    fun locate(f: Fix) {
        fix = f; if (f.accuracy < 200) good = f; val l = now0 ?: return; val t = track(leg); val slack = max(28.0, min(f.accuracy.toDouble(), 70.0))
        if (!l.ride) {
            val near = Geo.meters(f.pt, l.to.pt); val close = t.snap(f.pt, along - 25, along + 140); val any = t.snap(f.pt)
            when {
                close != null && close.off <= slack -> { if (close.along > along + 8) moved = true; along = max(along - 15, close.along); off = 0 }
                any != null && any.off <= slack * 0.8 -> { along = any.along; off = 0; moved = true }
                f.accuracy <= 50 && (any?.off ?: 0.0) > 38 -> off++
            }
            // Arrivé au bout de la marche : tout près du but, ou au bout du tracé.
            if (near < max(20.0, min(f.accuracy.toDouble(), 40.0)) || off == 0 && t.length - along < 14 && f.accuracy < 40) go(leg + 1)
            else skip(f)
            return
        }
        val s = t.snap(f.pt) ?: return; val fast = (f.speed ?: 0f) > 4.2f; val from = Geo.meters(f.pt, l.from.pt)
        // On le croyait arrivé à l'arrêt, sans position pour le savoir : il marche encore.
        if (guessed && !fast && f.accuracy <= 50 && from > 200 && s.along < 130) { go(leg - 1); locate(f); return }
        if (!riding) {
            if (s.off < 160 && s.along > 130 && (fast || s.along > 350)) { riding = true; along = s.along; missed = false; overdue = false }
            else if (from < 130 && !fast) { if (stayed == 0L) stayed = f.at; missed = l.live && f.at > l.start + 80_000; overdue = !l.live && f.at > l.start + 240_000 } else if (from > 130) stayed = 0
            return
        }
        if (s.off > 450 && f.accuracy < 80) lost++ else if (s.off < 280) lost = 0
        if (s.off < 280 && f.accuracy < 200) { along = max(along - 120, s.along); if (Geo.meters(f.pt, l.to.pt) < max(75.0, min(f.accuracy.toDouble(), 120.0)) && !fast || t.length - along < 30) go(leg + 1) }
    }

    /** En avance sur le programme : on est déjà au pied d'une étape suivante. */
    private fun skip(f: Fix) { for (i in leg + 1..min(leg + 2, journey.legs.lastIndex)) { val l = journey.legs[i]; if (l.ride && Geo.meters(f.pt, l.from.pt) < 30 && f.accuracy < 40) { go(i); return } } }

    private fun fresh(now: Long) = fix?.let { now - it.at < 45_000 && it.accuracy < 200 } == true

    /**
     * Le GPS se tait presque toujours en entrant dans une station, et dans les couloirs d'une correspondance : le guidage ne reste pas à la
     * porte. Sans aucune position depuis le début de cette marche, l'horaire la mène ; sinon, elle a continué au même pas.
     */
    private fun walked(l: Leg, now: Long): Boolean { val f = good; if (f == null || f.at < l.start) return now > l.end + 30_000; val quiet = (now - f.at) / 1_000.0; return quiet > 45 && quiet > (track(leg).length - along) / pace.ms + 30 }

    fun tick(now: Long): Cue {
        // Sans position, l'horloge fait avancer.
        var guard = 0
        while (!done && guard++ < 12) { val l = journey.legs[leg]; if (fresh(now) || abs(now - l.end) > 6 * 3_600_000L && now < l.end) break; if (l.ride && !riding && now > l.start + 25_000) { riding = true; along = 0.0; continue }; if (l.ride && riding && now > l.end + 20_000) { go(leg + 1); continue }; if (!l.ride && walked(l, now)) { go(leg + 1); guessed = good != null && now0?.ride == true; continue }; break }
        val j = journey; val end = j.end; val whole = (j.end - j.start).coerceAtLeast(1)
        if (done) return Cue(j.legs.lastIndex, Phase.DONE, tr("Vous êtes arrivé", "You have arrived"), j.legs.last().to.name, arrive = end, progress = 1f, here = fix?.pt, say = tr("Vous êtes arrivé.", "You have arrived."), key = "fin", located = fresh(now))
        val l = j.legs[leg]; val here = fix?.pt; val known = fresh(now)
        return if (!l.ride) walk(l, now, end, whole, known) else if (riding) ride(l, now, end, whole, known) else wait(l, now, end, whole, here, known)
    }

    private fun share(l: Leg, part: Double, whole: Long) = ((l.start - journey.start + (l.end - l.start) * part) / whole).toFloat().coerceIn(0f, 1f)

    private fun walk(l: Leg, now: Long, end: Long, whole: Long, known: Boolean): Cue {
        val t = track(leg); val left = (t.length - along).coerceAtLeast(0.0); val next = journey.legs.getOrNull(leg + 1)?.takeIf { it.ride }; val goal = now + (left / pace.ms * 1000).toLong()
        val margin = next?.let { ((it.start - goal) / 60_000.0).let { m -> kotlin.math.floor(m).toInt() } }; val then = next?.let { tr("puis ", "then ") + it.line!!.words() + tr(" à ", " at ") + it.leaves }.orEmpty()
        val arrive = if (next == null) goal else end; val prog = share(l, if (t.length > 0) along / t.length else 0.0, whole)
        if (leg == 0 && !moved && now < l.start - 100_000) return Cue(leg, Phase.SOON, tr("Partez à ", "Leave at ") + l.leaves, Geo.words(l.meters) + tr(" à pied jusqu'à ", " on foot to ") + l.to.name + if (then.isEmpty()) "" else ", $then", until = l.start, arrive = arrive, metersLeft = left.toInt(), here = fix?.pt, margin = margin, key = "avant", located = known, after = next?.let { After(tr("Puis ", "Then ") + it.line!!.words() + tr(" à ", " at ") + it.leaves, line = it.line) })
        val step = l.steps.filter { it.turn != Turn.STRAIGHT && it.turn != Turn.ARRIVE }.firstOrNull { it.at > along + 3 }; val street = l.steps.lastOrNull { it.at <= along + 3 }?.street.orEmpty()
        val d = step?.let { (it.at - along).toInt() }; val goalText = if (next == null) l.to.name else l.to.name
        val second = step?.let { s -> l.steps.firstOrNull { it.turn != Turn.STRAIGHT && it.turn != Turn.ARRIVE && it.at > s.at + 3 && !(it.turn == s.turn && (it.turn == Turn.STAIRS || it.turn == Turn.LIFT)) } }
        val after = when { step != null && second != null -> After(tr("Puis ", "Then ") + way(second.turn) + if (second.street.isEmpty()) "" else ", ${second.street}", second.turn); next != null -> After(tr("Puis ", "Then ") + next.line!!.words() + tr(" à ", " at ") + next.leaves, line = next.line); step != null -> After(tr("Puis vous y êtes", "Then you are there"), Turn.ARRIVE); else -> null }
        // Deux virages collés s'annoncent ensemble : le second viendrait trop tard.
        val chain = if (step != null && second != null && second.at - step.at < 45) tr(" Puis ", " Then ") + way(second.turn) + "." else ""
        val say = when { off >= 3 -> null; d != null && d <= 14 -> verb(step.turn) + (if (step.street.isEmpty()) "." else ", ${step.street}.") + chain; d != null && d <= 45 -> tr("Dans ${d / 10 * 10} mètres, ", "In ${d / 10 * 10} metres, ") + verb(step.turn).replaceFirstChar { it.lowercase() } + (if (step.street.isEmpty()) "." else ", ${step.street}.") + chain; left < 40 -> tr("Vous arrivez à ", "You are reaching ") + goalText + "."; else -> tr("Marchez jusqu'à ", "Walk to ") + goalText + "." + (next?.let { " " + Words.cap(it.line!!.words()) + tr(" à ", " at ") + spoken(it.start, it.from.clock) + "." } ?: "") }
        val key = when { d != null && d <= 14 -> "ici$leg-${step.at}"; d != null && d <= 45 -> "tourne$leg-${step.at}"; left < 40 -> "bout$leg"; else -> "marche$leg" }
        return Cue(leg, Phase.WALK, if (d != null) verb(step.turn) else tr("Tout droit jusqu'à ", "Straight on to ") + goalText, if (d != null) step.street.ifEmpty { tr("vers ", "towards ") + goalText } else street, step?.turn ?: Turn.STRAIGHT, d ?: left.toInt(), step?.street.orEmpty(), until = goal, arrive = arrive, metersLeft = left.toInt(), progress = prog,
            here = if (off == 0 && known) t.at(along) else fix?.pt, heading = t.heading(along), along = along, off = astray, margin = margin, say = say, key = key, located = known, after = after)
    }

    private fun spoken(t: Long, clock: String? = null) = java.time.Instant.ofEpochMilli(t).atZone(Times.zone(clock)).let { if (!Lang.french) "%d %02d".format(it.hour, it.minute) else "${it.hour} h ${if (it.minute == 0) "" else "%02d".format(it.minute)}" }

    private fun wait(l: Leg, now: Long, end: Long, whole: Long, here: Pt?, known: Boolean): Cue {
        val m = Times.left(l.start, now); val place = listOfNotNull(l.from.platform?.let { quay(l.line, it) }, l.board?.let { tr("montez ", "board ") + it.words() })
        val line = Words.cap(l.line!!.words()); val soon = when { l.cancelled -> tr("supprimé", "cancelled"); m <= 0 -> tr("maintenant", "now"); m < 60 -> tr("dans $m min", "in $m min"); else -> tr("à ", "at ") + l.leaves }
        val word = when { m <= 0 -> tr("maintenant", "now"); m == 1 -> tr("dans une minute", "in one minute"); m < 60 -> tr("dans $m minutes", "in $m minutes"); else -> tr("à ", "at ") + spoken(l.start, l.from.clock) }
        return Cue(leg, Phase.WAIT, "$line $soon", tr("Direction ", "Towards ") + l.toward + if (place.isEmpty()) "" else " · " + Words.cap(place.joinToString(", ")), nextStop = l.to, hops = l.hops, until = l.start, arrive = end, progress = share(l, 0.0, whole), here = here, margin = m,
            say = if (l.cancelled) "$line, ${tr("supprimé", "cancelled")}." else if (m <= 1) "$line ${tr("arrive", "is coming")}. ${Words.cap(place.joinToString(", "))}" else "$line, ${tr("direction", "towards")} ${l.toward}, $word. ${Words.cap(place.joinToString(", "))}", key = "attente$leg" + if (l.cancelled) "x" else if (m <= 1) "b" else "a", located = known, after = After(tr("Puis descendez à ", "Then get off at ") + l.to.name + " · " + if (l.hops > 1) tr("${l.hops} arrêts", "${l.hops} stops") else tr("1 arrêt", "1 stop")))
    }

    private fun ride(l: Leg, now: Long, end: Long, whole: Long, known: Boolean): Cue {
        val calls = l.calls.ifEmpty { listOf(l.from, l.to) }; val t = track(leg); val last = calls.lastIndex
        val byTime = calls.indexOfFirst { (it.arr ?: it.dep ?: Long.MAX_VALUE) > now }.let { if (it < 1) if (now >= l.end) last else 1 else it }
        val marks = marks(leg, calls); val byPlace = if (known && along > 0) (1..last).firstOrNull { marks[it] > along + 45 } ?: last else null
        val n = byPlace ?: byTime; val left = last - n + 1; val next = journey.legs.drop(leg + 1).firstOrNull { it.ride }; val stop = l.to.name
        val then = next?.let { tr("Correspondance ", "Change to ") + it.line!!.words() } ?: l.exit?.let { tr("Sortie ", "Exit ") + it.words() }
        val part = if (byPlace != null && t.length > 0) along / t.length else ((now - l.start).toDouble() / (l.end - l.start).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        // Un dernier tronçon de vingt minutes : la consigne, donnée en quittant l'arrêt d'avant, se redit juste avant d'arriver.
        val span = l.end - (calls.getOrNull(last - 1)?.let { it.dep ?: it.arr } ?: l.start); val gap = if (last > 0) marks[last] - marks[last - 1] else 0.0
        val soon = left <= 1 && span >= 240_000 && (if (byPlace != null && gap > 0) (marks[last] - along) / gap * span else (l.end - now).toDouble()) < 80_000
        val title = when { left <= 1 -> tr("Descendez au prochain arrêt", "Get off at the next stop"); else -> tr("Descendez dans $left arrêts", "Get off in $left stops") }
        val say = when { left <= 1 -> (if (soon) tr("Préparez-vous à descendre, $stop.", "Get ready to get off, $stop.") else tr("Descendez au prochain arrêt, $stop.", "Get off at the next stop, $stop.")) + (then?.let { " $it." } ?: ""); left == 2 -> tr("Descendez dans deux arrêts, à $stop.", "Get off in two stops, at $stop."); else -> tr("Descendez à $stop, dans $left arrêts.", "Get off at $stop, in $left stops.") }
        return Cue(leg, Phase.RIDE, title, "$stop · ${l.reaches}", nextStop = calls[n], hops = left, until = l.end, arrive = end, progress = share(l, part, whole), here = if (known) fix?.pt else t.at(t.length * part), heading = t.heading(t.length * part), along = along, say = say, key = "route$leg" + if (soon) "d" else if (left <= 1) "c" else if (left == 2) "b" else "a", located = known,
            after = next?.let { After(tr("Puis ", "Then ") + it.line!!.words() + tr(" vers ", " towards ") + it.toward, line = it.line) } ?: l.exit?.let { After(tr("Puis sortie ", "Then exit ") + it.words(), exit = true) } ?: journey.legs.getOrNull(leg + 1)?.takeIf { !it.ride && it.meters > 30 }?.let { After(tr("Puis ", "Then ") + Geo.words(it.meters) + tr(" à pied", " on foot"), Turn.STRAIGHT) })
    }

    // --- Quand le trajet ne tient plus

    private val rest get() = journey.legs.drop(leg)

    /** Pourquoi le trajet en cours ne tient plus ; null : tout va bien. */
    fun trouble(q: Cue): String? = when {
        done -> null; missed -> tr("Il est parti sans vous", "It left without you"); strayed -> tr("Vous n'êtes plus sur le trajet prévu", "You are no longer on the planned trip"); overdue -> tr("Il devrait déjà être passé", "It should have come by now")
        rest.any { it.ride && it.cancelled } -> tr("Un véhicule est supprimé", "A vehicle is cancelled"); lost() != null -> tr("Les retards font manquer une correspondance", "Delays break a connection")
        q.phase == Phase.WALK && q.margin != null && q.margin < -1 && q.located -> tr("Vous arriverez après son départ", "You will get there after it leaves"); else -> null
    }
    /** La première correspondance que les retards rendent impossible, et de combien. */
    private fun lost(): Pair<Leg, Long>? = rest.zipWithNext().firstOrNull { (a, b) -> b.ride && a.end > b.start + 30_000 }?.let { (a, b) -> b to a.end - b.start }

    /** Plus aucun doute, et en direct : ce trajet ne peut plus aboutir. Alors seulement, on peut en changer sans demander. */
    fun dead(q: Cue, now: Long): Boolean { if (done || strayed) return false; if (rest.any { it.ride && it.cancelled }) return true
        val next = rest.drop(if (riding) 1 else 0).firstOrNull { it.ride }; if (missed || q.phase == Phase.WALK && q.located && next != null && next.start < now - 45_000) return next?.live == true
        return rest.zipWithNext().any { (a, b) -> b.ride && (a.live || b.live) && a.end > b.start + 150_000 } }

    /** Le véhicule par qui le trajet ne tient plus : aucune autre proposition ne doit le reprendre. */
    val culprit: Leg? get() { if (!missed) { rest.firstOrNull { it.ride && it.cancelled }?.let { return it }; lost()?.let { return it.first } }; return rest.drop(if (riding) 1 else 0).firstOrNull { it.ride } }

    companion object {
        fun verb(t: Turn) = when (t) { Turn.LEFT -> tr("Tournez à gauche", "Turn left"); Turn.RIGHT -> tr("Tournez à droite", "Turn right"); Turn.SLIGHT_LEFT -> tr("Prenez à gauche", "Bear left"); Turn.SLIGHT_RIGHT -> tr("Prenez à droite", "Bear right"); Turn.UTURN -> tr("Faites demi-tour", "Turn around"); Turn.STAIRS -> tr("Prenez l'escalier", "Take the stairs"); Turn.LIFT -> tr("Prenez l'ascenseur", "Take the lift"); Turn.ARRIVE -> tr("Vous y êtes", "You are there"); Turn.STRAIGHT -> tr("Tout droit", "Straight on") }

        /** La même chose, au milieu d'une phrase. */
        fun way(t: Turn) = when (t) { Turn.LEFT -> tr("à gauche", "left"); Turn.RIGHT -> tr("à droite", "right"); Turn.SLIGHT_LEFT -> tr("légèrement à gauche", "slightly left"); Turn.SLIGHT_RIGHT -> tr("légèrement à droite", "slightly right"); Turn.UTURN -> tr("demi-tour", "turn around"); Turn.STAIRS -> tr("l'escalier", "the stairs"); Turn.LIFT -> tr("l'ascenseur", "the lift"); Turn.ARRIVE -> tr("vous y êtes", "you are there"); Turn.STRAIGHT -> tr("tout droit", "straight on") }

        /** Ce qui a assez changé pour être dit. */
        fun news(old: Journey, new: Journey, from: Int, now: Long): String? {
            for (i in from until min(old.legs.size, new.legs.size)) {
                val a = old.legs[i]; val b = new.legs[i]; if (!b.ride || b.end < now) continue; val n = Words.cap(b.line!!.words())
                // Pourquoi, quand le réseau le dit : « Panne de signalisation entre Agen et Toulouse. »
                val why = b.alerts.firstOrNull { it.level == Level.DISTURBED && it.id.startsWith("sncf:") }?.title?.substringAfter(": ", "")?.takeIf { it.isNotEmpty() }?.let { " " + Words.cap(it) + "." }.orEmpty()
                if (b.cancelled && !a.cancelled) return tr("$n de ${Times.hm(b.planStart, b.from.clock)} supprimé.", "$n at ${Times.hm(b.planStart, b.from.clock)} is cancelled.") + why
                if (b.start > now && abs(b.start - a.start) >= 120_000) return tr("$n part à ${b.leaves} au lieu de ${a.leaves}.", "$n now leaves at ${b.leaves}, not ${a.leaves}.") + why
                if (b.start > now && a.from.platform != null && b.from.platform != null && a.from.platform != b.from.platform) return tr("Changement de quai : ", "Platform change: ") + b.line.words() + ", " + quay(b.line, b.from.platform) + "."
            }
            return if (new.broken && !old.broken) tr("Les retards font manquer une correspondance.", "Delays break a connection.") else null
        }
    }
}
