// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@TestApplication
class RestTitleAnnotatorTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun `test underline match overline`() {
    doTest("----------------\n" +
           "``a_function()``\n" +
           "----------------\n")
  }

  @Test
  fun `test no overline`() {
    doTest("``a_function()``\n" +
                  "----------------\n")
  }

  @Test
  fun `test overline shorter`() {
    doTest("<warning descr=\"Overline length must match the underline\">```````````\n" +
           "``a_function()``\n" +
           "----------------\n" +
           "</warning>")
  }

  @Test
  fun `test underline shorter`() {
    doTest("<warning descr=\"Overline length must match the underline\">````````````````\n" +
           "``a_function()``\n" +
           "------\n" +
           "</warning>")
  }

  @Test
  fun `test different adornments`() {
    doTest("````````````````\n" +
           "``a_function()``\n" +
           "----------------")
  }

  @Test
  fun `test short under and overline`() {
    doTest("````````````````\n" +
           "``a_function()``\n" +
           "----------------")
  }

  private fun doTest(fileText: String): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.configureByText(RestFileType.INSTANCE, fileText)
      myFixture.checkHighlighting(true, false, false)
    }
  }
}
