// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.command.undo;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsActions;
import com.intellij.openapi.util.Pair;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public abstract class UndoManager {
  public static final Key<Document> ORIGINAL_DOCUMENT = new Key<>("ORIGINAL_DOCUMENT");

  public static UndoManager getInstance(@NotNull Project project) {
    return project.isDefault() ? getGlobalInstance() : project.getService(UndoManager.class);
  }

  public static UndoManager getGlobalInstance() {
    return ApplicationManager.getApplication().getService(UndoManager.class);
  }

  public abstract void undoableActionPerformed(@NotNull UndoableAction action);

  public abstract void nonundoableActionPerformed(@NotNull DocumentReference ref, boolean isGlobal);

  public abstract boolean isUndoInProgress();

  public abstract boolean isRedoInProgress();

  public boolean isUndoOrRedoInProgress() {
    return isUndoInProgress() || isRedoInProgress();
  }

  @RequiresEdt
  public abstract void undo(@Nullable FileEditor editor);

  @RequiresEdt
  public abstract void redo(@Nullable FileEditor editor);

  @RequiresEdt
  public abstract boolean isUndoAvailable(@Nullable FileEditor editor);

  @RequiresEdt
  public abstract boolean isRedoAvailable(@Nullable FileEditor editor);

  public abstract @NotNull Pair<@NlsActions.ActionText String, @NlsActions.ActionDescription String> getUndoActionNameAndDescription(FileEditor editor);

  public abstract @NotNull Pair<@NlsActions.ActionText String, @NlsActions.ActionDescription String> getRedoActionNameAndDescription(FileEditor editor);

  /**
   * Returns the timestamp (in nanoseconds) of when the next action in the undo stack was performed.
   * (needed for IdeaVim)
   *
   * @param editor the file editor for which to get the undo timestamp
   * @return the timestamp in nanoseconds of the next available undo action
   */
  public abstract long getNextUndoNanoTime(@NotNull FileEditor editor);

  /**
   * Returns the timestamp (in nanoseconds) of when the next action in the redo stack was performed.
   * (needed for IdeaVim)
   *
   * @param editor the file editor for which to get the redo timestamp
   * @return the timestamp in nanoseconds of the next available redo action
   */
  public abstract long getNextRedoNanoTime(@NotNull FileEditor editor);

  /**
   * Returns the timestamp (in nanoseconds) of when the next global action in the undo stack was performed.
   * It is the action that {@link #undo(FileEditor)} takes back for no file editor.
   * The call does not change the undo stacks.
   *
   * @return the timestamp in nanoseconds, or {@code -1} when there is no such action or the manager keeps no such timestamp
   */
  @ApiStatus.Internal
  public long getNextGlobalUndoNanoTime() {
    return -1L;
  }

  /**
   * Returns the timestamp (in nanoseconds) of the undo that put the next global action in the redo stack.
   * It is the action that {@link #redo(FileEditor)} makes again for no file editor.
   * The global redo action with the largest timestamp is the action that was undone last.
   *
   * @return the timestamp in nanoseconds, or {@code -1} when there is no such action or the manager keeps no such timestamp
   */
  @ApiStatus.Internal
  public long getNextGlobalRedoUndoneNanoTime() {
    return -1L;
  }

  /**
   * Returns the timestamp (in nanoseconds) of the last command that discarded the global redo actions of this manager:
   * a command with a global action that is not transparent. An undo and a redo are no such command.
   * A caller that joins the redo actions of several managers compares it with {@link #getNextGlobalRedoUndoneNanoTime}.
   *
   * @return the timestamp in nanoseconds, or {@code -1} when there was no such command or the manager keeps no such timestamp
   */
  @ApiStatus.Internal
  public long getLastGlobalChangeNanoTime() {
    return -1L;
  }

  /**
   * Checks whether the next undo action requires user confirmation before execution.
   * (needed for IdeaVim)
   *
   * @param editor the file editor for which to check if the next undo action needs confirmation
   * @return true if the next undo action requires user confirmation, false otherwise
   */
  public abstract boolean isNextUndoAskConfirmation(@NotNull FileEditor editor);

  /**
   * Checks whether the next redo action requires user confirmation before execution.
   * (needed for IdeaVim)
   *
   * @param editor the file editor for which to check if the next redo action needs confirmation
   * @return true if the next redo action requires user confirmation, false otherwise
   */
  public abstract boolean isNextRedoAskConfirmation(@NotNull FileEditor editor);
}
