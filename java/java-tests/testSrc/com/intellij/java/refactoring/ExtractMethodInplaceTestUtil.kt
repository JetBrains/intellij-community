// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.impl.TemplateState
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.refactoring.extractMethod.newImpl.ExtractMethodHelper
import com.intellij.util.ui.UIUtil

object ExtractMethodInplaceTestUtil {
  fun nextTemplateVariable(templateState: TemplateState?): Boolean {
    if (templateState == null) return false
    val previousRange = templateState.currentVariableRange
    LookupManager.getActiveLookup(templateState.editor)?.hideLookup(true)
    val dataContext = DataManager.getInstance().getDataContext(templateState.editor.component)
    val event = AnActionEvent.createFromDataContext(ActionPlaces.UNKNOWN, Presentation(), dataContext)
    ActionManager.getInstance().getAction(IdeActions.ACTION_EDITOR_NEXT_TEMPLATE_VARIABLE).actionPerformed(event)
    UIUtil.dispatchAllInvocationEvents()
    return templateState.isFinished || templateState.currentVariableRange != previousRange
  }

  fun renameTemplate(templateState: TemplateState?, name: String) {
    if (templateState == null) return
    WriteCommandAction.runWriteCommandAction(templateState.project) {
      ExtractMethodHelper.renameTemplate(templateState, name)
    }
  }
}
