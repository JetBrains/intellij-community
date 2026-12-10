// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.jvm.actions

import com.intellij.codeInsight.daemon.QuickFixBundle.message
import com.intellij.codeInsight.intention.impl.IntentionActionGroup
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PsiClassRenderingInfo
import com.intellij.ide.util.PsiElementRenderingInfo
import com.intellij.lang.Language
import com.intellij.modcommand.ActionContext
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiFile
import com.intellij.psi.search.PsiElementProcessor
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants

public open class JvmClassIntentionActionGroup(
  actions: List<JvmGroupIntentionAction>,
  private val actionGroup: JvmActionGroup,
  private val callSiteLanguage: Language
) : IntentionActionGroup<JvmGroupIntentionAction>(actions) {

  override fun getFamilyName(): String = message("create.member.from.usage.family")

  override fun getGroupText(actions: List<JvmGroupIntentionAction>): String {
    actions.mapTo(HashSet()) { it.groupDisplayText }.singleOrNull()?.let {
      // All actions have the same group text
      // => use it.
      return it
    }

    actions.find { it.target.sourceElement?.language == callSiteLanguage }?.let {
      // There is an action with the same target language as the call site language
      // => its group text is in our language terms
      // => use its group text.
      return it.groupDisplayText
    }

    // At this point, all actions came from foreign languages, and they have different group texts.
    // We don't know how to name them, so we fall back to default text.
    // We pass some data, so the group can, for example, make use of the element name.
    val renderData = actions.asSequence().mapNotNull { it.renderData }.firstOrNull()
    return actionGroup.getDisplayText(renderData)
  }

  override fun chooseAction(project: Project,
                            editor: Editor,
                            file: PsiFile,
                            actions: List<JvmGroupIntentionAction>,
                            invokeAction: (JvmGroupIntentionAction) -> Unit) {
    val actionsByTarget = actionsByTargetClass(actions)
    if (actionsByTarget != null) {
      chooseTargetClass(editor, actionsByTarget, invokeAction)
    }
    else {
      createActionPopup(project, editor, file, actions, invokeAction).showInBestPositionFor(editor)
    }
  }

  /**
   * Returns the action of each target class.
   * Returns `null` when two actions have the same target, or when a target is not a [PsiClass].
   */
  private fun actionsByTargetClass(actions: List<JvmGroupIntentionAction>): Map<PsiClass, JvmGroupIntentionAction>? {
    val result = LinkedHashMap<PsiClass, JvmGroupIntentionAction>()
    for (action in actions) {
      val targetClass = action.target as? PsiClass ?: return null
      if (result.put(targetClass, action) != null) return null
    }
    return result
  }

  /**
   * Shows a popup with the target classes, and invokes the action of the chosen class.
   */
  private fun chooseTargetClass(editor: Editor,
                                actionsByTarget: Map<PsiClass, JvmGroupIntentionAction>,
                                invokeAction: (JvmGroupIntentionAction) -> Unit) {
    PsiTargetNavigator(actionsByTarget.keys.toList())
      .presentationProvider { PsiElementRenderingInfo.targetPresentation(it, PsiClassRenderingInfo.INSTANCE) }
      .builderConsumer { it.setSelectionMode(ListSelectionModel.SINGLE_SELECTION) }
      .navigate(editor, message("target.class.chooser.title"), PsiElementProcessor { targetClass ->
        actionsByTarget[targetClass]?.let { action ->
          WriteIntentReadAction.run {
            invokeAction(action)
          }
        }
        false
      })
  }

  private fun createActionPopup(project: Project,
                                editor: Editor,
                                psiFile: PsiFile,
                                actions: List<JvmGroupIntentionAction>,
                                invokeAction: (JvmGroupIntentionAction) -> Unit): ListPopup {
    val step = object : BaseListPopupStep<JvmGroupIntentionAction>(message("target.class.chooser.title"), actions) {
      override fun onChosen(selectedValue: JvmGroupIntentionAction, finalChoice: Boolean): PopupStep<*>? {
        invokeAction(selectedValue)
        return null
      }
    }

    return JBPopupFactory.getInstance().createListPopup(project, step) {
      ListCellRenderer<JvmGroupIntentionAction>(fun(_: JList<out JvmGroupIntentionAction>, value: JvmGroupIntentionAction, _: Int, _: Boolean, _: Boolean): Component {
        val icon = value.asModCommandAction()?.getPresentation(ActionContext.from(editor, psiFile))?.icon ?: AllIcons.Actions.QuickfixBulb
        return JLabel(value.text, icon, SwingConstants.LEFT)
      })
    }
  }
}
