// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.appendonlylog;

import com.intellij.openapi.util.IntRef;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.ContentTooBigException;
import com.intellij.platform.util.io.storages.StorageTestingUtils;
import com.intellij.util.io.IOUtil;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class AppendOnlyLogOverMMappedFileTest {


  @TempDir
  public Path temporaryFolder;

  private static final int ENOUGH_RECORDS = 1 << 20;

  private static final int MAX_RECORD_SIZE = 1024;

  private static final int THREADS_COUNT = 8;

  /** Make page smaller to increase the chance of page-border issues to manifest */
  private static final int PAGE_SIZE = 1 << 18;

  /** we could open >1 log -- just keep all them in the list, to closeAndClean() afterwards */
  private static final List<AppendOnlyLogOverMMappedFile> openedLogs = new ArrayList<>();

  private AppendOnlyLogOverMMappedFile appendOnlyLog;


  @BeforeEach
  public void setUp() throws IOException {
    assertEquals(0,
                 ENOUGH_RECORDS % THREADS_COUNT,
                 "THREADS_COUNT(" + THREADS_COUNT + ") must divide ENOUGH_RECORDS(" + ENOUGH_RECORDS + ")");


    Path tempDir = Files.createTempDirectory(temporaryFolder, "junit");
    Path storageFile = tempDir.resolve("appendOnlyLog");
    appendOnlyLog = openLog(storageFile);
  }

  @AfterEach
  public void tearDown() throws IOException {
    for (AppendOnlyLogOverMMappedFile log : openedLogs) {
      log.closeAndUnsafelyUnmap();
    }
    for (AppendOnlyLogOverMMappedFile log : openedLogs) {
      log.closeAndClean();
    }
  }


  @Test
  public void singleRecordWritten_CouldBeReadBackAsIs() throws Exception {
    String dataToWrite = "test data";
    long recordId = appendOnlyLog.append(dataToWrite.getBytes(UTF_8));
    String dataReadBack = appendOnlyLog.read(recordId, AppendOnlyLogOverMMappedFileTest::readString);
    assertEquals(dataToWrite,
                 dataReadBack,
                 "Data written must be the data read back");
  }

  @Test
  public void singleRecordWritten_CouldBeReadBackAsIs_viaForEach() throws Exception {
    String dataToWrite = "test data";
    appendOnlyLog.append(dataToWrite.getBytes(UTF_8));
    Ref<String> dataReadBackRef = new Ref<>();
    appendOnlyLog.forEachRecord((id, buffer) -> {
      dataReadBackRef.set(readString(buffer));
      return true;
    });
    assertEquals(dataToWrite,
                 dataReadBackRef.get(),
                 "Data written must be the data read back");
  }

  @Test
  public void manyRecordsWritten_CouldBeReadBackAsIs() throws Exception {
    String[] stringsToWrite = generateRandomStrings(ENOUGH_RECORDS);

    long[] recordsIds = writeRecords(stringsToWrite);

    checkRecordsReadBack(recordsIds, stringsToWrite);
  }

  @Test
  public void manyRecordsWritten_MultiThreaded_CouldBeReadBackAsIs() throws Exception {
    String[] stringsToWrite = generateRandomStrings(ENOUGH_RECORDS);

    long[] recordsIds = writeRecords_MultiThreaded(stringsToWrite, THREADS_COUNT);

    checkRecordsReadBack(recordsIds, stringsToWrite);
    assertEquals(
      recordsIds.length,
      appendOnlyLog.recordsCount(),
      "Expect .recordsCount() to return number of records just inserted"
    );
  }

  @Test
  public void manyRecordsWritten_CouldBeReadBackAsIs_viaForEach() throws Exception {
    String[] stringsToWrite = generateRandomStrings(ENOUGH_RECORDS);

    long[] recordIds = writeRecords(stringsToWrite);

    checkRecordsReadBack_ViaForEach(recordIds, stringsToWrite);
  }

  @Test
  public void manyRecordsWritten_MultiThreaded_CouldBeReadBackAsIs_viaForEach() throws Exception {
    String[] stringsToWrite = generateRandomStrings(ENOUGH_RECORDS);

    long[] recordsIds = writeRecords_MultiThreaded(stringsToWrite, THREADS_COUNT);

    checkRecordsReadBack_ViaForEach(recordsIds, stringsToWrite);

    assertEquals(
      recordsIds.length,
      appendOnlyLog.recordsCount(),
      "Expect .recordsCount() to return number of records just inserted"
    );
  }

  @Test
  public void manyRecordsWritten_AfterReopen_CouldBeReadBackAsIs() throws Exception {
    String[] stringsToWrite = generateRandomStrings(ENOUGH_RECORDS);

    long[] recordsIds = writeRecords(stringsToWrite);

    appendOnlyLog.close();
    appendOnlyLog = openLog(appendOnlyLog.storagePath());

    checkRecordsReadBack(recordsIds, stringsToWrite);
  }

  @Test
  public void manyRecordsWritten_AfterReopen_CouldBeReadBackAsIs_viaForEach() throws Exception {
    String[] stringsToWrite = generateRandomStrings(ENOUGH_RECORDS);

    long[] recordsIds = writeRecords(stringsToWrite);

    appendOnlyLog.close();
    appendOnlyLog = openLog(appendOnlyLog.storagePath());

    checkRecordsReadBack_ViaForEach(recordsIds, stringsToWrite);
  }

  @Test
  public void userDefinedHeaderFields_AreRestoredAfterReopen() throws Exception {
    int userFieldsCount = 6;
    for (int fieldNo = 0; fieldNo < userFieldsCount; fieldNo++) {
      appendOnlyLog.setUserDefinedHeaderField(fieldNo, fieldNo + 1);
    }

    Path storagePath = appendOnlyLog.storagePath();
    appendOnlyLog.close();
    appendOnlyLog = openLog(storagePath);

    for (int fieldNo = 0; fieldNo < userFieldsCount; fieldNo++) {
      assertEquals(fieldNo + 1, appendOnlyLog.getUserDefinedHeaderField(fieldNo));
    }
    assertThrows(IndexOutOfBoundsException.class, () -> appendOnlyLog.getUserDefinedHeaderField(-1));
    assertThrows(IndexOutOfBoundsException.class, () -> appendOnlyLog.getUserDefinedHeaderField(userFieldsCount));
  }


  @Test
  public void hugeRecordsWritten_CouldBeReadBackAsIs() throws Exception {
    //Test page-border issues: generate strings of size ~= pageSize
    int headerSize = Integer.BYTES;
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    String[] stringsToWrite = Stream.generate(
        () -> StorageTestingUtils.randomString(rnd, PAGE_SIZE + rnd.nextInt(-16, -headerSize))
      )
      .limit(128)
      .toArray(String[]::new);

    long[] recordsIds = writeRecords(stringsToWrite);

    checkRecordsReadBack(recordsIds, stringsToWrite);
  }

  @Test
  public void hugeRecordsWritten_AfterReopen_CouldBeReadBackAsIs() throws Exception {
    //Test page-border issues: generate strings of size ~= pageSize
    int headerSize = Integer.BYTES;
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    String[] stringsToWrite = Stream.generate(
        () -> StorageTestingUtils.randomString(rnd, PAGE_SIZE + rnd.nextInt(-16, -headerSize))
      )
      .limit(128)
      .toArray(String[]::new);

    long[] recordsIds = writeRecords(stringsToWrite);

    appendOnlyLog.close();
    appendOnlyLog = openLog(appendOnlyLog.storagePath());

    checkRecordsReadBack(recordsIds, stringsToWrite);
  }

  @Test
  public void hugeRecordsWritten_CouldBeReadBackAsIs_viaForEach() throws Exception {
    //Test page-border issues: generate strings of size ~= pageSize
    int headerSize = Integer.BYTES;
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    String[] stringsToWrite = Stream.generate(
        () -> StorageTestingUtils.randomString(rnd, PAGE_SIZE + rnd.nextInt(-16, -headerSize))
      )
      .limit(128)
      .toArray(String[]::new);

    long[] recordsIds = writeRecords(stringsToWrite);

    checkRecordsReadBack_ViaForEach(recordsIds, stringsToWrite);

    assertEquals(
      recordsIds.length,
      appendOnlyLog.recordsCount(),
      "Expect .recordsCount() to return number of records just inserted"
    );
  }

  @Test
  public void hugeRecordsWritten_AfterReopen_CouldBeReadBackAsIs_viaForEach() throws Exception {
    //Test page-border issues: generate strings of size ~= pageSize
    int headerSize = Integer.BYTES;
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    String[] stringsToWrite = Stream.generate(
        () -> StorageTestingUtils.randomString(rnd, PAGE_SIZE + rnd.nextInt(-16, -headerSize))
      )
      .limit(128)
      .toArray(String[]::new);

    long[] recordsIds = writeRecords(stringsToWrite);

    appendOnlyLog.close();
    appendOnlyLog = openLog(appendOnlyLog.storagePath());

    checkRecordsReadBack_ViaForEach(recordsIds, stringsToWrite);

    assertEquals(
      recordsIds.length,
      appendOnlyLog.recordsCount(),
      "Expect .recordsCount() to return number of records inserted before re-open"
    );
  }


  @Test
  public void logFailsToAppendPayload_LargerOrEqualsToPageSize() throws IOException {
    int headerSize = Integer.BYTES;

    //Must be OK: max payload size to fit a page
    appendOnlyLog.append(_ -> {}, PAGE_SIZE - headerSize);

    assertThrows(
      ContentTooBigException.class,
      () -> appendOnlyLog.append(_ -> {}, PAGE_SIZE - headerSize + 1),
      "Log must throws exception if full record (payload+header) doesn't fit into a page, "
    );
  }

  @Test
  public void closeIsSafeToCallTwice() throws IOException {
    appendOnlyLog.close();
    appendOnlyLog.close();
  }

  @Test
  public void closeAndClean_RemovesTheStorageFile() throws IOException {
    //RC: it is over-specification -- .closeAndClean() doesn't require to remove the file, only to clean the
    //    content so new storage opened on top of it will be as-new. But this is the current implementation
    //    of that spec:
    appendOnlyLog.closeAndClean();
    assertFalse(
      Files.exists(appendOnlyLog.storagePath()),
      "Storage file [" + appendOnlyLog.storagePath() + "] must not exist after .closeAndClean()"
    );
  }

  @Test
  public void customMagicWord_MakesLogReusableInsideAnotherFileFormat() throws IOException {
    int customMagicWord = IOUtil.asciiToMagicWord("TEST");
    Path storagePath = Files.createFile(temporaryFolder.resolve("customFormat"));

    AppendOnlyLogOverMMappedFile customLog = openLog(storagePath, customMagicWord);
    customLog.append("data".getBytes(UTF_8));
    customLog.close();

    openLog(storagePath, customMagicWord);
    assertThrows(
      IOException.class,
      () -> openLog(storagePath),
      "The default marker must not accept a file owned by another format"
    );
  }

  //Special/edge cases, regressions:


  @Test
  public void readingRecordWithNULL_ID_leadsToException() throws IOException {
    assertThrows(IllegalArgumentException.class, () -> {
      appendOnlyLog.read(0, buffer -> null);
    });
  }

  @Test
  public void readingRecordWithNegative_ID_leadsToException() throws IOException {
    assertThrows(IllegalArgumentException.class, () -> {
      appendOnlyLog.read(-1, buffer -> null);
    });
  }

  @Test
  public void singleEmptyRecordWritten_CouldBeReadBackAsIs() throws Exception {
    byte[] dataToWrite = new byte[0];
    long recordId = appendOnlyLog.append(dataToWrite);
    byte[] dataReadBack = appendOnlyLog.read(recordId, AppendOnlyLogOverMMappedFileTest::readBytes);
    assertArrayEquals(dataToWrite,
                      dataReadBack,
                      "Data written must be the data read back");
  }

  @Test
  public void singleEmptyRecordWritten_CouldBeReadBackAsIs_viaForEach() throws Exception {
    byte[] dataToWrite = {};
    appendOnlyLog.append(dataToWrite);
    Ref<byte[]> dataReadBackRef = new Ref<>();
    appendOnlyLog.forEachRecord((id, segment) -> {
      dataReadBackRef.set(readBytes(segment));
      return true;
    });
    assertArrayEquals(dataToWrite,
                      dataReadBackRef.get(),
                      "Data written must be the data read back");
  }

  @Test
  public void ifEmptyRecordIsLastOnPage_itStillCouldBeReadBack() throws IOException {
    //Regression: (if recordPayload=0 && record is last on the page) => such record was skipped by .forEach()
    //            ('cos mistreated as 32b-alignment record):

    int roomOnFirstPage = PAGE_SIZE - AppendOnlyLogOverMMappedFile.HeaderLayout.HEADER_SIZE;

    byte[] recordAlmostFillUpFirstPage = new byte[roomOnFirstPage - 4 - 4];
    byte[] emptyRecord = new byte[0];
    appendOnlyLog.append(recordAlmostFillUpFirstPage);

    long emptyRecordId = appendOnlyLog.append(emptyRecord);
    byte[] emptyRecordReadBack = appendOnlyLog.read(emptyRecordId, AppendOnlyLogOverMMappedFileTest::readBytes);
    assertArrayEquals(
      emptyRecord,
      emptyRecordReadBack,
      "Empty record must be successfully read back by id"
    );


    ArrayList<byte[]> records = new ArrayList<>();
    appendOnlyLog.forEachRecord((recordId, buffer) -> {
      records.add(readBytes(buffer));
      return true;
    });
    assertEquals(
      2,
      records.size(),
      "2 records must be read by .forEach()"
    );
    assertArrayEquals(
      recordAlmostFillUpFirstPage,
      records.get(0),
      "Filling record must be successfully read back via .forEach()"
    );
    assertArrayEquals(
      emptyRecord,
      records.get(1),
      "Empty record must be successfully read back via .forEach()"
    );
  }

  //TODO test for recordId=NULL_ID processing (exception?)
  //TODO test for recordId=(padding record) processing (could happen after recovery)

  //====================== infrastructure: ===========================================================================

  private void checkRecordsReadBack_ViaForEach(long[] recordsIds,
                                               String[] stringsWritten) throws IOException {
    Long2ObjectOpenHashMap<Object> idToStringWritten = new Long2ObjectOpenHashMap<>();
    for (int i = 0; i < recordsIds.length; i++) {
      idToStringWritten.put(recordsIds[i], stringsWritten[i]);
    }
    IntRef i = new IntRef(0);
    appendOnlyLog.forEachRecord((recordId, buffer) -> {
      String stringReadBack = readString(buffer);
      Object stringWritten = idToStringWritten.get(recordId);
      if (!stringReadBack.equals(stringWritten)) {
        assertEquals(stringWritten,
                     stringReadBack,
                     "[" + i + "]: data written[recordId: " + recordId + "] must be the data read back[recordId: " + recordId + "]");
      }

      i.inc();
      return true;
    });
  }

  private void checkRecordsReadBack(long[] recordsIds,
                                    String[] stringsWritten) throws IOException {
    for (int i = 0; i < recordsIds.length; i++) {
      long recordId = recordsIds[i];
      String stringReadBack = appendOnlyLog.read(recordId, AppendOnlyLogOverMMappedFileTest::readString);
      assertEquals(stringsWritten[i],
                   stringReadBack,
                   "[" + i + "]: data written must be the data read back");
    }
  }

  private long[] writeRecords(String[] stringsToWrite) throws IOException {
    long[] recordsIds = new long[stringsToWrite.length];
    for (int i = 0; i < stringsToWrite.length; i++) {
      final String toWrite = stringsToWrite[i];
      long recordId = appendOnlyLog.append(toWrite.getBytes(UTF_8));
      recordsIds[i] = recordId;
    }
    return recordsIds;
  }

  private long[] writeRecords_MultiThreaded(String[] stringsToWrite,
                                            int threadsCount) throws InterruptedException {
    long[] recordsIds = new long[stringsToWrite.length];
    ExecutorService pool = Executors.newFixedThreadPool(threadsCount);
    try {
      int recordsToWritePerThread = ENOUGH_RECORDS / threadsCount;
      for (int threadNo = 0; threadNo < threadsCount; threadNo++) {
        int finalThreadNo = threadNo;
        pool.submit((Callable<Void>)() -> {
          for (int recordNo = 0; recordNo < recordsToWritePerThread; recordNo++) {
            int index = recordsToWritePerThread * finalThreadNo + recordNo;
            String toWrite = stringsToWrite[index];
            long recordId = appendOnlyLog.append(toWrite.getBytes(UTF_8));
            recordsIds[index] = recordId;
          }
          return null;
        });
      }
    }
    finally {
      pool.shutdown();
      pool.awaitTermination(10, SECONDS);
    }
    return recordsIds;
  }

  private static @NotNull AppendOnlyLogOverMMappedFile openLog(@NotNull Path storageFile) throws IOException {
    AppendOnlyLogOverMMappedFile appendOnlyLog = AppendOnlyLogFactory
      .withDefaults()
      .pageSize(PAGE_SIZE)
      .ignoreDataFormatVersion()
      .open(storageFile);

    openedLogs.add(appendOnlyLog);

    return appendOnlyLog;
  }

  /** Opens a log with a marker that belongs to its containing file format. */
  private static @NotNull AppendOnlyLogOverMMappedFile openLog(@NotNull Path storageFile,
                                                               int magicWord) throws IOException {
    AppendOnlyLogOverMMappedFile appendOnlyLog = AppendOnlyLogFactory
      .withDefaults()
      .pageSize(PAGE_SIZE)
      .magicWord(magicWord)
      .ignoreDataFormatVersion()
      .open(storageFile);

    openedLogs.add(appendOnlyLog);

    return appendOnlyLog;
  }

  private static String[] generateRandomStrings(int stringsCount) {
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    return Stream.generate(() -> {
        return StorageTestingUtils.randomString(rnd, rnd.nextInt(0, MAX_RECORD_SIZE));
      })
      .limit(stringsCount)
      .toArray(String[]::new);
  }

  private static @NotNull String readString(@NotNull MemorySegment segment) {
    return new String(segment.toArray(JAVA_BYTE), UTF_8);
  }

  private static byte[] readBytes(@NotNull MemorySegment segment) {
    return segment.toArray(JAVA_BYTE);
  }
}
