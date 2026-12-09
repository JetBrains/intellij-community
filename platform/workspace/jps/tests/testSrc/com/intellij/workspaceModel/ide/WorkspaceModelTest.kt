// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide


import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.use
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.rethrowLoggedErrorsIn
import com.intellij.testFramework.workspaceModel.updateProjectModel
import com.intellij.workspaceModel.ide.impl.WorkspaceModelImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail
import kotlin.test.assertContains
import kotlin.test.assertTrue

@TestApplication
class WorkspaceModelTest {
  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture

  @Test
  fun `do not fire rootsChanged if there were no changes`() {
    val disposable = Disposer.newDisposable()
    project.messageBus.connect(disposable).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        fail("rootsChanged must not be called if there are no changes")
      }
    })
    disposable.use {
      runWriteActionAndWait {
        WorkspaceModel.getInstance(project).updateProjectModel { }
      }
    }
  }

  @Test
  fun `async model update`() {
    // Run write action on root to prevent parallel tests to affect the workspace model
    runWriteActionAndWait {
      val model = WorkspaceModel.getInstance(project)
      val builderSnapshot = (model as WorkspaceModelInternal).getBuilderSnapshot()
      builderSnapshot.builder addEntity ModuleEntity("MyModule", emptyList(), object : EntitySource {})

      val replacement = builderSnapshot.getStorageReplacement()

      val updated = model.replaceWorkspaceModel("async model update", replacement)

      assertTrue(updated)

      val moduleEntity = WorkspaceModel.getInstance(project).currentSnapshot.entities(ModuleEntity::class.java).single()
      assertEquals("MyModule", moduleEntity.name)
    }
  }

  @Test
  fun `async model update with fail`() {
    val model = WorkspaceModel.getInstance(project)
    val builderSnapshot = (model as WorkspaceModelInternal).getBuilderSnapshot()
    builderSnapshot.builder addEntity ModuleEntity("MyModule", emptyList(), object : EntitySource {})

    val replacement = builderSnapshot.getStorageReplacement()

    runWriteActionAndWait {
      model.updateProjectModel {
        it addEntity ModuleEntity("AnotherModule", emptyList(), object : EntitySource {})
      }
    }

    val updated = runWriteActionAndWait {
      (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).replaceWorkspaceModel("async model update with fail", replacement)
    }

    assertFalse(updated)
  }

  @Test
  fun `exception at event handling not affect storage applying `() {
    val firstModuleName = "MyModule"
    val secondModuleName = "AnotherModule"


    project.messageBus.connect().subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
      override fun beforeChanged(event: VersionedStorageChange) {
        throw IllegalAccessError()
      }
    })

    val model = WorkspaceModel.getInstance(project) as WorkspaceModelImpl
    model.userWarningLoggingLevel = true

    runWriteActionAndWait {
      model.updateProjectModel {
        it addEntity ModuleEntity(firstModuleName, emptyList(), object : EntitySource {})
      }
    }

    runWriteActionAndWait {
      model.updateProjectModel {
        it addEntity ModuleEntity(secondModuleName, emptyList(), object : EntitySource {})
      }
    }

    val entities = model.currentSnapshot.entities(ModuleEntity::class.java).toList()
    assertEquals(2, entities.size)
    assertEquals(setOf(firstModuleName, secondModuleName), entities.map { it.name }.toSet())
  }

  @Test
  fun `recursive update`(): Unit = rethrowLoggedErrorsIn {
    val exception = assertThrows<Throwable> {
      invokeAndWaitIfNeeded {
        ApplicationManager.getApplication().runWriteAction {
          WorkspaceModel.getInstance(project).updateProjectModel {
            WorkspaceModel.getInstance(project).updateProjectModel {
              println("So much updates")
            }
          }
        }
      }
    }
    assertContains(exception.message!!, "Trying to update project model twice from the same version")
  }

  @Test
  fun `recursive update silent`(): Unit = rethrowLoggedErrorsIn {
    val exception = assertThrows<Throwable> {
      invokeAndWaitIfNeeded {
        (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModelSilent("Test") {
          (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModelSilent("Test") {
            println("So much updates")
          }
        }
      }
    }
    assertContains(exception.message!!, "Trying to update project model twice from the same version")
  }

  @Test
  fun `recursive update mixed 1`(): Unit = rethrowLoggedErrorsIn {
    val exception = assertThrows<Throwable> {
      invokeAndWaitIfNeeded {
        ApplicationManager.getApplication().runWriteAction {
          (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModelSilent("Test") {
            (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModel {
              println("So much updates")
            }
          }
        }
      }
    }
    assertContains(exception.message!!, "Trying to update project model twice from the same version")
  }

  @Test
  fun `recursive update mixed 2`(): Unit = rethrowLoggedErrorsIn {
    val exception = assertThrows<Throwable> {
      invokeAndWaitIfNeeded {
        runWriteAction {
          (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModel {
            (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModelSilent("Test") {
              println("So much updates")
            }
          }
        }
      }
    }
    assertContains(exception.message!!, "Trying to update project model twice from the same version")
  }

  @Test
  fun `recursive update mixed 3`() {
    runInEdt {
      runWriteAction {
        (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModel {
          // Update
        }
      }
      try {
        runWriteAction {
          (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModel {
            error("happens")
          }
        }
      }
      catch (e: Exception) {
        // nothing
      }
      runWriteAction {
        (WorkspaceModel.getInstance(project) as WorkspaceModelImpl).updateProjectModel {
          // Another update
        }
      }
    }
  }

}
