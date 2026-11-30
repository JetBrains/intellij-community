// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.backend.providers.calculator

import com.intellij.ide.actions.searcheverywhere.EvaluationResult
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.searchEverywhere.SeFilterState
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import com.intellij.platform.searchEverywhere.SeSessionImpl
import com.intellij.platform.searchEverywhere.presentations.SeBasicItemPresentationImpl
import com.intellij.platform.searchEverywhere.providers.SeProvidersHolder
import com.intellij.platform.searchEverywhere.toProviderId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.datatransfer.DataFlavor
import java.util.UUID

/**
 * [SeCalculatorProvider] answers an arithmetic query with one item, and the selection copies the value to the clipboard.
 */
@TestApplication
class SeCalculatorProviderTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun anExpressionGivesOneResult() = timeoutRunBlocking {
    val items = SeCalculatorProvider().search("2 + 2 * 2")

    val item = items.single()
    assertEquals(EvaluationResult("6", "2 + 2 * 2"), item.result)
    assertEquals(item.result, item.rawObject, "the ML ranking keys the item by its result")
    assertEquals(SeCalculatorItem.WEIGHT, item.weight())
  }

  @Test
  fun aPlainNumberAndANonExpressionGiveNoResult() = timeoutRunBlocking {
    val provider = SeCalculatorProvider()

    assertEquals(emptyList<SeCalculatorItem>(), provider.search("42"), "a plain number")
    assertEquals(emptyList<SeCalculatorItem>(), provider.search("4.2"), "a plain decimal number")
    assertEquals(emptyList<SeCalculatorItem>(), provider.search(""), "an empty query")
    assertEquals(emptyList<SeCalculatorItem>(), provider.search("main"), "a word")
  }

  @Test
  fun thePresentationShowsTheResult() = timeoutRunBlocking {
    val presentation = SeCalculatorProvider().search("1+1").single().presentation() as SeBasicItemPresentationImpl

    assertEquals("Result: 2", presentation.text)
    assertTrue(presentation.description.orEmpty().isNotBlank(), "the hint names the key that copies the result")
  }

  @Test
  fun theSelectionCopiesTheValueAndClosesThePopup() = timeoutRunBlocking {
    val provider = SeCalculatorProvider()
    val item = provider.search("sqrt 64").single()

    assertTrue(provider.itemSelected(item, 0, "sqrt 64"))

    assertEquals("8", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
  }

  @Test
  fun theNewSearchEverywhereUsesTheProviderAndNoLegacyContributor() = timeoutRunBlocking {
    val initEvent = AnActionEvent.createEvent(SimpleDataContext.getProjectContext(project), null, "", ActionUiKind.NONE, null)
    val holder = SeProvidersHolder.initialize(initEvent, project, SeSessionImpl(UUID.randomUUID().toString()), "Test", true)
    Disposer.register(disposable, holder)

    val providerId = SeProviderIdUtils.CALCULATOR_ID.toProviderId()
    assertInstanceOf(SeCalculatorProvider::class.java, holder.get(providerId, isAllTab = true)?.provider)
    assertFalse(providerId in holder.legacyContributors.allTab, "the new Search Everywhere must not create the legacy contributor")
  }

  private suspend fun SeCalculatorProvider.search(query: String): List<SeCalculatorItem> {
    val items = mutableListOf<SeCalculatorItem>()
    collectItems(SeParams(query, SeFilterState.Empty)) { item ->
      items.add(item as SeCalculatorItem)
      true
    }
    return items
  }
}
