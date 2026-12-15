// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.compose.ide.plugin.resources.psi.asUnderscoredIdentifier
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.parentOfType
import com.intellij.psi.xml.XmlTag
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.daemon.common.trimQuotes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

abstract class ComposeResourcesGotoDeclarationTest : ComposeResourcesCodeInsightTestCase() {

  @Test
  fun `test composeResources are accessible`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      openInEditor()

      doTestNavigation(qualifiedName = "Res.drawable.test", expectedSize = 1, expectedType = ResourceType.DRAWABLE)
      doTestNavigation(qualifiedName = "Res.drawable.compose_multiplatform", expectedSize = 2, expectedType = ResourceType.DRAWABLE)

      doTestNavigation(qualifiedName = "Res.string.test", expectedSize = 4, expectedType = ResourceType.STRING)
      doTestNavigation(qualifiedName = "Res.array.test", expectedSize = 4, expectedType = ResourceType.STRING_ARRAY)
      doTestNavigation(qualifiedName = "Res.plurals.test", expectedSize = 4, expectedType = ResourceType.PLURAL_STRING)

      doTestNavigation(qualifiedName = "Res.font.test", expectedSize = 1, expectedType = ResourceType.FONT)
    }
  }

  @Test
  fun `test navigation from folded resource accessor`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      openInEditor()
      buildFoldRegions()

      val qualifiedName = "Res.string.test"
      val startOffset = codeInsightFixture.file.text.indexOf(qualifiedName)
      assertTrue(startOffset >= 0, "Resource accessor '$qualifiedName' should exist")

      val foldRegion = checkNotNull(codeInsightFixture.editor.foldingModel.getCollapsedRegionAtOffset(startOffset)) {
        "Resource accessor '$qualifiedName' should be folded"
      }
      assertEquals(TextRange(startOffset, startOffset + qualifiedName.length), foldRegion.textRange)

      assertNavigationAtOffset(
        offset = foldRegion.startOffset,
        qualifiedName = qualifiedName,
        expectedSize = 4,
        expectedType = ResourceType.STRING,
      )
    }
  }

  @Test
  fun `test no navigation to resource from folded imports`() = testComposeResourcesProject {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      openInEditor()
      buildFoldRegions()

      val lastImport = "generated.resources.compose_multiplatform"
      val lastImportOffset = codeInsightFixture.file.text.indexOf(lastImport)
      assertTrue(lastImportOffset >= 0, "Import '$lastImport' should exist")

      val foldRegion = checkNotNull(codeInsightFixture.editor.foldingModel.getCollapsedRegionAtOffset(lastImportOffset)) {
        "Imports should be folded"
      }

      codeInsightFixture.editor.caretModel.moveToOffset(foldRegion.startOffset)
      val targetElements = GotoDeclarationAction.findAllTargetElements(project, codeInsightFixture.editor, codeInsightFixture.caretOffset)

      val resourceTargets = targetElements.filter { it.containingFile?.virtualFile?.path?.contains("/composeResources/") == true }
      assertTrue(resourceTargets.isEmpty(), "Folded imports should not navigate to Compose resources, got $resourceTargets")
    }
  }

  private suspend fun buildFoldRegions() {
    val editor = codeInsightFixture.editor
    val applyFoldRegions = withContext(Dispatchers.Default) {
      readAction { CodeFoldingManager.getInstance(project).updateFoldRegionsAsync(editor, true) }
    }
    applyFoldRegions?.run()
  }

  private fun openInEditor() {
    codeInsightFixture.configureFromExistingVirtualFile(
      canonicalProjectFile("composeApp/src/$sourceSetName/kotlin/org/example/project/test.$sourceSetName.kt")
    )
  }

  private fun doTestNavigation(qualifiedName: String, expectedSize: Int, expectedType: ResourceType) {
    val offset = codeInsightFixture.file.text.indexOf(qualifiedName) + qualifiedName.length
    assertNavigationAtOffset(qualifiedName, expectedSize, expectedType, offset)
  }

  private fun assertNavigationAtOffset(qualifiedName: String, expectedSize: Int, expectedType: ResourceType, offset: Int) {
    codeInsightFixture.editor.caretModel.moveToOffset(offset)
    val targetElements = GotoDeclarationAction.findAllTargetElements(project, codeInsightFixture.editor, codeInsightFixture.caretOffset)

    assertEquals(expectedSize, targetElements.size, "$qualifiedName in ${codeInsightFixture.file.virtualFile.path}")
    targetElements.forEach {
      val actualName = if (expectedType.isStringType) it.text.trimQuotes() else it.namedUnwrappedElement?.name?.substringBefore('.')?.asUnderscoredIdentifier()
      assertEquals(qualifiedName.substringAfterLast('.'), actualName)

      val actualTypeName = if (expectedType.isStringType) it.parentOfType<XmlTag>()?.name else it.parent.namedUnwrappedElement?.name?.asUnderscoredIdentifier()
      assertTrue(actualTypeName?.startsWith(expectedType.typeName) == true)
    }
  }
}

@ComposeResourcesAllSourceSets
class PhysicalFilesComposeResourcesGotoDeclarationTest : ComposeResourcesGotoDeclarationTest() {
  override val accessorsMode: ComposeResourcesAccessorsMode
    get() = ComposeResourcesAccessorsMode.PHYSICAL_FILES
}

@ComposeResourcesAllSourceSets
class ResolveExtensionComposeResourcesGotoDeclarationTest : ComposeResourcesGotoDeclarationTest() {
  override val accessorsMode: ComposeResourcesAccessorsMode
    get() = ComposeResourcesAccessorsMode.RESOLVE_EXTENSION

  @Test
  fun `a light property identifies its resource without a usage site`() = testComposeResourcesProject {
    timeoutRunBlocking {
      smartReadAction(project) {
        val property = requireNotNull(resolveTestDrawable())
        val item = requireNotNull(getResourceItem(property))
        val expected = canonicalProjectFile("composeApp/src/commonMain/composeResources/drawable/test.png")
        assertEquals(expected, item.getPsiElements().single().containingFile.virtualFile)
      }
    }
  }
}
