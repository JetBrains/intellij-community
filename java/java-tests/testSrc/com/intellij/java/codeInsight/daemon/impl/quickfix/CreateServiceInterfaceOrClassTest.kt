// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.daemon.impl.quickfix

import com.intellij.codeInsight.daemon.impl.analysis.JavaModuleGraphUtil
import com.intellij.codeInsight.daemon.impl.quickfix.CreateClassKind
import com.intellij.codeInsight.daemon.impl.quickfix.CreateServiceClassFixBase
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor
import com.intellij.java.testFramework.fixtures.lightJava9ModulesFixture
import com.intellij.java.testFramework.fixtures.lightJava9ModulesProjectFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class CreateServiceInterfaceOrClassTest {
  companion object {
    private val projectFixture = lightJava9ModulesProjectFixture()
  }

  private val java9 by lightJava9ModulesFixture(projectFixture)
  private val myFixture get() = java9.fixture

  @Test
  fun testSameModuleExistingPackage(): Unit = timeoutRunBlocking {
    java9.addFile("foo/bar/Anything.java", "package foo.bar; class Anything { }")

    val moduleInfo = myFixture.configureByText("module-info.java", "module foo.bar { uses foo.bar.<caret>MyService; }") as PsiJavaFile
    doAction("foo.bar.MyService", moduleInfo)
    withContext(Dispatchers.EDT) {
      myFixture.checkResult("foo/bar/MyService.java",
                            "package foo.bar;\n\n" +
                            "public class MyService {\n" +
                            "}\n", true)
    }
  }

  @Test
  fun testSameModuleExistingPackageInterface(): Unit = timeoutRunBlocking {
    java9.addFile("foo/bar/Anything.java", "package foo.bar; class Anything { }")

    val moduleInfo = myFixture.configureByText("module-info.java", "module foo.bar { uses foo.bar.<caret>MyService; }") as PsiJavaFile
    doAction("foo.bar.MyService", moduleInfo, classKind = CreateClassKind.INTERFACE)
    withContext(Dispatchers.EDT) {
      myFixture.checkResult("foo/bar/MyService.java",
                            "package foo.bar;\n\n" +
                            "public interface MyService {\n" +
                            "}\n", true)
    }
  }

  @Test
  fun testSameModuleExistingPackageAnnotation(): Unit = timeoutRunBlocking {
    java9.addFile("foo/bar/Anything.java", "package foo.bar; class Anything { }")

    val moduleInfo = myFixture.configureByText("module-info.java", "module foo.bar { uses foo.bar.<caret>MyService; }") as PsiJavaFile
    doAction("foo.bar.MyService", moduleInfo, classKind = CreateClassKind.ANNOTATION)
    withContext(Dispatchers.EDT) {
      myFixture.checkResult("foo/bar/MyService.java",
                            "package foo.bar;\n\n" +
                            "public @interface MyService {\n" +
                            "}\n", true)
    }
  }

  @Test
  fun testOtherModuleExistingPackage(): Unit = timeoutRunBlocking {
    val otherModuleInfo = java9.moduleInfo("module foo.bar.other { exports foo.bar.other; }", OTHER)
      .let { readAction { PsiManager.getInstance(myFixture.project).findFile(it) as PsiJavaFile } }
    java9.addFile("foo/bar/other/Anything.java", "package foo.bar.other; class Anything { }", OTHER)

    myFixture.configureByText("module-info.java", "module foo.bar { requires foo.bar.other; uses foo.bar.other.<caret>MyService; }")
    doAction("foo.bar.other.MyService", otherModuleInfo, readAction { otherModuleInfo.containingDirectory })
    withContext(Dispatchers.EDT) {
      myFixture.checkResult("../${OTHER.sourceRootName}/foo/bar/other/MyService.java",
                            "package foo.bar.other;\n\n" +
                            "public class MyService {\n" +
                            "}\n", true)
    }
  }

  @Test
  fun testSameModuleExistingOuterClass(): Unit = timeoutRunBlocking {
    java9.addFile("foo/bar/Outer.java", "package foo.bar; public class Outer { }")

    val moduleInfo = myFixture.configureByText("module-info.java", "module foo.bar { uses foo.bar.Outer.<caret>MyService; }") as PsiJavaFile
    doAction("foo.bar.Outer.MyService", moduleInfo)
    withContext(Dispatchers.EDT) {
      myFixture.checkResult("foo/bar/Outer.java",
                            "package foo.bar; public class Outer {\n" +
                            "    public static class MyService {\n" +
                            "    }\n" +
                            "}", true)
    }
  }

  @Test
  fun testSameModuleExistingParentPackage(): Unit = timeoutRunBlocking {
    java9.addFile("foo/bar/Anything.java", "package foo.bar; class Anything { }")

    val moduleInfo = myFixture.configureByText("module-info.java", "module foo.bar { uses foo.bar.<caret>api.MyService; }") as PsiJavaFile
    doAction("foo.bar.api.MyService", moduleInfo)
    withContext(Dispatchers.EDT) {
      myFixture.checkResult("foo/bar/api/MyService.java",
                            "package foo.bar.api;\n\n" +
                            "public class MyService {\n" +
                            "}\n", true)
    }
  }

  @Test
  fun testExistingLibraryPackage(): Unit = doTestNoAction("module foo.bar { uses java.io.<caret>MyService; }")

  @Test
  fun testExistingLibraryOuterClass(): Unit = doTestNoAction("module foo.bar { uses java.io.File.<caret>MyService; }")

  private suspend fun doAction(interfaceFQN: String, moduleInfo: PsiJavaFile,
                       rootDirectory: PsiDirectory? = null, classKind: CreateClassKind = CreateClassKind.CLASS) {
    withContext(Dispatchers.EDT) {
      myFixture.file.putUserData(CreateServiceClassFixBase.SERVICE_ROOT_DIR, rootDirectory ?: myFixture.file.containingDirectory)
      myFixture.file.putUserData(CreateServiceClassFixBase.SERVICE_CLASS_KIND, classKind)
    }

    val action = myFixture.findSingleIntention("Create service '$interfaceFQN'")
    myFixture.launchAction(action)
    myFixture.checkHighlighting(false, false, false) // no error
    readAction {
      val serviceImpl = myFixture.findClass(interfaceFQN)
      val serviceModule = JavaModuleGraphUtil.findDescriptorByElement(serviceImpl)
      assertEquals(moduleInfo.moduleDeclaration!!, serviceModule)
    }
  }

  private fun doTestNoAction(text: String) {
    myFixture.configureByText("module-info.java", text)
    val filtered = myFixture.availableIntentions.filter { it.text.startsWith("Create interface or class") }
    assertEquals(listOf<IntentionAction>(), filtered)
  }

  private val OTHER = MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M2
}
