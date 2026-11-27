// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.ContributedReferenceHost
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.ReferenceProvidersRegistry
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/**
 * The leaf of a [PatchTokenTypes.TEXT] line, such as a line of a commit message or a Git extended header.
 * The references of the line come from the reference contributors.
 */
@ApiStatus.Internal
class PatchTextLine(type: IElementType, text: CharSequence) : LeafPsiElement(type, text), ContributedReferenceHost {
  override fun getReferences(): Array<PsiReference> = ReferenceProvidersRegistry.getReferencesFromProviders(this)
}
