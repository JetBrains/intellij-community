// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local.tunnels

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.platform.eel.EelConnectionError
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelIpPreference
import com.intellij.platform.eel.EelTunnelsApi.ConnectToUnixSocketArgs
import com.intellij.platform.eel.EelTunnelsApi.Connection
import com.intellij.platform.eel.EelTunnelsApi.ConnectionAcceptor
import com.intellij.platform.eel.EelTunnelsApi.GetAcceptorForRemotePort
import com.intellij.platform.eel.EelTunnelsApi.GetConnectionToRemotePortArgs
import com.intellij.platform.eel.EelTunnelsApi.HostAddress
import com.intellij.platform.eel.EelTunnelsApi.ListenOnUnixSocketResult
import com.intellij.platform.eel.EelTunnelsApi.ListenOnUnixSocketTemporaryPathOptions
import com.intellij.platform.eel.EelTunnelsApi.ResolvedSocketAddress
import com.intellij.platform.eel.EelTunnelsPosixApi
import com.intellij.platform.eel.EelTunnelsWindowsApi
import com.intellij.platform.eel.channels.EelReceiveChannel
import com.intellij.platform.eel.channels.EelSendChannel
import com.intellij.platform.eel.impl.base.network.asResolvedSocketAddress
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.utils.CopyError
import com.intellij.platform.eel.provider.utils.EelPipe
import com.intellij.platform.eel.provider.utils.asEelChannel
import com.intellij.platform.eel.provider.utils.consumeAsEelChannel
import com.intellij.platform.eel.provider.utils.copy
import com.intellij.util.io.computeDetached
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ProtocolFamily
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.pathString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

private val logger = fileLogger()

// EelTunnelsApi is sealed, so it cannot be implemented directly from this module.
// EelTunnelsPosixApi and EelTunnelsWindowsApi are non-sealed sub-interfaces,
// so we use a private delegate implementing both and Kotlin `by` delegation
// to avoid duplicating method bodies in each platform-specific object.
private object LocalTunnelsDelegate : EelTunnelsPosixApi, EelTunnelsWindowsApi {
  override val descriptor: EelDescriptor = LocalEelDescriptor

  override suspend fun listenOnUnixSocket(fixedPath: EelPath): ListenOnUnixSocketResult {
    return listenOnUnixSocket(Path(fixedPath.toString()))
  }

  override suspend fun listenOnUnixSocket(temporaryPathOptions: ListenOnUnixSocketTemporaryPathOptions): ListenOnUnixSocketResult {
    return listenOnUnixSocket(temporaryPathOptions.createTempFile())
  }

  override suspend fun connectToUnixSocket(args: ConnectToUnixSocketArgs): Connection {
    return connectToUnixSocketImpl(args.path, args.connectionTimeout)
  }

  override suspend fun getConnectionToRemotePort(args: GetConnectionToRemotePortArgs): Connection {
    return getConnectionToRemotePortImpl(args)
  }

  override suspend fun getAcceptorForRemotePort(args: GetAcceptorForRemotePort): ConnectionAcceptor {
    return getAcceptorForRemotePortImpl(args)
  }
}

internal object EelLocalWindowsTunnelsApiImpl : EelTunnelsWindowsApi by LocalTunnelsDelegate
internal object EelLocalPosixTunnelsApiImpl : EelTunnelsPosixApi by LocalTunnelsDelegate

private suspend fun ListenOnUnixSocketTemporaryPathOptions.createTempFile(): Path {
  return withContext(Dispatchers.IO) {
    createTempFile(
      directory = parentDirectory?.toString()?.let(::Path),
      prefix = prefix,
      suffix = suffix,
    ).also {
      // We create a file to generate a path and to make sure we have access, but we can't create a socket if a file exists.
      // This is kinda suboptimal, but people usually do not create sockets too often
      it.deleteExisting()
    }
  }
}

private suspend fun listenOnUnixSocket(socketFile: Path): ListenOnUnixSocketResult = withContext(Dispatchers.IO) {
  val tx = EelPipe(prefersDirectBuffers = true)
  val rx = EelPipe(prefersDirectBuffers = true)
  val serverChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
  // TODO serverChannel.configureBlocking(false)

  // File might already be created.
  // On Windows file can't be used.
  // On Unix it can, but only if it is a socket
  fun bind() {
    serverChannel.bind(UnixDomainSocketAddress.of(socketFile))
  }
  try {
    bind()
  }
  catch (_: BindException) {
    // TODO: Create API to return errors from this function
    deleteFileSilently(socketFile)
    bind()
  }
  ApplicationManager.getApplication().service<MyService>().scope.launch(Dispatchers.IO + CoroutineName("UDS for $socketFile")) {
    val client = serverChannel.accept()
    serverChannel.close()
    client.use {
      val fromClient = launch {
        copyWithLoggingAndErrorHandling(client.consumeAsEelChannel(), rx.sink, "fromClient $socketFile") {
          rx.sink.close(it)
        }
      }
      val toClient = launch {
        copyWithLoggingAndErrorHandling(tx.source, client.asEelChannel(), "toClient $socketFile") {
          tx.sink.close(it)
        }
      }
      listOf(fromClient, toClient).joinAll()
      tx.sink.close(null)
      tx.sink.close(null)
    }
  }
  object : ListenOnUnixSocketResult {
    override val unixSocketPath = EelPath.parse(socketFile.pathString, LocalEelDescriptor)
    override val tx = tx.sink
    override val rx = rx.source
  }
}

private suspend fun deleteFileSilently(file: Path) {
  withContext(Dispatchers.IO) {
    try {
      Files.delete(file)
    }
    catch (_: IOException) {
    }
  }
}

private suspend fun connectToUnixSocketImpl(path: EelPath, connectionTimeout: Duration): Connection {
  // a call that throws, including a cancel, leaves no open channel.
  // it also covers a ready result that `withContext` drops on a cancel.
  var openedChannel: SocketChannel? = null
  try {
    return withContext(Dispatchers.IO) {
      val socketChannel = SocketChannel.open(StandardProtocolFamily.UNIX)
      openedChannel = socketChannel
      connectUnixSocketChannel(socketChannel, path, connectionTimeout)
      UnixSocketAdapter(socketChannel)
    }
  }
  catch (e: Throwable) {
    try {
      openedChannel?.close()
    }
    catch (closeError: Throwable) {
      e.addSuppressed(closeError)
    }
    throw e
  }
}

private suspend fun connectUnixSocketChannel(socketChannel: SocketChannel, path: EelPath, connectionTimeout: Duration) {
  socketChannel.configureBlocking(false)
  try {
    Selector.open().use { selector ->
      if (!socketChannel.connect(UnixDomainSocketAddress.of(Path(path.toString())))) {
        socketChannel.register(selector, SelectionKey.OP_CONNECT)
        val pollUntil = System.nanoTime().nanoseconds + connectionTimeout
        do {
          var timeout: Duration
          do {
            // 100 was taken just as a beautiful number with no research.
            timeout = (pollUntil - System.nanoTime().nanoseconds).coerceAtMost(100.milliseconds)
            currentCoroutineContext().ensureActive()
          }
          while (timeout.isPositive() && selector.select(timeout.inWholeMilliseconds) == 0)
          selector.selectedKeys().clear()
        }
        while (!socketChannel.finishConnect() && timeout > ZERO)
      }
    }
  }
  catch (e: IOException) {
    throw EelConnectionError.UnknownFailure(e.toString(), e)
  }
  if (!socketChannel.isConnected) {
    throw EelConnectionError.ConnectionProblem("Timed out waiting $connectionTimeout")
  }
}

private suspend fun getConnectionToRemotePortImpl(args: GetConnectionToRemotePortArgs): Connection {
  // a call that throws, including a cancel, leaves no open channel.
  // it also covers a ready result that `withContext` drops on a cancel.
  var openedChannel: SocketChannel? = null
  try {
    return withContext(Dispatchers.IO) {
      val socketChannel = args.protocolPreference.protocolFamily?.let {
        SocketChannel.open(it)
      } ?: SocketChannel.open()
      openedChannel = socketChannel
      connectSocketChannel(socketChannel, args)
      SocketAdapter(socketChannel)
    }
  }
  catch (e: Throwable) {
    try {
      openedChannel?.close()
    }
    catch (closeError: Throwable) {
      e.addSuppressed(closeError)
    }
    throw e
  }
}

private suspend fun connectSocketChannel(socketChannel: SocketChannel, args: GetConnectionToRemotePortArgs) {
  args.configureSocketBeforeConnection(ConfigurableClientSocketImpl(socketChannel.socket()))
  socketChannel.configureBlocking(false)
  try {
    Selector.open().use { selector ->
      if (!socketChannel.connect(args.asInetSocketAddress)) {
        socketChannel.register(selector, SelectionKey.OP_CONNECT)
        val pollUntil = System.nanoTime().nanoseconds + args.timeout
        do {
          var timeout: Duration
          do {
            // 100 was taken just as a beautiful number with no research.
            timeout = (pollUntil - System.nanoTime().nanoseconds).coerceAtMost(100.milliseconds)
            currentCoroutineContext().ensureActive()
          }
          while (timeout.isPositive() && selector.select(timeout.inWholeMilliseconds) == 0)
          selector.selectedKeys().clear()
        }
        while (!socketChannel.finishConnect() && timeout > ZERO)
      }
    }
  }
  catch (e: IOException) {
    throw EelConnectionError.UnknownFailure(e.toString(), e)
  }
  if (!socketChannel.isConnected) {
    // TODO IMO Timeouts deserve a dedicated exception.
    throw EelConnectionError.ConnectionProblem("Timed out waiting ${args.timeout}")
  }
}

@OptIn(DelicateCoroutinesApi::class)
private suspend fun getAcceptorForRemotePortImpl(args: GetAcceptorForRemotePort): ConnectionAcceptor {
  val channel = computeDetached {
    try {
      ServerSocketChannel.open().apply {
        bind(args.asInetSocketAddress, 50)  // Default backlog size, same as ServerSocket default.
        logger.info("Listening for $localAddress")
      }
    }
    catch (e: IOException) {
      throw EelConnectionError.UnknownFailure(e.localizedMessage, e)
    }
  }
  args.configureServerSocket(ConfigurableServerSocketImpl(channel.socket()))
  return ConnectionAcceptorImpl(channel, ApplicationManager.getApplication().service<MyService>().scope + Dispatchers.IO)
}

private val EelIpPreference.protocolFamily: ProtocolFamily?
  get() = when (this) {
    EelIpPreference.PREFER_V4 -> StandardProtocolFamily.INET
    EelIpPreference.PREFER_V6 -> StandardProtocolFamily.INET6
    EelIpPreference.USE_SYSTEM_DEFAULT -> null
  }

private val HostAddress.asInetSocketAddress: InetSocketAddress get() = InetSocketAddress(hostname, port.toInt())

@VisibleForTesting
class ConnectionAcceptorImpl(private val boundServerSocket: ServerSocketChannel, scope: CoroutineScope) : ConnectionAcceptor {
  private val _incomingConnections = Channel<Connection>()
  override val incomingConnections: ReceiveChannel<Connection> = _incomingConnections
  override val boundAddress: ResolvedSocketAddress = boundServerSocket.localAddress.asResolvedSocketAddress

  private val listenSocket: Job

  init {
    assert(boundServerSocket.isOpen)
    boundServerSocket.configureBlocking(false)
    listenSocket =
      scope.launch(CoroutineName("eel socket accept")) {
        val selector = Selector.open()

        try {
          boundServerSocket.register(selector, SelectionKey.OP_ACCEPT)
          while (isActive) {
            while (selector.select(100) == 0) {  // 100 was taken just as a beautiful number with no research.
              ensureActive()
            }
            selector.selectedKeys().clear()

            val channel = boundServerSocket.accept()
            logger.info("Connection from ${channel.socket().remoteSocketAddress}")
            try {
              _incomingConnections.send(SocketAdapter(channel))
            }
            catch (_: ClosedSendChannelException) {
              channel.close()
            }
          }
        }
        catch (e: IOException) {
          closeImpl(e)
        }
        finally {
          selector.close()
        }
      }
  }


  override suspend fun close() {
    closeImpl()
    listenSocket.join()
  }

  private fun closeImpl(err: Throwable? = null) {
    if (err != null) {
      fileLogger().warn("Closing with exception", err)
    }
    listenSocket.cancel()
    boundServerSocket.close()
    _incomingConnections.close(err)
    _incomingConnections.cancel()
  }
}

@Service
private class MyService(val scope: CoroutineScope)

private suspend fun copyWithLoggingAndErrorHandling(
  src: EelReceiveChannel,
  dest: EelSendChannel,
  title: String,
  onError: suspend (IOException) -> Unit,
) {
  try {
    copy(src, dest)
  }
  catch (e: CopyError) {
    when (e) {
      is CopyError.InError -> {
        logger.warn("$title input error", e.cause)
        onError(e.cause as IOException)
      }
      is CopyError.OutError -> {
        logger.warn("$title output error", e.cause)
        onError(e.cause as IOException)
      }
    }
  }
}
