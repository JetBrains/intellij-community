// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.lookup.impl

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupEx
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.lookup.LookupManagerListener
import com.intellij.codeInsight.lookup.LookupPresentation
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class LookupPresentationTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  private val preferredElement = "element1"

  @Test
  fun `test default ordering (most preferred are first)`() {
    testPreferredElementPosition(expectedPosition = 0)
  }

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `test customized ordering (most preferred are last)`() {
    myFixture.project.messageBus.connect(disposable).subscribe(LookupManagerListener.TOPIC, LookupManagerListener { _, newLookup ->
      (newLookup as? LookupEx)?.presentation = LookupPresentation.Builder().withMostRelevantOnTop(false).build()
    })
    testPreferredElementPosition(expectedPosition = 2)
  }

  private fun testPreferredElementPosition(expectedPosition: Int) = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "")
    val elements = createLookupElements()
    withContext(Dispatchers.EDT) {
      val lookup = LookupManager.getInstance(myFixture.project).showLookup(myFixture.editor, *elements) as LookupImpl
      assertEquals(expectedPosition, lookup.selectedIndex, "Incorrect selected lookup item index")
      val selectedElement = lookup.list.model.getElementAt(lookup.selectedIndex) as LookupElement
      assertEquals(preferredElement, selectedElement.lookupString, "Incorrect selected lookup item")
      lookup.hide()
    }
  }

  private fun createLookupElements(): Array<LookupElement> {
    return arrayOf(
      LookupElementBuilder.create(preferredElement),
      LookupElementBuilder.create("element2"),
      LookupElementBuilder.create("element3")
    )
  }
}
