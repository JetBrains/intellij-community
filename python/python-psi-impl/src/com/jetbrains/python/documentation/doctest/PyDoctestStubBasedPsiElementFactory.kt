// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.documentation.doctest

import com.intellij.lang.ASTNode
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.python.doctest.PyDoctestPsiElementFactory
import java.util.function.Function

internal class PyDoctestStubBasedPsiElementFactory : PyDoctestPsiElementFactory() {
  override val referenceExpressionConstructor: Function<in ASTNode, out PsiElement> =
    Function { node -> PyDoctestReferenceExpression(node) }

  override fun createFile(viewProvider: FileViewProvider): PsiFile = PyDoctestFile(viewProvider)
}