// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.actions

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.impl.DocumentationHistory
import com.intellij.lang.documentation.psi.psiDocumentationTargets
import com.intellij.lang.documentation.symbol.impl.symbolDocumentationTargets
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataMap
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshot
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.UiDataRule
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.options.FontSize
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.ide.documentation.DOCUMENTATION_BROWSER
import com.intellij.platform.ide.documentation.DOCUMENTATION_TARGETS
import com.intellij.psi.util.PsiUtilBase
import com.intellij.ui.FontSizeModel
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.ui.accessibility.ScreenReader
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
val DOCUMENTATION_POPUP: DataKey<JBPopup> = DataKey.create("documentation.popup")

@ApiStatus.Internal
val DOCUMENTATION_FONT_SIZE: DataKey<FontSizeModel<FontSize>> = DataKey.create("documentation.font.size")

@ApiStatus.Internal
const val PRIMARY_GROUP_ID: String = "Documentation.PrimaryGroup"
@ApiStatus.Internal
const val TOGGLE_SHOW_IN_POPUP_ACTION_ID: String = "Documentation.ToggleShowInPopup"
@ApiStatus.Internal
const val TOGGLE_AUTO_SHOW_ACTION_ID: String = "Documentation.ToggleAutoShow"
@ApiStatus.Internal
const val TOGGLE_AUTO_UPDATE_ACTION_ID: String = "Documentation.ToggleAutoUpdate"
@ApiStatus.Internal
const val NAVIGATION_GROUP_ID: String = "Documentation.Navigation"
@ApiStatus.Internal
const val EDIT_SOURCE_ACTION_ID: String = "Documentation.EditSource"

@ApiStatus.Internal
fun primaryActions(): List<AnAction> = groupActions(PRIMARY_GROUP_ID)
internal fun navigationActions(): List<AnAction> = groupActions("Documentation.Navigation")
private fun groupActions(groupId: String) = listOf(*requireNotNull(ActionUtil.getActionGroup(groupId)).run {
  (this as? DefaultActionGroup)?.getChildren(ActionManager.getInstance()) ?: getChildren(null)
})

@ApiStatus.Internal
fun backForwardActions(): List<AnAction> = listOf(
  ActionUtil.wrap("Documentation.Back").apply {
    shortcutSet = CustomShortcutSet(
      KeyboardShortcut.fromString(if (ScreenReader.isActive()) "alt LEFT" else "LEFT"),
      KeymapUtil.parseMouseShortcut("button4"),
    )
  },
  ActionUtil.wrap("Documentation.Forward").apply {
    shortcutSet = CustomShortcutSet(
      KeyboardShortcut.fromString(if (ScreenReader.isActive()) "alt RIGHT" else "RIGHT"),
      KeymapUtil.parseMouseShortcut("button5"),
    )
  },
)

class DocumentationTargetsDataRule : UiDataRule {
  override fun uiDataSnapshot(sink: DataSink, snapshot: DataSnapshot) {
    sink.lazyValue(DOCUMENTATION_TARGETS) { provider ->
      ContainerUtil.nullize(documentationTargetsInner(provider))
    }
  }
}

private fun documentationTargetsInner(dataProvider: DataMap): List<DocumentationTarget> {
  val project = dataProvider[CommonDataKeys.PROJECT] ?: return emptyList()
  val editor = dataProvider[CommonDataKeys.EDITOR]
  if (editor != null) {
    val editorTargets = targetsFromEditor(project, editor, editor.caretModel.offset)
    if (editorTargets != null) {
      return editorTargets
    }
  }
  val symbols = dataProvider[CommonDataKeys.SYMBOLS]
  if (!symbols.isNullOrEmpty()) {
    val symbolTargets = symbolDocumentationTargets(project, symbols)
    if (symbolTargets.isNotEmpty()) {
      return symbolTargets
    }
  }
  val targetElement = dataProvider[CommonDataKeys.PSI_ELEMENT]
  if (targetElement != null) {
    return psiDocumentationTargets(targetElement, null)
  }
  return emptyList()
}

@ApiStatus.Internal
fun targetsFromEditor(
  project: Project,
  editor: Editor,
  offset: Int,
): List<DocumentationTarget>? {
  val file = PsiUtilBase.getPsiFileInEditor(editor, project)
             ?: return null

  val ideTargetProvider = IdeDocumentationTargetProvider.getInstance(project)
  val lookup = LookupManager.getActiveLookup(editor)
  if (lookup != null) {
    val lookupElement = lookup.currentItem
                        ?: return null
    return ideTargetProvider.documentationTargets(editor, file, lookupElement)
  }
  return ContainerUtil.nullize(ideTargetProvider.documentationTargets(editor, file, offset))
}

internal fun documentationHistory(dc: DataContext): DocumentationHistory? {
  return documentationBrowser(dc)?.history
}

internal fun documentationBrowser(dc: DataContext): DocumentationBrowser? {
  return dc.getData(DOCUMENTATION_BROWSER) as? DocumentationBrowser
}
