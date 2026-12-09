// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.treeStructure

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.ui.SimpleTextAttributes
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import javax.swing.Icon

@ApiStatus.Experimental
sealed interface TreeNodePresentation

@ApiStatus.Experimental
interface TreeNodeWithPresentation {
  val presentation: TreeNodePresentation
}

@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface TreeNodePresentationBuilder {
  fun setPresentation(presentation: TreeNodePresentation)
  fun setLeaf(isLeaf: Boolean)
  fun setIcon(icon: Icon?)
  fun setMainText(text: String)
  fun setBackground(background: Color?)
  fun appendTextFragment(text: String, attributes: SimpleTextAttributes)
  fun setToolTipText(toolTip: String?)
  fun setTextAttributesKey(textAttributesKey: TextAttributesKey?)
  fun build(): TreeNodePresentation
}
