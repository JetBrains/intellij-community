// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import java.io.File;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class PersistentMapTestUtil {
  private PersistentMapTestUtil() {
  }

  /** Closes the map and deletes all files of the map. Does nothing when the map is null. */
  static void clearMap(File file, PersistentHashMap<?, ?> map) throws IOException {
    if (map == null) return;
    map.close();

    assertTrue(IOUtil.deleteAllFilesStartingWith(file));
  }
}
