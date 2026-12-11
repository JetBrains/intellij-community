// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community.impl.debugger

import com.intellij.idea.TestFor
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.console.pydev.IToken
import com.jetbrains.python.console.pydev.PydevCompletionVariant
import com.jetbrains.python.debugger.PyDebugProcessWithConsole
import com.jetbrains.python.debugger.PyDebuggerRuntimeCompletionContributor
import com.jetbrains.python.debugger.PyPlainDebuggerEditorsProvider
import com.jetbrains.python.debugger.pydev.PyDebugCallback
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.concurrent.CopyOnWriteArrayList

@TestFor(classes = [PyDebuggerRuntimeCompletionContributor::class], issues = ["PY-93104"])
@Subsystems.Debugger
@Layers.Functional
class PyDebuggerRuntimeCompletionTest : PyCodeInsightTestCase() {
  @Test
  fun `a qualifier completes with the names of its value`() {
    val process = FakeDebugProcess(attribute("runtime_attr"), attribute("runtime_other"))

    val names = completeInEvaluateDialog("obj.", process)

    assertThat(process.prefixes).containsExactly("obj.")
    assertThat(names).contains("runtime_attr", "runtime_other").doesNotHaveDuplicates()
  }

  @Test
  fun `the typed part of a name filters the names of a nested qualifier`() {
    val process = FakeDebugProcess(attribute("runtime_attr"), attribute("runtime_other"), attribute("other_attr"))

    val names = completeInEvaluateDialog("obj.inner.run", process)

    assertThat(process.prefixes).containsExactly("obj.inner.")
    assertThat(names).contains("runtime_attr", "runtime_other").doesNotContain("other_attr")
  }

  @Test
  fun `a name without a qualifier completes with the names of the frame`() {
    val process = FakeDebugProcess(attribute("runtime_local"), attribute("runtime_other"))

    val names = completeInEvaluateDialog("print(runtime_", process)

    assertThat(process.prefixes).containsExactly("")
    assertThat(names).contains("runtime_local", "runtime_other")
  }

  @Test
  fun `a function gets its parentheses`() {
    val process = FakeDebugProcess(PydevCompletionVariant("compute", "", "(x)", IToken.TYPE_FUNCTION))

    val text = runInEdtAndGet {
      openInEvaluateDialog("obj.comp", process)
      myFixture.completeBasic()
      myFixture.editor.document.text
    }

    assertThat(text).isEqualTo("obj.compute()")
  }

  @Test
  fun `a qualifier with a call gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"))

    val names = completeInEvaluateDialog("make().", process)

    assertThat(process.prefixes).isEmpty()
    assertThat(names).doesNotContain("runtime_attr")
  }

  @Test
  fun `a string gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"))

    val names = completeInEvaluateDialog("print(\"obj.", process)
    val fStringNames = completeInEvaluateDialog("f\"obj.", process)

    assertThat(process.prefixes).isEmpty()
    assertThat(names).doesNotContain("runtime_attr")
    assertThat(fStringNames).doesNotContain("runtime_attr")
  }

  @Test
  fun `a comment gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"))

    val names = completeInEvaluateDialog("x  # obj.", process)

    assertThat(process.prefixes).isEmpty()
    assertThat(names).doesNotContain("runtime_attr")
  }

  @Test
  fun `a replacement field of an f-string completes with runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"), attribute("runtime_other"))

    val names = completeInEvaluateDialog("f\"{obj.", process)

    assertThat(process.prefixes).containsExactly("obj.")
    assertThat(names).contains("runtime_attr", "runtime_other")
  }

  @Test
  fun `a running session gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"))

    val names = completeInEvaluateDialog("obj.", process, suspended = false)

    assertThat(process.prefixes).isEmpty()
    assertThat(names).doesNotContain("runtime_attr")
  }

  @Test
  fun `a stopped session gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"))

    val names = completeInEvaluateDialog("obj.", process, stopped = true)

    assertThat(process.prefixes).isEmpty()
    assertThat(names).doesNotContain("runtime_attr")
  }

  @Test
  fun `a failing debugger gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"), failure = IllegalStateException("The debugger is gone"))

    val names = completeInEvaluateDialog("obj.", process)

    assertThat(process.prefixes).containsExactly("obj.")
    assertThat(names).doesNotContain("runtime_attr")
  }

  @Test
  fun `only a chain of plain names before the caret is a name chain`() {
    fun chain(text: String) = PyDebuggerRuntimeCompletionContributor.NameChain.before(text, text.length)?.let { it.qualifier to it.name }

    assertThat(chain("")).isEqualTo(null to "")
    assertThat(chain("x + na")).isEqualTo(null to "na")
    assertThat(chain("a.b.na")).isEqualTo("a.b" to "na")
    assertThat(chain("a.")).isEqualTo("a" to "")
    assertThat(chain("_a1.__b")).isEqualTo("_a1" to "__b")
    assertThat(chain("1.")).isNull()
    assertThat(chain("1.5")).isNull()
    assertThat(chain("a..b")).isNull()
    assertThat(chain("x[0].")).isNull()
    assertThat(chain("f().na")).isNull()
  }

  @Test
  fun `a fragment without a process gets no runtime names`() {
    val process = FakeDebugProcess(attribute("runtime_attr"))

    val names = completeInEvaluateDialog("obj.", process, bound = false)

    assertThat(process.prefixes).isEmpty()
    assertThat(names).doesNotContain("runtime_attr")
  }

  private fun completeInEvaluateDialog(
    expression: String,
    process: FakeDebugProcess,
    suspended: Boolean = true,
    stopped: Boolean = false,
    bound: Boolean = true,
  ): List<String> = runInEdtAndGet {
    openInEvaluateDialog(expression, process, suspended, stopped, bound)
    myFixture.completeBasic()
    myFixture.lookupElementStrings.orEmpty()
  }

  /** Opens [expression] as the Evaluate Expression dialog of the LSP mode does, with the caret at its end. */
  private fun openInEvaluateDialog(
    expression: String,
    process: FakeDebugProcess,
    suspended: Boolean = true,
    stopped: Boolean = false,
    bound: Boolean = true,
  ) {
    `when`(process.session.isSuspended).thenReturn(suspended)
    `when`(process.session.isStopped).thenReturn(stopped)

    val source = XExpressionImpl(expression, PythonLanguage.INSTANCE, null, EvaluationMode.EXPRESSION)
    val provider: XDebuggerEditorsProvider =
      if (bound) PyPlainDebuggerEditorsProvider(process.session, process) else PyPlainDebuggerEditorsProvider(null, null)
    val document = provider.createDocument(myFixture.project, source, null, EvaluationMode.EXPRESSION)
    val fragment = PsiDocumentManager.getInstance(myFixture.project).getPsiFile(document)!!
    myFixture.configureFromExistingVirtualFile(fragment.virtualFile)
    myFixture.editor.caretModel.moveToOffset(document.textLength)
  }

  private fun attribute(name: String) = PydevCompletionVariant(name, "", "", IToken.TYPE_ATTR)

  /**
   * A debugger that answers [variants] for every prefix, or throws [failure], and records the prefixes.
   * It holds its [session], because the fragment refers to the session only weakly.
   */
  private class FakeDebugProcess(
    private vararg val variants: PydevCompletionVariant,
    private val failure: Exception? = null,
  ) : PyDebugProcessWithConsole {
    val session: XDebugSession = mock(XDebugSession::class.java)

    /** The contributor asks on a pooled thread. */
    val prefixes: MutableList<String?> = CopyOnWriteArrayList()

    override fun getCompletions(prefix: String?): MutableList<PydevCompletionVariant?> {
      prefixes += prefix
      if (failure != null) throw failure
      return mutableListOf<PydevCompletionVariant?>(*variants)
    }

    override fun getDescription(prefix: String?): String = ""

    override fun consoleExec(command: String?, callback: PyDebugCallback<String?>) = Unit

    override fun interruptDebugConsole() = Unit
  }
}
