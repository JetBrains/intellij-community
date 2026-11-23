// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.eel

import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelExecPosixApi
import com.intellij.platform.eel.EelExecWindowsApi
import com.intellij.platform.eel.EelHttpApi
import com.intellij.platform.eel.EelPosixProcess
import com.intellij.platform.eel.EelWindowsProcess
import com.intellij.platform.eel.download
import com.intellij.platform.eel.impl.base.CurlEelHttpApi
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.localEel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

@TestApplication
class EelLocalHttpApiTest {
  private val body = ByteArray(300_000) { it.toByte() }

  @Test
  fun `download writes the response body`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { server ->
      server.createContext("/file") { exchange ->
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
      val target = dir.resolve("file.bin")
      localEel.http.download(target.asEelPath(), "${server.url}/file").eelIt()
      assertContentEquals(body, target.readBytes())
    }
  }

  @Test
  fun `download follows a redirect`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { server ->
      server.serveBody("/file")
      server.createContext("/moved") { exchange ->
        exchange.responseHeaders.add("Location", "/file")
        exchange.sendResponseHeaders(302, -1)
        exchange.close()
      }
      val target = dir.resolve("file.bin")
      localEel.http.download(target.asEelPath(), "${server.url}/moved").eelIt()
      assertContentEquals(body, target.readBytes())
    }
  }

  @Test
  fun `download rejects a redirect to another scheme`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { server ->
      val source = dir.resolve("source.txt")
      source.writeText("curl must not read this file")
      server.createContext("/moved") { exchange ->
        exchange.responseHeaders.add("Location", source.toUri().toString())
        exchange.sendResponseHeaders(302, -1)
        exchange.close()
      }
      val target = dir.resolve("file.bin")
      assertFailsWith<EelHttpApi.DownloadError> {
        localEel.http.download(target.asEelPath(), "${server.url}/moved").eelIt()
      }
      assertFalse(target.exists(), "A rejected redirect must not create the target")
    }
  }

  @Test
  fun `download throws on an http error`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { server ->
      server.createContext("/missing") { exchange ->
        exchange.sendResponseHeaders(404, -1)
        exchange.close()
      }
      val target = dir.resolve("missing.bin")
      assertFailsWith<EelHttpApi.DownloadError> {
        localEel.http.download(target.asEelPath(), "${server.url}/missing").eelIt()
      }
    }
  }

  @Test
  fun `download rejects a url that is not http or https`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    val source = dir.resolve("source.txt")
    source.writeText("curl must not read this file")
    val target = dir.resolve("file.bin")
    assertFailsWith<EelHttpApi.DownloadError> {
      localEel.http.download(target.asEelPath(), source.toUri().toString()).eelIt()
    }
    assertFalse(target.exists(), "A rejected url must not create the target")
  }

  @Test
  fun `download uses the proxy of the environment by default`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { proxy ->
      proxy.serveBody("/")
      val target = dir.resolve("file.bin")
      curlWithEnvironment("http_proxy" to proxy.url, "NO_PROXY" to "", "no_proxy" to "")
        .download(target.asEelPath(), UNRESOLVED_ORIGIN_URL).eelIt()
      assertContentEquals(body, target.readBytes())
    }
  }

  @Test
  fun `download without a proxy ignores the proxy of the environment`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { server ->
      server.serveBody("/file")
      val target = dir.resolve("file.bin")
      // Nothing listens on the proxy port, so a success proves that curl did not use the proxy.
      curlWithEnvironment("http_proxy" to "http://127.0.0.1:${closedPort()}", "NO_PROXY" to "", "no_proxy" to "")
        .download(target.asEelPath(), "${server.url}/file").proxy(EelHttpApi.Proxy.None).eelIt()
      assertContentEquals(body, target.readBytes())
    }
  }

  @Test
  fun `download goes through a custom proxy and ignores NO_PROXY`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { proxy ->
      proxy.serveBody("/")
      val target = dir.resolve("file.bin")
      curlWithEnvironment("NO_PROXY" to "*", "no_proxy" to "*")
        .download(target.asEelPath(), UNRESOLVED_ORIGIN_URL).proxy(EelHttpApi.Proxy.Custom(proxy.url)).eelIt()
      assertContentEquals(body, target.readBytes())
    }
  }

  @Test
  fun `download sends the credentials of a custom proxy`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    withServer { proxy ->
      val authorization = AtomicReference<String?>()
      proxy.serveBody("/") { exchange -> authorization.set(exchange.requestHeaders.getFirst("Proxy-Authorization")) }
      val target = dir.resolve("file.bin")
      // The password has characters that the curl configuration must escape.
      val password = "pa\"ss\\word"
      localEel.http.download(target.asEelPath(), UNRESOLVED_ORIGIN_URL)
        .proxy(EelHttpApi.Proxy.Custom(proxy.url, username = "user", password = password))
        .eelIt()
      assertContentEquals(body, target.readBytes())
      assertEquals("Basic " + Base64.getEncoder().encodeToString("user:$password".toByteArray()), authorization.get())
    }
  }

  @Test
  fun `download rejects a proxy with an unknown scheme`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    val target = dir.resolve("file.bin")
    // curl reads each of these as an `http` proxy, and the native implementation refuses them.
    for (url in listOf("127.0.0.1:3128", "socks://127.0.0.1:1080")) {
      val error = assertFailsWith<EelHttpApi.DownloadError> {
        localEel.http.download(target.asEelPath(), UNRESOLVED_ORIGIN_URL).proxy(EelHttpApi.Proxy.Custom(url)).eelIt()
      }
      // The target host does not resolve, so the download fails also without the scheme check.
      // The message proves that the check refused the URL before curl started.
      assertEquals(true, "must have one of the schemes" in error.message.orEmpty(), "Unexpected message: ${error.message}")
    }
  }

  @Test
  fun `the error of a bad proxy url holds no secret`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    val target = dir.resolve("file.bin")
    // The port is not a number, so curl prints the whole proxy URL in its message.
    val url = "http://user:topsecret@127.0.0.1:not-a-port/?token=alsosecret"
    val error = assertFailsWith<EelHttpApi.DownloadError> {
      localEel.http.download(target.asEelPath(), UNRESOLVED_ORIGIN_URL).proxy(EelHttpApi.Proxy.Custom(url)).eelIt()
    }
    for (secret in listOf("topsecret", "alsosecret")) {
      assertEquals(false, secret in error.message.orEmpty(), "The message holds a secret: ${error.message}")
    }
  }

  /**
   * The `curl` implementation of the local Eel. Each `curl` process gets [environment] on top of the inherited environment.
   *
   * A test cannot change the environment of the IDE process, so it changes the environment of `curl`.
   */
  private fun curlWithEnvironment(vararg environment: Pair<String, String>): EelHttpApi {
    fun EelExecApi.ExecuteProcessOptions.withEnvironment(): EelExecApi.ExecuteProcessOptions {
      val options = this
      return object : EelExecApi.ExecuteProcessOptions by options {
        override val env: Map<String, String> get() = options.env + environment
      }
    }

    val exec = when (val exec = localEel.exec) {
      is EelExecPosixApi -> object : EelExecPosixApi by exec {
        override suspend fun spawnProcess(generatedBuilder: EelExecApi.ExecuteProcessOptions): EelPosixProcess =
          exec.spawnProcess(generatedBuilder.withEnvironment())
      }
      is EelExecWindowsApi -> object : EelExecWindowsApi by exec {
        override suspend fun spawnProcess(generatedBuilder: EelExecApi.ExecuteProcessOptions): EelWindowsProcess =
          exec.spawnProcess(generatedBuilder.withEnvironment())
      }
    }
    return CurlEelHttpApi(exec)
  }

  /** The stub answers each request itself. So a server with this handler at `/` works as a proxy for any origin. */
  private fun HttpServer.serveBody(path: String, onRequest: (HttpExchange) -> Unit = {}) {
    createContext(path) { exchange ->
      onRequest(exchange)
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
  }

  private suspend fun withServer(block: suspend (HttpServer) -> Unit) {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.start()
    try {
      block(server)
    }
    finally {
      server.stop(0)
    }
  }

  private val HttpServer.url: String get() = "http://127.0.0.1:${address.port}"

  /** Takes a free loopback port and releases it, so nothing listens there. */
  private fun closedPort(): Int = ServerSocket(0).use { it.localPort }

  private companion object {
    /** The host does not resolve, so a download of this URL succeeds only through a proxy. */
    const val UNRESOLVED_ORIGIN_URL = "http://origin.invalid/file"
  }
}
