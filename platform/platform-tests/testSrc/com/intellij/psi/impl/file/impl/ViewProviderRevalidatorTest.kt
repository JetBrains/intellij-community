// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeChangeAdapter
import com.intellij.psi.PsiTreeChangeEvent
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiRevalidationTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The revalidation pass of [EagerViewProviderRevalidation]: see [ViewProviderRevalidator].
 */
@TestApplication
internal class ViewProviderRevalidatorTest {
  private companion object {
    const val FILE_NAME = "revalidated.txt"

    val projectFixture = projectFixture(openAfterCreation = true)
    val moduleFixture = projectFixture.moduleFixture("revalidator")
    val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  private val fileFixture = sourceRootFixture.virtualFileFixture(FILE_NAME, "text")

  private val project get() = projectFixture.get()
  private val fileManager get() = PsiManagerEx.getInstanceEx(project).fileManagerEx
  private lateinit var substitutor: CountingLanguageSubstitutor
  private lateinit var disposable: Disposable

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    this.disposable = disposable
    EagerViewProviderRevalidation.setEnabledInTests(true, disposable)
    substitutor = CountingLanguageSubstitutor(FILE_NAME)
    substitutor.register(disposable)
    drainPendingIndexing()
    PsiRevalidationTestUtil.waitForRevalidation(project)
  }

  @Test
  fun `an equivalent file keeps its PSI`() {
    val psiFile = findFile()
    substitutor.resetCalls()

    markPossiblyInvalidated()
    PsiRevalidationTestUtil.waitForRevalidation(project)

    assertTrue(substitutor.calls.get() > 0, "the pass did not evaluate the file")
    assertTrue(psiFile.isValid)
    assertSame(psiFile, findFile())
    assertFalse(fileManager.isRevalidationInProgress)
  }

  @Test
  fun `a changed file is reloaded with an event`() {
    val psiFile = findFile()
    val reloadEvents = countReloadEvents()
    substitutor.substitute = true

    markPossiblyInvalidated()
    PsiRevalidationTestUtil.waitForRevalidation(project)

    assertFalse(psiFile.isValid)
    assertTrue(reloadEvents.get() > 0, "no PSI event for the reload")
    assertNotSame(psiFile, findFile())
  }

  @Test
  fun `a write action with no request keeps the pass`() {
    val psiFile = findFile()
    substitutor.substitute = true
    blockEvaluation()

    markPossiblyInvalidated()
    awaitBlockedEvaluation()
    runWriteAction {}
    releaseEvaluation()
    PsiRevalidationTestUtil.waitForRevalidation(project)

    assertFalse(psiFile.isValid)
  }

  @Test
  fun `a new request starts the pass again`() {
    val psiFile = findFile()
    substitutor.substitute = true
    blockEvaluation()

    markPossiblyInvalidated()
    awaitBlockedEvaluation()
    substitutor.substitute = false
    markPossiblyInvalidated()
    releaseEvaluation()
    PsiRevalidationTestUtil.waitForRevalidation(project)

    assertTrue(psiFile.isValid)
    assertSame(psiFile, findFile())
  }

  @Test
  fun `a write action does not deadlock when Dispatchers Default is saturated`() {
    val cores = Runtime.getRuntime().availableProcessors()
    val extraFiles = (1..maxOf(4, cores)).map { index ->
      val vFile = runWriteAction { sourceRootFixture.get().virtualFile.createChildData(this, "extra-$index.txt") }
      Disposer.register(disposable) { runWriteAction { if (vFile.isValid) vFile.delete(this) } }
      runReadActionBlocking { PsiManager.getInstance(project).findFile(vFile)!! }
    }
    val psiFile = findFile()
    drainPendingIndexing()
    substitutor.substitute = true
    blockEvaluation()

    val releaseDefault = CountDownLatch(1)
    val preSaturateCount = maxOf(0, cores - 1)
    val preSaturated = CountDownLatch(preSaturateCount)
    val scope = CoroutineScope(Dispatchers.Default)
    try {
      repeat(preSaturateCount) {
        scope.launch {
          preSaturated.countDown()
          releaseDefault.await(1, TimeUnit.MINUTES)
        }
      }
      assertTrue(preSaturated.await(1, TimeUnit.MINUTES), "Default dispatcher did not pre-saturate")

      markPossiblyInvalidated()
      awaitBlockedEvaluation()

      repeat(cores * 2) {
        scope.launch {
          releaseDefault.await(1, TimeUnit.MINUTES)
        }
      }

      runWriteAction {}
    }
    finally {
      releaseDefault.countDown()
      releaseEvaluation()
      scope.cancel()
    }
    PsiRevalidationTestUtil.waitForRevalidation(project)

    assertFalse(psiFile.isValid)
    assertTrue(extraFiles.all { it.isValid })
  }

  @Test
  fun `revalidation drops cached view provider of a deleted file`() {
    val vFile = runWriteAction { sourceRootFixture.get().virtualFile.createChildData(this, "to-delete.txt") }
    val psiFile = runReadActionBlocking { PsiManager.getInstance(project).findFile(vFile)!! }

    runWriteAction {
      fileManager.possiblyInvalidatePhysicalPsi()
      vFile.delete(this)
    }
    PsiRevalidationTestUtil.waitForRevalidation(project)

    assertFalse(psiFile.isValid)
    runWriteAction {
      fileManager.checkConsistency()
    }
  }

  private fun findFile(): PsiFile {
    return runReadActionBlocking { PsiManager.getInstance(project).findFile(fileFixture.get())!! }
  }

  private fun markPossiblyInvalidated() {
    runWriteAction {
      fileManager.possiblyInvalidatePhysicalPsi()
    }
  }

  private fun countReloadEvents(): AtomicInteger {
    val events = AtomicInteger()
    PsiManager.getInstance(project).addPsiTreeChangeListener(object : PsiTreeChangeAdapter() {
      override fun childrenChanged(event: PsiTreeChangeEvent) {
        events.incrementAndGet()
      }

      override fun propertyChanged(event: PsiTreeChangeEvent) {
        if (event.propertyName == PsiTreeChangeEvent.PROP_UNLOADED_PSI) {
          events.incrementAndGet()
        }
      }
    }, disposable)
    return events
  }

  private fun blockEvaluation() {
    substitutor.entered = CountDownLatch(1)
    substitutor.gate = CountDownLatch(1)
  }

  private fun awaitBlockedEvaluation() {
    assertTrue(substitutor.entered.await(1, TimeUnit.MINUTES), "the pass did not start the evaluation")
  }

  private fun releaseEvaluation() {
    val gate = substitutor.gate
    substitutor.gate = null
    gate?.countDown()
  }

  private fun drainPendingIndexing() {
    val changedFilesCollector = (FileBasedIndex.getInstance() as FileBasedIndexImpl).changedFilesCollector
    changedFilesCollector.waitForVfsEventsExecuted(1, TimeUnit.MINUTES) {}
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    changedFilesCollector.ensureUpToDate()
  }
}
