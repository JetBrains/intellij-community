// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.rules

import com.intellij.facet.Facet
import com.intellij.facet.FacetConfiguration
import com.intellij.facet.FacetType
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModifiableModuleModel
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.projectRoots.SdkTypeId
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.impl.libraries.LibraryTableImplUtil
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.impl.VirtualFilePointerTracker
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.addApplicationLevelLibrary
import com.intellij.testFramework.addFacet
import com.intellij.testFramework.addLibraryToTable
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.addSourceFolder
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.common.testWorkspaceModelLeak
import com.intellij.testFramework.createModule
import com.intellij.testFramework.createSdk
import com.intellij.testFramework.modifySdk
import com.intellij.testFramework.removeLibraryOnDispose
import com.intellij.testFramework.removeModule
import com.intellij.testFramework.setUnloadedModules
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.rules.ExternalResource
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.nio.file.Path

open class ProjectModelRule : TestRule {
  val baseProjectDir: TempDirectory = TempDirectory()
  val disposableRule: DisposableRule = DisposableRule()
  protected var testClass: Class<*>? = null

  private var _project: Project? = null
  val project: Project
    get() = _project ?: error("Project is not initialized or has already been disposed")
  lateinit var projectRootDir: Path
  lateinit var filePointerTracker: VirtualFilePointerTracker

  private val projectResource = ProjectResource()

  inner class ProjectResource : ExternalResource() {
    public override fun before() {
      projectRootDir = baseProjectDir.root.toPath()
      _project = PlatformTestUtil.loadAndOpenProject(projectRootDir, disposableRule.disposable)
      filePointerTracker = VirtualFilePointerTracker()
    }

    public override fun after() {
      runAll(
        { testWorkspaceModelLeak(project, testClass) },
        { PlatformTestUtil.forceCloseProjectWithoutSaving(project) },
        { filePointerTracker.assertPointersAreDisposed() },
        { _project = null }
      )
    }
  }

  private val ruleChain = RuleChain(baseProjectDir, projectResource, disposableRule)

  override fun apply(base: Statement, description: Description): Statement {
    testClass = description.testClass
    return ruleChain.apply(base, description)
  }

  @JvmOverloads
  fun createModule(name: String = "module", moduleBaseDir: Path = projectRootDir): Module {
    return project.createModule(name, moduleBaseDir)
  }

  fun createModule(name: String, moduleModel: ModifiableModuleModel): Module {
    return moduleModel.newModule(generateImlPath(name), EmptyModuleType.EMPTY_MODULE).also {
      IndexingTestUtil.waitUntilIndexesAreReady(project)
    }
  }

  fun addSourceRoot(module: Module, relativePath: String, rootType: JpsModuleSourceRootType<*>): VirtualFile {
    val srcRoot = baseProjectDir.newVirtualDirectory("${module.name}/$relativePath")
    module.addSourceFolder(srcRoot, projectRootDir, rootType)
    return srcRoot
  }

  private fun generateImlPath(name: String, rootDir: Path = projectRootDir): Path {
    return rootDir.resolve("$name/$name.iml")
  }

  fun createSdk(name: String = "sdk", setup: (SdkModificator) -> Unit = {}): Sdk {
    return project.createSdk(name, setup)
  }

  fun modifySdk(sdk: Sdk, setup: (SdkModificator) -> Unit) {
    project.modifySdk(sdk, setup)
  }

  fun addSdk(name: String = "sdk", setup: (SdkModificator) -> Unit = {}): Sdk {
    return project.addSdk(name, disposableRule.disposable, setup)
  }

  fun addSdk(sdk: Sdk) {
    project.addSdk(sdk, disposableRule.disposable)
  }

  fun addProjectLevelLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
    return project.addProjectLevelLibrary(name, setup)
  }

  fun addModuleLevelLibrary(module: Module, name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
    return module.addModuleLevelLibrary(name, setup)
  }

  fun addLibrary(name: String, libraryTable: LibraryTable, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
    val library = project.addLibraryToTable(name, libraryTable, setup)
    if (libraryTable.tableLevel !in setOf(LibraryTableImplUtil.MODULE_LEVEL, LibraryTablesRegistrar.PROJECT_LEVEL)) {
      disposeOnTearDown(library)
    }
    return library
  }

  fun addApplicationLevelLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
    return project.addApplicationLevelLibrary(name, disposableRule.disposable, setup)
  }

  private fun disposeOnTearDown(library: LibraryEx) {
    removeLibraryOnDispose(library, disposableRule.disposable)
  }

  fun createLibraryAndDisposeOnTearDown(name: String, model: LibraryTable.ModifiableModel): LibraryEx {
    val library = model.createLibrary(name) as LibraryEx
    disposeOnTearDown(library)
    return library
  }

  fun renameLibrary(library: Library, newName: String) {
    modifyLibrary(library) {
      it.name = newName
    }
  }

  fun modifyLibrary(library: Library, action: (LibraryEx.ModifiableModelEx) -> Unit) {
    val model = library.modifiableModel as LibraryEx.ModifiableModelEx
    action(model)
    runWriteActionAndWait { model.commit() }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  fun renameModule(module: Module, newName: String) {
    val model = runReadAction { moduleManager.getModifiableModel() }
    model.renameModule(module, newName)
    runWriteActionAndWait { model.commit() }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  fun removeModule(module: Module) {
    project.removeModule(module)
  }

  fun setUnloadedModules(vararg moduleName: String) {
    project.setUnloadedModules(*moduleName)
  }

  fun <F: Facet<C>, C: FacetConfiguration> addFacet(module: Module, type: FacetType<F, C>, configuration: C = type.createDefaultConfiguration()): F {
    return module.addFacet(type, configuration)
  }

  fun removeFacet(facet: Facet<*>) {
    com.intellij.testFramework.removeFacet(facet)
  }

  protected fun setUp(methodName: String) {
    baseProjectDir.before(methodName)
    projectResource.before()
  }

  protected fun tearDown() {
    disposableRule.after()
    projectResource.after()
    baseProjectDir.after()
  }

  val sdkType: SdkTypeId
    get() = SimpleJavaSdkType.getInstance()

  val projectRootManager: ProjectRootManager
    get() = ProjectRootManager.getInstance(project)

  val moduleManager: ModuleManager
    get() = ModuleManager.getInstance(project)

  val projectLibraryTable: LibraryTable
    get() = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
}

class ProjectModelExtension : ProjectModelRule(), BeforeEachCallback, AfterEachCallback {
  override fun beforeEach(context: ExtensionContext) {
    testClass = context.testClass.orElse(null)
    setUp(context.displayName)
  }

  override fun afterEach(context: ExtensionContext) {
    tearDown()
  }
}

class ClassLevelProjectModelExtension : ProjectModelRule(), BeforeAllCallback, AfterAllCallback {
  override fun beforeAll(context: ExtensionContext) {
    testClass = context.testClass.orElse(null)
    setUp(context.displayName)
  }

  override fun afterAll(context: ExtensionContext) {
    tearDown()
  }
}