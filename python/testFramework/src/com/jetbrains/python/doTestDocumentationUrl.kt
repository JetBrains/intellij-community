// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python

import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.junit.jupiter.api.Assertions.assertEquals

private fun getDocUrl(element: PsiElement, originalElement: PsiElement): String? {
  val provider = DocumentationManager.getProviderFromElement(element)

  val urls = provider.getUrlFor(element, originalElement)

  assertEquals(1, urls!!.size)
  return urls[0]
}

fun configureByText(text: String, fixture: CodeInsightTestFixture): Pair<PsiElement?, PsiElement?> {
  fixture.configureByText("doc_url_test.py", text)

  val originalElement = fixture.file.findElementAt(fixture.caretOffset)

  var element: PsiElement?
  val ref = fixture.getReferenceAtCaretPosition()
  if (ref != null) {
    element = ref.resolve()

    if (element == null) {
      element = ref.element
    }
  }
  else {
    element = originalElement
  }
  return Pair(originalElement, element)
}

fun doTestDocumentationUrl(text: String,
                           expectedUrl: String,
                           fixture: CodeInsightTestFixture) {
  val pair = configureByText(text, fixture)

  val originalElement = pair.first
  val element: PsiElement? = pair.second

  assertEquals(expectedUrl, getDocUrl(element!!, originalElement!!))
}
