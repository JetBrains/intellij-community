// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.rename

import com.intellij.compose.ide.plugin.resources.ComposeResourcesAccessorsMode
import com.intellij.compose.ide.plugin.resources.ComposeResourcesCodeInsightTestCase
import com.intellij.compose.ide.plugin.resources.ComposeResourcesCommonMainOnly
import com.intellij.openapi.application.EDT
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.xml.XmlFile
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

abstract class ComposeResourcesRenameTestCase : ComposeResourcesCodeInsightTestCase() {
  /** @return the resource property that [qualifiedName] in the Kotlin file of the source set refers to */
  protected fun resourcePropertyAt(qualifiedName: String): PsiElement {
    codeInsightFixture.configureFromExistingVirtualFile(
      canonicalProjectFile("composeApp/src/$sourceSetName/kotlin/org/example/project/test.$sourceSetName.kt")
    )
    codeInsightFixture.editor.caretModel.moveToOffset(codeInsightFixture.file.text.indexOf(qualifiedName) + qualifiedName.length)
    val property = codeInsightFixture.elementAtCaret
    assertEquals(ComposeResourcesRenameProcessor::class.java.name, RenamePsiElementProcessor.forElement(property).javaClass.name)
    return property
  }
}

/** Checks the rename plan without changing the shared Gradle project. */
@ComposeResourcesCommonMainOnly
class ComposeResourcesModPlanRenameTest : ComposeResourcesRenameTestCase() {
  override val accessorsMode = ComposeResourcesAccessorsMode.PHYSICAL_FILES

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
}

@ComposeResourcesCommonMainOnly
class ResolveExtensionComposeResourcesRenameTest : ComposeResourcesRenameTestCase() {
  override val accessorsMode = ComposeResourcesAccessorsMode.RESOLVE_EXTENSION

  @Test
  fun `prepare the font file rename from a light property`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val renames = prepareRename("Res.font.test")
      val font = canonicalProjectFile("composeApp/src/$sourceSetName/composeResources/font/test.ttf")
      val target = requireNotNull(PsiManager.getInstance(project).findFile(font))
      assertEquals(mapOf(target to "renamed.ttf"), renames)
    }
  }

  @Test
  fun `prepare the string key rename in every locale from a light property`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val renames = prepareRename("Res.string.test")
      val expected = listOf("values", "values-au-rUS", "values-nl", "values-ro").associate { directory ->
        val file = canonicalProjectFile("composeApp/src/$sourceSetName/composeResources/$directory/strings.xml")
        val xml = PsiManager.getInstance(project).findFile(file) as XmlFile
        val string = requireNotNull(xml.rootTag).subTags.single { it.name == "string" }
        requireNotNull(string.getAttribute("name")?.valueElement) to "renamed"
      }
      assertEquals(expected, renames)
    }
  }

  private fun prepareRename(qualifiedName: String): Map<PsiElement, String> {
    val property = resourcePropertyAt(qualifiedName)
    assertFalse(property.containingFile.virtualFile.isInLocalFileSystem)
    val renames = mutableMapOf<PsiElement, String>()
    RenamePsiElementProcessor.forElement(property).prepareRenaming(property, "renamed", renames)
    return renames
  }
}
