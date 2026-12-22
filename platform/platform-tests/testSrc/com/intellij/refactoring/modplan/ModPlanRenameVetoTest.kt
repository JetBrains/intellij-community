// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.lang.LanguageRefactoringSupport
import com.intellij.lang.refactoring.RefactoringSupportProvider
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.util.Condition
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.modplan.rename.ModPlanRenameRefactoring
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The ModPlan rename refuses an element that a `vetoRenameCondition` vetoes, if the inline rename cannot edit it, as the legacy rename
 * action is not available for it. With no substitution, the veto is not checked, as the legacy dialog and quick fix do not check it.
 */
@TestApplication
class ModPlanRenameVetoTest {
  private val vetoRenameCondition: ExtensionPointName<Condition<in PsiElement>> = ExtensionPointName("com.intellij.vetoRenameCondition")

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private fun planOf(file: PsiFile, substitute: Boolean = true): ModPlan {
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(myFixture.project, file, "b.txt", substitute, ModPlanOptionValues.EMPTY) }
    return inBackground { ModPlanRenameRefactoring.getInstance().plan(request) }
  }

  @Test
  fun testVetoedElementWithoutSubstitutionIsRenamed() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { it == file }, disposable)

    val plan = planOf(file, substitute = false)

    assertTrue(plan is ModPlan.AcceptedPlan, plan.toString())
  }

  @Test
  fun testVetoedElementIsNotApplicable() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { it == file }, disposable)

    val plan = planOf(file)

    assertTrue(plan is ModPlan.RefusedPlan && plan.reason == ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, plan.toString())
    assertEquals("a.txt", file.name)
  }

  @Test
  fun testVetoedElementWithInlineRenameIsRenamed() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { it == file }, disposable)
    LanguageRefactoringSupport.getInstance().addExplicitExtension(PlainTextLanguage.INSTANCE, object : RefactoringSupportProvider() {
      override fun isInplaceRenameAvailable(element: PsiElement, context: PsiElement?): Boolean = true
    }, disposable)

    val plan = planOf(file)

    assertTrue(plan is ModPlan.AcceptedPlan, plan.toString())
  }

  @Test
  fun testElementWithoutVetoIsRenamed() {
    val file = myFixture.addFileToProject("a.txt", "text")
    vetoRenameCondition.point.registerExtension(Condition { false }, disposable)

    val plan = planOf(file)

    assertTrue(plan is ModPlan.AcceptedPlan, plan.toString())
  }
}
