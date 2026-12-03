// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor;

import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.EventListener;
import java.util.List;

/**
 * Listener for {@link FileEditorManager} events. All methods are invoked in EDT.
 */
public interface FileEditorManagerListener extends EventListener {
  /**
   * The editor events of one project. A move of the selection between two projects gives each project a filtered
   * {@link #selectionChanged} event, with only the side of that project. For the selection and the pin of a workspace,
   * subscribe to {@link #WORKSPACE_FILE_EDITOR_MANAGER}.
   */
  @Topic.ProjectLevel
  Topic<FileEditorManagerListener> FILE_EDITOR_MANAGER = new Topic<>(FileEditorManagerListener.class, Topic.BroadcastDirection.TO_PARENT);

  /**
   * The editor events of all projects of a workspace. Subscribe on {@code workspace.messageBus}.
   * Code publishes this topic only on that bus.
   * <ul>
   * <li>{@link #fileOpened} and {@link #fileClosed}: the source is the manager of the project of the file.</li>
   * <li>{@link #selectionChanged}: a move of the selection from a tab of project A to a tab of project B gives one event.
   * {@link FileEditorManagerEvent#getManager()} is the manager of the new side. It is the manager of the old side when the
   * new side is empty.</li>
   * <li>{@link #filePinStateChanged}: the source is the manager of the project of the tab.</li>
   * </ul>
   * This topic does not call {@code fileOpenedSync}. The workspace bus has no {@link Before} events.
   * <p>
   * A plugin gets these events with a {@code <workspaceListeners>} entry of this listener class.
   * The class takes {@code ()}, {@code (Workspace)}, {@code (CoroutineScope)} or {@code (Workspace, CoroutineScope)}.
   */
  @ApiStatus.Experimental
  Topic<FileEditorManagerListener> WORKSPACE_FILE_EDITOR_MANAGER = new Topic<>(FileEditorManagerListener.class, Topic.BroadcastDirection.NONE);

  /**
   * This method is called synchronously (in the same EDT event), as the creation of {@link FileEditor}s.
   *
   * @see #fileOpened(FileEditorManager, VirtualFile)
   * @deprecated use {@link FileOpenedSyncListener#fileOpenedSync(FileEditorManager, VirtualFile, List)}
   */
  @SuppressWarnings("unused")
  @Deprecated
  default void fileOpenedSync(@NotNull FileEditorManager source, @NotNull VirtualFile file,
                              @NotNull Pair<FileEditor[], FileEditorProvider[]> editors) {
  }

  /**
   * @deprecated use {@link FileOpenedSyncListener#fileOpenedSync(FileEditorManager, VirtualFile, List)}
   */
  @Deprecated
  default void fileOpenedSync(@NotNull FileEditorManager source, @NotNull VirtualFile file,
                              @NotNull List<FileEditorWithProvider> editorsWithProviders) {
    fileOpenedSync(source, file, new Pair<>(
      ContainerUtil.map2Array(editorsWithProviders, FileEditor.class, it -> it.getFileEditor()),
      ContainerUtil.map2Array(editorsWithProviders, FileEditorProvider.class, it1 -> it1.getProvider())));
  }

  /**
   * {@link #fileOpenedSync(FileEditorManager, VirtualFile, List)} is always invoked before this method,
   * either in the same or the previous EDT event.
   *
   * @see #fileOpenedSync(FileEditorManager, VirtualFile, List)
   */
  default void fileOpened(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
  }

  /**
   * Invoked after the editors of {@code file} are closed.
   * <p>
   * Since 2027.1 the editors of a deleted file close after the VFS deletion, not before it.
   * Thus {@code file} can be invalid here. Check {@link VirtualFile#isValid()} before you access its content,
   * its children, its PSI or its document.
   */
  @RequiresEdt
  default void fileClosed(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
  }

  /**
   * Invoked when the pinned state of an editor tab representing {@code file} changes.
   * Consumers should treat this event as an invalidation signal and query {@link FileEditorManager#hasPinnedEditorTab(VirtualFile)}
   * for the current aggregate state.
   */
  default void filePinStateChanged(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
  }

  default void selectionChanged(@NotNull FileEditorManagerEvent event) {
  }

  interface Before extends EventListener {
    /**
     * file editor before events
     */
    @Topic.ProjectLevel
    Topic<Before> FILE_EDITOR_MANAGER = new Topic<>(Before.class, Topic.BroadcastDirection.TO_PARENT);

    default void beforeFileOpened(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
    }

    /**
     * Invoked before the editors of {@code file} are closed.
     * <p>
     * Since 2027.1, the editors of a deleted file close after the VFS deletion, not before it.
     * Thus {@code file} can be invalid here. Check {@link VirtualFile#isValid()} before you access its content,
     * its children, its PSI or its document.
     */
    @RequiresEdt
    default void beforeFileClosed(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
    }
  }
}
