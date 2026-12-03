// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import com.intellij.util.io.pagecache.FilePageCacheStatistics;
import com.intellij.util.io.pagecache.impl.PageContentLockingStrategy;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FilePageCacheLockFreeTest {

  private static final long CACHE_CAPACITY_BYTES = 1 << 25;//32M
  private static final int PAGE_SIZE = 1024;

  @TempDir
  Path tmpDirectory;

  @Test
  public void housekeeperThreadNotStartUntilFirstStorageRegistered() throws Exception {
    FilePageCacheLockFree fpCache = new FilePageCacheLockFree(CACHE_CAPACITY_BYTES);
    try (fpCache) {
      Thread.sleep(1000L);
    }
    assertEquals(
      0,
      fpCache.getStatistics().housekeeperTurnsDone(),
      "Housekeeper thread shouldn't start until first storage registered"
    );
  }

  @Test
  public void housekeeperThreadStartsOnFirstStorageRegistered() throws Exception {
    File file = Files.createTempFile(tmpDirectory, "junit", null).toFile();

    FilePageCacheLockFree fpCache = new FilePageCacheLockFree(CACHE_CAPACITY_BYTES);
    try (fpCache) {
      StorageLockContext storageContext = new StorageLockContext(true, true, true);
      try (PagedFileStorageWithRWLockedPageContent storage = createStorage(file, storageContext, fpCache)) {
        Thread.sleep(1000L);
      }
    }
    assertTrue(
      fpCache.getStatistics().housekeeperTurnsDone() > 0,
      "Housekeeper thread shouldn't start until first storage registered"
    );
  }

  @Test
  public void closeCouldBeSafelyCalledMoreThanOnce() throws Exception {
    final FilePageCacheLockFree fpCache = new FilePageCacheLockFree(CACHE_CAPACITY_BYTES);
    fpCache.close();
    fpCache.close();
  }

  @Test
  public void openTheStorageWithClosedCacheFails() throws Exception {
    File file = Files.createTempFile(tmpDirectory, "junit", null).toFile();

    FilePageCacheLockFree fpCache = new FilePageCacheLockFree(CACHE_CAPACITY_BYTES);
    fpCache.close();

    StorageLockContext storageContext = new StorageLockContext(true, true, true);
    assertThrows(
      IllegalStateException.class,
      () -> {
        //noinspection EmptyTryBlock
        try (PagedFileStorageWithRWLockedPageContent storage = createStorage(file, storageContext, fpCache)) {
        }
      },
      "Open storage with closed FilePageCache is prohibited"
    );
  }

  @Test
  public void cacheSettlesMostlyIdleAfterEachOperationAndDontDoAnyWorkByItself() throws Exception {
    File file = Files.createTempFile(tmpDirectory, "junit", null).toFile();

    try (FilePageCacheLockFree fpCache = new FilePageCacheLockFree(CACHE_CAPACITY_BYTES)) {
      checkCacheIsVeryQuiet(fpCache);

      StorageLockContext storageContext = new StorageLockContext(true, true, true);

      //do SOMETHING
      try (PagedFileStorageWithRWLockedPageContent storage = createStorage(file, storageContext, fpCache)) {
        try (var page = storage.pageByIndex(0, true)) {
          page.write(0, 1, buffer -> buffer.put(0, (byte)1));
        }
      }

      checkCacheIsVeryQuiet(fpCache);
    }
  }

  private static void checkCacheIsVeryQuiet(@NotNull FilePageCacheLockFree fpCache) throws Exception {
    Thread.sleep(1000);

    FilePageCacheStatistics statistics = fpCache.getStatistics();
    long housekeeperTurnsBefore = statistics.housekeeperTurnsDone();

    Thread.sleep(1000);

    long housekeeperTurnsAfter = statistics.housekeeperTurnsDone();
    assertTrue(housekeeperTurnsAfter <= housekeeperTurnsBefore + 5,
               "Housekeeper thread should do only minor work since there is no external load");
  }

  @NotNull
  private static PagedFileStorageWithRWLockedPageContent createStorage(File file,
                                                                       StorageLockContext storageContext,
                                                                       FilePageCacheLockFree fpCache) throws IOException {
    return new PagedFileStorageWithRWLockedPageContent(
      file.toPath(),
      storageContext,
      fpCache,
      PAGE_SIZE,
      PageContentLockingStrategy.LOCK_PER_PAGE
    );
  }
}