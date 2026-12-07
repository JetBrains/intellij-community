// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeInsight.intention.AbstractIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.FileIndexFacade
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * The hover tooltip must offer only a quick fix that it can invoke later.
 *
 * A file outside a content root is not indexable, so `DumbService.isUsableInCurrentContext` rejects a fix that is not
 * [DumbAware]. The invocation path applies that check in `ShowIntentionsPass.addAvailableFixesForGroups`. The tooltip
 * must apply it too, or it shows a fix that does nothing.
 */
@TestApplication
class DaemonTooltipActionProviderTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val moduleFixture = projectFixture.moduleFixture()
  private val tempDirFixture = tempPathFixture()

  private val project: Project get() = projectFixture.get()

  @Test
  fun testFixOutsideContentRootIsOfferedOnlyWhenItIsDumbAware(): Unit = timeoutRunBlocking {
    val file = createFileOutsideContentRoot()
    assertFalse(isIndexable(file), "The premise of the test needs a file that is not indexable")

    assertNull(extractTooltipFix(file, PlainFix()))
    assertEquals(DumbAwareFix.TEXT, extractTooltipFix(file, DumbAwareFix())?.text)
  }

  @Test
  fun testFixInsideContentRootIsAlwaysOffered(): Unit = timeoutRunBlocking {
    val file = createFileInsideContentRoot()
    assertTrue(isIndexable(file), "The premise of the test needs a file that is indexable")

    assertEquals(PlainFix.TEXT, extractTooltipFix(file, PlainFix())?.text)
    assertEquals(DumbAwareFix.TEXT, extractTooltipFix(file, DumbAwareFix())?.text)
  }

  /**
   * The project must be in smart mode. In dumb mode `CachedIntentions` drops a fix that is not [DumbAware] whatever the
   * file is, and then the test passes for the wrong reason.
   */
  private fun isIndexable(virtualFile: VirtualFile): Boolean {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    assertFalse(DumbService.getInstance(project).isDumb, "The project must be in smart mode")
    return runReadActionBlocking { FileIndexFacade.getInstance(project).isIndexable(virtualFile) }
  }

  private suspend fun extractTooltipFix(virtualFile: VirtualFile, fix: IntentionAction): IntentionAction? {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    val psiFile = readAction { PsiManager.getInstance(project).findFile(virtualFile)!! }
    val info = HighlightInfo.newHighlightInfo(HighlightInfoType.ERROR)
      .range(0, FILE_TEXT.length)
      .descriptionAndTooltip("Test problem")
      .registerFix(fix, null, null, null, null)
      .createUnconditionally()
    return withContext(Dispatchers.EDT) {
      val editor = createEditorFor(psiFile)
      try {
        readAction { extractMostPriorityFixFromHighlightInfo(info, editor, psiFile) }
      }
      finally {
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  private fun createEditorFor(psiFile: PsiFile): Editor {
    val document = PsiDocumentManager.getInstance(project).getDocument(psiFile)!!
    return EditorFactory.getInstance().createEditor(document, project, psiFile.virtualFile, false)
  }

  private fun createFileInsideContentRoot(): VirtualFile {
    val directory = Files.createTempDirectory(tempDirFixture.get(), "contentRoot").toFile()
    val virtualDirectory = refresh(directory)
    PsiTestUtil.addContentRoot(moduleFixture.get(), virtualDirectory)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return createFileIn(directory)
  }

  private fun createFileOutsideContentRoot(): VirtualFile = createFileIn(Files.createTempDirectory(tempDirFixture.get(), "outside").toFile())

  private fun createFileIn(directory: File): VirtualFile {
    // Create the file outside the VFS, because the VFS marks a file that it creates as writable.
    val file = File(directory, "problem.txt")
    FileUtil.writeToFile(file, FILE_TEXT)
    return refresh(file)
  }

  private fun refresh(file: File): VirtualFile =
    WriteAction.computeAndWait<VirtualFile, RuntimeException> { StandardFileSystems.local().refreshAndFindFileByPath(file.absolutePath)!! }

  private class PlainFix : AbstractIntentionAction() {
    override fun getText(): String = TEXT

    override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {}

    companion object {
      const val TEXT: String = "Plain test fix"
    }
  }

  private class DumbAwareFix : AbstractIntentionAction(), DumbAware {
    override fun getText(): String = TEXT

    override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {}

    companion object {
      const val TEXT: String = "Dumb aware test fix"
    }
  }

  companion object {
    private const val FILE_TEXT = "text"
  }
}
