// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileCustomDataConsumer
import com.intellij.polySymbols.context.impl.PolyContextProviderExtensionPoint
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValueProvider
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

/**
 * Checks how [PolyContext.get] uses the context that the backend sends to the split-mode frontend.
 * The test gives the context to the consumer directly, as the frontend does when it gets the context from the backend.
 */
@TestApplication
class PolyContextSyncedContextTest(testInfo: TestInfo) {
  /**
   * Each test has its own context kind. The extension collector of the first test application caches the providers of a kind.
   * So a provider that a test registers must use a kind that no earlier test read.
   */
  private val kind = "test-kind-${testInfo.testMethod.get().name.replace(' ', '-')}"

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val fileFixture = projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("file.txt", "text")
  private val disposableFixture = disposableFixture()

  private val project: Project get() = projectFixture.get()
  private val virtualFile: VirtualFile get() = fileFixture.get().virtualFile

  @Test
  fun `the context from the backend gives the context`() = timeoutRunBlocking {
    consume(mapOf(kind to "backend"))
    assertEquals("backend", getContext())
  }

  @Test
  fun `a context provider of the frontend wins over the context from the backend`() = timeoutRunBlocking {
    registerProvider("provider", object : PolyContextProvider {
      override fun isEnabled(file: PsiFile): Boolean = true
    })
    consume(mapOf(kind to "backend"))
    assertEquals("provider", getContext())
  }

  @Test
  fun `the context from the backend hides the local discovery`() = timeoutRunBlocking {
    registerProvider("local", object : PolyContextProvider {
      override fun isEnabled(project: Project, directory: VirtualFile): CachedValueProvider.Result<Int?> =
        CachedValueProvider.Result(0, ModificationTracker.NEVER_CHANGED)
    })
    assertEquals("local", getContext())
    consume(emptyMap())
    assertNull(getContext())
  }

  @Test
  fun `a change of the context reparses the parsed file`() = timeoutRunBlocking {
    val fileBefore = readAction { findPsiFile() }
    consume(mapOf(kind to "backend"))
    readAction {
      assertFalse(fileBefore.isValid)
    }
  }

  private suspend fun consume(context: Map<String, String>) {
    VirtualFileCustomDataConsumer.EP_NAME.extensionList
      .single { it.id == "polyContext" }
      .consumeValueAny(project, virtualFile, context)
  }

  private suspend fun getContext(): String? =
    readAction { PolyContext.get(kind, findPsiFile()) }

  private fun findPsiFile(): PsiFile =
    PsiManager.getInstance(project).findFile(virtualFile)!!

  private fun registerProvider(name: String, provider: PolyContextProvider) {
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!
      .registerExtension(PolyContextProviderExtensionPoint(kind, name, provider), disposableFixture.get())
  }
}
