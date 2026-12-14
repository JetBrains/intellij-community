// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.roots.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.JavaSyntheticLibrary
import com.intellij.openapi.roots.ModulePackageIndex
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.PackageIndex
import com.intellij.openapi.roots.SyntheticLibrary
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.addApplicationLevelLibrary
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import org.jetbrains.jps.model.java.JavaModuleSourceRootTypes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@RunInEdt(writeIntent = true)
class PackageIndexTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @TestDisposable
  lateinit var testDisposable: Disposable

  private lateinit var module: Module

  private lateinit var sourceRootDir: VirtualFile
  private lateinit var sourcePackDir: VirtualFile

  private val packageIndex
    get() = PackageIndex.getInstance(project)

  @BeforeEach
  internal fun setUp() {
    module = project.createModule()
    sourceRootDir = projectDir.newVirtualDirectory("src")
    sourcePackDir = projectDir.newVirtualDirectory("src/pack") 
  }

  @Test
  fun `add remove source root`() {
    assertPackage(null, sourcePackDir, sourceRootDir)

    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    assertPackage("", sourceRootDir)
    assertPackage("pack", sourcePackDir)
    
    PsiTestUtil.removeSourceRoot(module, sourceRootDir)
    assertPackage(null, sourcePackDir, sourceRootDir)
  }

  @Test
  fun `change package prefix`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    fun setPackagePrefix(prefix: String) {
      ModuleRootModificationUtil.modifyModel(module) { model ->
        model.contentEntries.single().sourceFolders.single().packagePrefix = prefix
        true
      }
    }

    setPackagePrefix("prefix")
    assertPackage("prefix", sourceRootDir)
    assertPackage("prefix.pack", sourcePackDir)

    setPackagePrefix("")
    assertPackage("", sourceRootDir)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `package does not match directory`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    fun setPackageMatchesDirectory(value: Boolean) {
      ModuleRootModificationUtil.modifyModel(module) { model ->
        val sourceFolder = model.contentEntries.single().sourceFolders.single()
        val properties = sourceFolder.jpsElement.getProperties(JavaModuleSourceRootTypes.SOURCES)!!
        properties.isPackageMatchesDirectory = value
        true
      }
    }

    assertPackage("", sourceRootDir)
    assertPackage("pack", sourcePackDir)

    setPackageMatchesDirectory(false)
    runReadAction {
      assertEquals(null, packageIndex.getPackageNameByDirectory(sourceRootDir))
      assertEquals(null, packageIndex.getPackageNameByDirectory(sourcePackDir))
    }

    setPackageMatchesDirectory(true)
    assertPackage("", sourceRootDir)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `excluded folder in module`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    assertPackage("pack", sourcePackDir)
    PsiTestUtil.addExcludedRoot(module, sourcePackDir)
    
    assertPackage(null, sourcePackDir)
    
    PsiTestUtil.removeExcludedRoot(module, sourcePackDir)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `create new directory`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    assertPackage("pack", sourcePackDir)
    assertPackage("pack.xxx")
    val newDirectory = projectDir.newVirtualDirectory("src/pack/xxx")
    assertPackage("pack.xxx", newDirectory)
  }
  
  @Test
  fun `rename directory`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    assertPackage("pack", sourcePackDir)
    assertPackage("pack2")
    runWriteActionAndWait { sourcePackDir.rename(this, "pack2") }
    assertPackage("pack2", sourcePackDir)
  }

  @Test
  fun `move directory`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    val newParent = projectDir.newVirtualDirectory("src/xxx")
    assertPackage("pack", sourcePackDir)
    assertPackage("xxx.pack")
    runWriteActionAndWait { sourcePackDir.move(this, newParent) }
    assertPackage("xxx.pack", sourcePackDir)
  }

  @Test
  fun `project level library`() {
    doTestLibrary {
      project.addProjectLevelLibrary("lib", it)
    }
  }

  @Test
  fun `application level library`() {
    doTestLibrary {
      project.addApplicationLevelLibrary("lib", testDisposable, it)
    }
  }
  
  private fun doTestLibrary(addLibrary: ((LibraryEx.ModifiableModelEx) -> Unit) -> Library) {
    val classesRoot = projectDir.newVirtualDirectory("classes")
    val excludedRoot = projectDir.newVirtualDirectory("classes/exc")
    val classesPack = projectDir.newVirtualDirectory("classes/pack")
    val docsRoot = projectDir.newVirtualDirectory("docs")
    val library = addLibrary {
      it.addRoot(classesRoot, OrderRootType.CLASSES)
      it.addRoot(sourceRootDir, OrderRootType.SOURCES)
      it.addRoot(docsRoot, OrderRootType.DOCUMENTATION)
      it.addExcludedRoot(excludedRoot.url)
    }
    assertPackage(null, classesRoot, sourceRootDir, docsRoot)

    ModuleRootModificationUtil.addDependency(module, library)
    assertPackage(null, docsRoot, excludedRoot)
    assertPackage("", classesRoot, sourceRootDir)
    assertPackage("pack", classesPack, sourcePackDir)
  }
  
  @Test
  fun `module-level library`() {
    val classesRoot = projectDir.newVirtualDirectory("classes")
    val docsRoot = projectDir.newVirtualDirectory("docs")
    module.addModuleLevelLibrary("lib") {
      it.addRoot(classesRoot, OrderRootType.CLASSES)
      it.addRoot(sourceRootDir, OrderRootType.SOURCES)
      it.addRoot(docsRoot, OrderRootType.DOCUMENTATION)
    }
    assertPackage(null, docsRoot)
    assertPackage("", classesRoot, sourceRootDir)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `package name with dots`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    val src2RootDir = projectDir.newVirtualDirectory("src2")
    PsiTestUtil.addSourceRoot(module, src2RootDir)
    val bar1 = projectDir.newVirtualDirectory("src/pack/foo/bar")
    val bar2 = projectDir.newVirtualDirectory("src2/pack.foo/bar")
    assertPackage("", sourceRootDir, src2RootDir)
    assertPackage("pack", sourcePackDir)
    assertPackage("pack.foo", bar1.parent, bar2.parent)
    assertPackage("pack.foo.bar", bar1, bar2)
  }

  @Test
  fun `module and library roots`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    val libSrcRootDir = projectDir.newVirtualDirectory("lib/src")
    val libSrcPackDir = projectDir.newVirtualDirectory("lib/src/pack")
    val libClassesRootDir = projectDir.newVirtualDirectory("lib/classes")
    val libClassesPackDir = projectDir.newVirtualDirectory("lib/classes/pack")
    module.addModuleLevelLibrary("lib") {
      it.addRoot(libClassesRootDir, OrderRootType.CLASSES)
      it.addRoot(libSrcRootDir, OrderRootType.SOURCES)
    }
    assertPackage("", sourceRootDir, libSrcRootDir, libClassesRootDir)
    assertPackage("pack", sourcePackDir, libSrcPackDir, libClassesPackDir)
    assertPackage("", false, sourceRootDir, libClassesRootDir)
    assertPackage("pack", false, sourcePackDir, libClassesPackDir)
  }

  @Test
  fun `module root under library root`() {
    val moduleSourceRoot1 = projectDir.newVirtualDirectory("src/module")
    val libraryClassesRoot = projectDir.newVirtualDirectory("classes")
    val moduleSourceRoot2 = projectDir.newVirtualDirectory("classes/module")
    PsiTestUtil.addSourceRoot(module, moduleSourceRoot1)
    PsiTestUtil.addSourceRoot(module, moduleSourceRoot2)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(libraryClassesRoot, OrderRootType.CLASSES)
      it.addRoot(sourceRootDir, OrderRootType.SOURCES)
    }
    assertPackage("", sourceRootDir, libraryClassesRoot, moduleSourceRoot1, moduleSourceRoot2)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `library root under module root`() {
    val librarySourceRoot = projectDir.newVirtualDirectory("src/lib/source")
    val libraryClassesRoot = projectDir.newVirtualDirectory("src/lib/classes")
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(libraryClassesRoot, OrderRootType.CLASSES)
      it.addRoot(librarySourceRoot, OrderRootType.SOURCES)
    }
    assertPackage("", sourceRootDir, librarySourceRoot, libraryClassesRoot)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `same source root in multiple libraries`() {
    module.addModuleLevelLibrary("lib1") {
      it.addRoot(sourceRootDir, OrderRootType.SOURCES)
    }
    module.addModuleLevelLibrary("lib2") {
      it.addRoot(sourceRootDir, OrderRootType.SOURCES)
    }
    assertPackage("", sourceRootDir)
    assertPackage("pack", sourcePackDir)
  }

  @Test
  fun `synthetic java library`() {
    val classesRootDir = projectDir.newVirtualDirectory("lib/classes")
    val classesPackDir = projectDir.newVirtualDirectory("lib/classes/pack")
    val library = JavaSyntheticLibrary("test", listOf(sourceRootDir), listOf(classesRootDir), emptySet())

    val disposable = registerSyntheticLibrary(library)

    assertPackage("", classesRootDir, sourceRootDir)
    assertPackage("pack", classesPackDir, sourcePackDir)

    unregisterLibrary(disposable)

    assertPackage(null, sourceRootDir, classesRootDir)
  }

  @Test
  fun `synthetic non-java library`() {
    val classesRootDir = projectDir.newVirtualDirectory("lib/classes")
    val library = SyntheticLibrary.newImmutableLibrary(listOf(sourceRootDir), listOf(classesRootDir), emptySet(), null)
    registerSyntheticLibrary(library)
    assertPackage(null, sourceRootDir, classesRootDir)
  }

  @Test
  fun `directories by package name after synthetic library change`() {
    val classesRootDir = projectDir.newVirtualDirectory("lib/classes")
    val addedClassesRootDir = projectDir.newVirtualDirectory("lib2/classes")
    val libraries = mutableListOf<SyntheticLibrary>(JavaSyntheticLibrary("lib", emptyList(), listOf(classesRootDir), emptySet()))
    registerSyntheticLibraries(libraries)

    // Query the directories first. A getPackageNameByDirectory call updates the index and hides a stale package cache.
    assertDirectoriesByPackageName("", true, classesRootDir)

    libraries.add(JavaSyntheticLibrary("lib2", emptyList(), listOf(addedClassesRootDir), emptySet()))
    resetCustomContributors()

    assertDirectoriesByPackageName("", true, classesRootDir, addedClassesRootDir)
  }

  @Test
  fun `module index has the directories of the module and of the modules that it gets`() {
    PsiTestUtil.addSourceRoot(module, sourceRootDir)
    val direct = project.createModule("direct")
    val exported = project.createModule("exported")
    val hidden = project.createModule("hidden")
    val unrelated = project.createModule("unrelated")
    val packDirs = listOf(direct, exported, hidden, unrelated).associateWith { dependency ->
      PsiTestUtil.addSourceRoot(dependency, projectDir.newVirtualDirectory("${dependency.name}-src"))
      projectDir.newVirtualDirectory("${dependency.name}-src/pack")
    }
    ModuleRootModificationUtil.addDependency(module, direct)
    ModuleRootModificationUtil.addDependency(direct, exported, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(direct, hidden, DependencyScope.RUNTIME, false)

    assertModuleDirectoriesByPackageName(module, "pack", true, sourcePackDir, packDirs.getValue(direct), packDirs.getValue(exported))
    assertModuleDirectoriesByPackageName(direct, "pack", true,
                                         packDirs.getValue(direct), packDirs.getValue(exported), packDirs.getValue(hidden))
    assertModuleDirectoriesByPackageName(unrelated, "pack", true, packDirs.getValue(unrelated))
  }

  @Test
  fun `module index has the class and source directories of a library of the module`() {
    val classesPack = projectDir.newVirtualDirectory("classes/pack")
    val library = project.addProjectLevelLibrary("lib") {
      it.addRoot(classesPack.parent, OrderRootType.CLASSES)
      it.addRoot(sourceRootDir, OrderRootType.SOURCES)
    }
    val other = project.createModule("other")
    ModuleRootModificationUtil.addDependency(module, library, DependencyScope.RUNTIME, false)

    assertModuleDirectoriesByPackageName(module, "pack", true, classesPack, sourcePackDir)
    assertModuleDirectoriesByPackageName(module, "pack", false, classesPack)
    assertModuleDirectoriesByPackageName(other, "pack", true)
  }

  private fun assertModuleDirectoriesByPackageName(
    module: Module,
    packageName: String,
    includeLibrarySources: Boolean,
    vararg directories: VirtualFile,
  ) {
    runReadAction {
      val index = ModulePackageIndex.getInstance(module)
      val actual = index.getDirsByPackageName(packageName, includeLibrarySources).findAll().sortedBy { it.url }
      assertEquals(directories.sortedBy { it.url }, actual, "Directories mismatch for '$packageName' package in '${module.name}'")
    }
  }

  private fun unregisterLibrary(disposable: Disposable) {
    Disposer.dispose(disposable)
    resetCustomContributors()
  }

  private fun registerSyntheticLibrary(library: SyntheticLibrary): Disposable = registerSyntheticLibraries(listOf(library))

  /** The provider returns [libraries] itself, so a later change to the collection is visible to the index after a reset. */
  private fun registerSyntheticLibraries(libraries: Collection<SyntheticLibrary>): Disposable {
    val disposable = Disposer.newDisposable()
    Disposer.register(project, disposable)
    ExtensionTestUtil.maskExtensions(AdditionalLibraryRootsProvider.EP_NAME, listOf(object : AdditionalLibraryRootsProvider() {
      override fun getAdditionalProjectLibraries(project: Project): Collection<SyntheticLibrary> = libraries
    }), disposable)
    resetCustomContributors()
    return disposable
  }

  /** Resets the index synchronously after a change of the providers. */
  private fun resetCustomContributors() {
    runWriteActionAndWait { WorkspaceFileIndexEx.getInstance(project).indexData.resetCustomContributors() }
  }

  private fun assertPackage(packageName: String?, vararg directories: VirtualFile) {
    assertPackage(packageName, true, *directories)
  }
  
  private fun assertPackage(packageName: String?, includeLibrarySources: Boolean, vararg directories: VirtualFile) {
    runReadAction {
      directories.forEach {
        assertEquals(packageName, packageIndex.getPackageNameByDirectory(it), "Package name mismatch for ${it.presentableUrl}")
      }
    }
    if (packageName != null) {
      assertDirectoriesByPackageName(packageName, includeLibrarySources, *directories)
    }
  }

  private fun assertDirectoriesByPackageName(packageName: String, includeLibrarySources: Boolean, vararg directories: VirtualFile) {
    runReadAction {
      val actual = packageIndex.getDirectoriesByPackageName(packageName, includeLibrarySources).sortedBy { it.url }
      val expected = directories.sortedBy { it.url }
      assertEquals(expected, actual, "Directories mismatch for '$packageName' package")
    }
  }
}