// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts

import com.intellij.java.workspace.entities.ArtifactEntity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.packaging.artifacts.Artifact
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.packaging.artifacts.ArtifactType
import com.intellij.packaging.artifacts.ModifiableArtifactModel
import com.intellij.packaging.elements.CompositePackagingElement
import com.intellij.packaging.elements.PackagingElement
import com.intellij.packaging.elements.PackagingElementResolvingContext
import com.intellij.packaging.impl.artifacts.PlainArtifactType
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.pom.java.LanguageLevel
import com.intellij.project.IntelliJProjectConfiguration
import com.intellij.project.stateStore
import com.intellij.testFramework.HeavyTestHelper
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.runAllSuspend
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.refreshVfs
import org.jetbrains.annotations.TestOnly
import java.io.IOException

/**
 * Creates an [ArtifactsTestFixture] over the project of [projectFixture].
 * The JUnit 6 replacement of [ArtifactsTestCase], [PackagingElementsTestCase] and [PackagingValidationTestCase].
 *
 * Give the opened project fixture as a static field, so that the tests of a class share the project:
 * `projectFixture(tempPathFixture(), OpenProjectTask.build(), true)`.
 * With [setupModule], each test gets a new main module, as [PackagingValidationTestCase] does.
 */
@TestOnly
@JvmOverloads
fun artifactsTestFixture(projectFixture: TestFixture<Project>, setupModule: Boolean = false): TestFixture<ArtifactsTestFixture> =
  testFixture("artifacts") {
    val project = projectFixture.init()
    val fixture = ArtifactsTestFixture(project)
    fixture.setUp(setupModule)
    initialized(fixture) {
      fixture.tearDown()
    }
  }

/**
 * The artifacts of a heavy project, as [ArtifactsTestCase] and [PackagingElementsTestCase] give them.
 *
 * The project has the language level 1.6, and the mock JDK 1.7 for each module that [addModule] creates.
 * A test can share the project with the other tests of its class. After each test, the fixture removes the artifacts,
 * the project libraries, the modules, and the files in the project directory that the test created.
 *
 * The members run on the test thread. A member moves to the EDT only for a write action.
 * A call of [ArtifactManager] that reads the artifacts needs a read action.
 */
@TestOnly
class ArtifactsTestFixture internal constructor(val project: Project) {
  /**
   * The disposable of the test. The fixture disposes it after the test.
   */
  val testRootDisposable: Disposable = Disposer.newDisposable("ArtifactsTestFixture")

  private val jdk: Sdk = IdeaTestUtil.getMockJdk17()
  private var mainModule: Module? = null
  private lateinit var initialModules: Set<Module>
  private lateinit var initialFiles: Set<String>

  /**
   * The main module of the test. Only a fixture with `setupModule` has it.
   */
  val module: Module
    get() = mainModule ?: error("The fixture has no main module. Create it with setupModule = true.")

  val artifactManager: ArtifactManager
    get() = ArtifactManager.getInstance(project)

  val context: PackagingElementResolvingContext
    get() = artifactManager.resolvingContext

  val projectBasePath: String
    get() = project.basePath!!

  val projectBaseDir: VirtualFile
    get() = HeavyTestHelper.getOrCreateProjectBaseDir(project)

  internal suspend fun setUp(setupModule: Boolean) {
    IdeaTestUtil.setProjectLanguageLevel(project, LanguageLevel.JDK_1_6)
    edtWriteAction {
      ProjectJdkTable.getInstance().addJdk(jdk, testRootDisposable)
    }
    initialModules = ModuleManager.getInstance(project).modules.toSet()
    initialFiles = projectBaseDir.children.mapTo(HashSet()) { it.name }
    if (setupModule) {
      val module = edtWriteAction {
        ModuleManager.getInstance(project).newModule(project.stateStore.projectBasePath.resolve("${project.name}.iml"),
                                                     JavaModuleType.getModuleType().id)
      }
      ModuleRootModificationUtil.setModuleSdk(module, jdk)
      mainModule = module
    }
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
  }

  internal suspend fun tearDown() {
    runAllSuspend(
      { removeArtifacts() },
      { removeProjectLibraries() },
      { removeModules() },
      { removeFiles() },
      { edtWriteAction { Disposer.dispose(testRootDisposable) } },
    )
  }

  private suspend fun removeArtifacts() {
    edtWriteAction {
      WorkspaceModel.getInstance(project).updateProjectModel("Remove the test artifacts") { storage ->
        for (artifact in storage.entities(ArtifactEntity::class.java).toList()) {
          storage.removeEntity(artifact)
        }
      }
    }
  }

  private suspend fun removeProjectLibraries() {
    edtWriteAction {
      val table = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
      for (library in table.libraries) {
        table.removeLibrary(library)
      }
    }
  }

  private suspend fun removeModules() {
    edtWriteAction {
      val model = ModuleManager.getInstance(project).getModifiableModel()
      for (module in model.modules) {
        if (module !in initialModules) {
          model.disposeModule(module)
        }
      }
      model.commit()
    }
  }

  private suspend fun removeFiles() {
    val baseDir = projectBaseDir
    baseDir.toNioPath().refreshVfs()
    edtWriteAction {
      for (child in baseDir.children) {
        if (child.name !in initialFiles && child.name != ".idea") {
          child.delete(this)
        }
      }
    }
  }

  fun addArtifact(name: String): Artifact = addArtifact(name, null as CompositePackagingElement<*>?)

  fun addArtifact(name: String, root: CompositePackagingElement<*>?): Artifact =
    addArtifact(name, PlainArtifactType.getInstance(), root)

  fun addArtifact(name: String, type: ArtifactType, root: CompositePackagingElement<*>?): Artifact =
    WriteAction.computeAndWait<Artifact, RuntimeException> { artifactManager.addArtifact(name, type, root) }

  /** Adds the artifact `a`. */
  fun addArtifact(builder: TestPackagingElementBuilder): Artifact = addArtifact("a", builder)

  fun addArtifact(name: String, builder: TestPackagingElementBuilder): Artifact = addArtifact(name, builder.build())

  fun deleteArtifact(artifact: Artifact) {
    val model = artifactManager.createModifiableModel()
    model.removeArtifact(artifact)
    commitModel(model)
  }

  fun rename(artifact: Artifact, newName: String): Artifact {
    val model = artifactManager.createModifiableModel()
    model.getOrCreateModifiableArtifact(artifact).name = newName
    commitModel(model)
    return artifact
  }

  /**
   * Creates a Java module with the file `<project dir>/<moduleName>.iml`, the mock JDK 1.7 and an optional source root.
   * The fixture removes it after the test.
   */
  fun addModule(moduleName: String, sourceRoot: VirtualFile?): Module {
    val module = WriteAction.computeAndWait<Module, RuntimeException> {
      val module = ModuleManager.getInstance(project).newModule(project.stateStore.projectBasePath.resolve("$moduleName.iml"),
                                                                JavaModuleType.getModuleType().id)
      if (sourceRoot != null) {
        PsiTestUtil.addSourceContentToRoots(module, sourceRoot)
      }
      ModuleRootModificationUtil.setModuleSdk(module, jdk)
      module
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return module
  }

  fun root(): TestPackagingElementBuilder = TestPackagingElementBuilder.root(project)

  fun archive(name: String): TestPackagingElementBuilder = TestPackagingElementBuilder.archive(project, name)

  /** Creates an empty file under the project directory. */
  fun createFile(path: String): VirtualFile = createFile(path, "")

  fun createFile(path: String, text: String): VirtualFile = VfsTestUtil.createFile(projectBaseDir, path, text)

  fun createDir(path: String): VirtualFile = VfsTestUtil.createDir(projectBaseDir, path)

  /**
   * Creates a project library with the class roots [jars]. When [module] is not null, it depends on the library.
   */
  fun addProjectLibrary(module: Module?, name: String, vararg jars: VirtualFile): Library =
    addProjectLibrary(module, name, DependencyScope.COMPILE, *jars)

  fun addProjectLibrary(module: Module?, name: String, scope: DependencyScope, vararg jars: VirtualFile): Library =
    WriteAction.computeAndWait<Library, RuntimeException> {
      val library = LibraryTablesRegistrar.getInstance().getLibraryTable(project).createLibrary(name)
      val libraryModel = library.modifiableModel
      for (jar in jars) {
        libraryModel.addRoot(jar, OrderRootType.CLASSES)
      }
      libraryModel.commit()
      if (module != null) {
        ModuleRootModificationUtil.addDependency(module, library, scope, false)
      }
      library
    }

  /**
   * Adds the artifact `artifact` with [root], and validates [root] as an artifact of [artifactType].
   */
  fun validate(root: CompositePackagingElement<*>, artifactType: ArtifactType): TestArtifactProblemsHolder {
    val problemsHolder = TestArtifactProblemsHolder(project)
    val artifact = addArtifact("artifact", artifactType, root)
    runReadActionBlocking { artifactType.checkRootElement(root, artifact, problemsHolder) }
    return problemsHolder
  }

  companion object {
    @JvmStatic
    fun commitModel(model: ModifiableArtifactModel) {
      WriteAction.runAndWait<RuntimeException> { model.commit() }
    }

    @JvmStatic
    fun renameFile(file: VirtualFile, newName: String) {
      try {
        WriteAction.runAndWait<IOException> { file.rename(ArtifactsTestFixture::class.java, newName) }
      }
      catch (e: IOException) {
        throw RuntimeException(e)
      }
    }

    @JvmStatic
    fun assertLayout(artifact: Artifact, expected: String) {
      assertLayout(artifact.rootElement, expected)
    }

    @JvmStatic
    fun assertLayout(element: PackagingElement<*>, expected: String) {
      ArtifactsTestUtil.assertLayout(element, expected)
    }

    @JvmStatic
    fun getFastUtilJar(): VirtualFile =
      IntelliJProjectConfiguration.getVirtualFile(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.fastutil", "fastutil-min"))

    @JvmStatic
    fun getLocalJarPath(jarEntry: VirtualFile): String =
      @Suppress("SplitModeApiUsage")
      VfsUtil.getLocalFile(jarEntry).path

    @JvmStatic
    fun addModuleLibrary(module: Module, jar: VirtualFile) {
      ModuleRootModificationUtil.addModuleLibrary(module, jar.url)
      IndexingTestUtil.waitUntilIndexesAreReady(module.project)
    }

    @JvmStatic
    fun addModuleDependency(module: Module, dependency: Module) {
      ModuleRootModificationUtil.addDependency(module, dependency)
      IndexingTestUtil.waitUntilIndexesAreReady(module.project)
    }
  }
}
