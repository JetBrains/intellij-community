package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.durable
import fleet.rpc.core.RemoteResource
import fleet.rpc.core.RemoteResourceConsumedException
import fleet.rpc.remoteApiDescriptor
import fleet.util.async.Resource
import fleet.util.async.resource
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class RpcResourceTest {
  @Rpc
  interface TestResource : RemoteResource {
    suspend fun currentValue(): Int
    fun nestedResource(): Resource<TestResource>
    fun flow(): Flow<Int>
  }

  class TestResourceImpl : TestResource {
    override suspend fun currentValue(): Int {
      return 10
    }

    override fun nestedResource(): Resource<TestResource> {
      return resource {
        it(TestResourceImpl())
      }
    }

    override fun flow(): Flow<Int> {
      return flow {
        (1..100).forEach {
          emit(it)
          delay(1000)
        }
      }
    }
  }

  @Rpc
  interface DisposableResource : RemoteResource {
    fun nested(): Resource<DisposableResource>
  }

  class DisposableResourceImpl(val disposeCallback: CompletableJob) : DisposableResource {
    override fun nested(): Resource<DisposableResource> {
      return resource {
        try {
          it(DisposableResourceImpl(disposeCallback))
        } finally {
          disposeCallback.complete()
        }
      }
    }
  }

  @Rpc
  interface ResourceTestApi : RemoteApi<Unit> {
    fun returnResource(): Resource<TestResource>
  }

  class ResourceTestApiImpl : ResourceTestApi {
    override fun returnResource(): Resource<TestResource> {
      return resource {
        val consumed = try {
          it(TestResourceImpl())
        }
        finally {
          delay(100)
        }
        consumed
      }
    }
  }

  @Test
  fun `remote resource gets disposed`() = rpcTest {
    val job = Job()

    withRealRpcClient(mapOf(remoteApiDescriptor<DisposableResource>() to DisposableResourceImpl(job))) { mock, _ ->
      val disposable = mock.mock(remoteApiDescriptor<DisposableResource>())
      disposable.nested().use {
        // should trigger dispose afterwards
        delay(500)
        assertFalse(job.isCompleted)
      }

      // Should be completed eventually, or time out
      job.join()
    }
  }

  @Test
  fun `leaked nested resource cannot be used`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<ResourceTestApi>())
      val resource = proxy.returnResource()

      val leak = resource.use {
        it.nestedResource()
      }

      assertFailsWith<RemoteResourceConsumedException> {
        durable {
          leak.use { }
        }
      }
    }
  }

  @Test
  fun `leaked flow cannot be used`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<ResourceTestApi>())
      val remote = proxy.returnResource()

      val leak = remote.use {
        it.flow()
      }

      assertFailsWith<RemoteResourceConsumedException> {
        leak.collect { }
      }
    }
  }

  @Test
  fun `leaking in outer coroutine should not be possible`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<ResourceTestApi>())
      val remote = proxy.returnResource()

      val remoteDisposed = Job()

      coroutineScope {
        val self = this

        remote.use { res ->
          self.launch {
            remoteDisposed.join()

            // Cold flow does not call RPC (if it does in the future, great! move this in the assertFailsWith)
            val flow = res.flow()

            assertFailsWith<RemoteResourceConsumedException> {
              flow.collect {

              }
            }
          }
        }

        remoteDisposed.complete()
      }
    }
  }

  @Test
  fun `resources nested in another resource gets disposed`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<ResourceTestApi>())
      val remote = proxy.returnResource()

      val childCompleted = Job()
      val parentDisposed = Job()

      coroutineScope {
        val self = this

        remote.use {
          self.launch {
            it.nestedResource().use { nested ->
              // First verify the nested resource works
              nested.currentValue()

              // Wait for disposal of parent resource
              childCompleted.complete()
              parentDisposed.join()

              assertFailsWith<RemoteResourceConsumedException> {
                nested.currentValue()
              }
            }
          }

          // Wait for the child to load resource before disposal
          childCompleted.join()
        }

        parentDisposed.complete()
      }
    }
  }
}