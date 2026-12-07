package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.proxy.serviceProxy
import fleet.rpc.client.rpcClient
import fleet.rpc.core.InstanceId
import fleet.rpc.core.RpcException
import fleet.rpc.core.RpcMessage
import fleet.rpc.core.Transport
import fleet.rpc.core.TransportMessage
import fleet.rpc.remoteApiDescriptor
import fleet.rpc.server.MapServiceLocator
import fleet.rpc.server.RpcExecutor
import fleet.rpc.server.RpcExecutorMiddleware
import fleet.rpc.server.ServiceImplementation
import fleet.util.UID
import fleet.util.async.use
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RpcUnknownMethodTest {

  @Rpc
  interface OldApi : RemoteApi<Unit> {
    suspend fun ping(): Int
  }

  @Rpc
  interface NewApi : RemoteApi<Unit> {
    suspend fun ping(): Int
    suspend fun addedMethod(): Int
  }

  private object OldApiImpl : OldApi {
    override suspend fun ping(): Int = 42
  }

  @Test
  fun `call of an unknown method fails and the executor stays alive`() {
    rpcTest {
      withOldApiServer { api, _ ->
        val failure = assertFailsWith<RpcException> { api.addedMethod() }
        assertTrue(failure.message.contains("addedMethod"), failure.message)
        assertEquals(42, api.ping())
      }
    }
  }

  @Test
  fun `unexpected message does not stop the executor`() {
    rpcTest {
      withOldApiServer { api, toServer ->
        toServer(RpcMessage.CallResult(requestId = UID.random(), result = JsonNull))
        assertEquals(42, api.ping())
      }
    }
  }

  private suspend fun withOldApiServer(body: suspend (NewApi, suspend (RpcMessage) -> Unit) -> Unit) {
    val serverOut = Channel<TransportMessage>(Channel.UNLIMITED)
    val serverIn = Channel<TransportMessage>(Channel.UNLIMITED)
    val serverRoute = UID.random()
    val clientRoute = UID.random()
    val serviceId = InstanceId("rpc.unknown.method.test")
    val services = MapServiceLocator(mapOf(serviceId to ServiceImplementation(remoteApiDescriptor<OldApi>(), OldApiImpl, null)))
    coroutineScope {
      launch {
        RpcExecutor.serve(
          services = services,
          route = serverRoute,
          transport = Transport(outgoing = serverOut, incoming = serverIn),
          rpcInterceptor = RpcExecutorMiddleware,
        )
      }.use {
        rpcClient(Transport(outgoing = serverIn, incoming = serverOut), clientRoute, abortOnError = false).use { client ->
          val api = serviceProxy(client).proxy(remoteApiDescriptor<NewApi>(), serverRoute, serviceId)
          val toServer: suspend (RpcMessage) -> Unit = { message ->
            serverIn.send(message.seal(destination = serverRoute, origin = clientRoute))
          }
          withTimeout(30.seconds) {
            body(api, toServer)
          }
        }
      }
    }
  }
}
