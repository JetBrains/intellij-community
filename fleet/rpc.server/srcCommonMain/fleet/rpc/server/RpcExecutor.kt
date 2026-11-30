// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.server

import fleet.multiplatform.shims.MultiplatformConcurrentHashMap
import fleet.multiplatform.shims.MultiplatformConcurrentHashSet
import fleet.rpc.RemoteApi
import fleet.rpc.RemoteApiDescriptor
import fleet.rpc.RemoteKind
import fleet.rpc.core.FailureInfo
import fleet.rpc.core.InstanceId
import fleet.rpc.core.InternalStreamDescriptor
import fleet.rpc.core.InternalStreamMessage
import fleet.rpc.core.PrefetchStrategy
import fleet.rpc.core.RemoteResource
import fleet.rpc.core.RpcException
import fleet.rpc.core.RpcMessage
import fleet.rpc.core.StreamDescriptor
import fleet.rpc.core.Transport
import fleet.rpc.core.TransportMessage
import fleet.rpc.core.methodParamDisplayName
import fleet.rpc.core.parseMessage
import fleet.rpc.core.rpcJsonImplementationDetail
import fleet.rpc.core.sendSuspend
import fleet.rpc.core.serveStream
import fleet.rpc.core.toFailureInfo
import fleet.rpc.core.withSerializationContext
import fleet.rpc.serializer
import fleet.util.UID
import fleet.util.async.Resource
import fleet.util.async.coroutineNameAppended
import fleet.util.async.useOn
import fleet.util.async.withSupervisor
import fleet.util.channels.isFull
import fleet.util.logging.KLoggers
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.coroutines.EmptyCoroutineContext

class RpcExecutor private constructor(
  private val services: RpcServiceLocator,
  private val route: UID,
  private val queue: SendChannel<Pair<TransportMessage, ((Throwable?) -> Unit)?>>,
  private val fallbackCoroutineScope: CoroutineScope,
  private val rpcInterceptor: RpcExecutorMiddleware,
  private val rpcCallDispatcher: CoroutineDispatcher?,
) {

  private val remoteObjects = MultiplatformConcurrentHashMap<InstanceId, ServiceImplementation>()
  private val resources = MultiplatformConcurrentHashMap<InstanceId, Job>()
  private val children: MultiplatformConcurrentHashMap<InstanceId, Set<InstanceId>> = MultiplatformConcurrentHashMap()
  private val parents: MultiplatformConcurrentHashMap<InstanceId, InstanceId> = MultiplatformConcurrentHashMap()

  companion object {
    internal val logger by lazy { KLoggers.logger(RpcExecutor::class) }

    suspend fun serve(
      services: RpcServiceLocator,
      route: UID,
      transport: Transport,
      rpcInterceptor: RpcExecutorMiddleware,
      rpcCallDispatcher: CoroutineDispatcher? = null,
    ) {
      val sendChannel = transport.outgoing
      val receiveChannel = transport.incoming
      val queueChannel = Channel<Pair<TransportMessage, ((Throwable?) -> Unit)?>>(Channel.UNLIMITED)
      coroutineScope {
        launch {
          queueChannel.consumeEach { (message, completion) ->
            try {
              sendChannel.send(message)
              completion?.invoke(null)
            }
            catch (ex: Throwable) {
              completion?.invoke(ex)
              throw ex
            }
          }
        }.apply {
          invokeOnCompletion {
            logger.trace { "RpcExecutor sender coroutine has finished" }
          }
        }
        withSupervisor(CoroutineName("rpc scope")) { rpcScope ->
          val executor = RpcExecutor(
            services = services,
            queue = queueChannel,
            fallbackCoroutineScope = rpcScope,
            rpcInterceptor = rpcInterceptor,
            rpcCallDispatcher = rpcCallDispatcher,
            route = route,
          )
          try {
            receiveChannel.consumeEach { message ->
              logger.trace { "Received $message" }
              when (message) {
                is TransportMessage.Envelope -> {
                  runCatching { message.parseMessage() }
                    .onSuccess { rpcMessage ->
                      try {
                        executor.processRpcMessage(message.origin, rpcMessage)
                      }
                      catch (ex: Throwable) {
                        currentCoroutineContext().ensureActive()
                        logger.error(ex) { "Failed to process $rpcMessage" }
                      }
                    }
                    .onFailure { logger.error(it) { "Failed to deserialize envelope" } }
                }
                is TransportMessage.RouteClosed -> {
                  executor.cancelAllOngoingWork(message.address)
                }
                is TransportMessage.RouteOpened -> {
                }
              }
            }
          }
          finally {
            logger.trace { "RpcExecutor receiver coroutine has finished" }
          }
        }
      }
    }
  }

  private val requestJobs = MultiplatformConcurrentHashMap<UID, CompletableJob>()
  private val routeRequests = MultiplatformConcurrentHashMap<UID/*route*/, MultiplatformConcurrentHashSet<UID/*requestId*/>>()
  private val channels = MultiplatformConcurrentHashMap<UID, InternalStreamDescriptor>()
  private val routeChannels = MultiplatformConcurrentHashMap<UID/*route*/, MultiplatformConcurrentHashSet<UID/*channelId*/>>()

  private suspend fun send(message: TransportMessage) {
    sendSuspend(::sendAsync, message)
  }

  private fun sendAsync(envelope: TransportMessage, completion: ((Throwable?) -> Unit)? = null) {
    logger.trace { "Sending $envelope" }
    val sendResult = queue.trySend(envelope to completion)
    require(!sendResult.isFull) { "queue should be unlimited: $sendResult" }
  }

  private suspend fun processRpcMessage(clientId: UID, message: RpcMessage) {
    val json = rpcJsonImplementationDetail()

    when (message) {
      is RpcMessage.CallRequest -> {
        val impl = proxyDesc(message.service) ?: run {
          logger.trace { "Failed to find rpc method for $message" }
          send(RpcMessage.CallFailure(message.requestId,
                                      FailureInfo(unresolvedService = "API for ${message.classMethodDisplayName()} could not be found"))
                 .seal(destination = clientId, origin = route))
          return
        }
        val serviceScope = impl.serviceScope ?: fallbackCoroutineScope
        val signature = try {
          impl.remoteApiDescriptor.getSignature(message.method)
        }
        catch (ex: IllegalStateException) {
          logger.warn(ex) { "Failed to find rpc method for $message" }
          send(RpcMessage.CallFailure(message.requestId,
                                      FailureInfo(requestError = "Unknown method ${message.classMethodDisplayName()}: ${ex.message}"))
                 .seal(destination = clientId, origin = route))
          return
        }
        val args = try {
          signature.parameters.map { p ->
            val parameterName = p.parameterName
            val arg = message.args[parameterName]
            requireNotNull(arg) { "missing parameter $parameterName in ${message.service}/${message.method}" }
            val displayName = methodParamDisplayName(message.classMethodDisplayName(), parameterName)
            val kser = p.parameterKind.serializer(message.classMethodDisplayName())
            val (`object`, streamDescriptors) = withSerializationContext(displayName, null, serviceScope) {
              json.decodeFromJsonElement(kser, arg)
            }
            streamDescriptors.forEach {
              // argument streams follow the call's budget policy too: pre-seed producers and let consumers reconcile (see CallRequest.streamBudget)
              registerStream(serviceScope, it, clientId, message.streamBudget)
              serveStream(serviceScope, requireNotNull(channels[it.uid]), clientId)
            }
            `object`
          }
        }
        catch (ex: Throwable) {
          logger.trace(ex) { "Failed to build arguments for $message" }
          val msg = RpcMessage.CallFailure(
            requestId = message.requestId,
            error = FailureInfo(
              requestError = "Invalid arguments for ${message.classMethodDisplayName()}: $ex"
            ),
          ).seal(destination = clientId, origin = route)
          send(msg)
          return
        }

        val requestJob = Job(serviceScope.coroutineContext[Job])
        registerRequest(message.requestId, requestJob, clientId)
        val requestContext = requestJob +
                             serviceScope.coroutineContext.coroutineNameAppended(message.displayName) +
                             (rpcCallDispatcher ?: EmptyCoroutineContext)
        serviceScope.launch(requestContext) {
          try {
            val registeredStreams = mutableListOf<InternalStreamDescriptor>()
            logger.trace { "Executing interceptor for request  ${message.requestId}" }
            val result = rpcInterceptor.execute(message) { request ->
              logger.trace { "Executing method for request  ${message.requestId}" }
              @Suppress("UNCHECKED_CAST")
              val result =
                (impl.remoteApiDescriptor as RemoteApiDescriptor<RemoteApi<*>>).call(impl.instance, message.method, args.toTypedArray())
              logger.trace { "Got result for request  ${message.requestId}" }
              val remoteObjectId = InstanceId(UID.random().toString())
              val returnType = signature.returnType

              val resultSerialized = if (returnType is RemoteKind.Resource) {
                val ready = CompletableDeferred<RemoteResource>()

                val job = serviceScope.launch {
                  @Suppress("UNCHECKED_CAST")
                  val resource = (result as Resource<RemoteResource>).useOn(this).await()
                  ready.complete(resource)
                }

                job.invokeOnCompletion { throwable ->
                  if (throwable != null) ready.completeExceptionally(throwable)
                }

                registerResource(
                  remoteObjectId, returnType.descriptor, ready.await(), job,
                  parent = message.service,
                  serviceScope = serviceScope,
                )

                Json.encodeToJsonElement(InstanceId.serializer(), remoteObjectId)
              }
              else {
                // tail call optimization might pass our continuation to whatever function was last in the method and we will get its return value
                // usually kotlin will ignore it and replace with Unit, but because we are invoking an abstract lambda it gets confused
                // TODO not the best approach, obviously, but it works without changes in the compiler plugin
                if (returnType is RemoteKind.Data && returnType.serializer == Unit.serializer()) {
                  json.encodeToJsonElement(Unit.serializer(), Unit)
                }
                else {
                  val (resultSerialized, streamDescriptors) = withSerializationContext("Result of ${message.displayName}",
                                                                                       null,
                                                                                       serviceScope) {
                    val kserializer = returnType.serializer(message.classMethodDisplayName())
                    json.encodeToJsonElement(kserializer, result)
                  }

                  streamDescriptors.forEach {
                    // pre-seed producers returned by this call with the budget requested by the client,
                    // so the first batch can be sent right after the result without waiting for StreamNext
                    registeredStreams.add(registerStream(serviceScope, it, clientId, message.streamBudget))
                  }

                  resultSerialized
                }
              }

              logger.trace { "Sending result: requestId=${request.requestId}, result=$result" }
              RpcMessage.CallResult(requestId = request.requestId,
                                    result = resultSerialized)
            }
            sendAsync(result.seal(destination = clientId, origin = route)) { ex ->
              if (ex == null) {
                registeredStreams.forEach {
                  serveStream(serviceScope, it, clientId)
                }
              }
            }
          }
          catch (e: Throwable) {
            logger.trace { "Sending call failure: requestId=${message.requestId}, error=${e.message}" }
            val msg = RpcMessage.CallFailure(
              requestId = message.requestId,
              error = e.toFailureInfo(),
            ).seal(destination = clientId, origin = route)
            send(msg)
            // todo removeREquest ... completeExceptionally()
          }

          removeRequest(message.requestId, clientId) { complete() }
        }
      }

      is RpcMessage.CancelCall -> {
        logger.trace { "Cancelling call: requestId=${message.requestId}" }
        //TODO probably should cancel all streams as well, we can't know if they are handled by someone
        removeRequest(message.requestId, clientId) { cancel("Cancelled by Message.Cancel") }
      }

      is RpcMessage.StreamData -> {
        val stream = channels[message.streamId]
        if (stream != null) {
          val (de, streamDescriptors) = withSerializationContext("sub-channel of ${message.streamId}", null, stream.serviceScope) {
            json.decodeFromJsonElement(stream.elementSerializer, message.data)
          }

          streamDescriptors.forEach {
            serveStream(stream.serviceScope, registerStream(stream.serviceScope, it, clientId, initialBudget = 0), clientId)
          }
          runCatching { stream.requireBufferedChannel().send(InternalStreamMessage.Payload(de)) }
            .onFailure { ex ->
              logger.trace(ex) { "Sending to ${message.streamId} failed" }
            }
        }
        else {
          logger.debug { "Stream ${message.streamId} is not registered" }
        }
      }

      is RpcMessage.StreamNext -> {
        channels[message.streamId]?.requireStreamToRemote()?.budget?.refill(message.count)
      }

      is RpcMessage.StreamClosed -> {
        if (!closeChannel(message.streamId, clientId, message.error)) {
          logger.debug { "Stream ${message.streamId} is not registered" }
        }
      }
      is RpcMessage.StreamInit -> {
        if (channels[message.streamId] == null) {
          logger.trace { "received StreamInit for unregistered stream ${message.streamId}, will respond with StreamClosed" }
          sendAsync(RpcMessage.StreamClosed(message.streamId).seal(clientId, route))
        }
      }
      is RpcMessage.ResourceConsumed -> {
        unregisterResource(message.resourcePath)
      }
      else -> error("Unexpected message $message")
    }
  }

  private fun cancelAllOngoingWork(clientId: UID) {
    routeRequests[clientId]?.onEach { requestId ->
      removeRequest(requestId, clientId) {
        cancel("Cancelled by Message.RouteClosed")
      }
    }
    routeChannels[clientId]?.onEach { channelId -> closeChannel(channelId, clientId) }
  }

  private fun serveStream(coroutineScope: CoroutineScope, descriptor: InternalStreamDescriptor, clientId: UID) {
    serveStream(
      origin = route,
      coroutineScope = coroutineScope,
      descriptor = descriptor,
      // nested streams started while serving always begin with no budget; only the direct result streams are pre-seeded
      registerStream = { stream -> registerStream(coroutineScope, stream, clientId, initialBudget = 0) },
      unregisterStream = { streamId ->
        channels.remove(streamId)?.also { s -> routeChannels[s.route]?.remove(s.uid) }
      },
      sendAsync = ::sendAsync,
      prefetchStrategy = PrefetchStrategy.Default,
    )
  }

  private fun registerStream(
    serviceScope: CoroutineScope,
    descriptor: StreamDescriptor,
    route: UID,
    initialBudget: Int,
  ): InternalStreamDescriptor {
    val registeredStream = InternalStreamDescriptor.fromDescriptor(
      desc = descriptor,
      route = route,
      prefetchStrategy = PrefetchStrategy.Default,
      scope = serviceScope,
      initialBudget = initialBudget,
    )
    val previous = channels.put(descriptor.uid, registeredStream)
    require(previous == null) {
      "There is no way you can use the same channel twice ${descriptor.displayName}"
    }
    routeChannels.computeIfAbsent(route) { MultiplatformConcurrentHashSet() }.add(descriptor.uid)
    return registeredStream
  }

  private fun registerRequest(
    requestId: UID,
    requestJob: CompletableJob,
    route: UID?,
  ) {
    requestJobs[requestId] = requestJob
    if (route != null) routeRequests.computeIfAbsent(route) { MultiplatformConcurrentHashSet() }.add(requestId)
  }

  private fun removeRequest(requestId: UID, route: UID?, jobAction: CompletableJob.() -> Unit) {
    requestJobs.remove(requestId)?.jobAction()
    if (route != null) routeRequests[route]?.remove(requestId)
  }

  private fun closeChannel(channelId: UID, route: UID?, error: FailureInfo? = null): Boolean {
    val stream = channels.remove(channelId) ?: return false
    if (route != null) routeChannels[route]?.remove(channelId)
    val cause = error?.let { RpcException("Client channel ${stream.displayName} was closed with exception", error) }
    logger.trace { "Closing stream ${stream.displayName} with cause $cause" }
    when (stream) {
      is InternalStreamDescriptor.FromRemote -> {
        stream.bufferedChannel.close(cause)
      }
      is InternalStreamDescriptor.ToRemote -> {
        stream.channel.cancel(CancellationException("Stream closed by remote", cause))
      }
    }
    return true
  }

  private fun registerRemoteObject(
    path: InstanceId,
    remoteApiDescriptor: RemoteApiDescriptor<*>,
    inst: RemoteApi<*>,
    parent: InstanceId,
    serviceScope: CoroutineScope,
  ) {
    val impl = ServiceImplementation(remoteApiDescriptor, inst, serviceScope)
    remoteObjects.putIfAbsent(path, impl)?.let { old ->
      if (old.instance !== inst) {
        error(
          "Path must be unique. Previously registered object: '${old.instance}' has same path '$path' as currently being registered '$inst'")
      }
    }

    // Add dependency to the created remote object
    children.compute(parent) { k, v -> v.orEmpty().toPersistentSet().adding(path) }
    parents[path] = parent
  }

  private fun registerResource(
    path: InstanceId,
    remoteApiDescriptor: RemoteApiDescriptor<*>,
    inst: RemoteApi<*>,
    job: Job,
    parent: InstanceId,
    serviceScope: CoroutineScope,
  ) {
    registerRemoteObject(path, remoteApiDescriptor, inst, parent, serviceScope)
    resources.putIfAbsent(path, job)?.let { error("cannot register two resource with the same path") }
  }

  private fun unregisterRemoteObject(path: InstanceId, additionalStep: ((InstanceId) -> Unit)? = null) {
    remoteObjects.remove(path)
    additionalStep?.invoke(path)

    // Remove from parent deps, and unregister children
    parents.remove(path)?.let { parent -> children.computeIfPresent(parent) { _, deps -> deps.toPersistentSet().removing(path) } }
    children.remove(path)?.forEach {
      unregisterRemoteObject(it, additionalStep)
    }
  }

  private fun unregisterResource(path: InstanceId) {
    unregisterRemoteObject(path) {
      resources.remove(path)?.cancel()
    }
  }

  private fun proxyDesc(serviceId: InstanceId): ServiceImplementation? {
    return remoteObjects[serviceId] ?: services.resolve(serviceId)
  }
}