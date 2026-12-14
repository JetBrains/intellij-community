// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source

import com.intellij.lang.Language
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@TestApplication
internal class PsiFileImplVersioningTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture("PsiFileImplVersioningTest_src")
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  private val project by projectFixture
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

  /**
   * A frozen reader can load and use a root of a multi-root view provider after a newer version created a root for the same language.
   */
  @Test
  fun `a frozen reader can use a root of a multi-root view provider that a newer version created`() =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val psiManager = PsiManager.getInstance(project)
      val viewProvider = PlainTextMultiRootViewProvider(
        psiManager,
        LightVirtualFile("Multi.txt", PlainTextLanguage.INSTANCE, "Test file"),
      )

      val hasNode = readInFrozenVersionAfterMainReader(
        frozenRead = {
          val root = viewProvider.getPsi(PlainTextLanguage.INSTANCE) ?: error("No root")
          root.node != null
        },
        mainRead = {
          assertNotNull(viewProvider.getPsi(PlainTextLanguage.INSTANCE))
        },
      )

      assertEquals(true, hasNode, "The frozen reader must use the root")
    }

  /**
   * Freezes the PSI version on another thread, moves the published version on, runs [mainRead] at the new version,
   * and then runs [frozenRead] at the frozen version.
   */
  private suspend fun readInFrozenVersionAfterMainReader(frozenRead: () -> Any?, mainRead: () -> Any?): Any? {
    val frozen = CountDownLatch(1)
    val mainDone = CountDownLatch(1)
    var frozenResult: Result<Any?>? = null
    val reader = Thread {
      frozenResult = runCatching {
        PsiVersioningService.freezePsiVersion {
          frozen.countDown()
          check(mainDone.await(30, TimeUnit.SECONDS)) { "The main reader did not finish" }
          frozenRead()
        }
      }
    }
    reader.start()
    assertTrue(frozen.await(30, TimeUnit.SECONDS))
    writeCommandAction(project, "") { }  // moves the published version on
    readAction { mainRead() }
    mainDone.countDown()
    reader.join(TimeUnit.SECONDS.toMillis(30))
    assertFalse(reader.isAlive, "The frozen reader must finish")
    return frozenResult!!.getOrThrow()
  }

  private class PlainTextMultiRootViewProvider(manager: PsiManager, file: VirtualFile) :
    MultiplePsiFilesPerDocumentFileViewProvider(manager, file, false) {
    override fun getBaseLanguage(): Language = PlainTextLanguage.INSTANCE
    override fun getLanguages(): Set<Language> = setOf(PlainTextLanguage.INSTANCE)
    override fun cloneInner(fileCopy: VirtualFile): MultiplePsiFilesPerDocumentFileViewProvider =
      PlainTextMultiRootViewProvider(manager, fileCopy)
  }
}
