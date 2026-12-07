// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.utils

import com.intellij.codeInsight.daemon.impl.LazyQuickFixUpdaterImpl
import com.intellij.codeInsight.intention.AbstractIntentionAction
import com.intellij.codeInsight.quickfix.LazyQuickFixUpdater
import com.intellij.lang.LanguageAnnotators
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPlainText
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * [IntentionActionUtils.invokeQuickFix] must find a lazy quick fix of the given highlighting even when the daemon has not computed it yet.
 */
@TestApplication
internal class IntentionActionUtilsTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)

    /** The caret stays on the first line while highlighting, so the lazy fix on the second line is not computed by highlighting. */
    private const val TEXT: String = "first line\nfoo marker"
    private const val PROBLEM: String = "marker"
    private const val PROBLEM_DESCRIPTION: String = "lazy problem"
    private const val LAZY_FIX_TEXT: String = "My lazy fix"
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  @Test
  fun `invokeQuickFix waits for lazy quick fixes`() = timeoutRunBlocking(60.seconds) {
    val disposable = codeInsightFixture.testRootDisposable
    val invoked = AtomicBoolean(false)
    val lazyFix = object : AbstractIntentionAction() {
      override fun getText(): String = LAZY_FIX_TEXT

      override fun startInWriteAction(): Boolean = false

      override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {
        invoked.set(true)
      }
    }
    LazyFixAnnotator.lazyFix = lazyFix
    Disposer.register(disposable) { LazyFixAnnotator.lazyFix = null }
    LanguageAnnotators.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, LazyFixAnnotator(), disposable)
    // the daemon must not compute the lazy fix in the background before invokeQuickFix asks for it
    (LazyQuickFixUpdater.getInstance(project) as LazyQuickFixUpdaterImpl).stopUntil(disposable)

    codeInsightFixture.configureByText("test.txt", TEXT)
    val infos = withContext(Dispatchers.Default) { codeInsightFixture.doHighlighting(HighlightSeverity.ERROR) }
    val info = infos.find { it.description == PROBLEM_DESCRIPTION }
    assertNotNull(info, "annotator must highlight the problem: $infos")
    assertNull(readAction { info!!.findRegisteredQuickFix { descriptor, _ -> descriptor.action.takeIf { it.text == LAZY_FIX_TEXT } } },
               "lazy fix must not be computed before invokeQuickFix")

    withContext(Dispatchers.Default) {
      IntentionActionUtils.invokeQuickFix(codeInsightFixture.editor, info!!, LAZY_FIX_TEXT)
    }

    assertTrue(invoked.get(), "lazy fix must be invoked")
  }

  /** Marks [PROBLEM] as an error with a lazy fix. The daemon creates instances by reflection, so the fix lives in the companion. */
  private class LazyFixAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
      val fix = lazyFix ?: return
      if (element !is PsiPlainText) return
      val start = element.textRange.startOffset + element.text.indexOf(PROBLEM)
      holder.newAnnotation(HighlightSeverity.ERROR, PROBLEM_DESCRIPTION)
        .range(TextRange(start, start + PROBLEM.length))
        .withLazyQuickFix { registrar -> registrar.register(fix) }
        .create()
    }

    companion object {
      @Volatile
      var lazyFix: AbstractIntentionAction? = null
    }
  }
}
