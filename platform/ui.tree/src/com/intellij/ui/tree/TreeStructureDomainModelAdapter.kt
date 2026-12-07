// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Experimental
package com.intellij.ui.tree

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.treeView.PresentableNodeDescriptor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.ui.ColorUtil
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.treeStructure.TreeNodePresentation
import com.intellij.ui.treeStructure.TreeNodePresentationBuilder
import org.jetbrains.annotations.ApiStatus
import java.awt.Color

@ApiStatus.Experimental
fun buildTreeNodeDescriptorPresentation(
  userObject: PresentableNodeDescriptor<*>,
  builder: TreeNodePresentationBuilder,
): TreeNodePresentation {
  val colorScheme = EditorColorsManager.getInstance().schemeForCurrentUITheme
  val presentation = userObject.presentation
  return builder.run {
    setIcon(presentation.getIcon(false))
    val mainText = presentation.presentableText ?: ""
    val mainTextFallback = if (mainText.isEmpty()) StringBuilder() else null
    if (mainText.isNotEmpty()) {
      setMainText(mainText)
    }
    val locationAttributes: SimpleTextAttributes
    // all this mess has been ported from NodeRenderer
    val forcedColor = presentation.forcedTextForeground
    if (presentation.coloredText.isEmpty()) {
      val color = forcedColor ?: userObject.color
      val attributes = getSimpleTextAttributes(presentation, color, userObject, colorScheme)
      appendTextFragment(mainText, attributes)
      locationAttributes = SimpleTextAttributes.merge(attributes, SimpleTextAttributes.GRAYED_ATTRIBUTES)
    }
    else {
      var first = true
      var isMain = true
      for (fragment in presentation.coloredText) {
        var attributes = fragment.attributes ?: SimpleTextAttributes.REGULAR_ATTRIBUTES
        if (attributes.fgColor == null && forcedColor != null) {
          attributes = addColorToSimpleTextAttributes(attributes, forcedColor)
        }
        if (first) {
          val attributesKey = presentation.textAttributesKey
          if (attributesKey != null) {
            val forcedAttributes = colorScheme.getAttributes(attributesKey)
            if (forcedAttributes != null) {
              attributes = SimpleTextAttributes.merge(attributes, SimpleTextAttributes.fromTextAttributes(forcedAttributes))
            }
          }
          first = false
        }
        appendTextFragment(fragment.text, attributes)
        if (attributes.fgColor == SimpleTextAttributes.GRAYED_ATTRIBUTES.fgColor) {
          isMain = false
        }
        if (isMain) {
          mainTextFallback?.append(fragment.text)
        }
      }
      locationAttributes = SimpleTextAttributes.GRAYED_ATTRIBUTES
    }
    val location = presentation.locationString
    if (!location.isNullOrEmpty()) {
      val prefix = presentation.locationPrefix
      val suffix = presentation.locationSuffix
      appendTextFragment(prefix + location + suffix, locationAttributes)
    }
    setBackground(presentation.background)
    setToolTipText(presentation.tooltip)
    setTextAttributesKey(presentation.textAttributesKey)
    if (mainText.isEmpty() && mainTextFallback?.isNotEmpty() == true) {
      // fall back to the colored text heuristics
      setMainText(mainTextFallback.toString())
    }
    build()
  }
}

private fun getSimpleTextAttributes(presentation: PresentationData, color: Color?, node: Any, scheme: EditorColorsScheme): SimpleTextAttributes {
  val simpleTextAttributes = getSimpleTextAttributes(presentation, scheme)
  return addColorToSimpleTextAttributes(simpleTextAttributes, color)
}

private fun addColorToSimpleTextAttributes(simpleTextAttributes: SimpleTextAttributes, color: Color?): SimpleTextAttributes {
  var simpleTextAttributes = simpleTextAttributes
  var color = color
  if (color != null) {
    val textAttributes = simpleTextAttributes.toTextAttributes()
    if (simpleTextAttributes.useFaded()) {
      color = ColorUtil.faded(color)
    }
    textAttributes.foregroundColor = color
    simpleTextAttributes = SimpleTextAttributes.fromTextAttributes(textAttributes)
  }
  return simpleTextAttributes
}

private fun getSimpleTextAttributes(
  presentation: PresentationData,
  colorsScheme: EditorColorsScheme,
): SimpleTextAttributes {
  val textAttributesKey = presentation.textAttributesKey
  if (textAttributesKey == null) return SimpleTextAttributes.REGULAR_ATTRIBUTES
  val textAttributes = colorsScheme.getAttributes(textAttributesKey)
  return if (textAttributes == null) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes.fromTextAttributes(textAttributes)
}
