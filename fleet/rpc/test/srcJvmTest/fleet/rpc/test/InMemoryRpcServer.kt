// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.test

import fleet.rpc.EndpointKind
import fleet.rpc.core.FleetTransportFactory
import fleet.rpc.core.ProtocolVersion
import fleet.rpc.core.Transport
import fleet.rpc.core.TransportDisconnectedException
import fleet.rpc.core.TransportMessage
import fleet.rpc.core.TransportStats
import fleet.rpc.server.RequestDispatcher
import fleet.util.UID
import fleet.util.async.Resource
import fleet.util.async.resource
import fleet.util.async.withSupervisor
import fleet.util.channels.channels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves a [RequestDispatcher] over in-memory channels, as a TCP server serves it over sockets.
 *
 * A [transportFactory] connects only while [serve] runs. When [serve] ends, it breaks each open connection.
 */
class InMemoryRpcServer(private val dispatcher: RequestDispatcher) {
  private val connections = MutableStateFlow<CoroutineScope?>(null)
  private val openConnections = ConcurrentHashMap.newKeySet<ClientEnd>()

  /**
   * The channels of the client. A disconnect breaks them as a broken socket does, so the client reconnects.
   */
  private class ClientEnd(val send: SendChannel<TransportMessage>, val receive: ReceiveChannel<TransportMessage>) {
    fun disconnect(reason: String) {
      val disconnected = TransportDisconnectedException(reason, null)
      receive.cancel(CancellationException("TransportDisconnected", disconnected))
      send.close(disconnected)
    }
  }

  fun serve(): Resource<Unit> =
    resource { cc ->
      withSupervisor { scope ->
        connections.value = scope
        try {
          cc(Unit)
        }
        finally {
          connections.value = null
          // break the client ends before the cancellation of the dispatcher closes them with a CancellationException
          openConnections.forEach { it.disconnect("The server is down") }
        }
      }
    }

  fun transportFactory(route: UID, endpoint: EndpointKind): FleetTransportFactory =
    object : FleetTransportFactory {
      override suspend fun <T> connect(
        transportStats: MutableStateFlow<TransportStats>?,
        body: suspend CoroutineScope.(Transport) -> T,
      ): T {
        val scope = connections.value ?: throw TransportDisconnectedException("The server is down", null)
        val (clientSend, serverReceive) = channels<TransportMessage>()
        val (serverSend, clientReceive) = channels<TransportMessage>()
        val clientEnd = ClientEnd(clientSend, clientReceive)
        openConnections.add(clientEnd)
        val connection = scope.launch(start = CoroutineStart.ATOMIC) {
          try {
            dispatcher.handleConnection(
              route = route,
              endpoint = endpoint,
              protocolVersion = ProtocolVersion.current,
              send = serverSend,
              receive = serverReceive,
            )
          }
          finally {
            clientEnd.disconnect("The server closed the connection")
          }
        }
        return try {
          coroutineScope {
            body(Transport(clientSend, clientReceive))
          }
        }
        finally {
          openConnections.remove(clientEnd)
          connection.cancel()
        }
      }
    }
}
