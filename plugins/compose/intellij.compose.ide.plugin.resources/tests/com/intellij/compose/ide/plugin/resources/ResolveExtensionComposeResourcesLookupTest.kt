// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.psi.generateAccessorsFrom
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.psi.PsiManager
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.common.timeoutRunBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

@ComposeResourcesCommonMainOnly
class ResolveExtensionComposeResourcesLookupTest : ComposeResourcesCodeInsightTestCase() {
  override val accessorsMode = ComposeResourcesAccessorsMode.RESOLVE_EXTENSION

  @Test
  fun `find the accessor for a new drawable before a build`() = testComposeResourcesProject {
    val path = "composeApp/src/commonMain/composeResources/drawable"
    val directory = canonicalProjectFile("$path/compose-multiplatform.xml").parent
    snapshotProjectFile("$path/new-icon.png")
    timeoutRunBlocking {
      val file = edtWriteAction { directory.createChildData(this, "new-icon.png") }
      val data = smartReadAction(project) {
        val provider = requireNotNull(ComposeResourcesDataProvider.findProviderForProject(project))
        val resource = requireNotNull(PsiManager.getInstance(project).findFile(file))
        requireNotNull(provider.getComposeDataForResourceFile(resource))
      }
      project.generateAccessorsFrom(setOf(data))

      smartReadAction(project) {
        val resource = requireNotNull(PsiManager.getInstance(project).findFile(file))
        val lookup = object : ComposeResourcesFileBase {}
        val property = requireNotNull(lookup.getKotlinPropertyFromComposeResource(resource))
        assertEquals("new_icon", property.name)
        assertEquals("light_Drawable0.commonMain.kt", property.containingFile.name)
        assertEquals(resource, getResourceItem(property)?.getPsiElements()?.single())
      }
    }
  }

  @Test
  fun `match XML accessors with the same name by resource type`() = testComposeResourcesProject {
    val file = canonicalProjectFile("composeApp/src/commonMain/composeResources/values/strings.xml")
    timeoutRunBlocking {
      smartReadAction(project) {
        val xml = PsiManager.getInstance(project).findFile(file) as XmlFile
        val tags = requireNotNull(xml.rootTag).subTags
        val lookup = object : ComposeResourcesXmlBase {}
        for (type in ResourceType.stringEntries) {
          val tag = tags.single { it.name == type.typeName }
          val value = requireNotNull(tag.getAttribute("name")?.valueElement)
          val property = requireNotNull(lookup.getKotlinPropertyFromComposeResource(value))
          assertEquals(type.resourceName, property.typeReference?.getTypeText())
          assertFalse(property.containingFile.virtualFile.isInLocalFileSystem)
        }
      }
    }
  }
}
