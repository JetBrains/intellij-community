// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.search.searches

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.RequestResultProcessor
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UseScopeEnlarger
import com.intellij.psi.search.UsageSearchContext
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.util.Processor
import com.intellij.util.Query
import com.intellij.util.QueryExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The thread and read-action contract that the doc of [ReferencesSearch] states.
 *
 * A test executor registers one word request, so the search runs the real per-file loop of `PsiSearchHelperImpl`
 * on two plain-text files, with no language plugin.
 */
@TestApplication
internal class ReferencesSearchThreadingTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val project by projectFixture

    private const val NEEDLE = "needle"

    /** Two files hold three occurrences of [NEEDLE]. */
    private const val REFERENCE_COUNT = 3

    /** A consumer gives up after this time, so a test fails on an assertion, not on the test timeout. */
    private val SPIN_BOUND = 10.seconds
  }

  private val codeInsightFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  /** Adds the files and the target, and makes [NeedleSearcher] the only executor. */
  private fun setUpSearch(): PsiElement {
    codeInsightFixture.addFileToProject("a.txt", "$NEEDLE and $NEEDLE")
    codeInsightFixture.addFileToProject("b.txt", "one $NEEDLE")
    val target = codeInsightFixture.addFileToProject("target.txt", "the target")
    val executors = listOf<QueryExecutor<PsiReference, ReferencesSearch.SearchParameters>>(NeedleSearcher())
    ExtensionTestUtil.maskExtensions(ReferencesSearch.EP_NAME, executors, disposable)
    return target
  }

  private fun search(target: PsiElement): Query<PsiReference> = ReferencesSearch.search(target, GlobalSearchScope.projectScope(project))

  private val application get() = ApplicationManager.getApplication()

  @Test
  fun `outside a read action the search lets a write action run and finishes`() = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val probe = WriteProbe()
    val found = ConcurrentHashMap.newKeySet<String>()
    val completed = withContext(Dispatchers.Default) {
      search(target).forEach(Processor { reference ->
        found.add(describe(reference))
        probe.waitForWrite()
        true
      })
    }
    assertTrue(completed, "the search must finish after the write action")
    assertEquals(REFERENCE_COUNT, found.size, "all references must arrive: $found")
    probe.assertWriteRanDuringTheSearch()
  }

  @Test
  fun `the platform calls the consumer inside a read action off the EDT`() = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val withoutReadAccess = AtomicInteger()
    val onEdt = AtomicInteger()
    val calls = AtomicInteger()
    withContext(Dispatchers.Default) {
      search(target).forEach(Processor { _ ->
        calls.incrementAndGet()
        if (!application.isReadAccessAllowed) withoutReadAccess.incrementAndGet()
        if (application.isDispatchThread) onEdt.incrementAndGet()
        true
      })
    }
    assertEquals(REFERENCE_COUNT, calls.get())
    assertEquals(0, withoutReadAccess.get(), "the consumer must run inside a read action")
    assertEquals(0, onEdt.get(), "the consumer must run off the EDT")
  }

  @Test
  fun `inside a read action the search holds back a write action until it ends`() = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val writtenAt = AtomicLong()
    val searchEndedAt = AtomicLong()
    val calls = AtomicInteger()
    // a canceled scan thread can still run the consumer when the calling thread scans the file again, so a reference can arrive twice
    val found = ConcurrentHashMap.newKeySet<String>()
    withContext(Dispatchers.Default) {
      ReadAction.run<RuntimeException> {
        search(target).forEach(Processor { reference ->
          found.add(describe(reference))
          if (calls.incrementAndGet() == 1) {
            application.invokeLater({ application.runWriteAction { writtenAt.set(System.nanoTime()) } }, ModalityState.nonModal())
            // let the write action become pending while the search runs
            val deadline = System.nanoTime() + 300.milliseconds.inWholeNanoseconds
            while (System.nanoTime() < deadline) Thread.sleep(1)
          }
          true
        })
        searchEndedAt.set(System.nanoTime())
      }
    }
    withTimeout(10.seconds) {
      while (writtenAt.get() == 0L) delay(10)
    }
    assertEquals(REFERENCE_COUNT, found.size, "the search must find all references with the write action pending: $found")
    assertTrue(writtenAt.get() > searchEndedAt.get(), "the write action must wait for the end of the read action")
  }

  @Test
  fun `outside a read action the search waits for the smart mode`() = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val calls = AtomicInteger()
    val dumbTask = withContext(Dispatchers.Default) { DumbModeTestUtils.startEternalDumbModeTask(project) }
    val ended = AtomicBoolean()
    try {
      val search = async(Dispatchers.Default) {
        search(target).forEach(Processor { _ -> calls.incrementAndGet(); true })
      }
      delay(500.milliseconds)
      assertTrue(search.isActive, "the search must wait for the smart mode")
      assertEquals(0, calls.get(), "no reference must arrive in the dumb mode")

      withContext(Dispatchers.Default) { DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask) }
      ended.set(true)
      assertTrue(search.await())
      assertEquals(REFERENCE_COUNT, calls.get())
    }
    finally {
      if (!ended.get()) {
        withContext(Dispatchers.Default) { DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask) }
      }
    }
  }

  @Test
  fun `inside a read action the search cannot wait for the smart mode`(): Unit = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val calls = AtomicInteger()
    withContext(Dispatchers.Default) {
      val dumbTask = DumbModeTestUtils.startEternalDumbModeTask(project)
      try {
        // the read action cannot wait for the smart mode, so the search either fails or spins until the caller cancels it
        val result = runCatching {
          withTimeout(2.seconds) {
            ReadAction.run<RuntimeException> { search(target).forEach(Processor { _ -> calls.incrementAndGet(); true }) }
          }
        }
        val failure = result.exceptionOrNull()
        assertTrue(failure is ProcessCanceledException || failure is IndexNotReadyException || failure is CancellationException,
                   "the search must not complete normally in the dumb mode: $result")
        assertEquals(0, calls.get(), "no reference must arrive in the dumb mode")
      }
      finally {
        DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask)
      }
    }
  }

  @Test
  fun `the indicator cancels the search`() = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val completed = AtomicBoolean()
    withContext(Dispatchers.Default) {
      val indicator = EmptyProgressIndicator()
      assertThrows<ProcessCanceledException> {
        ProgressManager.getInstance().runProcess({
          completed.set(search(target).forEach(Processor { _ ->
            indicator.cancel()
            true
          }))
        }, indicator)
      }
    }
    assertFalse(completed.get(), "a canceled search must not report a normal completion")
  }

  @Test
  fun `the effective scope works outside a read action`() = timeoutRunBlocking(30.seconds) {
    val target = setUpSearch()
    val scope = GlobalSearchScope.projectScope(project)
    // the default use scope of a plain-text file asserts no read access, so a probe enlarger observes the lock directly
    val calls = AtomicInteger()
    val callsWithoutReadAccess = AtomicInteger()
    val probe = object : UseScopeEnlarger() {
      override fun getAdditionalUseScope(element: PsiElement): SearchScope? {
        calls.incrementAndGet()
        if (!application.isReadAccessAllowed) callsWithoutReadAccess.incrementAndGet()
        return null
      }
    }
    ExtensionTestUtil.maskExtensions(UseScopeEnlarger.EP_NAME, listOf(probe), disposable)
    val errors = Collections.synchronizedList(ArrayList<String>())
    val errorProcessor = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
        errors.add("$message: $t")
        return Action.NONE
      }
    }
    val (offLock, inReadAction) = withContext(Dispatchers.Default) {
      val offLock = LoggedErrorProcessor.executeWith(errorProcessor).use {
        ReferencesSearch.SearchParameters(target, scope, false).effectiveSearchScope
      }
      val inReadAction = ReadAction.computeBlocking<SearchScope, RuntimeException> {
        ReferencesSearch.SearchParameters(target, scope, false).effectiveSearchScope
      }
      offLock to inReadAction
    }
    assertEquals(2, calls.get(), "each getter call must compute the use scope once")
    assertEquals(0, callsWithoutReadAccess.get(), "the getter must compute the use scope inside its own read action")
    assertEquals(emptyList<String>(), errors.toList(), "the off-lock call must log no error")
    assertEquals(inReadAction, offLock, "the scope must not depend on the read action of the caller")
  }

  private fun describe(reference: PsiReference): String = "${reference.element.containingFile.name}:${reference.rangeInElement}"

  /** Registers one word request for [NEEDLE], so the platform scans the candidate files. */
  private class NeedleSearcher : QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {
    override fun processQuery(parameters: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
      val target = parameters.elementToSearch
      parameters.optimizer.searchWord(NEEDLE, parameters.effectiveSearchScope, UsageSearchContext.IN_PLAIN_TEXT, true, target, NeedleProcessor(target))
    }
  }

  /** Gives one reference per occurrence: the platform calls it for the leaf and then for each parent. */
  private class NeedleProcessor(private val target: PsiElement) : RequestResultProcessor(target) {
    override fun processTextOccurrence(element: PsiElement, offsetInElement: Int, consumer: Processor<in PsiReference>): Boolean {
      if (element.firstChild != null) return true
      return consumer.process(NeedleReference(element, offsetInElement, target))
    }
  }

  private class NeedleReference(element: PsiElement, offset: Int, private val target: PsiElement)
    : PsiReferenceBase<PsiElement>(element, TextRange(offset, offset + NEEDLE.length), true) {
    override fun resolve(): PsiElement = target
  }

  /**
   * On the first call, posts a write action and spins on `checkCanceled` until it has run, or [SPIN_BOUND] passes.
   * The search must cancel the spinning consumer, let the write action run, and call the consumer again.
   */
  private inner class WriteProbe {
    private val posted = AtomicBoolean()
    private val writeDone = AtomicBoolean()
    private val attempts = AtomicInteger()
    private val cancellations = AtomicInteger()
    private val errors = Collections.synchronizedList(ArrayList<String>())

    fun waitForWrite() {
      attempts.incrementAndGet()
      if (posted.compareAndSet(false, true)) {
        application.invokeLater({
          application.runWriteAction {
            writeDone.set(true)
          }
        }, ModalityState.nonModal())
      }
      val deadline = System.nanoTime() + SPIN_BOUND.inWholeNanoseconds
      try {
        while (!writeDone.get() && System.nanoTime() < deadline) {
          ProgressManager.checkCanceled()
          Thread.sleep(1)
        }
      }
      catch (e: ProcessCanceledException) {
        cancellations.incrementAndGet()
        throw e
      }
      if (!writeDone.get()) errors.add("the write action did not run within $SPIN_BOUND")
    }

    fun assertWriteRanDuringTheSearch() {
      assertEquals(emptyList<String>(), errors.toList())
      assertTrue(writeDone.get(), "the write action must run")
      assertTrue(cancellations.get() >= 1, "the search must cancel the consumer when the write action starts, cancellations: ${cancellations.get()}")
      assertTrue(attempts.get() >= 2, "the search must call the consumer again after the write action, attempts: ${attempts.get()}")
    }
  }
}
