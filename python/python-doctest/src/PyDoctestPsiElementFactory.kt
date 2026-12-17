// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.doctest

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.jetbrains.python.PyPsiElementFactory
import com.jetbrains.python.ast.impl.PyAstFileImpl
import org.jetbrains.annotations.ApiStatus
import java.util.function.Function

@ApiStatus.Internal
open class PyDoctestPsiElementFactory {
  open val referenceExpressionConstructor: Function<in ASTNode, out PsiElement> =
    Function { node -> PyPsiElementFactory.getInstance().referenceExpressionConstructor.apply(node) }

  open fun createFile(viewProvider: FileViewProvider): PsiFile =
    PyAstFileImpl(viewProvider, PyDoctestLanguageDialect.getInstance(), PyDoctestFileType.INSTANCE)

  companion object {
    @JvmStatic
    fun getInstance(): PyDoctestPsiElementFactory = ApplicationManager.getApplication().service<PyDoctestPsiElementFactory>()
  }
}
