// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing.pyMock

import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.ResolveResult
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isNoneType

/** `"attr"` in `patch.object(target, "attr")` and `monkeypatch.setattr(target, "attr", v)`; soft when unverifiable. */
internal class PyPatchedAttributeReference(
  element: PyStringLiteralExpression,
  private val target: PyExpression,
  private val createAllowed: Boolean,
) : PsiPolyVariantReferenceBase<PyStringLiteralExpression>(element, ElementManipulators.getValueTextRange(element)) {

  override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
    val member = resolveMember(codeAnalysisContext())
                 ?: resolveMemberFromSource()
                 ?: return emptyArray()
    return arrayOf(PsiElementResolveResult(member))
  }

  override fun isSoft(): Boolean = createAllowed || !canCheckMembers()

  private fun canCheckMembers(): Boolean {
    val context = codeAnalysisContext()
    val type = context.getType(target)
    if (type.isNoneType && resolvesToNoneFallbackOfUnresolvedImport(type, context)) return false
    return canCheckMembersOf(type, element.stringValue, element, context)
  }

  private fun resolvesToNoneFallbackOfUnresolvedImport(type: PyType?, context: TypeEvalContext): Boolean {
    val declarations = PyUtil.multiResolveTopPriority(target, PyResolveContext.defaultContext(context))
    return declarations.any { it != null && isNoneFallbackOfUnresolvedImport(it, type) }
  }

  /** Reads the source of other files only when the code analysis context cannot check [target]. */
  private fun resolveMemberFromSource(): PsiElement? {
    if (canCheckMembers()) return null
    return resolveMember(TypeEvalContext.userInitiated(element.project, element.containingFile))
  }

  override fun getVariants(): Array<Any> {
    val owner = resolveOwner(TypeEvalContext.codeCompletion(element.project, element.containingFile)) ?: return emptyArray()
    return collectMemberVariants(owner).toTypedArray()
  }

  private fun codeAnalysisContext(): TypeEvalContext = TypeEvalContext.codeAnalysis(element.project, element.containingFile)

  private fun resolveMember(context: TypeEvalContext): PsiElement? {
    val name = element.stringValue
    val memberOfType = context.getType(target)?.let { resolveMemberOfType(it, name, context, target) }
    if (memberOfType != null) return memberOfType
    val owner = resolveOwner(context) ?: return null
    return findMemberByName(owner, name)
  }

  /** Returns the class or the module whose attribute is patched, or null when [context] cannot tell. */
  private fun resolveOwner(context: TypeEvalContext): PsiElement? {
    when (val type = context.getType(target)) {
      is PyClassType -> return type.pyClass
      is PyModuleType -> return type.module
    }

    return PyUtil.multiResolveTopPriority(target, PyResolveContext.defaultContext(context))
      .map { PyUtil.turnDirIntoInit(it) ?: it }
      .firstOrNull { it is PyClass || it is PyFile }
  }
}
