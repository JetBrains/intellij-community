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

/**
 * [EelHttpApi] that runs the `curl` executable of the environment through [exec].
 *
 * It needs `curl` in the `PATH` of the environment. The local Eel uses it. An IJent environment downloads through the native agent.
 *
 * `curl` does not report a typed cause, so every failure is [EelHttpApi.DownloadError.Other].
 *
 * `curl` has no limit for one wait for more data. It limits the average speed instead. So a transfer
 * of less than one byte in a second fails here, and the native implementation keeps it.
 */
@ApiStatus.Internal
class CurlEelHttpApi(private val exec: EelExecApi) : EelHttpApi {
  override val descriptor: EelDescriptor get() = exec.descriptor

  @Throws(EelHttpApi.DownloadError::class)
  override suspend fun download(options: EelHttpApi.DownloadOptions): Unit = coroutineScope {
    val proxy = curlProxy(options.proxy)
    val args = listOf("--fail", "--silent", "--show-error", "--location") +
               // The native implementation accepts only these schemes. Without the limit, curl also reads `file` and `ftp`.
               listOf("--proto", "=http,https", "--proto-redir", "=http,https") +
               // Without this option, curl reads `[]` and `{}` in the URL as a pattern of several URLs.
               listOf("--globoff") +
               // curl stops a transfer that gets less than one byte in a second for the full stall time.
               listOf("--connect-timeout", "$CONNECT_TIMEOUT_SECONDS", "--speed-limit", "1", "--speed-time", "$STALL_TIMEOUT_SECONDS") +
               proxy.args +
               listOf("--output", options.target.toString(), "--", options.url)
    val process = try {
      exec.spawnProcess("curl")
        .args(args)
        .scope(this)
        .eelIt()
    }
    catch (e: ExecuteProcessException) {
      throw EelHttpApi.DownloadError.Other("Cannot start curl in ${descriptor.name}: ${e.message}", e)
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
      throw EelHttpApi.DownloadError.Other("curl exited with code ${result.exitCode}: ${redactUrls(result.stderrString.trim())}")
    }
  }
}

// The two time limits have the values of the native implementation, which chose them at random. You can change them freely.
private const val CONNECT_TIMEOUT_SECONDS = 30
private const val STALL_TIMEOUT_SECONDS = 60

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
      throw EelHttpApi.DownloadError.Other("the proxy URL must have one of the schemes ${PROXY_SCHEMES.joinToString(", ")}")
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

/**
 * Replaces each URL of [text] with its scheme and `***`.
 *
 * `curl` prints the proxy URL in some messages, for example when it cannot parse the URL.
 * Each part of a URL can hold a secret, and the message of an exception reaches a log.
 * The native implementation keeps the URL out of each message, so this keeps one rule for the two.
 */
private fun redactUrls(text: String): String = URL_IN_TEXT.replace(text, "\$1***")

private val URL_IN_TEXT = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)[^\s'"]+""")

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
