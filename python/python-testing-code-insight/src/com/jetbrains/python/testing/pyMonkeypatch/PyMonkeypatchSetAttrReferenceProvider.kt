// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing.pyMonkeypatch

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceProvider
import com.intellij.util.ProcessingContext
import com.jetbrains.python.psi.PyArgumentList
import com.jetbrains.python.psi.PyBoolLiteralExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyQualifiedExpression
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.testing.pyMock.PyMockPatchTargetReferenceSet
import com.jetbrains.python.testing.pyMock.PyPatchedAttributeReference

/**
 * Provides references for string arguments in `monkeypatch.setattr` and `monkeypatch.delattr`.
 *
 * Two forms are supported:
 *
 * **Dotted-path form** (string target):
 * - `monkeypatch.setattr("module.Class.attr", value)` — first arg is a dotted path
 * - `monkeypatch.delattr("module.Class.attr")` — first arg is a dotted path
 * → Each segment of the dotted path gets a reference (same as `@patch`).
 *
 * **Object + attribute form**:
 * - `monkeypatch.setattr(obj, "attr", value)` — second arg is an attribute name on `obj`
 * - `monkeypatch.delattr(obj, "attr")` — second arg is an attribute name on `obj`
 * → The attribute string gets a single reference resolved against `obj`'s type.
 *
 * An f-string with placeholders gets no references in either form.
 */
internal class PyMonkeypatchSetAttrReferenceProvider : PsiReferenceProvider() {
  override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
    val str = element as? PyStringLiteralExpression ?: return emptyArray()
    if (str.stringValue.isEmpty() || str.isInterpolated) return emptyArray()

    val callExpr = findMonkeypatchAttrCall(str) ?: return emptyArray()
    val args = callExpr.argumentList?.arguments ?: return emptyArray()
    val positionalArgs = args.filter { it !is PyKeywordArgument }
    val createAllowed = isRaisingFalse(callExpr, isDottedForm = positionalArgs.firstOrNull() is PyStringLiteralExpression)

    // Form 1: monkeypatch.setattr("dotted.path", value) — string is the first positional arg
    if (positionalArgs.firstOrNull() == str) {
      return PyMockPatchTargetReferenceSet(str, createAllowed).createReferences()
    }

    // Form 2: monkeypatch.setattr(obj, "attr", value) — string is the second positional arg
    // Only applies when the first arg is NOT a string (otherwise it's the dotted-path form)
    val target = positionalArgs.firstOrNull()
    if (positionalArgs.getOrNull(1) == str && target != null && target !is PyStringLiteralExpression) {
      return arrayOf(PyPatchedAttributeReference(str, target, createAllowed))
    }

    return emptyArray()
  }
}

/** With `raising=False`, `setattr` creates a missing attribute and `delattr` skips it, so a missing one is no error. */
private fun isRaisingFalse(callExpr: PyCallExpression, isDottedForm: Boolean): Boolean {
  // In the dotted form a positional argument after the target binds to `name` or `value`, so only the keyword sets `raising`
  val raising = if (isDottedForm) {
    callExpr.getKeywordArgument("raising")
  }
  else {
    val isSetAttr = (callExpr.callee as? PyQualifiedExpression)?.referencedName == "setattr"
    // `setattr(target, name, value, raising)` and `delattr(target, name, raising)`
    callExpr.getArgument(if (isSetAttr) 3 else 2, "raising", PyExpression::class.java)
  }
  val raisingValue = PyPsiUtils.flattenParens(raising) as? PyBoolLiteralExpression
  return raisingValue?.value == false
}

/**
 * Finds the enclosing `monkeypatch.setattr(...)` or `monkeypatch.delattr(...)` call,
 * or returns null if this string is not inside one.
 */
private fun findMonkeypatchAttrCall(str: PyStringLiteralExpression): PyCallExpression? {
  val argList = str.parent as? PyArgumentList ?: return null
  val callExpr = argList.parent as? PyCallExpression ?: return null
  val typeContext = TypeEvalContext.codeAnalysis(str.project, str.containingFile)
  if (isMonkeypatchAttrCall(callExpr, "setattr", typeContext)) return callExpr
  if (isMonkeypatchAttrCall(callExpr, "delattr", typeContext)) return callExpr
  return null
}
