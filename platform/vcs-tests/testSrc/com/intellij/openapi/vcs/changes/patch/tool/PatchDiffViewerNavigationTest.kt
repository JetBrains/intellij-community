// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diff.DiffContext
import com.intellij.diff.EditorDiffViewer
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.tools.util.DiffDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diff.impl.patch.PatchReader
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.backend.navigation.impl.SourceNavigationRequest
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val UNAPPLIED = "a\nb\nc\nd\n"
private const val APPLIED = "a\nB\nX\nc\nd\n"
private const val PATCH = "--- a/src/Foo.txt\n+++ b/src/Foo.txt\n@@ -1,3 +1,4 @@\n a\n-b\n+B\n+X\n c\n@@ -4,1 +5,1 @@\n d\n"

@TestApplication
class PatchDiffViewerNavigationTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val project get() = myFixture.project

  private lateinit var file: PsiFile
  private lateinit var viewer: FrameDiffTool.DiffViewer

  @BeforeEach
  fun setUp() {
    file = myFixture.addFileToProject("src/Foo.txt", UNAPPLIED)
  }

  @Test
  fun testUnifiedContextLine(): Unit = timeoutRunBlocking {
    assertUnified(line = 0, unapplied = 1, applied = 1)
  }

  @Test
  fun testUnifiedRemovedLine(): Unit = timeoutRunBlocking {
    assertUnified(line = 1, unapplied = 2, applied = 2)
  }

  @Test
  fun testUnifiedAddedLine(): Unit = timeoutRunBlocking {
    assertUnified(line = 2, unapplied = 2, applied = 2)
  }

  @Test
  fun testUnifiedSecondAddedLine(): Unit = timeoutRunBlocking {
    assertUnified(line = 3, unapplied = 3, applied = 3)
  }

  @Test
  fun testUnifiedContextLineAfterChange(): Unit = timeoutRunBlocking {
    assertUnified(line = 4, unapplied = 3, applied = 4)
  }

  @Test
  fun testUnifiedSeparatorLineHasNoTarget(): Unit = timeoutRunBlocking {
    withViewer(PatchDiffTool.Unified(), PATCH) { editors ->
      assertNull(navigatable(editors.single(), line = 5))
      assertEquals(4, targetLine(navigatable(editors.single(), line = 6)))
    }
  }

  @Test
  fun testSideBySideAfterSide(): Unit = timeoutRunBlocking {
    // The after editor holds "a", "B", "X", "c", the separator and "d".
    assertSideBySide(line = 1, unapplied = 2, applied = 2)
    assertSideBySide(line = 3, unapplied = 3, applied = 4)
  }

  @Test
  fun testSideBySideSeparatorLineHasNoTarget(): Unit = timeoutRunBlocking {
    withViewer(PatchDiffTool.SideBySide(), PATCH) { editors ->
      assertNull(navigatable(editors[1], line = 4))
    }
  }

  @Test
  fun testNewFileOpensAfterSide(): Unit = timeoutRunBlocking {
    setFileText("a\nb\n")
    withViewer(PatchDiffTool.SideBySide(), "--- /dev/null\n+++ b/src/Foo.txt\n@@ -0,0 +1,2 @@\n+a\n+b\n") { editors ->
      assertEquals(2, targetLine(navigatable(editors.single(), line = 1)))
    }
  }

  @Test
  fun testUnappliedRenameOpensBeforePath(): Unit = timeoutRunBlocking {
    withViewer(PatchDiffTool.Unified(), "--- a/src/Foo.txt\n+++ b/src/Renamed.txt\n@@ -1,3 +1,4 @@\n a\n-b\n+B\n+X\n c\n") { editors ->
      assertEquals(2, targetLine(navigatable(editors.single(), line = 1)))
    }
  }

  @Test
  fun testMissingFileHasNoTarget(): Unit = timeoutRunBlocking {
    withViewer(PatchDiffTool.Unified(), "--- a/src/Missing.txt\n+++ b/src/Missing.txt\n@@ -1,1 +1,1 @@\n-a\n+b\n") { editors ->
      assertNull(navigatable(editors.single(), line = 0))
    }
  }

  private suspend fun assertUnified(line: Int, unapplied: Int, applied: Int) {
    assertLines(PatchDiffTool.Unified(), editorIndex = 0, line, unapplied, applied)
  }

  private suspend fun assertSideBySide(line: Int, unapplied: Int, applied: Int) {
    assertLines(PatchDiffTool.SideBySide(), editorIndex = 1, line, unapplied, applied)
  }

  private suspend fun assertLines(tool: FrameDiffTool, editorIndex: Int, line: Int, unapplied: Int, applied: Int) {
    withViewer(tool, PATCH) { editors ->
      setFileText(UNAPPLIED)
      assertEquals(unapplied, targetLine(navigatable(editors[editorIndex], line)), "unapplied")
      setFileText(APPLIED)
      assertEquals(applied, targetLine(navigatable(editors[editorIndex], line)), "applied")
    }
  }

  private suspend fun withViewer(tool: FrameDiffTool, patchText: String, action: suspend (List<Editor>) -> Unit) {
    val request = PatchDiffRequest(PatchReader(patchText).readTextPatches().single())
    withContext(Dispatchers.EDT) {
      val viewer = tool.createComponent(TestDiffContext(project), request)
      try {
        viewer.init()
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        this@PatchDiffViewerNavigationTest.viewer = viewer
        action((viewer as EditorDiffViewer).editors)
      }
      finally {
        Disposer.dispose(viewer)
      }
    }
  }

  /** Returns the Jump to Source target of the viewer panel with the caret of [editor] at [line]. */
  private fun navigatable(editor: Editor, line: Int): Navigatable? {
    editor.caretModel.moveToOffset(editor.document.getLineStartOffset(line))
    val panel = viewer.component as UiDataProvider
    val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink -> panel.uiDataSnapshot(sink) }
    return context.getData(DiffDataKeys.NAVIGATABLE)
  }

  /** Returns the 1-based line of the target of [navigatable] in the project file. */
  private suspend fun targetLine(navigatable: Navigatable?): Int {
    assertNotNull(navigatable)
    assertTrue(navigatable!!.canNavigateToSource())
    val result = withContext(Dispatchers.Default) { readAction { navigatable.navigationRequest() } }
    val request = assertInstanceOf(SourceNavigationRequest::class.java, result)
    assertEquals(file.virtualFile, request.file)
    return file.fileDocument.getLineNumber(request.offsetMarker!!.startOffset) + 1
  }

  private suspend fun setFileText(text: String) {
    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(project) { file.fileDocument.setText(text) }
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }
  }
}

private class TestDiffContext(private val project: Project) : DiffContext() {
  override fun getProject(): Project = project

  override fun isWindowFocused(): Boolean = true

  override fun isFocusedInWindow(): Boolean = true

  override fun requestFocusInWindow() {}
}
