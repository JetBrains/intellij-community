// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.impl;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem;
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesKt;
import com.intellij.openapi.wm.ex.ProjectFrameCapability;
import com.intellij.util.SystemProperties;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.SystemIndependent;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class FileChooserUtil {
  private static final String LAST_OPENED_FILE = "last_opened_file_path";
  public static final String RECENT_FILES = "file.chooser.recent.files";
  private static final int RECENT_FILES_LIMIT = 30;

  @ApiStatus.Internal
  public static boolean isLastOpenedPathSet(@Nullable Project project) {
    String last = getLastOpenedFilePath(project);
    return last != null;
  }

  public static @Nullable VirtualFile getLastOpenedFile(@Nullable Project project) {
    String last = getLastOpenedFilePath(project);
    return last != null ? StandardFileSystems.local().findFileByPath(last) : null;
  }

  @ApiStatus.Internal
  public static @NonNls @Nullable String getLastOpenedFilePath(@Nullable Project project) {
    return (project != null ? PropertiesComponent.getInstance(project) : PropertiesComponent.getInstance()).getValue(LAST_OPENED_FILE);
  }

  /** @deprecated Use {@link #setLastOpenedFile(Project, Path)} */
  @Deprecated(forRemoval = true)
  public static void setLastOpenedFile(@Nullable Project project, @Nullable VirtualFile file) {
    if (file != null) {
      setLastOpenedPath(project, file.getPath());
    }
  }

  public static void setLastOpenedFile(@Nullable Project project, @NotNull Path file) {
    setLastOpenedPath(project, FileUtil.toSystemIndependentName(file.toString()));
  }

  private static void setLastOpenedPath(@Nullable Project project, String path) {
    if (project == null) {
      PropertiesComponent.getInstance().setValue(LAST_OPENED_FILE, path);
    }
    else if (!project.isDisposed()) {
      PropertiesComponent.getInstance(project).setValue(LAST_OPENED_FILE, path);
    }
  }

  @ApiStatus.Internal
  public static @NotNull List<@SystemIndependent String> getRecentPaths() {
    return getRecentPaths(RECENT_FILES);
  }

  @ApiStatus.Internal
  public static @NotNull List<@SystemIndependent String> getRecentPaths(@NonNls @NotNull String propertyName) {
    List<String> values = PropertiesComponent.getInstance().getList(propertyName);
    return values != null ? values : List.of();
  }

  @ApiStatus.Internal
  public static void updateRecentPaths(@Nullable Project project, @NotNull VirtualFile file) {
    updateRecentPaths(project, file, RECENT_FILES, null);
  }

  @ApiStatus.Internal
  public static void updateRecentPaths(
    @Nullable Project project,
    @NotNull VirtualFile file,
    @NonNls @NotNull String propertyName,
    @Nullable Function<VirtualFile, String> pathProvider
  ) {
    var fs = file.getFileSystem();
    if (fs instanceof ArchiveFileSystem) {
      file = ((ArchiveFileSystem)fs).getLocalByEntry(file);
      if (file == null) return;
    }

    var path = pathProvider != null ? pathProvider.apply(file) : file.getPath();
    setLastOpenedPath(project, path);
    var recent = Stream.concat(Stream.of(path), getRecentPaths(propertyName).stream())
      .distinct()
      .limit(RECENT_FILES_LIMIT)
      .collect(Collectors.toList());
    PropertiesComponent.getInstance().setList(propertyName, recent);
  }

  @ApiStatus.Internal
  public static @Nullable VirtualFile getFileToSelect(@NotNull FileChooserDescriptor descriptor, @Nullable Project project, @Nullable VirtualFile toSelect) {
    VirtualFile result = StandardFileSystems.local().findFileByPath(FileUtil.toSystemIndependentName(pathToSelect(descriptor, project, toSelect)));
    return result != null && descriptor instanceof FileSaverDescriptor && !result.isDirectory() ? result.getParent() : result;
  }

  @ApiStatus.Internal
  static @Nullable Path getInitialPath(@NotNull FileChooserDescriptor descriptor, @Nullable Project project, @Nullable VirtualFile toSelect) {
    Path result = NioFiles.toPath(FileUtil.toSystemDependentName(pathToSelect(descriptor, project, toSelect)));
    return result != null && descriptor instanceof FileSaverDescriptor && !Files.isDirectory(result) ? result.getParent() : result;
  }

  private static String pathToSelect(FileChooserDescriptor descriptor, @Nullable Project project, @Nullable VirtualFile toSelect) {
    String last = getLastOpenedFilePath(project);
    if (last != null && (toSelect == null || descriptor.getUserData(FileChooserDialog.PREFER_LAST_OVER_EXPLICIT) == Boolean.TRUE)) {
      return last;
    }

    if (toSelect != null) {
      return toSelect.getPath();
    }

    VirtualFile projectDir = getProjectDir(project);
    if (projectDir != null) {
      return projectDir.getPath();
    }

    return SystemProperties.getUserHome();
  }

  /**
   * The directory of {@code project} that a file chooser offers: its start directory when nothing else gives one, and the target of
   * its "Project" shortcut. {@code null} for no project, for the default project, and for a project whose own directory is no location
   * for the user, see {@link ProjectFrameCapability#SUPPRESS_OWN_LOCATION}.
   */
  @ApiStatus.Internal
  public static @Nullable VirtualFile getProjectDir(@Nullable Project project) {
    return project == null ? null : ProjectFrameCapabilitiesKt.guessProjectDirForUser(project);
  }

  /**
   * Tells whether a file chooser of {@code project} has a "Project" shortcut. {@code false} for the default project. A project with
   * {@link ProjectFrameCapability#SUPPRESS_OWN_LOCATION} has the shortcut only when {@link #getProjectDir} gives another directory.
   * Only that case looks up the directory.
   */
  @ApiStatus.Internal
  public static boolean hasProjectDirShortcut(@NotNull Project project) {
    if (project.isDefault()) {
      return false;
    }
    return !ProjectFrameCapabilitiesKt.isOwnLocationSuppressed(project) || getProjectDir(project) != null;
  }

  public static @Unmodifiable @NotNull List<VirtualFile> getChosenFiles(@NotNull FileChooserDescriptor descriptor, @NotNull List<VirtualFile> selectedFiles) {
    return ContainerUtil.mapNotNull(selectedFiles, file -> file != null && file.isValid() ? descriptor.getFileToSelect(file) : null);
  }
}
