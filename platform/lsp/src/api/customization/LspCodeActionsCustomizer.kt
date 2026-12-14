// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspServer
import com.intellij.psi.PsiFile
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.jetbrains.annotations.ApiStatus

sealed class LspCodeActionsCustomizer

/**
 * Handles [CodeAction](https://microsoft.github.io/language-server-protocol/specification#codeAction) objects received from the LSP server.
 */
open class LspCodeActionsSupport : LspCodeActionsCustomizer() {

  /**
   * Whether the IDE should send
   * [textDocument/codeAction](https://microsoft.github.io/language-server-protocol/specification/#textDocument_codeAction)
   * requests to the LSP server to receive quick fixes for a specific [Diagnostic] (see [CodeAction.diagnostics]).
   */
  @Deprecated("Override or call shouldAskServerForQuickFixes(file) instead")
  open val quickFixesSupport: Boolean = true

  /**
   * Whether the IDE asks the server for quick fixes in [file].
   * Returns [quickFixesSupport] by default.
   */
  open fun shouldAskServerForQuickFixes(file: VirtualFile): Boolean =
    @Suppress("DEPRECATION")
    quickFixesSupport

  /**
   * Creates quick fix for the specific [CodeAction].
   * Implementations may return `null` if they don't want to provide a quick fix for this [codeAction].
   *
   * @param codeAction result of the
   * [textDocument/codeAction](https://microsoft.github.io/language-server-protocol/specification/#textDocument_codeAction) request to the
   * LSP server.
   * The request asked for quick fixes for a specific [Diagnostic] (see [CodeAction.diagnostics]).
   */
  open fun createQuickFix(lspClient: LspClient, codeAction: CodeAction): LspIntentionAction? =
    @Suppress("DEPRECATION")
    createQuickFix(lspClient as LspServer, codeAction)

  /**
   * Creates the quick fixes of one [Diagnostic] from all the [codeActions] that the server answered for it, in the order of the popup.
   * The default implementation calls [createQuickFix] for each action.
   * Override it to make one quick fix from several actions,
   * for example to show some actions in the submenu of another one (see [com.intellij.codeInsight.intention.IntentionActionWithOptions]).
   * The IDE uses the first few quick fixes only.
   */
  @ApiStatus.Experimental
  open fun createQuickFixes(lspClient: LspClient, codeActions: List<CodeAction>): List<LspIntentionAction> =
    codeActions.mapNotNull { createQuickFix(lspClient, it) }

  @Deprecated(
    "Override or call createQuickFix(lspClient, codeAction) — the LspClient overload",
    ReplaceWith("createQuickFix(lspServer as LspClient, codeAction)", "com.intellij.platform.lsp.api.LspClient"),
  )
  @Suppress("DEPRECATION")
  open fun createQuickFix(lspServer: LspServer, codeAction: CodeAction): LspIntentionAction? =
    LspIntentionAction(lspServer, codeAction)

  /**
   * Whether the IDE should send
   * [textDocument/codeAction](https://microsoft.github.io/language-server-protocol/specification/#textDocument_codeAction)
   * requests to the LSP server to receive code edit suggestions based on the current text selection and caret position,
   * but not related to a specific [Diagnostic].
   *
   * See [Intention actions](https://www.jetbrains.com/help/idea/intention-actions.html).
   */
  @Deprecated("Override or call shouldAskServerForIntentionActions(file) instead")
  open val intentionActionsSupport: Boolean = true

  /**
   * Whether the IDE asks the server for intention actions in [file].
   * Returns [intentionActionsSupport] by default.
   */
  open fun shouldAskServerForIntentionActions(file: VirtualFile): Boolean =
    @Suppress("DEPRECATION")
    intentionActionsSupport

  /**
   * Creates an [Intention action](https://www.jetbrains.com/help/idea/intention-actions.html) for the specific [CodeAction].
   * Implementations may return `null` if they don't want to show an Intention action for this [codeAction].
   *
   * @param codeAction result of the
   * [textDocument/codeAction](https://microsoft.github.io/language-server-protocol/specification/#textDocument_codeAction) request to the
   * LSP server.
   * The request asked for code edit suggestions based on the current text selection and caret position,
   * but not related to a specific [Diagnostic].
   */
  open fun createIntentionAction(lspClient: LspClient, codeAction: CodeAction): LspIntentionAction? =
    @Suppress("DEPRECATION")
    createIntentionAction(lspClient as LspServer, codeAction)

  /**
   * Whether the Intention popup shows [codeAction].
   * The IDE asks this only for the code edit suggestions at the caret, which it requests without a kind filter,
   * and it calls [createIntentionAction] only for an action that this function accepts.
   * Return `false` for an action that the IDE offers in another place, for example in the Refactor menu or in the Generate popup.
   * The refactoring shortcuts and [LspCodeActionRunner] request the code actions of a kind, and they do not call this function.
   */
  @ApiStatus.Experimental
  open fun showInIntentionPopup(lspClient: LspClient, codeAction: CodeAction): Boolean = true

  @Deprecated(
    "Override or call createIntentionAction(lspClient, codeAction) — the LspClient overload",
    ReplaceWith("createIntentionAction(lspServer as LspClient, codeAction)", "com.intellij.platform.lsp.api.LspClient"),
  )
  @Suppress("DEPRECATION")
  open fun createIntentionAction(lspServer: LspServer, codeAction: CodeAction): LspIntentionAction? =
    LspIntentionAction(lspServer, codeAction)

  /**
   * Whether the IDE routes the Inline refactoring to the LSP server.
   * The IDE requests the code actions of the `refactor.inline` kind at the caret or the selection and applies the chosen one.
   * The server capabilities gate the request per client, [shouldRunRefactoring] gates it per file.
   */
  open val inlineRefactoringSupport: Boolean = true

  /**
   * Whether the IDE routes the Extract refactorings to the LSP server:
   * Introduce Variable, Introduce Field, Introduce Constant, and Extract Method.
   * The IDE requests the code actions of the `refactor.extract.*` kinds at the selection and applies the chosen one.
   * The server capabilities gate the request per client, [shouldRunRefactoring] gates it per file.
   */
  open val extractRefactoringSupport: Boolean = true

  /**
   * True when the server serves the Inline and Extract refactorings in [psiFile].
   * A plain text or TextMate file has no PSI structure, so no language refactoring handler serves it.
   * A plugin can override this for another file type.
   */
  open fun shouldRunRefactoring(psiFile: PsiFile): Boolean =
    psiFile.language.id.let { it == "TEXT" || it == "textmate" }
}

object LspCodeActionsDisabled : LspCodeActionsCustomizer()
