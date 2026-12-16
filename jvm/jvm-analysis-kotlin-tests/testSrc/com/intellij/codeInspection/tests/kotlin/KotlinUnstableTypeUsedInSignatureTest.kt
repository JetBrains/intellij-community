package com.intellij.codeInspection.tests.kotlin

import com.intellij.codeInspection.UnstableTypeUsedInSignatureInspection
import com.intellij.jvm.analysis.KotlinJvmAnalysisTestUtil
import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.PathUtil
import org.jetbrains.annotations.ApiStatus
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
@TestDataPath("\$CONTENT_ROOT/testData/codeInspection/unstableTypeUsedInSignature")
class KotlinUnstableTypeUsedInSignatureTest {
  private val myFixture by javaModuleCodeInsightFixture(
    PathManager.getCommunityHomePath().replace(File.separatorChar, '/') +
    KotlinJvmAnalysisTestUtil.TEST_DATA_PROJECT_RELATIVE_BASE_PATH + "/codeInspection/unstableTypeUsedInSignature",
    tune = { it.addLibrary("util", PathUtil.getJarPathForClass(ApiStatus.Experimental::class.java)) },
  )

  @BeforeEach
  fun setUp() {
    val inspection = UnstableTypeUsedInSignatureInspection()
    inspection.unstableApiAnnotations.clear()
    inspection.unstableApiAnnotations.add(ApiStatus.Experimental::class.java.canonicalName)
    myFixture.enableInspections(inspection)
    configureAnnotatedFiles()
  }

  private fun configureAnnotatedFiles() {
    listOf(
      "experimentalPackage/ClassInExperimentalPackage.java",
      "experimentalPackage/package-info.java",
      "experimentalPackage/NoWarnings.java",
      "test/ExperimentalClass.java"
    ).forEach { myFixture.copyFileToProject(it) }
  }

  @Test
  fun `test kotlin missing unstable annotation`() {
    myFixture.testHighlighting("UnstableTypeUsedInSignature.kt")
    myFixture.testHighlighting("UnstableTypeUsedInTypeParameter.kt")
  }

  @Test
  fun `test java missing unstable annotation`() {
    myFixture.testHighlighting("UnstableTypeUsedInSignature.java")
    myFixture.testHighlighting("UnstableTypeUsedInTypeParameter.java")
  }

  @Test
  fun `test java no extra warnings are produced`() {
    myFixture.testHighlighting("noWarnings/NoWarningsAlreadyMarked.java")
    myFixture.testHighlighting("noWarnings/NoWarningsInaccessible.java")
    myFixture.testHighlighting("noWarnings/NoWarningsMembersAlreadyMarked.java")
  }

  @Test
  fun `test kotlin no extra warnings are produced`() {
    myFixture.testHighlighting("noWarnings/NoWarningsAlreadyMarked.kt")
    myFixture.testHighlighting("noWarnings/NoWarningsInaccessible.kt")
  }

  @Test
  fun `test no warnings produced in experimental package`() {
    myFixture.testHighlighting("experimentalPackage/NoWarnings.java")
  }

}