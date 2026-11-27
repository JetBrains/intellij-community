// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class PatchFileSeparatorsTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val cs = CoroutineScope(SupervisorJob())
  private lateinit var updates: PatchEditorUpdates<*, *>

  @AfterEach
  fun cancelUpdates() {
    cs.cancel()
  }
  private val firstFile = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n"
  private val secondFile = "diff --git a/b.txt b/b.txt\n--- a/b.txt\n+++ b/b.txt\n@@ -1 +1 @@\n-x\n+y\n"

  @Test
  fun testSeparatorAboveEachFileAfterTheFirst(): Unit = timeoutRunBlocking {
    configure(firstFile + secondFile)
    withContext(Dispatchers.EDT) {
      assertEquals(listOf("diff --git a/b.txt"), separators())
    }
  }

  @Test
  fun testSeparatorBetweenMailPrefaceAndFirstFile(): Unit = timeoutRunBlocking {
    configure("Subject: [PATCH] Fix\n---\n" + firstFile)
    withContext(Dispatchers.EDT) {
      assertEquals(listOf("diff --git a/a.txt"), separators())
    }
  }

  @Test
  fun testSeparatorStaysAboveCollapsedSection(): Unit = timeoutRunBlocking {
    configure(firstFile + secondFile)
    withContext(Dispatchers.EDT) {
      EditorTestUtil.buildInitialFoldingsInBackground(editor())
      val sectionStart = editor().document.text.indexOf("diff --git a/b.txt")
      val region = editor().foldingModel.allFoldRegions.first { it.startOffset == sectionStart }
      editor().foldingModel.runBatchFoldingOperation { region.isExpanded = false }
      assertEquals(listOf("diff --git a/b.txt"), separators())
      assertTrue(editor().inlayModel.getBlockElementsInRange(sectionStart, sectionStart).single().bounds != null)
    }
  }

  @Test
  fun testSeparatorsFollowEdits(): Unit = timeoutRunBlocking {
    configure(firstFile)
    withContext(Dispatchers.EDT) {
      assertEquals(emptyList<String>(), separators())
      WriteCommandAction.runWriteCommandAction(myFixture.project) { editor().document.insertString(editor().document.textLength, secondFile) }
      PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
      assertEquals(listOf("diff --git a/b.txt"), separators())
    }
  }

  private suspend fun configure(text: String) {
    myFixture.configureByText("a.patch", text)
    withContext(Dispatchers.EDT) {
      updates = PatchFileSeparators.install(editor(), cs)!!
    }
  }

  private fun editor(): EditorEx = myFixture.editor as EditorEx

  /** Gives each separator as the text of the document after its offset, up to the 19th character. */
  private suspend fun separators(): List<String> {
    updates.awaitUpdates()
    val text = editor().document.text
    return editor().inlayModel.getBlockElementsInRange(0, text.length)
      .filter { it.renderer == PatchFileSeparators.SeparatorRenderer }
      .map { text.substring(it.offset, minOf(text.length, it.offset + 18)) }
  }
}
