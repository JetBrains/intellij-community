// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.docking;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.openapi.workspace.Workspace;
import com.intellij.openapi.workspace.ProjectWorkspacesKt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.awt.event.MouseEvent;
import java.util.Set;
import java.util.function.Predicate;

public abstract class DockManager {
  public abstract void register(@NotNull DockContainer container, @NotNull Disposable parentDisposable);

  public abstract void register(@NotNull String id, @NotNull DockContainerFactory factory, @NotNull Disposable parentDisposable);

  /**
   * The dock manager of the workspace of {@code project}.
   * <p>
   * Code that runs with no workspace, as in codeServer and in the analyzer, calls {@link #getInstanceOrNull(Project)}.
   * Code that has a workspace calls {@link #getInstance(Workspace)}.
   */
  @SuppressWarnings("UnstableApiUsage")
  public static @NotNull DockManager getInstance(@NotNull Project project) {
    return getInstance(ProjectWorkspacesKt.getWorkspace(project));
  }

  /**
   * The dock manager of the workspace of {@code project}.
   * {@code null} when the project has no workspace, as in codeServer and in the analyzer.
   */
  @ApiStatus.Internal
  @SuppressWarnings("UnstableApiUsage")
  public static @Nullable DockManager getInstanceOrNull(@NotNull Project project) {
    Workspace workspace = ProjectWorkspacesKt.getWorkspaceOrNull(project);
    return workspace == null ? null : getInstance(workspace);
  }

  /**
   * The dock manager of {@code workspace}. It is a service of the workspace.
   */
  @ApiStatus.Experimental
  public static @NotNull DockManager getInstance(@NotNull Workspace workspace) {
    return workspace.getService(DockManager.class);
  }

  @ApiStatus.Internal
  public abstract DragSession createDragSession(MouseEvent mouseEvent, @NotNull DockableContent<?> content);

  public abstract @NotNull Set<@NotNull DockContainer> getContainers();

  public abstract IdeFrame getIdeFrame(@NotNull DockContainer container);

  public abstract String getDimensionKeyForFocus(@NotNull String key);

  public abstract @Nullable DockContainer getContainerFor(@Nullable Component c, @NotNull Predicate<? super DockContainer> filter);
}
