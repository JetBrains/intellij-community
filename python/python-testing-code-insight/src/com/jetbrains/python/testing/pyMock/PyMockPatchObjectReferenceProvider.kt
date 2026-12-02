// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing.pyMock

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceProvider
import com.intellij.util.ProcessingContext
import com.jetbrains.python.psi.PyArgumentList
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyDecorator
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/**
 * Provides a reference for the attribute-name string in `patch.object(Target, "attr")`.
 *
 * Detects:
 * - `@patch.object(Target, "attr")` — second positional argument
 * - `@patch.object(Target, attribute="attr")` — `attribute` keyword argument
 * - `with patch.object(Target, "attr") as mock:` — context manager form
 * - `patch.object(Target, "attr")` and `mocker.patch.object(Target, "attr")` — plain calls
 *
 * When `create=True` is present, the reference is marked soft (no unresolved error).
 * An f-string with placeholders gets no reference.
 */
internal class PyMockPatchObjectReferenceProvider : PsiReferenceProvider() {
  override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
    val str = element as? PyStringLiteralExpression ?: return emptyArray()
    if (str.isInterpolated) return emptyArray()
    val callExpr = getPatchObjectCall(str) ?: return emptyArray()

    if (str.stringValue.isEmpty()) return emptyArray()
    val target = callExpr.getArgument(0, "target", PyExpression::class.java) ?: return emptyArray()
    return arrayOf(PyPatchedAttributeReference(str, target, isCreateAllowed(callExpr)))
  }

  private fun isCreateAllowed(callExpr: PyCallExpression): Boolean {
    val createArg = callExpr.getKeywordArgument("create") ?: return false
    return createArg.text == "True"
  }
}

/**
 * Returns the `patch.object(...)` call expression if [str] is the attribute-name argument
 * (second positional or `attribute=` keyword), or null otherwise.
 */
@ApiStatus.Internal
fun getPatchObjectCall(str: PyStringLiteralExpression): PyCallExpression? {
  val argList = when (val parent = str.parent) {
    is PyArgumentList -> parent
    is PyKeywordArgument -> {
      if (parent.keyword != "attribute") return null
      parent.parent as? PyArgumentList ?: return null
    }
    else -> return null
  }

  val callExpr = argList.parent as? PyCallExpression ?: return null

  val patchObjectCall: PyCallExpression = when {
    callExpr is PyDecorator -> callExpr
    callExpr.parent is PyDecorator -> callExpr.parent as PyDecorator
    // A context manager or a plain call
    else -> callExpr
  }

  val typeContext = TypeEvalContext.codeAnalysis(str.project, str.containingFile)
  if (!isPatchObjectCall(patchObjectCall, typeContext)) return null

  // Accept as the second positional argument (attribute name)
  val positionalArgs = argList.arguments.filter { it !is PyKeywordArgument }
  if (positionalArgs.getOrNull(1) == str) return patchObjectCall

  // Or as the "attribute" keyword argument
  val attrKeyword = patchObjectCall.getKeywordArgument("attribute")
  if (attrKeyword == str) return patchObjectCall

  return null
}
