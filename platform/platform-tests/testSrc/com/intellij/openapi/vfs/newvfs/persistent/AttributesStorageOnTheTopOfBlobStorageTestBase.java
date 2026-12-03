// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.openapi.util.io.FileTooBigException;
import com.intellij.platform.util.io.storages.blobstorage.RecordAlreadyDeletedException;
import com.intellij.util.IntPair;
import com.intellij.util.indexing.impl.IndexDebugProperties;
import com.intellij.util.io.blobstorage.StreamlinedBlobStorage;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.intellij.openapi.vfs.newvfs.persistent.AttributesStorageOnTheTopOfBlobStorageTestBase.AttributeRecord.newAttributeRecord;
import static com.intellij.openapi.vfs.newvfs.persistent.VFSAttributesStorage.INLINE_ATTRIBUTE_SMALLER_THAN;
import static com.intellij.openapi.vfs.newvfs.persistent.VFSAttributesStorage.NON_EXISTENT_ATTRIBUTE_RECORD_ID;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

public abstract class AttributesStorageOnTheTopOfBlobStorageTestBase {

  protected static final int PAGE_SIZE = 1 << 22;

  /** Not so many records because each of them could be up to 800k, which leads to OoM quite quickly */
  protected static final int ENOUGH_RECORDS = 1 << 15;
  /** Records # to try for large-records tests */
  protected static final int ENOUGH_BIG_RECORDS = 1 << 10;

  protected static final int ARBITRARY_FILE_ID = 157;
  protected static final int ARBITRARY_ATTRIBUTE_ID = AttributesStorageOverBlobStorage.MAX_SUPPORTED_ATTRIBUTE_ID - 1;


  @BeforeAll
  public static void beforeClass() throws Exception {
    IndexDebugProperties.DEBUG = true;
  }

  @TempDir
  protected Path temporaryFolder;


  protected Path storagePath;
  protected StreamlinedBlobStorage storage;

  protected AttributesStorageOverBlobStorage attributesStorage;

  protected Attributes attributes;

  @BeforeEach
  public void setUp() throws Exception {
    attributes = new Attributes();

    storagePath = Files.createTempFile(temporaryFolder, "junit", null);
    attributesStorage = openAttributesStorage(storagePath);
  }

  @AfterEach
  public void tearDown() throws Exception {
    closeStorage();
  }

  @Test
  public void nonInsertedRecordIsNotExistsInStorage() throws IOException {
    int nonInsertedRecordId = ThreadLocalRandom.current().nextInt(0, Integer.MAX_VALUE);
    AttributeRecord record = new AttributeRecord(nonInsertedRecordId, ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(16);
    assertFalse(
      record.existsInStorage(attributesStorage),
      "Not inserted record is not exists"
    );
  }

  @Test
  public void singleSmallRecordInserted_AreAllReportedExistInStorage_AndCouldBeReadBack() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(INLINE_ATTRIBUTE_SMALLER_THAN - 1);

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    assertTrue(
      attributes.existsInStorage(insertedRecord, attributesStorage),
      "Attribute just inserted must exist"
    );

    assertArrayEquals(
      insertedRecord.attributeBytes(),
      insertedRecord.readValueFromStorage(attributesStorage),
      "Attribute content could be read back as-is"
    );
  }

  @Test
  public void singleSmallRecordInserted_AreAllReportedExistInStorage_AndCouldBeReadBackRaw() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(INLINE_ATTRIBUTE_SMALLER_THAN - 1);

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    assertTrue(
      attributes.existsInStorage(insertedRecord, attributesStorage),
      "Attribute just inserted must exist"
    );

    assertArrayEquals(
      insertedRecord.attributeBytes(),
      insertedRecord.readValueFromStorageRaw(attributesStorage),
      "Attribute content could be read back as-is"
    );
  }

  @Test
  public void singleBigRecordInserted_ReportedExistInStorage_AndCouldBeReadBack() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(/*INLINE_ATTRIBUTE_SMALLER_THAN + 1*/maxAttributeValueSizeToTest());

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    assertTrue(
      insertedRecord.existsInStorage(attributesStorage),
      "Attribute just inserted must exist"
    );

    assertArrayEquals(
      insertedRecord.attributeBytes(),
      insertedRecord.readValueFromStorage(attributesStorage),
      "Attribute content could be read back as-is"
    );
  }

  @Test
  public void singleOverlyBigRecordInserted_FailsToBeInsert() throws IOException {
    //Check attributeSize > max supported record size of the storage:
    //maxAttributeValueSizeToTest() is too safe: it is guaranteed to be < max supported value of the storage, but
    // it is not guaranteed to be exactly == max supported value of the storage => use _underlying_ storage
    // .maxPayloadSupported() -- it is guaranteed to be overflow, since attributes storage adds its own record
    // header:
    int maxPayloadSupported = storage.maxPayloadSupported();
    for (int overlyBigAttributeSize : new int[]{
      maxPayloadSupported + 1,
      maxPayloadSupported * 3 / 2,
      maxPayloadSupported * 2}) {
      AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
        .withRandomAttributeBytes(overlyBigAttributeSize);

      try {
        attributes.insertOrUpdateRecord(record, attributesStorage);
        fail("Attribute(" + overlyBigAttributeSize + "b) > max supported size => must rejected");
      }
      catch (FileTooBigException ignore) {
        //OK, expected
      }
    }
  }

  @Test
  public void singleBigRecordInserted_ReportedExistInStorage_AndCouldBeReadBackRaw() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(/*INLINE_ATTRIBUTE_SMALLER_THAN + 1*/maxAttributeValueSizeToTest());

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    assertTrue(
      insertedRecord.existsInStorage(attributesStorage),
      "Attribute just inserted must exist"
    );

    assertArrayEquals(
      insertedRecord.attributeBytes(),
      insertedRecord.readValueFromStorageRaw(attributesStorage),
      "Attribute content could be read back as-is"
    );
  }

  @Test
  public void singleBigRecordInserted_ReportedExistInStorage_AndCouldBeReadBack_WithForEach() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(/*INLINE_ATTRIBUTE_SMALLER_THAN + 1*/ maxAttributeValueSizeToTest());

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    Long2ObjectMap<AttributeRecord> recordsReadWithForEach = readAllRecordsWithForEach(attributesStorage);
    assertEquals(
      1,
      recordsReadWithForEach.size(),
      "1 record must be read"
    );

    AttributeRecord recordRead = recordsReadWithForEach.get(insertedRecord.uniqueId());
    assertNotNull(recordRead,
                  insertedRecord + " must be read back");
    assertArrayEquals(recordRead.attributeBytes(),
                      insertedRecord.attributeBytes(),
                      insertedRecord + " must be read back with same content");
  }

  @Test
  public void fewAttributesInsertedForFile_AreAllReportedExistInStorage_AndCouldBeReadBack() throws IOException {
    AttributeRecord[] records = {
      newAttributeRecord(ARBITRARY_FILE_ID, 1)
        .withRandomAttributeBytes(16),
      newAttributeRecord(ARBITRARY_FILE_ID, 5)
        .withRandomAttributeBytes(64),
      newAttributeRecord(ARBITRARY_FILE_ID, 42)
        .withRandomAttributeBytes(128)
    };

    AttributeRecord[] insertedRecords = attributes.insertOrUpdateAll(records, attributesStorage);

    for (AttributeRecord insertedRecord : insertedRecords) {
      assertTrue(
        insertedRecord.existsInStorage(attributesStorage),
        insertedRecord + ": just inserted -> must exist"
      );
      assertArrayEquals(
        insertedRecord.attributeBytes(),
        insertedRecord.readValueFromStorage(attributesStorage),
        insertedRecord + ": content could be read back as-is"
      );
    }
  }

  @Test
  public void fewAttributesInsertedForFile_AreAllReportedExistInStorage_AndCouldBeReadBack_EvenAfterReload() throws IOException {
    int version = 47;
    attributesStorage.setVersion(version);

    AttributeRecord[] records = {
      newAttributeRecord(ARBITRARY_FILE_ID, 1)
        .withRandomAttributeBytes(16),
      newAttributeRecord(ARBITRARY_FILE_ID, 5)
        .withRandomAttributeBytes(64),
      newAttributeRecord(ARBITRARY_FILE_ID, 42)
        .withRandomAttributeBytes(128)
    };

    AttributeRecord[] insertedRecords = attributes.insertOrUpdateAll(records, attributesStorage);

    reopenAttributesStorage();

    assertEquals(
      version,
      attributesStorage.getVersion(),
      "Expect to read same version as was written"
    );

    for (AttributeRecord insertedRecord : insertedRecords) {
      assertTrue(
        insertedRecord.existsInStorage(attributesStorage),
        insertedRecord + ": just inserted -> must exist"
      );
      assertArrayEquals(
        insertedRecord.attributeBytes(),
        insertedRecord.readValueFromStorage(attributesStorage),
        insertedRecord + ": content could be read back as-is"
      );
      assertArrayEquals(
        insertedRecord.attributeBytes(),
        insertedRecord.readValueFromStorageRaw(attributesStorage),
        insertedRecord + ": content could be read back as-is (raw)"
      );
    }
  }

  @Test
  public void singleAttributeInsertedAndDeleted_IsNotExistInStorage() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(INLINE_ATTRIBUTE_SMALLER_THAN + 1);

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    assertTrue(
      insertedRecord.existsInStorage(attributesStorage),
      "Attribute just inserted must exist"
    );

    boolean deleted = attributes.deleteRecord(insertedRecord, attributesStorage);
    assertTrue(deleted,
               "Attribute must be deleted successfully");

    boolean exists = insertedRecord.existsInStorage(attributesStorage);
    assertFalse(
      exists,
      "Attribute just deleted must NOT exist"
    );
  }

  @Test
  public void singleAttributeInserted_CouldBeDeletedTwice_If_IGNORE_ALREADY_DELETED_ERRORS_Enabled() throws IOException {
    AttributeRecord record = newAttributeRecord(ARBITRARY_FILE_ID, ARBITRARY_ATTRIBUTE_ID)
      .withRandomAttributeBytes(INLINE_ATTRIBUTE_SMALLER_THAN + 1);

    AttributeRecord insertedRecord = attributes.insertOrUpdateRecord(record, attributesStorage);

    assertTrue(insertedRecord.existsInStorage(attributesStorage),
               "Attribute just inserted must exist"
    );

    boolean deleted = attributes.deleteRecord(insertedRecord, attributesStorage);
    assertTrue(deleted, "Attribute must be deleted successfully");
    boolean exists = insertedRecord.existsInStorage(attributesStorage);
    assertFalse(exists, "Attribute just deleted must NOT exist");

    if (AttributesStorageOverBlobStorage.IGNORE_ALREADY_DELETED_ERRORS) {
      boolean deletedSecondTime = attributesStorage.deleteAttributes(
        insertedRecord.recordId(),
        insertedRecord.fileId()
      );
      assertFalse(deletedSecondTime,
                  "Attribute is already deleted, must not be deleted on second attempt");
    }
    else {
      try {
        attributesStorage.deleteAttributes(
          insertedRecord.recordId(),
          insertedRecord.fileId()
        );
        fail("IGNORE_ALREADY_DELETED_ERRORS=false => must throw error on second attempt to delete already deleted record");
      }
      catch (RecordAlreadyDeletedException e) {
        //OK, it is expected to get an error if IGNORE_ALREADY_DELETED_ERRORS=false
      }
    }
  }

  @Test
  public void manyAttributesInserted_AreAllReportedExistInStorage_AndCouldBeReadBackAsIs() throws IOException {
    int maxAttributeValueSize = Short.MAX_VALUE / 2;
    int differentAttributesCount = 1024;
    Random rnd = ThreadLocalRandom.current();


    AttributeRecord[] records = generateManyRandomRecords(
      ENOUGH_RECORDS,
      differentAttributesCount,
      maxAttributeValueSize, rnd
    );

    AttributeRecord[] insertedRecords = attributes.insertOrUpdateAll(records, attributesStorage);


    for (AttributeRecord attributeRecord : insertedRecords) {
      assertTrue(
        attributes.existsInStorage(attributeRecord, attributesStorage),
        attributeRecord + " must exist"
      );
      assertArrayEquals(
        attributeRecord.attributeBytes(),
        attributeRecord.readValueFromStorage(attributesStorage)
      );
      assertArrayEquals(
        attributeRecord.attributeBytes(),
        attributeRecord.readValueFromStorageRaw(attributesStorage)
      );
    }
  }

  @Test
  public void manyAttributesInserted_CouldAllBeReadBackAsIs_WithForEach() throws IOException {
    int maxAttributeValueSize = maxAttributeValueSizeToTest();
    int differentAttributesCount = 1024;
    Random rnd = ThreadLocalRandom.current();

    AttributeRecord[] records = generateManyRandomRecords(
      ENOUGH_BIG_RECORDS,
      differentAttributesCount,
      maxAttributeValueSize, rnd
    );

    AttributeRecord[] recordsWritten = attributes.insertOrUpdateAll(records, attributesStorage);

    //RC: there is an issue with current .forEachAttribute() implementation: recordId supplied to callback is not always the same
    // as was used for (returned by) insert/update. This is because for dedicated records recordId reported to callback is an id
    // of _dedicated record_ -- because this is there attribute value is found during file scan-through -- while at insert phase it
    // would be _directory record_ id. This, surely, a surprise from a client PoV.
    // And surely, this could be fixed in the implementation, but with the cost: basically, we'll need to not report dedicated
    // records to the callback immediately, but keep track of them, and report them only after their 'parent' directory records
    // are met, hence 'true' recordId could be determined.
    // This is surely doable, but for now it seems an overkill to do that -- for the practical use cases of .forEachAttribute I
    // have in my mind now fileId and attributeId are important, but 'true' recordId is really not important.
    // Hence, here I decided to use .uniqueId() to match written records with the records read back, and delay more correct implementation
    // until the need for it satisfies its cost.

    Long2ObjectMap<AttributeRecord> recordsReadWithForEach = readAllRecordsWithForEach(attributesStorage);
    assertEquals(
      recordsReadWithForEach.size(),
      recordsWritten.length,
      "Same number of records must be read"
    );

    for (AttributeRecord recordWritten : recordsWritten) {
      AttributeRecord recordRead = recordsReadWithForEach.get(recordWritten.uniqueId());
      assertNotNull(recordRead,
                    recordWritten + " must be read back");
      assertArrayEquals(recordRead.attributeBytes(),
                        recordWritten.attributeBytes(),
                        recordWritten + " must be read back with same content");
    }
  }

  @Test
  public void manyAttributesInserted_AndDeleted_NotExistAnymore() throws IOException {
    int maxAttributeValueSize = Short.MAX_VALUE / 2;
    int differentAttributesCount = 1024;
    Random rnd = ThreadLocalRandom.current();

    AttributeRecord[] records = generateManyRandomRecords(
      ENOUGH_RECORDS,
      differentAttributesCount,
      maxAttributeValueSize, rnd
    );

    AttributeRecord[] insertedRecords = attributes.insertOrUpdateAll(records, attributesStorage);

    for (AttributeRecord insertedRecord : insertedRecords) {
      assertTrue(
        attributes.existsInStorage(insertedRecord, attributesStorage),
        insertedRecord + " must exist"
      );
    }

    for (AttributeRecord attributeRecord : records) {
      attributes.deleteRecord(attributeRecord, attributesStorage);
    }

    for (AttributeRecord attributeRecord : records) {
      assertFalse(
        attributes.existsInStorage(attributeRecord, attributesStorage),
        attributeRecord + " must NOT exist after being deleted"
      );
    }
  }

  @Test
  public void manyAttributesInserted_AndUpdatedOneByOne_CouldBeReadBackAsIs() throws IOException {
    //Here we check the behaviour of attribute which size crosses INLINE_ATTRIBUTE_MAX_SIZE border up/down
    // -> attribute will change storage format on size change, so let's check this:
    int maxAttributeValueSize = INLINE_ATTRIBUTE_SMALLER_THAN * 3;
    int differentAttributesCount = 1024;
    Random rnd = ThreadLocalRandom.current();

    AttributeRecord[] records = generateManyRandomRecords(
      ENOUGH_RECORDS,
      differentAttributesCount,
      maxAttributeValueSize, rnd
    );

    for (int i = 0; i < records.length; i++) {
      records[i] = attributes.insertOrUpdateRecord(records[i], attributesStorage);
      assertTrue(
        attributes.existsInStorage(records[i], attributesStorage),
        records[i] + " must exist after insert"
      );
    }


    for (int i = 0; i < records.length; i++) {
      AttributeRecord record = records[i];
      int attributeSize = record.attributeBytesLength;
      //grow small attributes, shrink big attributes:
      if (attributeSize <= INLINE_ATTRIBUTE_SMALLER_THAN) {
        record = record.withRandomAttributeBytes(rnd.nextInt(attributeSize, maxAttributeValueSize));
      }
      else {
        record = record.withRandomAttributeBytes(rnd.nextInt(0, attributeSize));
      }
      records[i] = attributes.insertOrUpdateRecord(record, attributesStorage);
    }
    attributes.updateAttributeRecordIds(records);

    for (int i = 0; i < records.length; i++) {
      AttributeRecord record = records[i];
      assertArrayEquals(
        record.attributeBytes(),
        record.readValueFromStorage(attributesStorage),
        "[" + i + "]" + record + " value must be read"
      );

      assertArrayEquals(
        record.attributeBytes(),
        record.readValueFromStorageRaw(attributesStorage),
        "[" + i + "]" + record + " value must be read (raw)"
      );
    }
  }

  @Test
  public void manySmallRecordInserted_AreAllReportedExistInStorage_AndCouldBeReadBack() throws IOException {
    int inlineAttributeSize = INLINE_ATTRIBUTE_SMALLER_THAN - 1;
    int fileId = ARBITRARY_FILE_ID;
    AttributeRecord[] records = IntStream.range(1, 101)
      .mapToObj(attributeId -> newAttributeRecord(fileId, attributeId)
        .withRandomAttributeBytes(inlineAttributeSize))
      .toArray(AttributeRecord[]::new);

    AttributeRecord[] insertedRecords = attributes.insertOrUpdateAll(records, attributesStorage);

    for (AttributeRecord insertedRecord : insertedRecords) {
      assertTrue(
        attributes.existsInStorage(insertedRecord, attributesStorage),
        "Attribute just inserted must exist"
      );
      assertArrayEquals(
        insertedRecord.readValueFromStorage(attributesStorage),
        insertedRecord.attributeBytes(),
        insertedRecord + " value must be read"
      );

      assertArrayEquals(
        insertedRecord.readValueFromStorageRaw(attributesStorage),
        insertedRecord.attributeBytes(),
        insertedRecord + " value must be read (raw)"
      );
    }
  }


  // ======================== infrastructure: ============================================================== //

  protected abstract AttributesStorageOverBlobStorage openAttributesStorage(@NotNull Path storagePath) throws IOException;

  private static int maxAttributeValueSizeToTest() {
    return Math.min(VFSAttributesStorage.MAX_ATTRIBUTE_VALUE_SIZE, PAGE_SIZE - 32);
  }

  protected void reopenAttributesStorage() throws IOException {
    closeStorage();
    attributesStorage = openAttributesStorage(storagePath);
  }

  protected void closeStorage() throws IOException {
    if (attributesStorage != null) {
      attributesStorage.close();
    }
    if (storage != null) {
      storage.close();
    }
  }

  protected static Long2ObjectMap<AttributeRecord> readAllRecordsWithForEach(AttributesStorageOverBlobStorage storage) throws IOException {
    Long2ObjectMap<AttributeRecord> recordsReadWithForEach = new Long2ObjectOpenHashMap<>();

    storage.forEachAttribute((recordId, fileId, attributeId, attributeValue, inlinedAttribute) -> {

      AttributeRecord attributeRecord = new AttributeRecord(recordId, fileId, attributeId)
        .withAttributeBytes(attributeValue, attributeValue.length);

      recordsReadWithForEach.put(attributeRecord.uniqueId(), attributeRecord);
    });

    return recordsReadWithForEach;
  }

  protected static AttributeRecord[] generateManyRandomRecords(int size,
                                                               int differentAttributesCount,
                                                               int maxAttributeValueSize,
                                                               Random rnd) {

    int[] fileIds = rnd.ints()
      .filter(id -> id > 0)
      .limit(size / 2)
      .distinct()
      .toArray();
    int[] attributeIds = rnd.ints(0, VFSAttributesStorage.MAX_ATTRIBUTE_ID + 1)
      .filter(id -> id > 0)
      .limit(differentAttributesCount)
      .distinct()
      .toArray();

    return Stream.generate(() -> {
        int fileId = fileIds[rnd.nextInt(fileIds.length)];
        int attributeId = attributeIds[rnd.nextInt(attributeIds.length)];
        return new IntPair(fileId, attributeId);
      })
      .distinct()//each (fileId,attributeId) pair should occurred only once!
      .limit(size)
      .map(pair -> {
        int fileId = pair.first;
        int attributeId = pair.second;
        return newAttributeRecord(fileId, attributeId)
          .withRandomAttributeBytes(rnd.nextInt(maxAttributeValueSize));
      }).toArray(AttributeRecord[]::new);
  }

  //TODO RC: make AttributeRecord inner class of Attributes, hence methods .store() and .delete()
  //         could be invoked through AttributeRecord itself
  //@Immutable
  public static final class AttributeRecord {
    private final int attributesRecordId;
    private final int fileId;
    private final int attributeId;
    private final byte[] attributeBytes;
    private final int attributeBytesLength;

    public static @NotNull AttributeRecord newAttributeRecord(int fileId,
                                                              int attributeId) {
      return new AttributeRecord(NON_EXISTENT_ATTRIBUTE_RECORD_ID, fileId, attributeId);
    }

    AttributeRecord(int attributesRecordId,
                    int fileId,
                    int attributeId) {
      this(attributesRecordId, fileId, attributeId, new byte[0], 0);
    }

    AttributeRecord(int attributesRecordId,
                    int fileId,
                    int attributeId,
                    byte[] attributeBytes,
                    int attributeBytesLength) {
      this.attributesRecordId = attributesRecordId;
      this.fileId = fileId;
      this.attributeId = attributeId;
      this.attributeBytes = attributeBytes;
      this.attributeBytesLength = attributeBytesLength;
    }

    public long uniqueId() {
      //attributeRecordId is storage-specific, but this id -- which is basically packed(fileId, attributeId) pair -- is
      // really identifies attribute content
      return Integer.toUnsignedLong(fileId) << Integer.SIZE | Integer.toUnsignedLong(attributeId);
    }

    public AttributeRecord withAttributesRecordId(int attributesRecordId) {
      return new AttributeRecord(attributesRecordId, fileId, attributeId, attributeBytes, attributeBytesLength);
    }

    public AttributeRecord withFileId(int fileId) {
      return new AttributeRecord(attributesRecordId, fileId, attributeId, attributeBytes, attributeBytesLength);
    }

    public AttributeRecord withAttributeId(int attributeId) {
      return new AttributeRecord(attributesRecordId, fileId, attributeId, attributeBytes, attributeBytesLength);
    }

    public AttributeRecord withAttributeBytes(byte[] attributeBytes,
                                              int attributeBytesLength) {
      return new AttributeRecord(attributesRecordId, fileId, attributeId, attributeBytes, attributeBytesLength);
    }

    public AttributeRecord withRandomAttributeBytes(int size) {
      ThreadLocalRandom rnd = ThreadLocalRandom.current();
      int sizeExcess = rnd.nextInt(size + 1);
      byte[] bytes = generateBytes(rnd, size + sizeExcess);
      return withAttributeBytes(bytes, size);
    }

    public int recordId() {
      return attributesRecordId;
    }

    public int fileId() {
      return fileId;
    }

    public int attributeId() {
      return attributeId;
    }

    public byte[] attributeBytes() {
      return Arrays.copyOf(attributeBytes, attributeBytesLength);
    }

    public int attributeBytesLength() {
      return attributeBytesLength;
    }

    public boolean existsInStorage(AttributesStorageOverBlobStorage attributesStorage) throws IOException {
      return attributesStorage.hasAttribute(
        attributesRecordId,
        fileId,
        attributeId
      );
    }

    public byte[] readValueFromStorage(AttributesStorageOverBlobStorage attributesStorage) throws IOException {
      return attributesStorage.readAttributeValue(attributesRecordId, fileId, attributeId);
    }

    public byte[] readValueFromStorageRaw(AttributesStorageOverBlobStorage attributesStorage) throws IOException {
      return attributesStorage.readAttributeValue(attributesRecordId, fileId, attributeId, buffer -> {
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
      });
    }

    @Override
    public String toString() {
      byte[] truncatedValue = Arrays.copyOf(attributeBytes, Math.min(16, attributeBytesLength));
      return "AttributeRecord{" +
             "fileId: " + fileId +
             ", attributeId: " + attributeId +
             ", recordId: " + attributesRecordId +
             "}{bytes: " + Arrays.toString(truncatedValue) + (truncatedValue.length < attributeBytesLength ? "..." : "") +
             '}';
    }
  }

  /**
   * AttributeRecords are logically not independent: in real use-cases attributeRecordId is tiered
   * to fileId (via FSRecords), hence AttributeRecords with the same fileId can't have different attributeRecordIds.
   * This class emulates (very small subset of) FSRecords: it keeps fileId -> attributeRecordId mapping,
   * and maintains it during insertions/updates/deletions -- this is why all modifications should go
   * through it
   */
  public static class Attributes {
    private final Int2IntMap fileIdToAttributeRecordId = new Int2IntOpenHashMap();

    public AttributeRecord insertOrUpdateRecord(AttributeRecord record,
                                                AttributesStorageOverBlobStorage attributesStorage) throws IOException {
      int attributeRecordId = fileIdToAttributeRecordId.get(record.fileId);
      int newAttributeRecordId = attributesStorage.updateAttribute(
        attributeRecordId,
        record.fileId,
        record.attributeId,
        record.attributeBytes,
        record.attributeBytesLength
      );
      if (newAttributeRecordId == NON_EXISTENT_ATTRIBUTE_RECORD_ID) {
        throw new AssertionError("updateAttribute return 0: " + record);
      }
      fileIdToAttributeRecordId.put(record.fileId, newAttributeRecordId);
      return record.withAttributesRecordId(newAttributeRecordId);
    }

    public AttributeRecord[] insertOrUpdateAll(AttributeRecord[] records,
                                               AttributesStorageOverBlobStorage attributesStorage) throws IOException {
      AttributeRecord[] updatedRecords = new AttributeRecord[records.length];
      for (int i = 0; i < records.length; i++) {
        updatedRecords[i] = insertOrUpdateRecord(records[i], attributesStorage);
      }
      updateAttributeRecordIds(updatedRecords);
      return updatedRecords;
    }

    public void updateAttributeRecordIds(AttributeRecord[] updatedRecords) {
      //attribute record id (directory record) could be changed (record relocated) because of later
      // appended attributes. Here we scan all attribute records, and ensure all records with the same
      // fileId have the same attributeRecordId -- most recent one, stored in fileIdToAttributeRecordId
      // mapping
      for (int i = 0; i < updatedRecords.length; i++) {
        AttributeRecord updatedRecord = updatedRecords[i];
        int mostRecentAttributeRecordId = fileIdToAttributeRecordId.get(updatedRecord.fileId);
        if (updatedRecord.attributesRecordId != mostRecentAttributeRecordId) {
          updatedRecords[i] = updatedRecord.withAttributesRecordId(mostRecentAttributeRecordId);
        }
      }
    }

    public boolean deleteRecord(AttributeRecord record,
                                AttributesStorageOverBlobStorage attributesStorage) throws IOException {
      int attributeRecordId = fileIdToAttributeRecordId.getOrDefault(record.fileId, NON_EXISTENT_ATTRIBUTE_RECORD_ID);
      if (attributeRecordId == NON_EXISTENT_ATTRIBUTE_RECORD_ID) {
        return false; //already deleted, do nothing
      }
      boolean deleted = attributesStorage.deleteAttributes(
        attributeRecordId,
        record.fileId
      );
      fileIdToAttributeRecordId.put(record.fileId, NON_EXISTENT_ATTRIBUTE_RECORD_ID);
      return deleted;
    }

    public boolean existsInStorage(AttributeRecord record,
                                   AttributesStorageOverBlobStorage storage) throws IOException {
      int attributeRecordId = fileIdToAttributeRecordId.getOrDefault(record.fileId, NON_EXISTENT_ATTRIBUTE_RECORD_ID);
      if (attributeRecordId == NON_EXISTENT_ATTRIBUTE_RECORD_ID) {
        return false; //already deleted, do nothing
      }
      return storage.hasAttribute(attributeRecordId, record.fileId, record.attributeId);
    }
  }

  protected static byte[] generateBytes(ThreadLocalRandom rnd,
                                        int size) {
    byte[] attributeBytes = new byte[size];
    rnd.nextBytes(attributeBytes);
    return attributeBytes;
  }
}