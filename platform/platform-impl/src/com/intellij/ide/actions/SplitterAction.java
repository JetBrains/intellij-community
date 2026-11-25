// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

@ApiStatus.Internal
public abstract class SplitterAction extends DumbAwareAction implements ActionRemoteBehaviorSpecification.Frontend {
  abstract void actionPerformed(@NotNull EditorWindow window);

  @Override
  public void actionPerformed(@NotNull AnActionEvent event) {
    EditorWindow window = event.getData(EditorWindow.DATA_KEY);
    if (window != null) actionPerformed(window);
  }

  @Override
  public void update(@NotNull AnActionEvent event) {
    Presentation presentation = event.getPresentation();
    presentation.setEnabled(isEnabled(event));
    presentation.setVisible(presentation.isEnabled() || !event.isFromContextMenu());
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }

  boolean isEnabled(@NotNull AnActionEvent event) {
    EditorWindow window = event.getData(EditorWindow.DATA_KEY);
    return window != null && window.inSplitter();
  }


  public abstract static class Goto extends SplitterAction {
    abstract EditorWindow getDestination(@NotNull EditorWindow window);

    @Override
    void actionPerformed(@NotNull EditorWindow window) {
      EditorWindow destination = getDestination(window);
      if (destination != null) destination.setAsCurrentWindow(true);
    }

    static final class Next extends Goto {
      @Override
      EditorWindow getDestination(@NotNull EditorWindow window) {
        return window.getOwner().getNextWindow(window);
      }
    }

    static final class Previous extends Goto {
      @Override
      EditorWindow getDestination(@NotNull EditorWindow window) {
        return window.getOwner().getPrevWindow(window);
      }
    }
  }

  static final class ChangeOrientation extends SplitterAction {
    @Override
    void actionPerformed(@NotNull EditorWindow window) {
      window.changeOrientation();
    }
  }

  static final class Unsplit extends SplitterAction {
    @Override
    void actionPerformed(@NotNull EditorWindow window) {
      window.unsplit(true);
    }
  }

  static final class UnsplitAll extends DumbAwareAction implements ActionRemoteBehaviorSpecification.Frontend {
    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
      EditorWindow window = getCurrentWindow(event);
      if (window != null) window.unsplitAll();
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
      EditorWindow window = getCurrentWindow(event);
      if (event.isFromContextMenu()) {
        event.getPresentation().setVisible(window != null && window.getOwner().getSplitCount() > 2);
      }
      else {
        event.getPresentation().setEnabled(window != null && window.inSplitter());
      }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
      return ActionUpdateThread.EDT;
    }

    private static WorkspaceFileEditorManager getManager(@NotNull AnActionEvent event) {
      Project project = event.getProject();
      return project == null ? null : WorkspaceFileEditorManager.getInstance(project);
    }

    private static EditorWindow getCurrentWindow(@NotNull AnActionEvent event) {
      WorkspaceFileEditorManager manager = getManager(event);
      return manager == null ? null : manager.getCurrentWindow();
    }
  }
}
