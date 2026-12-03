// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryKeyBean
import com.intellij.openapi.util.registry.RegistryKeyDescriptor
import com.intellij.platform.testFramework.loadPluginWithText
import com.intellij.platform.testFramework.plugins.PluginSpec
import com.intellij.platform.testFramework.plugins.dependsIntellijModulesLang
import com.intellij.platform.testFramework.plugins.extensions
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.io.Ksuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

@TestApplication
// Synthetic plugins in this test do not contribute index extensions.
@SystemProperty(propertyKey = "intellij.indexes.skip.reload.on.plugin.load.unload", propertyValue = "true")
class RegistryKeyBeanPluginTest {
  // FIXME in-memory fs does not work, NonShareableJavaZipFilePool wants .toFile()
  //@RegisterExtension
  //@JvmField
  //val inMemoryFs = InMemoryFsExtension()
  // private val rootPath get() = inMemoryFs.fs.getPath("/")

  @TempDir
  lateinit var tempDir: Path

  private val rootPath get() = tempDir
  private val pluginsDir get() = rootPath.resolve("plugins")

  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun setUp() {
    tempDir = tempDir.toRealPath()
  }

  @Test
  fun `a dynamic key load is allowed`(): Unit = timeoutRunBlocking {
    val key = "test.plugin.registry.key.1"
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey(key, defaultValue = true))
    }
    loadPlugins(testDisposable, plugin1)
    assertThat(Registry.get(key).asBoolean()).isTrue()
  }

  @Test
  fun `a static override of a non-existing key is allowed`(): Unit = timeoutRunBlocking {
    val plugin = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true, overrides = true))
    }
    assertDoesNotThrow {
      emulateStaticRegistryLoad(plugin)
    }
  }

  @Test
  fun `a static override of a key is allowed`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = false))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true, overrides = true))
    }
    val registry = emulateStaticRegistryLoad(plugin1, plugin2)
    assertThat(registry["my.key"]).isNotNull()
    assertThat(registry["my.key"]!!.defaultValue.toBoolean()).isTrue()
  }

  @Test
  fun `a dynamic override of an existing key is forbidden`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true, overrides = true))
    }
    val message = executeAndReturnPluginLoadingWarning {
      loadPlugins(testDisposable, plugin1, plugin2)
    }
    assertThat(message).startsWith("A dynamically-loaded plugin plugin2 is forbidden to override the registry key my.key introduced by plugin1.")
  }

  @Test
  fun `loading of the key owner after overrider is a no-op`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = false))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true, overrides = true))
    }
    val registry = emulateStaticRegistryLoad(plugin2, plugin1)
    assertThat(registry["my.key"]).isNotNull()
    assertThat(registry["my.key"]!!.defaultValue.toBoolean()).isTrue()
  }

  @Test
  fun `loading two owners of same key replaces the key value but reports a diagnostic`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = false))
    }
    lateinit var registry: Map<String, RegistryKeyDescriptor>
    val message = executeAndReturnPluginLoadingWarning {
      registry = emulateStaticRegistryLoad(plugin1, plugin2)
    }
    assertThat(message).startsWith("Conflicting registry key definition for key my.key: it was defined by plugin plugin1 but redefined by plugin plugin2.")

    assertThat(registry["my.key"]).isNotNull
    assertThat(registry["my.key"]!!.defaultValue.toBoolean()).isFalse()
  }

  @Test
  fun `a dynamic load of a non-overriding key reports a diagnostic but works`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = true))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = false))
    }

    val message = executeAndReturnPluginLoadingWarning {
      loadPlugins(testDisposable, plugin1, plugin2)
    }
    assertThat(message).startsWith("Conflicting registry key definition for key my.key: it was defined by plugin plugin1 but redefined by plugin plugin2.")
    @Suppress("UnresolvedPluginConfigReference")
    assertThat(Registry.get("my.key").asBoolean()).isFalse()
  }

  @Test
  fun `a second override of an already overridden key is ignored but reports a diagnostic`(): Unit = timeoutRunBlocking {
    val pluginB = plugin("pluginB") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = "base"))
    }
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = "1", overrides = true))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = "2", overrides = true))
    }

    lateinit var registry: Map<String, RegistryKeyDescriptor>
    val message = executeAndReturnPluginLoadingWarning {
      registry = emulateStaticRegistryLoad(pluginB, plugin1, plugin2)
    }
    assertThat(message).isEqualTo("Incorrect registry key override for key my.key: both plugins plugin1 and plugin2 claim to override it to different defaults.")

    assertThat(registry["my.key"]).isNotNull
    assertThat(registry["my.key"]!!.defaultValue).isEqualTo("1")
  }

  @Test
  fun `a key should be deregistered after the owner plugin is unloaded`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = "1"))
    }

    val nestedDisposable = Disposer.newDisposable()
    try {
      loadPlugins(nestedDisposable, plugin1)
      val key = getContributedKeyDescriptor("my.key")
      assertThat(key).isNotNull
      assertThat(key!!.pluginId).isNotNull()
      assertThat(key.pluginId).isEqualTo("plugin1")
    }
    finally {
      Disposer.dispose(nestedDisposable)
    }

    assertThat(getContributedKeyDescriptor("my.key")).isNull()
  }

  @Test
  fun `a key should not be deregistered after the owner plugin wasn't actually owning it`(): Unit = timeoutRunBlocking {
    val plugin1 = plugin("plugin1") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = "1"))
    }
    val plugin2 = plugin("plugin2") {
      dependsIntellijModulesLang()
      extensions(registryKey("my.key", defaultValue = "2", overrides = true))
    }

    loadPlugins(testDisposable, plugin1)

    val nestedDisposable = Disposer.newDisposable()
    try {
      val message = executeAndReturnPluginLoadingWarning {
        loadPlugins(nestedDisposable, plugin2)
      }
      assertThat(message).startsWith("A dynamically-loaded plugin plugin2 is forbidden to override the registry key my.key introduced by plugin1.")

      val key = getContributedKeyDescriptor("my.key")
      assertThat(key).isNotNull()
      assertThat(key!!.pluginId).isNotNull()
      assertThat(key.pluginId).isEqualTo("plugin1")
    }
    finally {
      Disposer.dispose(nestedDisposable)
    }

    val finalKey = getContributedKeyDescriptor("my.key")
    assertThat(finalKey).isNotNull()
    assertThat(finalKey!!.pluginId).isNotNull()
    assertThat(finalKey.pluginId).isEqualTo("plugin1")
  }

  /**
   * "Static" means a Registry loading as if the plugins were loaded during the startup, i.e., not dynamically.
   */
  private suspend fun emulateStaticRegistryLoad(vararg plugins: PluginSpec): Map<String, RegistryKeyDescriptor> {
    val point = (ApplicationManager.getApplication().extensionArea)
      .getExtensionPoint<RegistryKeyBean>("com.intellij.registryKey")
    val beans = mutableListOf<Pair<RegistryKeyBean, PluginDescriptor>>()
    point.addExtensionPointListener(object : ExtensionPointListener<RegistryKeyBean> {
      override fun extensionAdded(extension: RegistryKeyBean, pluginDescriptor: PluginDescriptor) {
        beans.add(extension to pluginDescriptor)
      }
    }, false, testDisposable)

    LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): MutableSet<Action> {
        if (category == RegistryKeyBean.KEY_CONFLICT_LOG_CATEGORY) return Action.NONE
        return super.processError(category, message, details, t)
      }
    }).use {
      loadPlugins(testDisposable, *plugins)
    }

    val registryMock = mutableMapOf<String, RegistryKeyDescriptor>()
    for ((bean, pd) in beans) {
      val keyDescriptor = RegistryKeyBean.createRegistryKeyDescriptor(bean, pd)
      RegistryKeyBean.putNewDescriptorConsideringOverrides(registryMock, keyDescriptor, isDynamic = false)
    }
    return registryMock
  }

  private suspend fun loadPlugins(disposable: Disposable, vararg plugins: PluginSpec) {
    for (plugin in plugins) {
      val pluginDisposable = withContext(Dispatchers.EDT) { loadPluginWithText(plugin, rootPath.resolve(Ksuid.generate())) }
      Disposer.register(disposable, pluginDisposable)
    }
  }
}

private fun registryKey(name: String, defaultValue: Any, overrides: Boolean = false) =
  """<registryKey key="$name" defaultValue="$defaultValue" ${if (overrides) "overrides=\"true\"" else ""} />"""

private fun getContributedKeyDescriptor(@Suppress("SameParameterValue") name: String): RegistryKeyDescriptor? {
  var descriptor: RegistryKeyDescriptor? = null
  Registry.mutateContributedKeys { keys ->
    descriptor = keys[name]
    keys
  }
  return descriptor
}

private suspend fun executeAndReturnPluginLoadingWarning(block: suspend () -> Unit): String {
  val error = AtomicReference<String?>(null)
  LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
    override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
      if (category == RegistryKeyBean.KEY_CONFLICT_LOG_CATEGORY) {
        assertThat(error.compareAndSet(null, message)).isTrue()
      }

      return super.processWarn(category, message, t)
    }
  }).use {
    block()
  }

  return error.get()!!
}