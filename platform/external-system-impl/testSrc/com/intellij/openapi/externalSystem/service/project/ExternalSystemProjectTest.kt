// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.project

import com.intellij.compiler.CompilerConfiguration
import com.intellij.configurationStore.StoreReloadManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType.EXCLUDED
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType.SOURCE
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType.TEST
import com.intellij.openapi.externalSystem.model.project.LibraryLevel
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.externalSystem.model.project.ModuleNameDeduplicationStrategy
import com.intellij.openapi.externalSystem.model.project.ProjectSdkData
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl
import com.intellij.openapi.externalSystem.test.javaModule
import com.intellij.openapi.externalSystem.test.javaProject
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.LanguageLevelUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.getExternalConfigurationDir
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ExportableOrderEntry
import com.intellij.openapi.roots.JavadocOrderRootType
import com.intellij.openapi.roots.LanguageLevelProjectExtension
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModel
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.SourceFolder
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestUtil.TEST_EXTERNAL_SYSTEM_ID
import com.intellij.platform.externalSystem.testFramework.Module
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemManager
import com.intellij.platform.externalSystem.testFramework.applyProjectModel
import com.intellij.platform.externalSystem.testFramework.createProjectSubDirectory
import com.intellij.platform.externalSystem.testFramework.importData
import com.intellij.platform.externalSystem.testFramework.toDataNode
import com.intellij.platform.testFramework.assertion.moduleAssertion.ContentRootAssertions
import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity
import com.intellij.pom.java.LanguageLevel
import com.intellij.project.stateStore
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.PathUtil
import com.intellij.util.SmartList
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File
import java.io.IOException
import kotlin.io.path.Path
import kotlin.io.path.readText

@TestApplication
class ExternalSystemProjectTest {
  private val projectFixture = projectFixture(
    openProjectTask = createTestOpenProjectOptions(runPostStartUpActivities = false),
    openAfterCreation = true,
  )
  private val project: com.intellij.openapi.project.Project get() = projectFixture.get()
  private val projectPath: String get() = project.basePath!!

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    ExtensionTestUtil.addExtensions(ExternalSystemManager.EP_NAME, listOf(TestExternalSystemManager(project)), testRootDisposable)
  }

  private fun project(
    name: String = "project",
    projectPath: String = this.projectPath,
    systemId: ProjectSystemId = TEST_EXTERNAL_SYSTEM_ID,
    init: com.intellij.platform.externalSystem.testFramework.Project.() -> Unit,
  ): com.intellij.platform.externalSystem.testFramework.Project {
    return com.intellij.platform.externalSystem.testFramework.project(name, projectPath, systemId, init)
  }

  @Test
  fun `test module names deduplication with the default strategy`() {
    val projectModel = project {
      module("root", externalProjectPath = "root")
      module("root", externalProjectPath = "root/1")
      module("root", externalProjectPath = "temp/root/1")
      module("root", externalProjectPath = "dummy/temp/root/1")
      module("root", externalProjectPath = "dummy/dummy/temp/root/1")
      module("root", externalProjectPath = "root/2")
      module("root", externalProjectPath = "root/3")
      module("root", externalProjectPath = "another/root")
      module("root", externalProjectPath = "another/notRoot")
      module("root", externalProjectPath = "root/root/root")
      module("root", externalProjectPath = "root/root/root/root")
      module("root", externalProjectPath = "yetanother/root/root")
      module("group-root", externalProjectPath = "root")
      module("group-root", externalProjectPath = "root/group/root")
      module("group-root", externalProjectPath = "root/my/group/root")
      module("group-root", externalProjectPath = "root/my-group/root")
    }

    val modelsProvider = IdeModelsProviderImpl(project)
    applyProjectModel(project, projectModel)

    val expectedNames = arrayOf(
      "root", "1.root",  "root.1.root", "temp.root.1.root", "root~1", "2.root", "3.root", "another.root", "notRoot.root", "root.root", "root.root.root", "yetanother.root.root",
      "group-root", "root.group-root", "group.root.group-root", "my-group.root.group-root"
    )
    assertThat(modelsProvider.modules.map { it.name }).containsExactly(*expectedNames)

    // check reimport with the same data
    applyProjectModel(project, projectModel)
    assertThat(modelsProvider.modules.map { it.name }).containsExactly(*expectedNames)
  }

  @Test
  fun `test module names deduplication with the path name strategy`() {
    val projectModel = project {
      val withPathNameStrategy: (String, String) -> Module = { name, externalProjectPath ->
        module(name, externalProjectPath) {
          moduleData.moduleNameDeduplicationStrategy = ModuleNameDeduplicationStrategy.PARENT_PATH_NAME
        }
      }

      withPathNameStrategy("root", "root")
      withPathNameStrategy("root", "root/1")
      withPathNameStrategy("root", "temp/root/1")
      withPathNameStrategy("root", "dummy/temp/root/1")
      withPathNameStrategy("root", "root/2")
      withPathNameStrategy("root", "root/3")
      withPathNameStrategy("root", "another/root")
      withPathNameStrategy("root", "root/root/root")
      withPathNameStrategy("root", "root/root/root/root")
      withPathNameStrategy("root", "yetanother/root/root")
      withPathNameStrategy("group-root", "root")
      withPathNameStrategy("group-root", "root/group/root")
      withPathNameStrategy("group-root", "root/my/group/root")
      withPathNameStrategy("group-root", "root/my-group/root")
    }

    val modelsProvider = IdeModelsProviderImpl(project)
    applyProjectModel(project, projectModel)

    val expectedNames = arrayOf(
      "root", "1.root",  "root.1.root", "temp.root.1.root", "2.root", "3.root", "another.root", "root.root", "root.root.root", "yetanother.root.root",
      "group-root", "root.group-root", "group.root.group-root", "my-group.root.group-root"
    )
    assertThat(modelsProvider.modules.map { it.name }).containsExactly(*expectedNames)

    // check reimport with the same data
    applyProjectModel(project, projectModel)
    assertThat(modelsProvider.modules.map { it.name }).containsExactly(*expectedNames)
  }

  @Test
  fun `test module names deduplication with the numeric strategy`() {
    val projectModel = project {
      val withNumericStrategy: (String, String) -> Module = { name, externalProjectPath ->
        module(name, externalProjectPath) {
          moduleData.moduleNameDeduplicationStrategy = ModuleNameDeduplicationStrategy.NUMBER_SUFFIX
        }
      }

      withNumericStrategy("root", "root")
      withNumericStrategy("root", "root/1")
      withNumericStrategy("root", "temp/root/1")
      withNumericStrategy("root", "dummy/temp/root/1")
      withNumericStrategy("root", "dummy/dummy/temp/root/1")
      withNumericStrategy("root", "yetanother/root/root")
      withNumericStrategy("group-root", "root")
      withNumericStrategy("group-root", "root/group/root")
      withNumericStrategy("group-root", "root/my/group/root")
      withNumericStrategy("group-root", "root/my-group/root")
    }

    val modelsProvider = IdeModelsProviderImpl(project)
    applyProjectModel(project, projectModel)

    val expectedNames = arrayOf(
      "root", "root~1", "root~2", "root~3", "root~4", "root~5",
      "group-root", "group-root~1", "group-root~2", "group-root~3"
    )
    assertThat(modelsProvider.modules.map { it.name }).containsExactly(*expectedNames)

    // check reimport with the same data
    applyProjectModel(project, projectModel)
    assertThat(modelsProvider.modules.map { it.name }).containsExactly(*expectedNames)
  }

  @Test
  fun `test no duplicate library dependency is added on subsequent refresh when there is an unresolved library`() {
    val projectModel = project {
      module {
        lib("lib1")
        lib("lib2", unresolved = true)
      }
    }

    applyProjectModel(project, projectModel, projectModel)

    val modelsProvider = IdeModelsProviderImpl(project)
    val module = modelsProvider.findIdeModule("module")
    val entries = modelsProvider.getOrderEntries(module!!)
    val dependencies = mutableMapOf<String?, Int>()
    entries.groupingBy { (it as? LibraryOrderEntry)?.libraryName }.eachCountTo(dependencies).remove(null)
    assertThat(dependencies).containsExactly(
      entry("Test_external_system_id: lib1", 1),
      entry("Test_external_system_id: lib2", 1)
    )
  }

  @Test
  fun `test no duplicate module dependency is added on subsequent refresh when duplicated dependencies exist`() {
    val projectModel = project {
      module("module1")
      module("module2") {
        moduleDependency("module1", DependencyScope.RUNTIME)
        moduleDependency("module1", DependencyScope.TEST)
      }
    }

    applyProjectModel(project, projectModel)

    val assertOrderEntries = {
      val modelsProvider = IdeModelsProviderImpl(project)
      val module = modelsProvider.findIdeModule("module2")
      val dependencies = modelsProvider.getOrderEntries(module!!)
        .filterIsInstance<ExportableOrderEntry>().map { it.presentableName to it.scope }
      val expected = listOf("module1" to DependencyScope.RUNTIME, "module1" to DependencyScope.TEST)
      assertThat(dependencies).containsExactlyInAnyOrderElementsOf(expected)
    }
    assertOrderEntries.invoke()

    // change dependency scope to test to get duplicated order entries
    with(ProjectDataManager.getInstance().createModifiableModelsProvider(project)) {
      val modifiableRootModel = getModifiableRootModel(findIdeModule("module2"))
      modifiableRootModel.orderEntries.filterIsInstance<ExportableOrderEntry>().forEach { it.scope = DependencyScope.TEST }
      runWriteActionAndWait { commit() }
    }

    applyProjectModel(project, projectModel)
    assertOrderEntries.invoke()
  }

  @Test
  fun `test optimized method for getting modules libraries order entries`() {
    val libBinPath = File(projectPath, "bin_path")
    val libSrcPath = File(projectPath, "source_path")
    val namedlibPath = File(projectPath, "named_lib")

    FileUtil.createDirectory(libBinPath)
    FileUtil.createDirectory(libSrcPath)

    val projectModel = project {
      module {
        lib("", level = LibraryLevel.MODULE) {
          roots(LibraryPathType.BINARY, libBinPath.absolutePath)
        }
        lib("", level = LibraryLevel.MODULE) {
          roots(LibraryPathType.BINARY, libSrcPath.absolutePath)
        }
        lib("named", level = LibraryLevel.MODULE) {
          roots(LibraryPathType.BINARY, namedlibPath.absolutePath)
        }
      }
    }

    applyProjectModel(project, projectModel, projectModel)

    val modelsProvider = IdeModelsProviderImpl(project)
    val projectNode = projectModel.toDataNode()
    val moduleNodeList = ExternalSystemApiUtil.findAll(projectNode, ProjectKeys.MODULE)
    assertThat(moduleNodeList).hasSize(1)

    val moduleNode = moduleNodeList.first()
    assertEquals("module", moduleNode.data.moduleName)

    val libraryDependencyDataList = ExternalSystemApiUtil.findAll(moduleNode, ProjectKeys.LIBRARY_DEPENDENCY)
      .filter { it.data.level == LibraryLevel.MODULE }
      .map { it.data }

    val libraryOrderEntries = modelsProvider.findIdeModuleLibraryOrderEntries(moduleNode.data, libraryDependencyDataList)
    assertThat(libraryOrderEntries).hasSize(3)

    for ((libraryEntry, libraryData) in libraryOrderEntries) {
      val expected = libraryData.target.getPaths(LibraryPathType.BINARY).map(PathUtil::getLocalPath)
      val actual = libraryEntry.getRootUrls(OrderRootType.CLASSES).map { PathUtil.getLocalPath(VfsUtilCore.urlToPath(it)) }
      assertThat(expected).containsExactlyInAnyOrderElementsOf(actual)
    }
  }

  private fun buildProjectModel(contentRoots: Map<ExternalSystemSourceType, List<String>>) =
    project {
      module {
        contentRoot {
          for ((key, values) in contentRoots) {
            values.forEach {
              folder(type = key, relativePath = it)
            }
          }
        }
      }
    }

  @Test
  fun `test changes in a project layout (content roots) could be detected on Refresh`() {
    val contentRoots = mutableMapOf(
      TEST to mutableListOf("src/test/resources", "/src/test/java", "src/test/groovy"),
      SOURCE to mutableListOf("src/main/resources", "src/main/java", "src/main/groovy"),
      EXCLUDED to mutableListOf(".gradle", "build")
    )

    (contentRoots[TEST]!! union contentRoots[SOURCE]!!).forEach {
      FileUtil.createDirectory(File(projectPath, it))
    }

    val projectModelInitial = buildProjectModel(contentRoots)
    contentRoots[SOURCE]!!.removeFirst()
    contentRoots[TEST]!!.removeFirst()
    val projectModelRefreshed = buildProjectModel(contentRoots)

    applyProjectModel(project, projectModelInitial, projectModelRefreshed)

    val modelsProvider = IdeModelsProviderImpl(project)
    val module = modelsProvider.findIdeModule("module")!!
    val entries = modelsProvider.getOrderEntries(module)

    val folders = mutableMapOf<String?, Int>()
    for (entry in entries) {
      if (entry is ModuleSourceOrderEntry) {
        val contentEntry = entry.rootModel.contentEntries.first()
        folders.merge("source", contentEntry.sourceFolders.size, Integer::sum)
        folders.merge("excluded", contentEntry.excludeFolders.size, Integer::sum)
      }
    }
    assertThat(folders).containsExactly(entry("source", 4), entry("excluded", 2))
  }

  @Test
  fun `test import does not fail if filename contains space`() {
    val nameWithTrailingSpace = "source2 "
    val contentRoots = mapOf(
      SOURCE to listOf(" source1", nameWithTrailingSpace, "source 3")
    )
    // note, dir.mkdirs() used at ExternalSystemProjectTestCase.createProjectSubDirectory -> FileUtil.ensureExists
    // will create "source2" instead of "source2 " on disk on Windows
    contentRoots.forEach { (_, v) -> v.forEach { createProjectSubDirectory(project, it) } }
    applyProjectModel(project, buildProjectModel(contentRoots), buildProjectModel(contentRoots))
    val modelsProvider = IdeModelsProviderImpl(project)
    val module = modelsProvider.findIdeModule("module")
    if (module == null) {
      fail("Could not find single module")
    } else {
      val folders = ArrayList<String>()
      modelsProvider.getOrderEntries(module)
        .filterIsInstance<ModuleSourceOrderEntry>()
        .flatMap { it.rootModel.contentEntries.asIterable() }
        .forEach { contentEntry -> folders.addAll(contentEntry.sourceFolders.map { File(it.url).name }) }
      val expected = if (SystemInfo.isWindows) contentRoots[SOURCE]!! - nameWithTrailingSpace else contentRoots[SOURCE]
      assertEquals(expected, folders)
    }
  }

  @Test
  fun `test excluded directories merge`() {
    val contentRoots = mutableMapOf(
      EXCLUDED to mutableListOf(".gradle", "build")
    )

    val projectModelInitial = buildProjectModel(contentRoots)
    contentRoots[EXCLUDED]!!.removeFirst()
    contentRoots[EXCLUDED]!!.add("newExclDir")
    val projectModelRefreshed = buildProjectModel(contentRoots)
    applyProjectModel(project, projectModelInitial, projectModelRefreshed)

    val modelsProvider = IdeModelsProviderImpl(project)
    val module = modelsProvider.findIdeModule("module")!!
    val folders = mutableListOf<String>()
    modelsProvider.getOrderEntries(module)
      .filterIsInstance<ModuleSourceOrderEntry>()
      .flatMap { it.rootModel.contentEntries.asIterable() }
      .forEach { contentEntry -> folders.addAll(contentEntry.excludeFolders.map { File(it.url).name }) }

    assertThat(folders).containsExactlyInAnyOrderElementsOf(listOf("build", "newExclDir"))
  }

  @Test
  fun `test library dependency with sources path added on subsequent refresh`() {
    val libBinPath = File(projectPath, "bin_path")
    val libSrcPath = File(projectPath, "source_path")
    val libDocPath = File(projectPath, "doc_path")

    FileUtil.createDirectory(libBinPath)
    FileUtil.createDirectory(libSrcPath)
    FileUtil.createDirectory(libDocPath)

    applyProjectModel(
      project,
      project {
        module {
          lib("lib1", level = LibraryLevel.MODULE) {
            roots(LibraryPathType.BINARY, libBinPath.absolutePath)
          }
        }
      },
      project {
        module {
          lib("lib1", level = LibraryLevel.MODULE) {
            roots(LibraryPathType.BINARY, libBinPath.absolutePath)
            roots(LibraryPathType.SOURCE, libSrcPath.absolutePath)
          }
        }
      },
      project {
        module {
          lib("lib1", level = LibraryLevel.MODULE) {
            roots(LibraryPathType.BINARY, libBinPath.absolutePath)
            roots(LibraryPathType.SOURCE, libSrcPath.absolutePath)
            roots(LibraryPathType.DOC, libDocPath.absolutePath)
          }
        }
      }
    )

    val modelsProvider = IdeModelsProviderImpl(project)
    val module = modelsProvider.findIdeModule("module")!!
    val dependencies = mutableMapOf<String?, Int>()
    for (entry in modelsProvider.getOrderEntries(module)) {
      if (entry is LibraryOrderEntry) {
        val name = entry.libraryName
        dependencies.merge(name, 1, Integer::sum)
        if ("Test_external_system_id: lib1" == name) {
          val classesUrls = entry.getRootUrls(OrderRootType.CLASSES)
          assertThat(classesUrls).hasSize(1)
          assertTrue(classesUrls.first().endsWith("bin_path"))
          val sourceUrls = entry.getRootUrls(OrderRootType.SOURCES)
          assertThat(sourceUrls).hasSize(1)
          assertTrue(sourceUrls.first().endsWith("source_path"))
          val docUrls = entry.getRootUrls(JavadocOrderRootType.getInstance())
          assertThat(docUrls).hasSize(1)
          assertTrue(docUrls.first().endsWith("doc_path"))
        }
        else {
          fail(null as String?)
        }
      }
    }
    assertThat(dependencies).containsExactly(entry("Test_external_system_id: lib1", 1))
  }

  @Test
  fun `test package prefix setup`() {
    createProjectSubDirectory(project, "src/main/java")
    applyProjectModel(
      project,
      project {
        module {
          contentRoot {
            folder(type = SOURCE, relativePath = "src/main/java", packagePrefix = "org.example")
          }
        }
      }
    )
    assertSourcePackagePrefix("module", "src/main/java", "org.example")
    applyProjectModel(
      project,
      project {
        module {
          contentRoot {
            folder(type = SOURCE, relativePath = "src/main/java", packagePrefix = "org.jetbrains")
          }
        }
      }
    )

    assertSourcePackagePrefix("module", "src/main/java", "org.jetbrains")
    applyProjectModel(
      project,
      project {
        module {
          contentRoot {
            folder(type = SOURCE, relativePath = "src/main/java", packagePrefix = "")
          }
        }
      }
    )
    assertSourcePackagePrefix("module", "src/main/java", "org.jetbrains")
  }

  @Test
  fun `test no content root in a module without content roots during a subsequent refresh`() {
    val contentRoot = "$projectPath/some/root"
    applyProjectModel(
      project,
      project {
        module {
          contentRoot(contentRoot)
        }
      }
    )
    ContentRootAssertions.assertContentRoots(project, "module", Path(contentRoot))
    applyProjectModel(
      project,
      project {
        module { }
      }
    )
    ContentRootAssertions.assertContentRoots(project, "module")
  }

  @Test
  fun `reimport updates the external SDK and preserves the user selection`() {
    ExternalProjectsManagerImpl.getInstance(project).setStoreExternally(true)
    val table = ProjectJdkTable.getInstance(project)
    val manager = ProjectRootManager.getInstance(project)
    fun addJdk(name: String) = table.createSdk(name, JavaSdk.getInstance()).also {
      runWriteActionAndWait { table.addJdk(it, testRootDisposable) }
    }
    val imported = addJdk("imported")
    val explicit = addJdk("explicit")
    val updated = addJdk("updated")
    fun importSdk(name: String) {
      val node = project { module("module") }.toDataNode()
      node.createChild(ProjectSdkData.KEY, ProjectSdkData(name))
      importData(node, project)
      timeoutRunBlocking { project.stateStore.save() }
    }

    val misc = Path(projectPath, ".idea", "misc.xml")
    val external = project.getExternalConfigurationDir().resolve("project/sdk.xml")
    importSdk(imported.name)
    assertEquals(imported, manager.projectSdk)
    assertThat(misc.readText()).doesNotContain("project-jdk-name")
    assertThat(external.readText()).contains(imported.name)

    runWriteActionAndWait { manager.projectSdk = explicit }
    importSdk(updated.name)
    assertEquals(explicit, manager.projectSdk)
    assertThat(misc.readText()).contains(explicit.name).doesNotContain(updated.name)
    assertThat(external.readText()).contains(updated.name)
    runWriteActionAndWait { manager.projectSdk = null }
    assertEquals(updated, manager.projectSdk)

    ExternalProjectsManagerImpl.getInstance(project).setStoreExternally(false)
    timeoutRunBlocking { project.stateStore.save() }
    assertEquals(updated, manager.projectSdk)
    assertThat(misc.readText()).contains(updated.name)
    assertThat(external).doesNotExist()
  }

  @Test
  fun `the imported SDK moves to the project when the storage flag goes off on disk`() {
    ExternalProjectsManagerImpl.getInstance(project).setStoreExternally(true)
    val table = ProjectJdkTable.getInstance(project)
    val sdk = table.createSdk("imported", JavaSdk.getInstance())
    runWriteActionAndWait { table.addJdk(sdk, testRootDisposable) }
    val node = project { module("module") }.toDataNode()
    node.createChild(ProjectSdkData.KEY, ProjectSdkData(sdk.name))
    importData(node, project)
    val misc = Path(projectPath, ".idea", "misc.xml")
    timeoutRunBlocking {
      project.stateStore.save()
      assertThat(misc.readText()).contains("ExternalStorageConfigurationManager").doesNotContain("project-jdk-name")

      edtWriteAction {
        VfsUtil.saveText(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(misc)!!, "<project version=\"4\" />")
      }
      StoreReloadManager.getInstance(project).reloadChangedStorageFiles()
      waitUntil("the imported SDK is still in the external storage") {
        readAction {
          project.workspaceModel.currentSnapshot.entities(ImportedProjectSdkEntity::class.java).none()
        }
      }
      project.stateStore.save()
    }
    assertEquals(sdk, ProjectRootManager.getInstance(project).projectSdk)
    assertThat(misc.readText()).contains("project-jdk-name=\"imported\"")
  }

  @Test
  fun `test project SDK configuration import`() {
    val myJdkName = "My JDK"
    val myJdkHome = IdeaTestUtil.requireRealJdkHome()

    val allowedRoots = mutableListOf<String>()
    allowedRoots.add(myJdkHome)
    allowedRoots.addAll(collectRootsInside(myJdkHome))
    VfsRootAccess.allowRootAccess(testRootDisposable, *allowedRoots.toTypedArray())

    runWriteActionAndWait {
      val jdkTable = ProjectJdkTable.getInstance(project)
      val oldJdk = jdkTable.findJdk(myJdkName)
      if (oldJdk != null) {
        jdkTable.removeJdk(oldJdk)
      }
      val jdkHomeDir = StandardFileSystems.local().refreshAndFindFileByPath(File(myJdkHome).absolutePath)!!
      val jdk = SdkConfigurationUtil.setupSdk(emptyArray(), jdkHomeDir, JavaSdk.getInstance(), true, null, myJdkName)
      assertNotNull(jdk, "Cannot create JDK for $myJdkHome")
      jdkTable.addJdk(jdk!!, project)
    }

    applyProjectModel(
      project,
      project {
        javaProject(
          compileOutputPath = "$projectPath/out",
          languageLevel = LanguageLevel.JDK_1_7,
          targetBytecodeVersion = "1.5",
          compilerArguments = listOf("--parameter1")
        )
        module("module") {
          javaModule(
            languageLevel = LanguageLevel.JDK_1_8,
            targetBytecodeVersion = "1.6",
            compilerArguments = listOf("--parameter2")
          )
        }
      }
    )

    val module = getModule("module")

    val languageLevelExtension = LanguageLevelProjectExtension.getInstance(project)
    assertEquals(LanguageLevel.JDK_1_7, languageLevelExtension.languageLevel)
    assertEquals(LanguageLevel.JDK_1_8, LanguageLevelUtil.getCustomLanguageLevel(module))
    val compilerConfiguration = CompilerConfiguration.getInstance(project)
    assertEquals("1.5", compilerConfiguration.projectBytecodeTarget)
    assertEquals("1.6", compilerConfiguration.getBytecodeTargetLevel(module))
    assertEquals(listOf("--parameter1"), compilerConfiguration.getAdditionalOptions())
    assertEquals(listOf("--parameter2"), compilerConfiguration.getAdditionalOptions(module))
  }

  private fun getModule(moduleName: String): com.intellij.openapi.module.Module {
    val moduleManager = ModuleManager.getInstance(project)
    val module = runReadAction {
      moduleManager.findModuleByName(moduleName)
    }
    assertNotNull(module, "Module $moduleName not found")
    return module!!
  }

  private fun assertSourcePackagePrefix(moduleName: String, sourcePath: String, packagePrefix: String) {
    assertSourcePackagePrefix(getModule(moduleName), sourcePath, packagePrefix)
  }

  private fun assertSourcePackagePrefix(module: com.intellij.openapi.module.Module, sourcePath: String, packagePrefix: String) {
    val rootManger = ModuleRootManager.getInstance(module)
    val sourceFolder = findSourceFolder(rootManger, sourcePath)
    assertNotNull(sourceFolder, "Source folder $sourcePath not found in module ${module.name}")
    assertEquals(packagePrefix, sourceFolder!!.packagePrefix)
  }

  private fun findSourceFolder(moduleRootManager: ModuleRootModel, sourcePath: String): SourceFolder? {
    val contentEntries = moduleRootManager.contentEntries
    val module = moduleRootManager.module
    val externalProjectPath = ExternalSystemApiUtil.getExternalProjectPath(module) ?: return null
    for (contentEntry in contentEntries) {
      for (sourceFolder in contentEntry.sourceFolders) {
        val folderPath = urlToPath(sourceFolder.url)
        val rootPath = urlToPath("$externalProjectPath/$sourcePath")
        if (folderPath == rootPath) return sourceFolder
      }
    }
    return null
  }

  private fun urlToPath(url: String): String {
    val path = VfsUtilCore.urlToPath(url)
    return FileUtil.toSystemIndependentName(path)
  }
}
private fun collectRootsInside(root: String): Collection<String> {
  val roots = SmartList<String>()
  roots.add(root)
  FileUtil.processFilesRecursively(File(root)) { file ->
    try {
      val path = file.canonicalPath
      if (!FileUtil.isAncestor(path, path, false)) {
        roots.add(path)
      }
    }
    catch (_: IOException) {
    }
    true
  }
  return roots
}
