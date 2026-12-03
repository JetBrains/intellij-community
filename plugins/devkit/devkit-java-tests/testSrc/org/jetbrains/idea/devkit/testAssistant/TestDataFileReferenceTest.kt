// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.devkit.testAssistant

import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.writeChild
import org.junit.jupiter.api.Test

@TestApplication
class TestDataFileReferenceTest {
  private val testData by testDataReferenceFixture(PathManager.getHomePath())
  private val myFixture get() = testData.fixture

  @Test
  fun testDataFileResolve() {
    val javaFile = testData.contentRootSubdir.writeChild("TestClass.java", "some java code here")

    myFixture.configureByText("ATest.java", """
      import com.intellij.testFramework.fixtures.LightCodeInsightFixtureTestCase;

      @com.intellij.testFramework.TestDataPath("${"\$"}CONTENT_ROOT/contentRootSubdir/")
      public class ATest extends LightCodeInsightFixtureTestCase {
        protected void doTest() {
          configureByFile("TestClass.java");
        }

        void configureByFile(@com.intellij.testFramework.TestDataFile String file){}
      }
    """.trimIndent())

    testData.assertResolvedTo(javaFile, "TestClass.java")
  }

  @Test
  fun testRelativePathDataFileResolve() {
    val dir = VfsTestUtil.createDir(testData.contentRootSubdir, "bar")
    val javaFile = dir.writeChild("TestClass.java", "some java code here")

    myFixture.configureByText("ATest.java", """
      import com.intellij.testFramework.fixtures.LightCodeInsightFixtureTestCase;

      @com.intellij.testFramework.TestDataPath("${"\$"}CONTENT_ROOT/contentRootSubdir/")
      public class ATest extends LightCodeInsightFixtureTestCase {
        protected void doTest() {
          configureByFile("bar/TestClass.java");
        }

        void configureByFile(@com.intellij.testFramework.TestDataFile String file){}
      }
    """.trimIndent())

    testData.assertResolvedTo(dir, "bar")
    testData.assertResolvedTo(javaFile, "TestClass.java")
  }

  @Test
  fun testDataFileResolveVarags() {
    val testClass1 = testData.contentRootSubdir.writeChild("TestClass1.java", "some java code here")
    val testClass2 = testData.contentRootSubdir.writeChild("TestClass2.java", "some java code here")

    myFixture.configureByText("ATest.java", """
      import com.intellij.testFramework.fixtures.LightCodeInsightFixtureTestCase;

      @com.intellij.testFramework.TestDataPath("${"\$"}CONTENT_ROOT/contentRootSubdir/")
      public class ATest extends LightCodeInsightFixtureTestCase {
        protected void doTest() {
          configureByFiles("TestClass1.java", "TestClass2.java");
        }

        void configureByFiles(@com.intellij.testFramework.TestDataFile String... files){}
      }
    """.trimIndent())

    testData.assertResolvedTo(testClass1, "TestClass1.java")
    testData.assertResolvedTo(testClass2, "TestClass2.java")
  }

}


