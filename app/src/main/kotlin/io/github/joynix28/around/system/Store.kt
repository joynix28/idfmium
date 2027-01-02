// SPDX-License-Identifier: MIT
package io.github.joynix28.around.system

import android.content.Context
import android.content.SharedPreferences
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.net.Http
import io.github.joynix28.around.net.Jx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

/** Ce que l'application retient, sur le téléphone seulement. */
class Store(c: Context) {
    private val box: SharedPreferences = c.getSharedPreferences("around", Context.MODE_PRIVATE)
    /** À part, et jamais sauvegardé ailleurs : ce qui ne concerne que ce téléphone. */
    private val local: SharedPreferences = c.getSharedPreferences("local", Context.MODE_PRIVATE)

    private fun <T> read(b: SharedPreferences, k: String, s: KSerializer<T>): T? = b.getString(k, null)?.let { v -> runCatching { Jx.decodeFromString(s, v) }.getOrNull() }
    /** Ses lieux et ses trajets. Si cette version ne sait pas les relire, le texte d'origine reste de côté au lieu d'être écrasé par du vide ; dès que l'une sait, ils reviennent, sans rien enlever de ce qui est venu après. */
    private fun kept(): Mine { val now = read(box, "mine", Mine.serializer()); if (now == null) box.getString("mine", null)?.let { box.edit().putString(SPARE, it).apply() }; val old = read(box, SPARE, Mine.serializer()) ?: return now ?: Mine()
        return (now ?: Mine()).with(old).also { write(box, "mine", Mine.serializer(), it); box.edit().remove(SPARE).apply() } }
    private fun <T> write(b: SharedPreferences, k: String, s: KSerializer<T>, v: T) = b.edit().putString(k, Jx.encodeToString(s, v)).apply()

    private val prefs_ = MutableStateFlow(read(box, "prefs", Prefs.serializer()) ?: Prefs()); val prefs: StateFlow<Prefs> = prefs_
    private val mine_ = MutableStateFlow(kept()); val mine: StateFlow<Mine> = mine_

    @Synchronized fun set(f: (Prefs) -> Prefs) { val n = f(prefs_.value); if (n != prefs_.value) { prefs_.value = n; write(box, "prefs", Prefs.serializer(), n) } }
    @Synchronized fun keep(f: (Mine) -> Mine) { val n = f(mine_.value); if (n != mine_.value) { mine_.value = n; write(box, "mine", Mine.serializer(), n) } }

    fun recent(p: Place) { if (p.kind != Kind.HERE) keep { m -> m.copy(recents = (listOf(p) + m.recents.filter { it.key != p.key }).take(30)) } }

    fun uses(): Map<String, Http.Use> = read(local, "uses", MapSerializer(String.serializer(), Http.Use.serializer())).orEmpty()
    fun keepUses(m: Map<String, Http.Use>) = write(local, "uses", MapSerializer(String.serializer(), Http.Use.serializer()), m)

    // --- Trajet en cours : il survit à une fermeture.
    fun ongoing(): Journey? = read(local, "trajet", Journey.serializer())
    private var turn = 0
    /** Un long trajet, avec ses rues, s'écrit à côté : l'écran n'attend pas. Seul le dernier compte, et un trajet fini le reste. */
    fun ongoing(j: Journey?) { val n = synchronized(this) { ++turn }; if (j == null) local.edit().remove("trajet").apply() else pen.launch { val s = Jx.encodeToString(Journey.serializer(), j); synchronized(this@Store) { if (n == turn) local.edit().putString("trajet", s).apply() } } }
    private val pen = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // --- Ce qui a déjà été annoncé, pour ne pas le répéter.
    fun told(): Set<String> = read(local, "dit", SetSerializer(String.serializer())).orEmpty()
    fun tell(ids: Collection<String>) = write(local, "dit", SetSerializer(String.serializer()), (told().toList().takeLast(400) + ids).toSet())

    // --- Widgets
    fun widget(id: Int): Look? = read(local, "w$id", Look.serializer())
    fun widget(id: Int, l: Look?) { if (l == null) local.edit().remove("w$id").apply() else write(local, "w$id", Look.serializer(), l) }
    /** Ce qu'un widget montre. */
    @kotlinx.serialization.Serializable data class Look(val family: String, val look: String = "AUTO", val trip: Trip? = null, val watch: Watch? = null, val lines: List<String> = emptyList())
    fun widgetData(id: Int): String? = local.getString("d$id", null)
    fun widgetData(id: Int, v: String?) { local.edit().apply { if (v == null) remove("d$id") else putString("d$id", v) }.apply() }
    var pending: Look?
        get() = read(local, "attente", Look.serializer()); set(v) { if (v == null) local.edit().remove("attente").apply() else write(local, "attente", Look.serializer(), v) }

    fun flag(k: String): Boolean = local.getBoolean(k, false)
    fun flag(k: String, v: Boolean) = local.edit().putBoolean(k, v).apply()
    fun long(k: String): Long = local.getLong(k, 0)
    fun text(k: String): String? = local.getString("t_$k", null)
    fun text(k: String, v: String) = local.edit().putString("t_$k", v).apply()
    fun long(k: String, v: Long) = local.edit().putLong(k, v).apply()

    fun export(): String = Jx.encodeToString(Saved.serializer(), Saved(prefs_.value, mine_.value))
    private fun saved(s: String): Saved? = runCatching { Jx.decodeFromString(Saved.serializer(), s) }.getOrNull()
    fun import(s: String): Boolean = saved(s)?.let { v -> set { v.prefs.copy(welcomed = true) }; keep { v.mine }; true } ?: false
    /** Ajoute une sauvegarde à ce qui est déjà ici, sans rien en perdre. Les réglages ne sont repris que si l'on n'a encore rien réglé. @return ce qu'elle contenait. */
    fun join(s: String): Mine? = saved(s)?.let { v -> if (!prefs_.value.welcomed) set { v.prefs.copy(welcomed = true) }; keep { it.with(v.mine) }; v.mine }
    private companion object { const val SPARE = "mine.illisible" }
    @kotlinx.serialization.Serializable private data class Saved(val prefs: Prefs, val mine: Mine)
    fun erase() { prefs_.value = Prefs(); mine_.value = Mine(); box.edit().clear().apply(); local.edit().clear().apply() }
}
