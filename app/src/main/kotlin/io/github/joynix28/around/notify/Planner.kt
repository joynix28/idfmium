// SPDX-License-Identifier: MIT
package io.github.joynix28.around.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.Alarm
import io.github.joynix28.around.net.attempt
import io.github.joynix28.around.widget.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.LocalTime

/** Les trajets surveillés, les lignes suivies et les widgets : une seule alarme à la fois, la prochaine. */
object Planner {
    /** Un contrôle à faire. @param soon le dernier, juste avant de partir. */
    class Check(val alarm: Alarm, val at: Long, val target: Long, val soon: Boolean)

    /** Tous les contrôles d'un trajet surveillé, du prochain au plus lointain. */
    fun checks(a: Alarm, now: Long, days: Int = 8): List<Check> {
        if (!a.on || a.days.isEmpty()) return emptyList(); val today = Times.day(now)
        return (0..days).flatMap { d ->
            val day: LocalDate = today.plusDays(d.toLong()); if (day.dayOfWeek.value !in a.days) return@flatMap emptyList()
            val target = day.atTime(LocalTime.of(a.minute / 60, a.minute % 60)).atZone(PARIS).toInstant().toEpochMilli()
            // À l'heure d'arrivée voulue, il faut déjà être en route : le départ est estimé une heure plus tôt.
            val go = if (a.arrive) target - (a.lead + 70) * 60_000L else target - a.lead * 60_000L
            val before = if (a.every <= 0) emptyList() else (1..12 / a.every.coerceAtLeast(1)).map { Check(a, go - it * a.every * 3_600_000L, target, false) }
            before + Check(a, go, target, true)
        }.filter { it.at > now }.sortedBy { it.at }
    }

    private fun pending(c: Context) = PendingIntent.getBroadcast(c, 1, Intent(c, Wake::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun exact(c: Context) = Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    private fun lines(c: Context): Long? = if (!Graph.store.prefs.value.alerts || Graph.store.mine.value.lines.isEmpty()) null else { val t = maxOf(Graph.store.long("lignes") + 1_800_000, System.currentTimeMillis() + 5_000); val h = t.paris().hour; if (h in 1..4) Times.day(t).atTime(5, 0).atZone(PARIS).toInstant().toEpochMilli() else t }

    fun set(c: Context) { runCatching {
        val now = System.currentTimeMillis(); val m = c.getSystemService(AlarmManager::class.java)
        val trip = Graph.store.mine.value.alarms.mapNotNull { checks(it, now).firstOrNull() }.minByOrNull { it.at }; val at = listOfNotNull(trip?.at, lines(c), Widgets.next(c, now)).minOrNull() ?: run { m.cancel(pending(c)); return }
        val sharp = trip != null && trip.at == at && trip.soon
        if (sharp && exact(c)) m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c)) else m.setAndAllowWhileIdle(if (trip?.at == at) AlarmManager.RTC_WAKEUP else AlarmManager.RTC, at, pending(c))
    } }

    /** Fait ce qui est dû, puis prépare la suite. */
    suspend fun run(c: Context) {
        val now = System.currentTimeMillis(); val since = Graph.store.long("controle").takeIf { it > now - 900_000 && it <= now } ?: (now - 60_000)
        val due = Graph.store.mine.value.alarms.mapNotNull { a -> checks(a, since - 1, 1).lastOrNull { it.at <= now + 20_000 } }; Graph.store.long("controle", now + 20_000)
        for (x in due) attempt { trip(c, x) }
        val l = lines(c); if (l != null && l <= now + 6_000 + 5_000 && now - Graph.store.long("lignes") > 1_500_000) { Graph.store.long("lignes", now); attempt { traffic(c) } }
        attempt { Widgets.refresh(c, false) }
    }

    /** Cherche le trajet et prévient s'il le faut. Rend ce qui a été trouvé, pour l'essai depuis les réglages. */
    suspend fun trip(c: Context, x: Check, force: Boolean = false): Boolean {
        val a = x.alarm; val from = a.trip.from ?: Graph.where.now(6_000)?.let { io.github.joynix28.around.system.Locator.place(it.pt) } ?: return false
        val w = a.trip.wishes.copy(at = if (x.target < System.currentTimeMillis() + 120_000 && !a.arrive) null else x.target, arrive = a.arrive)
        val r = attempt { Graph.repo.plan(from, a.trip.to, w) }; val l = r.getOrNull()?.options.orEmpty().flatMap { it.journeys.take(2) }.sortedBy { if (a.arrive) -it.start else it.start }.take(4)
        if (r.isFailure && !x.soon) return false
        val now = System.currentTimeMillis(); val words = l.filter { it.cancelled }.take(2).map { j -> val b = j.rides.first { it.cancelled }; tr("${Words.cap(b.line!!.words())} de ${Times.hm(b.planStart, b.from.clock)} supprimé.", "${Words.cap(b.line.words())} at ${Times.hm(b.planStart, b.from.clock)} is cancelled.") } + l.flatMap { it.alerts() }.filter { it.level <= Level.WORKS && it.active(x.target.coerceAtLeast(now)) }.distinctBy { it.title }.take(3).map { it.title }
        val key = a.id + "@" + x.target / 60_000 + "#" + words.sorted().hashCode()
        if (!x.soon && (words.isEmpty() || key in Graph.store.told()) && !force) return true
        if (x.soon && a.quiet && words.isEmpty() && !force) return true
        Graph.store.tell(listOf(key)); Notices.channels(c); Notices.trip(c, a, l, words, x.soon); return true
    }

    private suspend fun traffic(c: Context) {
        val now = System.currentTimeMillis(); val t = Graph.repo.traffic(only = Graph.store.mine.value.lines.mapNotNull { Book[it] }); val told = Graph.store.told(); val fresh = ArrayList<String>()
        // Une grève ou une station fermée demain se dit la veille, pas à l'heure où elle commence.
        for (id in Graph.store.mine.value.lines) { val l = Book[id] ?: continue; fun key(a: Alert) = "L$id" + a.title.hashCode()
            val a = t.by[id].orEmpty().filter { it.level <= Level.DISTURBED && it.whole && (it.active(now) || (it.next(now) ?: Long.MAX_VALUE) < now + 129_600_000) && key(it) !in told }.minWithOrNull(compareBy({ !it.active(now) }, { it.level })) ?: continue; fresh += key(a); Notices.channels(c); Notices.line(c, l, a, now) }
        if (fresh.isNotEmpty()) Graph.store.tell(fresh)
    }
}

/** Le réveil : court, avec de quoi finir même si le téléphone dort. */
class Wake : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Graph.start(c); work(this, c) { Planner.run(c) } }
    companion object {
        fun work(r: BroadcastReceiver, c: Context, f: suspend () -> Unit) { val p = r.goAsync(); val lock = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "around:reveil").apply { setReferenceCounted(false); runCatching { acquire(30_000) } }
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { try { withTimeoutOrNull(26_000) { attempt { f() } } } finally { Planner.set(c); runCatching { lock.release() }; runCatching { p.finish() } } } }
    }
}
class Boot : BroadcastReceiver() {
    /** Seul le téléphone dit cela : n'importe quelle autre application peut frapper à cette porte, mais rien ne s'ouvre. */ private val known = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)
    override fun onReceive(c: Context, i: Intent) { if (i.action !in known) return; Graph.start(c); Planner.set(c); Wake.work(this, c) { Widgets.refresh(c, true) } } }
