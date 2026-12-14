// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starter

import com.intellij.ide.starter.ide.installer.deleteEachOrThrowFirstError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.nio.file.Path

internal class DeleteEachOrThrowFirstErrorTest {
  private val first = Path.of("first")
  private val second = Path.of("second")
  private val third = Path.of("third")

  @Test
  fun `each deleted directory leaves the set`() {
    val directories = linkedSetOf(first, second)
    val deleted = mutableListOf<Path>()

    deleteEachOrThrowFirstError(directories) { deleted.add(it) }

    assertEquals(listOf(first, second), deleted)
    assertTrue(directories.isEmpty())
  }

  @Test
  fun `a failed delete keeps its directory, the others still get a delete, and the first error is thrown`() {
    val directories = linkedSetOf(first, second, third)
    val firstError = IOException("first is locked")
    val thirdError = IOException("third is locked")
    val deleted = mutableListOf<Path>()

    val thrown = assertThrows<IOException> {
      deleteEachOrThrowFirstError(directories) {
        when (it) {
          first -> throw firstError
          third -> throw thirdError
          else -> deleted.add(it)
        }
      }
    }

    assertSame(firstError, thrown)
    assertEquals(listOf(thirdError), thrown.suppressed.toList())
    assertEquals(listOf(second), deleted)
    assertEquals(setOf(first, third), directories)
  }

  @Test
  fun `the next call deletes the directory of a failed delete`() {
    val directories = linkedSetOf(first)
    assertThrows<IOException> { deleteEachOrThrowFirstError(directories) { throw IOException("first is locked") } }

    val deleted = mutableListOf<Path>()
    deleteEachOrThrowFirstError(directories) { deleted.add(it) }

    assertEquals(listOf(first), deleted)
    assertTrue(directories.isEmpty())
  }
}
