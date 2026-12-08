// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.ModuleListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.modifyModules
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.roots.ModuleRootManagerEx
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.project.stateStore
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.util.Function
import com.intellij.util.containers.forEachGuaranteed
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.properties.Delegates

internal val Module.storage: FileBasedStorage
  get() = (stateStore.storageManager as StateStorageManagerImpl).getCachedFileStorages(listOf(StoragePathMacros.MODULE_FILE)).first()

@TestApplication
class ChangeModuleStorePathTest {
  companion object {
    private val projectFixture = iprProjectFixture()
  }

  private val project get() = projectFixture.get()

  var module: Module by Delegates.notNull()
  var dependentModule: Module by Delegates.notNull()

  // we test fireModuleRenamedByVfsEvent
  private val oldModuleNames = mutableListOf<String>()

  private val tempDirFixture = vfsDeletedTempPathFixture()
  private val tempDir get() = tempDirFixture.get()

  @BeforeEach
  fun setUp() {
    project.stateStore.isOptimiseTestLoadSpeed = false
    runBlocking {
      val moduleFileParent = Files.createDirectories(tempDir.resolve("dir"))
      module = project.createModule(moduleFileParent.resolve("m.iml"))
      dependentModule = project.createModule(moduleFileParent.resolve("dependent-module.iml"))
      ModuleRootModificationUtil.addDependency(dependentModule, module)
    }

    project.messageBus.connect(module).subscribe(ModuleListener.TOPIC, object : ModuleListener {
      override fun modulesRenamed(project: Project, modules: List<Module>, @Suppress("UsagesOfObsoleteApi") oldNameProvider: Function<in Module, String>) {
        assertThat(modules).containsOnly(module)
        oldModuleNames.add(oldNameProvider.`fun`(module))
      }
    })
  }

  @AfterEach
  fun tearDown() {
    val moduleManager = ModuleManager.getInstance(project)
    ApplicationManager.getApplication().invokeAndWait {
      moduleManager.modules.forEachGuaranteed {
        if (!it.isDisposed) {
          moduleManager.disposeModule(it)
        }
      }
    }
    // should be invoked after project tearDown
    service<StorageVirtualFileTracker>().remove {
      if (it.storageManager.componentManager === module) {
        throw AssertionError("Storage manager is not disposed, module $module, storage $it")
      }
      false
    }
    project.stateStore.isOptimiseTestLoadSpeed = true
  }

  // project structure
  @Test
  fun `rename module using model`() = runBlocking<Unit> {
    saveProjectState()

    val storage = module.storage
    val oldFile = storage.file
    assertThat(oldFile).isRegularFile

    val oldName = module.name
    val newName = "foo"

    edtWriteAction {
      project.modifyModules { renameModule(module, newName) }
    }
    assertModuleFileRenamed(newName, oldFile)
    assertThat(oldModuleNames).containsOnly(oldName)
  }

  // project view
  @Test
  fun `rename module using rename virtual file`(): Unit = runBlocking {
    testRenameModule()
  }

  private suspend fun testRenameModule() {
    saveProjectState()
    val storage = module.storage
    val oldFile = storage.file
    assertThat(oldFile).isRegularFile

    val oldName = module.name
    val newName = "foo.dot"
    edtWriteAction {
      VirtualFileManager.getInstance().refreshAndFindFileByNioPath(oldFile)!!.rename(null, "${newName}${ModuleFileType.DOT_DEFAULT_EXTENSION}")
    }
    assertModuleFileRenamed(newName, oldFile)
    assertThat(oldModuleNames).containsOnly(oldName)
  }

  // we cannot test external rename yet, because it is not supported - ModuleImpl doesn't support deleting and create events
  // (in case of external change we don't get move event, but get "delete old" and "create new")
  private suspend fun assertModuleFileRenamed(newName: String, oldFile: Path) {
    val newFile = module.storage.file
    assertThat(newFile).isRegularFile.hasFileName("${newName}${ModuleFileType.DOT_DEFAULT_EXTENSION}")
    assertThat(oldFile).doesNotExist().isNotEqualTo(newFile)

    // ensure that macro value is updated
    assertThat(module.stateStore.storageManager.expandMacro(StoragePathMacros.MODULE_FILE)).isEqualTo(newFile)
    assertThat(module.moduleNioFile).isEqualTo(newFile)

    saveProjectState()
    assertThat(dependentModule.storage.file.readText()).contains("""<orderEntry type="module" module-name="${newName}" />""")
    val stateStore = project.stateStore
    assertThat(stateStore.projectFilePath.readText())
      .contains("""<module fileurl="file://${'$'}PROJECT_DIR${'$'}/${stateStore.projectBasePath.relativize(newFile).invariantSeparatorsPathString}"""")
  }

  @Test
  fun `rename module parent virtual dir`(): Unit = testChangeModuleParentVirtualDir { parentVirtualDir -> 
    parentVirtualDir.rename(null, "module2") 
  }

  @Test
  fun `move module parent virtual dir`(): Unit = testChangeModuleParentVirtualDir { parentVirtualDir ->
    val newParent = tempDir.newVirtualDirectory("newParent")
    parentVirtualDir.move(null, newParent)
  }

  private fun testChangeModuleParentVirtualDir(updateDirectoryAction: (VirtualFile) -> Unit) {
    runBlocking {
      saveProjectState()
      val storage = module.storage
      val oldFile = storage.file
      val parentVirtualDir = storage.getVirtualFile()!!.parent
      edtWriteAction {
        updateDirectoryAction(parentVirtualDir)
      }

      val newFile = parentVirtualDir.toNioPath().resolve("${module.name}${ModuleFileType.DOT_DEFAULT_EXTENSION}")
      assertThat(newFile).isRegularFile
      assertModuleFileRenamed(module.name, oldFile)
      assertThat(oldModuleNames).isEmpty()

      testRenameModule()
    }
  }

  @Test
  fun `move iml file`(): Unit = runBlocking {
    saveProjectState()
    val imlFile = module.storage.getVirtualFile()!!
    val oldFile = imlFile.toNioPath()
    val moduleName = module.name
    edtWriteAction {
      imlFile.move(null, tempDir.newVirtualDirectory("newParent"))
    }
    val newFile = imlFile.toNioPath()
    assertThat(newFile.isRegularFile())
    assertModuleFileRenamed(moduleName, oldFile)
    assertThat(oldModuleNames).isEmpty()
  }

  @Test
  fun `rename module source root`() = runBlocking<Unit> {
    saveProjectState()
    val storage = module.storage
    val parentVirtualDir = storage.getVirtualFile()!!.parent
    val src = VfsTestUtil.createDir(parentVirtualDir, "foo")
    edtWriteAction {
      PsiTestUtil.addSourceContentToRoots(module, src, false)
    }

    saveProjectState()

    val rootManager = module.rootManager as ModuleRootManagerEx
    val stateModificationCount = rootManager.modificationCountForTests

    edtWriteAction {
      src.rename(null, "bar.dot")
    }

    assertThat(stateModificationCount).isLessThan(rootManager.modificationCountForTests)
  }

  private suspend fun saveProjectState() {
    project.stateStore.save()
  }
}
