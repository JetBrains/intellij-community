// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceParameter

import com.intellij.codeInsight.hints.InlayPresentationFactory
import com.intellij.codeInsight.hints.presentation.BiStatePresentation
import com.intellij.codeInsight.hints.presentation.InlayPresentation
import com.intellij.codeInsight.hints.presentation.MouseButton
import com.intellij.codeInsight.hints.presentation.PresentationFactory
import com.intellij.codeInsight.hints.presentation.WithAttributesPresentation
import com.intellij.codeInsight.template.impl.TemplateState
import com.intellij.java.JavaBundle
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors.INLINE_PARAMETER_HINT_CURRENT
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors.INLINE_REFACTORING_SETTINGS_DEFAULT
import com.intellij.openapi.util.NlsContexts
import com.intellij.psi.PsiParameter
import com.intellij.refactoring.rename.inplace.VirtualTemplateElement
import com.intellij.refactoring.rename.inplace.VirtualTemplateElement.Companion.installOnTemplate
import java.awt.Color
import java.awt.Cursor
import java.util.function.Consumer

fun onClickCallback(psiParameter: PsiParameter): () -> Unit {
  return {
    psiParameter.navigate(true)
  }
}

fun createDelegatePresentation(
  templateState: TemplateState,
  title: @NlsContexts.Button String,
  selectionListener: Consumer<Boolean>,
): InlayPresentation = createDelegatePresentation(templateState, title, false, selectionListener)

/** @param isSelected whether the button starts selected, as when the template is drawn again with the delegate */
internal fun createDelegatePresentation(
  templateState: TemplateState,
  title: @NlsContexts.Button String,
  isSelected: Boolean,
  selectionListener: Consumer<Boolean>,
): InlayPresentation {
  val editor = templateState.editor
  val factory = PresentationFactory(editor)

  val textPresentation = WithAttributesPresentation(factory.inset(factory.text(title), 4, 0, 6, 3), INLINE_PARAMETER_HINT_CURRENT, editor,
                                                    WithAttributesPresentation.AttributesFlags().withIsDefault(true))
  val colorsScheme = editor.colorsScheme
  fun withBackground(color: Color?) = 
    factory.container(textPresentation,
                      roundedCorners = InlayPresentationFactory.RoundedCorners(3, 3),
                      background = color)

  val biStatePresentation = BiStatePresentation({ withBackground(colorsScheme.getColor(INLINE_REFACTORING_SETTINGS_DEFAULT)) },
                                                { withBackground(colorsScheme.getAttributes(INLINE_PARAMETER_HINT_CURRENT).backgroundColor) },
                                                !isSelected)

  fun onSelect() {
    biStatePresentation.flipState()
    val delegate = !biStatePresentation.state.currentFirst
    selectionListener.accept(delegate)
  }

  val templateElement: VirtualTemplateElement = object : VirtualTemplateElement {
    override fun onSelect(templateState: TemplateState) {
      onSelect()
    }
  }
  installOnTemplate(templateState, templateElement)

  val presentationWithTooltip = factory.withTooltip(JavaBundle.message("introduce.parameter.inlay.tooltip.delegate"), biStatePresentation)
  val presentationWithMouseListener = factory.onClick(presentationWithTooltip, MouseButton.Left) { _, _ -> onSelect() }
  return factory.withCursorOnHover(presentationWithMouseListener, Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
}