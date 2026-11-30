// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend.actions;

import com.intellij.ide.ui.NavBarLocation;
import com.intellij.ide.ui.UISettings;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PopupAction;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.platform.navbar.frontend.WorkspaceNavBarService;
import org.jetbrains.annotations.NotNull;

import static com.intellij.platform.navbar.frontend.NavBarFrontendBundle.messagePointer;
import static com.intellij.platform.navbar.frontend.UiSettingsKt.isNavbarShown;

/**
 * @author Konstantin Bulenkov
 */
final class ShowNavBarAction extends AnAction implements DumbAware, PopupAction, ActionRemoteBehaviorSpecification.Frontend {
  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    final DataContext context = e.getDataContext();
    final Project project = CommonDataKeys.PROJECT.getData(context);
    if (project == null) {
      return;
    }
    showNavBar(e, project);
  }

  private static void showNavBar(@NotNull AnActionEvent e, @NotNull Project project) {
    UISettings uiSettings = UISettings.getInstance();
    if (isNavbarShown(uiSettings)
        && (uiSettings.getShowStatusBar() || uiSettings.getNavBarLocation() != NavBarLocation.BOTTOM)) {
      SelectInNavBarTarget.selectInNavBar(true);
    }
    else {
      WorkspaceNavBarService.getInstance(project).showFloatingNavbar(e.getDataContext(), project);
    }
  }

  @Override
  public void update(final @NotNull AnActionEvent e) {
    final boolean enabled = e.getData(CommonDataKeys.PROJECT) != null;
    e.getPresentation().setEnabled(enabled);

    // see RIDER-15982
    if (!ActionPlaces.isMainMenuOrActionSearch(e.getPlace())) {
      e.getPresentation().setText(messagePointer("action.ShowNavBar.ShortText"));
    }
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }
}