// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.JpsFileEntitySource
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.serialization.impl.toConfigLocation
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.project.stateStore
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class ReplaceBySourceTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()
  private val projectRootDir: Path
    get() = project.stateStore.projectBasePath

  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun setUp() {
    virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
  }

  @Test
  fun checkOrderAtReplaceBySourceNotDependsOnExecutionCount() {
    val expectedResult = mutableListOf<String>()
    for (i in 1..100) {
      val builder = createBuilder()
      val storage = MutableEntityStorage.create()
      storage.replaceBySource({ entitySource -> entitySource is JpsFileEntitySource }, builder)
      val contentRootEntity = storage.entities(ContentRootEntity::class.java).first()
      if (i == 1) {
        contentRootEntity.sourceRoots.forEach { expectedResult.add(it.url.toString()) }
      }
      else {
        assertArrayEquals(expectedResult.toTypedArray(),
                                 contentRootEntity.sourceRoots.map { it.url.toString() }.toList().toTypedArray())
      }
    }
  }

  private fun createBuilder(): MutableEntityStorage {
    val fileUrl = "/user/opt/app/a.txt"
    val fileUrl2 = "/user/opt/app/b.txt"
    val fileUrl3 = "/user/opt/app/c.txt"
    val fileUrl4 = "/user/opt/app/d.txt"
    val fileUrl5 = "/user/opt/app/e.txt"

    val builder = MutableEntityStorage.create()
    val baseDir = projectRootDir.resolve("test")
    val iprFile = baseDir.resolve("testProject.ipr")
    val configLocation = toConfigLocation(iprFile, virtualFileManager)
    val source = JpsProjectFileEntitySource.FileInDirectory(configLocation.baseDirectoryUrl, configLocation)


    builder addEntity ModuleEntity("name", emptyList(), source) {
      this.contentRoots = listOf(
        ContentRootEntity(virtualFileManager.storeAndGet(fileUrl), emptyList(), source) {
          this.sourceRoots = listOf(
            SourceRootEntity(virtualFileManager.storeAndGet(fileUrl2), DEFAULT_SOURCE_ROOT_TYPE_ID, source),
            SourceRootEntity(virtualFileManager.storeAndGet(fileUrl3), DEFAULT_SOURCE_ROOT_TYPE_ID, source),
            SourceRootEntity(virtualFileManager.storeAndGet(fileUrl4), DEFAULT_SOURCE_ROOT_TYPE_ID, source),
            SourceRootEntity(virtualFileManager.storeAndGet(fileUrl5), DEFAULT_SOURCE_ROOT_TYPE_ID, source),
          )
        }
      )
    }
    return builder
  }
}