// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.patterns.PlatformPatterns
import com.intellij.platform.vcs.patch.shared.navigation.PatchDiffstatReference
import com.intellij.platform.vcs.patch.shared.navigation.PatchPathReferenceSet
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.util.ProcessingContext

/**
 * Gives each segment of each path of a [PatchPathLine] a file reference of a [PatchPathReferenceSet].
 * Gives the count of a diffstat line a [PatchDiffstatReference].
 */
internal class PatchPathReferenceContributor : PsiReferenceContributor() {
  override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
    registrar.registerReferenceProvider(PlatformPatterns.psiElement(PatchPathLine::class.java), PatchPathReferenceProvider())
  }

  private class PatchPathReferenceProvider : PsiReferenceProvider() {
    override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
      val line = element as? PatchPathLine ?: return PsiReference.EMPTY_ARRAY
      val pathReferences = line.paths().flatMap { PatchPathReferenceSet(line, it).allReferences.asList() }
      val countReference = line.diffstatCountRange()?.let { PatchDiffstatReference(line, it) }
      return (pathReferences + listOfNotNull(countReference)).toTypedArray()
    }
  }
}
