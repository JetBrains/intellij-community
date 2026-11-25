// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.ide.IdeBundle;
import com.intellij.idea.ActionsBundle;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileEditor.impl.EditorComposite;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose;
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ApiStatus.Internal
public class CloseAllEditorsAction extends AnAction implements DumbAware, ActionRemoteBehaviorSpecification.Frontend {
  @Override
  public void actionPerformed(final @NotNull AnActionEvent e) {
    final Project project = e.getData(CommonDataKeys.PROJECT);
    if (project == null) {
      return;
    }
    CommandProcessor commandProcessor = CommandProcessor.getInstance();
    commandProcessor.executeCommand(
      project, () -> {
        FileEditorManagerEx fileEditorManager = FileEditorManagerEx.getInstanceEx(project);
        WorkspaceFileEditorManager workspaceManager = WorkspaceFileEditorManager.getInstance(project);
        EditorWindow window = e.getData(EditorWindow.DATA_KEY);
        Map<EditorWindow, List<EditorComposite>> compositesToClose = new LinkedHashMap<>();
        if (window != null) {
          compositesToClose.put(window, window.getAllComposites());
        }
        else {
          VirtualFile selectedFile = fileEditorManager.getSelectedFiles()[0];
          Collection<VirtualFile> siblings = fileEditorManager.getSiblings(selectedFile);
          for (EditorWindow editorWindow : workspaceManager.getWindows()) {
            compositesToClose.put(editorWindow, ContainerUtil.filter(editorWindow.getAllComposites(), it -> siblings.contains(it.getFile())));
          }
        }
        closeTabs(compositesToClose);
      }, IdeBundle.message("command.close.all.editors"), null
    );
  }

  /** One pre-close check for the tabs of all windows. Then each window closes its closable tabs. */
  static void closeTabs(@NotNull Map<EditorWindow, List<EditorComposite>> compositesToClose) {
    List<EditorComposite> tabs = new ArrayList<>();
    for (List<EditorComposite> composites : compositesToClose.values()) {
      tabs.addAll(composites);
    }
    Set<EditorComposite> closableTabs = new HashSet<>(EditorWindow.closableTabs(tabs));
    for (Map.Entry<EditorWindow, List<EditorComposite>> entry : compositesToClose.entrySet()) {
      List<EditorComposite> closable = ContainerUtil.filter(entry.getValue(), closableTabs::contains);
      if (!closable.isEmpty()) {
        entry.getKey().closeTabs(closable, EditorClosePurpose.PROGRAM);
      }
    }
  }

  @Override
  public void update(@NotNull AnActionEvent event){
    Presentation presentation = event.getPresentation();
    final EditorWindow editorWindow = event.getData(EditorWindow.DATA_KEY);
    if (editorWindow != null && editorWindow.inSplitter()) {
      presentation.setText(IdeBundle.messagePointer("action.close.all.editors.in.tab.group"));
    }
    else {
      presentation.setText(ActionsBundle.messagePointer("action.CloseAllEditors.text"));
    }
    Project project = event.getData(CommonDataKeys.PROJECT);
    if (project == null) {
      presentation.setEnabled(false);
      return;
    }
    presentation.setEnabled(FileEditorManager.getInstance(project).getSelectedFiles().length > 0);
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }
}
