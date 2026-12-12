// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.project.manage

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.pathInProjectFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_MODULE_ENTITY_TYPE_ID_NAME
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.BDDAssertions.then
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.io.path.Path

@TestApplication
class SourceFolderManagerTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val moduleFixture = projectFixture.moduleFixture(projectFixture.pathInProjectFixture(Path("module.iml")))
  private val tempDirFixture = tempPathFixture()

  private val project: Project get() = projectFixture.get()
  private val module: Module get() = moduleFixture.get()

  @Test
  fun `test source folder is added to content root when created`(): Unit = timeoutRunBlocking {
    val rootManager = ModuleRootManager.getInstance(module)
    val modifiableModel = rootManager.modifiableModel
    modifiableModel.addContentEntry(createVirtualDir("dir"))
    runWriteActionAndWait {
      modifiableModel.commit()
    }

    val manager = SourceFolderManager.getInstance(project) as SourceFolderManagerImpl

    val folderUrl = ModuleRootManager.getInstance(module).contentRootUrls[0] + "/newFolder"
    val folderFile = File(VfsUtilCore.urlToPath(folderUrl))

    manager.addSourceFolder(module, folderUrl, JavaSourceRootType.SOURCE)

    val file = File(folderFile, "file.txt")
    FileUtil.writeToFile(file, "SomeContent")

    withContext(Dispatchers.EDT) {
      StandardFileSystems.local().refreshAndFindFileByPath(file.absolutePath)
      manager.consumeBulkOperationsState { PlatformTestUtil.waitForFuture(it, 1000)}
    }
    then(rootManager.contentEntries[0].sourceFolders)
      .hasSize(1)
      .extracting("url")
      .containsExactly(folderUrl)
  }

  @Test
  fun `test new content root is created if source folder does not belong to existing one`(): Unit = timeoutRunBlocking {
    val rootManager = ModuleRootManager.getInstance(module)
    val dir = createVirtualDir("contentEntry").toNioPath().toFile()
    createModuleWithContentRoot(dir)

    val manager:SourceFolderManagerImpl = SourceFolderManager.getInstance(project) as SourceFolderManagerImpl
    val folderFile = File(dir, "newFolder")
    val folderUrl = VfsUtilCore.pathToUrl(folderFile.absolutePath)

    manager.addSourceFolder(module, folderUrl, JavaSourceRootType.SOURCE)

    val file = File(folderFile, "file.txt")
    FileUtil.writeToFile(file, "SomeContent")

    withContext(Dispatchers.EDT) {
      StandardFileSystems.local().refreshAndFindFileByPath(file.absolutePath)
      manager.consumeBulkOperationsState { PlatformTestUtil.waitForFuture(it, 1000)}
    }

    then(rootManager
           .contentEntries
           .flatMap { it.sourceFolders.asList() }
           .map { it.url })
      .containsExactly(folderUrl)
  }

  @Test
  fun `test update source folders execute within single storage diff`(): Unit = timeoutRunBlocking {
    val manager = SourceFolderManager.getInstance(project) as SourceFolderManagerImpl
    val firstModuleFolder = Files.createTempDirectory(tempDirFixture.get(), "foo").toFile()
    val firstModule = createModuleWithContentRoot(firstModuleFolder, "foo")
    val secondModuleFolder = Files.createTempDirectory(tempDirFixture.get(), "bar").toFile()
    val secondModule = createModuleWithContentRoot(secondModuleFolder, "bar")

    for (moduleFolder in listOf(firstModuleFolder, secondModuleFolder)) {
      VirtualFileManager.getInstance().refreshAndFindFileByNioPath(moduleFolder.toPath())!!.children
    }

    val firstFolderFile = File(firstModuleFolder, "newFolder")
    FileUtil.createDirectory(firstFolderFile)
    val secondFolderFile = File(secondModuleFolder, "newFolder")
    FileUtil.createDirectory(secondFolderFile)

    var notificationsCount = 0
    var version = 0L
    withContext(Dispatchers.EDT) {
      manager.addSourceFolder(firstModule, VfsUtilCore.pathToUrl(firstFolderFile.absolutePath), JavaSourceRootType.SOURCE)
      manager.addSourceFolder(secondModule, VfsUtilCore.pathToUrl(secondFolderFile.absolutePath), JavaSourceRootType.SOURCE)

      version = (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage.version
      project.messageBus.connect().subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
        override fun changed(event: VersionedStorageChange) {
          notificationsCount++
        }
      })
      StandardFileSystems.local().refresh(false)
      manager.consumeBulkOperationsState { PlatformTestUtil.waitForFuture(it, 1000)}
    }
    then(notificationsCount).isEqualTo(1)
    then((WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage.version)
      .describedAs("Check that storage version increased by 1")
      .isEqualTo(version + 1)
  }

  private suspend fun createVirtualDir(name: String): VirtualFile {
    val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get())!!
    return edtWriteAction { root.createChildDirectory(SourceFolderManagerTest::class.java, name) }
  }

  private fun createModuleWithContentRoot(dir: File, moduleName: String = "topModule"): Module {
    val moduleManager = ModuleManager.getInstance(project)
    val modifiableModel = moduleManager.getModifiableModel()
    val newModule: Module =
      try {
        modifiableModel.newModule(dir.toPath().resolve(moduleName).toAbsolutePath(), JAVA_MODULE_ENTITY_TYPE_ID_NAME)
      }
      finally {
        runWriteActionAndWait {
          modifiableModel.commit()
        }
      }

    val modifiableRootModel = ModuleRootManager.getInstance(newModule).modifiableModel
    try {
      modifiableRootModel.addContentEntry(VfsUtilCore.pathToUrl(dir.absolutePath))
    } finally {
      runWriteActionAndWait {
        modifiableRootModel.commit()
      }
    }

    return newModule
  }
}