// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPlace
import com.intellij.psi.createSmartFileRange
import com.intellij.psi.findElement
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ModPlanConflictsTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  private fun addFile(name: String, text: String): PsiFile = myFixture.addFileToProject(name, text)

  private fun ModPlanConflicts.at(file: PsiFile): ModPlanConflict = conflicts.single { it.location?.virtualFile == file.virtualFile }

  @Test
  fun `test merge joins messages per location`() {
    val file = addFile("a.txt", "text")
    val otherFile = addFile("b.txt", "other text")
    val firstConflicts = runReadActionBlocking { ModPlanConflicts.builder().broken(file, "one").fixable(otherFile, "two").build() }
    val secondConflicts = runReadActionBlocking { ModPlanConflicts.builder().broken(file, "three").fixable(otherFile, "four").broken(file, "one").build() }

    val mergedConflicts = firstConflicts.merge(secondConflicts)

    assertEquals(listOf("one", "three"), mergedConflicts.at(file).messages)
    assertEquals(listOf("two", "four"), mergedConflicts.at(otherFile).messages)
    assertEquals(2, mergedConflicts.conflicts.size)
  }

  @Test
  fun `test builder records the kind`() {
    val file = addFile("a.txt", "text")
    val otherFile = addFile("b.txt", "other text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().broken(file, "broken").fixable(otherFile, "fixable").build() }

    assertEquals(ModPlanConflictKind.BROKEN, conflicts.at(file).kind)
    assertEquals(ModPlanConflictKind.FIXABLE, conflicts.at(otherFile).kind)
    assertTrue(conflicts.hasBroken())
    assertTrue(conflicts.needsConfirmation())
    assertFalse(conflicts.conflicts.isEmpty())
    assertTrue(ModPlanConflicts.EMPTY.conflicts.isEmpty())
    assertFalse(ModPlanConflicts.EMPTY.needsConfirmation())
    assertFalse(ModPlanConflicts.EMPTY.hasBroken())
    runReadActionBlocking { assertFalse(ModPlanConflicts.builder().fixable(file, "fixable").build().hasBroken()) }
  }

  @Test
  fun `test fixable and broken of one place merge into broken`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().fixable(file, "fixable").broken(file, "broken").build() }

    assertEquals(ModPlanConflictKind.BROKEN, conflicts.at(file).kind)
    assertEquals(listOf("fixable", "broken"), conflicts.at(file).messages)
    val reversedConflicts = runReadActionBlocking { ModPlanConflicts.builder().broken(file, "broken").fixable(file, "fixable").build() }
    assertEquals(ModPlanConflictKind.BROKEN, reversedConflicts.at(file).kind)
  }

  @Test
  fun `test a non-code usage is the weakest kind`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().nonCodeUsage(file, null, "nonCodeUsage").fixable(file, "fixable").build() }

    assertEquals(1, conflicts.conflicts.size)
    assertEquals(ModPlanConflictKind.FIXABLE, conflicts.at(file).kind)
    assertEquals(listOf("nonCodeUsage", "fixable"), conflicts.at(file).messages)
    assertTrue(conflicts.nonCodeUsages().isEmpty())
  }

  @Test
  fun `test a changed non-code usage needs no confirmation and is not shown as a conflict`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().changedNonCodeUsage(file, TextRange(1, 3)).build() }

    val changedNonCodeUsage = conflicts.changedNonCodeUsages().single()
    assertEquals(ModPlanConflictKind.CHANGED_NON_CODE_USAGE, changedNonCodeUsage.kind)
    assertThat(changedNonCodeUsage.messages).isEmpty()
    assertEquals(TextRange(1, 3), TextRange.create(changedNonCodeUsage.location!!.range!!))
    assertThat(conflicts.nonCodeUsages()).isEmpty()
    assertFalse(conflicts.needsConfirmation())
    assertThat(runReadActionBlocking { conflicts.toShowConflictsWithNonCodeUsages(file) }.keys).isEmpty()
  }

  @Test
  fun `test a changed non-code usage and a non-code usage of one place merge into the non-code usage`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().changedNonCodeUsage(file, null).nonCodeUsage(file, null, "nonCodeUsage").build() }

    assertEquals(ModPlanConflictKind.NON_CODE_USAGE, conflicts.at(file).kind)
    assertEquals(listOf("nonCodeUsage"), conflicts.at(file).messages)
  }

  @Test
  fun `test non-code usages alone need no confirmation`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().nonCodeUsage(file, TextRange(1, 3), "nonCodeUsage").build() }

    val nonCodeUsage = conflicts.nonCodeUsages().single()
    assertEquals(ModPlanConflictKind.NON_CODE_USAGE, nonCodeUsage.kind)
    assertEquals(listOf("nonCodeUsage"), nonCodeUsage.messages)
    assertEquals(TextRange(1, 3), TextRange.create(nonCodeUsage.location!!.range!!))
    assertEquals(file.virtualFile, nonCodeUsage.location!!.virtualFile)
    assertFalse(conflicts.conflicts.isEmpty())
    assertFalse(conflicts.needsConfirmation())
    assertFalse(conflicts.hasBroken())
  }

  @Test
  fun `test non-code usages of different ranges of one element stay apart`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().nonCodeUsage(file, TextRange(0, 1), "first").nonCodeUsage(file, TextRange(2, 3), "second").build() }

    assertEquals(2, conflicts.nonCodeUsages().size)
  }

  @Test
  fun `test non-code usages of one range keep both messages`() {
    val file = addFile("a.txt", "text")

    val conflicts = runReadActionBlocking {
      ModPlanConflicts.builder()
        .nonCodeUsage(file, TextRange(1, 3), "first").nonCodeUsage(file, TextRange(1, 3), "second").nonCodeUsage(file, TextRange(1, 3), "first")
        .build()
    }

    assertEquals(listOf("first", "second"), conflicts.nonCodeUsages().single().messages)
  }

  @Test
  fun `test a conflict without an element has no location and merges with the others of the refactoring`() {
    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().broken(null, "one").fixable(null, "two").build() }

    val conflict = conflicts.conflicts.single()
    assertNull(conflict.location)
    assertEquals(listOf("one", "two"), conflict.messages)
    assertEquals(ModPlanConflictKind.BROKEN, conflict.kind)
  }

  @Test
  fun `test no unloaded modules give no conflict`() {
    val file = addFile("a.txt", "text")

    runReadActionBlocking { assertTrue(ModPlanConflicts.builder().unloadedModules(listOf(file)).build().conflicts.isEmpty()) }
    runReadActionBlocking { assertTrue(ModPlanConflicts.builder().unloadedModules(emptyList()).build().conflicts.isEmpty()) }
  }

  @Test
  fun `test toShowConflicts keeps the messages and drops the non-code usages`() {
    val file = addFile("a.txt", "text")
    val otherFile = addFile("b.txt", "other text")
    val nonCodeUsageFile = addFile("c.txt", "nonCodeUsage text")
    val conflicts = runReadActionBlocking {
      ModPlanConflicts.builder()
        .broken(file, "one").fixable(file, "two").fixable(otherFile, "three").nonCodeUsage(nonCodeUsageFile, null, "nonCodeUsage")
        .build()
    }

    val shownConflicts = runReadActionBlocking { conflicts.toShowConflicts(file) }

    assertEquals(2, shownConflicts.size)
    val shownFiles = shownConflicts.keys.map { it.element.containingFile }
    assertEquals(listOf(file, otherFile), shownFiles)
    assertEquals(listOf("one", "two"), shownConflicts.values.first().messages)
    assertEquals(listOf("three"), shownConflicts.values.last().messages)
    assertTrue(shownConflicts.keys.all { it.rangeInElement == null })
  }

  @Test
  fun `test toShowConflictsWithNonCodeUsages keeps the range of each non-code usage`() {
    val file = addFile("a.txt", "some text here")
    val conflicts = runReadActionBlocking {
      ModPlanConflicts.builder()
        .nonCodeUsage(file, TextRange(5, 9), "nonCodeUsage").nonCodeUsage(file, TextRange(10, 14), "nonCodeUsage")
        .build()
    }

    val shownConflicts = runReadActionBlocking { conflicts.toShowConflictsWithNonCodeUsages(file) }

    assertEquals(listOf(PsiPlace(file, TextRange(5, 9)), PsiPlace(file, TextRange(10, 14))), shownConflicts.keys.toList())
  }

  @Test
  fun `test toShowConflicts puts a conflict without an element on the anchor`() {
    val anchor = addFile("a.txt", "text")
    val otherFile = addFile("b.txt", "other text")
    val conflicts = runReadActionBlocking { ModPlanConflicts.builder().broken(null, "everywhere").fixable(otherFile, "there").build() }

    val shownConflicts = runReadActionBlocking { conflicts.toShowConflicts(anchor) }

    assertEquals(listOf("everywhere"), shownConflicts[PsiPlace(anchor, null)]!!.messages)
    assertEquals(listOf("there"), shownConflicts.entries.single { it.key.element != anchor }.value.messages)
  }

  @Test
  fun `test toShowConflicts puts a conflict of a place that is gone on the anchor`() {
    val anchor = addFile("a.txt", "text")
    val goneFile = addFile("b.txt", "text")
    val goneConflicts = ModPlanConflicts(listOf(
      ModPlanConflict(runReadActionBlocking { goneFile.createSmartFileRange() }, listOf("gone"), ModPlanConflictKind.BROKEN)
    ))
    WriteCommandAction.runWriteCommandAction(myFixture.project) { goneFile.delete() }

    val shownConflicts = runReadActionBlocking { goneConflicts.toShowConflicts(anchor) }

    assertEquals(setOf(PsiPlace(anchor, null)), shownConflicts.keys)
  }

  @Test
  fun `test findElement of a whole file is the file`() {
    val file = addFile("a.txt", "text")

    val foundElement = runReadActionBlocking { file.createSmartFileRange()!!.findElement() }

    assertEquals(file, foundElement)
  }

  @Test
  fun `test findElement of a range inside an element is the file`() {
    val file = addFile("a.txt", "text")

    val foundElement = runReadActionBlocking { file.createSmartFileRange(TextRange(1, 3))!!.findElement() }

    assertEquals(file, foundElement)
  }

  @Test
  fun `test findElement of a deleted file is null`() {
    val file = addFile("a.txt", "text")
    val location = runReadActionBlocking { file.createSmartFileRange()!! }
    WriteCommandAction.runWriteCommandAction(myFixture.project) { file.delete() }

    assertNull(runReadActionBlocking { location.findElement() })
  }

  @Test
  fun `test a directory has no location`() {
    val file = addFile("dir/a.txt", "text")
    val directory = runReadActionBlocking { file.containingDirectory!! }

    assertNull(runReadActionBlocking { directory.createSmartFileRange() })
  }
}
