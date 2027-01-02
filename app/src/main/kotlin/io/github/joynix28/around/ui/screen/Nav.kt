// SPDX-License-Identifier: MIT
package io.github.joynix28.around.ui.screen

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.joynix28.around.Graph
import io.github.joynix28.around.core.*
import io.github.joynix28.around.data.*
import io.github.joynix28.around.net.Jx
import io.github.joynix28.around.guide.Guide
import io.github.joynix28.around.system.Crash
import io.github.joynix28.around.system.Links
import io.github.joynix28.around.system.Locator
import io.github.joynix28.around.ui.map.Chart
import kotlinx.coroutines.*

/** Un écran, avec ce qu'il sait. Il s'arrête de travailler dès qu'on ne le voit plus. */
abstract class Page {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Crash.note(e) })
    /** La carte reste visible derrière. */ open val map: Boolean get() = false
    /** Sombre même de jour, comme un écran de gare : l'heure du téléphone s'y écrit en clair. */ open val night: Boolean get() = false
    /** Un des quatre onglets. */ open val tab: Int get() = -1
    /** Prend toute la largeur d'une tablette ; les autres pages gardent des lignes courtes, plus faciles à lire. */ open val full: Boolean get() = map
    @Composable abstract fun Show(pad: PaddingValues)
    /** Revient d'un pas à l'intérieur de la page, s'il y en a un. */ open fun step(): Boolean = false
    open fun leave() { scope.cancel() }
}

/** Où l'on est dans l'application. */
object Nav {
    val chart = Chart(); val home by lazy { HomePage() }; val times by lazy { TimesPage() }; val traffic by lazy { TrafficPage() }; val more by lazy { MorePage() }
    val stack = mutableStateListOf<Page>()
    val top: Page get() = stack.lastOrNull() ?: home
    /** L'application vient de s'ouvrir par son icône : celui qui passe sur l'écran d'ouverture. */ var opening by mutableStateOf<Line?>(null); /** L'écran de démarrage peut s'effacer. */ @Volatile var ready = false
    /** Le sens de la dernière navigation, pour l'animation. */ var forward by mutableStateOf(true); private set
    var sheet by mutableStateOf<(@Composable () -> Unit)?>(null)
    var note by mutableStateOf<Note?>(null); private set
    class Note(val text: String, val action: String? = null, val bad: Boolean = false, val run: () -> Unit = {})

    fun open(p: Page) { forward = true; stack += p }
    fun swap(p: Page) { forward = true; stack.removeLastOrNull()?.leave(); stack += p }
    fun back(): Boolean { if (sheet != null) { sheet = null; return true }; if (stack.isEmpty()) return false; if (top.step()) return true; forward = false; val p = stack.removeAt(stack.lastIndex); if (p.tab < 0) p.leave(); return true }
    fun tab(i: Int) { sheet = null; stack.filter { it.tab < 0 }.forEach { it.leave() }; forward = true; stack.clear(); when (i) { 1 -> stack += times; 2 -> stack += traffic; 3 -> stack += more } }
    fun tell(text: String, action: String? = null, bad: Boolean = false, run: () -> Unit = {}) { note = Note(text, action, bad, run) }
    fun hush() { note = null }

    // --- Raccourcis de navigation

    fun here(): Place = Locator.place(Graph.where.fresh()?.pt ?: Pt(0.0, 0.0))
    fun go(to: Place, from: Place? = null, w: Wishes? = null) { Graph.store.recent(to); open(ResultsPage(from ?: here(), to, w ?: Graph.store.mine.value.wishes.copy(at = null, arrive = false))) }
    fun trip(t: Trip) = open(ResultsPage(t.from ?: here(), t.to, t.wishes.copy(at = null, arrive = false)))
    fun stop(p: Place) { if (p.kind == Kind.STOP) open(StopPage(p)) else go(p) }
    fun search(hint: String = tr("Où allons-nous ?", "Where to?"), stops: Boolean = false, here: Boolean = true, keep: Boolean = false, pick: (Place) -> Unit) = open(SearchPage(hint, stops, here, keep, pick = pick))
    fun whereTo(start: String = "") = open(SearchPage(tr("Où allons-nous ?", "Where to?"), start = start, whereTo = true) { p -> back(); go(p) })
    fun home() { val h = Graph.store.mine.value.home; if (h != null) go(h) else setHome() }
    fun work() { val h = Graph.store.mine.value.work; if (h != null) go(h) else setWork() }
    fun setHome() = search(tr("Adresse de la maison", "Home address"), here = true) { p -> Graph.store.keep { it.copy(home = fixed(p)) }; back(); tell(tr("Maison enregistrée", "Home saved")) }
    fun setWork() = search(tr("Adresse du travail", "Work address"), here = true) { p -> Graph.store.keep { it.copy(work = fixed(p)) }; back(); tell(tr("Travail enregistré", "Work saved")) }
    /** « Ma position » gardée comme un lieu devient une adresse. */
    fun fixed(p: Place) = if (p.kind == Kind.HERE) p.copy(name = p.detail.ifEmpty { tr("Point sur la carte", "Point on the map") }, detail = "", kind = Kind.ADDRESS) else p

    /** Ce que demande un widget, une notification, un raccourci ou une autre application. */
    fun follow(i: Intent) {
        if (i.action == Intent.ACTION_VIEW && i.data?.scheme == "geo") { val s = GeoLink.read(i.data?.schemeSpecificPart.orEmpty()); val p = s.pt
            tab(0); if (p != null) go(Place(s.name ?: tr("Point partagé", "Shared point"), "", p.lat, p.lon, Kind.ADDRESS)) else if (s.query.isNotEmpty()) whereTo(s.query); return }
        if (i.action == Intent.ACTION_SEND) { val t = i.getStringExtra(Intent.EXTRA_TEXT)?.lineSequence()?.firstOrNull { it.isNotBlank() && !it.startsWith("http") }?.take(100) ?: return; tab(0); whereTo(t); return }
        if (i.action != Links.ACTION) return; val a = i.getStringExtra("arg"); val go = Links.Go.entries.firstOrNull { it.name == i.getStringExtra("go") } ?: return
        if (go == Links.Go.LIVE && top is LivePage) return
        tab(if (go == Links.Go.TRAFFIC) 2 else 0)
        when (go) {
            Links.Go.HOME -> home(); Links.Go.WORK -> work(); Links.Go.SEARCH, Links.Go.NEW -> whereTo(); Links.Go.MIC -> { whereTo(); Phone.listen { t -> (top as? SearchPage)?.set(t) } }; Links.Go.ASK -> open(AskPage()); Links.Go.TRAFFIC -> {}
            Links.Go.TRIP -> (a?.let { x -> Graph.store.mine.value.let { m -> m.trips.firstOrNull { it.id == x } ?: m.alarms.firstOrNull { it.trip.id == x }?.trip } ?: runCatching { Jx.decodeFromString(Trip.serializer(), x) }.getOrNull() })?.let(::trip)
            Links.Go.TO -> Links.place(a)?.let { go(it) }; Links.Go.STOP -> Links.place(a)?.let { open(StopPage(it)) }; Links.Go.SCREEN -> (Links.watch(a) ?: Links.place(a)?.let { Watch("", it) })?.let { open(ScreenPage(it)) }; Links.Go.LINE -> Book[a]?.let { open(LinePage(it)) }
            Links.Go.LIVE -> if (Guide.on || Guide.resume()) open(LivePage()); Links.Go.PLANS -> open(AlarmsPage()); Links.Go.KEYS -> open(KeysPage()); Links.Go.UPDATE -> open(UpdatePage()); Links.Go.MOVE -> open(MovePage()); Links.Go.FLEET -> open(FleetPage(a?.let(Book::get))); Links.Go.WORLD -> open(CoverPage()); Links.Go.WIDGETS -> open(WidgetsPage(io.github.joynix28.around.widget.Family.entries.firstOrNull { it.name == a } ?: io.github.joynix28.around.widget.Family.TRIP)); Links.Go.PLACE_HOME -> setHome(); Links.Go.PLACE_WORK -> setWork()
        }
    }
}

/** Ce qui demande une réponse du téléphone : une permission, la voix, un fichier. */
object Phone {
    private var perms: ActivityResultLauncher<Array<String>>? = null; private var voice: ActivityResultLauncher<Intent>? = null; private var save: ActivityResultLauncher<String>? = null; private var load: ActivityResultLauncher<Array<String>>? = null
    private var onPerms: ((Map<String, Boolean>) -> Unit)? = null; private var onVoice: ((String) -> Unit)? = null; private var onSave: ((android.net.Uri) -> Unit)? = null; private var onLoad: ((android.net.Uri) -> Unit)? = null
    var activity: ComponentActivity? = null; private set
    /** Change après chaque réponse : les écrans relisent alors les permissions. */ var turn by mutableIntStateOf(0)

    fun attach(a: ComponentActivity) {
        activity = a
        perms = a.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { turn++; onPerms?.invoke(it); onPerms = null }
        voice = a.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> r.data?.takeIf { _ -> r.resultCode == Activity.RESULT_OK }?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { onVoice?.invoke(it) }; onVoice = null }
        save = a.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { u -> u?.let { onSave?.invoke(it) }; onSave = null }
        load = a.registerForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { onLoad?.invoke(it) }; onLoad = null }
    }
    fun detach(a: ComponentActivity) { if (activity === a) { activity = null; perms = null; voice = null; save = null; load = null } }
    /** On ouvre soi-même une page du téléphone : ce n'est pas quitter l'application. */ private fun away() { io.github.joynix28.around.guide.Small.busy = System.currentTimeMillis() }
    fun ask(vararg p: String, then: (Boolean) -> Unit = {}) { away(); onPerms = { r -> then(r.values.any { it }) }; perms?.launch(arrayOf(*p)) }
    fun listen(f: (String) -> Unit) { away(); onVoice = f; runCatching { voice!!.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, Lang.locale.toLanguageTag()).putExtra(RecognizerIntent.EXTRA_PROMPT, tr("Où allons-nous ?", "Where to?"))) }.onFailure { Nav.tell(tr("Ce téléphone n'a pas de dictée vocale. Celle du clavier fonctionne aussi.", "This phone has no voice input. The keyboard's own works too."), bad = true) } }
    fun save(name: String, f: (android.net.Uri) -> Unit) { away(); onSave = f; runCatching { save!!.launch(name) } }
    fun load(f: (android.net.Uri) -> Unit) { away(); onLoad = f; runCatching { load!!.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } }
    /** La position, avec une phrase claire quand elle est refusée ou éteinte. */
    fun locate(then: (Boolean) -> Unit = {}) {
        if (Graph.where.allowed) { if (Graph.where.off) { Nav.tell(tr("La position est désactivée sur ce téléphone.", "Location is turned off on this phone."), tr("Activer", "Turn on")) { start(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }; then(false) } else then(true); return }
        ask(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION) { ok -> if (!ok && activity?.shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_FINE_LOCATION) == false) Nav.tell(tr("La position est refusée pour Around.", "Location is denied for Around."), tr("Réglages", "Settings")) { app() }; then(ok) }
    }
    /** @param apart à part de l'application ; sinon par-dessus elle, et l'on y revient en fermant. */
    fun start(i: Intent, apart: Boolean = true) { away(); val a = activity; runCatching { if (apart || a == null) (a ?: Graph.app).startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else a.startActivity(i) } }
    fun app() = start(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", Graph.app.packageName, null)))
    /** Demande au téléphone de ne pas endormir l'application en route. */
    @Suppress("BatteryLife") fun awake() = start(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + Graph.app.packageName)))
    val xiaomi get() = android.os.Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")
    /** Xiaomi a ses propres autorisations : écran verrouillé, fenêtres en arrière-plan. Leur page change de nom selon les versions. */
    fun special() { away(); val c = activity ?: Graph.app; val i = Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", c.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); runCatching { c.startActivity(i) }.onFailure { app() } }
}

/** L'heure qu'il est, sans redessiner plus que nécessaire. */
@Composable
fun rememberNow(every: Long = 5_000): Long { var t by remember { mutableLongStateOf(System.currentTimeMillis()) }; Seen(every) { while (true) { t = System.currentTimeMillis(); delay(every - t % every) } }; return t }

/** Travaille tant que l'écran est visible, et s'arrête avec lui. */
@Composable
fun Seen(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) { val o = LocalLifecycleOwner.current; val f by rememberUpdatedState(block); LaunchedEffect(*keys) { o.repeatOnLifecycle(Lifecycle.State.STARTED) { f() } } }
