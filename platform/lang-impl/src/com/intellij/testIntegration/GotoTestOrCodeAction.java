// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.testIntegration;

import com.intellij.codeInsight.CodeInsightActionHandler;
import com.intellij.codeInsight.actions.BaseCodeInsightAction;
import com.intellij.idea.ActionsBundle;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiUtilBase;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Go to Test or Go to Test Subject. The action is dumb aware when a {@link TestFinder} is dumb aware. While the project is dumb, it asks
 * only the dumb-aware finders, see {@link TestFinderHelper}.
 */
public class GotoTestOrCodeAction extends BaseCodeInsightAction {
  @Override
  protected @NotNull CodeInsightActionHandler getHandler(){
    return new GotoTestOrCodeHandler();
  }

  @Override
  public boolean isDumbAware() {
    return super.isDumbAware() || TestFinderHelper.hasDumbAwareFinders();
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    final Presentation presentation = e.getPresentation();
    presentation.setEnabledAndVisible(false);

    Project project = e.getProject();
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    if (editor == null || project == null) return;
    // while dumb, the action system guards an action that is not dumb aware and shows its warning, so its update asks all finders
    List<TestFinder> finders = isDumbAware() ? TestFinderHelper.getFinders(project) : TestFinderHelper.getFinders();
    if (finders.isEmpty()) return;

    PsiFile psiFile = PsiUtilBase.getPsiFileInEditor(editor, project);
    if (psiFile == null) return;

    PsiElement element = GotoTestOrCodeHandler.getSelectedElement(editor, psiFile);

    if (TestFinderHelper.findSourceElement(element, finders) == null) return;

    presentation.setEnabledAndVisible(true);
    boolean useShortName = e.isFromMainMenu() || e.isFromContextMenu();
    if (TestFinderHelper.isTest(element, finders)) {
      presentation.setText(useShortName ? ActionsBundle.messagePointer("action.GotoTestSubject.MainMenu.text") : ActionsBundle.messagePointer("action.GotoTestSubject.text"));
      presentation.setDescription(ActionsBundle.messagePointer("action.GotoTestSubject.description"));
    } else {
      presentation.setText(useShortName ? ActionsBundle.messagePointer("action.GotoTest.MainMenu.text") : ActionsBundle.messagePointer("action.GotoTest.text"));
      presentation.setDescription(ActionsBundle.messagePointer("action.GotoTest.description"));
    }
  }
}
