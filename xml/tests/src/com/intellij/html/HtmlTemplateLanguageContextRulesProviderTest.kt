// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.html

import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.context.impl.PolyContextFileVocabulary
import com.intellij.polySymbols.html.HTML_TEMPLATE_LANGUAGE_HTML
import com.intellij.polySymbols.html.KIND_HTML_TEMPLATE_LANGUAGE
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Checks that the HTML support declares its value of [KIND_HTML_TEMPLATE_LANGUAGE] without the JavaScript plugin.
 */
@TestApplication
class HtmlTemplateLanguageContextRulesProviderTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun `a context file knows plain HTML and the project does not select it`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("index.html", "").virtualFile
    val names = readAction { PolyContextFileVocabulary.create(myFixture.project, file.parent).names }
    assertEquals(setOf(HTML_TEMPLATE_LANGUAGE_HTML), names[KIND_HTML_TEMPLATE_LANGUAGE])
    assertNull(readAction { PolyContext.get(KIND_HTML_TEMPLATE_LANGUAGE, file, myFixture.project) })
  }
}
