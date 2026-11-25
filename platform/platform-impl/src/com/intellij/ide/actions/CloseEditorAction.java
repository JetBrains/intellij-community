
// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.fileEditor.impl.EditorComposite;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose;
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

@ApiStatus.Internal
public final class CloseEditorAction extends AnAction implements DumbAware, ActionRemoteBehaviorSpecification.Frontend {
  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    final Project project = e.getData(CommonDataKeys.PROJECT);

    EditorWindow window = e.getData(EditorWindow.DATA_KEY);
    EditorComposite composite = null;
    if (window == null) {
      window = WorkspaceFileEditorManager.getInstance(project).getCurrentWindow();
      if (window != null) {
        composite = window.getContextComposite();
      }
    }
    else {
      VirtualFile file = e.getData(CommonDataKeys.VIRTUAL_FILE);
      if (file != null) {
        composite = findComposite(window, project, file);
      }
    }
    if (composite != null) {
      window.closeTabs(List.of(composite), EditorClosePurpose.USER);
    }
  }

  /** The tab in the context of {@code window} when it shows {@code file}, else the tab of {@code file} of {@code project}. */
  private static @Nullable EditorComposite findComposite(@NotNull EditorWindow window, @Nullable Project project, @NotNull VirtualFile file) {
    EditorComposite composite = window.getContextComposite();
    if (composite != null && file.equals(composite.getFile())) {
      return composite;
    }
    return project == null ? null : window.getComposite(project, file);
  }

  @Override
  public void update(final @NotNull AnActionEvent event){
    final Presentation presentation = event.getPresentation();
    final Project project = event.getData(CommonDataKeys.PROJECT);
    if (project == null) {
      presentation.setEnabled(false);
      return;
    }
    EditorWindow window = event.getData(EditorWindow.DATA_KEY);
    if (window == null) {
      window = WorkspaceFileEditorManager.getInstance(project).getCurrentWindow();
    }
    presentation.setEnabled(window != null && window.getTabCount() > 0);
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }
}
