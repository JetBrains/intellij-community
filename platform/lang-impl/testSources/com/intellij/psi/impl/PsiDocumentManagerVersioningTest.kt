// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class PsiDocumentManagerVersioningTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture("PsiDocumentManagerVersioningTest_src")
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  private val project by projectFixture
  private val psiFile by sourceRootFixture.psiFileFixture("Test.txt", "Test file")

  @Test
  fun `event system is enabled for physical document without read lock`() = timeoutRunBlocking(context = Dispatchers.Default) {
    val manager = documentManager()
    val document = readAction { requireNotNull(manager.getDocument(psiFile)) }

    ThreadingAssertions.assertNoReadAccess()
    assertTrue(manager.isEventSystemEnabled(document))
  }

  @Test
  fun `event system is enabled for physical document in frozen psi version`() = timeoutRunBlocking(context = Dispatchers.Default) {
    val manager = documentManager()
    val document = readAction { requireNotNull(manager.getDocument(psiFile)) }

    PsiVersioningService.freezePsiVersion {
      ThreadingAssertions.assertNoReadAccess()
      assertTrue(InternalPsiVersioning.isInsideVersioningButNotLocks())

      assertTrue(manager.isEventSystemEnabled(document))
    }
  }

  private fun documentManager(): PsiDocumentManagerBase = PsiDocumentManager.getInstance(project) as PsiDocumentManagerBase
}
