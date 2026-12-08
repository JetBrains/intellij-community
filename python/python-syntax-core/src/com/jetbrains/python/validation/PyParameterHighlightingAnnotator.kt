// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.validation

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiElement
import com.intellij.psi.util.parentOfType
import com.jetbrains.python.ast.PyAstElementVisitor
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.ast.PyAstKeywordArgument
import com.jetbrains.python.ast.PyAstNamedParameter
import com.jetbrains.python.ast.PyAstParameter
import com.jetbrains.python.ast.PyAstReferenceExpression
import com.jetbrains.python.ast.impl.ParamHelperCore
import com.jetbrains.python.ast.impl.PyUtilCore
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtilCore
import com.jetbrains.python.highlighting.PyHighlighter
import org.jetbrains.annotations.ApiStatus

/**
 * Highlights the parameters of a function, the references to them, and the keyword arguments from the AST. The first
 * parameter of a method gets the color of `self`. It runs in dumb mode, so a process without indexes, such as
 * JetBrains Light before the smart mode, gets the colors too.
 */
@ApiStatus.Internal
class PyParameterHighlightingAnnotator : PyAnnotatorBase(), DumbAware {
  override fun runInBatchMode(): Boolean = false

  override fun annotate(element: PsiElement, holder: PyAnnotationHolder) {
    if (holder.isBatchMode) return
    element.accept(MyVisitor(holder))
  }

  private class MyVisitor(private val holder: PyAnnotationHolder) : PyAstElementVisitor() {
    override fun visitPyParameter(node: PyAstParameter) {
      if (node.parentOfType<PyAstFunction>() == null) return
      val isContainer = node is PyAstNamedParameter && (node.isPositionalContainer || node.isKeywordContainer)
      val target = if (isContainer) node else node.firstChild ?: return
      holder.addHighlightingAnnotation(target, attributesKey(node))
    }

    override fun visitPyReferenceExpression(node: PyAstReferenceExpression) {
      if (node.isQualified) return
      val name = node.referencedName ?: return
      val function = node.parentOfType<PyAstFunction>() ?: return
      val parameter = findParameter(function, name) ?: return
      holder.addHighlightingAnnotation(node, attributesKey(parameter))
    }

    override fun visitPyKeywordArgument(node: PyAstKeywordArgument) {
      val keywordNode = node.keywordNode ?: return
      holder.addHighlightingAnnotation(keywordNode, PyHighlighter.PY_KEYWORD_ARGUMENT)
    }

    private fun attributesKey(parameter: PyAstParameter): TextAttributesKey =
      if (PyUtilCore.isSelfDumbAware(parameter)) PyHighlighter.PY_SELF_PARAMETER else PyHighlighter.PY_PARAMETER

    /** Looks the parameter up in [function], and then in each function that encloses it. */
    private fun findParameter(function: PyAstFunction, name: String): PyAstNamedParameter? =
      generateSequence(function) { ScopeUtilCore.getScopeOwner(it) as? PyAstFunction }
        .firstNotNullOfOrNull { findOwnParameter(it, name) }

    private fun findOwnParameter(function: PyAstFunction, name: String): PyAstNamedParameter? {
      var result: PyAstNamedParameter? = null
      ParamHelperCore.walkDownParamArray(function.parameterList.parameters, object : ParamHelperCore.ParamVisitor() {
        override fun visitNamedParameter(parameter: PyAstNamedParameter, first: Boolean, last: Boolean) {
          if (name == parameter.name) result = parameter
        }
      })
      return result
    }
  }
}
