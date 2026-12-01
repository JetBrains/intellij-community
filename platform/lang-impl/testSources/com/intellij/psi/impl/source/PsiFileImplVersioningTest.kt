// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source

import com.intellij.openapi.application.readAction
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class PsiFileImplVersioningTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture("PsiFileImplVersioningTest_src")
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  private val sourceRoot by sourceRootFixture
  private val psiFile by sourceRootFixture.psiFileFixture("Test.txt", "Test file")

  @Test
  fun `containing directory and parent are available under read lock`() = timeoutRunBlocking {
    readAction {
      assertEquals(sourceRoot, psiFile.containingDirectory)
      assertEquals(sourceRoot, psiFile.parent)
    }
  }

  @Test
  fun `containing directory and parent are null in frozen psi version`() = timeoutRunBlocking(context = Dispatchers.Default) {
    val file = psiFile
    PsiVersioningService.freezePsiVersion {
      ThreadingAssertions.assertNoReadAccess()
      assertTrue(InternalPsiVersioning.isInsideVersioningButNotLocks())

      assertNull(file.containingDirectory)
      assertNull(file.parent)
    }
  }
}
