// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.treeStructure

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.ui.SimpleTextAttributes
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import javax.swing.Icon

@ApiStatus.Experimental
interface TreeNodeWithPresentation {
  val presentation: TreeNodePresentation
}

@ApiStatus.Internal
data class TreeNodePresentationImpl(
  val isLeaf: Boolean,
  val icon: Icon?,
  val mainText: String,
  val fullText: List<TreeNodeTextFragment>,
  val background: Color?,
  val toolTip: String?,
  val textAttributesKey: TextAttributesKey?,
) : TreeNodePresentation

@ApiStatus.Internal
data class TreeNodeTextFragment(
  val text: String,
  val attributes: SimpleTextAttributes,
)
