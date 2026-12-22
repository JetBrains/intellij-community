// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.Dispatchers
import org.intellij.lang.annotations.Language
import org.jetbrains.idea.devkit.inspections.remotedev.MissingFrontendOrBackendRuntimeDependencyInspection
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
internal class MissingFrontendOrBackendRuntimeDependencyInspectionTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  private val project get() = myFixture.project

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(MissingFrontendOrBackendRuntimeDependencyInspection())
  }

  @Test
  fun testReportFrontendDependency() = testReportDependency("frontend")
  @Test
  fun testReportBackendDependency() = testReportDependency("backend")

  @Test
  fun testReportFrontendDependencyWhenDependenciesElementDoesNotExist() =
    testReportDependencyWhenDependenciesElementDoesNotExist("frontend")

  @Test
  fun testReportBackendDependencyWhenDependenciesElementDoesNotExist() = testReportDependencyWhenDependenciesElementDoesNotExist("backend")

  @Test
  fun testShouldNotReportCorrectFrontendDependency() = testShouldNotReportCorrectDependency("frontend")
  @Test
  fun testShouldNotReportCorrectBackendDependency() = testShouldNotReportCorrectDependency("backend")

  @Test
  fun testShouldNotReportCorrectTransitiveFrontendDependency() = testShouldNotReportCorrectTransitiveDependency("frontend")
  @Test
  fun testShouldNotReportCorrectTransitiveBackendDependency() = testShouldNotReportCorrectTransitiveDependency("backend")

  @Test
  fun testShouldNotReportInCoreFrontendModule() = testShouldNotReportInCoreModule("frontend")
  @Test
  fun testShouldNotReportInCoreBackendModule() = testShouldNotReportInCoreModule("backend")

  @Test
  fun testShouldNotReportInNotIntellijFrontendModule() = testShouldNotReportInNotIntellijModule("frontend")
  @Test
  fun testShouldNotReportInNotIntellijBackendModule() = testShouldNotReportInNotIntellijModule("backend")

  @Test
  fun testShouldNotReportInFrontendModuleInPluginXml() = testShouldNotReportInPluginXml("frontend")
  @Test
  fun testShouldNotReportInBackendModuleInPluginXml() = testShouldNotReportInPluginXml("backend")

  @Test
  fun testShouldNotCrashOnCyclicDependencyInFrontend() = testShouldNotCrashOnCyclicDependency("frontend")
  @Test
  fun testShouldNotCrashOnCyclicDependencyInBackend() = testShouldNotCrashOnCyclicDependency("backend")

  @Test
  fun testShouldNotReportInLightFrontendModuleWithBackendSuffix() {
    val testedFile = myFixture.addXmlFile("intellij.test.feature.backend.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  @Test
  fun testShouldNotReportInLightBackendModuleWithOnlyMarker() {
    val testedFile = myFixture.addXmlFile("intellij.test.feature.backend.baseline.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend.baseline"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testReportDependency(frontendOrBackend: String) {
    val testedFile = myFixture.addXmlFile("intellij.test.feature.$frontendOrBackend.xml", """
      <idea-plugin>
        <<error descr="The name of the current module 'intellij.test.feature.$frontendOrBackend' ends with '.$frontendOrBackend', but the dependency on 'intellij.platform.$frontendOrBackend' is missing">dependencies</error>>
          <!-- no dependency -->
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testReportDependencyWhenDependenciesElementDoesNotExist(frontendOrBackend: String) {
    val testedFile = myFixture.addXmlFile("intellij.test.feature.$frontendOrBackend.xml", """
      <<error descr="The name of the current module 'intellij.test.feature.$frontendOrBackend' ends with '.$frontendOrBackend', but the dependency on 'intellij.platform.$frontendOrBackend' is missing">idea-plugin</error>>
        <!-- no <dependencies> -->
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testShouldNotReportCorrectDependency(frontendOrBackend: String) {
    val testedFile = myFixture.addXmlFile("intellij.test.feature.$frontendOrBackend.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.$frontendOrBackend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testShouldNotReportCorrectTransitiveDependency(frontendOrBackend: String) {
    addModule("intellij.transitive.dependency")
    myFixture.addXmlFile("intellij.transitive.dependency/intellij.transitive.dependency.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.$frontendOrBackend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    val testedFile = myFixture.addXmlFile("intellij.test.feature.$frontendOrBackend.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.transitive.dependency"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testShouldNotReportInCoreModule(frontendOrBackend: String) {
    val testedFile = myFixture.addXmlFile("intellij.platform.$frontendOrBackend.xml", """
      <idea-plugin>
          <!-- no dependency -->
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testShouldNotReportInNotIntellijModule(frontendOrBackend: String) {
    val testedFile = myFixture.addXmlFile("notintellij.platform.$frontendOrBackend.xml", """
      <idea-plugin>
          <!-- no dependency -->
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testShouldNotReportInPluginXml(frontendOrBackend: String) {
    addModule("intellij.test.$frontendOrBackend")
    val testedFile = myFixture.addXmlFile("intellij.platform.$frontendOrBackend/plugin.xml", """
      <idea-plugin>
        <dependencies>
          <!-- no dependency -->
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun testShouldNotCrashOnCyclicDependency(frontendOrBackend: String) {
    addModule("intellij.transitive.dependency")
    myFixture.addXmlFile("intellij.transitive.dependency/intellij.transitive.dependency.xml", """
      <idea-plugin>
        <dependencies>
          <module name="intellij.test.cyclic.$$frontendOrBackend"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    val testedFile = myFixture.addXmlFile("intellij.test.cyclic.$frontendOrBackend/intellij.test.cyclic.$frontendOrBackend.xml", """
      <idea-plugin>
        <<error descr="The name of the current module 'intellij.test.cyclic.$frontendOrBackend' ends with '.$frontendOrBackend', but the dependency on 'intellij.platform.$frontendOrBackend' is missing">dependencies</error>>
          <module name="intellij.transitive.dependency"/>
        </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
    testHighlighting(testedFile)
  }

  private fun addModule(moduleName: String) {
    PsiTestUtil.addModule(
      project,
      PluginModuleType.getInstance(),
      moduleName,
      myFixture.tempDirFixture.findOrCreateDir(moduleName)
    )
  }

  private fun testHighlighting(testedFile: PsiFile) {
    runInEdtAndWait { myFixture.openFileInEditor(testedFile.virtualFile) }
    myFixture.checkHighlighting(true, true, true)
  }
}

@TestApplication
internal class MissingFrontendOrBackendRuntimeDependencyFixTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(MissingFrontendOrBackendRuntimeDependencyInspection())
  }

  @Test
  fun testAddingFrontendDependency() = testAddingDependency("frontend")
  @Test
  fun testAddingBackendDependency() = testAddingDependency("backend")

  @Test
  fun testAddingFrontendDependencyWhenDependenciesElementDoesNotExist() =
    testAddingDependencyWhenDependenciesElementDoesNotExist("frontend")

  @Test
  fun testAddingBackendDependencyWhenDependenciesElementDoesNotExist() = testAddingDependencyWhenDependenciesElementDoesNotExist("backend")

  private fun testAddingDependency(frontendOrBackend: String) {
    doTest(
      frontendOrBackend,
      "intellij.test.feature.$frontendOrBackend.xml",
      """
      <idea-plugin>
          <depend<caret>encies>
              <!-- no dependency -->
          </dependencies>
      </idea-plugin>
      """.trimIndent()
    )
  }

  private fun testAddingDependencyWhenDependenciesElementDoesNotExist(frontendOrBackend: String) {
    doTest(
      frontendOrBackend,
      "intellij.test.feature.$frontendOrBackend.xml",
      """
      <idea-<caret>plugin>
          <!-- no dependency -->
      </idea-plugin>
      """.trimIndent()
    )
  }

  private fun doTest(
    frontendOrBackend: String,
    fileName: String,
    @Language("XML") before: String,
  ) {
    val testedFile = myFixture.addXmlFile(fileName, before)
    myFixture.configureFromExistingVirtualFile(testedFile.virtualFile)
    val intention = myFixture.findSingleIntention(addRuntimeDependencyFixName(frontendOrBackend))
    timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(intention)
    }

    val fileText = runReadActionBlocking { FileDocumentManager.getInstance().getDocument(testedFile.virtualFile)!!.text }
    assertTrue(fileText.contains("<!-- no dependency -->"))
    assertTrue(fileText.contains("<dependencies>"))
    assertTrue(fileText.contains("intellij.platform.$frontendOrBackend"))
  }
}

private fun CodeInsightTestFixture.addXmlFile(relativePath: String, @Language("XML") fileText: String): PsiFile {
  return this.addFileToProject(relativePath, fileText)
}

private fun addRuntimeDependencyFixName(frontendOrBackend: String): String {
  val kindName = frontendOrBackend.replaceFirstChar { it.uppercaseChar() }
  return "Make module 'intellij.test.feature.$frontendOrBackend' work in '$kindName' only"
}
