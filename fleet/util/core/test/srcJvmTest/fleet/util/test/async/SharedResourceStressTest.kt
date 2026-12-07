package fleet.util.test.async

import fleet.util.async.ResourceStoppedException
import fleet.util.async.SharedResource
import fleet.util.async.SharingMode
import fleet.util.async.resource
import fleet.util.async.shareIn
import fleet.util.async.withCoroutineScope
import fleet.util.async.withSupervisor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class SharedResourceStressTest {

  private class ResourceFailedException : Throwable()

  /**
   * A consumer entering the resource concurrently with its failure must observe that failure, never the
   * "outlived shared resource" diagnostic: the resource publishes its failure strictly before its coroutine
   * completes, so the failure is always the better explanation.
   */
  @Test
  fun `a consumer racing with the resource failure observes the failure`() {
    test { raceConsumersAgainstAlwaysFailingResource(SharingMode.WhileUsed()) }
  }

  /**
   * The same race against a mode that restarts the resource once the failed one is released: an entering consumer
   * gets either a fresh instance or the failure of the instance it joined, and building the replacement under the
   * store lock while others are entering must not surface anything else.
   */
  @Test
  fun `a consumer racing with a restarting resource observes the failure`() {
    test { raceConsumersAgainstAlwaysFailingResource(SharingMode.WhileUsed(stopTimeout = 10.minutes, restartOnFailure = true)) }
  }

  @Test
  fun `a consumer racing with a restarting lazy resource observes the failure`() {
    test { raceConsumersAgainstAlwaysFailingResource(SharingMode.Lazy(restartOnFailure = true)) }
  }

  /**
   * The same race as above, but through an explicit [SharedResource.stop]: the resource publishes its
   * [ResourceStoppedException] strictly before its coroutine completes, so an entering consumer must observe
   * the stop rather than the "outlived shared resource" diagnostic.
   */
  @Test
  fun `a consumer racing with stop observes the stop`() {
    test {
      val racingFor = 4.seconds
      val failures = CopyOnWriteArrayList<Throwable>()
      // one thread more than the failure race above: here the consumers are raced by the coroutine calling stop, which
      // has to find a thread of its own while they are cycling through the resource
      withContext(Dispatchers.Default.limitedParallelism(4)) {
        val started = TimeSource.Monotonic.markNow()
        while (started.elapsedNow() < racingFor) {
          withCoroutineScope { scope ->
            val shared = resource { cc -> cc(Unit) }.shareIn(scope, SharingMode.Lazy())
            coroutineScope {
              val consumers = (0 until 2).map {
                launch {
                  // the stop below is what normally ends this loop; the deadline is only here so that consumers which
                  // outrun the coroutine stopping the resource cannot spin for the rest of the test
                  while (started.elapsedNow() < racingFor) {
                    try {
                      shared.use { }
                    }
                    catch (ex: ResourceStoppedException) {
                      break
                    }
                    catch (ex: CancellationException) {
                      throw ex
                    }
                    catch (ex: Throwable) {
                      failures.add(ex)
                      break
                    }
                  }
                }
              }
              yield()
              shared.stop()
              consumers.forEach { it.join() }
            }
          }
        }
      }
      assertEquals(emptyList(), failures)
    }
  }

  private suspend fun raceConsumersAgainstAlwaysFailingResource(sharing: SharingMode) {
    val racingFor = 4.seconds
    val failures = CopyOnWriteArrayList<Throwable>()
    withContext(Dispatchers.Default.limitedParallelism(2)) {
      withSupervisor { supervisor ->
        val shared = resource<Unit> { cc ->
          launch {
            yield()
            throw ResourceFailedException()
          }
          cc(Unit)
        }.shareIn(supervisor, sharing)
        val started = TimeSource.Monotonic.markNow()
        coroutineScope {
          repeat(2) {
            launch {
              while (started.elapsedNow() < racingFor) {
                try {
                  shared.use { yield() }
                }
                catch (ex: ResourceFailedException) {
                  // expected: the resource always dies of this
                }
                catch (ex: CancellationException) {
                  throw ex
                }
                catch (ex: Throwable) {
                  failures.add(ex)
                }
              }
            }
          }
        }
      }
    }
    assertEquals(emptyList(), failures)
  }
}
