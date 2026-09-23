// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.contentOuterPadding
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.docPopupCodeOnlyMinWidth
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.docPopupMinWidth
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.spaceAfterParagraph
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.ui.scale.JBUIScale
import org.jetbrains.annotations.ApiStatus
import kotlin.math.max

@ApiStatus.Internal
data class DocumentationContentLayout(
  private val codeOnly: Boolean,
  private val endsWithDefinitionToggle: Boolean,
) {
  fun popupMinWidth(): Int = JBUIScale.scale(if (codeOnly) docPopupCodeOnlyMinWidth else docPopupMinWidth)

  fun contentsPreferredWidth(elementsPreferredWidth: Int, textPreferredWidth: Int): Int =
    if (codeOnly && elementsPreferredWidth >= 0) elementsPreferredWidth else max(elementsPreferredWidth, textPreferredWidth)

  fun bottomPadding(): Int {
    val contentBottomPadding = spaceAfterParagraph + if (endsWithDefinitionToggle) PopupLayoutConstraints.DEFINITION_TOGGLE_PADDING else 0
    return max(JBUIScale.scale(contentOuterPadding - contentBottomPadding), 0)
  }

  fun toolbarFitsToggleRow(): Boolean = endsWithDefinitionToggle

  companion object {
    @JvmField
    val DEFAULT: DocumentationContentLayout = DocumentationContentLayout(codeOnly = false, endsWithDefinitionToggle = false)
  }
}
