package org.intellij.plugins.markdown.lang.references.link

import com.intellij.openapi.paths.PathReferenceManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.util.ProcessingContext
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownImage
import org.intellij.plugins.markdown.lang.references.ReferenceUtil
import org.intellij.plugins.markdown.lang.references.paths.MarkdownFileReferenceProvider
import org.intellij.plugins.markdown.lang.references.paths.github.GithubWikiLocalFileReferenceProvider

@Suppress("SplitModeApiUsage") // the reference reads the VFS only, so a light process without a backend keeps it
internal class CommonLinkDestinationReferenceContributor: PsiReferenceContributor() {
  override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
    registrar.registerReferenceProvider(ReferenceUtil.linkDestinationPattern, CommonLinkDestinationReferenceProvider())
  }

  private class CommonLinkDestinationReferenceProvider: PsiReferenceProvider() {
    private val imagePathReferenceProvider = MarkdownFileReferenceProvider(isImage = true)

    override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
      if (GithubWikiLocalFileReferenceProvider.isDomainlessLink(element.text)) return emptyArray()
      val manager = PathReferenceManager.getInstance()
      if ((element.parent?.parent as? MarkdownImage)?.linkDestination != element) {
        return manager.createReferences(element, false, false, true)
      }
      return manager.createCustomReferences(element, false, manager.globalWebPathReferenceProvider, imagePathReferenceProvider)
    }
  }
}
