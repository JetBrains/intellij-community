// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.module

import com.intellij.ide.util.projectWizard.ModuleBuilder
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.module.impl.ModuleTypeManagerImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.systemIndependentPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.EmptyIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon

@TestApplication
class ModuleTypeRegistrationTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myProject get() = projectFixture.get()

  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun `test unregister module type and register again`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val moduleTypeManager = ModuleTypeManager.getInstance()
      val moduleManager = ModuleManager.getInstance(myProject)
      runWithRegisteredType {
        val moduleType = moduleTypeManager.findByID(MockModuleType.ID)
        assertInstanceOf(MockModuleType::class.java, moduleType)
        val module = runWriteAction {
          moduleManager.newModule(File(Files.createTempDirectory(tempDir, "").toFile(), "test.iml").systemIndependentPath, MockModuleType.ID)
        }
        assertSame(moduleType, ModuleType.get(module))
      }

      val unknownType = moduleTypeManager.findByID(MockModuleType.ID)
      assertInstanceOf(UnknownModuleType::class.java, unknownType)
      val module = moduleManager.findModuleByName("test")!!
      assertInstanceOf(UnknownModuleType::class.java, ModuleType.get(module))

      registerModuleType(testRootDisposable)
      val moduleType = moduleTypeManager.findByID(MockModuleType.ID)
      assertInstanceOf(MockModuleType::class.java, moduleType)
      assertSame(moduleType, ModuleType.get(module))
    }
  }

  private fun runWithRegisteredType(action: () -> Unit) {
    val moduleTypeDisposable = Disposer.newDisposable()
    registerModuleType(moduleTypeDisposable)
    try {
      action()
    }
    finally {
      Disposer.dispose(moduleTypeDisposable)
    }
  }

  private fun registerModuleType(disposable: Disposable) {
    val moduleTypeDisposable = Disposer.newDisposable()
    Disposer.register(disposable, Disposable {
      runWriteActionAndWait {
        Disposer.dispose(moduleTypeDisposable)
      }
    })
    val extension = ModuleTypeEP()
    extension.setPluginDescriptor(DefaultPluginDescriptor("test"))
    extension.id = MockModuleType.ID
    extension.implementationClass = MockModuleType::class.qualifiedName
    ModuleTypeManagerImpl.EP_NAME.point.registerExtension(extension, moduleTypeDisposable)
  }
}

private class MockModuleType : ModuleType<ModuleBuilder>("mock") {
  companion object {
    const val ID = "mock"
  }

  override fun createModuleBuilder(): ModuleBuilder {
    throw UnsupportedOperationException()
  }

  override fun getName(): String = "Mock"

  override fun getDescription(): String = ""

  override fun getNodeIcon(isOpened: Boolean): Icon = EmptyIcon.ICON_16
}
