// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.utils

import com.intellij.credentialStore.Credentials
import com.intellij.util.Url
import com.intellij.util.Urls
import com.intellij.util.io.URLUtil
import com.intellij.util.net.ProxyConfiguration
import com.intellij.util.net.ProxyCredentialStore
import com.intellij.util.net.ProxySettings
import org.jetbrains.annotations.ApiStatus
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@ApiStatus.Internal
object PyProxyUtils {
  private const val SOCKS5_SCHEME = "socks5"

  /**
   * The `--proxy` argument for a `pip install` against [indexUrl], or `null` when the active
   * proxy configuration is not a static proxy or when its "No proxy" exceptions exempt the
   * install target.
   *
   * The caller passes the actual URL pip will hit. A `null` [indexUrl] keeps the proxy on
   * and skips the exemption check: silently dropping the proxy for an unknown target could
   * leak internal traffic to the open network.
   */
  fun proxyStringFor(indexUrl: Url?): String? =
    buildProxyString(ProxySettings.getInstance().getProxyConfiguration(), indexUrl)

  /**
   * [configuration] and [indexUrl] isolated so a test can pin behaviour without reaching
   * the application-level [ProxySettings]. Returns `null` on any non-static configuration and
   * on a static one whose exceptions match [indexUrl]'s host. A `null` [indexUrl] keeps the
   * proxy on and skips the exemption check.
   */
  fun buildProxyString(configuration: ProxyConfiguration, indexUrl: Url?): String? = when (configuration) {
    is ProxyConfiguration.StaticProxyConfiguration -> buildStaticProxyString(configuration, indexUrl)
    is ProxyConfiguration.ProxyAutoConfiguration,
    is ProxyConfiguration.AutoDetectProxy,
    is ProxyConfiguration.DirectProxy,
      -> null
  }

  private fun buildStaticProxyString(configuration: ProxyConfiguration.StaticProxyConfiguration, indexUrl: Url?): String? {
    if (indexUrl != null && isExempted(configuration.exceptions, indexUrl)) return null
    val credentials = ProxyCredentialStore.getInstance().getCredentials(configuration.host, configuration.port)
    return formatProxyUrl(configuration, credentials)
  }

  /** `<scheme>://[user:password@]host:port`, with user and password percent-encoded. */
  fun formatProxyUrl(configuration: ProxyConfiguration.StaticProxyConfiguration, credentials: Credentials?): String {
    val user = credentials?.userName
    val userInfo = if (!user.isNullOrEmpty()) "${encode(user)}:${encode(credentials.getPasswordAsString().orEmpty())}@" else ""
    val scheme = when (configuration.protocol) {
      ProxyConfiguration.ProxyProtocol.HTTP -> URLUtil.HTTP_PROTOCOL
      ProxyConfiguration.ProxyProtocol.SOCKS -> SOCKS5_SCHEME
    }
    return "$scheme${URLUtil.SCHEME_SEPARATOR}$userInfo${configuration.host}:${configuration.port}"
  }

  private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

  /** Whether the "No proxy" [exceptions] match the host of [indexUrl]. */
  fun isExempted(exceptions: String, indexUrl: Url): Boolean {
    if (exceptions.isBlank()) return false
    val host = Urls.parseAsJavaUriWithoutParameters(indexUrl.toExternalForm())?.host ?: return false
    return ProxyConfiguration.buildProxyExceptionsMatcher(exceptions).test(host)
  }

  /**
   * Parses a user-supplied index URL into a platform [Url]. A scheme-less URL is retried with
   * `https://` prepended so `pypi.company.corp/simple` still resolves. Returns `null` for an
   * empty, relative or unparseable URL.
   */
  fun parseIndexUrl(url: String?): Url? {
    if (url.isNullOrBlank()) return null
    val candidate = if (URLUtil.SCHEME_SEPARATOR in url) url
    else "${URLUtil.HTTPS_PROTOCOL}${URLUtil.SCHEME_SEPARATOR}$url"
    return Urls.parseEncoded(candidate)?.takeIf { !it.authority.isNullOrBlank() }
  }
}
