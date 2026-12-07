@file:UseSerializers(DeferredSerializer::class)

package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.core.DeferredSerializer
import fleet.rpc.core.RpcException
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RpcDeferredTest {

  @Serializable
  data class Download(val value: Deferred<Unit>, val cancelled: Deferred<Unit>)

  @Rpc
  interface DeferredTestApi : RemoteApi<Unit> {
    suspend fun upload(d: Deferred<String>): String
    suspend fun clientCancelsUpload(d: Deferred<Unit>)
    suspend fun uploadFails(d: Deferred<Unit>)
    suspend fun remoteCancelsUpload(d: Deferred<Unit>)

    suspend fun downloadAsync(s: String): Deferred<String>
    suspend fun clientCancelsDownload(): Download
    suspend fun downloadFailsAsync(): Deferred<Unit>
  }

  class DeferredTestApiImpl(val scope: CoroutineScope) : DeferredTestApi {
    override suspend fun upload(d: Deferred<String>): String {
      return d.await()
    }

    override suspend fun uploadFails(d: Deferred<Unit>) {
      assertFailsWith<RpcException> { d.await() }
    }

    override suspend fun clientCancelsUpload(d: Deferred<Unit>) {
      assertFailsWith<CancellationException> { d.await() }
    }

    override suspend fun remoteCancelsUpload(d: Deferred<Unit>) {
      delay(10)
      d.cancel()
    }

    override suspend fun downloadAsync(s: String): Deferred<String> {
      return scope.async {
        delay(10)
        s
      }
    }

    override suspend fun clientCancelsDownload(): Download {
      val cancelled = CompletableDeferred<Unit>()
      val value = scope.async {
        try {
          delay(Long.MAX_VALUE)
        }
        catch (ex: CancellationException) {
          cancelled.complete(Unit)
        }
        catch (ex: Throwable) {
          cancelled.completeExceptionally(ex)
        }
        Unit
      }
      return Download(value, cancelled)
    }

    override suspend fun downloadFailsAsync(): Deferred<Unit> {
      val d = CompletableDeferred<Unit>()
      scope.launch {
        delay(10)
        d.completeExceptionally(RuntimeException())
      }
      return d
    }
  }

  @Test
  fun upload() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      val d = async {
        delay(10)
        "Hello"
      }
      val r = proxy.upload(d)
      assertEquals("Hello", r)
    }
  }

  @Test
  fun `upload fails`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      val d = CompletableDeferred<Unit>()
      val r = async { proxy.uploadFails(d) }
      d.completeExceptionally(Throwable())
      r.await()
    }
  }

  @Test
  fun `upload is cancelled`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      val r = async {
        delay(10)
        throw CancellationException()
      }
      proxy.clientCancelsUpload(r)
    }
  }

  @Test
  fun `remote cancels upload`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      coroutineScope {
        val d = async {
          delay(Long.MAX_VALUE)
        }
        proxy.remoteCancelsUpload(d)
      }
    }
  }

  @Test
  fun download() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      val d = proxy.downloadAsync("Hello")
      assertEquals("Hello", d.await())
    }
  }

  @Test
  fun `client cancels download`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      val d = proxy.clientCancelsDownload()
      d.value.cancel()
      d.cancelled.await()
    }
  }

  @Test
  fun `download fails`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock(remoteApiDescriptor<DeferredTestApi>())
      val d = proxy.downloadFailsAsync()
      assertFailsWith<RpcException> { d.await() }
    }
  }
}