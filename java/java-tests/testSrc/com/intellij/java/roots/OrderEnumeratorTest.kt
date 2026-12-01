// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.CompilerProjectExtension
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.OrderRootsEnumerator
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.impl.jar.JarFileSystemImpl
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.addSourceRoot
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.util.io.jarFile
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.io.path.exists

@TestApplication
class OrderEnumeratorTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @TestDisposable
  lateinit var disposable: Disposable

  private lateinit var module: Module
  private lateinit var library: Library
  private lateinit var jdkJar: VirtualFile
  private lateinit var libraryJar: VirtualFile
  private lateinit var librarySourcesZip: VirtualFile
  private lateinit var sdk: Sdk

  @BeforeEach
  fun setUp() {
    module = project.createModule()
    libraryJar = newEmptyVirtualJarFile("foo.jar")
    librarySourcesZip = newEmptyVirtualJarFile("foo.zip")
    library = project.addProjectLevelLibrary("foo") {
      it.addRoot(libraryJar, OrderRootType.CLASSES)
      it.addRoot(librarySourcesZip, OrderRootType.SOURCES)
    }
    jdkJar = newEmptyVirtualJarFile("jdk.jar")
    sdk = project.addSdk("my-jdk", disposable) {
      it.addRoot(jdkJar, OrderRootType.CLASSES)
    }
    ModuleRootModificationUtil.setModuleSdk(module, sdk)
  }

  @AfterEach
  fun tearDown() {
    JarFileSystemImpl.cleanupForNextTest()
  }

  @Test
  fun testLibrary() {
    ModuleRootModificationUtil.addDependency(module, library)
    assertClassRoots(OrderEnumerator.orderEntries(module), jdkJar, libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk(), libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().productionOnly().runtimeOnly(),
                     libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutLibraries(), jdkJar)
    assertSourceRoots(OrderEnumerator.orderEntries(module), librarySourcesZip)
  }

  @Test
  fun testModuleSources() {
    val srcRoot = addSourceRoot(module, false)
    val testRoot = addSourceRoot(module, true)
    val output = setModuleOutput(module, false)
    val testOutput = setModuleOutput(module, true)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk(), testOutput, output)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().productionOnly(), output)
    assertSourceRoots(OrderEnumerator.orderEntries(module), srcRoot, testRoot)
    assertSourceRoots(OrderEnumerator.orderEntries(module).productionOnly(), srcRoot)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().classes().withoutSelfModuleOutput(), output)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().productionOnly().classes().withoutSelfModuleOutput())
  }

  @Test
  fun testLibraryScope() {
    ModuleRootModificationUtil.addDependency(module, library, DependencyScope.RUNTIME, false)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk(), libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().exportedOnly())
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().compileOnly())
  }

  @Test
  fun testModuleDependency() {
    val dep = project.createModule("dep")
    val depSrcRoot = addSourceRoot(dep, false)
    val depTestRoot = addSourceRoot(dep, true)
    val depOutput = setModuleOutput(dep, false)
    val depTestOutput = setModuleOutput(dep, true)
    ModuleRootModificationUtil.addDependency(dep, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(module, dep, DependencyScope.COMPILE, true)
    val srcRoot = addSourceRoot(module, false)
    val testRoot = addSourceRoot(module, true)
    val output = setModuleOutput(module, false)
    val testOutput = setModuleOutput(module, true)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk(), testOutput, output, depTestOutput,
                     depOutput)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().recursively(), testOutput, output,
                     depTestOutput, depOutput, libraryJar)
    assertSourceRoots(OrderEnumerator.orderEntries(module), srcRoot, testRoot, depSrcRoot, depTestRoot)
    assertSourceRoots(OrderEnumerator.orderEntries(module).recursively(), srcRoot, testRoot, depSrcRoot,
                      depTestRoot, librarySourcesZip)
    assertClassRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().withoutModuleSourceEntries().recursively(), libraryJar)
    assertSourceRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().withoutModuleSourceEntries().recursively(), librarySourcesZip)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().withoutModuleSourceEntries().recursively().classes(), libraryJar)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().withoutModuleSourceEntries().recursively().sources(), librarySourcesZip)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().recursively().classes().withoutSelfModuleOutput(),
      output, depTestOutput, depOutput, libraryJar)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).productionOnly().withoutSdk().recursively().classes().withoutSelfModuleOutput(),
      depOutput, libraryJar)
    assertClassRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().withoutDepModules().withoutModuleSourceEntries().recursively(), libraryJar)
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(
        module).productionOnly().withoutSdk().withoutDepModules().withoutModuleSourceEntries().recursively().classes(),
      libraryJar)
    assertClassRoots(
      OrderEnumerator.orderEntries(module).withoutSdk().withoutDepModules().withoutModuleSourceEntries())
    assertEnumeratorRoots(
      OrderEnumerator.orderEntries(module).productionOnly().withoutModuleSourceEntries().withoutSdk().withoutDepModules().classes())
    assertThat(OrderEnumerator.orderEntries(module).allLibrariesAndSdkClassesRoots).containsExactly(jdkJar, libraryJar)
  }

  @Test
  fun testModuleDependencyScope() {
    val dep = project.createModule("dep")
    ModuleRootModificationUtil.addDependency(dep, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(module, dep, DependencyScope.TEST, true)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk())
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().recursively(), libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().exportedOnly().recursively(),
                     libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().productionOnly().recursively())
    assertClassRoots(ProjectRootManager.getInstance(project).orderEntries().withoutSdk(), libraryJar)
    assertClassRoots(ProjectRootManager.getInstance(project).orderEntries().withoutSdk().productionOnly(),
                     libraryJar)
  }

  @Test
  fun testNotExportedLibrary() {
    val dep = project.createModule("dep")
    val library2Jar = newEmptyVirtualJarFile("bar.jar")
    val library2 = project.addProjectLevelLibrary("bar") {
      it.addRoot(library2Jar, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(dep, library, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(module, library2, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(module, dep, DependencyScope.COMPILE, false)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk(), library2Jar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().recursively(), library2Jar, libraryJar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().recursively().exportedOnly(), library2Jar)
    assertClassRoots(OrderEnumerator.orderEntries(module).withoutSdk().exportedOnly().recursively())
    assertClassRoots(orderEntriesForModulesList(module).withoutSdk().recursively(), library2Jar, libraryJar)
  }

  @Test
  fun testJdkIsNotExported() {
    assertClassRoots(OrderEnumerator.orderEntries(module).exportedOnly())
  }

  @Test
  fun testCaching() {
    val roots = OrderEnumerator.orderEntries(module).classes().usingCache().roots
    assertThat(roots).containsExactly(jdkJar)
    assertEquals(roots, OrderEnumerator.orderEntries(module).classes().usingCache().roots)
    val rootsWithoutSdk = OrderEnumerator.orderEntries(module).withoutSdk().classes().usingCache().roots
    assertThat(rootsWithoutSdk).isEmpty()
    assertEquals(roots, OrderEnumerator.orderEntries(module).classes().usingCache().roots)
    assertEquals(rootsWithoutSdk, OrderEnumerator.orderEntries(module).withoutSdk().classes().usingCache().roots)
    ModuleRootModificationUtil.addDependency(module, library)
    assertThat(OrderEnumerator.orderEntries(module).classes().usingCache().pathsList.rootDirs).containsExactly(jdkJar, libraryJar)
    assertThat(OrderEnumerator.orderEntries(module).withoutSdk().classes().usingCache().pathsList.rootDirs).containsExactly(libraryJar)
  }

  @Test
  fun testCachingUrls() {
    val computedUrls = OrderEnumerator.orderEntries(module).classes().usingCache().roots.map { it.url }
    val urls = OrderEnumerator.orderEntries(module).classes().usingCache().urls
    assertThat(computedUrls).containsExactly(*urls)
    assertThat(urls).containsExactly(jdkJar.url)
    assertSame(urls, OrderEnumerator.orderEntries(module).classes().usingCache().urls)
    val sourceUrls = OrderEnumerator.orderEntries(module).sources().usingCache().urls
    assertThat(sourceUrls).isEmpty()
    assertSame(urls, OrderEnumerator.orderEntries(module).classes().usingCache().urls)
    assertSame(sourceUrls, OrderEnumerator.orderEntries(module).sources().usingCache().urls)
    ModuleRootModificationUtil.addDependency(module, library)
    assertThat(OrderEnumerator.orderEntries(module).classes().usingCache().urls).containsExactly(jdkJar.url, libraryJar.url)
    assertThat(OrderEnumerator.orderEntries(module).sources().usingCache().urls).containsExactly(librarySourcesZip.url)
  }

  @Test
  fun testProject() {
    ModuleRootModificationUtil.addDependency(module, library)
    val srcRoot = addSourceRoot(module, false)
    val testRoot = addSourceRoot(module, true)
    val output = setModuleOutput(module, false)
    val testOutput = setModuleOutput(module, true)
    assertClassRoots(OrderEnumerator.orderEntries(project).withoutSdk(), testOutput, output, libraryJar)
    assertSourceRoots(OrderEnumerator.orderEntries(project).withoutSdk(), srcRoot, testRoot, librarySourcesZip)
    val modules = ArrayList<Module>()
    runReadAction { OrderEnumerator.orderEntries(project).forEachModule { modules.add(it) } }
    assertThat(modules).containsExactlyInAnyOrder(module)
  }

  @Test
  fun testModules() {
    ModuleRootModificationUtil.addDependency(module, library)
    val srcRoot = addSourceRoot(module, false)
    val testRoot = addSourceRoot(module, true)
    val output = setModuleOutput(module, false)
    val testOutput = setModuleOutput(module, true)
    assertClassRoots(orderEntriesForModulesList(module).withoutSdk(),
                     testOutput, output, libraryJar)
    assertSourceRoots(orderEntriesForModulesList(module).withoutSdk(),
                      srcRoot, testRoot, librarySourcesZip)
  }

  private fun orderEntriesForModulesList(module: Module): OrderEnumerator {
    return ProjectRootManager.getInstance(project).orderEntries(listOf(module))
  }

  @Test
  fun testDoNotAddJdkRootFromModuleDependency() {
    val dep = project.createModule("dep")
    ModuleRootModificationUtil.addDependency(module, dep)
    val jdk2Jar = newEmptyVirtualJarFile("jdk2.jar")
    val sdk2 = project.addSdk("my-jdk2", disposable) {
      it.addRoot(jdk2Jar, OrderRootType.CLASSES)
    }
    ModuleRootModificationUtil.setModuleSdk(dep, sdk2)
    assertClassRoots(OrderEnumerator.orderEntries(dep), jdk2Jar)
    assertClassRoots(OrderEnumerator.orderEntries(module).recursively(), jdkJar)
  }

  @Test
  fun testModuleWithNoTestsNoProductionMustProvideNoOutputRoots() {
    addModuleRoots(false, false)
    assertClassUrls()
  }

  private fun assertClassUrls(vararg expectedUrls: String) {
    assertThat(OrderEnumerator.orderEntries(module).classes().usingCache().urls).containsExactlyInAnyOrder(*expectedUrls)
  }

  @Test
  fun testModuleWithNoTestsMustNotProvideTestOutputRoots() {
    addModuleRoots(true, false)
    assertClassUrls(outputUrl(false))
  }

  @Test
  fun testModuleWithTestsButNoProductionMustNotProvideProductionOutputRoots() {
    addModuleRoots(false, true)
    assertClassUrls(outputUrl(true))
  }

  @Test
  fun testModuleWithTestsAndProductionMustProvideBothOutputRoots() {
    addModuleRoots(true, true)
    assertClassUrls(outputUrl(false), outputUrl(true))
  }

  private fun addModuleRoots(addSources: Boolean, addTests: Boolean) {
    val contentRoot = projectDir.newVirtualDirectory("content")
    val outDir = projectDir.newVirtualDirectory("out")
    CompilerProjectExtension.getInstance(project)!!.apply {
      runWriteActionAndWait {
        compilerOutputUrl = outDir.url
      }
    }
    ModuleRootModificationUtil.updateModel(module) { model: ModifiableRootModel ->
      val content = model.addContentEntry(contentRoot)
      if (addSources) {
        content.addSourceFolder(contentRoot.url + "/src", false)
      }
      if (addTests) {
        content.addSourceFolder(contentRoot.url + "/test", true)
      }
      model.removeOrderEntry(model.orderEntries.filterIsInstance<JdkOrderEntry>().first())
    }
  }

  private fun newEmptyVirtualJarFile(relativePath: String): VirtualFile {
    val jarFile = projectDir.resolve(relativePath)
    require(!jarFile.exists()) { "Already exists: $jarFile" }
    jarFile { }.generate(jarFile)
    val localFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(jarFile)!!
    return JarFileSystem.getInstance().getJarRootForLocalFile(localFile)!!
  }

  private fun outputUrl(isTest: Boolean): String {
    return CompilerProjectExtension.getInstance(project)!!.compilerOutputUrl + "/" + (if (isTest) "test" else "production") + "/" + module.name
  }

  private fun addSourceRoot(module: Module, test: Boolean): VirtualFile {
    val path = if (test) "test" else "src"
    val type = if (test) JavaSourceRootType.TEST_SOURCE else JavaSourceRootType.SOURCE
    return module.addSourceRoot(path, type)
  }

  private fun setModuleOutput(module: Module, test: Boolean): VirtualFile {
    val output = projectDir.newVirtualDirectory("${module.name}/out/${if (test) "tests" else "production"}")
    PsiTestUtil.setCompilerOutputPath(module, output.url, test)
    return output
  }

  private fun assertClassRoots(enumerator: OrderEnumerator, vararg files: VirtualFile) {
    assertEnumeratorRoots(enumerator.classes(), *files)
  }

  private fun assertSourceRoots(enumerator: OrderEnumerator, vararg files: VirtualFile) {
    assertEnumeratorRoots(enumerator.sources(), *files)
  }

  private fun assertEnumeratorRoots(rootsEnumerator: OrderRootsEnumerator, vararg files: VirtualFile) {
    assertThat(runReadAction { rootsEnumerator.roots }).containsExactly(*files)
    assertThat(runReadAction { rootsEnumerator.urls }).containsExactly(*files.map { it.url }.toTypedArray())
  }
}
