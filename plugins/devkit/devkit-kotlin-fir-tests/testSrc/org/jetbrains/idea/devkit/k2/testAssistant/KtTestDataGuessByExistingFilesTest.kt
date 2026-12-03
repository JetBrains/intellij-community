// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.testAssistant

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.projectRoots.ex.JavaSdkUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.writeChild
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.idea.devkit.testAssistant.TestDataFile
import org.jetbrains.idea.devkit.testAssistant.TestDataGuessByExistingFilesUtil
import org.jetbrains.idea.devkit.testAssistant.testDataPathFixture
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Test data guessing for Kotlin test methods declared with a backtick name, e.g. `` fun `test my-data`() ``,
 * where the test name is separated from the `test` prefix with a space.
 */
@TestApplication
class KtTestDataGuessByExistingFilesTest {
  private val testData by testDataPathFixture(PathManager.getHomePath()) { moduleBuilder ->
    moduleBuilder.addLibrary("junit4", JavaSdkUtil.getJunit4JarPath())
  }
  private val myFixture get() = testData.fixture

  private lateinit var resourcesRoot: VirtualFile

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking {
    resourcesRoot = WriteAction.computeAndWait<VirtualFile, Exception> { testData.contentRoot.createChildDirectory(this, "resources") }
    PsiTestUtil.addSourceRoot(myFixture.module, resourcesRoot, JavaResourceRootType.RESOURCE)
    withContext(Dispatchers.EDT) {
      ConfigLibraryUtil.configureKotlinRuntime(myFixture.module)
    }
  }

  @Test
  fun testBacktickTestName() {
    resourcesRoot.writeChild("alias-bound-unsound.rs", "fn main() {}")
    resourcesRoot.writeChild("alias-bound-unsound.stderr", "error[E0275]")

    myFixture.configureByText("SomeKotlinTest.kt", """
      import org.junit.Test

      class SomeKotlinTest {
        @Test
        fun `test alias-bound-unsound`() {
        }
      }
    """.trimIndent())
    runReadActionBlocking {
      val testMethods = myFixture.findClass("SomeKotlinTest").findMethodsByName("test alias-bound-unsound", false).toList()
      assertEquals(1, testMethods.size, testMethods.toString())
      val testMethod = testMethods.single()

      val result = TestDataGuessByExistingFilesUtil.collectTestDataByExistingFiles(testMethod, null)
      assertEquals(setOf("alias-bound-unsound.rs", "alias-bound-unsound.stderr"), result.map(TestDataFile::getName).toSet())
    }
  }
}
