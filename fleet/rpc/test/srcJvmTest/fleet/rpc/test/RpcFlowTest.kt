package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.core.DeferredSerializer
import fleet.rpc.core.FlowSerializer
import fleet.rpc.core.RpcException
import fleet.rpc.remoteApiDescriptor
import fleet.util.async.consumeToChannelIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RpcFlowTest {

  @Serializable
  data class CancellableFlow(
    @Serializable(with = FlowSerializer::class)
    val flow: Flow<Int>,
    @Serializable(with = DeferredSerializer::class)
    val cancelled: Deferred<Unit>,
  )

  @Rpc
  interface FlowTestApi : RemoteApi<Unit> {
    suspend fun returnFlow(from: Int, to: Int): Flow<Int>
    suspend fun slowFlow(from: Int, to: Int): CancellableFlow
    suspend fun verySlowFlow(): CancellableFlow
    suspend fun failedFlow(): Flow<Unit>

    suspend fun wasColdFlowInitialized(): Boolean
    fun returnColdFlow(from: Int, to: Int): Flow<Int>
  }

  class FlowTestApiImpl : FlowTestApi {
    override suspend fun returnFlow(from: Int, to: Int): Flow<Int> {
      return flow {
        for (i in from..to) {
          emit(i)
        }
      }
    }

    override suspend fun slowFlow(from: Int, to: Int): CancellableFlow {
      val cancelled = CompletableDeferred<Unit>()
      val flow = flow {
        for (i in from..to) {
          delay(1)
          emit(i)
        }
      }.onCompletion { cancelled.complete(Unit) }
      return CancellableFlow(flow, cancelled)
    }

    override suspend fun verySlowFlow(): CancellableFlow {
      val cancelled = CompletableDeferred<Unit>()
      val flow = flow<Int> {
        delay(10000)
      }.onCompletion { cancelled.complete(Unit) }
      return CancellableFlow(flow, cancelled)
    }

    override suspend fun failedFlow(): Flow<Unit> {
      return flow {
        throw RuntimeException()
      }
    }

    var syncFlowInitialized = false
    override suspend fun wasColdFlowInitialized(): Boolean {
      return syncFlowInitialized
    }

    override fun returnColdFlow(from: Int, to: Int): Flow<Int> {
      return flow {
        syncFlowInitialized = true
        for (i in from..to) {
          emit(i)
        }
      }
    }
  }

  @Test
  fun `receive flow from remote`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val f = proxy.returnFlow(0, 10)
      assertEquals((0..10).toList(), f.toList())
    }
  }

  @Test
  fun `receive non-suspend flow from remote`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val f = proxy.returnColdFlow(0, 10)
      assertEquals((0..10).toList(), f.toList())
    }
  }

  @Test
  fun `non-suspend flow is a cold flow`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val flow = proxy.returnColdFlow(0, 10_000)
      assertFalse(proxy.wasColdFlowInitialized())
      flow.collect()
      assertTrue(proxy.wasColdFlowInitialized())
    }
  }

  @Test
  fun `cancel flow on client`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val (flow, cancelled) = proxy.slowFlow(0, 10_000)
      val job = launch { flow.collect() }
      delay(10)
      job.cancel()
      cancelled.await()
    }
  }

  @Test
  fun `cancel suspended flow on client`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val (flow, cancelled) = proxy.verySlowFlow()
      val job = launch { flow.collect() }
      delay(10)
      job.cancel()
      cancelled.await()
    }
  }

  @Test
  fun `cancel flow converted into channel eagerly`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val (flow, cancelled) = proxy.verySlowFlow()
      launch {
        flow.consumeToChannelIn(this)
        currentCoroutineContext().cancel()
      }
      cancelled.await()
    }
  }

  @Test
  fun `cancel flow converted into channel eagerly by cancelling channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val (flow, cancelled) = proxy.verySlowFlow()
      launch {
        val channel = flow.consumeToChannelIn(this)
        channel.cancel()
      }
      cancelled.await()
    }
  }

  @Test
  fun `failed flow`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<FlowTestApi>())
      val flow = proxy.failedFlow()
      assertFailsWith<RpcException> { flow.collect() }
    }
  }
}