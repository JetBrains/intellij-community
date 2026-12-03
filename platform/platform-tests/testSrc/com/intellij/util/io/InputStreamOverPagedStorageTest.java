// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import com.intellij.util.io.pagecache.impl.PageContentLockingStrategy.SharedLockLockingStrategy;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public class InputStreamOverPagedStorageTest extends InputStreamOverPagedStorageTestBase {

  private static final StorageLockContext CONTEXT = new StorageLockContext(true, true, false);

  private FilePageCacheLockFree filePageCache;
  private PagedFileStorageWithRWLockedPageContent storage;
  private ReentrantReadWriteLock storageLock;

  @BeforeEach
  public void setUp() throws Exception {
    filePageCache = new FilePageCacheLockFree(PAGE_SIZE * 16L);
    storageLock = new ReentrantReadWriteLock();
    storage = new PagedFileStorageWithRWLockedPageContent(
      Files.createTempFile(temporaryFolder, "junit", null),
      CONTEXT,
      filePageCache,
      PAGE_SIZE,
      false,
      new SharedLockLockingStrategy(storageLock)
    );
    storageLock.writeLock().lock();
  }

  @AfterEach
  public void tearDown() throws Exception {
    if (storage != null) {
      storage.close();
      storageLock.writeLock().unlock();
    }
    if (filePageCache != null) {
      filePageCache.close();
    }
  }


  @Override
  protected @NotNull InputStreamOverPagedStorage streamOverStorage(long position,
                                                                   long limit) {
    return new InputStreamOverPagedStorage(storage, position, limit);
  }

  @Override
  protected byte[] writeRandomBytesToStorage(int bytesCount) throws IOException {
    byte[] bytesToWrite = randomBytes(bytesCount);
    storage.put(0, bytesToWrite, 0, bytesToWrite.length);
    return bytesToWrite;
  }
}