// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.RenameableFakePsiElement
import com.intellij.refactoring.modplan.rename.ModPlanRenameRefactoring
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.Icon

/** The ModPlan rename of a [RenameableFakePsiElement]: the engine renames only a fake element that is a [ModPlanRenameableElement]. */
@TestApplication
class ModPlanFakeElementRenameTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  private open class FakeElement(parent: PsiElement) : RenameableFakePsiElement(parent) {
    override fun getName(): String = "fake"
    override fun getTypeName(): String = "fake element"
    override fun getIcon(): Icon? = null
  }

  private class RenameableFakeElement(parent: PsiElement) : FakeElement(parent), ModPlanRenameableElement {
    override fun createNameEdits(newName: String): List<ModPlanEdit> = emptyList()
  }

  private fun requestOf(element: PsiElement): ModPlanRequest =
    runReadActionBlocking { ModPlanRenameRefactoring.request(myFixture.project, element, "renamed", true, ModPlanOptionValues.EMPTY) }

  @Test
  fun testFakeElementWithoutInterfaceIsNotSupported() {
    val file = myFixture.configureByText("a.txt", "text")
    val request = requestOf(FakeElement(file))

    assertFalse(runReadActionBlocking { ModPlanRenameRefactoring.getInstance().isSupported(request) })
    val plan = inBackground { ModPlanRenameRefactoring.getInstance().plan(request) }
    assertTrue(plan is ModPlan.RefusedPlan && plan.reason == ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, plan.toString())
  }

  @Test
  fun testRenameableFakeElementIsSupported() {
    val file = myFixture.configureByText("a.txt", "text")
    val request = requestOf(RenameableFakeElement(file))

    assertTrue(runReadActionBlocking { ModPlanRenameRefactoring.getInstance().isSupported(request) })
    val plan = inBackground { ModPlanRenameRefactoring.getInstance().plan(request) }
    assertTrue(plan is ModPlan.AcceptedPlan, plan.toString())
  }
}
