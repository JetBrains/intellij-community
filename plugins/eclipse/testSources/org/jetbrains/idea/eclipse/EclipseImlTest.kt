// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.eclipse

import com.intellij.testFramework.addApplicationLevelLibrary
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.rules.TestNameExtension
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@TestApplication
class EclipseImlTest {
  private val tempDir = vfsDeletedTempPathFixture()

  @JvmField
  @RegisterExtension
  val testName = TestNameExtension()

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val disposable = disposableFixture()

  @Test
  fun testWorkspaceOnly() {
    doTest()
  }

  @Test
  fun testSrcBinJREProject() {
    doTest()
  }

  @Test
  fun testEmptySrc() {
    doTest()
  }

  @Test
  fun testEmpty() {
    doTest()
  }

  @Test
  fun testRoot() {
    doTest()
  }

  @Test
  fun testResolvedGlobalLibrary() {
    projectFixture.get().addApplicationLevelLibrary("globalLib", disposable.get())
    doTest()
  }

  @Test
  fun testUnresolvedUserLibrary() {
    doTest()
  }

  @Test
  fun testResolvedVariables() {
    doTest(setupPathVariables = true)
  }

  @Test
  fun testResolvedVarsInIml() {
    doTest(true, "linked")
  }

  @Test
  fun testResolvedVarsInOutputImlCheck() {
    doTest(true, "linked")
  }

  @Test
  fun testResolvedVarsInLibImlCheck() {
    doTest(true, "linked")
  }


  private fun doTest(setupPathVariables: Boolean = false, testDataDir: String = "iml") {
    val testDataRoot = eclipseTestDataRoot
    val testRoot = testDataRoot.resolve(testDataDir).resolve(testName.methodName.removePrefix("test").decapitalize())
    val commonRoot = testDataRoot.resolve("common").resolve("testModuleWithClasspathStorage")

    checkConvertToStandardStorage(listOf(testRoot, commonRoot), tempDir.get(), testRoot.resolve("expected").resolve("expected.iml"),
                                  setupPathVariables, listOf("test" to "test/test"))
  }
}