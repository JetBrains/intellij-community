// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups

import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasurable
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasureScope
import org.jetbrains.compose.swing.foundation.layout.Measurable
import org.jetbrains.compose.swing.foundation.layout.MeasurePolicy
import org.jetbrains.compose.swing.foundation.layout.MeasureResult
import org.jetbrains.compose.swing.foundation.layout.MeasureScope
import org.jetbrains.compose.swing.foundation.layout.constrainHeight
import org.jetbrains.compose.swing.foundation.layout.constrainWidth

internal class VerticalSplitMeasurePolicy(
  private val splitHeight: (heights: List<Int>, available: Int) -> List<Int>,
) : MeasurePolicy {
  override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
    val width = if (constraints.hasFixedWidth) constraints.minWidth else constraints.constrainWidth(measurables.widestMaxIntrinsicWidth())

    val heights = measurables.map { it.maxIntrinsicHeight(width) }
    val height = if (constraints.hasFixedHeight) constraints.minHeight else constraints.constrainHeight(heights.sum())
    val minHeights = measurables.map { it.minIntrinsicHeight(width) }
    val allotted = enforceMinimumHeights(splitHeight(heights, height), minHeights, height)

    val placeables = measurables.mapIndexed { index, measurable -> measurable.measure(Constraints.fixed(width, allotted[index])) }

    return layout(width, height) {
      var y = 0
      for (placeable in placeables) {
        placeable.place(0, y)
        y += placeable.height
      }
    }
  }

  override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
    measurables.widestMinIntrinsicWidth()

  override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
    measurables.widestMaxIntrinsicWidth()

  override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
    measurables.sumOf { it.minIntrinsicHeight(width) }

  override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
    measurables.sumOf { it.maxIntrinsicHeight(width) }
}

private fun enforceMinimumHeights(allotted: List<Int>, minHeights: List<Int>, available: Int): List<Int> {
  if (allotted.size < 2 || allotted.indices.all { allotted[it] >= minHeights[it] }) return allotted
  val minTotal = minHeights.sum()
  if (minTotal >= available) {
    if (minTotal == 0) return allotted
    var remaining = available
    return minHeights.mapIndexed { index, min ->
      val share = if (index == minHeights.lastIndex) remaining else (available.toLong() * min / minTotal).toInt().coerceIn(0, remaining)
      remaining -= share
      share
    }
  }
  val result = allotted.toMutableList()
  var deficit = 0
  for (i in result.indices) {
    if (result[i] < minHeights[i]) {
      deficit += minHeights[i] - result[i]
      result[i] = minHeights[i]
    }
  }
  for (i in result.indices) {
    if (deficit <= 0) break
    val slack = result[i] - minHeights[i]
    if (slack > 0) {
      val taken = minOf(slack, deficit)
      result[i] -= taken
      deficit -= taken
    }
  }
  return result
}

private fun List<IntrinsicMeasurable>.widestMinIntrinsicWidth(): Int = maxOfOrNull { it.minIntrinsicWidth(Int.MAX_VALUE) } ?: 0

private fun List<IntrinsicMeasurable>.widestMaxIntrinsicWidth(): Int = maxOfOrNull { it.maxIntrinsicWidth(Int.MAX_VALUE) } ?: 0
