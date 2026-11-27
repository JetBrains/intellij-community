// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionInitializationContext
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.LegacyCompletionContributor
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.project.DumbAware
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileInfoManager
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReference
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceCompletion

/**
 * Completes a segment of a path of a [PatchPathLine] with the files and directories in the chain candidates of the
 * segment before it, or in the base directories for the first segment.
 *
 * The path references give no variants of their own, so the completion is only where this module loads.
 * The module loads only where `intellij.platform.backend.baseline` loads.
 *
 * The dummy identifier has no trailing space, because a space ends a path of a `diff --git` line.
 */
internal class PatchPathCompletionContributor : CompletionContributor(), DumbAware {
  override fun beforeCompletion(context: CompletionInitializationContext) {
    context.dummyIdentifier = CompletionInitializationContext.DUMMY_IDENTIFIER_TRIMMED
  }

  override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
    if (parameters.completionType != CompletionType.BASIC) return
    val completion = FileReferenceCompletion.getInstance() ?: return
    LegacyCompletionContributor.processReferences(parameters, result) { reference, resultSet ->
      if (reference is FileReference && reference.element is PatchPathLine) {
        for (variant in completion.getFileReferenceCompletionVariants(reference)) {
          lookupElementOf(variant)?.let(resultSet::addElement)
        }
      }
    }
  }

  /**
   * Returns [variant] as a lookup element: a lookup element as it is, a file or a directory as its file item, else null.
   *
   * [FileReferenceCompletion] gives a directory as the `PsiDirectory` itself, not as a lookup element.
   */
  private fun lookupElementOf(variant: Any): LookupElement? = when (variant) {
    is LookupElement -> variant
    is PsiFileSystemItem -> FileInfoManager.getFileLookupItem(variant, variant.name, variant.getIcon(0))
    else -> null
  }
}
