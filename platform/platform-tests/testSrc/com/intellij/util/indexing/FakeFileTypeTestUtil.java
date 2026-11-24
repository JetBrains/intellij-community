// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.ex.FakeFileType;
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.IndexingTestUtil;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class FakeFileTypeTestUtil {
  /**
   * @param extension filetype extension without preceding dot (e.g. "test" to match *.test files)
   */
  public static @NotNull FileType registerFakeFileType(@NotNull String name, @NotNull String extension, @NotNull Disposable parent) {
    FileType foo = new FakeFileType() {
      @Override
      public boolean isMyFileType(@NotNull VirtualFile file) { return file.getName().endsWith("." + extension); }

      @Override
      public @NotNull String getName() { return name; }

      @Override
      public @NotNull String getDescription() { return name; }
    };
    ((FileTypeManagerImpl)FileTypeManager.getInstance()).registerFileType(foo, List.of(), parent,
                                                                          PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID));
    IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects();
    return foo;
  }
}
