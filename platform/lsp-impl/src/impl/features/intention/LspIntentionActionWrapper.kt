package com.intellij.platform.lsp.impl.features.intention

import com.intellij.codeInsight.intention.CustomizableIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.injected.editor.EditorWindow
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.customization.LspIntentionAction
import com.intellij.platform.lsp.impl.features.quickFix.LspIntentionActionWrapperBase
import com.intellij.psi.PsiFile

/**
 * One code action of an LSP server in the Intention popup. [LspIntentionMenuContributor] creates one wrapper for each code action.
 * The [index] is the position of the code action in the list of [LspIntentionActionService].
 */
internal class LspIntentionActionWrapper(
  private val lspIntentionAction: LspIntentionAction,
  index: Int,
) : LspIntentionActionWrapperBase(index), CustomizableIntentionAction {
  override fun getFamilyName(): String = LspBundle.message("intention.family.name")

  /** The Intention popup shows no submenu for an LSP intention, as for an LSP quick fix. */
  override fun isShowSubmenu(): Boolean = false

  override fun getText(): String = lspIntentionAction.text

  override fun isAvailable(project: Project, editor: Editor, psiFile: PsiFile): Boolean {
    if (editor is EditorWindow) return false
    return lspIntentionAction.isAvailable(project, editor, psiFile)
  }

  override fun generatePreview(project: Project, editor: Editor, psiFile: PsiFile): IntentionPreviewInfo =
    lspIntentionAction.generatePreview(project, editor, psiFile)

  override fun invoke(project: Project, editor: Editor, psiFile: PsiFile) {
    lspIntentionAction.invoke(project, editor, psiFile)
  }
}

/**
 * The entry of the LSP intentions in Settings | Editor | Intentions. The platform never shows this intention.
 * [LspIntentionMenuContributor] adds the LSP intentions to the Intention popup while this entry is on.
 */
internal class LspIntentionSettingsEntry : IntentionAction, DumbAware {
  override fun getFamilyName(): String = LspBundle.message("intention.family.name")

  override fun getText(): String = familyName

  override fun isAvailable(project: Project, editor: Editor, psiFile: PsiFile): Boolean = false

  override fun invoke(project: Project, editor: Editor, psiFile: PsiFile) {}

  override fun startInWriteAction(): Boolean = false
}
