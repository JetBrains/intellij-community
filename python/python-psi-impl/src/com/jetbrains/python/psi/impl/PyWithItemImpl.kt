// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl

import com.intellij.lang.ASTNode
import com.intellij.openapi.util.Ref
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyNames
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.psi.PyElementVisitor
import com.jetbrains.python.psi.PyWithItem
import com.jetbrains.python.psi.PyWithStatement
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyCallableArgument
import com.jetbrains.python.psi.types.PyLiteralType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeUtil.asUnionSequence
import com.jetbrains.python.psi.types.TypeEvalContext

class PyWithItemImpl(astNode: ASTNode?) : PyElementImpl(astNode), PyWithItem {
  override fun acceptPyVisitor(pyVisitor: PyElementVisitor) {
    pyVisitor.visitPyWithItem(this)
  }

  override fun isSuppressingExceptions(context: TypeEvalContext): Boolean {
    val withStmt = PsiTreeUtil.getParentOfType(this, PyWithStatement::class.java, false) ?: return false
    val exitName = if (withStmt.isAsync) PyNames.AEXIT else PyNames.EXIT
    val exitArguments = List(3) { PyCallableArgument(PyAnyType.unknown) }
    return context.getType(expression).asUnionSequence().all { contextManagerType ->
      val exitCallType = PyCallExpressionHelper.getSpecialMethodCallType(contextManagerType, exitName, exitArguments, context)
                         ?: return@all false
      val exitResultType = if (withStmt.isAsync) {
        Ref.deref(PyTypingTypeProvider.coroutineOrGeneratorElementType(exitCallType.get()))
      }
      else {
        exitCallType.get()
      }
      isSuppressingExitResultType(exitResultType)
    }
  }

  private fun isSuppressingExitResultType(exitResultType: PyType?): Boolean {
    return exitResultType == PyBuiltinCache.getInstance(this).boolType ||
           exitResultType is PyLiteralType && exitResultType.boolValue == true
  }
}
