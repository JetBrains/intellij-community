// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.progress.impl.ProgressManagerImpl
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.ProperTextRange
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.source.tree.FileElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@TestApplication
internal class ChangedPsiRangeUtilTest {
  private companion object {
    private val project = projectFixture(openAfterCreation = true)
    private val module = project.moduleFixture()
    private val sourceRoot = module.sourceRootFixture()
  }

  private val largePlainFile = sourceRoot.psiFileFixture("large.txt", "a".repeat(50_000))
  private val smallPlainFile = sourceRoot.psiFileFixture("small.txt", "a".repeat(100))
  private val manyLeavesXmlFile = sourceRoot.psiFileFixture("many.xml", "<r>" + "<a/>".repeat(4_000) + "</r>")

  @Test
  fun `document overload cancels during long prefix scan`(): Unit = timeoutRunBlocking {
    val psiFile = largePlainFile.get()
    val document = readAction { PsiDocumentManager.getInstance(project.get()).getDocument(psiFile)!! }
    val oldText = readAction { document.text }
    val indicator = ProgressIndicatorBase()
    indicator.cancel()
    val countedNewText = CountingCharSequence(oldText)

    writeCommandAction(project.get(), "") {
      document.replaceString(0, 1, "x")
      document.replaceString(0, 1, "a")
      assertTrue((PsiDocumentManager.getInstance(project.get()) as PsiDocumentManagerEx).getEventsSinceCommit(document).isNotEmpty())
      assertThrows<ProcessCanceledException> {
        ProgressManager.getInstance().runProcess({
          ChangedPsiRangeUtil.getChangedPsiRange(psiFile, document, oldText, countedNewText)
        }, indicator)
      }
    }

    assertTrue(countedNewText.charAtCalls in 1..9_000, "Expected cancellation after one chunk, got ${countedNewText.charAtCalls} reads")
  }

  @Test
  fun `document overload cancels during long suffix scan`(): Unit = timeoutRunBlocking {
    val psiFile = largePlainFile.get()
    val document = readAction { PsiDocumentManager.getInstance(project.get()).getDocument(psiFile)!! }
    val oldText = readAction { document.text }
    val indicator = ProgressIndicatorBase()
    indicator.cancel()
    val countedNewText = CountingCharSequence("b" + oldText.substring(1))

    writeCommandAction(project.get(), "") {
      document.replaceString(0, 1, "b")
      document.insertString(oldText.length, "x")
      document.deleteString(oldText.length, oldText.length + 1)
      assertTrue((PsiDocumentManager.getInstance(project.get()) as PsiDocumentManagerEx).getEventsSinceCommit(document).isNotEmpty())
      assertThrows<ProcessCanceledException> {
        ProgressManager.getInstance().runProcess({
          ChangedPsiRangeUtil.getChangedPsiRange(psiFile, document, oldText, countedNewText)
        }, indicator)
      }
    }

    assertTrue(countedNewText.charAtCalls in 1..9_000, "Expected cancellation after one chunk, got ${countedNewText.charAtCalls} reads")
  }

  @Test
  fun `document overload debounces checkCanceled calls`(): Unit = timeoutRunBlocking {
    val largeFile = largePlainFile.get()
    val largeDocument = readAction { PsiDocumentManager.getInstance(project.get()).getDocument(largeFile)!! }
    val largeOldText = readAction { largeDocument.text }

    val largeChecks = writeCommandAction(project.get(), "") {
      largeDocument.replaceString(0, 1, "x")
      largeDocument.replaceString(0, 1, "a")
      assertTrue((PsiDocumentManager.getInstance(project.get()) as PsiDocumentManagerEx).getEventsSinceCommit(largeDocument).isNotEmpty())
      countCheckCanceledCalls {
        assertNull(ChangedPsiRangeUtil.getChangedPsiRange(largeFile, largeDocument, largeOldText, largeOldText))
      }
    }
    assertTrue(largeChecks in 1..16, "Expected debounced checks for 50k chars, got $largeChecks")

    val smallFile = smallPlainFile.get()
    val smallDocument = readAction { PsiDocumentManager.getInstance(project.get()).getDocument(smallFile)!! }
    val smallOldText = readAction { smallDocument.text }

    val smallChecks = writeCommandAction(project.get(), "") {
      smallDocument.replaceString(0, 1, "x")
      smallDocument.replaceString(0, 1, "a")
      assertTrue((PsiDocumentManager.getInstance(project.get()) as PsiDocumentManagerEx).getEventsSinceCommit(smallDocument).isNotEmpty())
      countCheckCanceledCalls {
        assertNull(ChangedPsiRangeUtil.getChangedPsiRange(smallFile, smallDocument, smallOldText, smallOldText))
      }
    }
    assertEquals(0, smallChecks, "Expected no checkCanceled calls for a 100-char scan")
  }

  @Test
  fun `tree overload cancels and debounces on a large leaf`(): Unit = timeoutRunBlocking {
    val psiFile = largePlainFile.get()
    val treeElement = readAction { psiFile.node as FileElement }
    val text = readAction { treeElement.text }

    val prefixIndicator = ProgressIndicatorBase()
    prefixIndicator.cancel()
    val countedPrefix = CountingCharSequence(text)
    withContext(Dispatchers.Default) {
      readAction {
        assertThrows<ProcessCanceledException> {
          ProgressManager.getInstance().runProcess({
            ChangedPsiRangeUtil.getChangedPsiRange(psiFile, treeElement, countedPrefix)
          }, prefixIndicator)
        }
      }
    }
    assertTrue(
      countedPrefix.charAtCalls in 1..9_000,
      "Expected prefix cancellation after one chunk, got ${countedPrefix.charAtCalls} reads",
    )

    val suffixIndicator = ProgressIndicatorBase()
    suffixIndicator.cancel()
    val countedSuffix = CountingCharSequence("b" + text.substring(1))
    withContext(Dispatchers.Default) {
      readAction {
        assertThrows<ProcessCanceledException> {
          ProgressManager.getInstance().runProcess({
            ChangedPsiRangeUtil.getChangedPsiRange(psiFile, treeElement, countedSuffix)
          }, suffixIndicator)
        }
      }
    }
    assertTrue(
      countedSuffix.charAtCalls in 1..9_000,
      "Expected suffix cancellation after one chunk, got ${countedSuffix.charAtCalls} reads",
    )

    val checks = withContext(Dispatchers.Default) {
      readAction {
        countCheckCanceledCalls {
          assertNull(ChangedPsiRangeUtil.getChangedPsiRange(psiFile, treeElement, text))
        }
      }
    }
    assertTrue(checks in 1..16, "Expected debounced checks for a 50k-char leaf, got $checks")
  }

  @Test
  fun `tree overload cancels and debounces across many small leaves`(): Unit = timeoutRunBlocking {
    val psiFile = manyLeavesXmlFile.get()
    val treeElement = readAction { psiFile.node as FileElement }
    val text = readAction { treeElement.text }

    val indicator = ProgressIndicatorBase()
    indicator.cancel()
    val countedText = CountingCharSequence(text)
    withContext(Dispatchers.Default) {
      readAction {
        assertThrows<ProcessCanceledException> {
          ProgressManager.getInstance().runProcess({
            ChangedPsiRangeUtil.getChangedPsiRange(psiFile, treeElement, countedText)
          }, indicator)
        }
      }
    }
    assertTrue(
      countedText.charAtCalls < text.length,
      "Expected cancellation before scanning all ${text.length} chars, got ${countedText.charAtCalls}",
    )

    val checks = withContext(Dispatchers.Default) {
      readAction {
        countCheckCanceledCalls {
          assertNull(ChangedPsiRangeUtil.getChangedPsiRange(psiFile, treeElement, text))
        }
      }
    }
    assertTrue(checks in 1..32, "Expected debounced checks across many small leaves, got $checks")
  }

  @Test
  fun `changed range stays exact around chunk boundaries`(): Unit = timeoutRunBlocking {
    val psiFile = largePlainFile.get()
    val document = readAction { PsiDocumentManager.getInstance(project.get()).getDocument(psiFile)!! }
    val treeElement = readAction { psiFile.node as FileElement }
    val baseText = readAction { treeElement.text }

    for (offset in listOf(0, 8191, 8192, 8193, 16384, baseText.length - 1)) {
      val modified = baseText.substring(0, offset) + "b" + baseText.substring(offset + 1)
      val treeRange = readAction {
        ChangedPsiRangeUtil.getChangedPsiRange(psiFile, treeElement, modified)
      }
      assertEquals(TextRange(offset, offset + 1), treeRange, "Tree range mismatch at offset $offset")

      val docRange = writeCommandAction(project.get(), "") {
        document.insertString(0, "x")
        document.deleteString(0, 1)
        document.insertString(baseText.length, "x")
        document.deleteString(baseText.length, baseText.length + 1)
        ChangedPsiRangeUtil.getChangedPsiRange(psiFile, document, baseText, modified)
      }
      assertEquals(ProperTextRange(offset, offset + 1), docRange, "Document range mismatch at offset $offset")

      withContext(Dispatchers.EDT) {
        PsiDocumentManager.getInstance(project.get()).commitDocument(document)
      }
    }
  }

  private fun countCheckCanceledCalls(action: () -> Unit): Int {
    var count = 0
    val testThread = Thread.currentThread()
    val hook = CoreProgressManager.CheckCanceledHook {
      if (Thread.currentThread() === testThread) {
        count++
      }
      false
    }
    (ProgressManager.getInstance() as ProgressManagerImpl).runWithHook(hook) {
      action()
    }
    return count
  }

  private class CountingCharSequence(private val delegate: CharSequence) : CharSequence {
    var charAtCalls: Int = 0
      private set

    override val length: Int
      get() = delegate.length

    override fun get(index: Int): Char {
      charAtCalls++
      return delegate[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = delegate.subSequence(startIndex, endIndex)
  }
}
