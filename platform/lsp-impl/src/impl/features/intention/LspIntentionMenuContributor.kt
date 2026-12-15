// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.features.intention

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.IntentionMenuContributor
import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass
import com.intellij.codeInsight.intention.IntentionManager
import com.intellij.codeInsight.intention.impl.config.IntentionActionWrapper
import com.intellij.injected.editor.EditorWindow
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiFile

/**
 * Adds the code actions of the LSP servers to the Intention popup, one [LspIntentionActionWrapper] for each code action.
 * A quick fix does not come from here. Its diagnostic holds it, see [com.intellij.platform.lsp.impl.features.quickFix.LspQuickFixSet].
 */
internal class LspIntentionMenuContributor : IntentionMenuContributor, DumbAware {
  override fun collectActions(
    hostEditor: Editor,
    hostFile: PsiFile,
    intentions: ShowIntentionsPass.IntentionsInfo,
    passIdToShowIntentionsFor: Int,
    offset: Int,
  ) {
    val project = hostFile.project
    if (project.isDefault || hostEditor is EditorWindow) return
    if (!isSettingsEntryOn(hostFile)) return

    val lspIntentionActions = LspIntentionActionService.getInstance(project).getIntentionActions(hostEditor)
    for ((index, lspIntentionAction) in lspIntentionActions.withIndex()) {
      val wrapper = LspIntentionActionWrapper(lspIntentionAction, index)
      if (wrapper.isAvailable(project, hostEditor, hostFile)) {
        intentions.intentionsToShow.add(HighlightInfo.IntentionActionDescriptor(wrapper, emptyList(), null, null, null, null, null, null))
      }
    }
  }

  /**
   * The platform lists [LspIntentionSettingsEntry] only while the user keeps it on in Settings | Editor | Intentions.
   * The lookup takes the languages of [hostFile], as the intention pass of the platform does.
   */
  private fun isSettingsEntryOn(hostFile: PsiFile): Boolean {
    val entryClassName = LspIntentionSettingsEntry::class.java.name
    val languageIds = hostFile.viewProvider.languages.map { it.id }
    return IntentionManager.getInstance().getAvailableIntentions(languageIds).any {
      it is IntentionActionWrapper && it.implementationClassName == entryClassName
    }
  }
}
