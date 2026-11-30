// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix

import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.parentOfType
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.inspections.lazyKeyword
import com.jetbrains.python.psi.PyImportStatementBase

internal class PyRemoveLazyKeywordQuickFix : PsiUpdateModCommandQuickFix() {
  override fun getFamilyName(): String = PyPsiBundle.message("QFIX.remove.lazy.keyword")

  override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
    val statement = element.parentOfType<PyImportStatementBase>(withSelf = true) ?: return
    val keyword = statement.lazyKeyword ?: return
    var end = keyword.nextSibling
    while (end is PsiWhiteSpace || end?.node?.elementType == PyTokenTypes.BACKSLASH) {
      end = end.nextSibling
    }
    statement.node.removeRange(keyword.node, end?.node)
  }
}
