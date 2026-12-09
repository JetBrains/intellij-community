// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.search;

import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;

/**
 * A search scope that tells the files and directories that hold its files.
 * <p>
 * A caller that knows where a file is can thus reject the file without a call of {@code contains}.
 */
@ApiStatus.Internal
public interface RootBoundSearchScope {
  /**
   * Returns files and directories, or {@code null} when the scope cannot tell them.
   * <p>
   * The result is a bound: each file of the scope is one of them or is below one of them.
   * A file that is below none of them is not in the scope. For each other file, {@code contains} decides.
   */
  @Nullable Collection<@NotNull VirtualFile> getBoundRoots();
}
