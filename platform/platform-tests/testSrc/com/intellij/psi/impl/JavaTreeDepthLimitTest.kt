// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.codeInsight.daemon.impl.TestDaemonCodeAnalyzerImpl
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.command.undo.UndoUtil
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.text.BlockSupport
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ref.GCWatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/** Each call adds two levels to the tree, so the chain is deeper than [BlockSupport.INCREMENTAL_REPARSE_DEPTH_LIMIT]. */
private val DEEP_CHAIN = "new StringBuilder()" + ".append(1)".repeat(600)

/**
 * Checks the lifetime of [BlockSupport.TREE_DEPTH_LIMIT_EXCEEDED] on a Java file.
 * A method body is a collapsed chameleon in the parse of the file, so the parse of the file does not see its depth.
 * While the file has the mark, each commit replaces the whole file and makes each PSI element of the file invalid.
 * [TreeDepthMarkCheck] clears the mark after a commit if no part of the file is deep.
 */
@TestApplication
class JavaTreeDepthLimitTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture()
  }

  private val fixture by lightJavaCodeInsightFixture(projectFixture)

  private val project: Project get() = fixture.project

  private val check: TreeDepthMarkCheck
    get() = project.service<DocumentCommitThread.PerProjectDocumentCommitRegistry>().treeDepthMarkCheck

  @Test
  fun fileWithoutItsDeepExpressionLosesTheDepthMark(): Unit = timeoutRunBlocking {
    val file = configureDeep("class A { int f = 1; void m() { Object x = $DEEP_CHAIN; } }")
    val document = fixture.editor.document
    val deepStart = document.text.indexOf(DEEP_CHAIN)
    change(document) { document.replaceString(deepStart, deepStart + DEEP_CHAIN.length, "2") }
    waitForScheduledChecks()
    assertFalse(BlockSupport.isTooDeep(file), "the depth mark of the shallow file")

    val fieldF = requireNotNull(readAction { file.findElementAt(document.text.indexOf("f =")) })
    change(document) { document.insertString(document.text.indexOf("2"), "3") }
    assertTrue(readAction { fieldF.isValid }, "the field outside of the changed method")
  }

  @Test
  fun fileWithItsDeepExpressionKeepsTheDepthMark(): Unit = timeoutRunBlocking {
    val file = configureDeep("class A { int f = 1; void m() { Object x = $DEEP_CHAIN; } void n() { int y = 2; } }")
    val document = fixture.editor.document
    change(document) { document.insertString(document.text.indexOf("2;"), "3") }
    waitForScheduledChecks()
    assertTrue(BlockSupport.isTooDeep(file), "the depth mark of the deep file")
  }

  @Test
  fun checkKeepsTheMethodBodiesCollapsed(): Unit = timeoutRunBlocking {
    val file = configureDeep("class A { void m() { Object x = $DEEP_CHAIN; } void n() { int y = 2; } }")
    val document = fixture.editor.document
    val deepStart = document.text.indexOf(DEEP_CHAIN)
    change(document) { document.replaceString(deepStart, deepStart + DEEP_CHAIN.length, "1") }
    waitForScheduledChecks()
    assertFalse(BlockSupport.isTooDeep(file), "the depth mark of the shallow file")

    readAction {
      for (method in (file as PsiJavaFile).classes[0].methods) {
        val body = requireNotNull(method.body)
        assertFalse((body.node as LazyParseableElement).isParsed, "the parse of the body of ${method.name}")
      }
    }
  }

  @Test
  fun fullReparseOfTreeMadeDeepByPsiChangeReplacesTheFile(): Unit = timeoutRunBlocking {
    val file = configure("class A { Object f = null; }")
    writeCommandAction(project, "") {
      val field = (file as PsiJavaFile).classes[0].fields[0]
      val initializer = requireNotNull(field.initializer)
      initializer.replace(JavaPsiFacade.getElementFactory(project).createExpressionFromText(DEEP_CHAIN, field))
    }
    assertFalse(BlockSupport.isTooDeep(file), "the depth mark after the PSI change")
    val aClass = readAction { (file as PsiJavaFile).classes[0] }

    val document = fixture.editor.document
    // New tokens, because the leaf reparse gives an identifier a new text without a full reparse.
    change(document) { document.insertString(document.text.indexOf("A {") + 1, " extends B") }
    assertTrue(BlockSupport.isTooDeep(file), "the depth mark after the full reparse")
    assertEquals(document.text, readAction { file.text }, "the text of the file after the full reparse")
    assertFalse(readAction { aClass.isValid }, "the class after the full reparse")
  }

  @Test
  fun fullReparseOfCopyPutsTheDepthMarkOnTheCopy(): Unit = timeoutRunBlocking {
    val file = configure("class A { Object f = null; }")
    val copy = readAction { file.copy() as PsiFile }
    assertSame(file, copy.originalFile)
    // A ModCommand changes a copy like this one.
    val document = readAction { copy.fileDocument }

    change(document) { document.setText("class A { Object f = $DEEP_CHAIN; }") }
    assertTrue(BlockSupport.isTooDeep(copy), "the depth mark of the copy")
    assertFalse(BlockSupport.isTooDeep(file), "the depth mark of the original file")
  }

  @Test
  fun fullReparseOfCopyOfDeepFileReplacesTheCopy(): Unit = timeoutRunBlocking {
    val text = "class A { void m() { Object o = $DEEP_CHAIN; } }"
    val file = configureDeep(text, ".append")

    val copy = readAction { file.copy() as PsiFile }
    assertTrue(BlockSupport.isTooDeep(copy), "the depth mark of the copy")
    val method = readAction { (copy as PsiJavaFile).classes[0].methods[0] }
    val document = readAction { copy.fileDocument }
    val newText = text.replace("class A", "class B").replace("; } }", ".append(2); } }")
    change(document) { document.setText(newText) }
    assertEquals(newText, readAction { copy.text }, "the text of the copy after the full reparse")
    assertFalse(readAction { method.isValid }, "the method of the copy after the full reparse")
  }

  @Test
  fun checkHoldsNoFile(): Unit = timeoutRunBlocking {
    val watcher = createRegisteredFile()
    // End the task that resumes `change` after the commit on the EDT, so that its stack frame does not hold the file.
    yield()
    // The daemon handles the change of the file in the background: its flush iterates the file status map with the document of the file,
    // so it holds the file until the flush ends.
    withContext(Dispatchers.EDT) {
      TestDaemonCodeAnalyzerImpl(project).waitForUpdateFileStatusBackgroundQueueInTests()
    }
    watcher.ensureCollected()
    assertEquals(0, check.registeredFileCount(), "the registered files after the collection of the file")
  }

  /** Creates a deep file that is not in the project, and commits a change of it, so the check registers the file. */
  private suspend fun createRegisteredFile(): GCWatcher {
    waitForScheduledChecks()
    val text = "class B { void m() { Object x = $DEEP_CHAIN; } }"
    val file = readAction {
      PsiFileFactory.getInstance(project).createFileFromText("B.java", JavaFileType.INSTANCE, text, System.currentTimeMillis(), true)
    }
    parseDeepPart(file, text, ".append")

    val documentManager = PsiDocumentManager.getInstance(project)
    val document = requireNotNull(readAction { documentManager.getDocument(file) })
    // The undo manager holds the file of an undoable change.
    UndoUtil.disableUndoFor(document)
    // A background commit of the change holds the file until its commit job ends.
    (documentManager as PsiDocumentManagerEx).disableBackgroundCommit(fixture.testRootDisposable)
    change(document) { document.insertString(0, " ") }
    assertEquals(1, check.registeredFileCount(), "the registered files after the commit")
    return GCWatcher.tracking(file)
  }

  private suspend fun configure(text: String): PsiFile = withContext(Dispatchers.EDT) {
    writeIntentReadAction { fixture.configureByText("A.java", text) }
  }

  /** Configures the file and parses the deep method body, so the file gets the mark. */
  private suspend fun configureDeep(text: String, deepPart: String = ".append"): PsiFile {
    val file = configure(text)
    parseDeepPart(file, text, deepPart)
    return file
  }

  private suspend fun parseDeepPart(file: PsiFile, text: String, deepPart: String) {
    requireNotNull(readAction { file.findElementAt(text.indexOf(deepPart)) }) { "the leaf in the deep method body" }
    assertTrue(BlockSupport.isTooDeep(file), "the depth mark after the parse of the deep method body")
  }

  /** Changes the document in a write command and commits it. */
  private suspend fun change(document: Document, action: () -> Unit) {
    writeCommandAction(project, "", action)
    withContext(Dispatchers.EDT) {
      writeIntentReadAction { PsiDocumentManager.getInstance(project).commitDocument(document) }
    }
  }

  private fun waitForScheduledChecks() {
    check.waitForScheduledChecks(30, TimeUnit.SECONDS)
  }
}
