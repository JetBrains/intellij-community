// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.Condition
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.modplan.rename.ModPlanRenameRefactoring
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * The ModPlan rename refuses an element that a `vetoRenameCondition` vetoes, as the legacy rename action is not available for it. With no
 * substitution, the veto is not checked, as the legacy dialog and quick fix do not check it.
 */
class ModPlanRenameVetoTest : BasePlatformTestCase() {
  private val vetoRenameCondition: ExtensionPointName<Condition<in PsiElement>> = ExtensionPointName("com.intellij.vetoRenameCondition")

  private fun planOf(file: PsiFile, substitute: Boolean = true): ModPlan {
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(project, file, "b.txt", substitute, ModPlanOptionValues.EMPTY) }
    return inBackground { ModPlanRenameRefactoring.getInstance().plan(request) }
  }

  fun testVetoedElementWithoutSubstitutionIsRenamed() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { it == file }, testRootDisposable)

    val plan = planOf(file, substitute = false)

    assertTrue(plan.toString(), plan is ModPlan.AcceptedPlan)
  }

  fun testVetoedElementIsNotApplicable() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { it == file }, testRootDisposable)

    val plan = planOf(file)

    assertTrue(plan.toString(), plan is ModPlan.RefusedPlan && plan.reason == ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
    assertEquals("a.txt", file.name)
  }

  fun testElementWithoutVetoIsRenamed() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { false }, testRootDisposable)

    val plan = planOf(file)

    assertTrue(plan.toString(), plan is ModPlan.AcceptedPlan)
  }
}
