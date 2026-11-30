// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.PsiBasedModCommandAction
import com.intellij.psi.PsiElementVisitor
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.inspections.PyLazyImports.Redundancy
import com.jetbrains.python.inspections.quickfix.PyRemoveLazyKeywordQuickFix
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/** Reports a `lazy` import (PEP 810) that the module-level code reifies or imports eagerly anyway. */
@ApiStatus.Internal
class PyRedundantLazyImportInspection : PyInspection() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean, session: LocalInspectionToolSession): PsiElementVisitor =
    Visitor(holder, PyInspectionVisitor.getContext(session))

  private class Visitor(holder: ProblemsHolder, context: TypeEvalContext) : PyInspectionVisitor(holder, context) {
    override fun visitPyFile(node: PyFile) {
      if (!supportsLazyImports(node)) return
      val analysis = PyLazyImports.of(node, myTypeEvalContext)
      for (statement in analysis.lazyImports) {
        val redundancy = analysis.findRedundancy(statement) ?: continue
        val keyword = statement.lazyKeyword ?: continue
        when (redundancy) {
          is Redundancy.EagerImport -> registerProblem(
            keyword,
            PyPsiBundle.message("INSP.redundant.lazy.import.eager.import", redundancy.moduleQName.toString()),
            PyRemoveLazyKeywordQuickFix(),
            LocalQuickFix.from(NavigateToEagerImport(redundancy.eagerImport))!!,
          )
          is Redundancy.ReadDuringModuleInit -> registerProblem(
            keyword,
            PyPsiBundle.message("INSP.redundant.lazy.import.read.during.module.init", redundancy.element.visibleName),
            PyRemoveLazyKeywordQuickFix(),
          )
        }
      }
    }
  }

  private class NavigateToEagerImport(eagerImport: PyImportStatementBase) :
    PsiBasedModCommandAction<PyImportStatementBase>(eagerImport) {
    override fun getFamilyName(): String = PyPsiBundle.message("QFIX.navigate.to.eager.import")

    override fun perform(context: ActionContext, element: PyImportStatementBase): ModCommand = ModCommand.select(element)
  }
}
