// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.icons

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.ui.DeferredIcon
import com.intellij.ui.RetrievableIcon
import com.intellij.util.ui.EDT
import javax.swing.Icon

/**
 * Computes the mask of deferred icon components.
 *
 * The returned mask contains bits corresponding to deferred icons inside the given composite icon,
 * with each bit set if and only if the corresponding icon is not yet evaluated.
 *
 * If the icon contains composite icons, its components are also included in the resulting mask, recursively.
 * On the EDT, the components of a composite icon that an evaluated deferred icon gives are included too, so the mask
 * changes when a deferred icon in that result gets evaluated.
 */
internal fun deferredMask(icon: CompositeIcon): Int {
  return deferredMaskAndCount(icon).mask
}

private fun deferredMaskAndCount(icon: CompositeIcon): Long {
  // use a Long as a poor man's structure to avoid producing unnecessary garbage
  var mask = 0
  var count = 0
  for (i in 0 until icon.iconCount) {
    val component = icon.getIcon(i) ?: continue
    val composite = when (component) {
      is CompositeIcon -> component
      is DeferredIcon -> {
        if (count + 1 > 32) {
          LOG.warn("Icon has too many components, likely a bug in the icon structure: $icon")
          break
        }
        if (!component.isDone) {
          mask = mask or (1 shl count)
        }
        ++count
        // a deferred icon that is done can give a composite icon or another deferred icon, see evaluatedResult
        val result = if (component.isDone) evaluatedResult(component) else null
        if (result is DeferredIcon && !result.isDone) {
          // its own bit: the mask changes when the outer icon is evaluated, and again when this icon is evaluated
          if (count + 1 > 32) {
            LOG.warn("Icon has too many components, likely a bug in the icon structure: $icon")
            break
          }
          mask = mask or (1 shl count)
          ++count
        }
        result as? CompositeIcon
      }
      else -> null
    }
    if (composite != null) {
      // the components of a nested composite are counted from 0, and then shifted after the bits of this icon
      val componentResult = deferredMaskAndCount(composite)
      val componentMask = componentResult.mask
      val componentCount = componentResult.count
      if (count + componentCount > 32) {
        LOG.warn("Icon has too many nested components, likely a bug in the icon structure: $icon")
        break
      }
      mask = mask or (componentMask shl count)
      count += componentCount
    }
  }
  return mask(mask, count)
}

/**
 * The icon that this evaluated deferred icon paints. The walk goes through other evaluated deferred icons and through
 * the tooltip wrappers, which do not change the look. It stops at a composite icon, at a deferred icon that is not
 * done, or at another icon. It reads an evaluated deferred icon on the EDT only, as `LayeredIcon` reads it. Off the EDT,
 * it returns `null`.
 */
private fun evaluatedResult(icon: DeferredIcon): Icon? {
  if (!EDT.isCurrentThreadEdt()) return null
  var result: Icon = icon
  repeat(MAX_DEFERRED_DEPTH) {
    result = when (val current = result) {
      is DeferredIcon -> {
        if (!current.isDone || current !is RetrievableIcon) return current
        current.retrieveIcon()
      }
      is IconWrapperWithToolTip -> current.retrieveIcon()
      is IconWrapperWithToolTipComposite -> current.retrieveIcon()
      else -> return current
    }
  }
  return null
}

private const val MAX_DEFERRED_DEPTH = 10

private val Long.mask: Int get() = toInt()
private val Long.count: Int get() = (this ushr 32).toInt()

private fun mask(mask: Int, count: Int): Long = (count.toLong() shl 32) or (mask.toLong() and 0xFF_FF_FF_FFL)

private val LOG = fileLogger()
