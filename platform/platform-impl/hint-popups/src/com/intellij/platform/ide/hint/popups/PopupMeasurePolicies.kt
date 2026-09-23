// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups

import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasurable
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasureScope
import org.jetbrains.compose.swing.foundation.layout.LayoutModifierNode
import org.jetbrains.compose.swing.foundation.layout.LayoutModifierNodeElement
import org.jetbrains.compose.swing.foundation.layout.Measurable
import org.jetbrains.compose.swing.foundation.layout.MeasureResult
import org.jetbrains.compose.swing.foundation.layout.MeasureScope
import org.jetbrains.compose.swing.modifier.SwingModifier

context(scope: ConstrainedScope)
internal fun SwingModifier.minimumSize(minWidth: Int? = null, minHeight: Int? = null): SwingModifier =
  with(scope) { layout(MinimumSizeElement(minWidth, minHeight)) }

private data class MinimumSizeElement(
  private val minWidth: Int?,
  private val minHeight: Int?,
) : LayoutModifierNodeElement<MinimumSizeNode>() {
  override val name: String get() = "minimumSize"

  override val declaredValues: Map<String, Any?>
    get() = mapOf("minWidth" to minWidth, "minHeight" to minHeight)

  override fun create(): MinimumSizeNode = MinimumSizeNode(minWidth, minHeight)

  override fun update(node: MinimumSizeNode) {
    node.minWidth = minWidth
    node.minHeight = minHeight
  }
}

private class MinimumSizeNode(
  var minWidth: Int?,
  var minHeight: Int?,
) : LayoutModifierNode() {
  override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
  }

  override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int {
    val natural = measurable.minIntrinsicWidth(height)
    val bound = minWidth ?: return natural
    return maxOf(natural, minOf(bound, measurable.maxIntrinsicWidth(height)))
  }

  override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
    measurable.maxIntrinsicWidth(height)

  override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int {
    val natural = measurable.minIntrinsicHeight(width)
    val bound = minHeight ?: return natural
    return maxOf(natural, minOf(bound, measurable.maxIntrinsicHeight(width)))
  }

  override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
    measurable.maxIntrinsicHeight(width)
}
