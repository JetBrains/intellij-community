// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.refactoring.modplan.safeDelete.ModPlanSafeDeleteUsageInfoUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ModPlanSymbolPointerTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  @Test
  fun `test subjects of one element are different objects of the same symbol`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val b = myFixture.addFileToProject("b.txt", "b")

    runReadActionBlocking { assertFalse(SymbolPointer.of(a) == SymbolPointer.of(a)) }
    runReadActionBlocking { assertTrue(SymbolPointer.of(a).isSameSymbol(SymbolPointer.of(a))) }
    runReadActionBlocking { assertFalse(SymbolPointer.of(a).isSameSymbol(SymbolPointer.of(b))) }
  }

  @Test
  fun `test a subject knows its element until the element is deleted`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val subject = runReadActionBlocking { SymbolPointer.of(a) }
    runReadActionBlocking { assertEquals(a, subject.element()) }
    runReadActionBlocking { assertTrue(subject.isValid) }

    WriteCommandAction.runWriteCommandAction(myFixture.project) { a.delete() }

    runReadActionBlocking { assertFalse(subject.isValid) }
    runReadActionBlocking { assertNull(subject.element()) }
  }

  @Test
  fun `test a request lists the live elements of its subjects`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val b = myFixture.addFileToProject("b.txt", "b")
    val request = runReadActionBlocking {
      ModPlanRequest(myFixture.project, listOf(SymbolPointer.of(a), SymbolPointer.of(b)), ModPlanOptionValues.EMPTY)
    }

    runReadActionBlocking { assertEquals(listOf(a, b), ModPlanSafeDeleteUsageInfoUtil.elementsOf(request.subjects()).toList()) }

    WriteCommandAction.runWriteCommandAction(myFixture.project) { b.delete() }

    runReadActionBlocking { assertEquals(listOf(a), ModPlanSafeDeleteUsageInfoUtil.elementsOf(request.subjects()).toList()) }
  }
}
