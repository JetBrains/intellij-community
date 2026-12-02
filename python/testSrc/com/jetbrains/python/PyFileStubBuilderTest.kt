// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ref.GCWatcher
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.impl.PyFileImpl
import com.jetbrains.python.psi.impl.PyStringLiteralDecoder
import com.jetbrains.python.psi.impl.stubs.PyFileStubBuilder
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestFor(classes = [PyFileStubBuilder::class, PyStringLiteralDecoder::class])
@Subsystems.CodeInsight
@Layers.Functional
class PyFileStubBuilderTest : PyCodeInsightTestCase() {

  @Test
  @TestFor(issues = ["PY-94662"])
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
  fun `AST loads again over the stubbed PSI of a Python 2 file with a string in a condition`() = runInEdtAndWait {
    val file = myFixture.addFileToProject("a.py", """
      from __future__ import unicode_literals
      import sys

      if sys.platform == "win32":
          def f():
              pass
    """.trimIndent()) as PyFileImpl
    val function = ReadAction.computeBlocking<PyFunction, RuntimeException> {
      val result = PsiTreeUtil.findChildOfType(file, PyFunction::class.java)!!
      // The stubbed spine binds the PSI to its index in the stub tree. Then the PSI keeps no strong reference to the AST.
      file.stubbedSpine
      result
    }
    ReadAction.runBlocking<RuntimeException> { GCWatcher.tracking(file.treeElement!!).ensureCollected() }
    ReadAction.runBlocking<RuntimeException> {
      assertNull(file.treeElement)
      assertSame(function, PsiTreeUtil.findChildOfType(file, PyFunction::class.java))
    }
  }
}
