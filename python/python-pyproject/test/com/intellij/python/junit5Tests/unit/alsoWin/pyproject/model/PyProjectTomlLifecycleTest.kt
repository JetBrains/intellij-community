// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject.model

import com.intellij.facet.FacetType
import com.intellij.facet.mock.MockFacetType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.module.ModuleTypeManager
import com.intellij.openapi.module.UnknownModuleType
import com.intellij.openapi.module.impl.ModuleTypeManagerImpl
import com.intellij.openapi.project.modules
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.writeText
import com.intellij.platform.ImportNewProjectAttachProcessor
import com.intellij.platform.attachToProjectAsync
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.FacetEntityTypeId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.entities.SourceRootTypeId
import com.intellij.platform.workspace.jps.entities.modifyContentRootEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.python.junit5Tests.unit.alsoWin.pyproject.div
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.internal.MODEL_REBUILD
import com.intellij.python.pyproject.model.internal.platformBridge.toRebuildRequest
import com.intellij.python.pyproject.model.internal.workspaceBridge.PY_PROJECT_MODEL_OWNS_MODULES_KEY
import com.intellij.python.pyproject.model.internal.workspaceBridge.PY_PROJECT_MODEL_WRITES_MODULE_DEPENDENCIES_KEY
import com.intellij.python.pyproject.model.internal.workspaceBridge.pyProjectTomlEntity
import com.intellij.python.sdk.backend.PIP_MANAGER
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.pyInterpreterDependency
import com.intellij.python.sdk.backend.setPyInterpreterDependency
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.utils.vfs.createDirectory
import com.intellij.testFramework.utils.vfs.createFile
import com.intellij.util.io.createDirectories
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.pathString
import kotlin.time.Duration.Companion.seconds

/**
 * Tests for pyproject.toml module lifecycle: exclude/un-exclude behavior, module adoption,
 * facet preservation, and dependency updates.
 */
internal abstract class PyProjectTomlLifecycleTest {

  companion object {
    private val log = fileLogger()
    private val disposableFixture = disposableFixture()

    @JvmStatic
    @BeforeAll
    fun beforeAll() {
      @Suppress("MISSING_DEPENDENCY_SUPERCLASS_IN_TYPE_ARGUMENT")
      FacetType.EP_NAME.point.registerExtension(MockFacetType(), disposableFixture.get())
    }
  }

  private val f by pyProjectTomlSyncFixture()


  @Test
  fun `attach workspace`(@TempDir workspace2Parent: Path, @TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {

    val projectRebuiltTimesCounter = AtomicInteger()
    val projectRebuiltTwoTimes = CompletableDeferred<Unit>()
    f.project.messageBus.connect(f.project)
      .subscribe(MODEL_REBUILD,
                 ModelRebuiltListener {
                   if (projectRebuiltTimesCounter.incrementAndGet() == 2) { // <-- Wait for 2 rebuilds: initial and after new proj attached
                     projectRebuiltTwoTimes.complete(Unit)
                   }
                 })

    val workspace1Members = edtWriteAction {
      f.root.convertDirToUvWorkspace("workspace1")
    }
    f.reloadProject() // <-- Reload 1
    val (workspace2, workspace2Members) = edtWriteAction {
      val workspace2 =
        VirtualFileManager.getInstance().refreshAndFindFileByNioPath(workspace2Parent.resolve("workspace2").createDirectories())!!
      val workspace2Members = workspace2.convertDirToUvWorkspace()
      Pair(workspace2, workspace2Members)
    }
    val scope = f.project.service<MyService>().scope

    // To be unlocked when WSM updated with new module
    val wsmTrackedDef = CompletableDeferred<Unit>()
    val tracker = scope.launch(start = CoroutineStart.UNDISPATCHED) {
      f.project.workspaceModel.eventLog.mapNotNull { it.toRebuildRequest(f.root.toNioPath()) }.collect {
        scope.launch {
          // Project rebuild doesn't work in tests, so we listen for WSM and update it explicitly
          f.reloadProject() // <-- Reload 2
          wsmTrackedDef.complete(Unit)
        }
      }
    }
    try {
      val moduleAttachedDef = CompletableDeferred<Unit>()
      val workspace2Nio = workspace2.toNioPath()
      // The test classpath registers no `ProjectAttachProcessor`, so pass the one PyCharm uses for a directory without `.idea`.
      // That processor creates the module with the default module type. PyCharm makes it a Python module, and the sync adopts it.
      ApplicationManager.getApplication().replaceService(ModuleTypeManager::class.java, PythonDefaultModuleTypeManager(), disposable)
      val attached = attachToProjectAsync(f.project, workspace2Nio, processor = ImportNewProjectAttachProcessor(),
                                          callback = { _, _ -> moduleAttachedDef.complete(Unit) })
      assertThat(attached).describedAs("attach $workspace2Nio").isTrue()
      log.info("Waiting for the module attach callback")
      moduleAttachedDef.await()
      log.info("Waiting for the WSM update")
      wsmTrackedDef.await()
      log.info("Waiting for project rebuild")
      withTimeout(7.seconds) {
        projectRebuiltTwoTimes.await()
      }
      val root = f.root.toNioPath()

      val expectedStruct = buildList {
        add(ExpectedModule("workspace1", contentRoot = "."))
        for (member in workspace1Members) {
          add(ExpectedModule(member, contentRoot = member))
        }
        add(ExpectedModule("workspace2", contentRoot = root.relativize(workspace2Nio).pathString))
        for (member in workspace2Members) {
          add(ExpectedModule(member, contentRoot = root.relativize(workspace2Nio.resolve(member)).pathString))
        }
      }.toTypedArray()

      f.assertProjectStructure(*expectedStruct)
    }
    finally {
      tracker.cancelAndJoin()
    }
  }

  /**
   * Makes a Python module the default, as `PythonModuleTypeManager` of PyCharm does.
   * The Python module type of PyCharm is not on the test classpath, and only the id of the type goes into the module.
   */
  private class PythonDefaultModuleTypeManager : ModuleTypeManagerImpl() {
    override fun getDefaultModuleType(): ModuleType<*> = UnknownModuleType(PYTHON, ModuleType.EMPTY)
  }

  /**
   * pyproject.toml inside an excluded folder should not create a module.
   * When the folder is un-excluded, the module should appear on the next reload.
   */
  @Test
  fun `excluded folder pyproject is ignored and restored on un-exclude`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("sub").writePyprojectTomlWithProject("child")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("child", contentRoot = "sub"), ExpectedModule("root", contentRoot = "."))

    // Exclude the sub directory on the root module's content root
    val virtualFileUrlManager = f.project.workspaceModel.getVirtualFileUrlManager()
    val subUrl = f.root.findChild("sub")!!.toNioPath().toVirtualFileUrl(virtualFileUrlManager)
    f.project.workspaceModel.update("exclude sub") { storage ->
      val rootModule = storage.entities<ModuleEntity>().first { it.name == "root" }
      val contentRoot = rootModule.contentRoots.first()
      storage.modifyContentRootEntity(contentRoot) {
        excludedUrls = excludedUrls + ExcludeUrlEntity(subUrl, this.entitySource)
      }
    }

    // Reload — child module should be removed (pyproject.toml is inside excluded folder). Outside PyCharm the module stays,
    // and only the pyproject.toml data goes. The clash check then moves the exclude of `sub` from the root to the child.
    f.reloadProject()
    if (f.mode == ModuleSyncMode.KEEPING) {
      f.assertKeptChild(sourceRoots = emptyList<String>(), excludedFolders = listOf("sub"))
      assertThat(f.excludeNames("root")).describedAs("Module 'root' excluded folders").isEmpty()
    }
    else {
      f.assertProjectStructure(ExpectedModule("root", contentRoot = ".", excludedFolders = listOf("sub")))
    }

    // Un-exclude by removing the ExcludeUrlEntity
    f.project.workspaceModel.update("un-exclude sub") { storage ->
      val rootModule = storage.entities<ModuleEntity>().first { it.name == "root" }
      val contentRoot = rootModule.contentRoots.first()
      storage.modifyContentRootEntity(contentRoot) {
        excludedUrls = excludedUrls.filterNot { it.url == subUrl }
      }
    }

    // Reload — child module should reappear
    f.reloadProject()
    // Use basic name check instead of assertModuleNames — the file index may not immediately
    // recognize a content root that was just un-excluded and re-created.
    val moduleNames = f.project.modules.map { it.name }
      .filter { it != BYSTANDER_JAVA && it != BYSTANDER_PYTHON }.sorted()
    assertThat(moduleNames).containsExactly("child", "root")
  }

  /** A pyproject.toml below a source root of a module, such as its test data, creates no module. */
  @Test
  fun `pyproject below a source root is ignored`(): Unit = timeoutRunBlocking(30.seconds) {
    val testsDir = f.addNonPyprojectModule("tests_module", "tests_module", JAVA)
    val testData = edtWriteAction {
      testsDir.createDirectory("testData").also { it.createDirectory("sample").writePyprojectTomlWithProject("sample") }
    }
    val testDataUrl = testData.toNioPath().toVirtualFileUrl(f.project.workspaceModel.getVirtualFileUrlManager())
    f.project.workspaceModel.update("mark testData as a test resource root") { storage ->
      val contentRoot = storage.entities<ModuleEntity>().single { it.name == "tests_module" }.contentRoots.single()
      storage.modifyContentRootEntity(contentRoot) {
        sourceRoots = sourceRoots + SourceRootEntity(testDataUrl, SourceRootTypeId("java-test-resource"), this.entitySource)
      }
    }

    f.reloadProject()

    val moduleNames = f.project.modules.map { it.name }.filter { it != BYSTANDER_JAVA && it != BYSTANDER_PYTHON }
    assertThat(moduleNames)
      .describedAs("a pyproject.toml below a source root must create no module")
      .containsExactly("tests_module")
  }

  /**
   * When a non-pyproject Python module exists and a pyproject.toml is added at the same location
   * with the same name, the module should be adopted and become pyproject-based.
   * The module name stays "lib" throughout — no suffix, no rename. Pre-existing exclude and
   * source roots must survive adoption with consistent pyproject entity sources (PY-87499).
   */
  @Test
  fun `non-pyproject Python module adopted by pyproject sync`(): Unit = timeoutRunBlocking(30.seconds) {
    val libDir = f.addNonPyprojectModule("lib", "lib")

    // Add exclude and source roots to the pre-existing module before adoption
    val virtualFileUrlManager = f.project.workspaceModel.getVirtualFileUrlManager()
    val nodeModulesDir = edtWriteAction { libDir.createDirectory("node_modules") }
    val srcDir = edtWriteAction { libDir.createDirectory("src") }
    f.project.workspaceModel.update("add exclude and source root") { storage ->
      val libModule = storage.resolve(ModuleId("lib"))!!
      val contentRoot = libModule.contentRoots.first()
      storage.modifyContentRootEntity(contentRoot) {
        excludedUrls = excludedUrls + ExcludeUrlEntity(
          nodeModulesDir.toNioPath().toVirtualFileUrl(virtualFileUrlManager), this.entitySource)
        sourceRoots = sourceRoots + SourceRootEntity(
          srcDir.toNioPath().toVirtualFileUrl(virtualFileUrlManager), SourceRootTypeId("java-source"), this.entitySource)
      }
    }

    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      libDir.writePyprojectTomlWithProject("lib")
    }

    f.reloadProject()
    // assertModuleNames verifies entity source consistency on all children (PY-87499)
    f.assertProjectStructure(
      ExpectedModule("lib", contentRoot = "lib", sourceRoots = listOf("lib" / "src"), excludedFolders = listOf("lib" / "node_modules")),
      ExpectedModule("root", contentRoot = "."),
    )
  }

  /**
   * Verifies that facets are preserved when a non-pyproject Python module is adopted by pyproject sync
   * and when an existing pyproject module is renamed.
   */
  @Test
  fun `facets preserved on module adoption and rename`(): Unit = timeoutRunBlocking(30.seconds) {
    val libDir = f.addNonPyprojectModule("lib", "lib") {
      moduleSettings = listOf(FacetEntity("TestFacet", FacetEntityTypeId("MockFacetId"), entitySource))
    }

    // Create pyproject.toml at same location (adopts "lib") + another module "app"
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      libDir.writePyprojectTomlWithProject("lib")
      f.root.createDirectory("app").writePyprojectTomlWithProject("old-app")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("lib", contentRoot = "lib"),
      ExpectedModule("old-app", contentRoot = "app"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Verify facet survived adoption
    val snapshot1 = f.project.workspaceModel.currentSnapshot
    val libFacets1 = snapshot1.resolve(ModuleId("lib"))!!.facets
    assertThat(libFacets1).describedAs("Facet must survive module adoption").hasSize(1)
    assertThat(libFacets1.first().name).isEqualTo("TestFacet")

    // Add a facet to "old-app" to test rename preservation
    f.project.workspaceModel.update("add facet to old-app") { storage ->
      val appModule = storage.resolve(ModuleId("old-app"))!!
      storage.modifyModuleEntity(appModule) {
        moduleSettings = listOf(FacetEntity("AppFacet", FacetEntityTypeId("MockFacetId"), appModule.entitySource))
      }
    }

    // Rename "old-app" to "new-app" via pyproject.toml. Outside PyCharm the model renames no module.
    edtWriteAction {
      f.root.findChild("app")!!.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"new-app\"")
    }
    val appName = if (f.mode == ModuleSyncMode.KEEPING) "old-app" else "new-app"

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("lib", contentRoot = "lib"),
      ExpectedModule(appName, contentRoot = "app"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Verify facets survived rename
    val snapshot2 = f.project.workspaceModel.currentSnapshot
    val libFacets2 = snapshot2.resolve(ModuleId("lib"))!!.facets
    assertThat(libFacets2).describedAs("Facet must survive after second sync").hasSize(1)
    assertThat(libFacets2.first().name).isEqualTo("TestFacet")

    val appFacets = snapshot2.resolve(ModuleId(appName))!!.facets
    assertThat(appFacets).describedAs("Facet must survive module rename").hasSize(1)
    assertThat(appFacets.first().name).isEqualTo("AppFacet")
  }

  /**
   * Verifies that inter-module dependencies are updated when pyproject.toml dependency declarations change.
   * Initial sync: A depends on B. After editing both pyproject.toml files to reverse the dependency (B->A),
   * a re-sync should reflect the new dependency direction. Also verifies that a user-configured SDK
   * is preserved across the dependency update.
   */
  @Test
  fun `dependencies updated when pyproject dependency direction reverses`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(30.seconds) {
    // The write of the module dependencies replaces the dependency list, and that must keep the interpreter entry.
    Registry.get(PY_PROJECT_MODEL_WRITES_MODULE_DEPENDENCIES_KEY).setValue(true, disposable)
    val aDir = edtWriteAction { f.root.createDirectory("a") }
    val bDir = edtWriteAction { f.root.createDirectory("b") }
    val bUri = bDir.toNioPath().toUri()
    val aUri = aDir.toNioPath().toUri()

    // Initial sync: A depends on B
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      aDir.createFile(PY_PROJECT_TOML).writeText("[project]\nname = \"A\"\ndependencies = [\"B @ $bUri\"]")
      bDir.writePyprojectTomlWithProject("B")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("A", contentRoot = "a", deps = listOf("B")),
      ExpectedModule("B", contentRoot = "b"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Simulate user configuring an interpreter on module A: the interpreter library entry names it
    val interpreterName = PyInterpreterLibraryName.of(
      f.root.toNioPath(),
      PythonInterpreterKey(aDir.toNioPath(), PyInterpreterRef(PyInterpreterRef.Mode.Native, PIP_MANAGER, PyEnvRef(".venv"))),
    )
    f.project.workspaceModel.update("set the interpreter") { storage ->
      val moduleA = storage.resolve(ModuleId("A"))!!
      storage.modifyModuleEntity(moduleA) {
        dependencies.setPyInterpreterDependency(interpreterName)
      }
    }

    // Reverse: B depends on A, A has no deps
    edtWriteAction {
      aDir.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"A\"")
      bDir.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"B\"\ndependencies = [\"A @ $aUri\"]")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("A", contentRoot = "a"),
      ExpectedModule("B", contentRoot = "b", deps = listOf("A")),
      ExpectedModule("root", contentRoot = "."),
    )

    // Verify the interpreter is preserved on module A
    val moduleA2 = f.project.workspaceModel.currentSnapshot.resolve(ModuleId("A"))!!
    assertThat(moduleA2.dependencies.pyInterpreterDependency?.library?.name)
      .describedAs("the interpreter library entry should be preserved across dependency update")
      .isEqualTo(interpreterName.toString())
  }

  /**
   * When a module is removed during sync, its source roots and excluded folders
   * that still physically exist on disk must be relocated to the parent module.
   */
  @Test
  fun `source roots and excluded folders relocated to parent on module deletion`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("sub").writePyprojectTomlWithProject("child")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("child", contentRoot = "sub"), ExpectedModule("root", contentRoot = "."))

    // Create physical directories for a source root and an excluded folder inside the child module.
    // The sync already marks `sub/src` as a source root of the child module (PY-89039), so the source root below is a
    // second entity for the same url. `addRelocatedRoots` must send that url to the parent module once.
    val virtualFileUrlManager = f.project.workspaceModel.getVirtualFileUrlManager()
    val subUrl = f.root.findChild("sub")!!.toNioPath().toVirtualFileUrl(virtualFileUrlManager)
    val srcDir = edtWriteAction { f.root.findChild("sub")!!.createDirectory("src") }
    val cacheDir = edtWriteAction { f.root.findChild("sub")!!.createDirectory("__pycache__") }

    f.project.workspaceModel.update("add source root, exclude, and self-exclude on child module") { storage ->
      val childModule = storage.entities<ModuleEntity>().first { it.name == "child" }
      val contentRoot = childModule.contentRoots.first()
      storage.modifyContentRootEntity(contentRoot) {
        sourceRoots = sourceRoots + SourceRootEntity(
          srcDir.toNioPath().toVirtualFileUrl(virtualFileUrlManager), SourceRootTypeId("java-source"), this.entitySource)
        excludedUrls = excludedUrls + listOf(
          ExcludeUrlEntity(cacheDir.toNioPath().toVirtualFileUrl(virtualFileUrlManager), this.entitySource),
          ExcludeUrlEntity(subUrl, this.entitySource),
        )
      }
    }

    // Reload — the excluded content root makes the FS walker skip sub/, so child becomes an orphan
    f.reloadProject()

    if (f.mode == ModuleSyncMode.KEEPING) {
      // Outside PyCharm the child module stays with its own excludes, and loses the source root `sub/src` that the
      // model added. The user's root of the same url goes with it. The child excludes its own root, so no file index
      // check applies.
      f.assertKeptChild(sourceRoots = emptyList<String>(), excludedFolders = listOf("sub", "sub" / "__pycache__"))
      return@timeoutRunBlocking
    }
    // The child module should be gone, and root should have inherited:
    // - source root: sub/src
    // - excluded folders: sub and sub/__pycache__
    f.assertProjectStructure(ExpectedModule(
      "root", contentRoot = ".",
      sourceRoots = listOf("sub" / "src"),
      excludedFolders = listOf("sub", "sub" / "__pycache__"),
    ))
  }

  /**
   * Source roots and excluded folders pointing to directories that no longer exist on disk
   * must NOT be relocated to the parent module when the child module is deleted.
   */
  @Test
  fun `non-existing source roots and excludes are not relocated on module deletion`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("sub").writePyprojectTomlWithProject("child")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("child", contentRoot = "sub"), ExpectedModule("root", contentRoot = "."))

    val virtualFileUrlManager = f.project.workspaceModel.getVirtualFileUrlManager()
    val subUrl = f.root.findChild("sub")!!.toNioPath().toVirtualFileUrl(virtualFileUrlManager)
    // Create directories, capture their URLs, then delete them
    val vanishedSrc = edtWriteAction { f.root.findChild("sub")!!.createDirectory("vanished_src") }
    val vanishedCache = edtWriteAction { f.root.findChild("sub")!!.createDirectory("vanished_cache") }
    val vanishedSrcUrl = vanishedSrc.toNioPath().toVirtualFileUrl(virtualFileUrlManager)
    val vanishedCacheUrl = vanishedCache.toNioPath().toVirtualFileUrl(virtualFileUrlManager)
    edtWriteAction {
      vanishedSrc.delete(this)
      vanishedCache.delete(this)
    }

    f.project.workspaceModel.update("add stale roots and self-exclude on child module") { storage ->
      val childModule = storage.entities<ModuleEntity>().first { it.name == "child" }
      val contentRoot = childModule.contentRoots.first()
      storage.modifyContentRootEntity(contentRoot) {
        sourceRoots = sourceRoots + SourceRootEntity(vanishedSrcUrl, SourceRootTypeId("java-source"), this.entitySource)
        excludedUrls = excludedUrls + listOf(
          ExcludeUrlEntity(vanishedCacheUrl, this.entitySource),
          ExcludeUrlEntity(subUrl, this.entitySource),
        )
      }
    }

    f.reloadProject()

    if (f.mode == ModuleSyncMode.KEEPING) {
      // Outside PyCharm the child module stays with the roots of the user, and loses the source root that the model added.
      // The child excludes its own root, so no file index check applies.
      f.assertKeptChild(sourceRoots = listOf("sub" / "vanished_src"), excludedFolders = listOf("sub" / "vanished_cache", "sub"))
      return@timeoutRunBlocking
    }
    // Only "sub" exclusion should be relocated (it exists); vanished roots should be dropped
    f.assertProjectStructure(ExpectedModule("root", contentRoot = ".", excludedFolders = listOf("sub")))
  }
}

/** Asserts that the module "child" stays outside PyCharm, without its pyproject.toml data and with these roots. */
private fun PyProjectTomlSyncTestFixture.assertKeptChild(sourceRoots: List<String>, excludedFolders: List<String>) {
  val child = project.workspaceModel.currentSnapshot.resolve(ModuleId("child"))
  assertThat(child).describedAs("Module 'child' must stay").isNotNull
  assertThat(child!!.pyProjectTomlEntity).describedAs("Module 'child' must lose its pyProjectTomlEntity").isNull()
  assertThat(sourceRootNames("child")).describedAs("Module 'child' source roots").containsExactlyInAnyOrderElementsOf(sourceRoots)
  assertThat(excludeNames("child")).describedAs("Module 'child' excluded folders").containsExactlyInAnyOrderElementsOf(excludedFolders)
}

@TestApplication
@RegistryKeyAppLevel(key = PY_PROJECT_MODEL_OWNS_MODULES_KEY, value = "true")
internal class PyProjectTomlLifecycleOwningTest : PyProjectTomlLifecycleTest()

@TestApplication
@RegistryKeyAppLevel(key = PY_PROJECT_MODEL_OWNS_MODULES_KEY, value = "false")
internal class PyProjectTomlLifecycleKeepingTest : PyProjectTomlLifecycleTest()

@Service(Service.Level.PROJECT)
private class MyService(val scope: CoroutineScope)
