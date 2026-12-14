// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class PatchPathLineTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun testIndexLine(): Unit = timeoutRunBlocking {
    doTest("Index: src/Foo.txt", "src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testBeforeHeaderCutsTimeStamp(): Unit = timeoutRunBlocking {
    doTest("--- a/src/Foo.txt\t(revision 1)", "a/src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testAfterHeader(): Unit = timeoutRunBlocking {
    doTest("+++ b/src/Foo.txt", "b/src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testContextHeader(): Unit = timeoutRunBlocking {
    doTest("*** src/Foo.txt", "src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testGitCommand(): Unit = timeoutRunBlocking {
    doTest("diff --git a/src/Foo.txt b/src/Foo.txt", "a/src/Foo.txt" to "src/Foo.txt", "b/src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testOtherCommand(): Unit = timeoutRunBlocking {
    doTest("diff -u old/Foo.txt new/Foo.txt", "old/Foo.txt" to "old/Foo.txt", "new/Foo.txt" to "new/Foo.txt")
  }

  @Test
  fun testDevNull(): Unit = timeoutRunBlocking {
    doTest("--- /dev/null")
  }

  @Test
  fun testQuotedPath(): Unit = timeoutRunBlocking {
    doTest("--- \"a/src/Fo o.txt\"", "\"a/src/Fo o.txt\"" to "src/Fo o.txt")
  }

  @Test
  fun testDiffstatLine(): Unit = timeoutRunBlocking {
    doDiffstatTest(" src/Foo.txt    |  144 +-", "src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testDiffstatLineWithShortenedPath(): Unit = timeoutRunBlocking {
    doDiffstatTest(" .../src/Foo.txt | 2 +-", ".../src/Foo.txt" to "src/Foo.txt")
  }

  @Test
  fun testOnlyShortenedDiffstatPathIsShortened(): Unit = timeoutRunBlocking {
    for ((text, shortened) in listOf("Subject: x\n---\n .../src/Foo.txt | 2 +-\n" to true,
                                     "Subject: x\n---\n src/Foo.txt | 2 +-\n" to false,
                                     "--- a/.../src/Foo.txt" to false)) {
      val file = myFixture.configureByText("a.patch", text)
      readAction {
        val element = PsiTreeUtil.findChildOfType(file, PatchPathLine::class.java)!!
        assertEquals(shortened, element.paths().single().shortened, text)
      }
    }
  }

  @Test
  fun testDiffstatLineWithRename(): Unit = timeoutRunBlocking {
    doDiffstatTest(" src/Foo.txt => lib/Bar.txt | 0", "lib/Bar.txt" to "lib/Bar.txt")
  }

  @Test
  fun testDiffstatLineWithRenameInBracesHasNoPath(): Unit = timeoutRunBlocking {
    doDiffstatTest(" src/{Foo.txt => Bar.txt} | 4 ++--")
  }

  @Test
  fun testDiffstatLineOfBinaryFile(): Unit = timeoutRunBlocking {
    doDiffstatTest(" img/a.png | Bin 0 -> 1234 bytes", "img/a.png" to "img/a.png")
  }

  @Test
  fun testDiffstatLineWithSpaceInPath(): Unit = timeoutRunBlocking {
    doDiffstatTest(" src/Fo o.txt | 1 +", "src/Fo o.txt" to "src/Fo o.txt")
  }

  @Test
  fun testDiffstatSummaryIsNoPathLine(): Unit = timeoutRunBlocking {
    val file = myFixture.configureByText("a.patch", "Subject: x\n---\n 1 file changed, 1 insertion(+)\n")
    readAction { assertNull(PsiTreeUtil.findChildOfType(file, PatchPathLine::class.java)) }
  }

  @Test
  fun testQuotedPathDecodesEscapes(): Unit = timeoutRunBlocking {
    doTest("+++ \"b/src/\\321\\204.txt\"", "\"b/src/\\321\\204.txt\"" to "src/\u0444.txt")
  }

  @Test
  fun testQuotedPathWithBrokenEscapeKeepsIt(): Unit = timeoutRunBlocking {
    doTest("+++ \"b/src/a\\\"", "\"b/src/a\\\"" to "src/a\\")
  }

  @Test
  fun testUnquotedPathKeepsBackslashes(): Unit = timeoutRunBlocking {
    doTest("--- a\\b.txt", "a\\b.txt" to "a\\b.txt")
  }

  private suspend fun doTest(line: String, vararg expected: Pair<String, String>) {
    val file = myFixture.configureByText("a.patch", line)
    val actual = readAction {
      val element = PsiTreeUtil.findChildOfType(file, PatchPathLine::class.java)!!
      element.paths().map { it.range.substring(element.text) to it.path }
    }
    assertEquals(expected.toList(), actual)
  }

  /** A diffstat line follows the `---` line of the preface. At the text start, the `---` line is a removed line. */
  private suspend fun doDiffstatTest(line: String, vararg expected: Pair<String, String>) {
    val file = myFixture.configureByText("a.patch", "Subject: x\n---\n$line\n")
    val actual = readAction {
      val element = PsiTreeUtil.findChildOfType(file, PatchPathLine::class.java)!!
      assertEquals(line, element.text)
      element.paths().map { it.range.substring(element.text) to it.path }
    }
    assertEquals(expected.toList(), actual)
  }
}
