// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.navigation

import com.intellij.openapi.util.TextRange
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReferenceBase
import org.jetbrains.annotations.ApiStatus

/**
 * A soft reference from the count of a diffstat line, such as `2 +-`, to the [PatchFileSection] of the same file.
 * [PatchStructure.sectionOfDiffstatLine] holds the match rules. The path of the line keeps its [PatchPathReference]
 * to the project file.
 *
 * The reference does not rename and does not bind: a patch is a record of a change.
 */
@ApiStatus.Internal
class PatchDiffstatReference(line: PatchPathLine, range: TextRange) : PsiReferenceBase<PatchPathLine>(line, range, true) {
  override fun resolve(): PsiElement? = PatchStructure.sectionOfDiffstatLine(element)

  override fun getVariants(): Array<Any> = emptyArray()

  /** Returns the element without a change: a patch is a record of a change, and the reference is soft. */
  override fun handleElementRename(newElementName: String): PsiElement = element

  /** Returns the element without a change: a patch is a record of a change, and the reference is soft. */
  override fun bindToElement(element: PsiElement): PsiElement = this.element
}
