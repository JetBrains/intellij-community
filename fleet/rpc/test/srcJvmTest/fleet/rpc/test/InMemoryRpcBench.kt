// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.test

import fleet.rpc.EndpointKind
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.ClientId
import fleet.rpc.client.durable
import fleet.rpc.client.fleetClient
import fleet.rpc.core.FleetTransportFactory
import fleet.rpc.core.InstanceId
import fleet.rpc.core.TransportMessage
import fleet.rpc.remoteApiDescriptor
import fleet.rpc.server.MapServiceLocator
import fleet.rpc.server.RequestDispatcher
import fleet.rpc.server.ServerRequestDispatcher
import fleet.rpc.server.ServiceImplementation
import fleet.rpc.server.serveRpc
import fleet.util.UID
import fleet.util.async.use
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.time.Duration.Companion.hours

@Rpc
private interface BenchEchoApi : RemoteApi<Unit> {
  suspend fun call(message: String): String
}

private object BenchEchoImpl : BenchEchoApi {
  override suspend fun call(message: String): String = message
}

/**
 * Measures the rpc and the transport over in-memory channels. Each benchmark runs until it is stopped.
 */
class InMemoryRpcBench {
  @Test
  @Ignore
  fun inMemoryRpc() {
    rpcTest(timeout = 1.hours) {
      val clientRoute = UID.random()
      val dispatcher = ServerRequestDispatcher(null)
      val server = InMemoryRpcServer(dispatcher)
      server.serve().use {
        rpcEcho(
          messageSize = 8 * 1024,
          clientRoute = clientRoute,
          dispatcher = dispatcher,
          clientTransportFactory = server.transportFactory(clientRoute, EndpointKind.Client),
        )
      }
    }
  }

  @Test
  @Ignore
  fun inMemoryTransport() {
    rpcTest(timeout = 1.hours) {
      val server = InMemoryRpcServer(ServerRequestDispatcher(null))
      server.serve().use {
        val client1 = UID.random()
        val client2 = UID.random()
        transportEcho(
          messageSize = 8 * 1024,
          client1 = client1,
          transportFactory1 = server.transportFactory(client1, EndpointKind.Client),
          client2 = client2,
          transportFactory2 = server.transportFactory(client2, EndpointKind.Client),
        )
      }
    }
  }
}

/**
 * Serves an echo service by the [dispatcher], calls it in a loop over [clientTransportFactory] and prints the throughput.
 */
suspend fun rpcEcho(
  messageSize: Int,
  clientRoute: UID,
  dispatcher: RequestDispatcher,
  clientTransportFactory: FleetTransportFactory,
) {
  val serviceRoute = UID.random()
  val echoServiceId = InstanceId.random()
  val echoDescriptor = remoteApiDescriptor<BenchEchoApi>()
  val echoServiceImplementation = ServiceImplementation(
    remoteApiDescriptor = echoDescriptor,
    instance = BenchEchoImpl,
    serviceScope = null,
  )
  val services = MapServiceLocator(mapOf(echoServiceId to echoServiceImplementation))
  val testMessage = List(messageSize) { ('a'..'z').random() }.joinToString("")
  coroutineScope {
    launch(CoroutineName("server")) { dispatcher.serveRpc(serviceRoute, services) }
    fleetClient(
      clientId = ClientId(clientRoute),
      transportFactory = clientTransportFactory,
      abortOnError = true,
    ).use { client ->
      val roundtrips = AtomicInteger(0)
      launch(CoroutineName("reporter")) {
        reportSamples(roundtrips, messageSize)
      }
      launch(CoroutineName("client loop")) {
        durable {
          val echoApi = client.asServiceProxy().proxy(echoDescriptor, serviceRoute, echoServiceId)
          while (true) {
            echoApi.call(testMessage)
            roundtrips.incrementAndGet()
          }
        }
      }
    }
  }
}

/**
 * Sends envelopes from [client1] to [client2] in a loop, echoes them back and prints the throughput.
 */
suspend fun transportEcho(
  messageSize: Int,
  client1: UID,
  transportFactory1: FleetTransportFactory,
  client2: UID,
  transportFactory2: FleetTransportFactory,
): Nothing {
  transportFactory1.connect(null) { transport1 ->
    transportFactory2.connect(null) { transport2 ->
      val roundtrips = AtomicInteger(0)
      val testMessage = List(messageSize) { ('a'..'z').random() }.joinToString("")
      launch(CoroutineName("reporter")) {
        reportSamples(roundtrips, messageSize)
      }
      launch(CoroutineName("client") + Dispatchers.Unconfined) {
        launch {
          while (true) {
            transport1.outgoing.send(TransportMessage.Envelope(client2, client1, testMessage))
          }
        }
        launch {
          transport1.incoming.consumeEach {
            if (it is TransportMessage.Envelope) {
              roundtrips.incrementAndGet()
            }
          }
        }
      }
      launch(CoroutineName("echo server") + Dispatchers.Unconfined) {
        transport2.incoming.consumeEach {
          if (it is TransportMessage.Envelope) {
            transport2.outgoing.send(TransportMessage.Envelope(it.origin, it.destination, it.payload))
          }
        }
      }
    }
  }
  error("unreachable")
}

private suspend fun reportSamples(roundtrips: AtomicInteger, messageSize: Int): Nothing {
  val samples = mutableListOf<Int>()
  val windowSize = 10
  while (true) {
    delay(1000)
    val c = roundtrips.getAndSet(0)
    samples.add(c)
    while (samples.size > windowSize) {
      samples.removeAt(0)
    }
    val average = samples.sum() / samples.size
    val averageBytes = average * messageSize
    val averageMegabytes = averageBytes / 1024 / 1024
    println("$average m/s, $averageMegabytes Mb/s")
  }
}
