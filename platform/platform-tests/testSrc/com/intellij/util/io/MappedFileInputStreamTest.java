// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import com.intellij.util.io.keyStorage.MappedFileInputStream;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

public class MappedFileInputStreamTest extends InputStreamOverPagedStorageTestBase {

  private static final StorageLockContext CONTEXT = new StorageLockContext(true, true, false);

  private ResizeableMappedFile storage;

  @BeforeEach
  public void setUp() throws Exception {
    storage = new ResizeableMappedFile(
      Files.createTempFile(temporaryFolder, "junit", null),
      PAGE_SIZE,
      CONTEXT,
      PAGE_SIZE,
      false,
      false
    );
    storage.lockWrite();
  }

  @AfterEach
  public void tearDown() throws Exception {
    if (storage != null) {
      storage.close();
      storage.unlockWrite();
    }
  }




  @Override
  protected @NotNull InputStream streamOverStorage(long position, long limit) {
    return new MappedFileInputStream(storage, position, limit, false);
  }

  @Override
  protected byte[] writeRandomBytesToStorage(int bytesCount) throws IOException {
    byte[] bytesToWrite = randomBytes(bytesCount);
    storage.put(0, bytesToWrite, 0, bytesToWrite.length);
    return bytesToWrite;
  }
}