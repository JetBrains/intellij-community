// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots

import com.intellij.ide.plugins.PluginManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.roots.impl.LegacyModuleExtensionRegistry
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class ModuleExtensionRegistrationTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myModule by projectFixture.moduleFixture()

  @Test
  fun `test unregister module extension`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      runWithRegisteredExtension {
        assertNotNull(ModuleRootManager.getInstance(myModule).getModuleExtension(MockModuleExtension::class.java))
      }

      assertNull(ModuleRootManager.getInstance(myModule).getModuleExtension(MockModuleExtension::class.java))
    }
  }

  private fun runWithRegisteredExtension(action: () -> Unit) {
    val moduleExtensionDisposable = Disposer.newDisposable()
    registerModuleExtension(moduleExtensionDisposable)
    try {
      action()
    }
    finally {
      Disposer.dispose(moduleExtensionDisposable)
    }
  }

  private fun registerModuleExtension(disposable: Disposable) {
    val moduleTypeDisposable = Disposer.newDisposable()
    Disposer.register(disposable, Disposable {
      runWriteAction {
        Disposer.dispose(moduleTypeDisposable)
      }
    })
    val pluginDescriptor = PluginManager.getPluginByClass(javaClass) ?: PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!
    service<LegacyModuleExtensionRegistry>().registerModuleExtension(MockModuleExtension::class.java, pluginDescriptor, moduleTypeDisposable)
  }
}

private class MockModuleExtension : ModuleExtension() {
  override fun getModifiableModel(writable: Boolean): ModuleExtension {
    return MockModuleExtension()
  }

  override fun commit() {
  }

  override fun isChanged(): Boolean {
    return false
  }
}