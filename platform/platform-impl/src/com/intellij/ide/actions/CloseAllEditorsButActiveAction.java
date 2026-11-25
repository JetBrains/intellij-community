// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileEditor.impl.EditorComposite;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose;
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ApiStatus.Internal
public class CloseAllEditorsButActiveAction extends AnAction implements DumbAware, ActionRemoteBehaviorSpecification.Frontend {
  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    Project project = e.getData(CommonDataKeys.PROJECT);
    if (project == null) return;
    FileEditorManagerEx fileEditorManager = FileEditorManagerEx.getInstanceEx(project);
    WorkspaceFileEditorManager workspaceManager = WorkspaceFileEditorManager.getInstance(project);
    EditorWindow window = e.getData(EditorWindow.DATA_KEY);
    if (window == null) {
      window = workspaceManager.getCurrentWindow();
    }
    if (window != null) {
      VirtualFile selectedFile = e.getData(CommonDataKeys.VIRTUAL_FILE);
      if (selectedFile == null || !window.getFileList().contains(selectedFile)) {
        selectedFile = window.getSelectedFile();
      }
      closeAllExcept(window, selectedFile);
      return;
    }
    VirtualFile selectedFile = fileEditorManager.getSelectedFiles()[0];
    Collection<VirtualFile> siblings = fileEditorManager.getSiblings(selectedFile);
    Map<EditorWindow, List<EditorComposite>> compositesToClose = new LinkedHashMap<>();
    for (EditorWindow editorWindow : workspaceManager.getWindows()) {
      compositesToClose.put(editorWindow, ContainerUtil.filter(
        editorWindow.getAllComposites(),
        it -> it.project == project && !Comparing.equal(selectedFile, it.getFile()) && siblings.contains(it.getFile())
      ));
    }
    CloseAllEditorsAction.closeTabs(compositesToClose);
  }

  static void closeAllExcept(@NotNull EditorWindow window, VirtualFile selectedFile) {
    List<EditorComposite> composites = new ArrayList<>();
    for (VirtualFile file : window.getFileList()) {
      if (!Comparing.equal(file, selectedFile) && !window.isFilePinned(file)) {
        EditorComposite composite = window.getComposite(file);
        if (composite != null) {
          composites.add(composite);
        }
      }
    }
    window.closeTabs(composites, EditorClosePurpose.USER);
  }

  @Override
  public void update(@NotNull AnActionEvent event) {
    Presentation presentation = event.getPresentation();
    Project project = event.getData(CommonDataKeys.PROJECT);
    if (project == null) {
      presentation.setEnabled(false);
      return;
    }

    FileEditorManagerEx fileEditorManager = FileEditorManagerEx.getInstanceEx(project);
    VirtualFile selectedFile;
    EditorWindow window = event.getData(EditorWindow.DATA_KEY);
    if (window == null) {
      window = WorkspaceFileEditorManager.getInstance(project).getCurrentWindow();
    }
    if (window != null) {
      presentation.setEnabled(window.getFileList().size() > 1);
      return;
    }
    else {
      if (fileEditorManager.getSelectedFiles().length == 0) {
        presentation.setEnabled(false);
        return;
      }
      selectedFile = fileEditorManager.getSelectedFiles()[0];
    }
    presentation.setEnabled(!ApplicationManager.getApplication().isUnitTestMode()
                            && fileEditorManager.getSiblings(selectedFile).size() > 1);
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }
}
