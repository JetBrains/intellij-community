// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.packaging

import com.intellij.credentialStore.Credentials
import com.intellij.util.Urls
import com.intellij.util.net.ProxyConfiguration
import com.jetbrains.python.packaging.utils.PyProxyUtils
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * `pip install --proxy` must be skipped when the active proxy configuration exempts the
 * install target via its "No proxy" exceptions list. The target is whatever URL the caller
 * hands in; the util does not guess a default.
 */
internal class PyProxyUtilsTest {

  @Test
  fun `blank input yields no url`() {
    assertThat(PyProxyUtils.parseIndexUrl(null)).isNull()
    assertThat(PyProxyUtils.parseIndexUrl("")).isNull()
    assertThat(PyProxyUtils.parseIndexUrl("   ")).isNull()
  }

  @Test
  fun `full url is accepted`() {
    val url = PyProxyUtils.parseIndexUrl("https://pypi.company.corp/simple")
    assertThat(url?.authority).isEqualTo("pypi.company.corp")
  }

  @Test
  fun `scheme-less url is retried with https prepended`() {
    assertThat(PyProxyUtils.parseIndexUrl("pypi.company.corp/simple")?.authority).isEqualTo("pypi.company.corp")
    assertThat(PyProxyUtils.parseIndexUrl("pypi.company.corp")?.authority).isEqualTo("pypi.company.corp")
  }

  @Test
  fun `exact host match exempts the proxy`() {
    val url = Urls.newFromEncoded("https://pypi.company.corp/simple")
    assertThat(PyProxyUtils.isExempted("pypi.company.corp", url)).isTrue()
  }

  @Test
  fun `wildcard glob exempts the matching host`() {
    val url = Urls.newFromEncoded("https://pypi.company.corp/simple")
    assertThat(PyProxyUtils.isExempted("*.company.corp", url)).isTrue()
  }

  @Test
  fun `empty exceptions never exempt`() {
    val url = Urls.newFromEncoded("https://pypi.org/simple")
    assertThat(PyProxyUtils.isExempted("", url)).isFalse()
  }

  @Test
  fun `unrelated exceptions do not exempt`() {
    val url = Urls.newFromEncoded("https://pypi.company.corp/simple")
    assertThat(PyProxyUtils.isExempted("*.other.corp,192.168.*", url)).isFalse()
  }

  @Test
  fun `exception match drops the proxy for a static configuration`() {
    val cfg = ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.HTTP, "proxy.corp", 8080, "*.company.corp")
    val url = Urls.newFromEncoded("https://pypi.company.corp/simple")
    assertThat(PyProxyUtils.buildProxyString(cfg, url)).isNull()
  }

  @Test
  fun `non-static configuration yields null`() {
    val url = Urls.newFromEncoded("https://pypi.org/simple")
    assertThat(PyProxyUtils.buildProxyString(ProxyConfiguration.direct, url)).isNull()
    assertThat(PyProxyUtils.buildProxyString(ProxyConfiguration.autodetect, url)).isNull()
  }

  @Test
  fun `host port only yields credential-less proxy url`() {
    val cfg = staticProxy()
    assertThat(PyProxyUtils.formatProxyUrl(cfg, credentials = null)).isEqualTo("http://proxy.corp:8080")
    assertThat(PyProxyUtils.formatProxyUrl(cfg, Credentials(user = "", password = "secret"))).isEqualTo("http://proxy.corp:8080")
  }

  @Test
  fun `plain credentials appear verbatim in the proxy url`() {
    assertThat(PyProxyUtils.formatProxyUrl(staticProxy(), Credentials("alice", "s3cret")))
      .isEqualTo("http://alice:s3cret@proxy.corp:8080")
  }

  @Test
  fun `space in credentials is percent-encoded not plus`() {
    val url = PyProxyUtils.formatProxyUrl(staticProxy(), Credentials("alice doe", "p ss"))
    assertThat(url).isEqualTo("http://alice%20doe:p%20ss@proxy.corp:8080")
    assertThat(url).doesNotContain("+")
  }

  @Test
  fun `reserved characters in credentials are percent-encoded`() {
    val url = PyProxyUtils.formatProxyUrl(staticProxy(), Credentials("user@corp", "p/w?x#y"))
    assertThat(url).isEqualTo("http://user%40corp:p%2Fw%3Fx%23y@proxy.corp:8080")
  }

  @Test
  fun `SOCKS proxy uses socks5 scheme`() {
    val cfg = ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.SOCKS, "proxy.corp", 1080, "")
    assertThat(PyProxyUtils.formatProxyUrl(cfg, credentials = null)).isEqualTo("socks5://proxy.corp:1080")
  }

  @Test
  fun `host with underscore is accepted verbatim`() {
    val cfg = ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.HTTP, "my_proxy.corp", 8080, "")
    assertThat(PyProxyUtils.formatProxyUrl(cfg, Credentials("alice", "s3cret")))
      .isEqualTo("http://alice:s3cret@my_proxy.corp:8080")
  }

  @Test
  fun `url outside exceptions keeps proxy on`() {
    val cfg = staticProxy(exceptions = "*.company.corp")
    val url = Urls.newFromEncoded("https://pypi.org/simple")
    assertThat(PyProxyUtils.isExempted(cfg.exceptions, url)).isFalse()
  }

  private fun staticProxy(exceptions: String = ""): ProxyConfiguration.StaticProxyConfiguration =
    ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.HTTP, "proxy.corp", 8080, exceptions)
}
