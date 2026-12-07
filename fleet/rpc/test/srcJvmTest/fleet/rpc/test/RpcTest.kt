package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.RemoteIsCancelledException
import fleet.rpc.client.RpcClientException
import fleet.rpc.core.InstanceId
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class RpcTest {

  @Test
  fun `Fleet should be able to receive 100_000 ints in reasonable time`() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { mock, _ ->
          val n = 100_000
          assertEquals(n, mock.mock<TestApi>(remoteApiDescriptor()).getNInts(n).last())
        }
      }
    }
  }

  @Test
  fun `Fleet should be able to receive 100_000 ints with batching in reasonable time`() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { mock, _ ->
          val n = 100_000
          assertEquals(n, mock.mock<TestApi>(remoteApiDescriptor()).getNIntsBatched(n).last().last())
        }
      }
    }
  }


  @Test
  fun testLoopbackTransport() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          api.mock<TestApi>(remoteApiDescriptor()).answerToAnything("Hey!")
        }
      }
    }
  }

  @Test
  fun testWebsocketTransport() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { mock, _ ->
          assertEquals(42, mock.mock<TestApi>(remoteApiDescriptor()).answerToAnything("Hey!"))
        }
      }
    }
  }

  @Test
  fun testSubscriptions() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { mock, _ ->
          val pongs = Channel<Int>()
          mock.mock<TestApi>(remoteApiDescriptor()).ping(pongs, 100)

          for (i in 1..100) {
            assertEquals(i, pongs.receive())
          }
        }
      }
    }
  }

  @Rpc
  interface EqualsHashcodeToString : RemoteApi<Unit> {
    data object Impl : EqualsHashcodeToString
  }

  @Test
  fun testProxyEqualsHashCodeToString() {

    rpcTest {
      val services: ServicesMap = mapOf(remoteApiDescriptor<EqualsHashcodeToString>() to EqualsHashcodeToString.Impl)
      withFakeRpc(services) { api ->
        val proxy = api.mock(remoteApiDescriptor<EqualsHashcodeToString>())
        proxy.hashCode()
        assertNotEquals(proxy, Any())
        proxy.toString()
      }
    }
  }

  @Test
  fun testNullables() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          assertEquals(1, api.mock<TestApi>(remoteApiDescriptor()).nullable(1))
          assertNull(api.mock<TestApi>(remoteApiDescriptor()).nullable(null))
        }
      }
    }
  }

  @Test
  fun testNullableLists() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          assertNull(api.mock<TestApi>(remoteApiDescriptor()).nullableList(null))

          assertEquals(emptyList(), api.mock<TestApi>(remoteApiDescriptor()).nullableList(emptyList()))
          assertEquals(listOf(1), api.mock<TestApi>(remoteApiDescriptor()).nullableList(listOf(1)))
        }
      }
    }
  }

  @Test
  fun testException() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          assertRpcExceptionStartsWith(
            expectedMessage = "Remote call <fleet.rpc.test.TestApi") {
            api.mock<TestApi>(remoteApiDescriptor()).throwsIllegalArgument("me")
          }

          assertRpcExceptionStartsWith(
            expectedMessage = "Remote call <fleet.rpc.test.TestApi") {
            api.mock<TestApi>(remoteApiDescriptor()).throwsThrowable("me")
          }

          assertRpcExceptionStartsWith(
            expectedMessage = "Remote call <fleet.rpc.test.TestApi") {
            api.mock<TestApi>(remoteApiDescriptor()).throwsUNSTOPPABLEThrowable("me")
          }
        }
      }
    }
  }

  @Test
  fun cancelllationInMethodBodyIsPropagatedAsRemoteIsCancelled() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          assertFailsWith<RemoteIsCancelledException> {
            api.mock<TestApi>(remoteApiDescriptor()).throwsCancellationException()
          }
        }
      }
    }
  }

  @Test
  fun testByteArraySerialization() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          api.mock<TestApi>(remoteApiDescriptor()).bytes("hello".toByteArray())
          api.mock<TestApi>(remoteApiDescriptor()).nullableBytes(null)
          api.mock<TestApi>(remoteApiDescriptor()).nullableBytes("hello".toByteArray())
        }
      }
    }
  }

  @Test
  fun `rejecting new calls when client is terminated`() =
    rpcTest {
      var leakedMock: MockApis? = null
      withRealRpcClient { mock, _ ->
        leakedMock = mock
      }

      assertExceptionStartsWith(RuntimeException::class, "RequestQueue is terminated") {
        leakedMock!!.mock<TestApi>(remoteApiDescriptor()).answerToAnything("hi")
      }
    }

  @Test
  fun `canceling existing calls when client is terminated`() =
    rpcTest {
      supervisorScope {
        val outOfScope = this
        var leakedCall: Deferred<Unit>? = null
        withRealRpcClient { mock, _ ->
          val flag = Channel<Boolean>()
          leakedCall = outOfScope.async { mock.mock<TestApi>(remoteApiDescriptor()).delayForever(flag) }
          flag.receive()
        }
        assertFailsWith<Throwable> { leakedCall!!.await() }
      }
    }

  @Test
  fun testServerCallCancellation() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          val flag = Channel<Boolean>()
          val remote = launch {
            try {
              api.mock<TestApi>(remoteApiDescriptor()).delayForever(flag)
            }
            catch (e: CancellationException) {
              throw e
            }

            fail("Shall not pass here")
          }.apply {
            invokeOnCompletion { cause: Throwable? ->
              if (cause != null && cause !is CancellationException) {
                throw cause
              }
            }
          }

          flag.receive()
          remote.cancelAndJoin()
        }
      }
    }
  }

  @Test
  fun `rpc continuation is called in the correct scope and doesn't block other rpcs`() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          val inContinuation = Semaphore(1)
          val running = AtomicBoolean(true)

          // start a coroutine that block the thread after continuation
          val c1 = async { // make a rpc call
            api.mock<TestApi>(remoteApiDescriptor()).answerToAnything("hello")

            // now we are in the continuation
            // important for test: don't use suspending primitives to signal it, as we want to make sure we have a blocked thread,
            // when the second coroutine is launched
            inContinuation.release()

            // let's block the thread
            while (running.load()) {
            }
          }

          // wait, till the Rpc continuation thread is blocked
          assertTrue(inContinuation.tryAcquire(100, TimeUnit.MILLISECONDS))

          val c2 = async { // make a call
            // and make sure the continuation is executed, even though another call's continuation has blocked its thread.
            api.mock<TestApi>(remoteApiDescriptor()).answerToAnything("hello")
            running.store(false)
          }

          awaitAll(c1, c2)
        }
      }
    }
  }

  @Test
  fun callingNonexistingServiceId() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { mock, client ->
          assertFailsWith<RpcClientException> {
            client.asServiceProxy()
              .proxy(remoteApiDescriptor<TestApi>(), mock.route, InstanceId("random"))
              .answerToAnything("question")
          }
        }
      }
    }
  }

  @Test
  fun tailSuspendCall() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { mock, client ->
          mock.mock<TestApi>(remoteApiDescriptor()).tailCall()
        }
      }
    }
  }
}
