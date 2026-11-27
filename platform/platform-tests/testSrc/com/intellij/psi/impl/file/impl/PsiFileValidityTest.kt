// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.file.PsiBinaryFileImpl
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiRevalidationTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.intellij.util.concurrency.ThreadingAssertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The behavior of [com.intellij.psi.PsiElement.isValid] and of the lookups with [EagerViewProviderRevalidation].
 */
@TestApplication
internal class PsiFileValidityTest {
  private companion object {
    const val FILE_NAME = "validity.txt"

    val projectFixture = projectFixture(openAfterCreation = true)
    val moduleFixture = projectFixture.moduleFixture("validity")
    val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  private val textFileFixture = sourceRootFixture.virtualFileFixture(FILE_NAME, "text")
  // the NUL characters make the file type detection see a binary file
  private val binaryFileFixture = sourceRootFixture.virtualFileFixture("validity.unknownBinaryExtension", "\u0000\u0001\u0002binary\u0000")

  private val project get() = projectFixture.get()
  private val fileManager get() = PsiManagerEx.getInstanceEx(project).fileManagerEx
  private lateinit var substitutor: CountingLanguageSubstitutor

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    EagerViewProviderRevalidation.setEnabledInTests(true, disposable)
    substitutor = CountingLanguageSubstitutor(FILE_NAME)
    substitutor.register(disposable)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    PsiRevalidationTestUtil.waitForRevalidation(project)
  }

  @Test
  fun `isValid evaluates nothing after a mark`() {
    val psiFile = findFile(textFileFixture.get())
    substitutor.resetCalls()

    requestRevalidation()

    ThreadingAssertions.assertNoReadAccess()
    assertTrue(psiFile.isValid)
    assertFalse(substitutor.wasCalledOn(Thread.currentThread()))
    PsiRevalidationTestUtil.waitForRevalidation(project)
    assertTrue(psiFile.isValid)
    assertSame(psiFile, findFile(textFileFixture.get()))
  }

  @Test
  fun `isValid of a binary file evaluates nothing after a mark`() {
    val psiFile = findFile(binaryFileFixture.get())
    assertInstanceOf(PsiBinaryFileImpl::class.java, psiFile)

    requestRevalidation()

    ThreadingAssertions.assertNoReadAccess()
    assertTrue(psiFile.isValid)
    PsiRevalidationTestUtil.waitForRevalidation(project)
    assertTrue(psiFile.isValid)
    assertSame(psiFile, findFile(binaryFileFixture.get()))
  }

  @Test
  fun `isValid is false in a frozen PSI version after a reload`() {
    val psiFile = findFile(textFileFixture.get())

    runWriteAction {
      fileManager.forceReload(textFileFixture.get())
    }

    PsiVersioningService.freezePsiVersion {
      ThreadingAssertions.assertNoReadAccess()
      assertFalse(psiFile.isValid)
    }
  }

  @Test
  fun `a lookup evaluates nothing`() {
    val vFile = textFileFixture.get()
    val psiFile = findFile(vFile)
    substitutor.resetCalls()
    blockEvaluation()

    requestRevalidation()
    awaitBlockedEvaluation()

    assertSame(psiFile, findFile(vFile))
    PsiVersioningService.freezePsiVersion {
      assertSame(psiFile, fileManager.findFile(vFile))
    }
    assertFalse(substitutor.wasCalledOn(Thread.currentThread()))
    releaseEvaluation()
    PsiRevalidationTestUtil.waitForRevalidation(project)
  }

  @Test
  fun `a changed file keeps its PSI until the pass ends`() {
    val vFile = textFileFixture.get()
    val psiFile = findFile(vFile)
    substitutor.substitute = true
    blockEvaluation()

    requestRevalidation()
    awaitBlockedEvaluation()

    assertSame(psiFile, findFile(vFile))
    assertTrue(psiFile.isValid)
    releaseEvaluation()
    PsiRevalidationTestUtil.waitForRevalidation(project)
    assertFalse(psiFile.isValid)
    assertEquals(EagerViewProviderRevalidationTestLanguage, runReadActionBlocking { fileManager.findViewProvider(vFile).baseLanguage })
  }

  private fun findFile(vFile: VirtualFile): PsiFile {
    return runReadActionBlocking { PsiManager.getInstance(project).findFile(vFile)!! }
  }

  private fun requestRevalidation() {
    runWriteAction {
      fileManager.possiblyInvalidatePhysicalPsi()
    }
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
}
