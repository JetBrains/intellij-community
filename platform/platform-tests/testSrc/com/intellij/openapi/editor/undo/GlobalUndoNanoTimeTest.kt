// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.undo

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.undo.BasicUndoableAction
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.GlobalUndoableAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.command.undo.UndoableAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `UndoManager.getNextGlobalUndoNanoTime` gives the time of the next global action, the action that `undo` with no
 * file editor takes back. `getNextGlobalRedoUndoneNanoTime` and `getLastGlobalChangeNanoTime` tell whether a new
 * global change came after the undo of the next global redo.
 */
@TestApplication
internal class GlobalUndoNanoTimeTest {
  private val projectFixture = projectFixture(openAfterCreation = true)

  private val project: Project get() = projectFixture.get()

  @Test
  fun `a project with no global action has no time of a next undo or redo`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = UndoManager.getInstance(project)

    assertEquals(-1L, manager.getNextGlobalUndoNanoTime())
    assertEquals(-1L, manager.getNextGlobalRedoUndoneNanoTime())
  }

  @Test
  fun `the time of the next global undo is the time of the next global action`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = UndoManager.getInstance(project)
    val before = System.nanoTime()
    recordGlobalChange("First change")
    recordGlobalChange("Second change")
    val after = System.nanoTime()

    val second = manager.getNextGlobalUndoNanoTime()
    assertTrue(second in before..after, "The next undo is a change of this test: $second is not in $before..$after")

    manager.undo(null)

    val first = manager.getNextGlobalUndoNanoTime()
    assertTrue(first in before..<second, "The next undo is the older change: $first is not in $before..<$second")
  }

  @Test
  fun `a global command that ends with a mention of a document keeps its time`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = undoManager(project)
    val before = System.nanoTime()
    runCommand("Change with a mention") {
      manager.undoableActionPerformed(globalChange())
      manager.addDocumentAsAffected(EditorFactory.getInstance().createDocument(""))
    }
    val after = System.nanoTime()

    val pending = manager.getNextGlobalUndoNanoTime()
    assertTrue(pending in before..after, "The pending command has the time of its change: $pending is not in $before..$after")
    manager.flushCurrentCommandMerger()
    assertEquals(pending, manager.getNextGlobalUndoNanoTime(), "The group on the stack keeps the time")
  }

  @Test
  fun `a global action that is not valid has no time`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = undoManager(project)
    val undoDocument = EditorFactory.getInstance().createDocument("")
    val redoDocument = EditorFactory.getInstance().createDocument("")
    runCommand("To undo") { manager.undoableActionPerformed(globalChange(undoDocument)) }
    runCommand("To redo") { manager.undoableActionPerformed(globalChange(redoDocument)) }
    manager.undo(null)
    assertTrue(manager.getNextGlobalUndoNanoTime() > 0, "The action to undo has a time while it is valid")
    assertTrue(manager.getNextGlobalRedoUndoneNanoTime() > 0, "The action to redo has a time while it is valid")

    manager.invalidateActionsFor(DocumentReferenceManager.getInstance().create(undoDocument))
    manager.invalidateActionsFor(DocumentReferenceManager.getInstance().create(redoDocument))

    assertFalse(manager.isUndoAvailable(null))
    assertEquals(-1L, manager.getNextGlobalUndoNanoTime())
    assertFalse(manager.isRedoAvailable(null))
    assertEquals(-1L, manager.getNextGlobalRedoUndoneNanoTime())
  }

  @Test
  fun `a read of the time of the next global undo keeps the pending local commands`(): Unit = timeoutRunBlocking(
    context = Dispatchers.EDT,
  ) {
    val manager = undoManager(project)
    val document = EditorFactory.getInstance().createDocument("")
    val reference = DocumentReferenceManager.getInstance().create(document)
    val groupId = Any()
    recordGlobalChange("Older global change")
    runCommand("Local change", groupId) { manager.undoableActionPerformed(localChange(document)) }

    assertTrue(manager.getNextGlobalUndoNanoTime() > 0, "The older global change is the next global undo")

    assertEquals(0, manager.getStackSize(reference, true), "The local command is still pending")
    runCommand("Local change", groupId) { manager.undoableActionPerformed(localChange(document)) }
    manager.flushCurrentCommandMerger()
    assertEquals(1, manager.getStackSize(reference, true), "Both local commands are one group")
  }

  @Test
  fun `the next redo has the time of its undo`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = undoManager(project)
    recordGlobalChange("First change")
    recordGlobalChange("Second change")
    assertEquals(-1L, manager.getNextGlobalRedoUndoneNanoTime(), "Nothing is undone yet")
    val second = manager.getNextGlobalUndoNanoTime()

    manager.undo(null)
    val afterFirstUndo = System.nanoTime()

    val secondUndone = manager.getNextGlobalRedoUndoneNanoTime()
    assertTrue(secondUndone in (second + 1)..afterFirstUndo, "The undo is later than the change")

    manager.undo(null)

    val firstUndone = manager.getNextGlobalRedoUndoneNanoTime()
    assertTrue(firstUndone > secondUndone, "The change that was undone last has the largest time: $firstUndone, $secondUndone")

    manager.redo(null)

    assertEquals(secondUndone, manager.getNextGlobalRedoUndoneNanoTime(), "A redo keeps the time of the other undo")
  }

  @Test
  fun `only a new global change gives a new time of the last global change`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = undoManager(project)
    val document = EditorFactory.getInstance().createDocument("")
    val before = System.nanoTime()
    recordGlobalChange("Global change")

    val changed = manager.getLastGlobalChangeNanoTime()
    assertTrue(changed in before..System.nanoTime(), "A global command sets the time: $changed")

    runCommand("Local change") { manager.undoableActionPerformed(localChange(document)) }
    assertEquals(changed, manager.getLastGlobalChangeNanoTime(), "A local command keeps the global redo actions")
    manager.undo(null)
    assertEquals(changed, manager.getLastGlobalChangeNanoTime(), "An undo is no new change")
    manager.redo(null)
    assertEquals(changed, manager.getLastGlobalChangeNanoTime(), "A redo is no new change")

    recordGlobalChange("Next global change")
    assertTrue(manager.getLastGlobalChangeNanoTime() > changed)
  }

  private fun recordGlobalChange(name: String) {
    runCommand(name) { UndoManager.getInstance(project).undoableActionPerformed(globalChange()) }
  }

  private fun runCommand(name: String, groupId: Any? = null, command: () -> Unit) {
    CommandProcessor.getInstance().executeCommand(project, command, name, groupId, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
  }

  /** A global action of [documents], or of no document. */
  private fun globalChange(vararg documents: Document): UndoableAction = object : GlobalUndoableAction(*documents) {
    override fun undo() {}

    override fun redo() {}
  }

  /** An action of [document] that is not global. */
  private fun localChange(document: Document): UndoableAction = object : BasicUndoableAction(document) {
    override fun undo() {}

    override fun redo() {}
  }
}
