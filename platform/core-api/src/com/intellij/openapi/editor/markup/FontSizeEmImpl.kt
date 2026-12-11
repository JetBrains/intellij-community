// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.markup

import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * The only [FontSizeEm] implementation.
 */
internal class FontSizeEmImpl private constructor(private val value: Float) : FontSizeEm {
  override fun value(): Float {
    return value
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) {
      return true
    }
    return other is FontSizeEmImpl && value.toBits() == other.value.toBits()
  }

  override fun hashCode(): Int {
    return value.toBits()
  }

  override fun toString(): String {
    return "FontSizeEm[$value]"
  }

  companion object {
    private const val CACHE_SIZE = 64 // a power of 2
    private val cache = AtomicReferenceArray<FontSizeEmImpl>(CACHE_SIZE) // the last instance of each slot, see slotOf

    /**
     * Gives the font size of [value] em.
     * An equal size gives the same instance while no other size takes its slot.
     * So a cache that matches the size by identity finds it, such as the attributes cache of the editor iteration.
     */
    fun create(value: Float): FontSizeEm {
      requireValidSize(value)
      val slot = slotOf(value)
      val cached = cache.get(slot)
      if (cached != null && cached.value.toBits() == value.toBits()) {
        return cached
      }
      val created = FontSizeEmImpl(value)
      cache.set(slot, created)
      return created
    }

    /**
     * Gives the cache slot of [value]. The bits of common sizes differ mostly in their high bits, so the bits get mixed first.
     */
    private fun slotOf(value: Float): Int {
      var hash = value.toBits()
      hash = hash xor (hash ushr 16)
      hash *= -0x7a143595
      hash = hash xor (hash ushr 13)
      hash *= -0x3d4d51cb
      hash = hash xor (hash ushr 16)
      return hash and (CACHE_SIZE - 1)
    }

    private fun requireValidSize(value: Float) {
      require(value >= FontSizeEm.MIN_VALUE && value <= FontSizeEm.MAX_VALUE) {
        "The font size $value em is not between ${FontSizeEm.MIN_VALUE} and ${FontSizeEm.MAX_VALUE} em"
      }
    }
  }
}
