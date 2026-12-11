package com.intellij.configurationScript

import com.intellij.configurationScript.providers.MyProjectStore
import com.intellij.configurationScript.providers.ReadOnlyStorage
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.loadPluginWithText
import com.intellij.platform.testFramework.plugins.dependsIntellijModulesLang
import com.intellij.platform.testFramework.plugins.extensions
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInLoadComponentStateMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@TestApplication
class ConfigurationScriptStoreUnloadTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @Test
  fun unloadedComponentLeavesNoStorageInManager(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    assertThat(project.stateStore).isInstanceOf(MyProjectStore::class.java)

    val pluginSpec = plugin {
      dependsIntellijModulesLang()
      extensions("""<projectService serviceImplementation="${UnloadedSettingsService::class.java.name}" configurationSchemaKey="unloadTest"/>""")
    }
    val pluginDisposable = withContext(Dispatchers.EDT) {
      loadPluginWithText(pluginSpec, FileUtil.createTempDirectory("plugins", null, true).toPath())
    }
    try {
      project.runInLoadComponentStateMode { project.service<UnloadedSettingsService>() }
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(pluginDisposable)
      }
    }

    LeakHunter.checkLeak(ConfigurationFileManager.getInstance(project), ReadOnlyStorage::class.java) {
      it.componentClass == UnloadedSettingsService::class.java
    }
  }
}

class UnloadedSettingsState : BaseState() {
  @Suppress("unused")
  var value by string()
}

class UnloadedSettingsService : SimplePersistentStateComponent<UnloadedSettingsState>(UnloadedSettingsState())
