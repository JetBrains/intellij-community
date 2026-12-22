// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.merge;

import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ui.ColumnInfo;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public interface MergeProvider {
  /**
   * Loads the revisions of the conflict of the {@code file}.
   * The Conflicts dialog can call it for several files at the same time, so an implementation must allow parallel calls.
   */
  @NotNull
  MergeData loadRevisions(@NotNull VirtualFile file) throws VcsException;

  /**
   * called for text conflict
   */
  void conflictResolvedForFile(@NotNull VirtualFile file);

  boolean isBinary(@NotNull VirtualFile file);

  /**
   * Creates a merge dialog customizer used when the default "Resolve conflicts" operation is invoked.
   */
  default MergeDialogCustomizer createDefaultMergeDialogCustomizer() {
    return new MergeDialogCustomizer();
  }

  /**
   * Starts a multiple file merge operation for the given files.
   * The default session shows no additional columns, lets the user merge each file,
   * and passes each resolution to {@link #conflictResolvedForFile}.
   *
   * @see MergeProvider2
   */
  default @NotNull MergeSession createMergeSession(@NotNull List<VirtualFile> files) {
    MergeProvider provider = this;
    return new MergeSession() {
      @Override
      public ColumnInfo @NotNull [] getMergeInfoColumns() {
        return ColumnInfo.EMPTY_ARRAY;
      }

      @Override
      public boolean canMerge(@NotNull VirtualFile file) {
        return true;
      }

      @Override
      public void conflictResolvedForFile(@NotNull VirtualFile file, @NotNull Resolution resolution) {
        provider.conflictResolvedForFile(file);
      }
    };
  }
}
