// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.actions

import com.intellij.ide.extractModule.ExtractModuleService
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.compiler.CompilerMessageCategory
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiManager
import com.intellij.testFramework.CompilerTester
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.addSourceRoot
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

@TestApplication
class ExtractModuleFromPackageActionTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `extract module in place`() {
    val (main, directory) = prepareProject()

    extractModule(directory, main, null)
    val xxx = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!
    val dep1 = ModuleManager.getInstance(project).findModuleByName("dep1")!!
    val dep2 = ModuleManager.getInstance(project).findModuleByName("dep2")!!
    assertThat(xxx.moduleNioFile).isEqualTo(projectDir.resolve("main/main.xxx.iml"))
    val xxxRoots = ModuleRootManager.getInstance(xxx)
    assertThat(xxxRoots.sourceRoots).containsExactly(directory.virtualFile)
    assertThat(xxxRoots.dependencies).containsExactly(dep1)
    assertThat(xxxRoots.contentEntries.single().sourceFolders.single().packagePrefix).isEqualTo("xxx")
    val mainRoots = ModuleRootManager.getInstance(main)
    assertThat(mainRoots.dependencies).containsExactly(dep2)
  }

  @Test
  fun `extract module to separate directory`() {
    val (main, directory) = prepareProject()

    val targetSourceRoot = projectDir.resolve("xxx/src").invariantSeparatorsPathString
    extractModule(directory, main, targetSourceRoot)
    val srcRoot = StandardFileSystems.local().findFileByPath(targetSourceRoot)!!
    val xxx = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!
    val dep1 = ModuleManager.getInstance(project).findModuleByName("dep1")!!
    assertThat(xxx.moduleNioFile).isEqualTo(projectDir.resolve("xxx/main.xxx.iml"))
    val xxxRoots = ModuleRootManager.getInstance(xxx)
    assertThat(xxxRoots.contentRoots).containsExactly(srcRoot.parent)
    assertThat(xxxRoots.dependencies).containsExactly(dep1)
    assertThat(xxxRoots.sourceRoots).containsExactly(srcRoot)
    assertThat(xxxRoots.contentEntries.single().sourceFolders.single().packagePrefix).isEqualTo("")
    assertThat(Path.of(targetSourceRoot, "xxx/Main.java")).exists()
    assertThat(projectDir.resolve("main/src/xxx/Main.java")).doesNotExist()
  }

  @Test
  fun `extract module and replace by exported dependency`() {
    val (main, directory) = prepareProject(addDirectUsageOfExportedModule = true)

    extractModule(directory, main, null)
    val exported = ModuleManager.getInstance(project).findModuleByName("exported")!!
    val dep2 = ModuleManager.getInstance(project).findModuleByName("dep2")!!
    val mainRoots = ModuleRootManager.getInstance(main)
    assertThat(mainRoots.dependencies).containsExactly(dep2, exported)
  }

  @Test
  fun `add dependencies from others modules after extracting`() {
    val (main, directory) = prepareProject()
    val otherModuleWithoutReference = project.createModule("otherWithoutReference")

    val otherModuleWithReference = project.createModule("otherWithReference")
    otherModuleWithReference.addSourceRoot("src", JavaSourceRootType.SOURCE).let {
      VfsTestUtil.createFile(it, "other/Other.java", "package other;\npublic class Other { main.MyClass myClass; xxx.Main main; }")
    }

    val otherModuleWithReferenceOnExtractedOnly = project.createModule("otherWithReferenceOnExtractedOnly")
    otherModuleWithReferenceOnExtractedOnly.addSourceRoot("src", JavaSourceRootType.SOURCE).let {
      VfsTestUtil.createFile(it, "other2/Other2.java", "package other2;\npublic class Other2 { xxx.Main other2; }")
    }

    ModuleRootModificationUtil.addDependency(otherModuleWithoutReference, main)
    ModuleRootModificationUtil.addDependency(otherModuleWithReference, main)
    ModuleRootModificationUtil.addDependency(otherModuleWithReferenceOnExtractedOnly, main)

    extractModule(directory, main, null)
    val extracted = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!

    with(SoftAssertions()) {
      assertThat(ModuleRootManager.getInstance(otherModuleWithReference).dependencies).containsExactly(main, extracted)
      assertThat(ModuleRootManager.getInstance(otherModuleWithoutReference).dependencies).containsExactly(main)
      assertThat(ModuleRootManager.getInstance(otherModuleWithReferenceOnExtractedOnly).dependencies).containsExactly(extracted)
      assertAll()
    }
  }

  @Test
  fun `extract module with test roots`() {
    val (main, directory) = prepareProject()
    val referencesNone = project.createModule("none")

    val referencesBothInTests = project.createModule("bothInTests")
    referencesBothInTests.addSourceRoot("test", JavaSourceRootType.TEST_SOURCE).let {
      VfsTestUtil.createFile(it, "other1/OtherTest.java", "package other1;\npublic class OtherTest { main.MyClass myClass; xxx.Main main; }")
    }

    val referencesModuleInProdExtractedInTests = project.createModule("moduleInProdExtractedInTests")
    referencesModuleInProdExtractedInTests.addSourceRoot("src", JavaSourceRootType.SOURCE).let {
      VfsTestUtil.createFile(it, "other2/Other2.java", "package other2;\npublic class Other2 { main.MyClass myClass; }")
    }
    referencesModuleInProdExtractedInTests.addSourceRoot("test", JavaSourceRootType.TEST_SOURCE).let {
      VfsTestUtil.createFile(it, "other2/Other2Test.java", "package other2;\npublic class Other2Test { xxx.Main main; }")
    }
    
    val referencesExtractedInProdModuleInTests = project.createModule("extractedInProdModuleInTests")
    referencesExtractedInProdModuleInTests.addSourceRoot("src", JavaSourceRootType.SOURCE).let {
      VfsTestUtil.createFile(it, "other3/Other3.java", "package other3;\npublic class Other3 { xxx.Main other3; }")
    }
    referencesExtractedInProdModuleInTests.addSourceRoot("test", JavaSourceRootType.TEST_SOURCE).let {
      VfsTestUtil.createFile(it, "other3/Other3Test.java", "package other3;\npublic class Other3Test { main.MyClass myClass; }")
    }

    ModuleRootModificationUtil.addDependency(referencesNone, main)
    ModuleRootModificationUtil.addDependency(referencesBothInTests, main)
    ModuleRootModificationUtil.addDependency(referencesModuleInProdExtractedInTests, main)
    ModuleRootModificationUtil.addDependency(referencesExtractedInProdModuleInTests, main)

    extractModule(directory, main, null)
    val extracted = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!
    
    with(SoftAssertions()) {
      assertThat(ModuleRootManager.getInstance(referencesNone).dependencies).containsExactly(main)
      
      assertThat(ModuleRootManager.getInstance(referencesBothInTests).getDependencies(false)).isEmpty()
      assertThat(ModuleRootManager.getInstance(referencesBothInTests).getDependencies(true)).containsExactly(main, extracted)

      assertThat(ModuleRootManager.getInstance(referencesModuleInProdExtractedInTests).getDependencies(false)).containsExactly(main)
      assertThat(ModuleRootManager.getInstance(referencesModuleInProdExtractedInTests).getDependencies(true)).containsExactly(main, extracted)

      assertThat(ModuleRootManager.getInstance(referencesExtractedInProdModuleInTests).getDependencies(false)).containsExactly(extracted)
      assertThat(ModuleRootManager.getInstance(referencesExtractedInProdModuleInTests).getDependencies(true)).containsExactly(main, extracted)
      assertAll()
    }
  }

  @Test
  fun `extract package referenced from tests of the original module`() {
    val (main, directory) = prepareProject()
    main.addSourceRoot("testSrc", JavaSourceRootType.TEST_SOURCE).let {
      VfsTestUtil.createFile(it, "tests/Test.java", "package tests;\npublic class Test { xxx.Main main; }")
    }

    extractModule(directory, main, targetSourceRoot = null)
    val extracted = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!

    val dependenciesOnExtracted = ModuleRootManager.getInstance(main).orderEntries.filterIsInstance<ModuleOrderEntry>().filter { it.module == extracted }
    assertThat(dependenciesOnExtracted).hasSize(1)
    assertThat(dependenciesOnExtracted.single().scope).isEqualTo(DependencyScope.TEST)
  }

  @Test
  fun `extract package referenced from other classes in the original module`() {
    val (main, directory) = prepareProject()
    val mainSrc = ModuleRootManager.getInstance(main).sourceRoots.single()
    VfsTestUtil.createFile(mainSrc, "main/OtherClass.java", "package main;\npublic class OtherClass { xxx.Main main; }")

    extractModule(directory, main, targetSourceRoot = null)
    val extracted = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!

    val dependenciesOnExtracted = ModuleRootManager.getInstance(main).orderEntries.filterIsInstance<ModuleOrderEntry>().filter { it.module == extracted }
    assertThat(dependenciesOnExtracted).hasSize(1)
    assertThat(dependenciesOnExtracted.single().scope).isEqualTo(DependencyScope.COMPILE)
  }

  @Test
  fun `add dependency on module with implicitly referenced superclasses`() {
    val (main, directory) = prepareProject()
    val implicitDep = project.createModule("implicitDep")
    implicitDep.addSourceRoot("implicitDep", JavaSourceRootType.SOURCE).let {
      VfsTestUtil.createFile(it, "implicitDep/BaseClass.java", "package implicitDep;\npublic class BaseClass {}")
    }
    val dep1 = ModuleManager.getInstance(project).findModuleByName("dep1")!!
    ModuleRootModificationUtil.addDependency(dep1, implicitDep)
    ModuleRootModificationUtil.addDependency(main, implicitDep)
    val dep1Src = ModuleRootManager.getInstance(dep1).sourceRoots.single()
    VfsTestUtil.createFile(dep1Src, "dep1/SubClass.java", "package dep1;\npublic class SubClass extends implicitDep.BaseClass { public void foo() {} }")
    VfsTestUtil.createFile(directory.virtualFile, "ClassWithMethodCall.java", "package xxx;\npublic class ClassWithMethodCall { public void call() { new dep1.SubClass().foo(); } }")

    extractModule(directory, main, null)

    val xxx = ModuleManager.getInstance(project).findModuleByName("main.xxx")!!
    val xxxRoots = ModuleRootManager.getInstance(xxx)
    assertThat(xxxRoots.dependencies).containsExactly(dep1, implicitDep)
  }

  private fun extractModule(directory: PsiDirectory, main: Module, targetSourceRoot: String?) {
    val compilerTester = CompilerTester(project, ModuleManager.getInstance(project).modules.toList(), disposable)
    val messages = compilerTester.rebuild()
    assertThat(messages.filter { it.category == CompilerMessageCategory.ERROR }).isEmpty()
    runBlocking {
      project.service<ExtractModuleService>().extractModuleFromDirectory(directory.virtualFile, main, "main.xxx",
                                                                         targetSourceRoot)
    }
  }

  private fun prepareProject(addDirectUsageOfExportedModule: Boolean = false): Pair<Module, PsiDirectory> {
    val main = project.createModule("main")
    val dep1 = project.createModule("dep1")
    val dep2 = project.createModule("dep2")
    val exported = project.createModule("exported")
    ModuleRootModificationUtil.addDependency(main, dep1)
    ModuleRootModificationUtil.addDependency(dep1, exported, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(main, dep2)
    val mainSrc = main.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val dep1Src = dep1.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val dep2Src = dep2.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val exportedSrc = exported.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val mainClass = VfsTestUtil.createFile(mainSrc, "xxx/Main.java", "package xxx;\npublic class Main extends dep1.Dep1 { exported.Util u; }")
    VfsTestUtil.createFile(mainSrc, "xxx/AdditionalClassToExtract.java", "package xxx;\nclass AdditionalClassToExtract { Main main; }")
    VfsTestUtil.createFile(mainSrc, "main/MyClass.java", "package main;\npublic class MyClass { dep2.Dep2 d; }")
    if (addDirectUsageOfExportedModule) {
      VfsTestUtil.createFile(mainSrc, "main/ExportedUsage.java", "package main;\nclass ExportedUsage { exported.Util u; }")
    }
    VfsTestUtil.createFile(dep1Src, "dep1/Dep1.java", "package dep1;\npublic class Dep1 {}")
    VfsTestUtil.createFile(dep2Src, "dep2/Dep2.java", "package dep2;\npublic class Dep2 {}")
    VfsTestUtil.createFile(exportedSrc, "exported/Util.java", "package exported;\npublic class Util {}")

    val directory = runReadAction { PsiManager.getInstance(project).findDirectory(mainClass.parent)!! }
    return Pair(main, directory)
  }
}