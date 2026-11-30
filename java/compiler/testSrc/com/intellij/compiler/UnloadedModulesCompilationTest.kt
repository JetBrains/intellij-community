// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler

import com.intellij.compiler.CompilerTestFixture.Companion.getOutputDir
import com.intellij.compiler.impl.ModuleCompileScope
import com.intellij.configurationStore.runInAllowSaveMode
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.TestFileSystemBuilder
import org.junit.jupiter.api.Test
import java.io.IOException

@TestApplication
class UnloadedModulesCompilationTest {
  private val fixture by compilerTestFixture()
  private val project get() = fixture.project

  @Test
  fun testDoNotCompileUnloadedModulesByDefault() {
    val a = fixture.createFile("unloaded/src/A.java", "class A{ error }")
    val unloaded = fixture.addModule("unloaded", a.parent)
    val unloadedList = listOf(unloaded.name)
    timeoutRunBlocking {
      withModalProgress(project, "") {
        ModuleManager.getInstance(project).setUnloadedModules(unloadedList)
      }
    }
    fixture.buildAllModules().assertUpToDate()
  }

  @Test
  fun testCompileUnloadedModulesIfExplicitlySpecified() {
    val a = fixture.createFile("unloaded/src/A.java", "class A{}")
    val unloaded = fixture.addModule("unloaded", a.parent)
    val outputDir = getOutputDir(unloaded, false)
    val unloadedList = listOf(unloaded.name)
    runInAllowSaveMode(true) {
      timeoutRunBlocking {
        withModalProgress(project, "") {
          ModuleManager.getInstance(project).setUnloadedModules(unloadedList)
        }
      }
    }
    fixture.make(createScopeWithUnloaded(emptyList(), unloadedList))
    TestFileSystemBuilder.fs().file("A.class").build().assertDirectoryEqual(outputDir)
  }

  @Test
  @Throws(IOException::class)
  fun testCompileUsagesOfConstantInUnloadedModules() {
    val utilFile = fixture.createFile("unloaded/src/Util.java", "class Util { public static final String FOO = \"foo\"; }")
    val a = fixture.createFile("unloaded/src/A.java", "class A{ { System.out.println(Util.FOO); } }")
    val unloaded = fixture.addModule("unloaded", a.parent)
    fixture.buildAllModules()
    val unloadedList = listOf(unloaded.name)
    timeoutRunBlocking {
      withModalProgress(project, "") {
        ModuleManager.getInstance(project).setUnloadedModules(unloadedList)
      }
    }
    fixture.changeFile(utilFile, VfsUtilCore.loadText(utilFile).replace("foo", "foo2"))
    fixture.make(createScopeWithUnloaded(emptyList(), unloadedList)).assertGenerated("A.class", "Util.class")
  }

  @Test
  @Throws(IOException::class)
  fun testCompileUsagesOfConstantFromNormalModuleInInUnloadedModules() {
    val utilFile = fixture.createFile("util/src/Util.java", "class Util { public static final String FOO = \"foo\"; }")
    val util = fixture.addModule("util", utilFile.parent)
    val a = fixture.createFile("unloaded/src/A.java", "class A{ { System.out.println(Util.FOO); } }")
    val unloaded = fixture.addModule("unloaded", a.parent)
    ModuleRootModificationUtil.addDependency(unloaded, util)
    fixture.buildAllModules()
    val unloadedList = listOf(unloaded.name)
    timeoutRunBlocking {
      withModalProgress(project, "") {
        ModuleManager.getInstance(project).setUnloadedModules(unloadedList)
      }
    }
    fixture.changeFile(utilFile, VfsUtilCore.loadText(utilFile).replace("foo", "foo2"))
    fixture.make(createScopeWithUnloaded(listOf(util), unloadedList)).assertGenerated("A.class", "Util.class")
  }

  @Test
  fun testCompileUnloadedModuleAfterBuildingAllLoadedModules() {
    val utilFile = fixture.createFile("util/src/Util.java", "class Util { }")
    val util = fixture.addModule("util", utilFile.parent)
    val a = fixture.createFile("unloaded/src/A.java", "class A { Util u = new Util();  }")
    val unloaded = fixture.addModule("unloaded", a.parent)
    ModuleRootModificationUtil.addDependency(unloaded, util)
    fixture.buildAllModules()
    val unloadedList = listOf(unloaded.name)
    timeoutRunBlocking {
      withModalProgress(project, "") {
        ModuleManager.getInstance(project).setUnloadedModules(unloadedList)
      }
    }
    fixture.changeFile(utilFile, "class Util { Util(int i) {} }")
    fixture.buildAllModules().assertGenerated("Util.class")
    fixture.compile(createScopeWithUnloaded(listOf(util), unloadedList), false, true)
  }

  private fun createScopeWithUnloaded(modules: List<Module>, unloaded: List<String>): ModuleCompileScope {
    return ModuleCompileScope(project, modules, unloaded, true, false)
  }
}
