// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiRevalidationTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.intellij.util.ref.GCWatcher
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.ref.Reference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The cache holds the view providers weakly. [ViewProviderRevalidator] must not change that.
 */
@TestApplication
internal class ViewProviderRevalidatorMemoryTest {
  private companion object {
    const val BLOCKED_FILE_NAME = "blocked.txt"

    val projectFixture = projectFixture(openAfterCreation = true)
    val moduleFixture = projectFixture.moduleFixture("revalidatorMemory")
    val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  private val blockedFileFixture = sourceRootFixture.virtualFileFixture(BLOCKED_FILE_NAME, "text")
  private val collectableFileFixture = sourceRootFixture.virtualFileFixture("collectable.txt", "text")

  private val project get() = projectFixture.get()
  private val fileManager get() = PsiManagerEx.getInstanceEx(project).fileManagerEx
  private lateinit var substitutor: CountingLanguageSubstitutor

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    EagerViewProviderRevalidation.setEnabledInTests(true, disposable)
    substitutor = CountingLanguageSubstitutor(BLOCKED_FILE_NAME)
    substitutor.register(disposable)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    PsiRevalidationTestUtil.waitForRevalidation(project)
  }

  /**
   * The control case: with no pass, the GC collects a view provider that nothing else references.
   */
  @Test
  fun `the GC collects an unreferenced view provider`() {
    val watcher = createUnreferencedPsi(collectableFileFixture.get())

    watcher.ensureCollected()
  }

  /**
   * A pass can wait for a long time: it evaluates every cached file and then waits for a write action.
   * Meanwhile, the GC and the low memory handler must still free the view providers that nothing else references.
   */
  @Test
  fun `a running pass does not keep an unreferenced view provider from the GC`() {
    val blockedPsiFile = findFile(blockedFileFixture.get())
    val watcher = createUnreferencedPsi(collectableFileFixture.get())
    substitutor.entered = CountDownLatch(1)
    substitutor.gate = CountDownLatch(1)
    try {
      runWriteAction {
        fileManager.possiblyInvalidatePhysicalPsi()
      }
      assertTrue(substitutor.entered.await(1, TimeUnit.MINUTES), "the pass did not start the evaluation")

      watcher.ensureCollected()
    }
    finally {
      val gate = substitutor.gate
      substitutor.gate = null
      gate?.countDown()
      PsiRevalidationTestUtil.waitForRevalidation(project)
    }
    Reference.reachabilityFence(blockedPsiFile)
  }

  private fun findFile(vFile: VirtualFile): PsiFile {
    return runReadActionBlocking { PsiManager.getInstance(project).findFile(vFile)!! }
  }

  /**
   * Creates the PSI of [vFile] and keeps no strong reference to it.
   */
  private fun createUnreferencedPsi(vFile: VirtualFile): GCWatcher {
    val psiFile = findFile(vFile)
    return GCWatcher.tracking(psiFile, psiFile.viewProvider)
  }
}
