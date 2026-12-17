// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.parsing

import com.intellij.openapi.application.EDT
import com.intellij.psi.PsiFile
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.createFileWithDocument
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.parsing.console.PythonConsoleData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Makes each one-char insertion and deletion at each offset of the samples with the leaf reparse on,
 * and compares the tree after the commit with a new parse.
 * The samples have identifiers, strings, comments and soft keywords, the leaves of `PyReparseableTokenType`.
 */
@Subsystems.Parsing
@Layers.Functional
@TestApplication
class PythonReparseableLeavesBruteForceTest {
  private val project get() = projectFixture.get()

  @Test
  @RegistryKey(key = "python.ast.leaves.incremental.reparse", value = "true")
  // The reparse of a statement list gives wrong trees in these samples (PY-95046). This test checks only the leaves.
  @RegistryKey(key = "python.statement.lists.incremental.reparse", value = "false")
  fun testBruteForceGivesTheTreeOfAFullParse() = timeoutRunBlocking(2.minutes) {
    withContext(Dispatchers.EDT) {
      val support = ChildrenReparseTestSupport(project, open = { text, fileName -> createFileWithDocument(project, fileName, text) },
                                               editor = { error("no editor") }, defaultFileName = "a.py")
      val samples = listOf(
        "def foo(a, b=1):\n    return a + bar(b)  # c\n",
        "x = 'ab' + \"cd\"\nclass C(B): pass\n",
        "async def f():\n    await g(x, *y, **z)\n",
        // An identifier next to a string: without its first char, "xr" is the prefix of a raw string.
        "print(xr'a', xb\"c\")\n",
        // The parser reads the text of a soft keyword: `_` is a wildcard pattern, `type`, `match` and `case` start a statement.
        "match c:\n    case _x:\n        pass\n",
        "typ X = int\nmatc x:\n    case 1: pass\n",
      )
      val result = support.bruteForce(samples, chars = "a1r_eh '\"#(:\n")
      result.assertNoProblem()
      assertTrue(result.count(ChildrenReparseTestSupport.LEAF) > 100, "too few leaf reparses: ${result.kinds}")
    }
  }

  @Test
  @RegistryKey(key = "python.ast.leaves.incremental.reparse", value = "true")
  fun testBruteForceInAnIPythonConsoleGivesTheTreeOfAFullParse() = timeoutRunBlocking(2.minutes) {
    withContext(Dispatchers.EDT) {
      val consoleData = PythonConsoleData().apply {
        isIPythonEnabled = true
        setIPythonMagicCommands(listOf("ls"))
      }
      // The virtual file of a console holds the console data, as in the IDE.
      fun consoleFile(text: String, fileName: String): PsiFile =
        createFileWithDocument(project, fileName, text).also { it.viewProvider.virtualFile.putUserData(PythonConsoleData.KEY, consoleData) }

      // The console parser reads the console data from the original file, so a new parse is a copy of a console file.
      fun freshConsoleParse(file: PsiFile): PsiFile {
        val copy = createFileWithDocument(project, "fresh.py", file.text)
        (copy.viewProvider.virtualFile as LightVirtualFile).originalFile = file.viewProvider.virtualFile
        return copy
      }
      val support = ChildrenReparseTestSupport(project, open = ::consoleFile, editor = { error("no editor") }, defaultFileName = "a.py",
                                               freshParse = ::freshConsoleParse)
      // With automagic, a statement that starts with a magic command name is an IPython command.
      val result = support.bruteForce(listOf("l -a\nx = 1\n"), chars = "s")
      result.assertNoProblem()
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
