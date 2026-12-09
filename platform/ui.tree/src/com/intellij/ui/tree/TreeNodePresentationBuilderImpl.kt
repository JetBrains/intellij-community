// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.treeStructure.TreeNodePresentation
import com.intellij.ui.treeStructure.TreeNodePresentationBuilder
import com.intellij.ui.treeStructure.TreeNodePresentationImpl
import com.intellij.ui.treeStructure.TreeNodeTextFragment
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import javax.swing.Icon

@ApiStatus.Internal
class TreeNodePresentationBuilderImpl : TreeNodePresentationBuilder {
  private var isLeafValue: Boolean = false
  // these "Value" suffixes to avoid signature clashes with the setters
  private var iconValue: Icon? = null
  private var mainTextValue: String? = null
  private var backgroundValue: Color? = null
  private var fullTextValue: MutableList<TreeNodeTextFragment>? = null
  private var toolTipValue: String? = null
  private var textAttributesKeyValue: TextAttributesKey? = null

  override fun setPresentation(presentation: TreeNodePresentation) {
    presentation as TreeNodePresentationImpl
    isLeafValue = presentation.isLeaf
    iconValue = presentation.icon
    mainTextValue = presentation.mainText
    backgroundValue = presentation.background
    fullTextValue = presentation.fullText.toMutableList()
    toolTipValue = presentation.toolTip
    textAttributesKeyValue = presentation.textAttributesKey
  }

  override fun setLeaf(isLeaf: Boolean) {
    this.isLeafValue = isLeaf
  }

  override fun setIcon(icon: Icon?) {
    this.iconValue = icon
  }

  override fun setMainText(text: String) {
    this.mainTextValue = text
  }

  override fun setBackground(background: Color?) {
    this.backgroundValue = background
  }

  override fun appendTextFragment(text: String, attributes: SimpleTextAttributes) {
    val coloredText = this.fullTextValue ?: mutableListOf()
    coloredText.add(TreeNodeTextFragment(text, attributes))
    this.fullTextValue = coloredText
  }

  override fun setToolTipText(toolTip: String?) {
    this.toolTipValue = toolTip
  }

  override fun setTextAttributesKey(textAttributesKey: TextAttributesKey?) {
    this.textAttributesKeyValue = textAttributesKey
  }

  override fun build(): TreeNodePresentationImpl {
    val specifiedMainText = this.mainTextValue
    val specifiedFullText = this.fullTextValue
    val mainText: String
    val fullText: List<TreeNodeTextFragment>
    if (specifiedMainText != null) {
      if (specifiedFullText != null) {
        mainText = specifiedMainText
        fullText = specifiedFullText
      }
      else {
        mainText = specifiedMainText
        fullText = buildColoredText(mainText)
      }
    }
    else {
      if (specifiedFullText != null) {
        mainText = buildMainText(specifiedFullText)
        fullText = specifiedFullText
      }
      else {
        throw IllegalStateException("Either the main text or the full text must be specified")
      }
    }
    return TreeNodePresentationImpl(
      isLeaf = isLeafValue,
      icon = iconValue,
      mainText = mainText,
      fullText = fullText,
      background = backgroundValue,
      toolTip = toolTipValue,
      textAttributesKey = textAttributesKeyValue,
    )
  }

  private fun buildColoredText(mainText: String): List<TreeNodeTextFragment> =
    listOf(TreeNodeTextFragment(mainText, SimpleTextAttributes.REGULAR_ATTRIBUTES))

  private fun buildMainText(fullText: List<TreeNodeTextFragment>): String {
    val builder = StringBuilder()
    for (fragment in fullText) {
      val attributes = fragment.attributes
      if (attributes.fgColor == SimpleTextAttributes.GRAYED_ATTRIBUTES.fgColor) break
      builder.append(fragment.text)
    }
    return builder.toString()
  }
}
