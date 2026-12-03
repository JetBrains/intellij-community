// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics

import com.intellij.ide.Region
import com.intellij.internal.statistic.eventLog.ExternalEventLogSettings
import com.intellij.internal.statistic.eventLog.StatsAppConnectionSettings
import com.intellij.internal.statistic.eventLog.connection.CachedConfigurationClient
import com.intellij.internal.statistic.eventLog.connection.EventLogUploadSettingsClient
import com.intellij.internal.statistic.eventLog.connection.metadata.StatsBasicConnectionSettings
import com.intellij.internal.statistic.eventLog.connection.metadata.StatsConnectionSettings
import com.intellij.internal.statistic.eventLog.connection.metadata.StatsProxyInfo
import com.intellij.internal.statistic.eventLog.connection.metadata.createJvmHttpClient
import com.intellij.internal.statistic.eventLog.validator.storage.FusComponentProvider
import com.intellij.internal.statistic.utils.StatisticsUploadAssistant
import com.intellij.openapi.Disposable
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.fus.reporting.FusHttpClient
import com.jetbrains.fus.reporting.configuration.ConfigurationClientFactory
import com.jetbrains.fus.reporting.configuration.RegionCode
import com.jetbrains.fus.reporting.jvm.ProxyInfo
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Proxy

private const val URL = "https://localhost/"
private const val RECORDER = "FUS"
private const val PRODUCT_CODE = "IC"
private const val PRODUCT_VERSION = "2025.1"
private const val CONFIG_URL = "https://resources.jetbrains.com/storage/fus/config/v4/FUS/IC.json"
private const val CHINA_CONFIG_URL = "https://resources.jetbrains.com.cn/storage/fus/config/v4/FUS/IC.json"
private const val TEST_CONFIG_URL = "https://resources.jetbrains.com/storage/fus/config/v4/test/FUS/IC.json"

@TestApplication
class ExternalEventLogSettingsTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private class TestExternalEventLogSettings : ExternalEventLogSettings {
    override fun forceDisableCollectionConsent(): Boolean = true
    override fun forceLoggingAlwaysEnabled(): Boolean = true
    override fun getExtraLogUploadHeaders(): Map<String, String> = emptyMap()
  }

  private val connectionSettings = StatsAppConnectionSettings()
  private lateinit var httpClient: FusHttpClient
  @BeforeEach
  fun setUp() {
    installEp()
  }

  fun installEp() {
    ExtensionTestUtil.maskExtensions(ExternalEventLogSettings.EP_NAME, listOf(TestExternalEventLogSettings()), disposable)
  }

  fun setupHttpClientRequestBuilders() {
    httpClient = connectionSettings.createJvmHttpClient()
  }

  @Test
  fun testSubstitution() {
    setupHttpClientRequestBuilders()
    val configurationClient = CachedConfigurationClient(
      delegate = ConfigurationClientFactory.create(
        recorderId = RECORDER,
        productCode = PRODUCT_CODE,
        productVersion = PRODUCT_VERSION,
        isTestConfiguration = false,
        httpClient = httpClient,
        regionCode = RegionCode.ALL,
        serializer = FusComponentProvider.FusJacksonSerializer()
      ),
      cacheTimeoutMs = 1,
    )
    Assertions.assertThat(configurationClient.configurationUrl).isNotEqualTo(URL)
  }

  /**
   * Check that the config url is https://resources.jetbrains.com/storage/fus/config/v4/FUS/IC.json for other regions.
   */
  @Test
  fun testUsualRegionConfigurationUrl() {
    setupHttpClientRequestBuilders()
    val configurationClient = CachedConfigurationClient(
      delegate = ConfigurationClientFactory.create(
        recorderId = RECORDER,
        productCode = PRODUCT_CODE,
        productVersion = PRODUCT_VERSION,
        isTestConfiguration = false,
        httpClient = httpClient,
        regionCode = RegionCode.ALL,
        serializer = FusComponentProvider.FusJacksonSerializer()
      ),
      cacheTimeoutMs = 1,
    )
    Assertions.assertThat(configurationClient.configurationUrl).isEqualTo(CONFIG_URL)
  }

  /**
   * Check that the config url is https://resources.jetbrains.com.cn/storage/fus/config/v4/FUS/IC.json for the China region.
   */
  @Test
  fun testChinaRegionConfigurationUrl() {
    setupHttpClientRequestBuilders()
    val configurationClient = CachedConfigurationClient(
      delegate = ConfigurationClientFactory.create(
        recorderId = RECORDER,
        productCode = PRODUCT_CODE,
        productVersion = PRODUCT_VERSION,
        isTestConfiguration = false,
        httpClient = httpClient,
        regionCode = RegionCode.CN,
        serializer = FusComponentProvider.FusJacksonSerializer()
      ),
      cacheTimeoutMs = 1,
    )
    Assertions.assertThat(configurationClient.configurationUrl).isEqualTo(CHINA_CONFIG_URL)
  }

  /**
   * Check that the config url is https://resources.jetbrains.com.cn/test/storage/fus/config/v4/FUS/IC.json for test.
   */
  @Test
  fun testTestEnvironmentConfigurationUrl() {
    setupHttpClientRequestBuilders()
    val configurationClient = CachedConfigurationClient(
      delegate = ConfigurationClientFactory.create(
        recorderId = RECORDER,
        productCode = PRODUCT_CODE,
        productVersion = PRODUCT_VERSION,
        isTestConfiguration = true,
        httpClient = httpClient,
        regionCode = RegionCode.ALL,
        serializer = FusComponentProvider.FusJacksonSerializer()
      ),
      cacheTimeoutMs = 1,
    )
    Assertions.assertThat(configurationClient.configurationUrl).isEqualTo(TEST_CONFIG_URL)
  }

  /**
   * Check that the external name of com.intellij.ide.CHINA is equal "china"
   */
  @Test
  fun testChinaRegion() {
    Assertions.assertThat(EventLogUploadSettingsClient.chinaRegion).isEqualTo(Region.CHINA.externalName())
  }

  @Test
  fun testForceDisableCollectionConsent() {
    assertFalse(StatisticsUploadAssistant.isCollectAllowed())
  }

  @Test
  fun testForceCollectionWithoutRecord() {
    assertTrue(!StatisticsUploadAssistant.isCollectAllowed() && StatisticsUploadAssistant.isCollectAllowedOrForced())
  }

  @Test
  fun testProxyAuthIsPropagated() {
    val fakeAuth = object : StatsProxyInfo.StatsProxyAuthProvider {
      override val proxyLogin = "user"
      override val proxyPassword = "pass"
    }
    val fakeProxy = StatsProxyInfo(Proxy(Proxy.Type.HTTP, InetSocketAddress("proxy.host", 8080)), fakeAuth)
    val fakeSettings = StatsBasicConnectionSettings("test", proxy = fakeProxy)

    val result = buildProxyInfo(fakeSettings)

    Assertions.assertThat(result.proxyAuth).isNotNull()
    Assertions.assertThat(result.proxyAuth!!.proxyLogin).isEqualTo("user")
    Assertions.assertThat(result.proxyAuth!!.proxyPassword).isEqualTo("pass")
  }

  @Test
  fun testProxyWithoutAuthIsPropagated() {
    val fakeProxy = StatsProxyInfo(Proxy.NO_PROXY, null)
    val fakeSettings = StatsBasicConnectionSettings("test", proxy = fakeProxy)

    val result = buildProxyInfo(fakeSettings)

    Assertions.assertThat(result.proxyAuth).isNull()
  }

  private fun buildProxyInfo(settings: StatsConnectionSettings): ProxyInfo {
    val statsProxy = settings.provideProxy("https://example.com")
    return ProxyInfo(statsProxy.proxy, statsProxy.proxyAuth?.let { auth ->
      object : ProxyInfo.ProxyAuthProvider {
        override val proxyLogin: String? = auth.proxyLogin
        override val proxyPassword: String? = auth.proxyPassword
      }
    })
  }
}