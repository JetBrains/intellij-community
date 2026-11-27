// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.java.decompiler.main.extern;

import java.util.Map;
import java.util.jar.Manifest;

public interface IResultSaver {

  void saveFolder(String path);

  void copyFile(String source, String path, String entryName);

  void saveClassFile(String path, String qualifiedName, String entryName, String content, int[] mapping);

  /**
   * Saves a class file with the methods that the decompiled text renamed.
   * The map {@code originalMethodNames} goes from a class name to the map from the decompiled name to the class file name.
   */
  default void saveClassFile(String path,
                             String qualifiedName,
                             String entryName,
                             String content,
                             int[] mapping,
                             Map<String, Map<String, String>> originalMethodNames) {
    saveClassFile(path, qualifiedName, entryName, content, mapping);
  }

  void createArchive(String path, String archiveName, Manifest manifest);

  void saveDirEntry(String path, String archiveName, String entryName);

  void copyEntry(String source, String path, String archiveName, String entry);

  void saveClassEntry(String path, String archiveName, String qualifiedName, String entryName, String content);

  void closeArchive(String path, String archiveName);
}
