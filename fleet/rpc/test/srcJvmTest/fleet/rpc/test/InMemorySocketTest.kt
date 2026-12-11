// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.test

import fleet.rpc.EndpointKind
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.ClientId
import fleet.rpc.client.durable
import fleet.rpc.client.fleetClient
import fleet.rpc.core.DebugConnectionState
import fleet.rpc.core.FleetTransportFactory
import fleet.rpc.core.debugDisconnect
import fleet.rpc.remoteApiDescriptor
import fleet.rpc.server.ServerRequestDispatcher
import fleet.rpc.server.serveRpc
import fleet.util.UID
import fleet.util.async.Resource
import fleet.util.async.use
import fleet.util.channels.channels
import fleet.util.channels.use
import fleet.util.logging.logger
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.consume
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

private val logger = logger<InMemorySocketTest>()

@Rpc
interface SocketEchoApi : RemoteApi<Unit> {
  suspend fun ping()
  suspend fun echo(send: SendChannel<Int>, receive: ReceiveChannel<Int>)
}

private object SocketEcho : SocketEchoApi {
  override suspend fun ping() {}

  override suspend fun echo(send: SendChannel<Int>, receive: ReceiveChannel<Int>) {
    send.use {
      receive.consumeEach { msg ->
        send.send(msg)
      }
    }
  }
}

/**
 * The state of a [socketReconnectTest]. A test breaks the client side with [clientConnection] and stops the server
 * with [serverConnection].
 */
class SocketTestContext internal constructor(
  val clientConnection: MutableStateFlow<DebugConnectionState>,
  val serverConnection: MutableStateFlow<DebugConnectionState>,
  internal val echo: SocketEchoApi,
)

/**
 * Serves [SocketEchoApi] by the [dispatcher] and connects a durable client to it.
 *
 * [server] gives the server of the transport under test. The harness starts it each time [SocketTestContext.serverConnection]
 * allows it, and stops it at a disconnect. [client] gives the transport of the client to that server.
 */
suspend fun socketReconnectTest(
  dispatcher: ServerRequestDispatcher,
  client: (ClientId) -> FleetTransportFactory,
  server: () -> Resource<*>,
  body: suspend SocketTestContext.() -> Unit,
) {
  val clientConnection = MutableStateFlow(DebugConnectionState.Connect)
  val serverConnection = MutableStateFlow(DebugConnectionState.Connect)
  val clientId = ClientId(UID.random())
  val transportFactory = client(clientId).debugDisconnect(clientConnection)
  val serviceRoute = UID.random()
  val services: ServicesMap = mapOf(remoteApiDescriptor<SocketEchoApi>() to SocketEcho)

  coroutineScope {
    val serving = launch {
      dispatcher.serveRpc(route = serviceRoute, services = services.serviceLocator())
    }
    fleetClient(
      clientId = clientId,
      transportFactory = transportFactory,
      abortOnError = true,
    ).use { fleetClient ->
      val serverJob = launch {
        while (true) {
          serverConnection.first { it == DebugConnectionState.Connect }
          logger.info { "Server connection allowed" }
          val t = System.nanoTime()
          server().use {
            val elapsedNanos = System.nanoTime() - t
            logger.info { "Started server (${elapsedNanos / 1_000_000}ms)" }
            try {
              serverConnection.first { it == DebugConnectionState.Disconnect }
            }
            finally {
              logger.info { "Stopping server" }
            }
          }
        }
      }
      val descriptor = remoteApiDescriptor<SocketEchoApi>()
      val echo = fleetClient.asServiceProxy().proxy(descriptor, serviceRoute, services.instanceIdOf(descriptor))
      // warm up
      durable {
        echo.ping()
      }
      SocketTestContext(clientConnection = clientConnection, serverConnection = serverConnection, echo = echo).body()

      serving.cancelAndJoin()
      serverJob.cancelAndJoin()
    }
  }
}

/**
 * Makes [count] echo calls in a row. A call that fails on a broken connection is made again.
 */
suspend fun SocketTestContext.makeCalls(count: Int) {
  var last = 0
  durable {
    while (last < count) {
      logger.debug { "last=$last" }
      last = coroutineScope {
        val (sendToRemote, receiveFromTest) = channels<Int>()
        val (sendToTest, receiveFromRemote) = channels<Int>()
        sendToRemote.use {
          receiveFromRemote.consume {
            val call = async { echo.echo(sendToTest, receiveFromTest) }
            sendToRemote.send(last + 1)
            sendToRemote.close()
            val received = receiveFromRemote.consumeAsFlow().single()
            call.join()
            received
          }
        }
      }
    }
  }
}

/**
 * Makes [count] echo calls while the server stops and starts again at random times.
 */
suspend fun SocketTestContext.makeCallsWithUnstableServer(count: Int) {
  makeCallsWithUnstableConnection(serverConnection, count)
}

/**
 * Makes [count] echo calls while the client connection breaks and comes back at random times.
 */
suspend fun SocketTestContext.makeCallsWithUnstableClient(count: Int) {
  makeCallsWithUnstableConnection(clientConnection, count)
}

private suspend fun SocketTestContext.makeCallsWithUnstableConnection(connection: MutableStateFlow<DebugConnectionState>, count: Int) {
  coroutineScope {
    val disruptor = launch {
      while (true) {
        randomDelay(100)
        connection.update { DebugConnectionState.Disconnect }
        randomDelay(10)
        connection.update { DebugConnectionState.Connect }
      }
    }
    makeCalls(count)
    disruptor.cancelAndJoin()
  }
}

class InMemorySocketTest {
  private fun inMemoryReconnectTest(body: suspend SocketTestContext.() -> Unit) {
    rpcTest(timeout = 30.seconds) {
      val dispatcher = ServerRequestDispatcher(connectionListener = null)
      val server = InMemoryRpcServer(dispatcher)
      socketReconnectTest(
        dispatcher = dispatcher,
        client = { clientId -> server.transportFactory(clientId.uid, EndpointKind.Client) },
        server = { server.serve() },
        body = body,
      )
    }
  }

  @Test
  fun stable() {
    inMemoryReconnectTest {
      makeCalls(100)
    }
  }

  @Test
  fun unstableServer() {
    inMemoryReconnectTest {
      makeCallsWithUnstableServer(1000)
    }
  }

  @Test
  fun unstableClient() {
    inMemoryReconnectTest {
      makeCallsWithUnstableClient(1000)
    }
  }
}
