// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.base

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelHttpApi
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.channels.EelSendChannelException
import com.intellij.platform.eel.provider.utils.awaitProcessResult
import com.intellij.platform.eel.provider.utils.sendWholeText
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.spawnProcess
import kotlinx.coroutines.coroutineScope
import org.jetbrains.annotations.ApiStatus
import java.io.IOException

/**
 * [EelHttpApi] that runs the `curl` executable of the environment through [exec].
 *
 * It needs `curl` in the `PATH` of the environment. A native implementation replaces it when the agent learns HTTP.
 */
@ApiStatus.Internal
class CurlEelHttpApi(private val exec: EelExecApi) : EelHttpApi {
  override val descriptor: EelDescriptor get() = exec.descriptor

  @Throws(IOException::class)
  override suspend fun download(options: EelHttpApi.DownloadOptions): Unit = coroutineScope {
    val proxy = curlProxy(options.proxy)
    val args = listOf("--fail", "--silent", "--show-error", "--location") +
               proxy.args +
               listOf("--output", options.target.toString(), "--", options.url)
    val process = try {
      exec.spawnProcess("curl")
        .args(args)
        .scope(this)
        .eelIt()
    }
    catch (e: ExecuteProcessException) {
      throw IOException("Cannot start curl in ${descriptor.name}: ${e.message}", e)
    }
    if (proxy.stdinConfig != null) {
      try {
        process.stdin.sendWholeText(proxy.stdinConfig)
        process.stdin.close(null)
      }
      catch (_: EelSendChannelException) {
        // curl exited before it read the configuration. The exit code reports the cause.
      }
    }
    val result = process.awaitProcessResult()
    if (result.exitCode != 0) {
      throw IOException("curl exited with code ${result.exitCode} for ${options.url}: ${result.stderrString.trim()}")
    }
  }
}

/**
 * The `curl` arguments for a proxy, and the configuration that `curl` reads from the standard input.
 */
private class CurlProxy(val args: List<String>, val stdinConfig: String?)

/** The proxy schemes that the native implementation accepts. */
private val PROXY_SCHEMES = listOf("http", "https", "socks4", "socks4a", "socks5", "socks5h")

private fun curlProxy(proxy: EelHttpApi.Proxy): CurlProxy = when (proxy) {
  // curl reads the proxy from the environment variables by default.
  EelHttpApi.Proxy.System -> CurlProxy(emptyList(), null)
  EelHttpApi.Proxy.None -> CurlProxy(listOf("--noproxy", "*"), null)
  is EelHttpApi.Proxy.Custom -> {
    // curl reads a URL without a scheme, and an unknown scheme, as `http`. The native implementation
    // refuses both, so this check keeps one rule for the two implementations.
    val scheme = proxy.url.substringBefore("://", missingDelimiterValue = "")
    if (scheme.lowercase() !in PROXY_SCHEMES) {
      throw IOException("the proxy URL must have one of the schemes ${PROXY_SCHEMES.joinToString(", ")}")
    }
    // The proxy settings go through the standard input, so the process list shows no proxy URL and no credentials.
    val config = buildString {
      append("proxy = \"${escapeCurlConfigValue(proxy.url)}\"\n")
      // An empty `noproxy` list overrides the `NO_PROXY` environment variable, so the explicit proxy always applies.
      append("noproxy = \"\"\n")
      val username = proxy.username
      val password = proxy.password
      if (username != null && password != null) {
        append("proxy-user = \"${escapeCurlConfigValue("$username:$password")}\"\n")
      }
    }
    CurlProxy(listOf("--config", "-"), config)
  }
}

/** Escapes a value for a quoted parameter of a `curl` configuration file. */
private fun escapeCurlConfigValue(value: String): String = buildString {
  for (char in value) {
    when (char) {
      '\\' -> append("\\\\")
      '"' -> append("\\\"")
      '\n' -> append("\\n")
      '\r' -> append("\\r")
      '\t' -> append("\\t")
      else -> append(char)
    }
  }
}
