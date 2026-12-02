// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inlayHints

import com.intellij.idea.TestFor
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.inlays.declarative.DeclarativeInlayHintsProviderTestUtil.ProviderTestMode
import com.intellij.testFramework.utils.inlays.declarative.DeclarativeInlayHintsProviderTestUtil.doTestProvider
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.junit5.framework.pyMockInterpreterFixture
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import org.junit.jupiter.api.Test

@TestApplication
@TestFor(issues = ["PY-91608"])
@Subsystems.CodeInsight
@Layers.Functional
class PyLazyImportInlayHintsProviderTest {
  companion object {
    private val tempDir = tempPathFixture()
    private val projectFixture = projectFixture(tempDir, openAfterCreation = true)
    private val pyProject = projectFixture.pyProjectFixture(tempDir)

    @Suppress("unused")
    private val interpreter = projectFixture.pyMockInterpreterFixture(pyProject) { PythonMockSdk.create(LanguageLevel.getLatest()) }
  }

  private val myFixture by codeInsightFixture(projectFixture, tempDir)

  @Test
  fun `test plain import listed in lazy modules`(): Unit = doTest("""
    __lazy_modules__ = ['foo']
    /*<# lazy  #>*/import foo
  """)

  @Test
  fun `test from import listed in lazy modules`(): Unit = doTest("""
    __lazy_modules__ = ['foo.bar']
    /*<# lazy  #>*/from foo.bar import baz
  """)

  @Test
  fun `test no hint when not listed`(): Unit = doTest("""
    __lazy_modules__ = ['foo']
    import bar
  """, verifyHintsPresence = false)

  @Test
  fun `test no hint when already has lazy keyword`(): Unit = doTest("""
    __lazy_modules__ = ['foo']
    lazy import foo
  """, verifyHintsPresence = false)

  private fun doTest(text: String, verifyHintsPresence: Boolean = true) {
    doTestProvider(myFixture,
      "test.py",
      text.trimIndent(),
      PyLazyImportInlayHintsProvider(),
      emptyMap(),
      verifyHintsPresence = verifyHintsPresence,
      testMode = ProviderTestMode.SIMPLE
    )
  }
}
