// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.compose.ide.plugin.resources.ComposeResourcesDataProvider
import com.intellij.compose.ide.plugin.resources.ResourceType
import com.intellij.compose.ide.plugin.resources.VALUES_DIRNAME
import com.intellij.compose.ide.plugin.shared.ComposeIdeBundle
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.XmlElementVisitor
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.psi.xml.XmlText

private const val ITEM_TAG_NAME = "item"

/** Exactly three dots, because a run of four or more dots is not an ellipsis. */
private val THREE_DOTS_REGEX = Regex("""(?<!\.)\.\.\.(?!\.)""")

/**
 * Reports the text of a string resource in the Compose resources `values` directories when the text has three dots.
 * Like the `TypographyEllipsis` check of Android Lint, it reports each text once and highlights the whole text.
 * The quick fix replaces the first three dots with the ellipsis character.
 */
internal class ComposeResourcesEllipsisInspection : LocalInspectionTool() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
    val file = holder.file
    if (file !is XmlFile || !file.isInValuesDirectory()) return PsiElementVisitor.EMPTY_VISITOR

    return object : XmlElementVisitor() {
      override fun visitXmlText(text: XmlText) {
        if (!text.isInStringResource()) return
        if (!THREE_DOTS_REGEX.containsMatchIn(text.text)) return

        holder.registerProblem(
          text,
          ComposeIdeBundle.message("compose.inspection.ellipsis.description"),
          ComposeResourcesEllipsisQuickFix(),
        )
      }
    }
  }

  /**
   * Returns `true` when the parent directory of the file is a `values` directory directly in the Compose resources root.
   * The check finds the root by the path of the file, so it also finds a custom directory outside the source set directory.
   */
  private fun XmlFile.isInValuesDirectory(): Boolean {
    val parentDirectory = parent ?: return false
    if (!parentDirectory.name.startsWith(VALUES_DIRNAME)) return false

    val composeData = ComposeResourcesDataProvider.findProviderForProject(project)?.getComposeDataForResourceFile(this) ?: return false
    return parentDirectory.parent?.virtualFile?.toNioPathOrNull() == composeData.directoryPath
  }

  private fun XmlText.isInStringResource(): Boolean {
    val tag = parent as? XmlTag ?: return false
    return when (tag.name) {
      ResourceType.STRING.typeName -> true
      ITEM_TAG_NAME -> when (tag.parentTag?.name) {
        ResourceType.STRING_ARRAY.typeName, ResourceType.PLURAL_STRING.typeName -> true
        else -> false
      }
      else -> false
    }
  }
}

/**
 * Replaces the first three dots of the text with the ellipsis character.
 * The fix changes only the token with the dots, so the rest of the text stays the same.
 */
private class ComposeResourcesEllipsisQuickFix : PsiUpdateModCommandQuickFix() {
  override fun getFamilyName(): String = ComposeIdeBundle.message("compose.inspection.ellipsis.fix.name")

  override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
    val token = PsiTreeUtil.findChildrenOfType(element, LeafPsiElement::class.java)
                  .firstOrNull { THREE_DOTS_REGEX.containsMatchIn(it.text) } ?: return
    token.replaceWithText(THREE_DOTS_REGEX.replaceFirst(token.text, StringUtil.ELLIPSIS))
  }
}
