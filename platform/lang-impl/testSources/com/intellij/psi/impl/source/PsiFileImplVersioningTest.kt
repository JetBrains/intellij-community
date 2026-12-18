// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source

import com.intellij.extapi.psi.StubBasedPsiElementBase
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.stubs.StubElement
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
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
   * A root that a frozen reader created must report an error when code uses it at a newer version.
   */
  @Test
  fun `a root of a frozen reader that is used at a newer version is reported`() =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val psiManager = PsiManager.getInstance(project)
      val viewProvider = PlainTextMultiRootViewProvider(
        psiManager,
        LightVirtualFile("Multi.txt", PlainTextLanguage.INSTANCE, "Test file"),
      )

      val frozenRoot = readInFrozenVersionAfterMainReader(
        frozenRead = { (viewProvider.getPsi(PlainTextLanguage.INSTANCE) as PsiFileImpl).also { it.node } },
        mainRead = { viewProvider.getPsi(PlainTextLanguage.INSTANCE) },
      ) as PsiFileImpl
      val mainRoot = readAction { viewProvider.getPsi(PlainTextLanguage.INSTANCE) }
      assertNotSame(mainRoot, frozenRoot, "The precondition: the frozen reader must create another root")

      val error = readAction { LoggedErrorProcessor.executeAndReturnLoggedError { frozenRoot.treeElement } }
      assertTrue(error.message!!.contains("another root"), error.message)
    }

  /**
   * A root that a frozen reader created must report an error also when it loads its tree at a newer version.
   */
  @Test
  fun `a root of a frozen reader that loads its tree at a newer version is reported`() =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val psiManager = PsiManager.getInstance(project)
      val viewProvider = PlainTextMultiRootViewProvider(
        psiManager,
        LightVirtualFile("Multi.txt", PlainTextLanguage.INSTANCE, "Test file"),
      )

      val frozenRoot = readInFrozenVersionAfterMainReader(
        frozenRead = { viewProvider.getPsi(PlainTextLanguage.INSTANCE) },
        mainRead = { viewProvider.getPsi(PlainTextLanguage.INSTANCE) },
      ) as PsiFileImpl

      val error = readAction {
        assertFalse(frozenRoot.isContentsLoaded, "The precondition: the frozen reader must not load the tree")
        LoggedErrorProcessor.executeAndReturnLoggedError { frozenRoot.calcTreeElement() }
      }
      assertTrue(error.message!!.contains("another root"), error.message)
    }

  /**
   * A frozen reader that gets a PSI file of a newer version must fail with an error that names both versions.
   */
  @Test
  fun `a PSI file of a newer version that is used by a frozen reader is reported with versions`() =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val viewProvider = PlainTextMultiRootViewProvider(
        PsiManager.getInstance(project),
        LightVirtualFile("Multi.txt", PlainTextLanguage.INSTANCE, "Test file"),
      )

      assertNewerPsiIsReported(
        create = { viewProvider.getPsi(PlainTextLanguage.INSTANCE) as PsiFileImpl },
        use = { it.treeElement },
      )
    }

  /**
   * The error must not call `toString` of the element, because `toString` can read the same field.
   */
  @Test
  fun `a stub-based element of a newer version that is used by a frozen reader is reported with versions`() =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val file = psiFile

      assertNewerPsiIsReported(
        create = { StubBasedElementWithStubInToString(file.node) },
        use = { it.node },
      )
      assertNewerPsiIsReported(
        create = { StubBasedElementWithStubInToString(file.node) },
        use = { it.isValid },
      )
    }

  private suspend fun <T : Any> assertNewerPsiIsReported(create: () -> T, use: (T) -> Unit) {
    var newerPsi: T? = null
    var ownerVersion = -1L
    var queryVersion = -1L
    val error = readInFrozenVersionAfterMainReader(
      frozenRead = {
        queryVersion = InternalPsiVersioning.getCurrentPsiVersion()
        runCatching { use(newerPsi!!) }.exceptionOrNull()
      },
      mainRead = {
        ownerVersion = InternalPsiVersioning.getCurrentPsiVersion()
        newerPsi = create()
      },
    ) as Throwable?

    assertTrue(queryVersion < ownerVersion, "The precondition: the frozen version $queryVersion must be older than $ownerVersion")
    assertNotNull(error, "The frozen reader must not use PSI of a newer version")
    val message = error!!.message.orEmpty()
    assertTrue(message.contains(newerPsi!!.javaClass.name), error.toString())
    assertTrue(message.contains("created in the PSI version $ownerVersion"), error.toString())
    assertTrue(message.contains("read in the PSI version $queryVersion"), error.toString())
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

  private class StubBasedElementWithStubInToString(node: ASTNode) : StubBasedPsiElementBase<StubElement<*>>(node) {
    override fun toString(): String = "Element with the stub $greenStub"
  }

  private class PlainTextMultiRootViewProvider(manager: PsiManager, file: VirtualFile) :
    MultiplePsiFilesPerDocumentFileViewProvider(manager, file, false) {
    override fun getBaseLanguage(): Language = PlainTextLanguage.INSTANCE
    override fun getLanguages(): Set<Language> = setOf(PlainTextLanguage.INSTANCE)
    override fun cloneInner(fileCopy: VirtualFile): MultiplePsiFilesPerDocumentFileViewProvider =
      PlainTextMultiRootViewProvider(manager, fileCopy)
  }
}
