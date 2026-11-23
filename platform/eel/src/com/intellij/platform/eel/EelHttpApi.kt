// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel

import com.intellij.platform.eel.path.EelPath
import org.jetbrains.annotations.ApiStatus
import java.io.IOException

/**
 * HTTP downloads that run inside the environment, reached via [EelApi.http].
 *
 * The environment resolves the host, opens the connection, and writes the file. The payload never passes through the IDE host.
 * So a download inside a container or a WSL distribution uses the network and the proxy settings of that environment.
 *
 * ```kotlin
 * eel.http.download(target = EelPath.parse("/tmp/ijent.tar.gz", eel.descriptor), url = "https://example.com/ijent.tar.gz").eelIt()
 * ```
 */
@ApiStatus.Internal
interface EelHttpApi {
  val descriptor: EelDescriptor

  /**
   * Downloads [DownloadOptions.url] into the file [DownloadOptions.target] inside the environment.
   *
   * The download follows a redirect to an `http` or an `https` URL. A redirect to another scheme fails.
   * An HTTP status that is not a success is a failure.
   * The parent directory of the target must exist. An existing target is overwritten.
   * A failed download can leave a partial file at the target.
   *
   * The download uses [DownloadOptions.proxy]. The default is the proxy of the environment, see [Proxy.System].
   *
   * @throws DownloadError with the typed cause. A failed connection also implements [EelNetworkError], see [DownloadError].
   *  Any other failure is [DownloadError.Other], for example a timeout. An implementation that cannot find the cause also throws it.
   */
  @Throws(DownloadError::class)
  @ThrowsChecked(DownloadError::class)
  suspend fun download(@GeneratedBuilder options: DownloadOptions)

  @ApiStatus.Internal
  interface DownloadOptions {
    /** An absolute `http` or `https` URL. */
    val url: String

    /** The file to write inside the environment. */
    val target: EelPath

    /** The proxy that the download uses. The default is [Proxy.System]. */
    val proxy: Proxy get() = Proxy.System
  }

  /**
   * The proxy for a download. The source is the machine where the environment runs.
   */
  @ApiStatus.Internal
  sealed interface Proxy {
    /** No proxy. The download uses a direct connection. */
    object None : Proxy

    /**
     * The proxy from the environment variables of the process that makes the download, for example `HTTPS_PROXY`.
     * A variable that only a login shell sets does not apply.
     */
    object System : Proxy

    /** An explicit proxy. The download ignores the proxy environment variables. */
    class Custom : Proxy {
      /**
       * A full proxy URL, for example `http://host:3128` or `socks5://host:1080`.
       * The scheme is `http`, `https`, `socks4`, `socks4a`, `socks5` or `socks5h`.
       * Give the credentials to the constructor, not in the URL.
       */
      val url: String

      /** The user name, or `null` for a proxy without authentication. */
      val username: String?

      /** The password, or `null` for a proxy without authentication. */
      val password: String?

      /** A proxy without authentication. */
      constructor(url: String) {
        this.url = url
        this.username = null
        this.password = null
      }

      /** A proxy with authentication. */
      constructor(url: String, username: String, password: String) {
        this.url = url
        this.username = username
        this.password = password
      }
    }
  }

  /**
   * A typed download failure. The caller can match the cause.
   *
   * [HostUnresolved], [ConnectionRefused], [NetworkUnreachable] and [Tls] also implement [EelNetworkError],
   * the common type of the Eel network errors.
   *
   * The message does not hold the URL, because a URL can hold a secret.
   */
  @ApiStatus.Internal
  sealed class DownloadError : IOException {
    constructor(message: String) : super(message)
    constructor(message: String, cause: Throwable) : super(message, cause)

    /** The host name did not resolve. */
    class HostUnresolved(message: String) : DownloadError(message), EelNetworkError

    /** The connection was refused. */
    class ConnectionRefused(message: String) : DownloadError(message), EelNetworkError

    /** The network was unreachable. */
    class NetworkUnreachable(message: String) : DownloadError(message), EelNetworkError

    /** A TLS error occurred. */
    class Tls(message: String) : DownloadError(message), EelNetworkError

    /** The server answered with a status that is not a success. */
    class HttpStatus(val status: Int, message: String) : DownloadError(message)

    /** The target file cannot be written inside the environment. */
    class WriteError(message: String) : DownloadError(message)

    /** Any other failure. */
    class Other : DownloadError {
      constructor(message: String) : super(message)
      constructor(message: String, cause: Throwable) : super(message, cause)
    }
  }
}
