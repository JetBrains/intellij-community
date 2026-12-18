// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.search;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * A search scope that holds only files of another scope, its bounding scope: a scope that filters another one, for example.
 * <p>
 * A caller that can reject a file by the bounding scope without a call of {@code contains} can thus reject it for this scope too.
 * See {@link RootBoundSearchScope}.
 */
@ApiStatus.Internal
public interface BoundedSearchScope {
  /**
   * Returns the scope that bounds this scope: each file of this scope is a file of the result.
   */
  @NotNull GlobalSearchScope getBoundingScope();
}
