// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.test

import fleet.rpc.EndpointKind
import fleet.rpc.RemoteApi
import fleet.rpc.RemoteApiDescriptor
import fleet.rpc.client.ClientId
import fleet.rpc.client.FleetClient
import fleet.rpc.client.fleetClient
import fleet.rpc.client.proxy.serviceProxy
import fleet.rpc.client.rpcClient
import fleet.rpc.core.FleetTransportFactory
import fleet.rpc.core.InstanceId
import fleet.rpc.core.ProtocolVersion
import fleet.rpc.core.RpcMessage
import fleet.rpc.core.Transport
import fleet.rpc.core.TransportMessage
import fleet.rpc.core.TransportStats
import fleet.rpc.core.parseMessage
import fleet.rpc.remoteApiDescriptor
import fleet.rpc.server.MapServiceLocator
import fleet.rpc.server.RequestDispatcher
import fleet.rpc.server.RpcExecutor
import fleet.rpc.server.RpcExecutorMiddleware
import fleet.rpc.server.RpcServiceLocator
import fleet.rpc.server.ServerRequestDispatcher
import fleet.rpc.server.ServiceImplementation
import fleet.rpc.server.serveRpc
import fleet.util.UID
import fleet.util.async.Resource
import fleet.util.async.resource
import fleet.util.async.use
import fleet.util.async.withSupervisor
import fleet.util.channels.channels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal typealias ServicesMap = Map<RemoteApiDescriptor<out RemoteApi<Unit>>, RemoteApi<Unit>>

internal interface MockApis {
  val route: UID
  fun <A : RemoteApi<Unit>> mock(remoteApiDescriptor: RemoteApiDescriptor<A>): A
}

internal fun ServicesMap.instanceIdOf(remoteApiDescriptor: RemoteApiDescriptor<*>): InstanceId {
  val fqn = remoteApiDescriptor.getApiFqn()
  check(keys.any { it.getApiFqn() == fqn }) { "No service for $fqn" }
  return InstanceId(fqn)
}

internal fun ServicesMap.serviceLocator(): RpcServiceLocator =
  MapServiceLocator(entries.associate { (descriptor, implementation) ->
    InstanceId(descriptor.getApiFqn()) to ServiceImplementation(descriptor, implementation, null)
  })

/**
 * A transport over in-memory channels. The [dispatcher] serves the other end as the client [route].
 */
private class InMemoryClientTransportFactory(
  private val dispatcher: RequestDispatcher,
  private val route: UID,
) : FleetTransportFactory {
  override suspend fun <T> connect(
    transportStats: MutableStateFlow<TransportStats>?,
    body: suspend CoroutineScope.(Transport) -> T,
  ): T =
    coroutineScope {
      val (clientSend, dispatcherReceive) = channels<TransportMessage>()
      val (dispatcherSend, clientReceive) = channels<TransportMessage>()
      launch {
        dispatcher.handleConnection(
          route = route,
          endpoint = EndpointKind.Client,
          protocolVersion = ProtocolVersion.current,
          send = dispatcherSend,
          receive = dispatcherReceive,
          presentableName = null,
        )
      }.use {
        body(Transport(clientSend, clientReceive))
      }
    }
}

/**
 * Serves [services] through a [ServerRequestDispatcher] and gives [body] a [FleetClient] that is connected to it.
 * The dispatcher and the client talk over in-memory channels.
 */
internal suspend fun withRealRpcClient(services: ServicesMap, body: suspend CoroutineScope.(MockApis, FleetClient) -> Unit) {
  val route = UID.random()
  val dispatcher = ServerRequestDispatcher(connectionListener = null)
  coroutineScope {
    launch {
      dispatcher.serveRpc(route, services.serviceLocator())
    }.use {
      val clientId = ClientId(UID.random())
      fleetClient(
        clientId = clientId,
        transportFactory = InMemoryClientTransportFactory(dispatcher, clientId.uid),
        abortOnError = true,
      ).use { client ->
        val mock = object : MockApis {
          override val route: UID
            get() = route

          override fun <A : RemoteApi<Unit>> mock(remoteApiDescriptor: RemoteApiDescriptor<A>): A =
            client.asServiceProxy().proxy(remoteApiDescriptor, route, services.instanceIdOf(remoteApiDescriptor))
        }
        body(mock, client)
      }
    }
  }
}

internal suspend fun withRealRpcClient(body: suspend CoroutineScope.(MockApis, FleetClient) -> Unit) {
  mock().use { mock ->
    withRealRpcClient(mock, body)
  }
}

internal fun mock(): Resource<ServicesMap> =
  resource { cc ->
    withSupervisor { supervisor ->
      val map = mapOf(
        remoteApiDescriptor<TestApi>() to TestApiImpl(supervisor),
        remoteApiDescriptor<RpcDeferredTest.DeferredTestApi>() to RpcDeferredTest.DeferredTestApiImpl(supervisor),
        remoteApiDescriptor<RpcFlowTest.FlowTestApi>() to RpcFlowTest.FlowTestApiImpl(),
        remoteApiDescriptor<RpcResourceTest.ResourceTestApi>() to RpcResourceTest.ResourceTestApiImpl(),
        remoteApiDescriptor<RpcChannelsTest.ChannelsTestApi>() to RpcChannelsTest.ChannelsTestApiImpl(supervisor),
      )
      cc(map)
    }
  }

/**
 * Serves [services] by an [RpcExecutor] on one end of an in-memory [Transport], and gives [body] the proxies of an
 * rpc client on the other end.
 *
 * @param onClientMessage when provided, invoked for every [RpcMessage] the client puts on the wire towards the server,
 * before the server sees it. Lets a test observe the stream protocol directly, e.g. count [RpcMessage.StreamNext] roundtrips.
 */
internal suspend fun withFakeRpc(
  services: ServicesMap,
  onClientMessage: ((RpcMessage) -> Unit)? = null,
  body: suspend CoroutineScope.(MockApis) -> Unit,
) {
  val serverOutChannel = Channel<TransportMessage>(Channel.UNLIMITED)
  val serverInChannel = Channel<TransportMessage>(Channel.UNLIMITED)
  // without an observer the client writes straight to the server; otherwise we interpose a forwarder that taps the wire
  val clientOutChannel = if (onClientMessage != null) Channel<TransportMessage>(Channel.UNLIMITED) else serverInChannel
  val route = UID.fromString("loopbackTransport")
  coroutineScope {
    val forwarder = onClientMessage?.let { observe ->
      launch {
        clientOutChannel.consumeEach { message ->
          if (message is TransportMessage.Envelope) {
            observe(message.parseMessage())
          }
          serverInChannel.send(message)
        }
      }
    }
    launch {
      RpcExecutor.serve(
        services = services.serviceLocator(),
        transport = Transport(serverOutChannel, serverInChannel),
        rpcInterceptor = RpcExecutorMiddleware,
        route = route,
      )
    }.use {
      val transport = Transport(
        outgoing = clientOutChannel,
        incoming = serverOutChannel,
      )
      rpcClient(transport, UID.random(), abortOnError = true).use { rpcClient ->
        val proxy = serviceProxy(rpcClient)
        val mock = object : MockApis {
          override val route: UID
            get() = route

          override fun <A : RemoteApi<Unit>> mock(remoteApiDescriptor: RemoteApiDescriptor<A>): A =
            proxy.proxy(remoteApiDescriptor, route, services.instanceIdOf(remoteApiDescriptor))
        }
        body(mock)
      }
    }
    forwarder?.cancel()
  }
}
