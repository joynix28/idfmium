// SPDX-License-Identifier: MIT
package io.github.joynix28.around.net

import io.github.joynix28.around.core.PARIS
import io.github.joynix28.around.core.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Ce qui n'a pas marché, dit avec des mots. */
class Fault(val kind: Kind, val code: Int = 0, val detail: String = "", /** Secondes à attendre, quand le service le dit. */ val wait: Int = 0) : IOException("$kind $code $detail") {
    enum class Kind { OFFLINE, SLOW, NOKEY, KEY, QUOTA, CREDIT, NOTHING, REFUSED, SERVER, SAME, WALL }

    val say: String get() = when (kind) {
        Kind.OFFLINE -> tr("Pas de connexion Internet.", "No Internet connection.")
        Kind.SLOW -> tr("Le service met trop de temps à répondre.", "The service is taking too long to answer.")
        Kind.NOKEY -> tr("Il manque la clé d'accès. Ajoutez-la dans Plus, Clés d'accès.", "The access key is missing. Add it in More, Access keys.")
        Kind.KEY -> tr("Le service refuse la clé d'accès.", "The service refuses the access key.")
        Kind.QUOTA -> tr("La limite de demandes est atteinte pour cette clé.", "This key has reached its request limit.")
        Kind.CREDIT -> tr("Ce compte n'a pas de crédit : le service est payant, ou l'essai est terminé.", "This account has no credit: the service is paid, or the trial is over.")
        Kind.NOTHING -> tr("Aucun résultat.", "No result.")
        Kind.REFUSED -> tr("Le service n'a pas compris la demande.", "The service did not understand the request.") + " ($code)"
        Kind.WALL -> tr("La protection anti-robots du service bloque cette connexion. Réessayez plus tard ou depuis un autre réseau.", "The service's bot protection blocks this connection. Try later or from another network.")
        Kind.SAME -> tr("Le départ et l'arrivée sont au même endroit.", "Start and destination are the same place.")
        Kind.SERVER -> tr("Le service est momentanément indisponible.", "The service is unavailable right now.") + if (code > 0) " ($code)" else ""
    }
}

val Throwable.say: String get() = (this as? Fault)?.say ?: tr("Une erreur est survenue.", "Something went wrong.")

/** Comme runCatching, mais laisse une coroutine annulée s'arrêter. */
suspend inline fun <T> attempt(crossinline f: suspend () -> T): Result<T> = try { Result.success(f()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

/** Lire une réponse, en tirer des trajets ou poser mille bus sur leurs rues se fait à côté, jamais sur le fil qui dessine l'écran : il se figerait. */
suspend fun <T> aside(f: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.Default, f)
/** Là d'où l'on appelle. Ce qui est trouvé en route s'y rapporte : dans l'ordre, et plus jamais une fois la demande annulée. */
suspend fun caller(): CoroutineContext = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext

/** Toutes les connexions passent par ici : HTTPS, réponses gardées un instant, demandes identiques fondues en une, comptées par service. */
object Http {
    const val HOME = "https://github.com/joynix28/around"
    /** Les fichiers du dépôt, tels qu'ils sont en ce moment. */
    const val RAW = "https://raw.githubusercontent.com/joynix28/around/main/"
    @Volatile var version = "dev"

    private class Kept(val at: Long, val body: String)
    /** Les dernières réponses, les plus vieilles parties d'abord. Comptées, et pesées : une seule peut être énorme. */
    private val kept = LinkedHashMap<String, Kept>(64, 0.75f, true); private var weight = 0; private const val MOST = 8_000_000
    private fun fresh(url: String, ttl: Long): String? = if (ttl <= 0) null else synchronized(kept) { kept[url] }?.takeIf { System.currentTimeMillis() - it.at in 0 until ttl }?.body
    private fun keep(url: String, body: String) = synchronized(kept) { weight += body.length - (kept.put(url, Kept(System.currentTimeMillis(), body))?.body?.length ?: 0); val i = kept.values.iterator(); while ((weight > MOST || kept.size > 60) && i.hasNext()) { weight -= i.next().body.length; i.remove() } }
    fun forget() = synchronized(kept) { kept.clear(); weight = 0 }

    /** Une demande en route, partagée par tous ceux qui posent la même question. Celui qui renonce ne prive pas les autres : elle ne s'arrête que si plus personne ne l'attend. */
    private class Flight(val answer: Deferred<Result<String>>) { var waiting = 0 }
    private val flying = HashMap<String, Flight>()
    private val sky = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Sur les données mobiles, dont le forfait se compte. */ @Volatile var metered: () -> Boolean = { false }
    /** Le téléphone a un réseau, bon ou mauvais. */ @Volatile var online: () -> Boolean = { true }
    /** Remplace la vraie connexion pendant les essais. Rend le code et le texte de la réponse. */
    @Volatile var carrier: (suspend (url: String, headers: Map<String, String>, body: String?) -> Pair<Int, String>)? = null

    /** @param limit et [left] : ce que le service dit lui-même du quota. */
    @Serializable data class Use(val day: String, val asked: Int = 0, val limit: Int? = null, val left: Int? = null, val lastCode: Int = 0)
    private val uses = MutableStateFlow<Map<String, Use>>(emptyMap())
    val used: StateFlow<Map<String, Use>> = uses
    @Volatile var onUse: ((Map<String, Use>) -> Unit)? = null
    private fun today() = LocalDate.now(PARIS).toString()
    fun restore(m: Map<String, Use>) { val d = today(); uses.value = m.filterValues { it.day == d } }
    /** Ce qui reste aujourd'hui pour ce service, s'il l'a dit. */
    fun left(service: String): Int? = uses.value[service]?.takeIf { it.day == today() }?.left

    fun service(url: String): String = when {
        "/stop-monitoring" in url -> "PRIM · passages"; "/estimated-timetable" in url -> "PRIM · véhicules"; "/disruptions_bulk" in url -> "PRIM · trafic"; "iledefrance-mobilites.fr/marketplace" in url -> "PRIM · itinéraires"
        "sncf.com" in url -> "SNCF"; "transitous" in url -> "Transitous"; "geopf.fr" in url -> "IGN"; else -> Services.all.firstOrNull { it.base.isNotEmpty() && url.startsWith(it.base) }?.name ?: URL(url).host
    }

    private fun count(url: String, c: HttpURLConnection, code: Int) {
        val s = service(url); val d = today()
        fun h(vararg n: String) = n.firstNotNullOfOrNull { c.getHeaderField(it)?.trim()?.toIntOrNull() }
        synchronized(uses) {
            val old = uses.value[s]?.takeIf { it.day == d }
            uses.value = uses.value + (s to Use(d, (old?.asked ?: 0) + 1, h("x-ratelimit-limit-day", "ratelimit-limit") ?: old?.limit, h("x-ratelimit-remaining-day", "ratelimit-remaining") ?: old?.left, code))
        }
        onUse?.invoke(uses.value)
    }

    /** @param ttl durée, en millisecondes, pendant laquelle la même réponse peut resservir. */
    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), ttl: Long = 0, timeout: Int = 15_000): String {
        fresh(url, ttl)?.let { return it }; val key = if (headers.isEmpty()) url else "$url\n$headers"
        val f = synchronized(flying) { (flying[key] ?: Flight(sky.async(start = CoroutineStart.LAZY) { attempt { steady(url, headers, timeout) } }).also { x -> flying[key] = x; x.answer.invokeOnCompletion { land(key, x) } }).also { it.waiting++ } }
        val body = try { f.answer.await().getOrThrow() } finally { if (synchronized(flying) { --f.waiting == 0 }) { land(key, f); f.answer.cancel() } }
        if (ttl > 0) keep(url, body); return body
    }
    private fun land(key: String, f: Flight) { synchronized(flying) { if (flying[key] === f) flying.remove(key) } }

    /** Une coupure d'un instant ne se voit pas, à la sortie d'un tunnel ou en passant du Wi-Fi aux antennes : ce qui a échoué vite, alors que le téléphone a du réseau, se redemande une fois. */
    private suspend fun steady(url: String, headers: Map<String, String>, timeout: Int): String { val t = System.nanoTime()
        return try { send(url, headers, null, timeout) } catch (e: Fault) { if (e.kind != Fault.Kind.OFFLINE && e.code != 502 && e.code != 504 || System.nanoTime() - t > 4_000_000_000L || !online()) throw e; delay(400); send(url, headers, null, timeout) } }

    suspend fun post(url: String, json: String, headers: Map<String, String> = emptyMap(), timeout: Int = 40_000): String = send(url, headers, json, timeout)

    private fun judge(code: Int, text: String, wait: Int = 0): String = when (code) {
        in 200..299 -> text
        // Une page d'attente à la place d'une réponse : ce n'est pas la clé qui est refusée.
        403, 503 -> throw Fault(if (text.startsWith("<") && ("Just a moment" in text || "cf-chl" in text || "challenge" in text)) Fault.Kind.WALL else if (code == 503) Fault.Kind.SERVER else Fault.Kind.KEY, code, text.take(300))
        401 -> throw Fault(Fault.Kind.KEY, code, text.take(300))
        402 -> throw Fault(Fault.Kind.CREDIT, code, text.take(300))
        413, 429 -> throw Fault(Fault.Kind.QUOTA, code, text.take(300), wait.takeIf { it > 0 } ?: Regex("\"retryDelay\": *\"(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
        404 -> throw Fault(Fault.Kind.NOTHING, code, text.take(300))
        // Google répond 400, et non 401, à une clé qui n'existe pas.
        in 400..499 -> throw Fault(if ("API_KEY_INVALID" in text || "API key not valid" in text) Fault.Kind.KEY else Fault.Kind.REFUSED, code, text.take(300))
        else -> throw Fault(Fault.Kind.SERVER, code, text.take(300))
    }

    private suspend fun send(url: String, headers: Map<String, String>, json: String?, timeout: Int): String = carrier?.let { val (c, t) = it(url, headers, json); judge(c, t) } ?: call(url, "application/json", 9_000, timeout, headers) { c ->
        // Une clé ne suit jamais une redirection vers un autre site.
        if (headers.isNotEmpty()) c.instanceFollowRedirects = false
        if (json != null) { c.setRequestProperty("Content-Type", "application/json"); c.post(json) }
        val code = c.responseCode; count(url, c, code)
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.let { c.plain(it).whole(40_000_000).toString("UTF-8") }.orEmpty()
        judge(code, text, c.getHeaderField("retry-after")?.trim()?.toDoubleOrNull()?.let { Math.ceil(it).toInt() } ?: 0)
    }

    /** Des octets bruts, d'un service ouvert et sans clé : ni gardés, ni lus comme du texte. @param body envoyé tel quel, s'il y en a un. */
    suspend fun bytes(url: String, body: String? = null, headers: Map<String, String> = emptyMap(), timeout: Int = 6_000): ByteArray = carrier?.let { val (c, t) = it(url, headers, body); judge(c, t).toByteArray(Charsets.ISO_8859_1) } ?: call(url, "*/*", timeout, timeout, headers) { c ->
        if (body != null) c.post(body)
        val code = c.responseCode; count(url, c, code); if (code !in 200..299) judge(code, "")
        c.plain(c.inputStream).whole(16_000_000).toByteArray()
    }
    /** Tout ce qui arrive, tant que cela reste raisonnable : un serveur déréglé ne doit pas vider la mémoire du téléphone. */
    private fun java.io.InputStream.whole(most: Int) = java.io.ByteArrayOutputStream(65_536).also { o -> use { s -> val b = ByteArray(32_768); while (true) { val n = s.read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > most) throw IOException("trop gros") } } }

    /** Un gros fichier, écrit à mesure qu'il arrive. Coupé, il reprend où il en était. @param tell ce qui est là, puis ce qui est attendu, en octets. */
    suspend fun file(url: String, to: java.io.File, tell: (Long, Long) -> Unit) { val have = to.length()
        // Ici, et seulement ici, on attend que l'écriture s'arrête vraiment : deux reprises ne doivent jamais écrire le même fichier.
        runInterruptible(Dispatchers.IO) { talk(url, "*/*", 15_000, 30_000, if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap()) { c -> c.setRequestProperty("Accept-Encoding", "identity"); val code = c.responseCode; count(url, c, code)
            if (code == 416) { to.delete(); throw Fault(Fault.Kind.SERVER, code) }; if (code !in 200..299) judge(code, ""); val on = code == 206; var got = if (on) have else 0L; val all = if (c.contentLengthLong < 0) 0L else c.contentLengthLong + got
            java.io.FileOutputStream(to, on).use { o -> c.inputStream.use { s -> val b = ByteArray(65_536); var last = 0L; while (true) { val n = s.read(b); if (n < 0) break; o.write(b, 0, n); got += n; if (Thread.interrupted()) throw java.io.InterruptedIOException(); val t = System.currentTimeMillis(); if (t - last > 120) { last = t; tell(got, all) } } } }; tell(got, all) } } }

    /** Un appel qui ne retient personne : annulé, celui qui attendait repart aussitôt, et la connexion se ferme derrière lui. */
    private suspend fun <T> call(url: String, accept: String, connect: Int, read: Int, headers: Map<String, String>, f: (HttpURLConnection) -> T): T = suspendCancellableCoroutine { k -> val wire = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>()
        k.invokeOnCancellation { wire.get()?.let { c -> sky.launch { runCatching { c.disconnect() } } } }
        sky.launch { val r = runCatching { talk(url, accept, connect, read, headers) { c -> wire.set(c); if (!k.isActive) throw Fault(Fault.Kind.SLOW); f(c) } }; if (k.isActive) k.resumeWith(r) } }
    /** De bout en bout : ce que l'application dit d'elle, ce qui a raté dit simplement, et la connexion refermée. @param connect le temps laissé au serveur pour répondre. @param read puis pour chaque morceau. */
    private fun <T> talk(url: String, accept: String, connect: Int, read: Int, headers: Map<String, String>, f: (HttpURLConnection) -> T): T {
        require(url.startsWith("https://")); val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = connect; c.readTimeout = read; c.setRequestProperty("User-Agent", "Around/$version (+$HOME)"); c.setRequestProperty("Accept", accept); c.setRequestProperty("Accept-Encoding", "gzip")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }; return f(c)
        } catch (e: Fault) { throw e
        } catch (e: SocketTimeoutException) { throw Fault(Fault.Kind.SLOW)
        } catch (e: java.io.InterruptedIOException) { throw e
        } catch (e: IOException) { throw Fault(Fault.Kind.OFFLINE, 0, e.javaClass.simpleName)
        } finally { c.disconnect() }
    }
    private fun HttpURLConnection.post(body: String) { requestMethod = "POST"; doOutput = true; outputStream.use { it.write(body.toByteArray()) } }
    /** Ce que le serveur envoie, décompressé s'il le faut. */
    private fun HttpURLConnection.plain(s: java.io.InputStream): java.io.InputStream = if (contentEncoding.equals("gzip", true)) GZIPInputStream(s, 32_768) else s

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    fun q(vararg p: Pair<String, Any?>): String = p.filter { it.second != null && it.second != "" }.joinToString("&") { "${enc(it.first)}=${enc(it.second.toString())}" }
}
