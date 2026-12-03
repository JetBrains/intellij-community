// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsOverMMappedFile.OwnershipInfo;
import com.intellij.platform.util.io.storages.mmapped.MMappedFileStorageFactory;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Path;

import static java.lang.foreign.MemoryLayout.PathElement.groupElement;
import static org.junit.jupiter.api.Assertions.assertEquals;

@ParameterizedClass(name = "{index}: {0}")
@MethodSource("METHODS_TO_TEST")
public class PersistentFSRecordsStorageOverMMappedFileTest
  extends PersistentFSRecordsStorageTestBase<PersistentFSRecordsOverMMappedFile> {

  private static final int MAX_RECORDS_TO_INSERT = 1 << 22;

  private static final int PAGE_SIZE = PersistentFSRecordsOverMMappedFile.DEFAULT_MAPPED_CHUNK_SIZE;

  public static UpdateAPIMethod[] METHODS_TO_TEST() {
    return new UpdateAPIMethod[]{
      DEFAULT_API_UPDATE_METHOD,
      MODERN_API_UPDATE_METHOD
    };
  }



  public PersistentFSRecordsStorageOverMMappedFileTest(UpdateAPIMethod updateMethodToTest) {
    super(MAX_RECORDS_TO_INSERT, updateMethodToTest);
  }


  @NotNull
  @Override
  protected PersistentFSRecordsOverMMappedFile openStorage(@NotNull Path storagePath) throws IOException {
    return MMappedFileStorageFactory.withDefaults()
      .pageSize(PersistentFSRecordsOverMMappedFile.DEFAULT_MAPPED_CHUNK_SIZE)
      .wrapStorageSafely(storagePath, PersistentFSRecordsOverMMappedFile::new);
  }

  @Test
  public void recordAreAlwaysAlignedFullyOnSinglePage() {
    int enoughRecords = (PAGE_SIZE / PersistentFSRecordsOverMMappedFile.RecordLayout.RECORD_SIZE_IN_BYTES) * 16;

    for (int recordId = 0; recordId < enoughRecords; recordId++) {
      long recordOffsetInFile = storage.recordOffsetInFileUnchecked(recordId);
      long recordEndOffsetInFile = recordOffsetInFile + PersistentFSRecordsOverMMappedFile.RecordLayout.RECORD_SIZE_IN_BYTES - 1;
      assertEquals(
        recordOffsetInFile / PAGE_SIZE,
        recordEndOffsetInFile / PAGE_SIZE,
        "Record(#" + recordId + ", offset: " + recordOffsetInFile + ") must start and end on a same page"
      );
    }
  }

  @Test
  public void recordOffsetCalculatedByStorageIsConsistentWithPlainCalculation() {
    int enoughRecords = (PAGE_SIZE / PersistentFSRecordsOverMMappedFile.RecordLayout.RECORD_SIZE_IN_BYTES) * 16;

    long expectedRecordOffsetInFile = PersistentFSRecordsOverMMappedFile.FileHeader.HEADER_SIZE;
    for (int recordId = PersistentFSRecordsStorage.NULL_ID + 1; recordId < enoughRecords; recordId++) {

      long recordOffsetInFile = storage.recordOffsetInFileUnchecked(recordId);
      assertEquals(expectedRecordOffsetInFile,
                   recordOffsetInFile,
                   "recordOffset(recordId:" + recordId + ") must be " + expectedRecordOffsetInFile
      );

      expectedRecordOffsetInFile += PersistentFSRecordsOverMMappedFile.RecordLayout.RECORD_SIZE_IN_BYTES;
      if (PAGE_SIZE - (expectedRecordOffsetInFile % PAGE_SIZE) < PersistentFSRecordsOverMMappedFile.RecordLayout.RECORD_SIZE_IN_BYTES) {
        expectedRecordOffsetInFile = (expectedRecordOffsetInFile / PAGE_SIZE + 1) * PAGE_SIZE;
      }
    }
  }

  /** Protects the persistent header and record formats from unintended layout changes. */
  @Test
  public void memoryLayoutsMatchPersistentFileFormat() {
    var headerLayout = PersistentFSRecordsOverMMappedFile.FileHeader.LAYOUT;
    assertEquals(0L, headerLayout.byteOffset(groupElement("version")), "The header version offset must stay compatible");
    assertEquals(4L, headerLayout.byteOffset(groupElement("recordsAllocated")), "The allocated records offset must stay compatible");
    assertEquals(8L, headerLayout.byteOffset(groupElement("globalModCount")), "The global modification count offset must stay compatible");
    assertEquals(12L, headerLayout.byteOffset(groupElement("ownerProcessId")), "The owner process offset must stay compatible");
    assertEquals(16L, headerLayout.byteOffset(groupElement("creationTimestamp")), "The creation timestamp offset must stay compatible");
    assertEquals(24L, headerLayout.byteOffset(groupElement("ownershipAcquiredTimestamp")),
                 "The ownership timestamp offset must stay compatible");
    assertEquals(32L, headerLayout.byteOffset(groupElement("errorsAccumulated")), "The accumulated errors offset must stay compatible");
    assertEquals(36L, headerLayout.byteOffset(groupElement("flags")), "The header flags offset must stay compatible");
    assertEquals(40L, headerLayout.byteSize(), "The header size must stay compatible");

    var recordLayout = PersistentFSRecordsOverMMappedFile.RecordLayout.LAYOUT;
    assertEquals(0L, recordLayout.byteOffset(groupElement("parentRef")), "The parent reference offset must stay compatible");
    assertEquals(4L, recordLayout.byteOffset(groupElement("nameRef")), "The name reference offset must stay compatible");
    assertEquals(8L, recordLayout.byteOffset(groupElement("flags")), "The record flags offset must stay compatible");
    assertEquals(12L, recordLayout.byteOffset(groupElement("attributeRef")), "The attribute reference offset must stay compatible");
    assertEquals(16L, recordLayout.byteOffset(groupElement("contentRef")), "The content reference offset must stay compatible");
    assertEquals(20L, recordLayout.byteOffset(groupElement("modCount")), "The modification count offset must stay compatible");
    assertEquals(24L, recordLayout.byteOffset(groupElement("timestamp")), "The record timestamp offset must stay compatible");
    assertEquals(32L, recordLayout.byteOffset(groupElement("length")), "The record length offset must stay compatible");
    assertEquals(40L, recordLayout.byteSize(), "The record size must stay compatible");
  }

  @Test
  public void tryAcquireExclusiveAccess_alwaysSucceedWithoutConcurrentRequests() throws IOException {
    int currentPid = 123;
    long acquiringTimestamp = 42;
    OwnershipInfo owner = storage.tryAcquireExclusiveAccess(currentPid, acquiringTimestamp, /*force: */ false);
    assertEquals(
      currentPid,
      owner.ownerProcessPid,
      "Acquire must be successful since there no other owners"
    );
    assertEquals(
      acquiringTimestamp,
      owner.ownershipAcquiredAtMs,
      "Acquire must be successful since there no other owners"
    );
  }

  @Test
  public void ifStorageIsAcquired_acquireWithDifferentPid_MustFailToChangeOwner() throws IOException {
    int currentPid = 123;
    long acquiringTimestamp = 42;

    int competingPid = 124;
    long competingTimestamp = 42;

    OwnershipInfo owner1 = storage.tryAcquireExclusiveAccess(currentPid, acquiringTimestamp, /*force: */ false);
    OwnershipInfo owner2 = storage.tryAcquireExclusiveAccess(competingPid, competingTimestamp, /*force: */ false);
    assertEquals(
      currentPid,
      owner1.ownerProcessPid,
      "First acquire ownership must succeed since no previous owner"
    );
    assertEquals(
      currentPid,
      owner2.ownerProcessPid,
      "If storage is already acquired, 2nd acquire must fail, and owner must not change"
    );
  }


  @Test
  public void processAlreadyAcquiredStorage_alwaysSucceedInAcquiringAgain() throws IOException {
    int currentPid = 123;
    long acquiringTimestamp1 = 42;
    long acquiringTimestamp2 = 43;
    storage.tryAcquireExclusiveAccess(currentPid, acquiringTimestamp1, false);
    OwnershipInfo owner = storage.tryAcquireExclusiveAccess(currentPid, acquiringTimestamp2, false);
    assertEquals(
      currentPid,
      owner.ownerProcessPid,
      "Same process could always acquire storage again (i.e. acquire is idempotent)"
    );
    assertEquals(
      acquiringTimestamp1,
      owner.ownershipAcquiredAtMs,
      "Ownership acquisition timestamp must NOT change (i.e. acquire is idempotent)"
    );
  }

  @Test
  public void reopenedStorageHasNoOwner_henceCouldBeAcquired_ByAnyProcess() throws IOException {
    int firstOwnerPid = 123;
    storage.tryAcquireExclusiveAccess(firstOwnerPid, 42L, false);

    storage.close();
    storage = openStorage(storagePath);

    int secondOwnerPid = 125;
    OwnershipInfo owner = storage.tryAcquireExclusiveAccess(secondOwnerPid, 43L, false);
    assertEquals(
      secondOwnerPid,
      owner.ownerProcessPid,
      ".close() clears the owner, so any process could acquire the reopened storage"
    );
  }

}