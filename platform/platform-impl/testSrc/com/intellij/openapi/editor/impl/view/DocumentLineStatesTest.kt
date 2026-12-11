// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * Checks that [DocumentLineStates.Sparse] keeps the same states as [DocumentLineStates.Dense] through the changes of a text layout cache.
 */
@Suppress("SuspiciousPackagePrivateAccess")
internal class DocumentLineStatesTest {
  @Test
  fun `sparse states stay equal to dense states after random changes`() {
    val random = Random(5)
    repeat(300) { run ->
      val lineCount = 1 + random.nextInt(20)
      val dense = DocumentLineStates.Dense(lineCount)
      val sparse = DocumentLineStates.Sparse(lineCount)
      repeat(40) { step ->
        val removedFromDense = ArrayList<DocumentLineState>()
        val removedFromSparse = ArrayList<DocumentLineState>()
        applyRandomChange(random, dense, sparse, removedFromDense, removedFromSparse)
        assertThat(states(sparse)).describedAs("run $run, step $step").isEqualTo(states(dense))
        assertThat(removedFromSparse).describedAs("run $run, step $step").isEqualTo(removedFromDense)
      }
    }
  }

  /**
   * Sets the state of a line, replaces the states of some lines, or moves the lines after a line, in both [dense] and [sparse].
   * The states of the removed lines go to [removedFromDense] and [removedFromSparse].
   */
  private fun applyRandomChange(
    random: Random,
    dense: DocumentLineStates,
    sparse: DocumentLineStates,
    removedFromDense: MutableList<DocumentLineState>,
    removedFromSparse: MutableList<DocumentLineState>,
  ) {
    val lineCount = dense.lineCount()
    val operation = random.nextInt(3)
    if (operation == 0 && lineCount > 0) {
      val line = random.nextInt(lineCount)
      val state = if (random.nextBoolean()) DocumentLineState.LEFT_TO_RIGHT_TEXT else null
      dense.set(line, state)
      sparse.set(line, state)
      return
    }
    if (operation == 1 && lineCount > 0) {
      val startLine = random.nextInt(lineCount)
      val endLine = startLine + random.nextInt(lineCount - startLine)
      val keep = random.nextBoolean()
      dense.replaceAll(startLine, endLine) { state -> if (keep) state else null }
      sparse.replaceAll(startLine, endLine) { state -> if (keep) state else null }
      return
    }
    val oldEndLine = random.nextInt(lineCount + 1) - 1
    val newEndLine = maxOf(-1, oldEndLine + random.nextInt(7) - 3)
    dense.moveLinesAfter(oldEndLine, newEndLine) { state -> if (state != null) removedFromDense.add(state) }
    sparse.moveLinesAfter(oldEndLine, newEndLine) { state -> if (state != null) removedFromSparse.add(state) }
  }

  private fun states(lines: DocumentLineStates): List<DocumentLineState?> {
    return (0 until lines.lineCount()).map(lines::get)
  }
}
