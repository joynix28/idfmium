// SPDX-License-Identifier: MIT
package io.github.joynix28.around

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import io.github.joynix28.around.core.Book
import io.github.joynix28.around.core.Lang
import io.github.joynix28.around.data.OpenData
import io.github.joynix28.around.data.Repo
import io.github.joynix28.around.net.Ai
import io.github.joynix28.around.net.Http
import io.github.joynix28.around.net.Local
import io.github.joynix28.around.net.Shelf
import io.github.joynix28.around.system.*
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.github.joynix28.around.data.Fresh
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Le rapport d'erreur vit dans son propre processus et n'a besoin de rien d'autre.
        if (Build.VERSION.SDK_INT >= 28 && getProcessName() != packageName) return
        Crash.watch(this); Graph.start(this)
    }
}

/** Ce que toute l'application partage. Rien n'est lu ni calculé avant d'être demandé. */
@SuppressLint("StaticFieldLeak")
object Graph {
    lateinit var app: Context; private set
    lateinit var store: Store; private set
    lateinit var vault: Vault; private set
    lateinit var repo: Repo; private set
    lateinit var where: Locator; private set
    lateinit var shelf: Shelf; private set
    lateinit var fresh: Fresh; private set
    lateinit var cover: io.github.joynix28.around.data.Cover; private set
    /** Les communes de France et les grandes villes d'ailleurs. */
    val towns by lazy { io.github.joynix28.around.data.Towns(io.github.joynix28.around.core.Lands.read("communes.tsv"), cover.cities) }
    val open get() = repo.open
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Crash.note(e) })
    val started get() = ::app.isInitialized

    fun start(c: Context) {
        if (started) return
        app = c.applicationContext; shelf = Shelf(File(app.filesDir, "garde")); store = Store(app); vault = Vault(app); Lang.forced = store.prefs.value.language
        Lang.read = { c -> app.assets.open("langues/$c.tsv").bufferedReader().use { it.readLines() }.asSequence() }
        val net = app.getSystemService(android.net.ConnectivityManager::class.java); Http.metered = { runCatching { net.isActiveNetworkMetered }.getOrDefault(false) }; Http.online = { runCatching { net.activeNetwork != null }.getOrDefault(true) }
        Http.version = BuildConfig.VERSION_NAME; Http.restore(store.uses()); Http.onUse = { store.keepUses(it) }
        fun shipped(name: String): Sequence<String> = sequence { app.assets.open("donnees/$name").bufferedReader().use { r -> while (true) yield(r.readLine() ?: break) } }
        fresh = Fresh(File(app.filesDir, "donnees").apply { mkdirs() }, ::shipped) { v -> val old = store.flag("lot-essai"); if (v != null) store.flag("lot-essai", v); old }
        fresh.trying(true); val first = OpenData.early(fresh::read); cover = io.github.joynix28.around.data.Cover(fresh::read); io.github.joynix28.around.net.Open.named = { cover.name(it) }; io.github.joynix28.around.net.Direct.table = { cover.direct }; io.github.joynix28.around.net.Open.doubles = { cover.doubles }; io.github.joynix28.around.core.Lands.read = { n -> sequence { app.assets.open("monde/$n").bufferedReader().use { r -> while (true) yield(r.readLine() ?: break) } } }
        // Les réseaux que le calculateur ne sert pas : leur liste est relue chaque jour, leur fiche horaire quand on passe chez eux.
        fun day(l: List<String>) = l.firstOrNull { it.startsWith("#date") }?.substringAfter('\t').orEmpty()
        fun locals(): List<Local.Entry> { val a = shipped("carnets.tsv").toList(); val b = shelf.read("carnets.tsv")?.lines().orEmpty(); return Local.entries((if (day(b) > day(a)) b else a).asSequence()) }
        var mine: List<Local.Entry>? = null; Local.table = { mine ?: locals().also { mine = it } }; Local.load = { e -> shelf.pack(e.file, e.mark, io.github.joynix28.around.net.Http.RAW + "donnees/carnets/${e.file}.gz") }
        scope.launch(Dispatchers.IO) { delay(6_000); shelf.text("carnets.tsv", Fresh.HOME + "carnets.tsv", 1) { "#date" in it && it.count { c -> c == '\n' } > 5 }; mine = null }
        val keys = { vault.keys.value }; repo = Repo(first, keys, File(app.filesDir, "horaires").apply { mkdirs() }, Ai(keys, { store.text("ia") }, { store.text("ia", it) })) { towns }; where = Locator(app)
        // Les arrêts sont prêts avant la première lettre tapée.
        scope.launch(Dispatchers.Default) { Book.lines; repo.open.stops; repo.open.stations; repo.open.rails; fresh.trying(false); io.github.joynix28.around.core.Lands.metropole(io.github.joynix28.around.core.Pt(46.0, 3.0)) }
        scope.launch { delay(12_000); if (System.currentTimeMillis() - store.long("lot") > 86_400_000) refresh() }
        scope.launch(Dispatchers.Default) { Shortcuts.set(app) }
        scope.launch(Dispatchers.IO) { delay(20_000); repo.tidy(); io.github.joynix28.around.widget.Widgets.showcase(app) }
    }

    /** Prend les données ouvertes du moment, s'il y en a de plus récentes. @return true : elles ont changé. */
    suspend fun refresh(): Result<Boolean> { val r = fresh.check(); r.onSuccess { new -> store.long("lot", System.currentTimeMillis()); if (new) { val o = withContext(Dispatchers.Default) { OpenData(fresh::read).also { it.stops; it.stations } }; repo.open = o; cover = io.github.joynix28.around.data.Cover(fresh::read) } }; return r }

    fun restart() { val i = app.packageManager.getLaunchIntentForPackage(app.packageName) ?: return; app.startActivity(android.content.Intent.makeRestartActivityTask(i.component)); Process.killProcess(Process.myPid()) }
}
