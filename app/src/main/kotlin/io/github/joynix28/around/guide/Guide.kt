// SPDX-License-Identifier: MIT
package io.github.joynix28.around.guide

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.Option
import io.github.joynix28.around.data.Rank
import io.github.joynix28.around.data.place
import io.github.joynix28.around.net.Places
import io.github.joynix28.around.net.Prim
import io.github.joynix28.around.net.attempt
import io.github.joynix28.around.net.say
import io.github.joynix28.around.notify.Notices
import io.github.joynix28.around.system.Buzz
import io.github.joynix28.around.system.Talk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Le trajet en cours. Démarre toujours : sans position il suit les horaires, sans réseau il suit le dernier
 * horaire connu, sans autorisation de notification il vit dans l'application.
 */
object Guide {
    /** @param checked la dernière vérification des horaires. @param trouble pourquoi elle a échoué. @param better un autre trajet, cherché tout seul quand celui-ci ne tient plus, ou qui fait gagner du temps. @param coming le véhicule attendu, en route vers nous. @param changed le trajet vient de changer tout seul. */
    class State(val journey: Journey, val cue: Cue, val checked: Long, val missed: Boolean, val others: List<Departure>, val vehicles: List<Vehicle>, val news: String?, val trouble: String?, val fix: Fix?, val gps: Gps = Gps.LOST, val better: Better? = null, val coming: Coming? = null, val changed: Changed? = null)
    /** @param why ce qui ne va plus avec le trajet en cours. @param busy la recherche est en route. @param quick rien ne cloche, celui-ci arrive seulement plus tôt. */
    class Better(val why: String, val journey: Journey?, val busy: Boolean, val quick: Boolean = false)
    /** @param before le guidage d'avant, là où il en était : on peut y revenir. */
    class Changed(val why: String, val before: Guidance, val at: Long)

    private val state_ = MutableStateFlow<State?>(null); val state: StateFlow<State?> = state_
    val on get() = state_.value != null
    private var g: Guidance? = null; private var job: Job? = null; private var goal: Place? = null; private var wishes = Wishes()
    private var checked = 0L; private var others = emptyList<Departure>(); private var vehicles = emptyList<Vehicle>(); private var news: String? = null; private var newsAt = 0L; private var trouble: String? = null
    private var doneAt = 0L; private var fix: Fix? = null; private var said = HashSet<String>(); private var routed = 0L; private var walked = HashSet<Int>(); private var better: Better? = null; private var sought = 0L; private var off = false; private var offAt = 0L
    private var routes = emptyList<Prim.Run>(); private var coming: Coming? = null; private var changed: Changed? = null; /** On est revenu à ce trajet-là exprès : il ne change plus tout seul. */ private var stuck: Guidance? = null; /** Les trajets plus rapides déjà proposés. */ private var offered = HashSet<String>(); /** Tant que la dernière notification dit encore vrai. */ private var warned: (() -> Boolean)? = null
    /** L'écran montre le guidage : la carte demande alors les véhicules. */
    @Volatile var watched = false
    private val talk by lazy { Talk(Graph.app) }
    private val prefs get() = Graph.store.prefs.value

    fun start(j: Journey, to: Place?, w: Wishes) {
        close(); goal = to ?: j.legs.last().to.let { Place(it.name, it.town, it.lat, it.lon, if (it.zone != null) Kind.STOP else Kind.ADDRESS, it.zone?.let { z -> "IDFM:$z" }) }; wishes = w
        g = Guidance(j, w.pace).also { if (j.kept > 0) it.next() }; checked = j.made; Graph.store.ongoing(j); tick()
        job = Graph.scope.launch {
            // Le GPS travaille quand on marche ; assis ou à l'arrêt, il se repose entre deux mesures.
            launch { state.map { pace(it?.cue?.phase) }.distinctUntilChanged().collectLatest { every -> while (isActive) { if (Graph.where.allowed) Graph.where.follow(every).collect { fix = it; g?.locate(it); tick() }; delay(3_000) } } }
            launch { while (isActive) { tick(); delay(1_000) } }
            launch { while (isActive) { refresh(); delay(pause()) } }
            launch { while (isActive) { runs(); delay((if (watched) 25_000L else 45_000L) * if (scarce("prim:estimated-timetable")) 3 else 1) } }
            launch { while (isActive) { if (watched && routes.isNotEmpty()) place(); delay(2_000) } }
            launch { while (isActive) { delay(240_000); quicker() } }
        }
        anchor()
    }
    private fun pace(p: Phase?) = when (p) { Phase.RIDE -> 2_500L; Phase.WAIT -> 4_000L; Phase.SOON -> 8_000L; Phase.DONE -> 30_000L; else -> 1_200L }
    /** Pose le guidage au premier plan ; à refaire quand la position vient d'être autorisée, pour qu'elle suive écran éteint. */
    fun anchor() { runCatching { ContextCompat.startForegroundService(Graph.app, Intent(Graph.app, GuideService::class.java)) } }
    /** Reprend un trajet qu'une fermeture avait coupé. */
    fun resume(): Boolean { if (on) return true; val j = Graph.store.ongoing() ?: return false; if (j.end < System.currentTimeMillis() - 600_000) { Graph.store.ongoing(null); return false }; start(j, null, Graph.store.mine.value.wishes); return true }

    private fun blank() { others = emptyList(); vehicles = emptyList(); routes = emptyList(); coming = null; trouble = null; said.clear(); walked.clear(); routed = 0; better = null }
    private fun close() { job?.cancel(); job = null; g = null; blank(); news = null; fix = null; sought = 0; changed = null; stuck = null; offered.clear(); talk.hush(); state_.value = null }
    fun stop() { close(); talk.close(); Graph.store.ongoing(null); runCatching { Graph.app.stopService(Intent(Graph.app, GuideService::class.java)) }; Notices.clearGuide(Graph.app) }

    /** Passe à un autre trajet sans rien couper : la voix, la position et la notification continuent. */
    private fun swap(x: Guidance) { blank(); g = x; checked = x.journey.made; sought = System.currentTimeMillis(); fix?.takeIf { System.currentTimeMillis() - it.at < 20_000 }?.let(x::locate); Graph.store.ongoing(x.journey); tick(); Graph.scope.launch { refresh(); runs() } }
    private fun begin(j: Journey) = Guidance(j, wishes.pace).also { if (j.kept > 0) it.next() }
    /** La personne choisit cet autre trajet. */
    fun follow(j: Journey) { changed = null; swap(begin(j)) }
    /** Le trajet a changé tout seul, et la personne préfère le premier : on y revient, et l'on n'y touche plus. */
    fun undo() { val c = changed ?: return; changed = null; stuck = c.before; swap(c.before) }
    /** « Non merci » : le bandeau s'efface. */
    fun dismiss() { better = null; changed = null; sought = System.currentTimeMillis(); tick() }

    fun next() { g?.next(); said.clear(); tick(); Graph.scope.launch { refresh(); runs() } }
    fun back() { g?.back(); said.clear(); tick() }
    fun take(d: Departure) { g?.retake(d); coming = null; tick(); Graph.scope.launch { refresh(); runs() } }
    fun hush() = talk.hush()
    fun voice() { val on = !prefs.voice; Graph.store.set { it.copy(voice = on) }; if (!on) hush() }
    fun speakers(done: (List<Talk.Speaker>) -> Unit) = talk.speakers(done)
    /** Une phrase d'essai, pour entendre la voix. */
    fun sample() = talk.say(tr("Dans 80 mètres, tournez à droite. Puis métro 1, direction Château de Vincennes.", "In 80 metres, turn right. Then metro 1, towards Château de Vincennes."))
    /** Cherche tout de suite un nouveau chemin à pied, puis un autre trajet s'il le faut. */
    fun again() { routed = 0; sought = 0; val x = g ?: return; val l = x.journey.legs.getOrNull(x.leg); if (l != null && !l.ride) walk(x, true) else seek(x, tr("Recherche depuis ici", "Searching from here"), true) }

    /** Il ne reste plus beaucoup de demandes pour aujourd'hui. */
    private fun scarce(what: String) = (io.github.joynix28.around.net.Http.left(what) ?: 999) < 150
    /** Moins souvent quand rien ne presse : la clé a un nombre de demandes limité par jour. */
    private fun pause(): Long { val s = state_.value ?: return 30_000; val short = scarce("prim:stop-monitoring"); return (when (s.cue.phase) { Phase.WAIT -> if (s.cue.until - System.currentTimeMillis() < 600_000) 22_000L else 40_000L; Phase.RIDE -> 45_000L; Phase.DONE -> 600_000L; else -> 35_000L }) * if (short) 3 else 1 }

    private suspend fun refresh() {
        val x = g ?: return; val now = System.currentTimeMillis(); if (x.done) return
        val before = x.journey
        val r = attempt { Graph.repo.renew(before) }
        r.onSuccess { j -> if (x !== g) return; if (j.made > before.made) { checked = now; trouble = null; Guidance.news(before, j, x.leg, now)?.let(::announce); x.update(j); Graph.store.ongoing(j) } else if (Graph.repo.prim.ready && before.rides.any { it.start in now - 120_000..now + 4_500_000 && it.from.zone != null }) trouble = tr("Dernière vérification des horaires : ${Times.ago(checked, now)}", "Times last checked ${Times.ago(checked, now)}") }.onFailure { trouble = it.say }
        val l = x.journey.legs.drop(x.leg).firstOrNull { it.ride }
        others = if (l == null) emptyList() else Graph.repo.others(l, now - 20_000, 4) ?: others
        tick()
    }

    /** Le véhicule attendu, arrêt par arrêt, partout où il se suit ; et, si l'écran est regardé, les autres de sa ligne. */
    private suspend fun runs() { val x = g ?: return; if (x.done) return; val now = System.currentTimeMillis()
        val l = (if (x.aboard) x.journey.legs.getOrNull(x.leg) else x.journey.legs.drop(x.leg).firstOrNull { it.ride }) ?: return
        val mine = if (l.start - now > 1_500_000 || !watched && state_.value?.cue?.phase != Phase.WAIT) null else attempt { Graph.repo.coming(l) }.getOrNull()
        val all = if (watched && l.line!!.id.startsWith("C") && Graph.repo.prim.ready) attempt { Graph.repo.runs(l.line.id) }.getOrDefault(emptyList()) else emptyList(); if (x !== g) return
        coming = if (x.aboard) null else mine?.second; routes = all + listOfNotNull(mine?.first?.takeIf { m -> m.live && all.none { it.id == m.id } }); place() }
    /** Leurs places sur la carte, en France métropolitaine ; ailleurs, le guidage dit toujours où en est le nôtre, arrêt par arrêt. */
    private suspend fun place() { val l = routes; val now = System.currentTimeMillis(); val v = withContext(Dispatchers.Default) { Graph.repo.place(l, now).filter { Lands.metropole(it.pt) } }; if (l === routes) { vehicles = v; tick() } }

    /** Le dit aussi dans une notification, qui part dès que [still] cesse d'être vrai. */
    private fun warn(text: String, still: () -> Boolean) { warned = still; Notices.news(Graph.app, text) }
    private fun step() = g?.let { it.leg to it.aboard }
    /** Une heure ou une voie qui change : cela compte jusqu'à l'étape suivante, à pied, sur le quai ou à bord. */
    private fun announce(text: String) { val at = step(); news = text; newsAt = System.currentTimeMillis(); warn(text) { step() == at }; if (prefs.voice) talk.say(text); if (prefs.buzz) Buzz.play(Graph.app, Buzz.Kind.WARN) }

    private fun gps(now: Long): Gps { val f = fix; if (now - offAt > 5_000) { off = Graph.where.off; offAt = now }; return when { !Graph.where.allowed -> Gps.DENIED; off -> Gps.OFF; f == null || now - f.at > 20_000 -> Gps.LOST; f.accuracy > 40 -> Gps.WEAK; else -> Gps.GOOD } }

    /** Cherche un autre trajet depuis ici, sans rien demander : il se propose, ou prend la place de celui qui ne peut plus aboutir. Jamais plus d'une fois par minute. */
    private fun seek(x: Guidance, why: String, force: Boolean = false, dead: Boolean = false) { val now = System.currentTimeMillis(); if (better?.busy == true || !force && now - sought < 60_000) return; sought = now; better = Better(why, better?.journey?.takeIf { better?.quick != true }, true); tick()
        Graph.scope.launch { val bad = x.culprit; val l = attempt { replan() }.getOrDefault(emptyList()).flatMap { it.journeys }.filter { j -> !j.cancelled && !j.broken && (bad == null || j.legs.drop(j.kept).none { it.ride && it.line!!.id == bad.line!!.id && kotlin.math.abs(it.planStart - bad.planStart) < 45_000 }) }.minByOrNull { Rank.cost(it, wishes, now) }
            if (x !== g) return@launch
            if (l != null && dead && prefs.auto && x !== stuck) { changed = Changed(why, x, System.currentTimeMillis()); swap(begin(l)); announce("$why. " + tr("Nouveau trajet : ", "New trip: ") + (l.rides.drop(l.kept).firstOrNull()?.let { it.line!!.words() + tr(" à ", " at ") + it.leaves } ?: tr("à pied", "on foot")) + tr(", arrivée à ${l.reaches}.", ", arriving at ${l.reaches}.")); return@launch }
            val before = better?.journey; better = Better(why, l, false)
            if (l != null && before?.key != l.key) { val t = tr("$why. Un autre trajet arrive à ${l.reaches}.", "$why. Another trip arrives at ${l.reaches}."); if (!force) warn(t) { better != null }; if (prefs.voice) talk.say(t); if (prefs.buzz) Buzz.play(Graph.app, Buzz.Kind.WARN) }; tick() } }

    /** Tout va bien, mais une autre ligne ou un départ plus tôt ferait gagner quatre minutes ou plus : on le propose, une seule fois. */
    private suspend fun quicker() { val x = g ?: return; val s = state_.value ?: return; if (better != null || changed != null || s.cue.phase != Phase.WALK && s.cue.phase != Phase.WAIT || scarce("prim:stop-monitoring")) return; val now = System.currentTimeMillis()
        val l = attempt { replan() }.getOrDefault(emptyList()).flatMap { it.journeys }.filter { !it.cancelled && !it.broken && it.start > now - 30_000 && it.end <= x.journey.end - 240_000 }.minByOrNull { Rank.cost(it, wishes, now) } ?: return
        if (x !== g || better != null || Rank.cost(l, wishes, now) >= Rank.cost(x.journey, wishes, now) || !offered.add(l.key)) return; sought = System.currentTimeMillis(); better = Better(tr("Un trajet plus rapide", "A faster trip"), l, false, true)
        val t = tr("Un trajet plus rapide arrive à ${l.reaches}, au lieu de ${x.journey.reaches}.", "A faster trip arrives at ${l.reaches}, not ${x.journey.reaches}."); if (!watched) warn(t) { better != null }; if (prefs.voice) talk.say(t); tick() }

    private fun walk(x: Guidance, again: Boolean) { val now = System.currentTimeMillis(); val l = x.journey.legs.getOrNull(x.leg) ?: return; walked += x.leg; routed = now; val leg = x.leg; val from = fix?.takeIf { it.accuracy < 60 && now - it.at < 30_000 && Geo.meters(it.pt, l.from.pt) < 1_500 }?.pt ?: l.from.pt
        Graph.scope.launch { attempt { Places.walk(from, l.to.pt, l.to.name, wishes.pace, System.currentTimeMillis()) }.onSuccess { w -> if (x === g && x.leg == leg) { x.reroute(if (again) w else w.copy(start = l.start, end = l.end)); if (again) { said.clear(); if (prefs.voice) talk.say(tr("Nouveau chemin.", "New route.")) }; tick() } } } }

    private fun tick() {
        val x = g ?: return; val now = System.currentTimeMillis(); val q = x.tick(now); if (now - newsAt > 90_000) news = null; if (changed?.let { now - it.at > 240_000 } == true) changed = null
        val w = x.trouble(q); if (w != null) seek(x, w, dead = x.dead(q, now)) else better?.let { b -> if (b.quick) { if (b.journey!!.start < now - 60_000 || now - sought > 300_000) better = null } else if (!b.busy && now - sought > 20_000) better = null }
        if (x !== g) return
        if (warned?.invoke() == false) { warned = null; Notices.clearNews(Graph.app) }
        state_.value = State(x.journey, q, checked, x.missed, others, vehicles, news, trouble, fix, gps(now), better, coming, changed)
        if (q.say != null && said.add(q.key)) { if (prefs.voice) talk.say(q.say); if (prefs.buzz) Buzz.play(Graph.app, when { q.phase == Phase.DONE -> Buzz.Kind.GOOD; q.phase == Phase.RIDE && q.hops <= 1 -> Buzz.Kind.OFF; q.turn == Turn.LEFT || q.turn == Turn.SLIGHT_LEFT -> Buzz.Kind.LEFT; q.turn == Turn.RIGHT || q.turn == Turn.SLIGHT_RIGHT -> Buzz.Kind.RIGHT; else -> Buzz.Kind.TICK }) }
        // Un vrai chemin, rue par rue, pour chaque marche ; et un nouveau dès que l'on s'écarte.
        val l = x.journey.legs.getOrNull(x.leg); if (l != null && !l.ride && l.mode == Mode.WALK) { val first = x.leg !in walked && (l.steps.size < 2 || fix != null) && l.meters > 60; if ((first || x.astray) && now - routed > (if (first) 0 else 12_000)) walk(x, x.astray) }
        if (q.phase == Phase.DONE && doneAt == 0L) { doneAt = now; Graph.scope.launch { delay(120_000); if (x === g) stop() } } else if (q.phase != Phase.DONE) doneAt = 0
    }

    /** D'autres trajets depuis ici. Assis dans un véhicule, on le garde : la suite se cherche à partir de l'arrêt où l'on en descend. */
    suspend fun replan(): List<Option> { val to = goal ?: return emptyList(); val x = g; val l = x?.journey?.legs?.getOrNull(x.leg); val now = System.currentTimeMillis()
        if (x != null && l != null && l.ride && x.aboard && !x.strayed) return if (Geo.meters(l.to.pt, to.pt) < 60) emptyList() else Graph.repo.plan(l.to.place(), to, wishes.copy(at = l.end, arrive = false)).options.map { o -> o.copy(journeys = o.journeys.map { j -> j.copy(legs = listOf(l) + j.legs, kept = 1).settled() }) }
        val here = fix?.takeIf { now - it.at < 90_000 }?.pt ?: l?.from?.pt ?: return emptyList(); return Graph.repo.plan(Place(tr("Ma position", "My location"), "", here.lat, here.lon, Kind.HERE), to, wishes.copy(at = null, arrive = false)).options }
    val target get() = goal
    val taste get() = wishes
}

/** Garde le guidage vivant écran éteint, et le montre sur l'écran de verrouillage. */
class GuideService : Service() {
    private var lock: PowerManager.WakeLock? = null; private var job: Job? = null
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP) { Guide.stop(); return START_NOT_STICKY }
        if (i?.action == NEXT) { Guide.next(); return START_STICKY }
        if (i?.action == VOICE) { Guide.voice(); return START_STICKY }
        if (!Guide.on && !Guide.resume()) { show(null); stopSelf(); return START_NOT_STICKY }
        if (!show(Guide.state.value)) { stopSelf(); return START_NOT_STICKY }
        if (lock == null) lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "around:guidage").apply { setReferenceCounted(false) }; awake(Guide.state.value)
        if (job == null) job = Graph.scope.launch { var last = ""; Guide.state.collect { s -> if (s == null) { stopSelf(); return@collect }; val k = Notices.key(s); if (k != last) { last = k; awake(s); runCatching { Notices.post(this@GuideService, Notices.GUIDE_ID, Notices.guide(this@GuideService, s)) } } } }
        return START_STICKY
    }

    /** Le téléphone reste éveillé jusqu'à l'arrivée et une heure de plus, même pour un train de nuit ; et jamais pour rien, si tout s'arrêtait ici. */
    private fun awake(s: Guide.State?) { runCatching { lock?.acquire(((s?.journey?.end ?: 0) - System.currentTimeMillis() + 3_600_000).coerceIn(3_600_000, 16 * 3_600_000L)) } }

    private fun show(s: Guide.State?): Boolean {
        Notices.channels(this); val n = Notices.guide(this, s)
        val kinds = if (Build.VERSION.SDK_INT < 29) listOf(0) else listOfNotNull(if (Graph.where.allowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else null, if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE)
        // Le système peut refuser un genre de service ; le suivant prend le relais.
        return kinds.any { k -> runCatching { ServiceCompat.startForeground(this, Notices.GUIDE_ID, n, k) }.isSuccess }
    }
    override fun onDestroy() { job?.cancel(); runCatching { lock?.release() }; lock = null; super.onDestroy() }

    companion object { const val STOP = "stop"; const val NEXT = "suite"; const val VOICE = "voix"; fun intent(c: Context, a: String) = Intent(c, GuideService::class.java).setAction(a) }
}
