// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl.references

import com.intellij.openapi.util.TextRange
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.PyNames
import org.jetbrains.annotations.ApiStatus

/**
 * Base class for a reference to one dotted segment of a qualified name that lives inside a string literal
 * or comment (an entry of `__lazy_modules__`, a Sphinx `:py:class:` target, and the like).
 * The reference resolves to the symbol reached by the qualified name ending with a specified short name segment.
 * A rename or that symbol updates only the short name segment, while a move replaces the entire qualified name
 * but leaves the optional subsequent suffix untouched.
 *
 * For example, the following fully qualified name contains three distinct references:
 * ```
 * foo.bar.baz
 * ^^^ < foo: shortNameRange foo, qualifiedNameRange foo
 *     ^^^ < bar: shortNameRange bar, qualifiedNameRange foo.bar
 *         ^^^ < baz: shortNameRange baz, qualifiedNameRange foo.bar.baz
 * ```
 */
@ApiStatus.Internal
abstract class PyQualifiedNameTextReferenceBase<T : PsiElement>(
  element: T,
  shortNameRange: TextRange,
  private val qualifiedNameRange: TextRange,
) : PsiPolyVariantReferenceBase<T>(element, shortNameRange) {

  init {
      assert(shortNameRange in qualifiedNameRange && shortNameRange.endOffset == qualifiedNameRange.endOffset)
  }

  final override fun handleElementRename(newElementName: String): PsiElement {
    val adjusted = newElementName.removeSuffix(PyNames.DOT_PYI).removeSuffix(PyNames.DOT_PY)
    return super.handleElementRename(adjusted)
  }

  final override fun bindToElement(newElement: PsiElement): PsiElement? {
    if (isReferenceTo(newElement)) return element
    val fqn = computeQualifiedName(newElement) ?: return null
    return ElementManipulators.handleContentChange(element, qualifiedNameRange, fqn.toString())
  }

  protected abstract fun computeQualifiedName(target: PsiElement): QualifiedName?
}
