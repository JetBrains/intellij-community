// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ProjectModelTestUtil")

package com.intellij.testFramework

import com.intellij.facet.Facet
import com.intellij.facet.FacetConfiguration
import com.intellij.facet.FacetManager
import com.intellij.facet.FacetType
import com.intellij.facet.impl.FacetUtil
import com.intellij.ide.impl.runUnderModalProgressIfIsEdt
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModifiableModuleModel
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.project.stateStore
import com.intellij.util.io.jarFile
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Creates a module of the [EmptyModuleType] type with the `<moduleBaseDir>/<name>/<name>.iml` file.
 * The default [moduleBaseDir] is the base directory of the project.
 */
@TestOnly
fun Project.createModule(name: String = "module", moduleBaseDir: Path = stateStore.projectBasePath): Module {
  val imlFile = moduleBaseDir.resolve("$name/$name.iml")
  val manager = ModuleManager.getInstance(this)
  return runWriteActionAndWait {
    manager.newModule(imlFile, EmptyModuleType.EMPTY_MODULE)
  }.also {
    IndexingTestUtil.waitUntilIndexesAreReady(this)
  }
}

/**
 * Creates a module of the [EmptyModuleType] type with the `<project base dir>/<name>/<name>.iml` file in [moduleModel].
 * The module is in the project only after the commit of [moduleModel].
 */
@TestOnly
fun Project.createModule(name: String, moduleModel: ModifiableModuleModel): Module {
  return moduleModel.newModule(stateStore.projectBasePath.resolve("$name/$name.iml"), EmptyModuleType.EMPTY_MODULE).also {
    IndexingTestUtil.waitUntilIndexesAreReady(this)
  }
}

/**
 * Renames [module] to [newName] and commits the module model in a write action.
 */
@TestOnly
fun Project.renameModule(module: Module, newName: String) {
  val model = runReadAction { ModuleManager.getInstance(this).getModifiableModel() }
  model.renameModule(module, newName)
  runWriteActionAndWait { model.commit() }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Disposes [module] in a write action.
 */
@TestOnly
fun Project.removeModule(module: Module) {
  runWriteActionAndWait { ModuleManager.getInstance(this).disposeModule(module) }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Creates the `<project base dir>/<module name>/<relativePath>` directory and adds it as a source root of [rootType].
 * The `<project base dir>/<module name>` directory becomes the content root, if the module does not have it yet.
 */
@TestOnly
fun Module.addSourceRoot(relativePath: String, rootType: JpsModuleSourceRootType<*>): VirtualFile {
  val projectDir = project.stateStore.projectBasePath
  val srcRoot = projectDir.newVirtualDirectory("$name/$relativePath")
  addSourceFolder(srcRoot, projectDir, rootType)
  return srcRoot
}

/**
 * Adds [srcRoot] as a source root of [rootType] to the `<projectDir>/<module name>` content root, and creates the content root if needed.
 */
@TestOnly
internal fun Module.addSourceFolder(srcRoot: VirtualFile, projectDir: Path, rootType: JpsModuleSourceRootType<*>) {
  ModuleRootModificationUtil.updateModel(this) { model ->
    val contentRootUrl = VfsUtil.pathToUrl(projectDir.resolve(name).invariantSeparatorsPathString)
    val contentEntry = model.contentEntries.find { it.url == contentRootUrl } ?: model.addContentEntry(contentRootUrl)
    require(contentEntry.sourceFolders.none { it.url == srcRoot.url }) { "Source folder $srcRoot already exists" }
    contentEntry.addSourceFolder(srcRoot, rootType)
  }
  IndexingTestUtil.waitUntilIndexesAreReady(project)
}

/**
 * Unloads the modules with the names [moduleName] and loads all other modules.
 */
@TestOnly
fun Project.setUnloadedModules(vararg moduleName: String) {
  runUnderModalProgressIfIsEdt(this) {
    ModuleManager.getInstance(this@setUnloadedModules).setUnloadedModules(moduleName.toList())
  }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Adds a library to the project library table. The project removes the library when it closes.
 */
@TestOnly
fun Project.addProjectLevelLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
  return addLibraryToTable(name, LibraryTablesRegistrar.getInstance().getLibraryTable(this), setup)
}

/**
 * Adds a library to the module library table of [this] module.
 */
@TestOnly
fun Module.addModuleLevelLibrary(name: String, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
  val library = Ref.create<LibraryEx>()
  ModuleRootModificationUtil.updateModel(this) { model ->
    library.set(project.addLibraryToTable(name, model.moduleLibraryTable, setup))
  }
  IndexingTestUtil.waitUntilIndexesAreReady(project)
  return library.get()
}

/**
 * Adds a library to the application library table. The library is removed when [disposable] is disposed.
 */
@TestOnly
fun Project.addApplicationLevelLibrary(name: String, disposable: Disposable, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
  val library = addLibraryToTable(name, LibraryTablesRegistrar.getInstance().libraryTable, setup)
  removeLibraryOnDispose(library, disposable)
  return library
}

/**
 * Removes [library] from its table when [disposable] is disposed, if the table still holds it.
 */
@TestOnly
fun removeLibraryOnDispose(library: LibraryEx, disposable: Disposable) {
  Disposer.register(disposable) {
    runWriteActionAndWait {
      if (!library.isDisposed && library.table.getLibraryByName(library.name!!) == library) {
        library.table.removeLibrary(library)
      }
    }
  }
}

/**
 * Adds a library to [libraryTable]. The caller removes the library, unless the table is a project or module table.
 */
@TestOnly
fun Project.addLibraryToTable(name: String, libraryTable: LibraryTable, setup: (LibraryEx.ModifiableModelEx) -> Unit = {}): LibraryEx {
  val model = libraryTable.modifiableModel
  val library = model.createLibrary(name) as LibraryEx
  val libraryModel = library.modifiableModel
  setup(libraryModel)
  runWriteActionAndWait {
    libraryModel.commit()
    model.commit()
  }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
  return library
}

/**
 * Applies [action] to the modifiable model of [library] and commits the model in a write action.
 */
@TestOnly
fun Project.modifyLibrary(library: Library, action: (LibraryEx.ModifiableModelEx) -> Unit) {
  val model = library.modifiableModel as LibraryEx.ModifiableModelEx
  action(model)
  runWriteActionAndWait { model.commit() }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Renames [library] to [newName].
 */
@TestOnly
fun Project.renameLibrary(library: Library, newName: String) {
  modifyLibrary(library) {
    it.name = newName
  }
}

/**
 * Creates an SDK of the [SimpleJavaSdkType] type, applies [setup] to it, and adds it to the JDK table.
 * The SDK is removed from the JDK table when [disposable] is disposed.
 */
@TestOnly
fun Project.addSdk(name: String = "sdk", disposable: Disposable, setup: (SdkModificator) -> Unit = {}): Sdk {
  val sdk = createSdk(name, setup)
  addSdk(sdk, disposable)
  return sdk
}

/**
 * Adds [sdk] to the JDK table. The SDK is removed from the JDK table when [disposable] is disposed.
 */
@TestOnly
fun Project.addSdk(sdk: Sdk, disposable: Disposable) {
  runWriteActionAndWait {
    ProjectJdkTable.getInstance(this).addJdk(sdk, disposable)
  }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Creates an SDK of the [SimpleJavaSdkType] type and applies [setup] to it. The SDK is not in the JDK table.
 */
@TestOnly
fun Project.createSdk(name: String = "sdk", setup: (SdkModificator) -> Unit = {}): Sdk {
  val sdk = ProjectJdkTable.getInstance(this).createSdk(name, SimpleJavaSdkType.getInstance())
  modifySdk(sdk, setup)
  IndexingTestUtil.waitUntilIndexesAreReady(this)
  return sdk
}

/**
 * Applies [setup] to the modificator of [sdk], and commits the changes in a write action on the EDT.
 */
@TestOnly
fun Project.modifySdk(sdk: Sdk, setup: (SdkModificator) -> Unit) {
  val sdkModificator = sdk.sdkModificator
  try {
    setup(sdkModificator)
  }
  finally {
    val application = ApplicationManager.getApplication()
    val runnable = { sdkModificator.commitChanges() }
    if (application.isDispatchThread) {
      runWriteAction(runnable)
    }
    else {
      application.invokeAndWait { runWriteAction(runnable) }
    }
  }
  IndexingTestUtil.waitUntilIndexesAreReady(this)
}

/**
 * Adds a facet of [type] with the default name of the type to [this] module.
 */
@TestOnly
fun <F : Facet<C>, C : FacetConfiguration> Module.addFacet(type: FacetType<F, C>, configuration: C = type.createDefaultConfiguration()): F {
  val facetManager = FacetManager.getInstance(this)
  val model = facetManager.createModifiableModel()
  val facet = facetManager.createFacet(type, type.defaultFacetName, configuration, null)
  model.addFacet(facet)
  runWriteActionAndWait { model.commit() }
  IndexingTestUtil.waitUntilIndexesAreReady(project)
  return facet
}

/**
 * Removes [facet] from its module.
 */
@TestOnly
fun removeFacet(facet: Facet<*>) {
  FacetUtil.deleteFacet(facet)
  IndexingTestUtil.waitUntilIndexesAreReady(facet.module.project)
}

/**
 * Creates the directory at [relativePath] under [this] directory through the VFS.
 * Throws an exception if the directory already exists.
 */
@TestOnly
fun Path.newVirtualDirectory(relativePath: String): VirtualFile {
  val root = findVirtualRoot()
  val existing = root.findFileByRelativePath(relativePath)
  require(existing == null) { "Already exists: ${existing!!.path}" }
  return VfsTestUtil.createDir(root, relativePath)
}

/**
 * Creates the file at [relativePath] under [this] directory through the VFS, with [content].
 * Throws an exception if the file already exists.
 */
@TestOnly
@JvmOverloads
fun Path.newVirtualFile(relativePath: String, content: ByteArray? = null): VirtualFile {
  val root = findVirtualRoot()
  val existing = root.findFileByRelativePath(relativePath)
  require(existing == null) { "Already exists: ${existing!!.path}" }
  return VfsTestUtil.createFile(root, relativePath, content)
}

/**
 * Creates an empty JAR file at [relativePath] under [this] directory and returns the root of the JAR file system for it.
 * Throws an exception if the file already exists.
 */
@TestOnly
fun Path.newEmptyVirtualJarFile(relativePath: String): VirtualFile {
  val existing = findVirtualRoot().findFileByRelativePath(relativePath)
  require(existing == null) { "Already exists: ${existing!!.path}" }
  val jarPath = resolve(relativePath)
  jarFile { }.generate(jarPath)
  val localFile = checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(jarPath)) { "Cannot find virtual file by $jarPath" }
  return checkNotNull(JarFileSystem.getInstance().getJarRootForLocalFile(localFile)) { "Cannot find the JAR root of $jarPath" }
}

private fun Path.findVirtualRoot(): VirtualFile {
  return checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(this)) { "Cannot find virtual file by $this" }
}
