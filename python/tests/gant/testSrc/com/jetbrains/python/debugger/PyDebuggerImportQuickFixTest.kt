// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.debugger

import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.idea.TestFor
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.impl.XSourcePositionImpl
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.impl.PyCodeFragmentWithHiddenImports
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The Import quick fix in the Evaluate dialog adds a hidden import to the fragment of [PyDebuggerEditorsProvider]. */
@Subsystems.Debugger
@Layers.Functional
@TestFor(classes = [PyCodeFragmentWithHiddenImports::class, PyDebuggerEditorsProvider::class], issues = ["PY-94977"])
class PyDebuggerImportQuickFixTest : PyCodeInsightTestCase() {
  @Test
  fun `the Import quick fix of an evaluated expression puts the import into its custom info`() = runInEdtAndWait {
    val provider = PyDebuggerEditorsProvider()
    val document = openFragment(provider, XExpressionImpl.fromText("dedent('  hi')"))
    assertThat(errors()).containsExactly("Unresolved reference 'dedent'")

    importDedent()

    assertThat(expressionOf(provider, document).customInfo).isEqualTo("from textwrap import dedent")
  }

  @Test
  fun `an expression from the history resolves the name of its hidden import`() = runInEdtAndWait {
    val recalled = XExpressionImpl("dedent('  hi')", PythonLanguage.INSTANCE, "from textwrap import dedent", EvaluationMode.EXPRESSION)
    openFragment(PyDebuggerEditorsProvider(), recalled)

    assertThat(errors()).isEmpty()
  }

  /** Opens an editor on a fragment of [provider] for [expression], paused on `print(x)` in `main`, as the Evaluate dialog does. */
  private fun openFragment(provider: PyDebuggerEditorsProvider, expression: XExpression): Document {
    val main = mainFile()
    val document = runReadAction {
      provider.createDocument(myFixture.project, expression, XSourcePositionImpl.create(main, 2), EvaluationMode.EXPRESSION)
    }
    myFixture.configureFromExistingVirtualFile(PsiDocumentManager.getInstance(myFixture.project).getPsiFile(document)!!.virtualFile)
    myFixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    myFixture.editor.caretModel.moveToOffset(1)
    return document
  }

  private fun mainFile(): VirtualFile =
    myFixture.findFileInTempDir("main.py")
    ?: myFixture.addFileToProject("main.py", "def main():\n    x = 10\n    print(x)\n\n\nmain()\n").virtualFile

  private fun importDedent() {
    val fix = myFixture.availableIntentions.single { it.text == "Import 'textwrap.dedent'" }
    ShowIntentionActionsHandler.chooseActionAndInvoke(myFixture.file, myFixture.editor, fix, fix.text)
  }

  private fun expressionOf(provider: PyDebuggerEditorsProvider, document: Document): XExpression =
    provider.createExpression(myFixture.project, document, PythonLanguage.INSTANCE, EvaluationMode.EXPRESSION)

  private fun errors(): List<String?> =
    myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }.map { it.description }
}
