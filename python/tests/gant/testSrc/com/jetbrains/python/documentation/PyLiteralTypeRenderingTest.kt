// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.documentation

import com.intellij.codeInsight.hint.ShowExpressionTypeHandler
import com.intellij.idea.TestFor
import com.intellij.lang.ExpressionTypeProvider
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.text.StringUtil
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyNamedParameter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Quick documentation and the type info hint show the value of a `Literal` type as text, also when the value looks like HTML.
 */
@Subsystems.QuickDocumentation
@Layers.Functional
@TestFor(classes = [PyTypeRenderer::class], issues = ["PY-95177"])
class PyLiteralTypeRenderingTest : PyCodeInsightTestCase() {

  @Test
  fun `type info hint shows the HTML characters of literal values as text`() {
    myFixture.configureByText("mod.py", """
      from typing import Literal

      def f(x: Literal["<b>bold</b>", "a < b"]):
          expr = x
      """.trimIndent())
    runReadActionBlocking {
      assertEquals("""Literal["<b>bold</b>", "a < b"]""", visibleText(typeInfoHint()))
    }
  }

  @Test
  fun `type info hint shows the HTML characters of a single literal value as text`() {
    myFixture.configureByText("mod.py", """
      from typing import Literal

      def f(x: Literal["<b>bold</b>"]):
          expr = x
      """.trimIndent())
    runReadActionBlocking {
      assertEquals("""Literal["<b>bold</b>"]""", visibleText(typeInfoHint()))
    }
  }

  @Test
  fun `quick documentation shows the HTML characters of literal values as text`() {
    myFixture.configureByText("mod.py", """
      from typing import Literal

      def f(parameter: Literal["<b>bold</b>", "a < b"]):
          pass
      """.trimIndent())
    runReadActionBlocking {
      val parameter = myFixture.findElementByText("parameter", PyNamedParameter::class.java)
      val definition = PythonDocumentationProvider().generateDoc(parameter, parameter)!!.substringAfter("<pre>").substringBefore("</pre>")
      assertEquals("""
        Parameter parameter of mod.f
        parameter: Literal["<b>bold</b>", "a < b"]
        """.trimIndent(), visibleText(definition))
    }
  }

  @Test
  fun `quick documentation keeps the return type on the line of a string literal parameter`() {
    val value = "a".repeat(48)
    myFixture.configureByText("mod.py", """
      from typing import Literal

      def function(x: Literal["$value"]) -> int:
          pass
      """.trimIndent())
    runReadActionBlocking {
      val function = myFixture.findElementByText("function", PyFunction::class.java)
      val definition = PythonDocumentationProvider().generateDoc(function, function)!!.substringAfter("<pre>").substringBefore("</pre>")
      assertEquals("""def function(x: Literal["$value"]) -> int""", visibleText(definition))
    }
  }

  private fun typeInfoHint(): String {
    val expr = myFixture.findElementByText("expr", PyExpression::class.java)
    @Suppress("UNCHECKED_CAST")
    val provider = ShowExpressionTypeHandler.getHandlers(myFixture.project, PythonLanguage.INSTANCE).single() as ExpressionTypeProvider<PyExpression>
    return provider.getInformationHint(expr)
  }

  private fun visibleText(html: String): String =
    StringUtil.unescapeXmlEntities(StringUtil.stripHtml(html.replace("<br/>", "\n"), false))
}
