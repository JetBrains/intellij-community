// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.softwrap

import com.intellij.openapi.editor.impl.TextChangeImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * Checks the shown and the hidden soft wraps of [SoftWrapsStorage] against sorted lists.
 *
 * Not thread-safe.
 */
class SoftWrapsStorageTest {
  @Test
  fun `the shown hidden soft wraps follow the new ones and the dropped ones go away`() {
    val storage = SoftWrapsStorage()
    for (offset in listOf(10, 20, 30, 40)) {
      storage.storeOrReplace(softWrap(offset))
    }
    val hidden = storage.hideStartingFrom(20)
    storage.storeOrReplace(softWrap(15))
    assertEquals(listOf(10, 15), offsets(storage.softWraps))
    assertEquals(listOf(20, 30, 40), offsets(hidden))
    storage.showHidden(1)
    assertEquals(listOf(10, 15, 30, 40), offsets(storage.softWraps))
  }

  @Test
  fun `random changes give the soft wraps of sorted lists`() {
    repeat(SEED_COUNT) { seed ->
      checkRandomChanges(seed)
    }
  }

  private fun checkRandomChanges(seed: Int) {
    val random = Random(seed)
    val storage = SoftWrapsStorage()
    val shown = mutableListOf<Int>()
    val hidden = mutableListOf<Int>()
    var hiddenView: List<SoftWrapEx> = emptyList()
    var hideOffset = MAX_OFFSET
    repeat(STEP_COUNT) { step ->
      val choice = random.nextInt(10)
      val hiding = hideOffset < MAX_OFFSET
      if (choice < 5 && hideOffset > 0) {
        val offset = random.nextInt(hideOffset)
        storage.storeOrReplace(softWrap(offset))
        if (offset !in shown) {
          shown.add(offset)
          shown.sort()
        }
      } else if (choice < 7 && shown.isNotEmpty()) {
        val offset = shown.removeAt(random.nextInt(shown.size))
        storage.remove(softWrap(offset))
      } else if (choice < 8) {
        val offset = random.nextInt(hideOffset + 1)
        val removed = storage.removeStartingFrom(offset)
        assertEquals(shown.filter { it >= offset }, offsets(removed), "removed, seed $seed, step $step")
        shown.removeIf { it >= offset }
      } else if (choice < 9 && !hiding) {
        hideOffset = random.nextInt(MAX_OFFSET)
        hiddenView = storage.hideStartingFrom(hideOffset)
        hidden.addAll(shown.filter { it >= hideOffset })
        shown.removeIf { it >= hideOffset }
      } else if (choice < 9) {
        val dropCount = random.nextInt(hidden.size + 1)
        if (dropCount == hidden.size) {
          storage.dropHidden()
        } else {
          storage.showHidden(dropCount)
        }
        shown.addAll(hidden.drop(dropCount))
        hidden.clear()
        hiddenView = emptyList()
        hideOffset = MAX_OFFSET
      } else if (random.nextInt(20) == 0) {
        storage.removeAll()
        shown.clear()
      }
      assertEquals(shown, offsets(storage.softWraps), "shown, seed $seed, step $step")
      assertEquals(hidden, offsets(hiddenView), "hidden, seed $seed, step $step")
    }
  }

  private fun softWrap(offset: Int): SoftWrapEx {
    return SoftWrapImpl(TextChangeImpl("\n", offset), 0, 0)
  }

  private fun offsets(softWraps: List<SoftWrapEx>): List<Int> {
    return softWraps.map { it.start }
  }

  private companion object {
    const val SEED_COUNT = 20
    const val STEP_COUNT = 3000
    const val MAX_OFFSET = 1000
  }
}
