// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerKeys;
import com.intellij.openapi.fileEditor.impl.EditorComposite;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl;
import com.intellij.openapi.fileEditor.impl.FileEditorSplitCopy;
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * @author Konstantin Bulenkov
 */
public abstract class SplitAction extends AnAction implements DumbAware, ActionRemoteBehaviorSpecification.Frontend {
  public static final Key<Boolean> FORBID_TAB_SPLIT = FileEditorManagerKeys.FORBID_TAB_SPLIT;

  private final int orientation;
  private final boolean closeSource;

  protected SplitAction(int orientation) {
    this(orientation, false);
  }

  protected SplitAction(int orientation, boolean closeSource) {
    this.orientation = orientation;
    this.closeSource = closeSource;
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent event) {
    EditorWindow window = event.getData(EditorWindow.DATA_KEY);
    if (window == null) {
      return;
    }

    VirtualFile file = window.getContextFile();
    // the close of the source tab changes the selection, so read the project of the tab before it
    Project project = projectOfContextTab(window);
    if (!closeSource && file != null && FileEditorManagerImpl.forbidSplitFor(file)) {
      if (project != null) {
        FileEditorSplitCopy.open(project, file, copy -> window.split(orientation, true, copy, true, true, false, project));
      }
      return;
    }

    if (closeSource && file != null) {
      Boolean previousClosingToReopen = file.getUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN);
      file.putUserData(EditorWindow.DRAG_START_PINNED_KEY,  window.isFilePinned(file));

      try {
        EditorComposite composite = window.getContextComposite();
        if (composite != null) {
          window.closeTabs(List.of(composite), EditorClosePurpose.REOPEN, true, false);
        }
      }
      finally {
        file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, previousClosingToReopen);
      }
    }

    window.split(orientation, true, file, true, true, false, project);
  }

  @Override
  public void update(@NotNull AnActionEvent event) {
    EditorWindow window = event.getData(EditorWindow.DATA_KEY);
    VirtualFile selectedFile = window == null ? null : window.getContextFile();

    boolean enabled = isEnabled(selectedFile, window);
    event.getPresentation().setEnabledAndVisible(enabled);
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }

  private boolean isEnabled(@Nullable VirtualFile file, @Nullable EditorWindow window) {
    if (file == null || window == null) {
      return false;
    }
    if (!closeSource) {
      Project project = projectOfContextTab(window);
      if (project == null || !FileEditorManagerImpl.canOpenInSplit(FileEditorManager.getInstance(project), file, /* allowSplitCopy = */ true)) {
        return false;
      }
    }
    int minimum = closeSource ? 2 : 1;
    return window.getTabCount() >= minimum;
  }

  /** The project of the tab in the context of {@code window}. A window of a workspace holds the tabs of several projects. */
  private static @Nullable Project projectOfContextTab(@NotNull EditorWindow window) {
    EditorComposite composite = window.getContextComposite();
    return composite == null ? null : composite.project;
  }
}
