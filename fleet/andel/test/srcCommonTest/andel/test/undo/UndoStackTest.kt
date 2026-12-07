package andel.test.undo

import andel.undo.UndoStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UndoStackTest {
  @Test
  fun `push and remove executed commands`() {
    val stack = UndoStack<String>()
      .pushExecuted("first")
      .pushExecuted("second")

    assertEquals("second", stack.peekExecuted())

    val (afterSecondRemoved, second) = stack.removeNextExecuted()!!
    assertEquals("second", second)
    assertEquals("first", afterSecondRemoved.peekExecuted())

    val (afterFirstRemoved, first) = afterSecondRemoved.removeNextExecuted()!!
    assertEquals("first", first)
    assertNull(afterFirstRemoved.peekExecuted())
    assertNull(afterFirstRemoved.removeNextExecuted())
  }

  @Test
  fun `push and remove reverted commands`() {
    val stack = UndoStack<String>()
      .pushReverted("first")
      .pushReverted("second")

    assertEquals("second", stack.peekReverted())

    val (afterSecondRemoved, second) = stack.removeNextReverted()!!
    assertEquals("second", second)
    assertEquals("first", afterSecondRemoved.peekReverted())

    val (afterFirstRemoved, first) = afterSecondRemoved.removeNextReverted()!!
    assertEquals("first", first)
    assertNull(afterFirstRemoved.peekReverted())
    assertNull(afterFirstRemoved.removeNextReverted())
  }

  @Test
  fun `push executed appends command by default`() {
    val stack = UndoStack<String>()
      .pushExecuted("first")
      .pushExecuted("second")

    val (afterSecondRemoved, second) = stack.removeNextExecuted()!!
    val (_, first) = afterSecondRemoved.removeNextExecuted()!!

    assertEquals("second", second)
    assertEquals("first", first)
  }

  @Test
  fun `push executed clears reverted commands when command is appended`() {
    val stack = UndoStack<String>()
      .pushReverted("redo")
      .pushExecuted("executed")

    assertEquals("executed", stack.peekExecuted())
    assertNull(stack.peekReverted())
  }

  @Test
  fun `push executed can append amended command`() {
    val appendUppercase = UndoStack.Amend<String> { _, next ->
      UndoStack.Action.Append(next.uppercase())
    }

    val stack = UndoStack<String>().pushExecuted("first", appendUppercase)

    assertEquals("FIRST", stack.peekExecuted())
  }

  @Test
  fun `push executed can replace previous command with merged command`() {
    val mergeConsequentCommands = UndoStack.Amend<String> { prev, next ->
      if (prev == null) UndoStack.Action.Append(next)
      else UndoStack.Action.Replace("$prev+$next")
    }

    val stack = UndoStack<String>()
      .pushExecuted("first", mergeConsequentCommands)
      .pushExecuted("second", mergeConsequentCommands)

    assertEquals("first+second", stack.peekExecuted())
    val (afterMergedRemoved, merged) = stack.removeNextExecuted()!!
    assertEquals("first+second", merged)
    assertNull(afterMergedRemoved.peekExecuted())
  }

  @Test
  fun `push executed keeps reverted commands when previous command is replaced`() {
    val mergeConsequentCommands = UndoStack.Amend<String> { prev, next ->
      if (prev == null) UndoStack.Action.Append(next)
      else UndoStack.Action.Replace("$prev+$next")
    }

    val stack = UndoStack<String>()
      .pushExecuted("first")
      .pushReverted("redo")
      .pushExecuted("second", mergeConsequentCommands)

    assertEquals("first+second", stack.peekExecuted())
    assertEquals("redo", stack.peekReverted())
  }

  @Test
  fun `push executed can ignore command`() {
    val ignoreCommand = UndoStack.Amend<String> { _, _ ->
      UndoStack.Action.Nothing()
    }

    val stack = UndoStack<String>()
      .pushExecuted("first")
      .pushExecuted("second", ignoreCommand)

    assertEquals("first", stack.peekExecuted())
  }

  @Test
  fun `push executed keeps reverted commands when command is ignored`() {
    val ignoreCommand = UndoStack.Amend<String> { _, _ ->
      UndoStack.Action.Nothing()
    }

    val stack = UndoStack<String>()
      .pushExecuted("first")
      .pushReverted("redo")
      .pushExecuted("ignored", ignoreCommand)

    assertEquals("first", stack.peekExecuted())
    assertEquals("redo", stack.peekReverted())
  }

  @Test
  fun `push executed from reverted preserves other reverted commands`() {
    val stack = UndoStack<String>()
      .pushReverted("first")
      .pushExecutedFromReverted("redone")

    assertEquals("redone", stack.peekExecuted())
    assertEquals("first", stack.peekReverted())
  }
}
