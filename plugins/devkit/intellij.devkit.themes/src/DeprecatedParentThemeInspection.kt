// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.themes

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.codeInspection.util.IntentionName
import com.intellij.ide.ui.UITheme
import com.intellij.ide.ui.laf.LegacyThemes
import com.intellij.json.psi.JsonBooleanLiteral
import com.intellij.json.psi.JsonElementGenerator
import com.intellij.json.psi.JsonElementVisitor
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonProperty
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/**
 * Reports the top-level `parentTheme` key of a theme file if its value is a bundled theme that is not an Islands theme.
 * The quick fix sets the value to an Islands theme. See [findIslandsThemeId].
 *
 * The inspection does not check a theme file in the IntelliJ project.
 * It also does not check a theme file that a `themeProvider` registers with `targetUi="classic"`.
 */
@ApiStatus.Internal
class DeprecatedParentThemeInspection : LocalInspectionTool() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
    val file = holder.file as? JsonFile ?: return PsiElementVisitor.EMPTY_VISITOR
    if (!ThemeJsonUtil.isThemeFilename(file.name) || IntelliJProjectUtil.isIntelliJPlatformProject(holder.project)) {
      return PsiElementVisitor.EMPTY_VISITOR
    }

    return object : JsonElementVisitor() {
      override fun visitProperty(property: JsonProperty) {
        if (property.name != PARENT_THEME_KEY) return
        val themeObject = property.parent as? JsonObject ?: return
        if (themeObject.parent !is JsonFile) return
        val value = property.value as? JsonStringLiteral ?: return
        val parentThemeId = value.value
        if (!isDeprecatedParentTheme(parentThemeId) || ThemeJsonUtil.isClassicUiTheme(file)) return

        val isDark = (themeObject.findProperty(DARK_KEY)?.value as? JsonBooleanLiteral)?.value == true
        val islandsThemeId = findIslandsThemeId(parentThemeId, isDark)
        holder.registerProblem(value,
                               DevKitThemesBundle.message("inspection.deprecated.parent.theme.message", parentThemeId, islandsThemeId),
                               InheritFromIslandsThemeFix(islandsThemeId))
      }
    }
  }
}

private const val PARENT_THEME_KEY: @NonNls String = "parentTheme"
private const val DARK_KEY: @NonNls String = "dark"
private const val DARCULA_THEME_ID: @NonNls String = "Darcula"

/**
 * The IDs of the light themes of the classic UI. [LegacyThemes] holds the IDs of the legacy themes of the new UI.
 */
private val CLASSIC_THEME_IDS: Set<@NonNls String> = setOf("IntelliJ", "JetBrainsLightTheme")

private fun isDeprecatedParentTheme(themeId: String): Boolean =
  LegacyThemes.isLegacyThemeId(themeId) || themeId in CLASSIC_THEME_IDS

/**
 * Returns the ID of the Islands theme that replaces the deprecated parent theme [parentThemeId].
 * A light theme gets Islands Light. A dark theme gets Islands Darcula if [parentThemeId] is Darcula, and Islands Dark if not.
 */
private fun findIslandsThemeId(parentThemeId: String, isDark: Boolean): String =
  when {
    !isDark -> UITheme.ISLANDS_LIGHT_ID
    parentThemeId == DARCULA_THEME_ID -> UITheme.ISLANDS_DARCULA_ID
    else -> UITheme.ISLANDS_DARK_ID
  }

private class InheritFromIslandsThemeFix(private val islandsThemeId: String) : PsiUpdateModCommandQuickFix() {
  override fun getName(): @IntentionName String =
    DevKitThemesBundle.message("inspection.deprecated.parent.theme.fix.name", islandsThemeId)

  override fun getFamilyName(): @IntentionFamilyName String =
    DevKitThemesBundle.message("inspection.deprecated.parent.theme.fix.family.name")

  override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
    element.replace(JsonElementGenerator(project).createStringLiteral(islandsThemeId))
  }
}
