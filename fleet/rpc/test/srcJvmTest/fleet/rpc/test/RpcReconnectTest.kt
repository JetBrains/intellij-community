package fleet.rpc.test

import fleet.rpc.EndpointKind
import fleet.rpc.RemoteApi
import fleet.rpc.RemoteApiDescriptor
import fleet.rpc.Rpc
import fleet.rpc.client.ClientId
import fleet.rpc.client.FleetClient
import fleet.rpc.client.RouteClosedException
import fleet.rpc.client.RpcClientDisconnectedException
import fleet.rpc.client.durable
import fleet.rpc.client.fleetClient
import fleet.rpc.client.proxy
import fleet.rpc.core.DebugConnectionState
import fleet.rpc.core.FleetTransportFactory
import fleet.rpc.core.ProtocolVersion
import fleet.rpc.core.Transport
import fleet.rpc.core.TransportMessage
import fleet.rpc.core.TransportStats
import fleet.rpc.core.debugDisconnect
import fleet.rpc.remoteApiDescriptor
import fleet.rpc.server.ConnectionListener
import fleet.rpc.server.FleetService
import fleet.rpc.server.ServerRequestDispatcher
import fleet.util.UID
import fleet.util.async.use
import fleet.util.causeOfType
import fleet.util.channels.channels
import fleet.util.channels.use
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class RpcReconnectTest {

  @Rpc
  interface ReconnectTestApi : RemoteApi<Unit> {
    suspend fun ping()

    suspend fun infiniteCall(feedback: SendChannel<Unit>)
    suspend fun infiniteDownload(stream: SendChannel<Int>)
    suspend fun infiniteUpload(stream: ReceiveChannel<Int>)

    suspend fun echo(ch: ReceiveChannel<Int>, acks: SendChannel<Int>)
  }

  class ReconnectTestApiImpl : ReconnectTestApi {
    override suspend fun ping() {}

    override suspend fun infiniteCall(feedback: SendChannel<Unit>) {
      feedback.send(Unit)
      delay(Long.MAX_VALUE)
    }

    override suspend fun infiniteDownload(stream: SendChannel<Int>) {}
    override suspend fun infiniteUpload(stream: ReceiveChannel<Int>) {}
    override suspend fun echo(ch: ReceiveChannel<Int>, acks: SendChannel<Int>) {
      acks.use {
        ch.consumeEach {
          acks.send(it)
        }
      }
    }
  }

  private val ReconnectTestContext.proxy: ReconnectTestApi
    get() = client.proxy(remoteApiDescriptor(), providerRoute, services.instanceIdOf(remoteApiDescriptor<ReconnectTestApi>()))

  private suspend fun ReconnectTestApi.infiniteCallAsync(coroutineScope: CoroutineScope): Deferred<Unit> {
    val feedback = Channel<Unit>()
    val d = coroutineScope.async { infiniteCall(feedback) }
    // ensure we are waiting for the call
    feedback.receive()
    return d
  }

  @Test
  fun `throw DisconnectedException when the socket is broken`() {
    rpcTest {
      reconnectTest(mapOf(remoteApiDescriptor<ReconnectTestApi>() to ReconnectTestApiImpl())) {
        supervisorScope {
          serviceTransport.connect()
          waitServiceConnected()
          clientTransport.connect()
          val call = proxy.infiniteCallAsync(this)
          val download = run {
            val ch = Channel<Int>()
            proxy.infiniteDownload(ch)
            async { ch.receive() }
          }
          val upload = run {
            val ch = Channel<Int>()
            proxy.infiniteUpload(ch)
            var i = 0
            async {
              while (true) {
                ch.send(i++)
                delay(10)
              }
            }
          }

          clientTransport.disconnect()
          assertFailsWith<RpcClientDisconnectedException> { call.await() }
          assertFailsWith<RpcClientDisconnectedException> { download.await() }
          assertFails { upload.await() }.let { ex ->
            assertNotNull(ex.causeOfType<RpcClientDisconnectedException>(), ex.stackTraceToString())
          }
        }
      }
    }
  }

  @Test
  fun `call to any api will suspend until socket is connected`() {
    rpcTest {
      reconnectTest(mapOf(remoteApiDescriptor<ReconnectTestApi>() to ReconnectTestApiImpl())) {
        supervisorScope {
          serviceTransport.connect()
          waiting("waitServiceConnected") {
            waitServiceConnected()
          }
          val call = async { proxy.ping() }
          clientTransport.connect()
          waiting("first call") {
            call.await()
          }
          val d = proxy.infiniteCallAsync(this)
          clientTransport.disconnect()
          waiting("disconnected call") {
            assertFailsWith<RpcClientDisconnectedException> { d.await() }
          }
          val call2 = async { proxy.ping() }
          clientTransport.connect()
          waiting("second call") {
            call2.await()
          }
        }
      }
    }
  }

  @Test
  fun `call to not yet connected service provider should throw RouteClosedException`() {
    rpcTest {
      reconnectTest(mapOf(remoteApiDescriptor<ReconnectTestApi>() to ReconnectTestApiImpl())) {
        clientTransport.connect()
        assertFailsWith<RouteClosedException> { proxy.ping() }
      }
    }
  }

  @Test
  fun `repeated call to unavailable service will suspend until it comes back`() {
    rpcTest {
      reconnectTest(mapOf(remoteApiDescriptor<ReconnectTestApi>() to ReconnectTestApiImpl())) {
        supervisorScope {
          clientTransport.connect()
          assertFailsWith<RouteClosedException> { proxy.ping() }
          val repeatedCall = async { proxy.ping() }
          serviceTransport.connect()
          repeatedCall.await()
        }
      }
    }
  }

  @Test
  fun `throw RouteClosedException when the service is disconnected`() {
    rpcTest {
      reconnectTest(mapOf(remoteApiDescriptor<ReconnectTestApi>() to ReconnectTestApiImpl())) {
        supervisorScope {
          clientTransport.connect()
          serviceTransport.connect()
          waitServiceConnected()
          val call = proxy.infiniteCallAsync(this)
          serviceTransport.disconnect()
          assertFailsWith<RouteClosedException> { call.await() }
        }
      }
    }
  }

  @Test
  fun `stress test durable coroutine`() {
    rpcTest {
      reconnectTest(mapOf(remoteApiDescriptor<ReconnectTestApi>() to ReconnectTestApiImpl())) {
        coroutineScope {
          launch {
            launch {
              while (true) {
                serviceTransport.connect()
                randomDelay(50)
                serviceTransport.disconnect()
                randomDelay(50)
              }

            }
            launch {
              while (true) {
                clientTransport.connect()
                randomDelay(50)
                clientTransport.disconnect()
                randomDelay(50)
              }
            }
          }.use {
            val task = 1000
            var last = 0
            durable {
              coroutineScope {
                val send = Channel<Int>()
                val receive = Channel<Int>()
                val call = async { proxy.echo(send, receive) }
                launch {
                  send.use {
                    for (i in last..task) {
                      send.send(i)
                    }
                  }
                }
                launch {
                  receive.consumeEach {
                    last = it
                  }
                }
                call.await()
              }
            }
            assertEquals(task, last)
          }
        }
      }
    }
  }
}


internal class TestTransportFactory(val connect: (CoroutineScope, SendChannel<TransportMessage>, ReceiveChannel<TransportMessage>) -> Unit) :
  FleetTransportFactory {
  override suspend fun <T> connect(
    transportStats: MutableStateFlow<TransportStats>?,
    body: suspend CoroutineScope.(Transport) -> T,
  ): T {
    return coroutineScope {
      val (trSend, implReceive) = channels<TransportMessage>()
      val (implSend, trReceive) = channels<TransportMessage>()
      val transport = Transport(trSend, trReceive)
      launch {
        connect(this, implSend, implReceive)
      }.use {
        body(transport)
      }
    }
  }
}

internal class ReconnectTestTransportFactory(
  private val debugToken: String? = null,
  private val connector: (CoroutineScope, SendChannel<TransportMessage>, ReceiveChannel<TransportMessage>) -> Unit,
) : FleetTransportFactory {
  private val state = MutableStateFlow(DebugConnectionState.Disconnect)

  override suspend fun <T> connect(
    transportStats: MutableStateFlow<TransportStats>?,
    body: suspend CoroutineScope.(Transport) -> T,
  ): T {
    return coroutineScope {
      TestTransportFactory(this@ReconnectTestTransportFactory.connector)
        .debugDisconnect(state.asStateFlow(), debugToken)
        .connect(transportStats, body)
    }
  }

  fun connect() {
    state.value = DebugConnectionState.Connect
  }

  fun disconnect() {
    state.value = DebugConnectionState.Disconnect
  }
}

internal class ReconnectTestContext(
  val clientTransport: ReconnectTestTransportFactory,
  val serviceTransport: ReconnectTestTransportFactory,
  val client: FleetClient,
  val providerRoute: UID,
  private val serviceConnected: StateFlow<Boolean>,
  val services: ServicesMap,
) {
  suspend fun waitServiceConnected() {
    serviceConnected.first { it }
  }
}

internal suspend fun randomDelay(upToMs: Long) {
  delay((Random.nextDouble() * upToMs).toLong())
}

internal suspend fun reconnectTest(
  services: ServicesMap,
  body: suspend ReconnectTestContext.() -> Unit,
) {
  coroutineScope {
    val serviceId = UID.random()
    val uid = UID.random()
    val serviceConnected = MutableStateFlow(false)
    val connectionListener = object : ConnectionListener {
      override fun onConnect(kind: EndpointKind, route: UID, socketId: UID, presentableName: String?) {
        if (kind == EndpointKind.Provider) {
          serviceConnected.value = true
        }
      }

      override fun onDisconnect(kind: EndpointKind, route: UID, socketId: UID) {
        if (kind == EndpointKind.Provider) {
          serviceConnected.value = false
        }
      }
    }
    val dispatcher = ServerRequestDispatcher(connectionListener)
    val serviceTransport = ReconnectTestTransportFactory(serviceId.id) { scope, send, receive ->
      scope.launch {
        dispatcher.handleConnection(route = serviceId,
                                    send = send,
                                    receive = receive,
                                    protocolVersion = ProtocolVersion.current,
                                    endpoint = EndpointKind.Provider)
      }
    }
    val clientTransport = ReconnectTestTransportFactory(uid.id) { scope, send, receive ->
      scope.launch {
        dispatcher.handleConnection(route = uid,
                                    endpoint = EndpointKind.Client,
                                    protocolVersion = ProtocolVersion.current,
                                    send = send,
                                    receive = receive)
      }
    }
    FleetService.service(providerId = serviceId,
                         transportFactory = serviceTransport,
                         services = services.serviceLocator()) {
      fleetClient(
        clientId = ClientId(uid),
        transportFactory = clientTransport,
        abortOnError = true,
      ).use { client ->
        val ctx = ReconnectTestContext(clientTransport = clientTransport,
                                       serviceTransport = serviceTransport,
                                       client = client,
                                       serviceConnected = serviceConnected,
                                       services = services,
                                       providerRoute = serviceId)
        with(ctx) {
          body()
        }
      }
    }
  }
}