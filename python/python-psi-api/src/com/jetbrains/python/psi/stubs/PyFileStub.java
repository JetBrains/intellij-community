// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.stubs;

import com.intellij.psi.stubs.PsiFileStub;
import com.jetbrains.python.psi.PyFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.List;
import java.util.Map;


public interface PyFileStub extends PsiFileStub<PyFile> {
  /** Returns the names of the {@code __all__} of the module on every language level. */
  List<String> getDunderAll();

  /** Returns the {@code __all__} of the module with the versions of each name, or null when {@link #getDunderAll()} is null. */
  @ApiStatus.Internal
  default @Nullable PyDunderAll getVersionedDunderAll() {
    List<String> names = getDunderAll();
    return names == null ? null : new PyDunderAll(names, Map.of());
  }

  BitSet getFutureFeatures();

  String getDeprecationMessage();
}
