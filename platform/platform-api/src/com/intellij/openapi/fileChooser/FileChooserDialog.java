// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser;

import com.intellij.openapi.actionSystem.DataKey;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Get an instance from [FileChooserFactory#createFileChooser].
@ApiStatus.NonExtendable
public interface FileChooserDialog {
  DataKey<Boolean> PREFER_LAST_OVER_EXPLICIT = DataKey.create("prefer.last.over.explicit");

  /// @deprecated use [FileChooserDialog#PREFER_LAST_OVER_EXPLICIT] instead.
  @Deprecated(forRemoval = true)
  DataKey<Boolean> PREFER_LAST_OVER_TO_SELECT = PREFER_LAST_OVER_EXPLICIT;

  /// Choose one or more files.
  ///
  /// @param project  use this project (you may pass `null` if you already set a project in the constructor/factory)
  /// @param toSelect files to be pre-selected
  /// @return files chosen by a user, or an empty array if the dialog was canceled
  @SuppressWarnings("SSBasedInspection")
  @NotNull VirtualFile @NotNull [] choose(@Nullable Project project, @Nullable VirtualFile @NotNull ... toSelect);
}
