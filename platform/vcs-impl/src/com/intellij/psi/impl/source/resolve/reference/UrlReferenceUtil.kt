// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.resolve.reference

import com.intellij.model.psi.PsiSymbolReference
import com.intellij.openapi.paths.GlobalPathReferenceProvider.isWebReferenceUrl
import com.intellij.openapi.paths.UrlReference
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.IssueNavigationConfiguration
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object UrlReferenceUtil {

  fun getReferences(element: PsiElement): Collection<PsiSymbolReference> {
    return CachedValuesManager.getCachedValue(element) {
      val configuration = IssueNavigationConfiguration.getInstance(element.project)
      val references = doGetReferences(element, configuration)
      CachedValueProvider.Result.create(references, element, configuration)
    }
  }

  private fun doGetReferences(host: PsiElement, configuration: IssueNavigationConfiguration): Collection<PsiSymbolReference> {
    val commentText = StringUtil.newBombedCharSequence(host.text, 500)
    val linkMatches: List<IssueNavigationConfiguration.LinkMatch> = configuration.findIssueLinks(commentText)
    if (linkMatches.isEmpty()) {
      return emptyList()
    }
    val result = ArrayList<PsiSymbolReference>(linkMatches.size)
    for (linkMatch in linkMatches) {
      val url = linkMatch.targetUrl
      if (!isWebReferenceUrl(url)) continue
      result += UrlReference(host, linkMatch.range, url)
    }
    return result
  }
}
