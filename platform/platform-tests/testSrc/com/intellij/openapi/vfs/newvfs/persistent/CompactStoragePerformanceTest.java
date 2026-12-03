// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.util.io.storage.Storage;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

@PerformanceUnitTest
public class CompactStoragePerformanceTest {
  @TempDir
  Path tempDir;

  private Storage myStorage;

  @BeforeEach
  public void setUpStorage() throws IOException {
    myStorage = new CompactStorageTest.CompactStorage(tempDir.resolve("test-storage"));
  }

  @AfterEach
  public void tearDown() {
    Disposer.dispose(myStorage);
  }

  @Test
  public void testDeleteRemovesExtendedRecords() throws IOException {
    IntList recordsList = new IntArrayList();
    // 60000 records of 40000 bytes each: exercise extra record creation
    int recordCount = 60000;
    for (int i = 0; i < recordCount; ++i) {
      recordsList.add(CompactStorageTest.createTestRecord(myStorage));
    }
    for (int r : recordsList) {
      myStorage.deleteRecord(r);
    }

    assertEquals(0, myStorage.getLiveRecordsCount());
  }
}