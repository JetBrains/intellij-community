// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.multiverse.anyContext
import com.intellij.codeInsight.quickfix.LazyQuickFixUpdater
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ProperTextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@TestApplication
@Suppress("SuspiciousPackagePrivateAccess")
internal class PassExecutorServiceTest {
  companion object {
    private val projectFixture: TestFixture<Project> = projectFixture(openAfterCreation = true)
  }

  private val fixture: CodeInsightTestFixture by codeInsightModuleFixture(projectFixture)

  enum class Scenario(val expectedRefreshes: List<Int>, val cancellation: String? = null) {
    SINGLE_PASS(listOf(1)),
    MORE_RESULTS(listOf(1, 3)),
    CANCEL_DURING_REFRESH(listOf(1), "Cancel during refresh")
  }

  @ParameterizedTest
  @EnumSource(Scenario::class)
  fun `refresh quick fixes early and coalesce results that arrive during collection`(
    scenario: Scenario,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val finished = CompletableDeferred<String?>()
    val indicator = object : DaemonProgressIndicator() {
      override fun onStop() {
        finished.complete(null)
      }

      override fun onCancelled(reason: String) {
        finished.complete(reason)
      }
    }
    val (file, editor) = withContext(Dispatchers.EDT) {
      val file = fixture.configureByText("test.txt", "text")
      HighlightingSessionImpl.getOrCreateHighlightingSession(file, indicator, ProperTextRange.create(file.textRange))
      file to TextEditorProvider.getInstance().getTextEditor(fixture.editor)
    }
    val firstRefresh = CountDownLatch(1)
    val releaseRefresh = CountDownLatch(1)
    val results = AtomicInteger()
    val refreshes = ConcurrentLinkedQueue<Int>()
    val updater = object : LazyQuickFixUpdater by LazyQuickFixUpdater.getInstance(fixture.project) {
      override fun startComputingNextQuickFixes(psiFile: PsiFile, editor: Editor, visibleRange: ProperTextRange) {
        if (ProgressManager.getInstance().progressIndicator !== indicator) return
        val result = results.get()
        refreshes.add(result)
        if (result == 1) {
          firstRefresh.countDown()
          assertTrue(releaseRefresh.await(10, TimeUnit.SECONDS))
        }
      }
    }
    fixture.project.registerOrReplaceServiceInstance(LazyQuickFixUpdater::class.java, updater, disposable)

    fun pass(id: Int, refresh: Boolean = true, collect: () -> Unit): TextEditorHighlightingPass =
      object : TextEditorHighlightingPass(fixture.project, editor.editor.document, refresh), DumbAware {
        init {
          setId(id)
          setContext(anyContext())
          if (id > 1) setCompletionPredecessorIds(intArrayOf(id - 1))
        }

        override fun doCollectInformation(progress: ProgressIndicator) = collect()
        override fun doApplyInformationToEditor() {}
      }

    val analyzer = DaemonCodeAnalyzer.getInstance(fixture.project) as DaemonCodeAnalyzerImpl
    val executor = PassExecutorService(fixture.project, analyzer)
    try {
      indicator.start()
      ProgressManager.getInstance().executeProcessUnderProgress({
        val first = pass(1) { results.incrementAndGet() }
        val passes = when (scenario) {
          Scenario.SINGLE_PASS -> {
            releaseRefresh.countDown()
            arrayOf(first)
          }
          Scenario.MORE_RESULTS, Scenario.CANCEL_DURING_REFRESH -> arrayOf(
            first,
            pass(2) {
              assertTrue(firstRefresh.await(10, TimeUnit.SECONDS))
              results.incrementAndGet()
            },
            pass(3) { results.incrementAndGet() },
            pass(4, refresh = false) {
              assertEquals(1, executor.allSubmittedPasses.count { it is ShowIntentionsPass })
              scenario.cancellation?.let { indicator.cancel(it) }
              releaseRefresh.countDown()
            },
          )
        }
        executor.submitPasses(anyContext(), file, editor, passes, indicator)
      }, indicator)
      assertEquals(scenario.cancellation, finished.await())
    }
    finally {
      releaseRefresh.countDown()
      executor.dispose()
    }
    assertEquals(scenario.expectedRefreshes, refreshes.toList())
  }
}
