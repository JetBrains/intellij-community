// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.testAssistant

import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.writeChild
import org.jetbrains.idea.devkit.testAssistant.testDataReferenceFixture
import org.junit.jupiter.api.Test

@TestApplication
class KtTestDataReferenceTest {
  private val testData by testDataReferenceFixture(PathManager.getHomePath())
  private val myFixture get() = testData.fixture

  @Test
  fun testRootAndSubdir() {
    myFixture.configureByText("ATest.kt", """
      import com.intellij.testFramework.fixtures.LightCodeInsightFixtureTestCase

      @com.intellij.testFramework.TestDataPath("${"\\\$"}CONTENT_ROOT/contentRootSubdir/")
      class ATest : LightCodeInsightFixtureTestCase {
        protected fun doTest() {
          configureByFile(getTestName(true) + ".java");
        }
      }
    """.trimIndent())

    testData.assertResolvedTo(testData.contentRoot, "CONTENT_ROOT")
    testData.assertResolvedTo(testData.contentRootSubdir, "contentRootSubdir")
  }

  @Test
  fun testDataFileResolve() {
    val javaFile = testData.contentRootSubdir.writeChild("TestClass.java", "some java code here")

    myFixture.configureByText("ATest.kt", """
      import com.intellij.testFramework.fixtures.LightCodeInsightFixtureTestCase

      @com.intellij.testFramework.TestDataPath("${"\\\$"}CONTENT_ROOT/contentRootSubdir/")
      class ATest : LightCodeInsightFixtureTestCase {
        protected fun doTest() {
          configureByFile("TestClass.java");
        }

        fun configureByFile(@com.intellij.testFramework.TestDataFile file: String){}
      }
    """.trimIndent())

    testData.assertResolvedTo(javaFile, "TestClass.java")

  }

}