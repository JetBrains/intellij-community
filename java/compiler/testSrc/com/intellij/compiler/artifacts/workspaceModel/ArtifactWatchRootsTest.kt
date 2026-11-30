// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.workspaceModel

import com.intellij.compiler.artifacts.artifactsTestFixture
import com.intellij.java.workspace.entities.ArtifactEntity
import com.intellij.java.workspace.entities.ArtifactRootElementEntity
import com.intellij.java.workspace.entities.FileCopyPackagingElementEntity
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.packaging.impl.artifacts.PlainArtifactType
import com.intellij.packaging.impl.elements.FileCopyPackagingElement
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.workspaceModel.updateProjectModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

@TestApplication
class ArtifactWatchRootsTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val artifacts by artifactsTestFixture(projectFixture)
  private val tempDir by tempPathFixture()
  private val project get() = artifacts.project

  @Test
  fun `test watch roots rename artifact content via workspace model`() {
    val testRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(Files.createDirectories(tempDir))!!
    val outputDir = Files.createDirectories(tempDir.resolve("output")).toFile()
    val file = runWriteActionAndWait {
      testRoot.createChildDirectory(Any(), "source").createChildData(Any(), "JustAFile")
    }

    val workspaceModel = WorkspaceModel.getInstance(project)
    val virtualFileUrlManager = workspaceModel.getVirtualFileUrlManager()
    val outputVirtualUrl = virtualFileUrlManager.storeAndGet(VfsUtilCore.pathToUrl(outputDir.path))
    val fileVirtualUrl = virtualFileUrlManager.storeAndGet(VfsUtilCore.pathToUrl(file.path))
    runWriteActionAndWait {
      workspaceModel.updateProjectModel {
        it addEntity ArtifactEntity("MyArtifact", PlainArtifactType.ID, false, MySource) {
          outputUrl = outputVirtualUrl
          this.rootElement = ArtifactRootElementEntity(MySource) {
            children = listOf(FileCopyPackagingElementEntity(fileVirtualUrl, MySource))
          }
        }
      }
    }
    runWriteActionAndWait {
      testRoot.refresh(false, true)
      file.rename(this, "AnotherName")
    }

    val artifactEntity = workspaceModel.currentSnapshot.entities(ArtifactEntity::class.java).single()
    val copyElement = artifactEntity.rootElement!!.children.single() as FileCopyPackagingElementEntity
    assertEquals("AnotherName", copyElement.filePath.fileName)
  }

  @Test
  fun `test watch roots rename artifact content via bridge`() {
    val testRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(Files.createDirectories(tempDir))!!
    val file = runWriteActionAndWait {
      testRoot.createChildDirectory(Any(), "source").createChildData(Any(), "JustAFile")
    }

    runWriteActionAndWait {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val artifact = modifiableModel.addArtifact("MyArtifact", PlainArtifactType.getInstance())
      val modifiableArtifact = modifiableModel.getOrCreateModifiableArtifact(artifact)
      modifiableArtifact.rootElement.addFirstChild(FileCopyPackagingElement(file.path))
      modifiableModel.commit()
    }
    runWriteActionAndWait {
      testRoot.refresh(false, true)
      file.rename(this, "AnotherName")
    }

    val resultingFilePath = runReadActionBlocking {
      (ArtifactManager.getInstance(project).artifacts[0].rootElement.children.single() as FileCopyPackagingElement).filePath
    }
    assertTrue(resultingFilePath.endsWith("AnotherName"))
  }

  object MySource : EntitySource
}
