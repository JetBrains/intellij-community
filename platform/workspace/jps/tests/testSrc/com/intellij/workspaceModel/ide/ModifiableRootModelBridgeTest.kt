// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.impl.RootConfigurationAccessor
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.toBuilder
import com.intellij.project.stateStore
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.workspaceModel.ide.impl.WorkspaceModelImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.ModuleManagerBridgeImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.roots.ModuleRootComponentBridge
import com.intellij.workspaceModel.ide.legacyBridge.ModifiableRootModelBridge
import com.intellij.workspaceModel.ide.legacyBridge.ModuleBridge
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.nio.file.Path
import kotlin.concurrent.thread

@TestApplication
class ModifiableRootModelBridgeTest {
  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture
  private val projectRootDir: Path
    get() = project.stateStore.projectBasePath

  @Test
  fun `removing module with modifiable model`() {
    runWriteActionAndWait {
      val module = project.createModule()
      val moduleRootManager = ModuleRootManager.getInstance(module) as ModuleRootComponentBridge

      val diff = WorkspaceModel.getInstance(project).currentSnapshot.toBuilder()

      val modifiableModel = moduleRootManager.getModifiableModel(diff,
                                                                 RootConfigurationAccessor.DEFAULT_INSTANCE) as ModifiableRootModelBridge

      (ModuleManager.getInstance(project) as ModuleManagerBridgeImpl).getModifiableModel(diff).disposeModule(module)

      modifiableModel.prepareForCommit()
      modifiableModel.postCommit()
    }
  }

  @Test
  fun `getting module root model from modifiable module`() {
    runWriteActionAndWait {
      val moduleModifiableModel = ModuleManager.getInstance(project).getModifiableModel()
      val newModule = moduleModifiableModel.newModule(projectRootDir.resolve("myModule/myModule.iml"),
                                                      EmptyModuleType.EMPTY_MODULE) as ModuleBridge


      val moduleRootManager = ModuleRootManager.getInstance(newModule) as ModuleRootComponentBridge

      // Assert no exceptions
      val model = moduleRootManager.getModifiableModel(newModule.diff!! as MutableEntityStorage,
                                                       RootConfigurationAccessor.DEFAULT_INSTANCE)
      model.dispose()
      moduleModifiableModel.dispose()
    }
  }

  @Test
  fun `get modifiable models of renamed module`() {
    runWriteActionAndWait {
      val moduleModifiableModel = ModuleManager.getInstance(project).getModifiableModel()
      val newModule = moduleModifiableModel.newModule(projectRootDir.resolve("myModule/myModule.iml"),
                                                      EmptyModuleType.EMPTY_MODULE) as ModuleBridge
      moduleModifiableModel.commit()

      val builder = WorkspaceModel.getInstance(project).currentSnapshot.toBuilder()

      val anotherModifiableModel = (ModuleManager.getInstance(project) as ModuleManagerBridgeImpl).getModifiableModel(builder)
      anotherModifiableModel.renameModule(newModule, "newName")

      val moduleRootManager = ModuleRootManager.getInstance(newModule) as ModuleRootComponentBridge

      // Assert no exceptions
      val model = moduleRootManager.getModifiableModel(builder, RootConfigurationAccessor.DEFAULT_INSTANCE)
      anotherModifiableModel.dispose()
    }
  }

  /**
   * Test structure: 3 threads:
   * - Silent update in the loop without write action
   * - 2 threads try to get exception
   */
  @Test
  fun `get extensions of the model that is modified`() {
    val module = runWriteActionAndWait {
      val moduleModifiableModel = ModuleManager.getInstance(project).getModifiableModel()
      val newModule = moduleModifiableModel.newModule(projectRootDir.resolve("myModule/myModule.iml"),
                                                      EmptyModuleType.EMPTY_MODULE) as ModuleBridge
      moduleModifiableModel.commit()
      newModule
    }

    var exception: Throwable? = null
    val job = thread(name = "Background silent updater") {
      repeat(100_000) {
        (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModelSilent("Test") {
          // No actual update, just run the update function
        }

        val ex = runCatching {
          val moduleRootManager = ModuleRootManager.getInstance(module) as ModuleRootComponentBridge
          moduleRootManager.getModuleExtension(Any::class.java)
        }
        if (ex.isFailure) exception = ex.exceptionOrNull()
      }
    }
    val ex = runCatching {
      repeat(100_000) {
        val moduleRootManager = ModuleRootManager.getInstance(module) as ModuleRootComponentBridge
        moduleRootManager.getModuleExtension(Any::class.java)
      }
    }
    job.join()
    if (exception != null) fail(exception)
    if (ex.isFailure) fail(ex.exceptionOrNull())
  }
}
