// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.inline.completion.event

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.InlineCompletionHandler
import com.intellij.codeInsight.inline.completion.InlineCompletionProvider
import com.intellij.codeInsight.inline.completion.InlineCompletionProviderID
import com.intellij.codeInsight.inline.completion.InlineCompletionRequest
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSingleSuggestion
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestionUpdateManager
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestionUpdateManager.UpdateResult
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionVariant
import com.intellij.codeInsight.inline.completion.testInlineCompletion
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
internal class InlineCompletionBackspaceTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun `test backspace with inline completion`() = myFixture.testInlineCompletion {
    init(PlainTextFileType.INSTANCE, "first  <caret>")
    val provider = MyProvider("second", triggerOnBackspace = true)
    InlineCompletionHandler.registerTestHandler(provider, myFixture.testRootDisposable)
    backSpace()
    delay()
    assertInlineRender("second")
    typeChar('s')
    assertInlineRender("econd")
    backSpace()
    delay() // a new session is started
    assertInlineRender("second")
  }

  private class MyProvider(
    private val suggestion: String,
    private val triggerOnBackspace: Boolean,
  ) : InlineCompletionProvider {

    override val id: InlineCompletionProviderID = InlineCompletionProviderID("MyProvider")

    override fun isEnabled(event: InlineCompletionEvent): Boolean {
      return event is InlineCompletionEvent.DirectCall || (triggerOnBackspace && event is InlineCompletionEvent.Backspace)
    }

    override suspend fun getSuggestion(request: InlineCompletionRequest): InlineCompletionSuggestion {
      return InlineCompletionSingleSuggestion.build {
        emit(InlineCompletionGrayTextElement(suggestion))
      }
    }

    override val suggestionUpdateManager = object : InlineCompletionSuggestionUpdateManager.Default() {
      override fun onBackspace(event: InlineCompletionEvent.Backspace, variant: InlineCompletionVariant.Snapshot): UpdateResult {
        error("Impossible to update a session when backspace is pressed")
      }
    }
  }
}
