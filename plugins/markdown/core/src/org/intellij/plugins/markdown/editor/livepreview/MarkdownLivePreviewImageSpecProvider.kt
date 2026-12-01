// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.psi.PsiElement
import org.jetbrains.annotations.ApiStatus

/** Gives the image specs of the elements that the Markdown parser does not make an `IMAGE` element. */
@ApiStatus.Internal
interface MarkdownLivePreviewImageSpecProvider {
  /** The image specs of [element], which is an `HTML_BLOCK` element or an `HTML_TAG` token. */
  fun getImageSpecs(element: PsiElement, editor: Editor): List<MarkdownLivePreviewSpec.Image>

  companion object {
    val EP_NAME: ExtensionPointName<MarkdownLivePreviewImageSpecProvider> =
      ExtensionPointName("org.intellij.markdown.livePreviewImageSpecProvider")
  }
}
