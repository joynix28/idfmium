// SPDX-License-Identifier: MIT
package io.github.joynix28.around

import io.github.joynix28.around.net.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Le réseau comme il est en route : des demandes identiques, d'autres abandonnées, des coupures d'un instant. */
class HttpTest {
    private val n = AtomicInteger(); private var stopped = AtomicInteger()
    @Before @After fun clean() { Http.carrier = null; Http.online = { true }; Http.forget(); n.set(0); stopped.set(0) }
    private fun url() = "https://exemple.test/${System.nanoTime()}"
    private fun serve(wait: Long = 0, f: (Int) -> Pair<Int, String>) { Http.carrier = { _, _, _ -> val i = n.incrementAndGet(); try { if (wait > 0) delay(wait) } catch (e: CancellationException) { stopped.incrementAndGet(); throw e }; f(i) } }
    private suspend fun fault(f: suspend () -> Unit): Fault = try { f(); throw AssertionError("aucune erreur") } catch (e: Fault) { e }

    @Test fun `la meme question posee dix fois ne part qu une fois`() = runBlocking { serve(80) { 200 to "r$it" }; val u = url(); assertEquals(List(10) { "r1" }, List(10) { async { Http.get(u) } }.awaitAll()); assertEquals(1, n.get()); assertEquals("finie, elle repart", "r2", Http.get(u)) }

    @Test fun `celui qui renonce ne prive pas les autres`() = runBlocking { serve(150) { 200 to "oui" }; val u = url(); val first = launch { Http.get(u) }; delay(30); val second = async { Http.get(u) }; delay(30); first.cancelAndJoin(); assertEquals("oui", second.await()); assertEquals(1, n.get()); assertEquals(0, stopped.get()) }

    @Test fun `si plus personne n attend elle s arrete, et tout de suite`() = runBlocking { serve(5_000) { 200 to "trop tard" }; val u = url(); val t = System.nanoTime(); val a = launch { Http.get(u) }; val b = launch { Http.get(u) }; delay(60); a.cancelAndJoin(); assertEquals(0, stopped.get()); b.cancelAndJoin(); withTimeout(1_000) { while (stopped.get() == 0) delay(5) }; assertTrue("sans attendre la réponse", (System.nanoTime() - t) / 1e6 < 2_000)
        serve { 200 to "neuve" }; assertEquals("la suivante n'hérite de rien", "neuve", Http.get(u)) }

    @Test fun `une coupure d un instant ne se voit pas`() = runBlocking {
        for (code in listOf(502, 504)) { n.set(0); serve { if (it == 1) code to "" else 200 to "revenu" }; assertEquals("revenu", Http.get(url())); assertEquals(2, n.get()) }
        n.set(0); Http.carrier = { _, _, _ -> if (n.incrementAndGet() == 1) throw Fault(Fault.Kind.OFFLINE) else 200 to "revenu" }; assertEquals("revenu", Http.get(url())); assertEquals(2, n.get()) }

    @Test fun `deux fois de suite, c est une panne, et elle se dit`() = runBlocking { serve { 502 to "" }; assertEquals(Fault.Kind.SERVER, fault { Http.get(url()) }.kind); assertEquals(2, n.get()) }

    @Test fun `ce qui ne s arrangera pas ne se redemande pas`() = runBlocking {
        for ((code, kind) in listOf(401 to Fault.Kind.KEY, 404 to Fault.Kind.NOTHING, 429 to Fault.Kind.QUOTA, 400 to Fault.Kind.REFUSED, 500 to Fault.Kind.SERVER, 503 to Fault.Kind.SERVER)) { n.set(0); serve { code to "" }; assertEquals("$code", kind, fault { Http.get(url()) }.kind); assertEquals("$code", 1, n.get()) }
        n.set(0); Http.online = { false }; Http.carrier = { _, _, _ -> n.incrementAndGet(); throw Fault(Fault.Kind.OFFLINE) }; assertEquals("sans aucun réseau, inutile d'insister", Fault.Kind.OFFLINE, fault { Http.get(url()) }.kind); assertEquals(1, n.get()) }

    @Test fun `une reponse ressert, mais la memoire ne deborde pas`() = runBlocking { serve { 200 to "r$it" }; val u = url(); assertEquals("r1", Http.get(u, ttl = 60_000)); assertEquals("r1", Http.get(u, ttl = 60_000)); assertEquals("sans durée, elle repart", "r2", Http.get(u))
        val big = "x".repeat(3_000_000); serve { 200 to big }; val l = List(4) { url() }; l.forEach { Http.get(it, ttl = 60_000) }; n.set(0); Http.get(l.last(), ttl = 60_000); assertEquals("la plus récente est encore là", 0, n.get()); Http.get(l.first(), ttl = 60_000); assertEquals("la plus vieille est partie", 1, n.get())
        val huge = "x".repeat(9_000_000); n.set(0); serve { 200 to huge }; val v = url(); Http.get(v, ttl = 60_000); Http.get(v, ttl = 60_000); assertEquals("trop lourde pour être gardée", 2, n.get()) }

    @Test fun `deux cles ne partagent pas leur reponse`() = runBlocking { Http.carrier = { _, h, _ -> delay(60); 200 to h["apikey"].orEmpty() }; val u = url(); val a = async { Http.get(u, mapOf("apikey" to "A")) }; val b = async { Http.get(u, mapOf("apikey" to "B")) }; assertEquals("A" to "B", a.await() to b.await()) }

    @Test fun `le calcul se fait a cote, et rend compte la d ou l on appelle`() = runBlocking { val me = Thread.currentThread(); val home = caller(); var back: Thread? = null; val other = aside { val t = Thread.currentThread(); withContext(home) { back = Thread.currentThread() }; t }; assertNotSame(me, other); assertSame(me, back) }
}
