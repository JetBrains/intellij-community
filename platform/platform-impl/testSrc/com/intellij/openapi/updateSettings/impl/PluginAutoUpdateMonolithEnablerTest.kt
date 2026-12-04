// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.PluginManagementPolicy
import com.intellij.ide.util.PropertiesComponent.getInstance
import com.intellij.openapi.Disposable
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateMonolithEnabler.Feature.Banner
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateMonolithEnabler.Feature.Notification
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.PlatformUtils
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter
import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@RegistryKey(key = "platform.enable.plugin.update.source.feature", value = "true")
@RegistryKey(key = "platform.disable.plugin.update.sources.ui.and.filtering.for.internal.users", value = "false")
@RegistryKey(key = "plugin.auto.update.enabler.enabled.in.monolith", value = "false")
@TestApplication
class PluginAutoUpdateMonolithEnablerTest {

  @TestDisposable
  private lateinit var disposable: Disposable

  private val project = projectFixture()
  private var originalAutoUpdateEnabled = false
  private var originalLocalAutoUpdateEnabled = false

  @BeforeEach
  fun setUp() {
    val settings = UpdateSettings.getInstance()
    originalAutoUpdateEnabled = settings.state.isPluginsAutoUpdateExplicitlyEnabled
    originalLocalAutoUpdateEnabled = settings.state.isPluginsAutoUpdateEnabledAutomaticallyInMonolith
    resetAutoUpdateState()
  }

  @AfterEach
  fun tearDown() {
    resetAutoUpdateState()
    val options = UpdateSettings.getInstance().state
    options.isPluginsAutoUpdateExplicitlyEnabled = originalAutoUpdateEnabled
    options.isPluginsAutoUpdateEnabledAutomaticallyInMonolith = originalLocalAutoUpdateEnabled
  }

  @Test
  fun `activity enables auto-update when all gates pass`(): Unit = timeoutRunBlocking {
    enableStartupActivity()
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    val options = UpdateSettings.getInstance().state
    assertTrue(options.isPluginsAutoUpdateEnabled)
    assertFalse(options.isPluginsAutoUpdateExplicitlyEnabled)
    val xml = XmlSerializer.serialize(options, SkipDefaultsSerializationFilter())
    assertTrue(xml.getChildren("option").none { it.getAttributeValue("name") == "PLUGINS_AUTO_UPDATE" })
    val restoredState = XmlSerializer.deserialize(xml, UpdateOptions::class.java)
    assertTrue(restoredState.isPluginsAutoUpdateEnabledAutomaticallyInMonolith)
    val detachedSettings = UpdateSettings()
    detachedSettings.state.copyFrom(options)
    assertFalse(detachedSettings.state.isPluginsAutoUpdateEnabled)
    assertNotificationShownOnRequest(true)
    assertBannerShownOnRequest(true)
  }

  @Test
  fun `explicit auto-update keeps its XML option`() {
    val xml = JDOMUtil.load("""
      <component name="UpdatesConfigurable">
        <option name="PLUGINS_AUTO_UPDATE" value="true" />
      </component>
    """.trimIndent())
    val state = XmlSerializer.deserialize(xml, UpdateOptions::class.java)
    assertTrue(state.isPluginsAutoUpdateEnabled)
    assertTrue(state.isPluginsAutoUpdateExplicitlyEnabled)
    val saved = XmlSerializer.serialize(state, SkipDefaultsSerializationFilter()).getChildren("option").single()
    assertEquals("PLUGINS_AUTO_UPDATE", saved.getAttributeValue("name"))
    assertEquals("true", saved.getAttributeValue("value"))
  }

  @Test
  fun `activity stays idle when its registry key is off`(): Unit = timeoutRunBlocking {
    enablePluginUpdateSourceFiltering()
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertAutoUpdateIsOff()
  }

  @Test
  fun `activity stays idle when the policy forbids auto-update`(): Unit = timeoutRunBlocking {
    enableStartupActivity()
    maskPluginManagementPolicyForbiddingAutoUpdate()
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertAutoUpdateIsOff()
  }

  @Test
  fun `activity stays idle when plugin update-source filtering is off`(): Unit = timeoutRunBlocking {
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateEnabler(disposable)
    Registry.get(PLUGIN_UPDATE_SOURCE_FILTER_REGISTRY_PROPERTY).setValue(false, disposable)
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertAutoUpdateIsOff()
  }

  @Test
  @SystemProperty(propertyKey = PlatformUtils.PLATFORM_PREFIX_KEY, propertyValue = PlatformUtils.JETBRAINS_CLIENT_PREFIX)
  fun `split frontend skips monolith auto-update rollout`() {
    enableStartupActivity()
    val settings = UpdateSettings.getInstance()
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertFalse(settings.state.isPluginsAutoUpdateEnabledAutomaticallyInMonolith)
    assertFalse(getInstance().getBoolean(RUN_ONCE_PROPERTY))

    settings.state.isPluginsAutoUpdateEnabledAutomaticallyInMonolith = true
    assertFalse(settings.isPluginsAutoUpdateEnabled)
    settings.isPluginsAutoUpdateEnabled = true
    assertTrue(settings.isPluginsAutoUpdateEnabled)

    Notification.enable()
    Banner.enable()
    assertFalse(PluginAutoUpdateMonolithEnabler.notifyAboutEnabledAutoUpdateIfNeeded(null))
    assertBannerShownOnRequest(false)
  }

  @Test
  fun `activity does not show follow-up UI when auto-update is already on`(): Unit = timeoutRunBlocking {
    enableStartupActivity()
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true

    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()

    assertTrue(UpdateSettings.getInstance().isPluginsAutoUpdateEnabled)
    assertNotificationShownOnRequest(false)
    assertBannerShownOnRequest(false)
  }

  @Test
  fun `activity enables auto-update only once`(): Unit = timeoutRunBlocking {
    enableStartupActivity()
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    PluginAutoUpdateMonolithEnabler.Feature.entries.forEach { it.disable() }
    UpdateSettings.getInstance().state.isPluginsAutoUpdateEnabled = false

    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertAutoUpdateIsOff()
  }

  @Test
  fun `a blocked activity does not consume the run-once key`(): Unit = timeoutRunBlocking {
    enablePluginUpdateSourceFiltering()
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertAutoUpdateIsOff()

    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateEnabler(disposable)
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateIfNeeded()
    assertNotificationShownOnRequest(true)
    assertBannerShownOnRequest(true)
  }

  @Test
  fun `notification is shown once when its flag is set and auto-update is on`() {
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true
    Notification.enable()
    assertTrue(Notification.isEnabled())
    PluginAutoUpdateMonolithEnabler.notifyAboutEnabledAutoUpdateIfNeeded(project.get())
    assertFalse(Notification.isEnabled())
  }

  @Test
  fun `notification flag is cleared when auto-update is off`() {
    Notification.enable()
    assertNotificationShownOnRequest(false)
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true
    assertFalse(Notification.isEnabled())
  }

  @Test
  fun `notification is skipped when its flag is not set`() {
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true

    assertNotificationShownOnRequest(false)
    assertFalse(Notification.isEnabled())
  }

  @Test
  fun `banner is shown once when its flag is set and auto-update is on`() {
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true
    Banner.enable()
    assertBannerShownOnRequest(true)
    assertBannerShownOnRequest(false)
  }

  @Test
  fun `banner flag is cleared when auto-update is off`() {
    Banner.enable()
    assertBannerShownOnRequest(false)
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true
    assertBannerShownOnRequest(false)
  }

  @Test
  fun `banner is skipped when its flag is not set`() {
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = true
    assertBannerShownOnRequest(false)
  }

  private fun enableStartupActivity() {
    PluginAutoUpdateMonolithEnabler.enablePluginAutoUpdateEnabler(disposable)
    enablePluginUpdateSourceFiltering()
  }

  private fun enablePluginUpdateSourceFiltering() {
    Registry.get(PLUGIN_UPDATE_SOURCE_FILTER_REGISTRY_PROPERTY).setValue(true, disposable)
  }

  private fun maskPluginManagementPolicyForbiddingAutoUpdate() {
    ExtensionTestUtil.maskExtensions(
      PluginManagementPolicy.EP,
      listOf(TestPluginManagementPolicy(autoUpdateAllowed = false)),
      disposable,
    )
  }

  private fun resetAutoUpdateState() {
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = false
    PluginAutoUpdateMonolithEnabler.Feature.entries.forEach { it.disable() }
    getInstance().unsetValue(RUN_ONCE_PROPERTY)
  }

  private fun assertAutoUpdateIsOff() {
    assertFalse(UpdateSettings.getInstance().isPluginsAutoUpdateEnabled)
    assertNotificationShownOnRequest(false)
    assertBannerShownOnRequest(false)
  }

  private fun assertNotificationShownOnRequest(expected: Boolean) {
    assertEquals(expected, PluginAutoUpdateMonolithEnabler.notifyAboutEnabledAutoUpdateIfNeeded(project.get()))
  }

  private fun assertBannerShownOnRequest(expected: Boolean) {
    assertEquals(expected, PluginAutoUpdateMonolithEnabler.createBannerIfNeeded() != null)
  }

  private class TestPluginManagementPolicy(
    private val autoUpdateAllowed: Boolean,
  ) : PluginManagementPolicy {
    override fun isUpgradeAllowed(localDescriptor: IdeaPluginDescriptor?, remoteDescriptor: IdeaPluginDescriptor?): Boolean = true
    override fun isDowngradeAllowed(localDescriptor: IdeaPluginDescriptor?, remoteDescriptor: IdeaPluginDescriptor?): Boolean = false
    override fun canEnablePlugin(descriptor: IdeaPluginDescriptor?): Boolean = true
    override fun canInstallPlugin(descriptor: IdeaPluginDescriptor?): Boolean = true
    override fun isInstallFromDiskAllowed(): Boolean = true
    override fun isPluginAutoUpdateAllowed(): Boolean = autoUpdateAllowed
  }

  private companion object {
    const val PLUGIN_UPDATE_SOURCE_FILTER_REGISTRY_PROPERTY = "platform.limit.plugin.update.source.by.configured.one"
    const val RUN_ONCE_PROPERTY = "RunOnceActivity.plugin.auto.update.checked.for.plugin.update.source"
  }
}
