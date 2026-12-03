// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.formatting;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;

public final class FileSetTestUtil {
  private FileSetTestUtil() {
  }

  /**
   * Creates the file or the directory at {@code path} under the base directory of {@code project}, with the missing parent directories.
   * A path that ends with "/" gives a directory.
   */
  public static @NotNull VirtualFile createFile(@NotNull Project project, @NotNull String path) {
    String[] dirNames = path.split("/");
    VirtualFile baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(project);
    for (int i = 0; i < dirNames.length - 1; i++) {
      VirtualFile existing = VfsUtilCore.findRelativeFile(dirNames[i], baseDir);
      if (existing == null) {
        VirtualFile parent = baseDir;
        String name = dirNames[i];
        baseDir = computeInWriteAction(() -> parent.createChildDirectory(parent, name));
      }
      else {
        baseDir = existing;
      }
    }
    VirtualFile dir = baseDir;
    String last = dirNames[dirNames.length - 1];
    return computeInWriteAction(() -> path.endsWith("/") ? dir.createChildDirectory(dir, last) : dir.createChildData(dir, last));
  }

  public static @NotNull VirtualFile createFile(@NotNull Project project, @NotNull String path, @NotNull String content) throws IOException {
    VirtualFile file = createFile(project, path);
    WriteAction.runAndWait(() -> VfsUtil.saveText(file, content));
    return file;
  }

  private static @NotNull VirtualFile computeInWriteAction(@NotNull ThrowableComputable<VirtualFile, IOException> computable) {
    try {
      return WriteAction.computeAndWait(computable);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
