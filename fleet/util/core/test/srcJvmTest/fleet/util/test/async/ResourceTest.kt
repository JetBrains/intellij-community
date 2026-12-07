package fleet.util.test.async

import fleet.util.async.SharingMode
import fleet.util.async.async
import fleet.util.async.resourceCache
import fleet.util.async.flatMap
import fleet.util.async.map
import fleet.util.async.onContext
import fleet.util.async.ResourceStoppedException
import fleet.util.async.resource
import fleet.util.async.shareIn
import fleet.util.async.use
import fleet.util.async.withCoroutineScope
import fleet.util.async.withSupervisor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class ResourceTest {

  private class ContextMarker(val marker: String) : CoroutineContext.Element {
    override val key: CoroutineContext.Key<*>
      get() = ContextMarker

    companion object : CoroutineContext.Key<ContextMarker>
  }

  @Test
  fun `test map`() {
    test {
      resource { cc -> cc("first") }
        .map { "$it+second" }
        .use {
          assertEquals("first+second", it)
        }
    }
  }

  @Test
  fun `error on resource scope will cancel the client`() {
    test {
      assertFailsWith<ResourceFailedException> {
        val barrier = Job()
        resource { cc ->
          launch {
            barrier.join()
            throw ResourceFailedException()
          }.use {
            cc("first")
          }
        }.use {
          barrier.complete()
          awaitCancellation()
        }
      }
    }
  }


  @Test
  fun `test flatMap`() {
    test {
      resource { cc -> cc("first") }
        .flatMap { resource { cc -> cc("$it+second") } }
        .use {
          assertEquals("first+second", it)
        }
    }
  }

  @Test
  fun `resource doesn't pollute user context`() {
    test {
      val resource = resource { cc ->
        assertEquals("test", currentCoroutineContext()[ContextMarker]?.marker)
        withContext(ContextMarker("resource")) {
          cc(Unit)
        }
      }
      withContext(ContextMarker("test")) {
        resource.use {
          assertEquals("test", currentCoroutineContext()[ContextMarker]?.marker)
        }
      }
    }
  }

  @Test
  fun `test onContext`() {
    test {
      val resource = resource { cc ->
        cc(currentCoroutineContext()[ContextMarker]?.marker)
      }
      resource.onContext(ContextMarker("context")).use {
        assertEquals("context", it)
      }
    }
  }

  @Test
  fun `eager sharing`() {
    test {
      val incarnation = AtomicInteger(0)

      withCoroutineScope { scope ->
        val stateFlow = MutableStateFlow("not started")
        val shared = resource { cc ->
          stateFlow.value = "started ${incarnation.incrementAndGet()}"
          cc(Unit).also {
            stateFlow.value = "stopping"
          }
        }.shareIn(scope, SharingMode.Eager)
        waiting("shared resource to start") { ctx ->
          stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 1" }
        }
        shared.use {
          assertEquals("started 1", stateFlow.value)
        }
        shared.use {
          assertEquals("started 1", stateFlow.value)
        }
      }
    }
  }

  @Test
  fun `lazy sharing`() {
    test {
      withCoroutineScope { scope ->
        val incarnation = AtomicInteger(0)
        val stateFlow = MutableStateFlow("not started")
        val shared = resource { cc ->
          stateFlow.value = "started ${incarnation.incrementAndGet()}"
          cc(Unit).also {
            stateFlow.value = "stopping"
          }
        }.shareIn(scope, SharingMode.Lazy())
        assertEquals("not started", stateFlow.value)
        shared.use {
          waiting("shared resource to start") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 1" }
          }
        }
        assertEquals("started 1", stateFlow.value)
        shared.use {
          assertEquals("started 1", stateFlow.value)
        }
      }
    }
  }

  @Test
  fun `whileSubscribed sharing`() {
    test {
      withCoroutineScope { scope ->
        val incarnation = AtomicInteger(0)
        val stateFlow = MutableStateFlow("not started")
        val shared = resource { cc ->
          stateFlow.value = "started ${incarnation.incrementAndGet()}"
          cc(Unit).also {
            stateFlow.value = "stopping"
          }
        }.shareIn(scope, SharingMode.WhileUsed())
        assertEquals("not started", stateFlow.value)
        val barrier1 = Job()
        val barrier2 = Job()
        coroutineScope {
          launch {
            shared.use {
              waiting("shared resource to start") { ctx ->
                stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 1" }
              }
              barrier1.complete()
              barrier2.join()
            }
          }
          barrier1.join() // resource is used by the coroutine
          assertEquals("started 1", stateFlow.value)
          shared.use { assertEquals("started 1", stateFlow.value) }
          assertEquals("started 1", stateFlow.value)
          barrier2.complete() // signal the coroutine to release the resource
          waiting("shared resource to stop") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "stopping" }
          }
        }
        shared.use {
          waiting("shared resource to restart") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 2" }
          }
        }
      }
    }
  }

  @Test
  fun `whileUsed with timeout does not stop resource immediately`() {
    test {
      withCoroutineScope { scope ->
        val incarnation = AtomicInteger(0)
        val stateFlow = MutableStateFlow("not started")
        val shared = resource { cc ->
          stateFlow.value = "started ${incarnation.incrementAndGet()}"
          cc(Unit).also {
            stateFlow.value = "stopping"
          }
        }.shareIn(scope, SharingMode.WhileUsed(stopTimeout = 500.milliseconds))
        assertEquals("not started", stateFlow.value)
        shared.use {
          waiting("shared resource to start") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 1" }
          }
        }
        // resource must still be alive after the last consumer leaves
        delay(100.milliseconds)
        assertEquals("started 1", stateFlow.value)
        // reuse it — should be the same incarnation, no restart
        shared.use {
          assertEquals("started 1", stateFlow.value)
        }
      }
    }
  }

  @Test
  fun `whileUsed with timeout stops resource after timeout elapses`() {
    test {
      withCoroutineScope { scope ->
        val incarnation = AtomicInteger(0)
        val stateFlow = MutableStateFlow("not started")
        val shared = resource { cc ->
          stateFlow.value = "started ${incarnation.incrementAndGet()}"
          cc(Unit).also {
            stateFlow.value = "stopping"
          }
        }.shareIn(scope, SharingMode.WhileUsed(stopTimeout = 100.milliseconds))
        assertEquals("not started", stateFlow.value)
        shared.use {
          waiting("shared resource to start") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 1" }
          }
        }
        // wait for the timeout to elapse
        waiting("shared resource to stop after timeout") { ctx ->
          stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "stopping" }
        }
        // using it again must start a new incarnation
        shared.use {
          waiting("shared resource to restart") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 2" }
          }
        }
      }
    }
  }

  @Test
  fun `whileUsed with timeout keeps resource alive when new consumer arrives during timeout`() {
    test {
      withCoroutineScope { scope ->
        val incarnation = AtomicInteger(0)
        val stateFlow = MutableStateFlow("not started")
        val shared = resource { cc ->
          stateFlow.value = "started ${incarnation.incrementAndGet()}"
          cc(Unit).also {
            stateFlow.value = "stopping"
          }
        }.shareIn(scope, SharingMode.WhileUsed(stopTimeout = 200.milliseconds))
        assertEquals("not started", stateFlow.value)
        // first consumer starts the resource
        shared.use {
          waiting("shared resource to start") { ctx ->
            stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "started 1" }
          }
        }
        // timeout is ticking, wait a bit but not enough for it to elapse
        delay(100.milliseconds)
        assertEquals("started 1", stateFlow.value)
        // second consumer arrives during timeout, holds the resource past the original timeout
        shared.use {
          assertEquals("started 1", stateFlow.value)
          // hold it beyond the original timeout deadline
          delay(200.milliseconds)
          // still the same incarnation — timeout was cancelled when we arrived
          assertEquals("started 1", stateFlow.value)
        }
        // now the second consumer left — a new timeout starts
        // resource must still be alive briefly
        assertNotEquals("stopping", stateFlow.value)
        // eventually it stops
        waiting("shared resource to stop after second timeout") { ctx ->
          stateFlow.onEach { ctx.updateDetails("current: $it") }.first { it == "stopping" }
        }
      }
    }
  }

  @Test
  fun `stop interrupts the current consumer and fails new ones`() {
    test {
      withCoroutineScope { scope ->
        val shared = resource { cc -> cc(Unit) }.shareIn(scope, SharingMode.WhileUsed())
        val started = Job()
        val consumerFailure = CompletableDeferred<Throwable>()
        scope.launch {
          try {
            shared.use {
              started.complete()
              awaitCancellation()
            }
          }
          catch (ex: Throwable) {
            consumerFailure.complete(ex)
          }
        }
        started.join()
        shared.stop()
        // the in-flight consumer must observe the stop
        assertFailsWith<ResourceStoppedException> { throw consumerFailure.await() }
        // and any new consumer must fail too
        assertFailsWith<ResourceStoppedException> { shared.use { error("unreachable") } }
      }
    }
  }

  @Test
  fun `a gracefully stopped resource shuts itself down and cannot be restarted`() {
    test {
      withCoroutineScope { scope ->
        val incarnation = AtomicInteger(0)
        // completes once the resource recipe has run its shutdown
        val shutDown = Job()
        val shared = resource<Int> { cc ->
          cc(incarnation.incrementAndGet()).also { shutDown.complete() }
        }.shareIn(scope, SharingMode.Eager)
        shared.stop()
        // a graceful stop lets the resource shut itself down rather than cancelling it
        shutDown.join()
        // the final iteration is over: the resource must not be restarted on a new consumer
        assertFailsWith<ResourceStoppedException> { shared.use { error("unreachable") } }
        assertEquals(1, incarnation.get())
      }
    }
  }

  @Test
  fun `resourceCache evicts the entry once the resource is no longer used`() {
    test {
      withCoroutineScope { scope ->
        resourceCache<String, String> { key -> resource { cc -> cc("value-$key") } }.use { cache ->
          cache.get("a").use {
            assertEquals("value-a", it)
            // while there is a live consumer the key is obviously retained
            assertEquals(setOf("a"), cache.retainedKeys())
          }

          // the only consumer is gone: with WhileUsed + zero timeout the resource stops,
          // and once it has terminated the map entry must not linger
          waiting("entry to be evicted once the resource stops") {
            while (cache.retainedKeys().isNotEmpty()) {
              delay(10.milliseconds)
            }
          }
          assertEquals(emptySet(), cache.retainedKeys())
        }
      }
    }
  }

  @Test
  fun `resourceCache evicts the entry after the stop timeout elapses`() {
    test {
      withCoroutineScope { scope ->
        resourceCache<String, String>(stopTimeout = 100.milliseconds) { key -> resource { cc -> cc("value-$key") } }.use { cache ->
          cache.get("a").use {
            assertEquals("value-a", it)
          }
          // with a non-zero timeout the entry is kept warm for a while after the last consumer leaves
          assertEquals(setOf("a"), cache.retainedKeys())
          // ...but once the timeout elapses and the resource terminates, the entry must be evicted
          waiting("entry to be evicted after the stop timeout") {
            while (cache.retainedKeys().isNotEmpty()) {
              delay(10.milliseconds)
            }
          }
          assertEquals(emptySet(), cache.retainedKeys())
        }
      }
    }
  }

  @Test
  fun `resourceCache evicts the entry when the resource fails`() {
    test {
      withCoroutineScope { scope ->
        resourceCache<String, String> { key -> resource<String> { throw ResourceFailedException() } }.use { cache ->
          // the failing resource propagates its error to the consumer
          assertFailsWith<ResourceFailedException> {
            cache.get("a").use { error("unreachable") }
          }
          // a failed resource must not linger in the cache: once it has terminated the map entry must be evicted
          waiting("entry to be evicted once the resource fails") {
            while (cache.retainedKeys().isNotEmpty()) {
              delay(10.milliseconds)
            }
          }
          assertEquals(emptySet(), cache.retainedKeys())
        }
      }
    }
  }

  private class ResourceFailedException : Throwable()

  @Test
  fun `failed shared resource propagates errors to all new consumers`() {
    test {
      withSupervisor { supervisor ->
        val failedImmediately = resource<Unit> { throw ResourceFailedException() }.shareIn(supervisor)
        assertFailsWith<ResourceFailedException> { failedImmediately.use { error("unreachable") } }

        val barrier = Job()
        val failedWhileInUse = resource { cc ->
          launch {
            barrier.join()
            throw ResourceFailedException()
          }
          cc(Unit)
        }.shareIn(supervisor)

        assertFailsWith<ResourceFailedException> {
          failedWhileInUse.use {
            // we have our Unit, signal the resource to break
            barrier.complete()
            awaitCancellation()
          }
        }
        // it is poisoned now
        assertFailsWith<ResourceFailedException> {
          failedWhileInUse.use { error("unreachable") }
        }
      }
    }
  }

  @Test
  fun `whileUsed with timeout restarts a failed resource on the next use`() {
    test {
      withSupervisor { supervisor ->
        val attempts = AtomicInteger(0)
        val shared = resource { cc ->
          val attempt = attempts.incrementAndGet()
          if (attempt == 1) throw ResourceFailedException()
          cc(attempt)
        }.shareIn(supervisor, SharingMode.WhileUsed(stopTimeout = 10.minutes, restartOnFailure = true))

        assertFailsWith<ResourceFailedException> { shared.use { error("unreachable") } }
        // the failure must not be cached for the stop timeout: an immediate retry gets a fresh resource
        assertEquals(2, shared.use { it })
      }
    }
  }

  @Test
  fun `whileUsed with timeout replays a failure within the window by default`() {
    test {
      withSupervisor { supervisor ->
        val attempts = AtomicInteger(0)
        val shared = resource { cc ->
          val attempt = attempts.incrementAndGet()
          if (attempt == 1) throw ResourceFailedException()
          cc(attempt)
        }.shareIn(supervisor, SharingMode.WhileUsed(stopTimeout = 10.minutes))

        assertFailsWith<ResourceFailedException> { shared.use { error("unreachable") } }
        // without restartOnFailure the failed resource is kept for the stop timeout and replayed to retries
        assertFailsWith<ResourceFailedException> { shared.use { error("unreachable") } }
        assertEquals(1, attempts.get())
      }
    }
  }

  @Test
  fun `whileUsed with timeout restarts a resource that died while idle`() {
    test { restartsAfterDyingWhileIdle(SharingMode.WhileUsed(stopTimeout = 10.minutes, restartOnFailure = true)) }
  }

  @Test
  fun `lazy restarts a failed resource on the next use`() {
    test {
      withSupervisor { supervisor ->
        val attempts = AtomicInteger(0)
        val shared = resource { cc ->
          val attempt = attempts.incrementAndGet()
          if (attempt == 1) throw ResourceFailedException()
          cc(attempt)
        }.shareIn(supervisor, SharingMode.Lazy(restartOnFailure = true))

        assertFailsWith<ResourceFailedException> { shared.use { error("unreachable") } }
        // a lazy resource is kept for the whole scope, but a dead one must be dropped rather than replayed
        assertEquals(2, shared.use { it })
      }
    }
  }

  @Test
  fun `lazy replays a failure by default`() {
    test {
      withSupervisor { supervisor ->
        val attempts = AtomicInteger(0)
        val shared = resource { cc ->
          val attempt = attempts.incrementAndGet()
          if (attempt == 1) throw ResourceFailedException()
          cc(attempt)
        }.shareIn(supervisor, SharingMode.Lazy())

        assertFailsWith<ResourceFailedException> { shared.use { error("unreachable") } }
        // without restartOnFailure the failure stays terminal for the lifetime of the scope
        assertFailsWith<ResourceFailedException> { shared.use { error("unreachable") } }
        assertEquals(1, attempts.get())
      }
    }
  }

  @Test
  fun `lazy restarts a resource that died while idle`() {
    test { restartsAfterDyingWhileIdle(SharingMode.Lazy(restartOnFailure = true)) }
  }

  @Test
  fun `resourceCache with a stop timeout evicts the entry when the resource fails`() {
    test {
      withCoroutineScope { scope ->
        resourceCache<String, String>(stopTimeout = 10.minutes, restartOnFailure = true) { _ -> resource<String> { throw ResourceFailedException() } }.use { cache ->
          assertFailsWith<ResourceFailedException> {
            cache.get("a").use { error("unreachable") }
          }
          // the failed resource must not stay cached for the stop timeout: the entry is evicted as soon as the consumer leaves
          waiting("entry to be evicted once the resource fails") {
            while (cache.retainedKeys().isNotEmpty()) {
              delay(10.milliseconds)
            }
          }
          assertEquals(emptySet(), cache.retainedKeys())
        }
      }
    }
  }

  @Test
  fun `lazy async starts lazily`() {
    test {
      val stateFlow = MutableStateFlow("not started")
      val lazyAsync = resource { cc ->
        stateFlow.value = "started"
        cc(Unit).also {
          stateFlow.value = "stopping"
        }
      }.async(lazy = true)

      assertEquals("not started", stateFlow.value)
      lazyAsync.use { def ->
        assertEquals("not started", stateFlow.value)
        def.await()
        assertEquals("started", stateFlow.value)
      }
      assertEquals("stopping", stateFlow.value)
    }
  }

  @Test
  fun `lazy async does not start if not awaited`() {
    test {
      val stateFlow = MutableStateFlow("not started")
      val lazyAsync = resource { cc ->
        stateFlow.value = "started"
        cc(Unit).also {
          stateFlow.value = "stopping"
        }
      }.async(lazy = true)

      assertEquals("not started", stateFlow.value)
      lazyAsync.use {
        assertEquals("not started", stateFlow.value)
      }
      assertEquals("not started", stateFlow.value)
    }
  }

  @Test
  fun `guarantee that resource is disposed only after body and its children have finised`() {
    test {
      repeat(50) {
        coroutineScope {
          val barrier = Job()
          launch {
            resource { cc ->
              val disposed = AtomicBoolean(false)
              try {
                cc(disposed)
              }
              finally {
                disposed.store(true)
              }
            }.use { disposed ->
              barrier.complete()
              while (true) {
                check(!disposed.load()) { "Observed atomic in disposed state" }
                yield()
              }
            }
          }.use {
            barrier.join()
          }
        }
      }
    }
  }

  @Test
  fun `resource initialization is cancellable`() {
    test {
      repeat(50) {
        val barrier = Job()
        val job = launch {
          resource { cc ->
            barrier.complete()
            awaitCancellation()
            @Suppress("UNREACHABLE_CODE")
            cc(Unit)
          }.use {
            awaitCancellation()
          }
        }
        barrier.join()
        job.cancelAndJoin()
      }
    }
  }

  @Test
  fun `resource finalization is cancellable`() {
    test {
      repeat(50) {
        val barrier = Job()
        val job = launch {
          resource { cc ->
            try {
              cc(Unit)
            }
            finally {
              awaitCancellation()
            }
          }.use {
            barrier.complete()
          }
        }
        barrier.join()
        job.cancelAndJoin()
      }
    }
  }

  /**
   * Both restarting modes keep a resource nobody uses — [SharingMode.WhileUsed] for its stop timeout, [SharingMode.Lazy]
   * for the rest of the scope — so a resource dying while parked must be noticed by the consumer that comes next.
   */
  private suspend fun restartsAfterDyingWhileIdle(sharing: SharingMode) {
    withSupervisor { supervisor ->
      val attempts = AtomicInteger(0)
      val dieWhileIdle = Job()
      val shared = resource { cc ->
        val attempt = attempts.incrementAndGet()
        if (attempt == 1) {
          launch {
            dieWhileIdle.join()
            throw ResourceFailedException()
          }
        }
        cc(attempt)
      }.shareIn(supervisor, sharing)

      assertEquals(1, shared.use { it })
      dieWhileIdle.complete()
      waiting("the idle resource to be restarted after dying") {
        while (true) {
          val value = try {
            shared.use { it }
          }
          catch (ex: ResourceFailedException) {
            // the retry raced with the failure still unwinding; the next use must restart
            null
          }
          if (value == 2) break
          delay(10.milliseconds)
        }
      }
    }
  }
}