// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.java.workspace.entities.JavaSourceRootPropertiesEntity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.ModuleListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.modules
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.TestCustomRootModelSerializerExtension
import com.intellij.openapi.roots.TestCustomSourceRootProperties
import com.intellij.openapi.roots.TestCustomSourceRootType
import com.intellij.openapi.roots.impl.OrderEntryUtil
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsEntitySourceFactory
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.CustomSourceRootPropertiesEntity
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.entities.SourceRootTypeId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.jps.serialization.impl.toConfigLocation
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.platform.workspace.storage.toBuilder
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.project.stateStore
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.removeModule
import com.intellij.testFramework.renameModule
import com.intellij.testFramework.workspaceModel.updateProjectModel
import com.intellij.util.io.write
import com.intellij.util.ui.UIUtil
import com.intellij.workspaceModel.ide.impl.WorkspaceModelInitialTestContent
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.ModuleManagerBridgeImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.WEB_MODULE_ENTITY_TYPE_ID
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.findModule
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.findModuleEntity
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.roots.ModuleRootComponentBridge
import com.intellij.workspaceModel.ide.legacyBridge.LegacyBridgeJpsEntitySourceFactory
import com.intellij.workspaceModel.ide.legacyBridge.ModuleBridge
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntityIfNotDisposed
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_MODULE_ENTITY_TYPE_ID_NAME
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.java.JavaSourceRootProperties
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.jps.model.java.LanguageLevel
import org.jetbrains.jps.model.module.UnknownSourceRootType
import org.jetbrains.jps.model.module.UnknownSourceRootTypeProperties
import org.jetbrains.jps.model.serialization.JDomSerializationUtil
import org.jetbrains.jps.model.serialization.library.JpsLibraryTableSerializer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.random.Random
import com.intellij.openapi.components.impl.stores.stateStore as moduleStateStore

@TestApplication
class ModuleBridgesTest {
  @TestDisposable
  lateinit var testDisposable: Disposable

  private val projectFixture = projectFixture(vfsDeletedTempPathFixture(), openAfterCreation = true)
  private val project by projectFixture
  private val projectRootDir: Path
    get() = project.stateStore.projectBasePath

  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun prepareProject() {
    virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
  }

  @Test
  fun `test that module continues to receive updates after being created in modifiable model`() {
    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)

      val module = project.createModule() as ModuleBridge

      assertTrue(moduleManager.modules.contains(module))
      assertSame((WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage, module.entityStorage)

      val contentRootUrl = projectRootDir.resolve("contentRoot").createDirectories().toVirtualFileUrl(virtualFileManager)

      WorkspaceModel.getInstance(project).updateProjectModel {
        val moduleEntity = module.findModuleEntity(it)!!
        it.modifyModuleEntity(moduleEntity) {
          this.contentRoots += ContentRootEntity(contentRootUrl, emptyList<@NlsSafe String>(), moduleEntity.entitySource)
        }
      }

      assertArrayEquals(
        ModuleRootManager.getInstance(module).contentRootUrls,
        arrayOf(contentRootUrl.url)
      )

      moduleManager.getModifiableModel().let {
        it.disposeModule(module)
        it.commit()
      }
    }
  }

  @Test
  fun testModuleChangesSourceAndName(): Unit = timeoutRunBlocking {
    val customEntitySource = object : EntitySource {}

    val newModuleName = "xxx_renamed"
    val moduleManager = ModuleManager.getInstance(project)

    val module = edtWriteAction { moduleManager.newModule(Files.createTempDirectory(projectRootDir, "dir"), "PYTHON_MODULE") }
    try {
      project.workspaceModel.update("...") { storage ->
        val moduleEntity = module.findModuleEntity(storage)!!
        storage.modifyModuleEntity(moduleEntity) {
          name = newModuleName
          entitySource = customEntitySource
        }

      }
      Assertions.assertThat(project.modules.map { it.name }).containsExactly(newModuleName)
    }
    finally {
      edtWriteAction {
        moduleManager.disposeModule(module)
      }
    }
  }

  @Test
  fun `test commit module root model in uncommitted module`() =
    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)

      val modulesModifiableModel = moduleManager.getModifiableModel()
      try {
        val m = project.createModule("xxx", modulesModifiableModel)
        val rootModel = m.rootManager.modifiableModel

        val temp = Files.createTempDirectory(projectRootDir, "dir")
        rootModel.addContentEntry(temp.toVirtualFileUrl(virtualFileManager).url)
        rootModel.commit()

        assertArrayEquals(arrayOf(temp.toVirtualFileUrl(virtualFileManager).url), m.rootManager.contentRootUrls)
      }
      finally {
        modulesModifiableModel.dispose()
      }
    }

  @Test
  fun `test rename module from model`() {
    val oldModuleName = "oldName"
    val newModuleName = "newName"
    val moduleManager = ModuleManager.getInstance(project)

    val modulesXmlFile = File(project.basePath, ".idea/modules.xml")
    val oldNameFile = File(project.basePath, "$oldModuleName.iml")
    val newNameFile = File(project.basePath, "$newModuleName.iml")

    runBlocking {
      val module = withContext(Dispatchers.EDT) {
        runWriteAction {
          val model = moduleManager.getModifiableModel()
          val module = model.newModule(oldNameFile.path, EmptyModuleType.EMPTY_MODULE)
          model.commit()
          module
        }
      }

      project.stateStore.save()
      project.stateStore.save()

      assertTrue(oldNameFile.exists())
      assertTrue(modulesXmlFile.readText().contains(oldNameFile.name))
      assertEquals(oldModuleName, module.name)


      withContext(Dispatchers.EDT) {
        ApplicationManager.getApplication().runWriteAction {
          val model = moduleManager.getModifiableModel()
          assertSame(module, model.findModuleByName(oldModuleName))
          assertNull(model.getModuleToBeRenamed(oldModuleName))

          model.renameModule(module, newModuleName)

          assertSame(module, model.findModuleByName(oldModuleName))
          assertSame(module, model.getModuleToBeRenamed(newModuleName))
          assertSame(newModuleName, model.getNewName(module))

          model.commit()
        }
      }

      assertNull(moduleManager.findModuleByName(oldModuleName))
      assertSame(module, moduleManager.findModuleByName(newModuleName))
      assertEquals(newModuleName, module.name)

      val moduleFilePath = module.moduleFile?.toVirtualFileUrl(virtualFileManager)?.presentableUrl
      assertNotNull(moduleFilePath)
      assertEquals(newNameFile, File(moduleFilePath!!))
      assertTrue(module.getModuleNioFile().toString().endsWith(newNameFile.name))

      project.stateStore.save()

      assertFalse(modulesXmlFile.readText().contains(oldNameFile.name))
      assertFalse(oldNameFile.exists())

      assertTrue(modulesXmlFile.readText().contains(newNameFile.name))
      assertTrue(newNameFile.exists())
    }
  }

  @Test
  fun `test rename module and all dependencies in other modules`() = runBlocking {
    val checkModuleDependency = { moduleName: String, dependencyModuleName: String ->
      assertNotNull(WorkspaceModel.getInstance(project).currentSnapshot.entities(ModuleEntity::class.java)
                      .first { it.symbolicId.name == moduleName }.dependencies
                      .find { it is ModuleDependency && it.module.name == dependencyModuleName })
    }

    val antModuleName = "ant"
    val mavenModuleName = "maven"
    val gradleModuleName = "gradle"
    val moduleManager = ModuleManager.getInstance(project)

    val modulesFile = File(project.basePath, ".idea/modules.xml")
    val antModuleFile = File(project.basePath, "$antModuleName.iml")
    val mavenModuleFile = File(project.basePath, "$mavenModuleName.iml")
    val gradleModuleFile = File(project.basePath, "$gradleModuleName.iml")

    val (antModule, mavenModule) = withContext(Dispatchers.EDT) {
      runWriteAction {
        val model = moduleManager.getModifiableModel()
        val antModule = model.newModule(antModuleFile.path, EmptyModuleType.EMPTY_MODULE)
        val mavenModule = model.newModule(mavenModuleFile.path, EmptyModuleType.EMPTY_MODULE)
        model.commit()
        Pair(antModule, mavenModule)
      }
    }
    ModuleRootModificationUtil.addDependency(mavenModule, antModule)
    checkModuleDependency(mavenModuleName, antModuleName)

    project.stateStore.save()
    var fileText = modulesFile.readText()
    assertEquals(2, listOf(antModuleName, mavenModuleName).filter { fileText.contains(it) }.size)

    assertTrue(antModuleFile.exists())
    assertTrue(mavenModuleFile.exists())
    assertTrue(mavenModuleFile.readText().contains(antModuleName))

    project.renameModule(antModule, gradleModuleName)
    checkModuleDependency(mavenModuleName, gradleModuleName)

    project.stateStore.save()
    fileText = modulesFile.readText()
    assertEquals(2, listOf(mavenModuleName, gradleModuleName).filter { fileText.contains(it) }.size)

    assertFalse(antModuleFile.exists())
    assertTrue(gradleModuleFile.exists())
    assertTrue(mavenModuleFile.exists())
    fileText = mavenModuleFile.readText()
    assertFalse(fileText.contains(antModuleName))
    assertFalse(fileText.contains(antModuleName))
  }

  @Test
  fun `test remove and add module with the same name`() =
    WriteCommandAction.runWriteCommandAction(project) {
      startLog()
      val moduleManager = ModuleManager.getInstance(project)
      for (module in moduleManager.modules) {
        moduleManager.disposeModule(module)
      }

      val moduleDirUrl = virtualFileManager.storeAndGet(VfsUtilCore.pathToUrl(project.basePath!!))
      val projectModel = WorkspaceModel.getInstance(project)

      projectModel.updateProjectModel {
        it addEntity ModuleEntity("name", emptyList(),
                                  JpsProjectFileEntitySource.FileInDirectory(moduleDirUrl, getJpsProjectConfigLocation(project)!!))
      }

      assertNotNull(moduleManager.findModuleByName("name"))

      projectModel.updateProjectModel {
        val moduleEntity = it.entities(ModuleEntity::class.java).single()
        it.removeEntity(moduleEntity)
        it addEntity ModuleEntity("name", emptyList(),
                                  JpsProjectFileEntitySource.FileInDirectory(moduleDirUrl, getJpsProjectConfigLocation(project)!!))
      }

      assertEquals(1, moduleManager.modules.size)
      assertNotNull(moduleManager.findModuleByName("name"))
      val caughtLogs = catchLog()
      // Trying to assert that a particular warning isn't presented in logs
      assertFalse("name.iml does not exist" in caughtLogs)
    }

  @Test
  fun `test remove and add module with the same name 2`() = WriteCommandAction.runWriteCommandAction(project) {
    val moduleManager = ModuleManager.getInstance(project)
    for (module in moduleManager.modules) {
      moduleManager.disposeModule(module)
    }

    val moduleDirUrl = virtualFileManager.storeAndGet(VfsUtilCore.pathToUrl(project.basePath!!))
    val projectModel = WorkspaceModel.getInstance(project)

    project.messageBus.connect(testDisposable).subscribe(WorkspaceModelTopics.CHANGED,
                                                                    object : WorkspaceModelChangeListener {
                                                                      override fun beforeChanged(event: VersionedStorageChange) {
                                                                        val moduleBridge = event.storageAfter.resolve(
                                                                          ModuleId("name"))!!.findModule(event.storageAfter)
                                                                        assertNotNull(moduleBridge)
                                                                      }

                                                                      override fun changed(event: VersionedStorageChange) {
                                                                        val moduleBridge = event.storageAfter.resolve(
                                                                          ModuleId("name"))!!.findModule(event.storageAfter)
                                                                        assertNotNull(moduleBridge)
                                                                      }
                                                                    }
    )

    projectModel.updateProjectModel {
      it addEntity ModuleEntity("name", emptyList(),
                                JpsProjectFileEntitySource.FileInDirectory(moduleDirUrl, getJpsProjectConfigLocation(project)!!))
    }

    assertNotNull(moduleManager.findModuleByName("name"))
  }

  @Test
  fun `test LibraryEntity is removed after removing module library order entry`() {
    val module = project.createModule()

    ModuleRootModificationUtil.addModuleLibrary(module, "xxx-lib", listOf(File(project.basePath, "x.jar").path), emptyList())

    val projectModel = WorkspaceModel.getInstance(project)

    assertEquals(
      "xxx-lib",
      projectModel.currentSnapshot.entities(LibraryEntity::class.java).toList().single().name)

    ModuleRootModificationUtil.updateModel(module) { model ->
      val orderEntry = model.orderEntries.filterIsInstance<LibraryOrderEntry>().single()
      model.removeOrderEntry(orderEntry)
    }

    assertThat(projectModel.currentSnapshot.entities(LibraryEntity::class.java).toList()).isEmpty()
  }

  @Test
  fun `test LibraryEntity is removed after clearing module order entries`() {
    val module = project.createModule()

    ModuleRootModificationUtil.addModuleLibrary(module, "xxx-lib", listOf(File(project.basePath, "x.jar").path), emptyList())

    val projectModel = WorkspaceModel.getInstance(project)

    assertEquals(
      "xxx-lib",
      projectModel.currentSnapshot.entities(LibraryEntity::class.java).toList().single().name)

    ModuleRootModificationUtil.updateModel(module) { model ->
      model.clear()
    }

    assertThat(projectModel.currentSnapshot.entities(LibraryEntity::class.java).toList()).isEmpty()
  }

  @Test
  fun `add remove excluded folder`() {
    val module = project.createModule()
    PsiTestUtil.addContentRoot(module, projectRootDir.newVirtualDirectory("root"))
    val excludedRoot = projectRootDir.newVirtualDirectory("root/excluded")
    PsiTestUtil.addExcludedRoot(module, excludedRoot)
    val workspaceModel = WorkspaceModel.getInstance(project)
    assertEquals(excludedRoot, workspaceModel.currentSnapshot.entities(ExcludeUrlEntity::class.java).single().url.virtualFile)
    ModuleRootModificationUtil.modifyModel(module) { model ->
      val contentEntry = model.contentEntries.single()
      contentEntry.removeExcludeFolder(contentEntry.excludeFolders.single())
      true
    }
    assertThat(workspaceModel.currentSnapshot.entities(ExcludeUrlEntity::class.java).toList()).isEmpty()
  }

  @Test
  fun `test content roots provided`() =
    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)

      val dir = File(project.basePath, "dir")
      val moduleDirUrl = virtualFileManager.storeAndGet(VfsUtilCore.pathToUrl(project.basePath!!))
      val projectModel = WorkspaceModel.getInstance(project)

      val projectLocation = getJpsProjectConfigLocation(project)!!
      val virtualFileUrl = dir.toVirtualFileUrl(virtualFileManager)
      projectModel.updateProjectModel {
        val entitySource = JpsProjectFileEntitySource.FileInDirectory(moduleDirUrl, projectLocation)
        it addEntity ModuleEntity("name", emptyList(),
                                  entitySource) {
          this.contentRoots = listOf(
            ContentRootEntity(virtualFileUrl, emptyList<@NlsSafe String>(), entitySource) {
              this.sourceRoots = listOf(
                SourceRootEntity(virtualFileUrl,
                                 DEFAULT_SOURCE_ROOT_TYPE_ID,
                                 JpsProjectFileEntitySource.FileInDirectory(moduleDirUrl, projectLocation))
              )
            }
          )
        }
      }

      val module = moduleManager.findModuleByName("name")
      assertNotNull(module)

      assertArrayEquals(
        arrayOf(virtualFileUrl.url),
        ModuleRootManager.getInstance(module!!).contentRootUrls
      )

      val sourceRootUrl = ModuleRootManager.getInstance(module).contentEntries.single()
        .sourceFolders.single().url
      assertEquals(virtualFileUrl.url, sourceRootUrl)
    }

  @Test
  fun `test module extensions`() {
    TestModuleExtension.commitCalled.set(0)

    val module = project.createModule()

    val modifiableModel = ApplicationManager.getApplication().runReadAction<ModifiableRootModel> {
      ModuleRootManager.getInstance(module).modifiableModel
    }
    val moduleExtension = modifiableModel.getModuleExtension(TestModuleExtension::class.java)
    moduleExtension.languageLevel = LanguageLevel.JDK_1_5
    runWriteActionAndWait { modifiableModel.commit() }

    assertEquals(
      LanguageLevel.JDK_1_5,
      ModuleRootManager.getInstance(module).getModuleExtension(TestModuleExtension::class.java).languageLevel
    )

    val modifiableRootModel = ModuleRootManager.getInstance(module).modifiableModel
    assertEquals(LanguageLevel.JDK_1_5, modifiableRootModel.getModuleExtension(TestModuleExtension::class.java).languageLevel)
    modifiableRootModel.dispose()

    assertEquals(1, TestModuleExtension.commitCalled.get())
  }

  @Test
  fun `test module extension saves correctly if custom options exist`() {
    val optionValue = "foo"
    val module = project.createModule()
    module.setOption(Module.ELEMENT_TYPE, optionValue)

    val moduleRootManager = ModuleRootManager.getInstance(module)
    var modifiableModel = moduleRootManager.modifiableModel
    var moduleExtension = modifiableModel.getModuleExtension(TestModuleExtension::class.java)
    moduleExtension.languageLevel = LanguageLevel.JDK_1_5
    runWriteActionAndWait { modifiableModel.commit() }

    assertEquals(LanguageLevel.JDK_1_5, moduleRootManager.getModuleExtension(TestModuleExtension::class.java).languageLevel)

    modifiableModel = moduleRootManager.modifiableModel
    moduleExtension = modifiableModel.getModuleExtension(TestModuleExtension::class.java)
    moduleExtension.languageLevel = null
    runWriteActionAndWait { modifiableModel.commit() }

    assertEquals(optionValue, module.getOptionValue(Module.ELEMENT_TYPE))
    assertNull(moduleRootManager.getModuleExtension(TestModuleExtension::class.java).languageLevel)
  }

  @Test
  fun `test module libraries loaded from cache`() {
    val builder = MutableEntityStorage.create()

    val tempDir = Files.createTempDirectory(projectRootDir, "dir")

    val iprFile = tempDir.resolve("testProject.ipr")
    val configLocation = toConfigLocation(iprFile, virtualFileManager)
    val source = JpsProjectFileEntitySource.FileInDirectory(configLocation.baseDirectoryUrl, configLocation)
    val moduleEntity = builder addEntity ModuleEntity(name = "test", dependencies = emptyList(), entitySource = source)
    val moduleLibraryEntity = builder addEntity LibraryEntity(name = "some",
                                                              tableId = LibraryTableId.ModuleLibraryTableId(moduleEntity.symbolicId),
                                                              roots = listOf(LibraryRoot(tempDir.toVirtualFileUrl(virtualFileManager),
                                                                                         LibraryRootTypeId.COMPILED)),
                                                              entitySource = source)
    builder.modifyModuleEntity(moduleEntity) {
      dependencies = listOf(
        LibraryDependency(moduleLibraryEntity.symbolicId, false, DependencyScope.COMPILE)
      ).toMutableList()
    }

    WorkspaceModelInitialTestContent.withInitialContent(builder.toSnapshot()) {
      val project = PlatformTestUtil.loadAndOpenProject(iprFile, testDisposable)

      val module = ModuleManager.getInstance(project).findModuleByName("test")

      val rootManager = ModuleRootManager.getInstance(module!!)
      val libraries = OrderEntryUtil.getModuleLibraries(rootManager)
      assertEquals(1, libraries.size)

      val libraryOrderEntry = rootManager.orderEntries[0] as LibraryOrderEntry
      assertTrue(libraryOrderEntry.isModuleLevel)
      assertSame(libraryOrderEntry.library, libraries[0])
      assertEquals(JpsLibraryTableSerializer.MODULE_LEVEL, libraryOrderEntry.libraryLevel)
      assertThat(libraryOrderEntry.getRootUrls(OrderRootType.CLASSES)).containsExactly(tempDir.toVirtualFileUrl(virtualFileManager).url)
    }
  }

  @Test
  fun `test libraries are loaded from cache`() {
    val builder = MutableEntityStorage.create()

    val tempDir = Files.createTempDirectory(projectRootDir, "dir")

    val iprFile = tempDir.resolve("testProject.ipr")
    val jarUrl = tempDir.resolve("a.jar").toVirtualFileUrl(virtualFileManager)
    val source = JpsEntitySourceFactory.createJpsEntitySourceForProjectLibrary(toConfigLocation(iprFile, virtualFileManager))
    builder addEntity LibraryEntity(name = "my_lib",
                                    tableId = LibraryTableId.ProjectLibraryTableId,
                                    roots = listOf(LibraryRoot(jarUrl, LibraryRootTypeId.COMPILED)),
                                    entitySource = source)

    WorkspaceModelInitialTestContent.withInitialContent(builder.toSnapshot()) {
      val project = PlatformTestUtil.loadAndOpenProject(iprFile, testDisposable)

      val projectLibraryTable = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
      invokeAndWaitIfNeeded { UIUtil.dispatchAllInvocationEvents() }

      val library = projectLibraryTable.getLibraryByName("my_lib")
      assertNotNull(library)

      assertEquals(JpsLibraryTableSerializer.PROJECT_LEVEL, library!!.table.tableLevel)
      assertThat(library.getUrls(OrderRootType.CLASSES)).containsExactly(jarUrl.url)
    }
  }

  @Test
  fun `test custom source root loading`() {
    TestCustomRootModelSerializerExtension.registerTestCustomSourceRootType(Files.createTempDirectory(projectRootDir, "dir").toFile(),
                                                                            testDisposable)
    val tempDir = Files.createTempDirectory(projectRootDir, "dir")
    val moduleImlFile = tempDir.resolve("my.iml")
    Files.createDirectories(moduleImlFile.parent)
    val url = VfsUtilCore.pathToUrl(moduleImlFile.parent.toString())
    moduleImlFile.write("""
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager">
          <content url="file://${'$'}MODULE_DIR${'$'}">
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root1" type="custom-source-root-type" testString="x y z" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root2" type="custom-source-root-type" />
          </content>
        </component>
      </module>
    """.trimIndent())

    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)
      val module = moduleManager.loadModule(moduleImlFile)
      val contentEntry = ModuleRootManager.getInstance(module).contentEntries.single()

      assertEquals(2, contentEntry.sourceFolders.size)

      assertTrue(contentEntry.sourceFolders[0].rootType is TestCustomSourceRootType)
      assertEquals("x y z", (contentEntry.sourceFolders[0].jpsElement.properties as TestCustomSourceRootProperties).testString)

      assertTrue(contentEntry.sourceFolders[1].rootType is TestCustomSourceRootType)
      assertEquals("default properties", (contentEntry.sourceFolders[1].jpsElement.properties as TestCustomSourceRootProperties).testString)

      val customRoots = WorkspaceModel.getInstance(project).currentSnapshot.entities(CustomSourceRootPropertiesEntity::class.java)
        .toList()
        .sortedBy { it.sourceRoot.url.url }
      assertEquals(1, customRoots.size)

      assertEquals("<sourceFolder testString=\"x y z\" />", customRoots[0].propertiesXmlTag)
      assertEquals("$url/root1", customRoots[0].sourceRoot.url.url)
      assertEquals(SourceRootTypeId(TestCustomSourceRootType.TYPE_ID), customRoots[0].sourceRoot.rootTypeId)
    }
  }

  @Test
  fun `test unknown custom source root type`() {
    val tempDir = Files.createTempDirectory(projectRootDir, "dir")
    val moduleImlFile = tempDir.resolve("my.iml")
    Files.createDirectories(moduleImlFile.parent)
    moduleImlFile.write("""
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager">
          <content url="file://${'$'}MODULE_DIR${'$'}">
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root1" type="unsupported-custom-source-root-type" param1="x y z" />
          </content>
        </component>
      </module>
    """.trimIndent())

    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)
      val module = moduleManager.loadModule(moduleImlFile)
      val contentEntry = ModuleRootManager.getInstance(module).contentEntries.single()
      val sourceFolder = contentEntry.sourceFolders.single()

      assertSame(UnknownSourceRootType.getInstance("unsupported-custom-source-root-type"), sourceFolder.rootType)
      assertTrue(sourceFolder.jpsElement.properties is UnknownSourceRootTypeProperties<*>)

      val customRoot = WorkspaceModel.getInstance(project).currentSnapshot.entities(CustomSourceRootPropertiesEntity::class.java)
        .toList().single()

      assertEquals("<sourceFolder param1=\"x y z\" />", customRoot.propertiesXmlTag)
      assertEquals(SourceRootTypeId("unsupported-custom-source-root-type"), customRoot.sourceRoot.rootTypeId)
    }
  }

  @Test
  fun `test custom source root saving`() = runBlocking {
    val tempDir = Files.createTempDirectory(projectRootDir, "dir").toFile()
    TestCustomRootModelSerializerExtension.registerTestCustomSourceRootType(Files.createTempDirectory(projectRootDir, "dir").toFile(),
                                                                            testDisposable)

    val moduleImlFile = File(tempDir, "my.iml")
    Files.createDirectories(moduleImlFile.parentFile.toPath())

    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)

      val module = moduleManager.newModule(moduleImlFile.path, WEB_MODULE_ENTITY_TYPE_ID.name)
      ModuleRootModificationUtil.updateModel(module) { model ->
        val url = VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(tempDir.path))
        val contentEntry = model.addContentEntry(url)
        contentEntry.addSourceFolder("$url/root1", TestCustomSourceRootType.INSTANCE)
        contentEntry.addSourceFolder("$url/root2", TestCustomSourceRootType.INSTANCE, TestCustomSourceRootProperties(""))
        contentEntry.addSourceFolder("$url/root3", TestCustomSourceRootType.INSTANCE, TestCustomSourceRootProperties("some data"))
        contentEntry.addSourceFolder("$url/root4", TestCustomSourceRootType.INSTANCE, TestCustomSourceRootProperties(null))
      }
    }

    project.stateStore.save()

    val rootManagerComponent = JDomSerializationUtil.findComponent(JDOMUtil.load(moduleImlFile), "NewModuleRootManager")!!
    assertEquals("""
            <content url="file://${'$'}MODULE_DIR${'$'}">
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root1" type="custom-source-root-type" testString="default properties" />
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root2" type="custom-source-root-type" testString="" />
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root3" type="custom-source-root-type" testString="some data" />
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root4" type="custom-source-root-type" />
            </content>
      """.trimIndent(), JDOMUtil.write(rootManagerComponent.getChild("content")!!))
  }

  @Test
  fun `test packageMatchesDirectory saving`() = runBlocking {
    val tempDir = Files.createTempDirectory(projectRootDir, "dir").toFile()
    val moduleImlFile = File(tempDir, "my.iml")
    Files.createDirectories(moduleImlFile.parentFile.toPath())

    WriteCommandAction.runWriteCommandAction(project) {
      val moduleManager = ModuleManager.getInstance(project)

      val module = moduleManager.newModule(moduleImlFile.path, JAVA_MODULE_ENTITY_TYPE_ID_NAME)
      ModuleRootModificationUtil.updateModel(module) { model ->
        val url = VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(tempDir.path))
        val contentEntry = model.addContentEntry(url)
        contentEntry.addSourceFolder("$url/root1", JavaSourceRootType.SOURCE)
        contentEntry.addSourceFolder("$url/root2", JavaSourceRootType.SOURCE, JavaSourceRootProperties("", false, true))
        contentEntry.addSourceFolder("$url/root3", JavaSourceRootType.SOURCE, JavaSourceRootProperties("", false, false))
      }
    }

    project.stateStore.save()

    // The default value 'true' must stay out of the file. Only 'false' is written.
    val rootManagerComponent = JDomSerializationUtil.findComponent(JDOMUtil.load(moduleImlFile), "NewModuleRootManager")!!
    assertEquals("""
            <content url="file://${'$'}MODULE_DIR${'$'}">
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root1" isTestSource="false" />
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root2" isTestSource="false" />
              <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root3" isTestSource="false" packageMatchesDirectory="false" />
            </content>
      """.trimIndent(), JDOMUtil.write(rootManagerComponent.getChild("content")!!))
  }

  @Test
  fun `test packageMatchesDirectory loading`() {
    val tempDir = Files.createTempDirectory(projectRootDir, "dir")
    val moduleImlFile = tempDir.resolve("my.iml")
    Files.createDirectories(moduleImlFile.parent)
    moduleImlFile.write("""
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager">
          <content url="file://${'$'}MODULE_DIR${'$'}">
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root1" isTestSource="false" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root2" isTestSource="false" packageMatchesDirectory="true" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/root3" isTestSource="false" packageMatchesDirectory="false" />
          </content>
        </component>
      </module>
    """.trimIndent())

    WriteCommandAction.runWriteCommandAction(project) {
      val module = ModuleManager.getInstance(project).loadModule(moduleImlFile)
      val contentEntry = ModuleRootManager.getInstance(module).contentEntries.single()

      val properties = contentEntry.sourceFolders.map { it.jpsElement.properties as JavaSourceRootProperties }
      assertEquals(listOf(true, true, false), properties.map { it.isPackageMatchesDirectory })

      val entities = WorkspaceModel.getInstance(project).currentSnapshot.entities(JavaSourceRootPropertiesEntity::class.java)
        .toList()
        .sortedBy { it.sourceRoot.url.url }
      assertEquals(listOf(true, true, false), entities.map { it.packageMatchesDirectory })
    }
  }

  @Test
  fun `test remove module removes source roots`() = runBlocking {
    startLog()
    val moduleName = "build"
    val antLibraryFolder = "ant-lib"

    val moduleFile = File(project.basePath, "$moduleName.iml")

    val module = withContext(Dispatchers.EDT) {
      runWriteAction {
        val module = ModuleManager.getInstance(project).getModifiableModel().let { moduleModel ->
          val module = moduleModel.newModule(moduleFile.path, EmptyModuleType.EMPTY_MODULE) as ModuleBridge
          moduleModel.commit()
          module
        }

        ModuleRootModificationUtil.updateModel(module) { model ->
          val tempDir = Files.createTempDirectory(projectRootDir, "dir").toFile()
          val url = VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(tempDir.path))
          val contentEntry = model.addContentEntry(url)
          contentEntry.addSourceFolder("$url/$antLibraryFolder", false)
        }

        module
      }
    }

    project.stateStore.save()

    withContext(Dispatchers.EDT) {
      assertTrue(moduleFile.readText().contains(antLibraryFolder))
      val entityStore = (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage
      assertEquals(1, entityStore.current.entities(ContentRootEntity::class.java).count())
      assertEquals(1, entityStore.current.entities(JavaSourceRootPropertiesEntity::class.java).count())

      ApplicationManager.getApplication().runWriteAction {
        ModuleManager.getInstance(project).disposeModule(module)
      }
      assertThat(entityStore.current.entities(ContentRootEntity::class.java).toList()).isEmpty()
      assertThat(entityStore.current.entities(JavaSourceRootPropertiesEntity::class.java).toList()).isEmpty()
    }

    val caughtLogs = catchLog()
    // Trying to assert that a particular warning isn't presented in logs
    assertFalse("name.iml does not exist" in caughtLogs)
  }

  @Test
  fun `test remove content entity removes related source folders`() = WriteCommandAction.runWriteCommandAction(project) {
    val antLibraryFolder = "ant-lib"

    val module = project.createModule()
    ModuleRootModificationUtil.updateModel(module) { model ->
      val tempDir = Files.createTempDirectory(projectRootDir, "dir").toFile()
      val url = VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(tempDir.path))
      val contentEntry = model.addContentEntry(url)
      contentEntry.addSourceFolder("$url/$antLibraryFolder", false)
    }

    val entityStore = (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage
    assertEquals(1, entityStore.current.entities(ContentRootEntity::class.java).count())
    assertEquals(1, entityStore.current.entities(SourceRootEntity::class.java).count())

    ModuleRootModificationUtil.updateModel(module) { model ->
      val contentEntries = model.contentEntries
      assertEquals(1, contentEntries.size)
      model.removeContentEntry(contentEntries[0])
    }

    assertThat(entityStore.current.entities(ContentRootEntity::class.java).toList()).isEmpty()
    assertThat(entityStore.current.entities(SourceRootEntity::class.java).toList()).isEmpty()
  }

  @Test
  fun `test disposed module doesn't appear in rootsChanged`() = WriteCommandAction.runWriteCommandAction(project) {
    val module = project.createModule()

    project.messageBus.connect(testDisposable).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        val modules = ModuleManager.getInstance(event.project).modules
        assertThat(modules).isEmpty()
      }
    })

    ModuleManager.getInstance(project).disposeModule(module)
  }

  @Test
  fun `creating module from modifiable model and removing it`() =
    WriteCommandAction.runWriteCommandAction(project) {
      project.createModule("xxx")
      val moduleManager = ModuleManager.getInstance(project) as ModuleManagerBridgeImpl

      moduleManager.getModifiableModel(WorkspaceModel.getInstance(project).currentSnapshot.toBuilder()).let { modifiableModel ->
        val existingModule = modifiableModel.modules.single { it.name == "xxx" }
        modifiableModel.disposeModule(existingModule)
        val module = project.createModule("xxx", modifiableModel)
        // No commit

        // This is an actual code that was broken
        //   It tests that model listener inside of ModuleBridgeImpl correctly converts an instanse of the storage inside of it
        WorkspaceModel.getInstance(project).updateProjectModel {
          val moduleEntity: ModuleEntity = it.entities(ModuleEntity::class.java).single()
          it.removeEntity(moduleEntity)
        }

        assertEquals("xxx", module.name)

        modifiableModel.commit()
      }
    }

  @Test
  fun `remove module without removing module library`() = WriteCommandAction.runWriteCommandAction(project) {
    val module = project.createModule()

    val componentBridge = ModuleRootComponentBridge.getInstance(module)
    val componentModifiableModel = componentBridge.modifiableModel
    val modifiableModel = componentModifiableModel.moduleLibraryTable.modifiableModel
    modifiableModel.createLibrary("myNewLibrary")
    modifiableModel.commit()
    componentModifiableModel.commit()

    val currentStore = WorkspaceModel.getInstance(project).currentSnapshot
    assertThat(currentStore.entities(ModuleEntity::class.java).toList()).hasSize(1)
    assertThat(currentStore.entities(LibraryEntity::class.java).toList()).hasSize(1)

    WorkspaceModel.getInstance(project).updateProjectModel {
      val moduleEntity = it.entities(ModuleEntity::class.java).single()
      it.removeEntity(moduleEntity)
    }

    val updatedStore = WorkspaceModel.getInstance(project).currentSnapshot
    assertThat(updatedStore.entities(ModuleEntity::class.java).toList()).isEmpty()
    assertThat(updatedStore.entities(LibraryEntity::class.java).toList()).isEmpty()
  }

  @Test
  fun `find module entity of a removed module`() {
    val module = project.createModule()
    val moduleName = module.name
    assertEquals(moduleName, module.findModuleEntityIfNotDisposed().name)

    // `moduleRemoved` comes after the entity leaves the current storage, but before the bridge is disposed. ModuleBridgeCleaner pins the
    // storage of a removed module to the snapshot taken before the removal, so a caller in this window still gets the entity.
    // Before PY-91832 this window gave an `IllegalStateException`.
    val namesInListener = mutableListOf<String>()
    project.messageBus.connect(testDisposable).subscribe(ModuleListener.TOPIC, object : ModuleListener {
      override fun moduleRemoved(project: Project, module: Module) {
        namesInListener.add(module.findModuleEntityIfNotDisposed().name)
      }
    })

    project.removeModule(module)

    assertEquals(listOf(moduleName), namesInListener)

    // The pin outlives the disposal, but a disposed module must stop the activity of the caller.
    assertTrue(module.isDisposed)
    assertThrows<AlreadyDisposedException> { module.findModuleEntityIfNotDisposed() }

    // Only `findModuleEntityIfNotDisposed` reads the pinned storage. This function reads the current storage alone.
    assertNull(module.findModuleEntity())
  }

  @Test
  fun `find module entity after the entity is removed from the storage`() {
    WriteCommandAction.runWriteCommandAction(project) {
      val module = project.createModule()

      // A project reload removes the entity through the workspace model, not through the module manager. This is the PY-91832 path.
      WorkspaceModel.getInstance(project).updateProjectModel {
        it.removeEntity(it.entities(ModuleEntity::class.java).single())
      }

      // The bridge is disposed at this point. `AlreadyDisposedException` is a `ProcessCanceledException`, so a background job that holds a
      // stale module stops instead of failing. Before PY-91832 this path gave an `IllegalStateException`.
      assertTrue(module.isDisposed)
      assertThrows<AlreadyDisposedException> { module.findModuleEntityIfNotDisposed() }
    }
  }

  @Test
  fun `recreate module`() = WriteCommandAction.runWriteCommandAction(project) {
    val moduleManager = ModuleManager.getInstance(project)

    val module = project.createModule("xxx")

    val newModule = moduleManager.getModifiableModel().let { modifiableModel ->
      modifiableModel.disposeModule(module)
      val newModule = project.createModule("xxx", modifiableModel)
      modifiableModel.commit()
      newModule
    }

    WorkspaceModel.getInstance(project).updateProjectModel { builder ->
      val entity = builder.resolve(ModuleId("xxx"))!!
      builder.modifyModuleEntity(entity) {
        this.name = "yyy"
      }
    }
    assertEquals("yyy", newModule.name)
  }

  @Test
  fun `make module persistent`() = WriteCommandAction.runWriteCommandAction(project) {
    val moduleName = "xxx"
    val moduleManager = ModuleManager.getInstance(project)
    val workspaceModel = WorkspaceModel.getInstance(project)
    val virtualFileUrlManager = workspaceModel.getVirtualFileUrlManager()

    val newNonPersistentModule = moduleManager.newNonPersistentModule(moduleName, JAVA_MODULE_ENTITY_TYPE_ID_NAME)
    assertFalse(newNonPersistentModule.canStoreSettings())
    val moduleEntity = workspaceModel.currentSnapshot.entities(ModuleEntity::class.java).single()
    assertEquals(NonPersistentEntitySource, moduleEntity.entitySource)

    val moduleDirPath = projectRootDir.resolve(moduleName).createDirectories().toString()
    val moduleDirVfu = virtualFileUrlManager.storeAndGet(VfsUtilCore.pathToUrl(moduleDirPath))
    val moduleEntitySource = LegacyBridgeJpsEntitySourceFactory.getInstance(project).createEntitySourceForModule(
      baseModuleDir = moduleDirVfu,
      externalSource = null,
    )

    workspaceModel.updateProjectModel { builder ->
      val entity = builder.resolve(ModuleId(moduleName))!!
      builder.modifyModuleEntity(entity) {
        this.entitySource = moduleEntitySource
      }
    }

    val persistentModule = moduleManager.modules.single()
    assertTrue(persistentModule.canStoreSettings())
    assertSame(newNonPersistentModule, persistentModule)
  }

  @Test
  fun `rename non-persistent module while making it persistent`() = WriteCommandAction.runWriteCommandAction(project) {
    val moduleName = "module1"
    val renamedModuleName = "module2"
    val moduleManager = ModuleManager.getInstance(project)
    val workspaceModel = WorkspaceModel.getInstance(project)
    val virtualFileUrlManager = workspaceModel.getVirtualFileUrlManager()

    val newNonPersistentModule = moduleManager.newNonPersistentModule(moduleName, JAVA_MODULE_ENTITY_TYPE_ID_NAME)
    assertFalse(newNonPersistentModule.canStoreSettings())

    val moduleDirPath = projectRootDir.resolve(renamedModuleName).createDirectories()
    val moduleDirVfu = virtualFileUrlManager.storeAndGet(VfsUtilCore.pathToUrl(moduleDirPath.toString()))
    val moduleEntitySource = LegacyBridgeJpsEntitySourceFactory.getInstance(project).createEntitySourceForModule(
      baseModuleDir = moduleDirVfu,
      externalSource = null,
    )

    workspaceModel.updateProjectModel { builder ->
      val entity = builder.resolve(ModuleId(moduleName))!!
      builder.modifyModuleEntity(entity) {
        name = renamedModuleName
        entitySource = moduleEntitySource
      }
    }

    val persistentModule = moduleManager.modules.single()
    val expectedModuleFile = moduleDirPath.resolve("$renamedModuleName.iml")
    assertTrue(persistentModule.canStoreSettings())
    assertSame(newNonPersistentModule, persistentModule)
    assertEquals(renamedModuleName, persistentModule.name)
    assertEquals(expectedModuleFile, persistentModule.moduleNioFile)
    assertEquals(expectedModuleFile, persistentModule.moduleStateStore.storageManager.expandMacro(StoragePathMacros.MODULE_FILE))
  }

  class OutCatcher(printStream: PrintStream) : PrintStream(printStream) {
    var catcher = ""
    override fun println(x: String?) {
      catcher += "$x\n"
    }
  }

  companion object {
    val log = logger<ModuleBridgesTest>()
    var logLine = ""
    val rand = Random(0)

    fun startLog() {
      logLine = "Start logging " + rand.nextInt()
      log.info(logLine)
    }

    fun catchLog(): String {
      val outCatcher = OutCatcher(System.out)
      TestLoggerFactory.dumpLogTo(logLine, outCatcher)
      return outCatcher.catcher
    }
  }
}

internal fun createEmptyTestProject(tempDir: Path, disposable: Disposable): Project {
  val projectDir = tempDir.resolve("project")
  val project = WorkspaceModelInitialTestContent.withInitialContent(ImmutableEntityStorage.empty()) {
    PlatformTestUtil.loadAndOpenProject(projectDir.resolve("testProject.ipr"), disposable)
  }
  return project
}
