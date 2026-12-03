// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.history.integration;

import com.intellij.history.core.LocalHistoryStorage;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.Clock;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.io.storage.AbstractStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class LocalHistoryStorageTest {
  private LocalHistoryStorage myStorage;

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @BeforeEach
  void setUpStorage() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    myStorage = new LocalHistoryStorage(fixture.getRoot().toNioPath().resolve("storage"));
  }

  @AfterEach
  void tearDownStorage() {
    if (myStorage != null) {
      Disposer.dispose(myStorage);
    }
  }

  @PerformanceUnitTest
  @Test
  public void testChangesAccumulationPerformance() throws IOException {
    VirtualFile f = WriteAction.computeAndWait(
      () -> VirtualFileManager.getInstance().findFileByUrl("temp:///").createChildData(null, "testChangesAccumulationPerformance.txt")
    );
    try {
      Benchmark.newBenchmark("local history changes accumulation", () -> {
        doChangesAccumulationPerformanceTest(f);
      }).runAsStressTest().start();
    }
    finally {
      WriteAction.runAndWait(() -> {
        f.delete(null);
      });
    }
  }

  private void doChangesAccumulationPerformanceTest(VirtualFile file) {
    IntegrationFixture fixture = integrationFixture.get();
    for (int i = 0; i < 1000; i++) {
      fixture.getVcs().beginChangeSet();
      fixture.setContent(file, "content " + i);
      fixture.getVcs().endChangeSet("2");
    }
  }

  @Test
  public void testBasic() throws Exception {
    assertFirstAndLast(0, 0);

    int r1 = createRecord();
    int r2 = createRecord();

    assertFirstAndLast(r1, r2);
    assertRecord(r2, r1, 0);
    assertRecord(r1, 0, r2);
  }

  @Test
  public void testWritingAfterClose() throws Exception {
    createRecord();
    Disposer.dispose(myStorage);

    try {
      createRecord();
    }
    catch (IOException e) {
      return;
    }
    fail("should have thrown exception");
  }

  @Test
  public void testTrimming() throws Exception {
    int r1 = createRecord();
    int r2 = createRecord();
    int r3 = createRecord();
    int r4 = createRecord();

    assertFirstAndLast(r1, r4);
    assertRecord(r1, 0, r2);
    assertRecord(r2, r1, r3);
    assertRecord(r3, r2, r4);
    assertRecord(r4, r3, 0);

    myStorage.deleteRecordsUpTo(r2);

    assertFirstAndLast(r3, r4);
    assertRecord(r3, 0, r4);
    assertRecord(r4, r3, 0);

    myStorage.deleteRecordsUpTo(r4);

    assertFirstAndLast(0, 0);
  }

  @Test
  public void testReopening() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    int r1 = createRecord();
    int r2 = createRecord();
    int r3 = createRecord();
    int r4 = createRecord();

    myStorage.deleteRecordsUpTo(r2);

    Disposer.dispose(myStorage);
    myStorage = new LocalHistoryStorage(fixture.getRoot().toNioPath().resolve("storage"));

    assertFirstAndLast(r3, r4);
    assertRecord(r3, 0, r4);
    assertRecord(r4, r3, 0);

    myStorage.deleteRecordsUpTo(r3);

    Disposer.dispose(myStorage);
    myStorage = new LocalHistoryStorage(fixture.getRoot().toNioPath().resolve("storage"));

    assertFirstAndLast(r4, r4);
    assertRecord(r4, 0, 0);

    int r5 = createRecord();

    Disposer.dispose(myStorage);
    myStorage = new LocalHistoryStorage(fixture.getRoot().toNioPath().resolve("storage"));

    assertFirstAndLast(r4, r5);
    assertRecord(r4, 0, r5);
    assertRecord(r5, r4, 0);
  }

  @Test
  public void testWritingChangesOfDifferentSize() throws Exception {
    final int MAX = 100;
    List<Integer> records = new ArrayList<>(MAX);
    for (int i = 0; i < MAX; i++) {
      if (i > MAX / 2) {
        myStorage.deleteRecordsUpTo(records.get(records.size() - MAX / 2));
      }
      records.add(createRecord(i*50));
    }

    assertFirstAndLast(records.get(records.size() - MAX / 2), records.get(records.size() - 1));
  }

  private int createRecord() throws IOException {
    return createRecord(1000);
  }

  private int createRecord(int size) throws IOException {
    int r = myStorage.createNextRecord(Clock.getTime());
    try (AbstractStorage.StorageDataOutput s = myStorage.writeStream(r, true)) {
      for (int i = 0; i < size; i++) {
        s.writeInt(r);
      }
    }
    return r;
  }

  private void assertFirstAndLast(int first, int last) throws IOException {
    assertEquals(first, myStorage.getFirstRecord());
    assertEquals(last, myStorage.getLastRecord());
  }

  private void assertRecord(int id, int prev, int next) throws IOException {
    assertEquals(prev, myStorage.getPrevRecord(id));
    assertEquals(next, myStorage.getNextRecord(id));
    try (DataInputStream s = myStorage.readStream(id)) {
      for (int i = 0; i < 1000; i++) {
        assertEquals(id, s.readInt());
      }
    }
  }
}
