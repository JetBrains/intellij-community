// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelPosixApi
import com.intellij.platform.eel.EelWindowsApi
import com.intellij.platform.eel.channels.EelReceiveChannel
import com.intellij.platform.eel.channels.EelSendChannel
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.ijent.fs.IjentExecPosixApi
import com.intellij.platform.ijent.fs.IjentExecWindowsApi
import com.intellij.platform.ijent.fs.IjentFileSystemApi
import com.intellij.platform.ijent.fs.IjentFileSystemPosixApi
import com.intellij.platform.ijent.fs.IjentFileSystemWindowsApi
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus
import java.util.UUID

/**
 * Client-side mutual TLS credentials returned by [IjentApi.requestTcpSockets].
 */
@ApiStatus.Internal
class IjentClientTlsCredentials(
  val authority: String,
  val certificateAuthorityPem: String,
  val clientCertificatePem: String,
  val clientPrivateKeyPem: String,
) {
  override fun toString(): String =
    "IjentClientTlsCredentials(authority=$authority, clientPrivateKeyPem=<redacted>)"
}

/**
 * Bound TCP listener address and client mutual TLS credentials returned by [IjentApi.requestTcpSockets].
 */
@ApiStatus.Internal
class IjentTransportTcpSocket(
  val host: String,
  val port: Int,
  val tlsCredentials: IjentClientTlsCredentials,
) {
  override fun toString(): String =
    "IjentTransportTcpSocket(host=$host, port=$port, tlsCredentials=$tlsCredentials)"
}

/**
 * Provides access to an IJent process running on some machine.
 * An instance of this interface gives the ability to run commands on a local or a remote machine. Every instance corresponds to
 * a single machine, i.e., unlike Run Targets, if IJent is launched in a Docker container, every call to execute a process
 * (see [com.intellij.platform.eel.EelExecApi]) runs a command in the same Docker container.
 *
 * Usually, [com.intellij.platform.ijent.deploy] creates instances of [com.intellij.platform.ijent.IjentApi].
 */
sealed interface IjentApi : EelApi, AutoCloseable {

  /**
   * Checks if the API is active and is safe to use. If it returns false, IJent on the other side is certainly unavailable.
   * If it returns true, it's likely available.
   *
   * The property must return true as soon as [close] is called.
   *
   * The property must not perform any blocking operation and must work fast.
   */
  val isRunning: Boolean

  /**
   * Returns basic info about the process that doesn't change during the lifetime of the process.
   */
  val ijentProcessInfo: IjentProcessInfo

  /**
   * Explicitly terminates the process on the remote machine.
   *
   * The method is not supposed to block the current thread.
   *
   * For awaiting, use [waitUntilExit].
   */
  override fun close()

  /**
   * Suspends until the IJent process on the remote side terminates.
   * This method doesn't throw exceptions.
   */
  suspend fun waitUntilExit()

  /** Sends a side-effect-free request containing [data] and returns IJent's response. */
  @ApiStatus.Internal
  suspend fun testRequest(data: String = ""): String

  /** Opens a bidirectional stream on collection and returns one echo for each request in order. */
  @ApiStatus.Internal
  fun testStream(requests: Flow<String>): Flow<String>

  @ApiStatus.Internal
  fun addGrpcChannel(input: EelReceiveChannel, output: EelSendChannel)

  @ApiStatus.Internal
  fun addSpecialChannel(input: EelReceiveChannel, output: EelSendChannel)

  /**
   * Asks IJent to bind a mutual TLS TCP listener on `127.0.0.1` and on `::1`.
   * IJent skips a host it cannot bind.
   * Returns `null` when dynamic TCP transports are unavailable or every listener fails to initialize.
   */
  @ApiStatus.Internal
  suspend fun requestTcpSockets(): Collection<IjentTransportTcpSocket>?

  /**
   * Asks IJent to bind a mutual TLS TCP listener on each host.
   * IJent skips a host it cannot bind.
   * Returns `null` when dynamic TCP transports are unavailable or every listener fails to initialize.
   */
  @ApiStatus.Internal
  suspend fun requestTcpSockets(host: String, vararg moreHosts: String): Collection<IjentTransportTcpSocket>?

  /** Docs: [com.intellij.platform.eel.EelExecApi] */
  override val exec: EelExecApi

  override val fs: IjentFileSystemApi
}

interface IjentPosixApi : IjentApi, EelPosixApi {
  override val fs: IjentFileSystemPosixApi
  override val exec: IjentExecPosixApi
  override val tunnels: IjentTunnelsPosixApi

  suspend fun requestHyperVTransports(vmId: UUID): Boolean  // TODO Make API look like with Unix sockets

  @ApiStatus.Internal
  suspend fun requestUnixSockets(): IjentTransportUnixSockets?

  class IjentTransportUnixSockets(val grpcSocketPath: EelPath, val binarySocketPath: EelPath?)  // TODO Rename
}

interface IjentWindowsApi : IjentApi, EelWindowsApi {
  override val fs: IjentFileSystemWindowsApi
  override val exec: IjentExecWindowsApi
  override val tunnels: IjentTunnelsWindowsApi
}
