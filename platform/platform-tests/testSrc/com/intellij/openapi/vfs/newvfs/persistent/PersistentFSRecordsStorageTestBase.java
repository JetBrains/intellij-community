// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.util.ExceptionUtil;
import com.intellij.util.io.DataEnumerator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;

import static com.intellij.openapi.vfs.newvfs.persistent.InvertedNameIndex.NULL_NAME_ID;
import static java.util.Comparator.comparing;
import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 *
 */
public abstract class PersistentFSRecordsStorageTestBase<T extends PersistentFSRecordsStorage> {

  protected final int maxRecordsToInsert;
  /** Which method to use for updating records in storage (different APIs available) */
  protected final @NotNull UpdateAPIMethod recordsUpdateMethod;

  @TempDir
  protected Path temporaryFolder;

  protected Path storagePath;
  protected T storage;

  protected PersistentFSRecordsStorageTestBase(int maxRecordsToInsert,
                                               @NotNull UpdateAPIMethod method) {
    this.maxRecordsToInsert = maxRecordsToInsert;
    recordsUpdateMethod = method;
  }

  protected PersistentFSRecordsStorageTestBase(int maxRecordsToInsert) {
    this(maxRecordsToInsert, DEFAULT_API_UPDATE_METHOD);
  }

  @BeforeEach
  public void setUp() throws Exception {
    storagePath = Files.createTempFile(temporaryFolder, "junit", null);

    storage = openStorage(storagePath);
    //System.out.println("File: " + storagePath);
  }

  @NotNull
  protected abstract T openStorage(Path storageFile) throws IOException;


  @Test
  public void freshStorage_hasZeroRecords() {
    assertEquals(
      0,
      storage.recordsCount(),
      "Should be 0 records in the empty storage"
    );
  }

  @Test
  public void freshStorage_isNotDirty() {
    assertFalse(
      storage.isDirty(),
      "Fresh storage must not be dirty"
    );
  }

  @Test
  public void wasClosedProperly_isTrue_forFreshStorage() throws IOException {
    assertTrue(
      storage.wasClosedProperly(),
      "Fresh storage is always 'closed properly'"
    );
    assertTrue(
      storage.wasAlwaysClosedProperly(),
      "Fresh storage is always 'always closed properly'"
    );
  }

  @Test
  public void wasClosedProperly_isTrueForReopenedStorage() throws IOException {
    storage.allocateRecord();//any modification
    storage.close();

    T storageReopened = openStorage(storagePath);
    assertTrue(
      storageReopened.wasClosedProperly(),
      "Reopened storage was closed properly"
    );
    assertTrue(
      storageReopened.wasAlwaysClosedProperly(),
      "Reopened storage was always closed properly"
    );
  }

  @Test
  public void firstRecordInserted_MustGetValidId() throws Exception {
    final int recordId = allocateRecordAndCheckConsistency(storage);

    assertTrue(recordId > FSRecords.NULL_FILE_ID, //TODO replace with universal NULL_ID
               "First inserted record should get id (=" + recordId + ") > FSRecords.RESERVED_FILE_ID"
    );

    assertEquals(1,
                 storage.recordsCount(),
                 "Should be 1 (just inserted) record in the storage"
    );
  }

  @Test
  public void maxAllocatedId_IsStored_AndRestoredAfterStorageReopened() throws Exception {
    final int allocatedRecordId = allocateRecordAndCheckConsistency(storage);

    assertTrue(allocatedRecordId > FSRecords.NULL_FILE_ID, //TODO replace with universal NULL_ID
               "First inserted record should get id (=" + allocatedRecordId + ") > FSRecords.NULL_FILE_ID"
    );

    assertEquals(1,
                 storage.recordsCount(),
                 "Should be 1 (just inserted) record in the storage"
    );

    storage.close();
    final T storageReopened = openStorage(storagePath);
    storage = storageReopened;//for tearDown to successfully close it

    assertEquals(
      storageReopened.maxAllocatedID(),
      allocatedRecordId,
      "Max allocated id must be kept after reopening"
    );
  }

  @Test
  public void cleanRecord_throwsException_IfRecordIdIsOutsideOfAllocatedRange() throws IOException {
    final int cleanedRecordId = 10;
    try {
      storage.cleanRecord(cleanedRecordId);
      fail(".cleanRecord(" +
           cleanedRecordId +
           ") must throw IndexOutOfBoundsException since there record " +
           cleanedRecordId +
           " is not allocated");
    }
    catch (IndexOutOfBoundsException e) {
      //OK
    }
  }

  @Test
  public void singleWrittenRecord_CouldBeReadBackUnchanged() throws Exception {
    final int recordId = allocateRecordAndCheckConsistency(storage);
    final FSRecord recordOriginal = generateRecordFields(recordId);

    recordsUpdateMethod.updateInStorage(recordOriginal, storage);

    assertEquals(1,
                 storage.recordsCount(),
                 "Should be 1 (just inserted) record in the storage"
    );

    final FSRecord recordReadBack = FSRecord.readFromStorage(storage, recordOriginal.id);

    assertEqualExceptModCount("Record updated and record read back by same ID should be equal", recordOriginal, recordReadBack);
  }

  @Test
  public void singleWrittenRecord_MakeStorageDirty_AndForceMakeItNonDirtyAgain() throws Exception {
    final int recordId = allocateRecordAndCheckConsistency(storage);
    final FSRecord recordOriginal = generateRecordFields(recordId);

    recordsUpdateMethod.updateInStorage(recordOriginal, storage);
    assertTrue(storage.isDirty(),
               "Record is written -- storage must be dirty");
    storage.force();
    assertFalse(storage.isDirty(),
                ".force() is called -> storage must be !dirty");
  }

  @Test
  public void singleRecordWritten_AndCleaned_ReadsBackAsAllZeroes() throws Exception {
    final int recordId = allocateRecordAndCheckConsistency(storage);
    final FSRecord recordOriginal = generateRecordFields(recordId);

    recordsUpdateMethod.updateInStorage(recordOriginal, storage);
    storage.cleanRecord(recordId);
    final FSRecord recordReadBack = FSRecord.readFromStorage(storage, recordOriginal.id);

    //all fields are 0:
    assertEquals(0, recordReadBack.parentRef, "Cleaned record must have parent=0");
    assertEquals(0, recordReadBack.nameRef, "Cleaned record must have name=0");
    assertEquals(0, recordReadBack.flags, "Cleaned record must have flags=0");
    assertEquals(0, recordReadBack.contentRef, "Cleaned record must have content=0");
    assertEquals(0, recordReadBack.attributeRef, "Cleaned record must have attribute=0");
    assertEquals(0, recordReadBack.length, "Cleaned record must have length=0");
    assertEquals(0, recordReadBack.timestamp, "Cleaned record must have timestamp=0");
    assertEquals(0, recordReadBack.modCount, "Cleaned record must have modCount=0");
  }

  @Test
  @Disabled("Not true now: storages ignores .close(), and also .close() is not idempotent (fails being called 2nd time)")
  public void closedStorageFailsOnMethodCalls() throws IOException {
    storage.close();
    try {
      allocateRecordAndCheckConsistency(storage);
      fail(".allocateRecords() must fail on closed storage");
    }
    catch (Exception e) {
      //OK
    }
    try {
      storage.getTimestamp();
      fail(".getTimestamp() must fail on closed storage");
    }
    catch (Exception e) {
      //OK
    }

    try {
      storage.getVersion();
      fail(".getVersion() must fail on closed storage");
    }
    catch (Exception e) {
      //OK
    }
    try {
      storage.getGlobalModCount();
      fail(".getGlobalModCount() must fail on closed storage");
    }
    catch (Exception e) {
      //OK
    }
  }

  @Test
  public void closeAndRemoveAllFiles_cleansUpEverything_newStorageCreatedFromSameFilenameIsEmpty() throws Exception {
    final int enoughTry = 16;
    File recordsFile = File.createTempFile("records", "dat");
    Path recordsPath = recordsFile.toPath();

    for (int tryNo = 0; tryNo < enoughTry; tryNo++) {
      T storage = openStorage(recordsPath);
      try {
        int version = storage.getVersion();
        int recordsCount = storage.recordsCount();
        assertEquals(
          0,
          version,
          "Storage must be created anew each time => version must be 0"
        );
        assertEquals(
          0,
          recordsCount,
          "Storage must be created anew each time => recordsCount must be 0"
        );

        storage.setVersion(42);
      }
      finally {
        storage.closeAndClean();
      }
      assertFalse(
        Files.exists(recordsPath),
        recordsPath + " must be deleted"
      );
    }
  }


  @Test
  public void manyRecordsWritten_CouldBeReadBackUnchanged() throws Exception {
    final FSRecord[] records = new FSRecord[maxRecordsToInsert];

    for (int i = 0; i < records.length; i++) {
      final int recordId = allocateRecordAndCheckConsistency(storage);
      records[i] = generateRecordFields(recordId);
      recordsUpdateMethod.updateInStorage(records[i], storage);
    }

    assertEquals(
      records.length,
      storage.recordsCount(),
      "storage.recordsCount() should be == number of inserted records"
    );

    final Map<FSRecord, FSRecord> incorrectlyReadBackRecords = new HashMap<>();
    for (final FSRecord recordOriginal : records) {
      final FSRecord recordReadBack = FSRecord.readFromStorage(storage, recordOriginal.id);
      if (!recordOriginal.equalsExceptModCount(recordReadBack)) {
        incorrectlyReadBackRecords.put(recordOriginal, recordReadBack);
      }
    }

    if (!incorrectlyReadBackRecords.isEmpty()) {
      fail("Records read back should be all equal to their originals, but " + incorrectlyReadBackRecords.size() +
           " different: \n" +
           incorrectlyReadBackRecords.entrySet().stream()
             .sorted(comparing(e -> e.getKey().id))
             .map(e -> e.getKey() + "\n" + e.getValue())
             .collect(joining("\n"))
      );
    }
  }

  @Test
  public void processRecords_reportsAllRecordsIdWrittenBefore() throws Exception {
    final FSRecord[] records = new FSRecord[maxRecordsToInsert];

    final IntSet recordIdsWritten = new IntOpenHashSet();
    for (int i = 0; i < records.length; i++) {
      final int recordId = allocateRecordAndCheckConsistency(storage);
      records[i] = generateRecordFields(recordId);
      recordsUpdateMethod.updateInStorage(records[i], storage);

      recordIdsWritten.add(recordId);
    }

    assertEquals(
      records.length,
      storage.recordsCount(),
      "storage.recordsCount() should be == number of inserted records"
    );

    final IntSet recordIdsReadBack = new IntOpenHashSet();
    storage.processAllRecords((fileId, nameId, flags, parentId, attributeRecordId, contentId, corrupted) -> {
      recordIdsReadBack.add(fileId);
    });

    if (!recordIdsReadBack.equals(recordIdsWritten)) {
      final int[] missedIds = recordIdsWritten.intStream()
        .filter(id -> !recordIdsReadBack.contains(id))
        .sorted().toArray();
      final int[] excessiveIds = recordIdsReadBack.intStream()
        .filter(id -> !recordIdsWritten.contains(id))
        .sorted().toArray();
      fail("fileIds written and read back should be the same, but: \n" +
           "\tmissed ids:    " + Arrays.toString(missedIds) + ", \n" +
           "\texcessive ids: " + Arrays.toString(excessiveIds));
    }

    assertEquals(
      recordIdsReadBack,
      recordIdsWritten
    );
  }

  @Test
  public void markModified_JustIncrementsRecordVersion_OtherRecordFieldsAreUnchanged() throws Exception {
    final FSRecord[] recordsToInsert = new FSRecord[maxRecordsToInsert];

    for (int i = 0; i < recordsToInsert.length; i++) {
      final int recordId = allocateRecordAndCheckConsistency(storage);
      recordsToInsert[i] = generateRecordFields(recordId);
      recordsUpdateMethod.updateInStorage(recordsToInsert[i], storage);
    }

    final FSRecord[] recordsReadBack = new FSRecord[maxRecordsToInsert];
    for (int i = 0; i < recordsToInsert.length; i++) {
      recordsReadBack[i] = FSRecord.readFromStorage(storage, recordsToInsert[i].id);
    }

    for (FSRecord record : recordsReadBack) {
      storage.markRecordAsModified(record.id);
    }

    final Map<FSRecord, FSRecord> incorrectlyReadBackRecords = new HashMap<>();
    for (final FSRecord recordReadBack : recordsReadBack) {
      final FSRecord recordReadBackAgain = FSRecord.readFromStorage(storage, recordReadBack.id);
      assertTrue(
        recordReadBackAgain.modCount > recordReadBack.modCount,
        "Record.modCount was increased by .markRecordAsModified"
      );
      //...but everything else in the record is unchanged:
      if (!recordReadBack.equalsExceptModCount(recordReadBackAgain)) {
        incorrectlyReadBackRecords.put(recordReadBack, recordReadBack);
      }
    }

    if (!incorrectlyReadBackRecords.isEmpty()) {
      fail("Records read back should be all equal to their originals, but " + incorrectlyReadBackRecords.size() +
           " different: \n" +
           incorrectlyReadBackRecords.entrySet().stream()
             .sorted(comparing(e -> e.getKey().id))
             .map(e -> e.getKey() + "\n" + e.getValue())
             .collect(joining("\n"))
      );
    }
  }


  @Test
  public void allocateRecord_makesStorageDirty() throws Exception {
    assertFalse(storage.isDirty(),
                "Expect storage to be clean initially");
    storage.allocateRecord();
    assertTrue(storage.isDirty(),
               "Expect storage to be dirty after .allocateRecord()");
  }

  @Test
  public void allocatedRecord_hasNonZeroModCount() throws Exception {
    int recordId = storage.allocateRecord();

    int recordModCount = storage.getModCount(recordId);
    assertTrue(recordModCount > 0,
               "New record must have modCount assigned (>0), but: " + recordModCount);
  }

  @Test
  public void cleanRecord_makesStorageDirty() throws Exception {
    int recordId = storage.allocateRecord();
    storage.setParent(recordId, 1);//just some random modification
    storage.force();
    assertFalse(storage.isDirty(),
                "Expect storage to be !dirty after flush");

    storage.cleanRecord(recordId);
    assertTrue(storage.isDirty(),
               "Expect storage to be dirty after .cleanRecord()");
  }


  @Test
  public void manyRecordsWritten_MultiThreadedWithoutContention_CouldBeReadBackUnchanged() throws Exception {
    final FSRecord[] records = new FSRecord[maxRecordsToInsert];

    for (int i = 0; i < records.length; i++) {
      final int recordId = allocateRecordAndCheckConsistency(storage);
      records[i] = generateRecordFields(recordId);
    }

    final int threadsCount = Runtime.getRuntime().availableProcessors();

    final Thread[] threads = new Thread[threadsCount];
    for (int i = 0; i < threads.length; i++) {
      final int threadNo = i;
      threads[threadNo] = new Thread(() -> {
        //each thread updates own subset of all records:
        for (int recordNo = threadNo; recordNo < records.length; recordNo += threadsCount) {
          try {
            final FSRecord record = records[recordNo];
            recordsUpdateMethod.updateInStorage(record, storage);
          }
          catch (IOException e) {
            ExceptionUtil.rethrow(e);
          }
        }
      }, "updater-" + threadNo);
    }
    for (Thread thread : threads) {
      thread.start();
    }

    for (Thread thread : threads) {
      thread.join();
    }

    for (int i = 0; i < records.length; i++) {
      final FSRecord recordOriginal = records[i];
      final FSRecord recordReadBack = FSRecord.readFromStorage(storage, recordOriginal.id);
      assertEqualExceptModCount("[" + i + "]: fields inserted and fields read back by same ID should be equal",
                                recordOriginal,
                                recordReadBack
      );
    }
  }

  @Test
  public void manyRecordsWritten_MultiThreadedWithHighContention_CouldBeReadBackUnchanged() throws Exception {
    final FSRecord[] records = new FSRecord[maxRecordsToInsert];

    for (int i = 0; i < records.length; i++) {
      final int recordId = allocateRecordAndCheckConsistency(storage);
      records[i] = generateRecordFields(recordId);
    }

    final int threadsCount = Runtime.getRuntime().availableProcessors();

    final Thread[] threads = new Thread[threadsCount];
    for (int threadNo = 0; threadNo < threads.length; threadNo++) {
      threads[threadNo] = new Thread(() -> {
        //each thread updates each record (so each record is updated threadCount times):
        for (FSRecord record : records) {
          try {
            recordsUpdateMethod.updateInStorage(record, storage);
          }
          catch (IOException e) {
            ExceptionUtil.rethrow(e);
          }
        }
      }, "updater-" + threadNo);
    }

    for (Thread thread : threads) {
      thread.start();
    }

    for (Thread thread : threads) {
      thread.join();
    }

    for (int i = 0; i < records.length; i++) {
      final FSRecord recordOriginal = records[i];
      final FSRecord recordReadBack = FSRecord.readFromStorage(storage, recordOriginal.id);
      assertEqualExceptModCount("[" + i + "]: fields inserted and fields read back by same ID should be equal", recordOriginal,
                                recordReadBack
      );
    }
  }

  @Test
  public void manyRecordsWritten_DoesntOverrideHeaderFields() throws Exception {
    //Assign some storage.header fields and check the assigned values are not changed
    // after many records are inserted into storage:
    final int version = 1;
    storage.setVersion(version);
    final long createdTimestamp = storage.getTimestamp();

    final FSRecord[] records = new FSRecord[maxRecordsToInsert];
    for (int i = 0; i < records.length; i++) {
      final int recordId = allocateRecordAndCheckConsistency(storage);
      records[i] = generateRecordFields(recordId);
      recordsUpdateMethod.updateInStorage(records[i], storage);
    }

    assertEquals(
      version,
      storage.getVersion(),
      "storage.version must keep value assigned initially"
    );
    assertEquals(
      createdTimestamp,
      storage.getTimestamp(),
      "storage.timestamp must not change since initially"
    );
  }


  /* =================== PERSISTENCE: values are kept through close-and-reopen =============================== */

  @Test
  public void emptyStorageRemains_EmptyButHeaderFieldsStillRestored_AfterStorageClosedAndReopened() throws IOException {
    final int version = 10;

    storage.setVersion(version);
    final int globalModCount = storage.getGlobalModCount();
    assertTrue(storage.isDirty(),
               "Storage must be 'dirty' after few header fields were written");

    final long recordsCountBeforeClose = storage.recordsCount();
    assertEquals(0,
                 recordsCountBeforeClose,
                 "No records were allocated yet"
    );

    //close storage, and reopen from same file again:
    storage.close();
    final T storageReopened = openStorage(storagePath);
    storage = storageReopened;//for tearDown to successfully close it

    //now re-read values from re-opened storage:
    assertFalse(storageReopened.isDirty(), "Storage must be !dirty since no modifications since open");
    assertEquals(globalModCount, storageReopened.getGlobalModCount(), "globalModCount");
    assertEquals(version, storageReopened.getVersion(), "version");
    assertTrue(storageReopened.wasClosedProperly(), "wasClosedProperly");
    assertTrue(storageReopened.wasAlwaysClosedProperly(), "wasAlwaysClosedProperly");
    assertEquals(recordsCountBeforeClose, storageReopened.recordsCount(), "recordsCountBeforeClose");
  }

  @Test
  public void singleWrittenRecord_CouldBeReadBackUnchanged_AfterStorageClosedAndReopened() throws Exception {
    final int recordId = allocateRecordAndCheckConsistency(storage);
    final FSRecord recordWritten = generateRecordFields(recordId);
    recordsUpdateMethod.updateInStorage(recordWritten, storage);

    storage.close();
    final T storageReopened = openStorage(storagePath);
    storage = storageReopened;//for tearDown to successfully close it

    assertEquals(1,
                 storage.recordsCount(),
                 "Records count should be still 1 after re-open"
    );
    final FSRecord recordReadBack = FSRecord.readFromStorage(storage, recordId);
    assertEqualExceptModCount("Record written should be read back as-is", recordWritten, recordReadBack);
  }

  @Test
  public void globalStorageModCount_ShouldNotChange_OnForceAndClose() throws IOException {
    int modCountBefore = storage.getGlobalModCount();
    storage.force();
    assertEquals(modCountBefore,
                 storage.getGlobalModCount(),
                 "globalModCount should not change with .force()");
    storage.close();
    final T storageReopened = openStorage(storagePath);
    storage = storageReopened;//for tearDown to successfully close it
    assertEquals(modCountBefore,
                 storage.getGlobalModCount(),
                 "globalModCount should not change with .close()");
  }

  @Test
  public void errorsAccumulated_RestoredAfterReopen() throws IOException {
    int errorsWritten = 42;

    storage.setErrorsAccumulated(errorsWritten);
    storage.close();

    final T storageReopened = openStorage(storagePath);
    storage = storageReopened;//for tearDown to successfully close it
    assertEquals(errorsWritten,
                 storage.getErrorsAccumulated(),
                 "errorsAccumulated must be restored");
  }

  @Test
  public void flags_RestoredAfterReopen() throws IOException {
    int flags = PersistentFSHeaders.Flags.FLAGS_DEFRAGMENTATION_REQUESTED;

    //set the flag:
    storage.updateFlags(/*flagsToAdd: */ flags, /*flagsToRemove: */ 0);
    storage.close();

    storage = openStorage(storagePath);//for tearDown to successfully close it
    assertEquals(flags,
                 storage.getFlags(),
                 ".flags must be restored");

    //clean the flag:
    storage.updateFlags(/*flagsToAdd: */ 0, /*flagsToRemove: */ flags);
    storage.close();

    storage = openStorage(storagePath);//for tearDown to successfully close it
    assertEquals(0,
                 storage.getFlags(),
                 ".flags must be restored");
  }


  @Test
  public void allocatedRecordId_CouldBeAlwaysWritten_EvenInMultiThreadedEnv() throws Exception {
    //RC: there are EA reports with 'fileId ... outside of allocated range ...' exception
    //    _just after recordId was allocated_. So the test checks there are no concurrency errors
    //    that could leads to that:
    int CPUs = Runtime.getRuntime().availableProcessors();
    int recordsPerThread = maxRecordsToInsert / CPUs;
    try (ExecutorService pool = Executors.newFixedThreadPool(CPUs)) {
      Callable<Object> insertingRecordsTask = () -> {
        for (int i = 0; i < recordsPerThread; i++) {
          int recordId = allocateRecordAndCheckConsistency(storage);
          storage.setParent(recordId, 1);
          storage.updateNameId(recordId, 11);
          storage.setContentRecordId(recordId, 12);
          storage.setAttributeRecordId(recordId, 13);
          storage.setFlags(recordId, PersistentFS.Flags.MUST_RELOAD_LENGTH);
        }
        return null;
      };
      List<Future<Object>> futures = IntStream.range(0, CPUs)
        .mapToObj(i -> insertingRecordsTask)
        .map(pool::submit)
        .toList();
      for (Future<Object> future : futures) {
        future.get();//give a chance to deliver exception
      }
    }
  }


  @AfterEach
  public void tearDown() throws Exception {
    if (storage != null) {
      storage.close();
    }
  }


  // ========================== INFRASTRUCTURE ===============================================================

  /**
   * Plain data holder
   */
  public static final class FSRecord {
    public final int id;

    public int parentRef;
    public int nameRef;
    public @PersistentFS.Attributes int flags;
    public int attributeRef;
    public int contentRef;
    public long timestamp;
    public int modCount;
    public long length;

    public static FSRecord readFromStorage(final PersistentFSRecordsStorage storage,
                                           final int recordId) throws IOException {
      return new FSRecord(recordId,
                          storage.getParent(recordId),
                          storage.getNameId(recordId),
                          storage.getFlags(recordId),
                          storage.getAttributeRecordId(recordId),
                          storage.getContentRecordId(recordId),
                          storage.getTimestamp(recordId),
                          storage.getModCount(recordId),
                          storage.getLength(recordId)
      );
    }

    public FSRecord(final int id,
                    final int parentRef,
                    final int nameRef,
                    @PersistentFS.Attributes final int flags,
                    final int attributeRef,
                    final int contentRef,
                    final long timestamp,
                    final int modCount,
                    final long length) {
      this.id = id;
      this.parentRef = parentRef;
      this.nameRef = nameRef;
      this.flags = flags;
      this.attributeRef = attributeRef;
      this.contentRef = contentRef;
      this.timestamp = timestamp;
      this.modCount = modCount;
      this.length = length;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (o == null || getClass() != o.getClass()) return false;

      FSRecord record = (FSRecord)o;

      if (id != record.id) return false;
      if (parentRef != record.parentRef) return false;
      if (nameRef != record.nameRef) return false;
      if (flags != record.flags) return false;
      if (attributeRef != record.attributeRef) return false;
      if (contentRef != record.contentRef) return false;
      if (timestamp != record.timestamp) return false;
      if (modCount != record.modCount) return false;
      if (length != record.length) return false;

      return true;
    }

    public boolean equalsExceptModCount(FSRecord other) {
      if (this == other) return true;
      if (other == null) return false;

      if (id != other.id) return false;
      if (parentRef != other.parentRef) return false;
      if (nameRef != other.nameRef) return false;
      if (flags != other.flags) return false;
      if (attributeRef != other.attributeRef) return false;
      if (contentRef != other.contentRef) return false;
      if (timestamp != other.timestamp) return false;
      if (length != other.length) return false;

      return true;
    }

    @Override
    public int hashCode() {
      int result = id;
      result = 31 * result + parentRef;
      result = 31 * result + nameRef;
      result = 31 * result + flags;
      result = 31 * result + attributeRef;
      result = 31 * result + contentRef;
      result = 31 * result + Long.hashCode(timestamp);
      result = 31 * result + modCount;
      result = 31 * result + Long.hashCode(length);
      return result;
    }

    @Override
    public String toString() {
      return "FSRecord{" +
             "id=" + id +
             ", parentRef=" + parentRef +
             ", nameRef=" + nameRef +
             ", flags=" + flags +
             ", attributeRef=" + attributeRef +
             ", contentRef=" + contentRef +
             ", timestamp=" + timestamp +
             ", length=" + length +
             ", modCount=" + modCount +
             '}';
    }
  }

  @NotNull
  private static FSRecord generateRecordFields(int recordId) {
    final ThreadLocalRandom rnd = ThreadLocalRandom.current();
    //noinspection MagicConstant
    return new FSRecord(
      recordId,
      rnd.nextInt(0, recordId),
      rnd.nextInt(1, Integer.MAX_VALUE),//nameId should be >0
      rnd.nextInt(),
      rnd.nextInt(0, Integer.MAX_VALUE),//attributeRecordId should be >=0
      rnd.nextInt(0, Integer.MAX_VALUE),
      //rnd.nextBoolean() ? System.currentTimeMillis() : Long.MAX_VALUE,
      System.currentTimeMillis(),
      -1,
      Long.MAX_VALUE
      //rnd.nextBoolean() ? rnd.nextLong(0, Long.MAX_VALUE) : Long.MAX_VALUE //check extreme long values
    );
  }

  private static void assertEqualExceptModCount(String message,
                                                FSRecord recordOriginal,
                                                FSRecord recordReadBack) {
    assertTrue(recordOriginal.equalsExceptModCount(recordReadBack),
               message + "\n" +
               "\toriginal:  " + recordOriginal + "\n" +
               "\tread back: " + recordReadBack + "\n");
  }

  private static int allocateRecordAndCheckConsistency(PersistentFSRecordsStorage storage) throws IOException {
    int newRecordId = storage.allocateRecord();

    int nameId = storage.getNameId(newRecordId);
    int contentId = storage.getContentRecordId(newRecordId);
    int attributeRecordId = storage.getAttributeRecordId(newRecordId);
    int flags = storage.getFlags(newRecordId);
    int parentId = storage.getParent(newRecordId);
    long timestamp = storage.getTimestamp(newRecordId);
    long length = storage.getLength(newRecordId);
    if (nameId != NULL_NAME_ID || contentId != DataEnumerator.NULL_ID || attributeRecordId != DataEnumerator.NULL_ID
        || parentId != PersistentFSRecordsStorage.NULL_ID
        || flags != 0 || timestamp != 0 || length != 0) {
      throw new AssertionError(
        "new record (id: " + nameId + ") must be empty, but it has non-empty fields: " +
        "nameId= " + nameId + ", contentId=" + contentId + ", attributeId=" + attributeRecordId + ", " +
        "parentId=" + parentId + ", flags=" + flags + ", timestamp=" + timestamp + ", length=" + length
      );
    }
    return newRecordId;
  }

  /**
   * Newly implemented storages provide experimental APIs for 'per-record' updates, but default API
   * should also be tested -- hence specific API variant to test is abstracted out, and could be
   * plugged in by subclasses
   */
  public interface UpdateAPIMethod {
    void updateInStorage(FSRecord record,
                         PersistentFSRecordsStorage storage) throws IOException;
  }

  public static final UpdateAPIMethod DEFAULT_API_UPDATE_METHOD = new UpdateAPIMethod() {
    @Override
    public void updateInStorage(FSRecord record, PersistentFSRecordsStorage storage) throws IOException {
      storage.setParent(record.id, record.parentRef);
      storage.updateNameId(record.id, record.nameRef);
      storage.setFlags(record.id, record.flags);
      storage.setAttributeRecordId(record.id, record.attributeRef);
      storage.setContentRecordId(record.id, record.contentRef);
      storage.setTimestamp(record.id, record.timestamp);
      storage.setLength(record.id, record.length);
    }

    @Override
    public String toString() {
      return "DEFAULT_API_UPDATE_METHOD";
    }
  };

  public static final UpdateAPIMethod MODERN_API_UPDATE_METHOD = new UpdateAPIMethod() {
    @Override
    public void updateInStorage(FSRecord record, PersistentFSRecordsStorage storage) throws IOException {
      storage.updateRecord(record.id, updatableRecordView -> {
        updatableRecordView.setParent(record.parentRef);
        updatableRecordView.setNameId(record.nameRef);
        updatableRecordView.setFlags(record.flags);
        updatableRecordView.setAttributeRecordId(record.attributeRef);
        updatableRecordView.setContentRecordId(record.contentRef);
        updatableRecordView.setTimestamp(record.timestamp);
        updatableRecordView.setLength(record.length);
        return true;
      });
    }

    @Override
    public String toString() {
      return "MODERN_API_UPDATE_METHOD";
    }
  };
}
