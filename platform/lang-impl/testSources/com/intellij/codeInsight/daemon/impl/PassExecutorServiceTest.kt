// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeHighlighting.Pass
import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.codeInsight.daemon.LineMarkerProviders
import com.intellij.codeInsight.multiverse.anyContext
import com.intellij.codeInsight.quickfix.LazyQuickFixUpdater
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileTypes.PlainTextLanguage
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
import org.junit.jupiter.api.Test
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

  /**
   * [DaemonCodeAnalyzer.restart] marks the file dirty and then cancels the session. The test lets the line marker pass finish
   * between these two steps. The next session must see the dirty file, because the markers of the finished pass can be outdated.
   */
  @Test
  fun `line marker pass that finishes during a restart leaves the file dirty`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val indicator = DaemonProgressIndicator()
    val (file, editor) = withContext(Dispatchers.EDT) {
      val file = fixture.configureByText("test.txt", "text")
      HighlightingSessionImpl.getOrCreateHighlightingSession(file, indicator, ProperTextRange.create(file.textRange))
      file to TextEditorProvider.getInstance().getTextEditor(fixture.editor)
    }
    val document = editor.editor.document
    val markersRequested = CountDownLatch(1)
    val markedDirty = CountDownLatch(1)
    val markersCollected = CountDownLatch(1)
    LineMarkerProviders.getInstance().addExplicitExtension(PlainTextLanguage.INSTANCE, LineMarkerProvider {
      if (ProgressManager.getInstance().progressIndicator === indicator) {
        markersRequested.countDown()
        assertTrue(markedDirty.await(10, TimeUnit.SECONDS))
      }
      null
    }, disposable)

    val analyzer = DaemonCodeAnalyzer.getInstance(fixture.project) as DaemonCodeAnalyzerImpl
    val fileStatusMap = analyzer.fileStatusMap
    // The daemon has a status for a file after the first finished pass.
    fileStatusMap.markFileUpToDate(document, anyContext(), Pass.UPDATE_ALL, indicator)
    val executor = PassExecutorService(fixture.project, analyzer)
    try {
      indicator.start()
      ProgressManager.getInstance().executeProcessUnderProgress({
        val lineMarkersPass = ReadAction.computeBlocking<TextEditorHighlightingPass, RuntimeException> {
          LineMarkersPassFactory().createHighlightingPass(file, editor.editor)
        }
        lineMarkersPass.id = Pass.LINE_MARKERS
        lineMarkersPass.context = anyContext()
        // The executor starts a dependent pass only after the EDT applies this one, so the wrapper reports the end of the collection.
        val pass = object : TextEditorHighlightingPass(fixture.project, document, false), DumbAware {
          init {
            id = Pass.LINE_MARKERS
            context = anyContext()
          }

          override fun doCollectInformation(progress: ProgressIndicator) {
            lineMarkersPass.collectInformation(progress)
            markersCollected.countDown()
          }

          override fun doApplyInformationToEditor() {}
        }
        executor.submitPasses(anyContext(), file, editor, arrayOf(pass), indicator)
      }, indicator)
      withContext(Dispatchers.IO) { assertTrue(markersRequested.await(10, TimeUnit.SECONDS)) }
      withContext(Dispatchers.EDT) {
        fileStatusMap.markWholeFileScopeDirty(document, "restart")
        markedDirty.countDown()
        assertTrue(markersCollected.await(10, TimeUnit.SECONDS))
        indicator.cancel("restart")
      }
    }
    finally {
      markedDirty.countDown()
      executor.dispose()
    }
    val dirtyScope = readAction { fileStatusMap.getFileDirtyScope(document, anyContext(), file, Pass.LINE_MARKERS) }
    assertEquals(file.textRange, dirtyScope)
  }
}
