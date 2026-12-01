// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json

import com.intellij.json.editor.folding.JsonFoldingBuilder
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

@TestApplication
class JsonInjectedFoldingCancellationTest {
  companion object {
    private val projectFixture = codeInsightProjectFixture()

    private const val OBJECT_COUNT = 100
  }

  private val fixture by codeInsightFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun registerInjector() {
    MultiHostInjector.MULTIHOST_INJECTOR_EP_NAME.getPoint(fixture.project).registerExtension(BlockCommentJsonInjector(), disposable)
  }

  @Test
  fun `folding of injected JSON builds a region for each multiline object`() = timeoutRunBlocking {
    val injectedFile = configureInjectedJson()
    val regionCount = readAction {
      val document = PsiDocumentManager.getInstance(fixture.project).getDocument(injectedFile)!!
      JsonFoldingBuilder().buildFoldRegions(injectedFile.node, document).size
    }
    assertEquals(2 * OBJECT_COUNT + 1, regionCount)
  }

  @Test
  fun `folding of injected JSON stops when a write action is pending`() = timeoutRunBlocking(30.seconds) {
    val injectedFile = configureInjectedJson()
    val document = readAction { PsiDocumentManager.getInstance(fixture.project).getDocument(injectedFile)!! }
    val indicator = EmptyProgressIndicator()
    val passStarted = CompletableDeferred<Unit>()

    val passCompleted = async(Dispatchers.Default) {
      ProgressManager.getInstance().runInReadActionWithWriteActionPriority(
        { JsonFoldingBuilder().buildFoldRegions(injectedFile.node, CancelAwaitingDocument(document, indicator, passStarted)) },
        indicator,
      )
    }
    passStarted.await()
    edtWriteAction {}

    assertTrue(indicator.isCanceled, "The pending write action must cancel the indicator of the fold pass")
    assertFalse(passCompleted.await(), "The fold pass must stop when its indicator is canceled")
  }

  private suspend fun configureInjectedJson(): PsiFile {
    withContext(Dispatchers.EDT) {
      fixture.configureByText("host.json", "/*\n${bigJson()}\n*/\n{}")
    }
    return readAction {
      val comment = PsiTreeUtil.findChildOfType(fixture.file, PsiComment::class.java)!!
      val injected = InjectedLanguageManager.getInstance(fixture.project).getInjectedPsiFiles(comment)
      injected!!.single().first as PsiFile
    }
  }

  private fun bigJson(): String = (0 until OBJECT_COUNT).joinToString(",\n", "[\n", "\n]") { i ->
    "  {\n    \"id\": $i,\n    \"items\": [\n      $i,\n      ${i + 1}\n    ]\n  }"
  }

  /**
   * Delegates to [delegate]. The first [getLineNumber] call completes [started] and waits until [indicator] is canceled.
   * So the fold pass is in progress when the write action arrives.
   */
  private class CancelAwaitingDocument(
    private val delegate: Document,
    private val indicator: ProgressIndicator,
    private val started: CompletableDeferred<Unit>,
  ) : Document by delegate {
    override fun getLineNumber(offset: Int): Int {
      if (started.complete(Unit)) {
        val deadline = System.nanoTime() + 10.seconds.inWholeNanoseconds
        while (!indicator.isCanceled && System.nanoTime() < deadline) {
          Thread.sleep(1)
        }
      }
      return delegate.getLineNumber(offset)
    }
  }

  /** Injects JSON into the text between the delimiters of a block comment. */
  private class BlockCommentJsonInjector : MultiHostInjector {
    override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
      if (context !is PsiComment || context !is PsiLanguageInjectionHost || context.tokenType != JsonElementTypes.BLOCK_COMMENT) return
      registrar.startInjecting(JsonLanguage.INSTANCE)
        .addPlace(null, null, context, TextRange(2, context.textLength - 2))
        .doneInjecting()
    }

    override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(PsiComment::class.java)
  }
}
