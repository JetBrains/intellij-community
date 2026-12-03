// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.navigation

import com.intellij.devkit.core.icons.DevkitCoreIcons
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.ui.components.JBList
import com.intellij.util.PathUtil
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull

/**
 * The fixture of the tests of the extension point gutter of a class. Create it with [extensionPointDeclarationFixture].
 *
 * Each `doTest` method is the body of one test of `ExtensionPointDeclarationRelatedItemLineMarkerProviderTestBase`.
 * Give each test class a test method with the same name for each of them, so that the test names stay the same.
 * The module has the real `platform-extensions`, `platform-ide` and `platform-core` libraries.
 */
class ExtensionPointDeclarationFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: JavaCodeInsightTestFixture,
  private val extension: String,
) {
  fun doTestMyInterface() {
    assertSingleEPDeclaration("MyInterface$extension", "com.intellij.myInterfaceEP")
  }

  fun doTestMyClass() {
    assertSingleEPDeclaration("MyClass$extension", "com.intellij.myClassEP")
  }

  fun doTestMyWithImplementsInterface() {
    assertSingleEPDeclaration("MyWithImplementsInterface$extension", "com.intellij.myWithImplementsEP")
  }

  fun doTestMyBeanClassInterface() {
    // Negative test - should NOT show gutter for beanClass only
    fixture.copyFileToProject("extensionPointDeclarationEPs.xml")

    val gutter = fixture.findGutter("MyBeanClassInterface$extension")
    assertNull(gutter, "Gutter should not appear for beanClass-only EP")
  }

  fun doTestMyMultipleEPsInterface() {
    // Should show gutter when multiple EPs reference the same interface
    val pluginXmlFile = fixture.copyFileToProject("extensionPointDeclarationEPs.xml")
    runReadActionBlocking {
      val pluginPsiFile = PsiManager.getInstance(fixture.project).findFile(pluginXmlFile)
      assertNotNull(pluginPsiFile)
    }

    val gutter = fixture.findGutter("MyMultipleEPsInterface$extension")
    assertNotNull(gutter)

    // Should list both EPs in tooltip
    runReadActionBlocking {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    "<html><body>com.intellij.myMultipleEPs1<br>com.intellij.myMultipleEPs2<br></body></html>",
                                                    DevkitCoreIcons.Gutter.ExtensionPoint, "extensionPoint", "extensionPoint")
    }
  }

  /**
   * Copies `extensionPointDeclarationEPs.xml` and checks that [filePath] has the gutter of the single extension point [epFqn].
   */
  fun assertSingleEPDeclaration(filePath: String, epFqn: String) {
    val pluginXmlFile = fixture.copyFileToProject("extensionPointDeclarationEPs.xml")
    runReadActionBlocking {
      val pluginPsiFile = PsiManager.getInstance(fixture.project).findFile(pluginXmlFile)
      assertNotNull(pluginPsiFile)

      val expectedTagPosition = pluginPsiFile!!.text.indexOf("<extensionPoint name=\"" + StringUtil.substringAfterLast(epFqn, ".") + "\"")
      assertFalse(expectedTagPosition == -1)
    }

    val gutter = fixture.findGutter(filePath)
    runReadActionBlocking {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter, "<html><body>$epFqn<br></body></html>",
                                                    DevkitCoreIcons.Gutter.ExtensionPoint, "extensionPoint")
    }
  }
}

/**
 * Creates an [ExtensionPointDeclarationFixture] with a new heavy project for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. [extension] is the extension of the test data class files, with the dot.
 */
fun extensionPointDeclarationFixture(testDataPath: String, extension: String): TestFixture<ExtensionPointDeclarationFixture> =
  testFixture("extensionPointDeclarationFixture") {
    val fixture = javaModuleCodeInsightFixture(testDataPath, true) { moduleBuilder ->
      moduleBuilder.addLibrary("platform-extensions", PathUtil.getJarPathForClass(ExtensionPointName::class.java))
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList::class.java))
      moduleBuilder.addLibrary("platform-core", PathUtil.getJarPathForClass(LanguageExtension::class.java))
    }.init()
    initialized(ExtensionPointDeclarationFixture(fixture, extension)) {}
  }
