// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

public class PersistentFSRecordsOverInMemoryStorageTest
  extends PersistentFSRecordsStorageTestBase<PersistentFSRecordsOverInMemoryStorage> {


  public static final int MAX_RECORDS_TO_INSERT = 1 << 22;

  public PersistentFSRecordsOverInMemoryStorageTest(){
    super(MAX_RECORDS_TO_INSERT);
  }

  @NotNull
  @Override
  protected PersistentFSRecordsOverInMemoryStorage openStorage(Path storagePath) throws IOException {
    return new PersistentFSRecordsOverInMemoryStorage(storagePath, maxRecordsToInsert);
  }

  //InMemory storage doesn't use the file -> doesn't remove it either
  @Override
  @Test
  public void closeAndRemoveAllFiles_cleansUpEverything_newStorageCreatedFromSameFilenameIsEmpty(){
  }
}