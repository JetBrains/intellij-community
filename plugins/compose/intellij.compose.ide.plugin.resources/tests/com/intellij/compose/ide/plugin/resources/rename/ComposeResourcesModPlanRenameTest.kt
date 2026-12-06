// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.rename

import com.intellij.compose.ide.plugin.resources.ComposeResourcesCodeInsightTestCase
import com.intellij.compose.ide.plugin.resources.ComposeResourcesCommonMainOnly
import com.intellij.openapi.application.EDT
import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The plan of the ModPlan rename of a Compose resource property; nothing is written, as the tests share the Gradle project. */
@ComposeResourcesCommonMainOnly
class ComposeResourcesModPlanRenameTest : ComposeResourcesCodeInsightTestCase() {
  @Test
  fun `test font resource is renamed with its file`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val property = resourcePropertyAt("Res.font.test")

      val plan = ModPlanRenameTestSupport.planOnModPlan(project, property, "renamed", ModPlanOptionValues.EMPTY)

      assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan)
    }
  }

  /** A known gap: no ModPlan provider renames the value of a string resource in `strings.xml`, so the plan is refused. */
  @Test
  fun `test string resource is not supported yet`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val property = resourcePropertyAt("Res.string.test")

      val plan = ModPlanRenameTestSupport.planOnModPlan(project, property, "renamed", ModPlanOptionValues.EMPTY)

      val refused = assertInstanceOf(ModPlan.RefusedPlan::class.java, plan)
      assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refused.reason)
    }
  }

  /** @return the resource property that [qualifiedName] in the Kotlin file of the source set refers to */
  private fun resourcePropertyAt(qualifiedName: String): PsiElement {
    codeInsightFixture.configureFromExistingVirtualFile(
      canonicalProjectFile("composeApp/src/$sourceSetName/kotlin/org/example/project/test.$sourceSetName.kt")
    )
    codeInsightFixture.editor.caretModel.moveToOffset(codeInsightFixture.file.text.indexOf(qualifiedName) + qualifiedName.length)
    val property = codeInsightFixture.elementAtCaret
    assertEquals(ComposeResourcesRenameProcessor::class.java.name, RenamePsiElementProcessor.forElement(property).javaClass.name)
    return property
  }
}
