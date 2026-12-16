// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.completion.modcommand

import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModLaunchEditorAction
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcompletion.ModCompletionItem
import com.intellij.modcompletion.ModCompletionItemPresentation
import com.intellij.modcompletion.PsiUpdateCompletionItem
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiMethod
import com.intellij.util.ThreeState
import org.jetbrains.plugins.groovy.GroovyLanguage

/**
 * A method call: inserts the name and the parentheses after it.
 * The caret goes inside the parentheses unless the method and its overloads have no parameters,
 * as [org.jetbrains.plugins.groovy.lang.completion.GroovyInsertHandler] does in the classic completion.
 *
 * @param hasParameters whether the method or one of its overloads among the variants has parameters
 * @param presentation the name with the parameters, and the return type, see [GroovyReferenceItemProvider]
 * @param name the name to insert: the name of the method, or the name a static import gives it (`import static a.B.m as n`)
 */
internal class GroovyMethodCallCompletionItem(
  private val method: PsiMethod,
  private val hasParameters: ThreeState,
  private val presentation: ModCompletionItemPresentation,
  name: String = method.name,
) : PsiUpdateCompletionItem<PsiMethod>(name, method) {

  override fun presentation(): ModCompletionItemPresentation = presentation

  override fun isValid(): Boolean = method.isValid

  override fun update(actionContext: ActionContext, insertionContext: ModCompletionItem.InsertionContext, updater: ModPsiUpdater) {
    insertCallParentheses(updater, hasParameters)
  }
}

/**
 * Inserts the parentheses of a call at the caret, as the code style asks.
 * The caret goes inside them and the parameter info pops up unless [hasParameters] is [ThreeState.NO]; then the caret goes after them.
 * Nothing is inserted when the editor settings turn the parentheses off.
 */
internal fun insertCallParentheses(updater: ModPsiUpdater, hasParameters: ThreeState) {
  val editorSettings = EditorSettingsExternalizable.getInstance()
  // the language server has no editor settings
  if (editorSettings != null && !editorSettings.isInsertParenthesesAutomatically) return
  val closeParenthesis = CodeInsightSettings.getInstance().AUTOINSERT_PAIR_BRACKET
  val style = CodeStyle.getLanguageSettings(updater.psiFile, GroovyLanguage)
  val spaceWithin = when (hasParameters) {
    ThreeState.YES -> style.SPACE_WITHIN_METHOD_CALL_PARENTHESES
    ThreeState.UNSURE -> style.SPACE_WITHIN_EMPTY_METHOD_CALL_PARENTHESES
    ThreeState.NO -> false
  }
  val beforeCaret = (if (style.SPACE_BEFORE_METHOD_CALL_PARENTHESES) " " else "") + (if (spaceWithin) "( " else "(")
  val afterCaret = (if (spaceWithin) " " else "") + (if (closeParenthesis) ")" else "")

  val offset = updater.caretOffset
  updater.document.insertString(offset, beforeCaret + afterCaret)
  val end = offset + beforeCaret.length + afterCaret.length
  if (hasParameters == ThreeState.NO) {
    updater.moveCaretTo(end)
    return
  }
  val inside = offset + beforeCaret.length
  updater.moveCaretTo(inside)
  if (closeParenthesis) {
    updater.registerTabOut(TextRange.create(inside, inside), end)
  }
  updater.editorAction(ModLaunchEditorAction.ACTION_PARAMETER_INFO, true)
}
