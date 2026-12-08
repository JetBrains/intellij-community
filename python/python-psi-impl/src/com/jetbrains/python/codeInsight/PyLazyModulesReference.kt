// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFromImportStatement
import com.jetbrains.python.psi.PyImportStatement
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.impl.references.PyQualifiedNameTextReferenceBase
import com.jetbrains.python.psi.resolve.QualifiedNameFinder
import com.jetbrains.python.psi.resolve.fromFoothold
import com.jetbrains.python.psi.resolve.resolveQualifiedName
import org.jetbrains.annotations.ApiStatus

/**
 * Reference for one dotted segment of a string entry in a top-level
 * `__lazy_modules__ = [...]` list. Each segment resolves to the module or package
 * reached by the prefix of the qualified name up to and including that segment.
 */
@ApiStatus.Internal
class PyLazyModulesReference private constructor(
  element: PyStringLiteralExpression,
  rangeInElement: TextRange,
  prefixRange: TextRange,
  private val qnameUpToSegment: QualifiedName,
) : PyQualifiedNameTextReferenceBase<PyStringLiteralExpression>(element, rangeInElement, prefixRange) {

  override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
    if (qnameUpToSegment.componentCount == 0) return ResolveResult.EMPTY_ARRAY
    val modules = resolveQualifiedName(qnameUpToSegment, fromFoothold(element))
    if (modules.isEmpty()) return ResolveResult.EMPTY_ARRAY
    return Array(modules.size) { PsiElementResolveResult(modules[it]) }
  }

  override fun computeQualifiedName(target: PsiElement): QualifiedName? {
    if (target !is PsiFileSystemItem) return null
    return QualifiedNameFinder.findShortestImportableQName(target)
  }

  override fun getVariants(): Array<Any> {
    if (qnameUpToSegment.componentCount > 1) return emptyArray()
    val file = element.containingFile.originalFile as PyFile
    val seen = mutableSetOf<String>()
    val result = mutableListOf<LookupElementBuilder>()
    for (importStatement in file.importBlock) {
      when (importStatement) {
        is PyFromImportStatement -> {
          val source = importStatement.importSourceQName?.toString()
          if (source != null && seen.add(source)) {
            result.add(LookupElementBuilder.create(source))
          }
        }
        is PyImportStatement -> {
          for (importElement in importStatement.importElements) {
            val imported = importElement.importedQName?.toString()
            if (imported != null && seen.add(imported)) {
              result.add(LookupElementBuilder.create(imported))
            }
          }
        }
      }
    }
    return result.toTypedArray()
  }

  companion object {
    @JvmStatic
    fun createReferences(element: PyStringLiteralExpression): Array<PsiReference> {
      val valueRange = element.stringValueTextRanges.firstOrNull() ?: return PsiReference.EMPTY_ARRAY
      val name = element.stringValue
      if (name.isEmpty()) return PsiReference.EMPTY_ARRAY
      val segments = name.split('.')
      val qname = QualifiedName.fromDottedString(name)
      val result = ArrayList<PsiReference>(segments.size)
      var offset = valueRange.startOffset
      for (i in segments.indices) {
        val segment = segments[i]
        val range = TextRange(offset, offset + segment.length)
        val prefixRange = TextRange(valueRange.startOffset, offset + segment.length)
        result.add(PyLazyModulesReference(element, range, prefixRange, qname.removeTail(segments.size - 1 - i)))
        offset += segment.length + 1 // skip the dot
      }
      return result.toTypedArray()
    }
  }
}
