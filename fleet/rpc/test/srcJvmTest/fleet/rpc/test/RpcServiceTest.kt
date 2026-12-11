// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.test

import fleet.rpc.EndpointKind
import fleet.rpc.RemoteApi
import fleet.rpc.RemoteApiDescriptor
import fleet.rpc.Rpc
import fleet.rpc.client.ClientId
import fleet.rpc.client.FleetClient
import fleet.rpc.client.RouteClosedException
import fleet.rpc.client.fleetClient
import fleet.rpc.client.proxy
import fleet.rpc.remoteApiDescriptor
import fleet.rpc.server.ConnectionListener
import fleet.rpc.server.FleetService
import fleet.rpc.server.ServerRequestDispatcher
import fleet.util.UID
import fleet.util.async.use
import fleet.util.async.withSupervisor
import fleet.util.channels.channels
import fleet.util.channels.use
import fleet.util.logging.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.consume
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RpcServiceTest {

  private companion object {
    val logger = logger<RpcServiceTest>()
  }

  @Rpc
  interface ServiceApi : RemoteApi<Unit> {
    suspend fun hi(): String
  }

  class ServiceImpl(val id: Int) : ServiceApi {
    override suspend fun hi(): String {
      return "Hey yourself from $id"
    }
  }

  @Rpc
  interface SlowService : RemoteApi<Unit> {
    suspend fun slowMethod()
  }

  class SlowServiceImpl(
    private val entered: SendChannel<Boolean>,
    private val exceptionReceived: SendChannel<Exception>,
  ) : SlowService {
    override suspend fun slowMethod() {
      try {
        entered.send(true)
        delay(Long.MAX_VALUE)
      }
      catch (e: Exception) {
        // TODO replace with withContext(NonCancellable) when kotlin does not fail with VE on that
        exceptionReceived.trySendBlocking(e).onFailure { throw IllegalStateException(it) }
        throw e
      }
    }
  }

  @Rpc
  interface StreamingService : RemoteApi<Unit> {
    suspend fun stream(incoming: ReceiveChannel<String>, outgoing: SendChannel<String>)
  }

  class StreamingServiceImpl(
    private val scope: CoroutineScope,
    private val finished: Channel<Exception?>? = null,
  ) : StreamingService {
    override suspend fun stream(incoming: ReceiveChannel<String>, outgoing: SendChannel<String>) {
      scope.launch {
        try {
          incoming.consumeEach { item ->
            outgoing.send(item)
          }
          logger.info { "[StreamingServiceImpl] incoming closed" }
          outgoing.close()
          finished?.send(null)
        }
        catch (e: Exception) {
          logger.info { "[StreamingServiceImpl] catch $e" }
          outgoing.close(e)
          // TODO replace with withContext(NonCancellable) when kotlin does not fail with VE on that
          finished?.trySendBlocking(e)?.onFailure { throw IllegalStateException(it) }
        }
      }
    }
  }

  @Rpc
  interface CancellableService : RemoteApi<Unit> {
    suspend fun longCall(stream: SendChannel<String>)
  }

  class CancellableServiceImpl : CancellableService {
    override suspend fun longCall(stream: SendChannel<String>) {
      try {
        stream.send("hello")
        delay(30000)
      }
      catch (ex: CancellationException) {
        // TODO replace with withContext(NonCancellable) when kotlin does not fail with VE on that
        stream.trySendBlocking("cancelled").onFailure { throw IllegalStateException(it) }
      }
      finally {
        stream.close()
      }
    }
  }

  private fun <T : RemoteApi<Unit>> runRpcServiceTest(
    remoteApiDescriptor: RemoteApiDescriptor<T>,
    setup: CoroutineScope.() -> ServicesMap,
    test: suspend CoroutineScope.(T) -> Unit,
  ) {
    rpcServiceTest {
      val services = serviceScope.setup()
      withService(services) { service ->
        withClient { client ->
          test(client.proxy(remoteApiDescriptor, service.serviceId, services.instanceIdOf(remoteApiDescriptor)))
        }
      }
    }
  }

  @Test
  fun `simple service`() =
    runRpcServiceTest<ServiceApi>(remoteApiDescriptor(), { mapOf(remoteApiDescriptor<ServiceApi>() to ServiceImpl(1)) }) { api ->
      assertEquals("Hey yourself from 1", api.hi())
    }

  @Test
  fun testServiceCallWithStream() {
    runRpcServiceTest<StreamingService>(remoteApiDescriptor(), { mapOf(remoteApiDescriptor<StreamingService>() to StreamingServiceImpl(this)) })
    { api ->
      val (sendToRemote, receiveFromTest) = channels<String>()
      val (sendToTest, receiveFromRemote) = channels<String>()
      sendToRemote.use {
        receiveFromRemote.consume {
          api.stream(receiveFromTest, sendToTest)

          val sample = listOf("start", "wearing", "purple")
          for (m in sample) {
            sendToRemote.send(m)
          }
          sendToRemote.close()

          val result = ArrayList<String>()
          receiveFromRemote.consumeEach { m ->
            result.add(m)
          }
          assertEquals(sample, result)
        }
      }
    }
  }

  @Test
  fun testCancel() {
    runRpcServiceTest<CancellableService>(remoteApiDescriptor(), { mapOf(remoteApiDescriptor<CancellableService>() to CancellableServiceImpl()) }) { api ->
      coroutineScope {
        val stream = Channel<String>()
        val job = launch {
          api.longCall(stream)
        }
        assertEquals("hello", stream.receive())
        job.cancelAndJoin()
        assertEquals("cancelled", stream.receive())
      }
    }
  }

  @Test
  fun `canceling requests when client disconnects`() {
    val callEntered = Channel<Boolean>()
    val exception = Channel<Exception>()
    doTestFailingRequests({ mapOf(remoteApiDescriptor<SlowService>() to SlowServiceImpl(callEntered, exception)) }) { service, services ->
      supervisorScope {
        val outOfScope = this
        var leakedCall: Deferred<Unit>? = null
        withClient { client ->
          val slowService = client.proxy<SlowService>(remoteApiDescriptor(), service.serviceId, services.instanceIdOf(remoteApiDescriptor<SlowService>()))
          leakedCall = outOfScope.async {
            slowService.slowMethod()
          }
          assertTrue(callEntered.receive())
        }

        assertTrue(exception.receive() is CancellationException)

        assertFailsWith<Throwable> { leakedCall!!.await() }
      }
    }
  }

  @Test
  fun `canceling streams when service disconnects`() {
    rpcServiceTest {
      val services: ServicesMap = mapOf(remoteApiDescriptor<StreamingService>() to StreamingServiceImpl(serviceScope))
      val serviceId = CompletableDeferred<UID>()
      coroutineScope {
        val serviceJob = launch {
          withService(services) { service ->
            serviceId.complete(service.serviceId)
            awaitCancellation()
          }
        }
        withClient { client ->
          val clientServiceApi = client.proxy<StreamingService>(
            remoteApiDescriptor = remoteApiDescriptor(),
            route = serviceId.await(),
            instanceId = services.instanceIdOf(remoteApiDescriptor<StreamingService>()),
          )

          val input = Channel<String>()
          val echo = Channel<String>()

          clientServiceApi.stream(input, echo)
          serviceJob.cancelAndJoin()

          assertFailsWith<RouteClosedException> { echo.receive() }
        }
      }
    }
  }

  @Test
  fun `canceling streams when client disconnects`() {
    val finished = Channel<Exception?>(1)
    doTestFailingRequests({ mapOf(remoteApiDescriptor<StreamingService>() to StreamingServiceImpl(this, finished)) }) { service, services ->
      withClient { client ->
        val clientServiceApi = client.proxy<StreamingService>(
          remoteApiDescriptor = remoteApiDescriptor(),
          route = service.serviceId,
          instanceId = services.instanceIdOf(remoteApiDescriptor<StreamingService>()),
        )

        val input = Channel<String>(1)
        val echo = Channel<String>(1)

        input.send("hi")
        clientServiceApi.stream(input, echo)
        assertEquals("hi", echo.receive())
      }
      logger.info { "Test client disconnected" }
      // the stream ends normally or with the cancellation of the client, depending on what reaches the service first
      waiting("service coroutine should finish") {
        finished.receive()
      }
    }
  }

  private fun doTestFailingRequests(
    setup: CoroutineScope.() -> ServicesMap,
    test: suspend ServiceTestContext.(FleetService, ServicesMap) -> Unit,
  ) {
    rpcServiceTest {
      repeat(10) {
        val services = serviceScope.setup()
        withService(services) { service ->
          test(service, services)
        }
      }
    }
  }
}

/**
 * A [ServerRequestDispatcher] that service providers and clients reach over an [InMemoryRpcServer].
 */
private class ServiceTestContext(
  private val server: InMemoryRpcServer,
  private val connectedProviders: MutableStateFlow<Set<UID>>,
  /** The scope of the coroutines that service implementations launch. The test cancels it at the end. */
  val serviceScope: CoroutineScope,
) {
  /**
   * Connects a service provider with [services] and runs [body] once the dispatcher has the provider.
   */
  suspend fun withService(services: ServicesMap, body: suspend ServiceTestContext.(FleetService) -> Unit) {
    val providerId = UID.random()
    FleetService.service(
      providerId = providerId,
      transportFactory = server.transportFactory(providerId, EndpointKind.Provider),
      services = services.serviceLocator(),
    ) { service ->
      waiting("$providerId to be ready") {
        connectedProviders.first { providerId in it }
      }
      this@ServiceTestContext.body(service)
    }
  }

  /**
   * Connects a client for [body] and disconnects it after [body].
   */
  suspend fun <T> withClient(body: suspend CoroutineScope.(FleetClient) -> T): T {
    val clientId = ClientId(UID.random())
    return fleetClient(
      clientId = clientId,
      transportFactory = server.transportFactory(clientId.uid, EndpointKind.Client),
      abortOnError = true,
    ).use { client ->
      coroutineScope {
        body(client)
      }
    }
  }
}

private fun rpcServiceTest(body: suspend ServiceTestContext.() -> Unit) {
  rpcTest {
    val connectedProviders = MutableStateFlow(emptySet<UID>())
    val dispatcher = ServerRequestDispatcher(object : ConnectionListener {
      override fun onConnect(kind: EndpointKind, route: UID, socketId: UID, presentableName: String?) {
        if (kind == EndpointKind.Provider) {
          connectedProviders.update { it + route }
        }
      }

      override fun onDisconnect(kind: EndpointKind, route: UID, socketId: UID) {
        if (kind == EndpointKind.Provider) {
          connectedProviders.update { it - route }
        }
      }
    })
    val server = InMemoryRpcServer(dispatcher)
    server.serve().use {
      withSupervisor { serviceScope ->
        ServiceTestContext(server, connectedProviders, serviceScope).body()
      }
    }
  }
}
