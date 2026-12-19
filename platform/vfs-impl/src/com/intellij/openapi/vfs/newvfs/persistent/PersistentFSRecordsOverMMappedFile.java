// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSHeaders.Flags;
import com.intellij.platform.util.io.storages.mmapped.MMappedFileStorage;
import com.intellij.platform.util.io.storages.mmapped.MMappedFileStorage.Page;
import com.intellij.serviceContainer.AlreadyDisposedException;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.IOUtil;
import com.intellij.util.io.Unmappable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.IOException;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.util.SystemProperties.getIntProperty;
import static java.lang.foreign.MemoryLayout.PathElement.groupElement;
import static java.nio.ByteOrder.nativeOrder;

/** Implementation uses memory-mapped file (real one, not our emulation of it via {@link com.intellij.util.io.FilePageCache}) */
@ApiStatus.Internal
public final class PersistentFSRecordsOverMMappedFile implements PersistentFSRecordsStorage,
                                                                 IPersistentFSRecordsStorage,
                                                                 Unmappable {
  /**
   * How many un-allocated records (i.e. after {@link #maxAllocatedID()}) to check to be empty (all-zero)
   * by default, if wasClosedProperly=true.
   * Everything in the file after {@link #maxAllocatedID()} should be 0 -- but EA-984945 shows sometimes it
   * is not 0, so this self-check was introduced: scan first N records in yet-un-allocated region, and check
   * all the bytes are 0.
   * Set value to 0 to disable the check altogether.
   */
  private static final int UNALLOCATED_RECORDS_TO_CHECK_ZEROED_REGULAR = getIntProperty("vfs.check-unallocated-records-zeroed", 4);
  /** How many records to check if wasClosedProperly=false (i.e. app likely was crashed/killed) */
  private static final int UNALLOCATED_RECORDS_TO_CHECK_ZEROED_CRASHED = UNALLOCATED_RECORDS_TO_CHECK_ZEROED_REGULAR * 1000;

  private static final ValueLayout.OfInt INT32_VALUE_LAYOUT = ValueLayout.JAVA_INT.withOrder(nativeOrder());
  private static final ValueLayout.OfLong INT64_VALUE_LAYOUT = ValueLayout.JAVA_LONG.withOrder(nativeOrder());

  @VisibleForTesting
  @ApiStatus.Internal
  public static final class FileHeader {
    //Forked from PersistentFSHeaders since mmapped impl gained more and more peculiarities

    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
      INT32_VALUE_LAYOUT.withName("version"),
      INT32_VALUE_LAYOUT.withName("recordsAllocated"),
      INT32_VALUE_LAYOUT.withName("globalModCount"),
      INT32_VALUE_LAYOUT.withName("ownerProcessId"),

      INT64_VALUE_LAYOUT.withName("creationTimestamp"),
      INT64_VALUE_LAYOUT.withName("ownershipAcquiredTimestamp"),

      INT32_VALUE_LAYOUT.withName("errorsAccumulated"),
      INT32_VALUE_LAYOUT.withName("flags")
    ).withName("PersistentFSRecords.HeaderLayout")
     .withByteAlignment(8);//Header size must be int64-aligned, so records start on int64-aligned offset

    //@formatter:off
    static final PathElement VERSION_FIELD                      = groupElement("version");
    /**
     * For mmapped implementation file size is always page-aligned => we can't calculate records count from it
     * => we store the allocated record count in the header instead
     */
    static final PathElement RECORDS_ALLOCATED_FIELD            = groupElement("recordsAllocated");
    static final PathElement GLOBAL_MOD_COUNT_FIELD             = groupElement("globalModCount");
    /** Keeps owner process pid */
    public static final PathElement OWNER_PROCESS_ID_FIELD      = groupElement("ownerProcessId");

    //int64 fields must be int64-aligned, so int64 fields are grouped together:
    static final PathElement CREATION_TIMESTAMP_FIELD           = groupElement("creationTimestamp");
    /** Timestamp of ownership acquisition (ms, unix origin) */
    static final PathElement OWNERSHIP_ACQUIRED_TIMESTAMP_FIELD = groupElement("ownershipAcquiredTimestamp");

    static final PathElement ERRORS_ACCUMULATED_FIELD           = groupElement("errorsAccumulated");
    static final PathElement FLAGS_FIELD                        = groupElement("flags");
    //@formatter:on

    private static VarHandle fieldHandle(PathElement fieldPath) {
      return LAYOUT.varHandle(fieldPath).withInvokeExactBehavior();
    }

    //@formatter:off
    static final VarHandle VERSION                              = fieldHandle(VERSION_FIELD);
    static final VarHandle RECORDS_ALLOCATED                    = fieldHandle(RECORDS_ALLOCATED_FIELD);
    static final VarHandle GLOBAL_MOD_COUNT                     = fieldHandle(GLOBAL_MOD_COUNT_FIELD);
    static final VarHandle OWNER_PROCESS_ID                     = fieldHandle(OWNER_PROCESS_ID_FIELD);
    static final VarHandle CREATION_TIMESTAMP                   = fieldHandle(CREATION_TIMESTAMP_FIELD);
    static final VarHandle OWNERSHIP_ACQUIRED_TIMESTAMP         = fieldHandle(OWNERSHIP_ACQUIRED_TIMESTAMP_FIELD);
    static final VarHandle ERRORS_ACCUMULATED                   = fieldHandle(ERRORS_ACCUMULATED_FIELD);
    static final VarHandle FLAGS                                = fieldHandle(FLAGS_FIELD);


    //Header size must be int64-aligned, so records start on int64-aligned offset
    public static final int HEADER_SIZE                         = Math.toIntExact(LAYOUT.byteSize());
    //@formatter:on
  }



  @VisibleForTesting
  @ApiStatus.Internal
  public static final class RecordLayout {

    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
      INT32_VALUE_LAYOUT.withName("parentRef"),
      INT32_VALUE_LAYOUT.withName("nameRef"),
      INT32_VALUE_LAYOUT.withName("flags"),
      INT32_VALUE_LAYOUT.withName("attributeRef"),
      INT32_VALUE_LAYOUT.withName("contentRef"),
      INT32_VALUE_LAYOUT.withName("modCount"),
      INT64_VALUE_LAYOUT.withName("timestamp"),
      INT64_VALUE_LAYOUT.withName("length")
    ).withName("PersistentFSRecords.RecordLayout");

    //@formatter:off
    static final PathElement PARENT_REF_FIELD     = groupElement("parentRef");
    static final PathElement NAME_REF_FIELD       = groupElement("nameRef");
    static final PathElement FLAGS_FIELD          = groupElement("flags");
    static final PathElement ATTR_REF_FIELD       = groupElement("attributeRef");
    static final PathElement CONTENT_REF_FIELD    = groupElement("contentRef");
    static final PathElement MOD_COUNT_FIELD      = groupElement("modCount");
    //RC: moved TIMESTAMP 1 field down so both LONG fields are 8-byte aligned (for atomic accesses alignment is important)
    static final PathElement TIMESTAMP_FIELD      = groupElement("timestamp");
    static final PathElement LENGTH_FIELD         = groupElement("length");
    //@formatter:on

    private static VarHandle fieldHandle(PathElement fieldPath) {
      return LAYOUT.varHandle(fieldPath).withInvokeExactBehavior();
    }
    //@formatter:off
    static final VarHandle PARENT_REF             = fieldHandle(PARENT_REF_FIELD);
    static final VarHandle NAME_REF               = fieldHandle(NAME_REF_FIELD);
    static final VarHandle FLAGS                  = fieldHandle(FLAGS_FIELD);
    static final VarHandle ATTR_REF               = fieldHandle(ATTR_REF_FIELD);
    static final VarHandle CONTENT_REF            = fieldHandle(CONTENT_REF_FIELD);
    static final VarHandle MOD_COUNT              = fieldHandle(MOD_COUNT_FIELD);
    static final VarHandle TIMESTAMP              = fieldHandle(TIMESTAMP_FIELD);
    static final VarHandle LENGTH                 = fieldHandle(LENGTH_FIELD);


    public static final int RECORD_SIZE_IN_BYTES  = Math.toIntExact(LAYOUT.byteSize());
    //@formatter:off
  }

  public static final int DEFAULT_MAPPED_CHUNK_SIZE = getIntProperty("vfs.records-storage.memory-mapped.mapped-chunk-size", 1 << 26);//64Mb

  public static final int NULL_OWNER_PID = 0;

  private final @NotNull MMappedFileStorage storage;
  /** Cached page(0) for faster access */
  private transient Page headerPage;


  /**
   * Incremented on each update of anything in the storage -- header, record. Hence be seen as 'version'
   * of storage content -- not a storage _format_ version, but current storage _content_.
   * Stored in the {@link FileHeader#GLOBAL_MOD_COUNT} header field.
   * If a record is updated -> current value of globalModCount is 'stamped' into a record MOD_COUNT field.
   * <p>
   * In the current implementation almost all fields are read/write straight from/to the mmapped buffer -- which means
   * they are always 'saved', and no need to flush them explicitly => no need to update .dirty status. The only exception
   * is globalModCount which _should_ be flushed explicitly -- which is why difference between globalModCount and apt
   * header field {@link FileHeader#GLOBAL_MOD_COUNT} is used as sign of storage being 'dirty',
   * i.e. ask for {@link #force()}
   */
  private final AtomicInteger globalModCount = new AtomicInteger(0);
  //MAYBE RC: if we increment .globalModCount on _each_ modification -- this rises interesting possibility to
  //          detect corruptions without corruption marker: currently stored globalModCount (HEADER_GLOBAL_MOD_COUNT_OFFSET)
  //          is a version of last record what is guaranteed to be correctly written. So we could scan all
  //          records on file open, and ensure no one of them has .modCount > .globalModCount read from header.
  //          If this is true -- most likely records were stored correctly, even if app was crushed. If not, if
  //          we find a record(s) with modCount>globalModCount => there were writes unfinished on app crush, and
  //          likely at least those records are corrupted.

  //cached for faster access:
  private final transient int pageSize;
  private final transient int recordsPerPage;
  private final transient int recordsOnHeaderPage;

  private final transient HeaderAccessor headerAccessor = new HeaderAccessor(this);

  /**
   * Cached value {@link #maxAllocatedID()}.
   * fileId check against {@link #maxAllocatedID()} is very frequent, so it is worth to optimize it.
   * <p>
   * {@link #maxAllocatedID()} is always increasing, so we can cache last returned value, check against
   * it first, and only if fileId > lastMaxAllocatedId -- re-check against actual {@link #maxAllocatedID()}
   * value. This way most of checks should terminate early, on first check against simple field.
   * <p>
   * Thread-safety: field don't need to be volatile, since we have an invariant "if an id was valid at some
   * point, it is always valid since then" -- which means that if [id <= lastMaxAllocatedId] => id is valid,
   * regardless of how much outdated lastMaxAllocatedId value is. And if [id > lastMaxAllocatedId] => we'll
   * re-check against actual value anyway.
   */
  private int cachedMaxAllocatedId;

  private final boolean wasClosedProperly;
  private final boolean wasAlwaysClosedProperly;

  private volatile int owningProcessId = 0;

  /** fsync the ownership info as it is acquired, see {@link #tryAcquireExclusiveAccess(int, long, boolean)} */
  private final boolean fsyncOnOpen;

  public PersistentFSRecordsOverMMappedFile(@NotNull MMappedFileStorage storage) throws IOException {
    this(storage, /*fsyncOnOpen: */ true);
  }

  /// @param fsyncOnOpen fsync the ownership info as it is acquired, so it survives an OS crash.
  ///                    The fsync is expensive (esp. on macOS), so a storage that is cheap to rebuild can skip it.
  public PersistentFSRecordsOverMMappedFile(@NotNull MMappedFileStorage storage,
                                            boolean fsyncOnOpen) throws IOException {
    this.fsyncOnOpen = fsyncOnOpen;
    int pageSize = storage.pageSize();
    if (pageSize < FileHeader.HEADER_SIZE) {
      throw new IllegalArgumentException("pageSize(=" + pageSize + ") must fit header(=" + FileHeader.HEADER_SIZE + " b)");
    }
    this.storage = storage;

    this.pageSize = pageSize;
    recordsPerPage = pageSize / RecordLayout.RECORD_SIZE_IN_BYTES;
    recordsOnHeaderPage = (pageSize - FileHeader.HEADER_SIZE) / RecordLayout.RECORD_SIZE_IN_BYTES;

    headerPage = this.storage.pageByOffset(0);

    int modCount = getIntHeaderField(FileHeader.GLOBAL_MOD_COUNT);
    globalModCount.set(modCount);

    cachedMaxAllocatedId = maxAllocatedID();

    int ownerProcessId = getIntHeaderField(FileHeader.OWNER_PROCESS_ID);
    wasClosedProperly = (ownerProcessId == NULL_OWNER_PID);

    if (!wasClosedProperly) {
      //mark VFS as 'forever suspicious' (i.e. sticky property):
      updateFlags(/*flagsToAdd: */Flags.FLAGS_WAS_NOT_PROPERLY_CLOSED_ONCE, /*flagsToRemove: */ 0);
      wasAlwaysClosedProperly = false;
    }
    else {
      wasAlwaysClosedProperly = !getFlag(Flags.FLAGS_WAS_NOT_PROPERLY_CLOSED_ONCE);
    }


    //MAYBE RC: We may try to 'fix' this error, i.e. invalidate all the fileIds that are found to be allocated beyond
    //          maxAllocatedID, and fill the region > maxAllocatedID with zeroes. But right now I believe the reason
    //          for the non-zero records in >maxAllocateID region is OS crash (IJPL-1016).
    //          If this is true, better to avoid trying to recover after such crashes since an attempt to recover is
    //          too risky: too many invariants are not guaranteed to hold after OS crash, and it is easy to leave VFS
    //          in an inconsistent state, while being sure everything is successfully recovered.
    //          Also, OS crashes are rare, so they are not worth the (significant) effort to recover from.
    int unAllocatedRecordsToCheck = wasClosedProperly ?
                                    UNALLOCATED_RECORDS_TO_CHECK_ZEROED_REGULAR :
                                    UNALLOCATED_RECORDS_TO_CHECK_ZEROED_CRASHED;
    if (unAllocatedRecordsToCheck > 0) {
      checkUnAllocatedRegionIsZeroed(unAllocatedRecordsToCheck);
    }
  }

  @Override
  public <R> R readRecord(int recordId,
                          @NotNull RecordReader<R> reader) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    RecordAccessor recordAccessor = new RecordAccessor(recordId, recordOffsetOnPage, page, this);
    return reader.readRecord(recordAccessor);
  }

  @Override
  public int updateRecord(int recordId,
                          @NotNull RecordUpdater updater) throws IOException {
    int trueRecordId = (recordId <= NULL_ID) ?
                       allocateRecord() :
                       recordId;
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    //RC: hope EscapeAnalysis removes the allocation here:
    RecordAccessor recordAccessor = new RecordAccessor(recordId, recordOffsetOnPage, page, this);
    boolean updated = updater.updateRecord(recordAccessor);
    if (updated) {
      incrementRecordVersion(recordAccessor.pageSegment, recordOffsetOnPage);
    }
    return trueRecordId;
  }

  @Override
  public <R> R readHeader(@NotNull HeaderReader<R> reader) throws IOException {
    return reader.readHeader(headerAccessor);
  }

  @Override
  public void updateHeader(@NotNull HeaderUpdater updater) throws IOException {
    if (updater.updateHeader(headerAccessor)) {
      incrementGlobalModCount();
    }
  }


  private static final class RecordAccessor implements RecordForUpdate {
    private final int recordId;
    private final long recordOffsetInPage;
    private final transient MemorySegment pageSegment;
    private final @NotNull PersistentFSRecordsOverMMappedFile records;

    private RecordAccessor(int recordId,
                           int recordOffsetInPage,
                           Page recordPage,
                           @NotNull PersistentFSRecordsOverMMappedFile records) {
      this.recordId = recordId;
      this.recordOffsetInPage = recordOffsetInPage;
      pageSegment = recordPage.rawPageSegment();
      this.records = records;
    }

    @Override
    public int recordId() {
      return recordId;
    }

    @Override
    public int getAttributeRecordId() {
      return getIntField(RecordLayout.ATTR_REF);
    }

    @Override
    public int getParent() {
      return getIntField(RecordLayout.PARENT_REF);
    }

    @Override
    public int getNameId() {
      return getIntField(RecordLayout.NAME_REF);
    }

    @Override
    public long getLength() {
      return getLongField(RecordLayout.LENGTH);
    }

    @Override
    public long getTimestamp() {
      return getLongField(RecordLayout.TIMESTAMP);
    }

    @Override
    public int getModCount() {
      return getIntField(RecordLayout.MOD_COUNT);
    }

    @Override
    public int getContentRecordId() {
      return getIntField(RecordLayout.CONTENT_REF);
    }

    @Override
    public @PersistentFS.Attributes int getFlags() {
      //noinspection MagicConstant
      return getIntField(RecordLayout.FLAGS);
    }

    @Override
    public void setAttributeRecordId(int attributeRecordId) {
      checkValidIdField(recordId, attributeRecordId, "attributeRecordId");
      setIntField(RecordLayout.ATTR_REF, attributeRecordId);
    }

    @Override
    public void setParent(int parentId) {
      records.checkParentIdIsValid(parentId);
      setIntField(RecordLayout.PARENT_REF, parentId);
    }

    @Override
    public void setNameId(int nameId) {
      checkValidIdField(recordId, nameId, "nameId");
      setIntField(RecordLayout.NAME_REF, nameId);
    }

    @Override
    public boolean setFlags(@PersistentFS.Attributes int flags) {
      return setIntFieldIfChanged(RecordLayout.FLAGS, flags);
    }

    @Override
    public boolean setLength(long length) {
      return setLongFieldIfChanged(RecordLayout.LENGTH, length);
    }

    @Override
    public boolean setTimestamp(long timestamp) {
      return setLongFieldIfChanged(RecordLayout.TIMESTAMP, timestamp);
    }

    @Override
    public boolean setContentRecordId(int contentRecordId) {
      checkValidIdField(recordId, contentRecordId, "contentRecordId");
      return setIntFieldIfChanged(RecordLayout.CONTENT_REF, contentRecordId);
    }


    private long getLongField(VarHandle fieldHandle) {
      return (long)fieldHandle.getVolatile(pageSegment, recordOffsetInPage);
    }

    private boolean setLongFieldIfChanged(VarHandle fieldHandle,
                                          long newValue) {
      long oldValue = (long)fieldHandle.getVolatile(pageSegment, recordOffsetInPage);
      if (oldValue != newValue) {
        fieldHandle.setVolatile(pageSegment, recordOffsetInPage, newValue);
        return true;
      }
      return false;
    }

    private int getIntField(VarHandle fieldHandle) {
      return (int)fieldHandle.getVolatile(pageSegment, recordOffsetInPage);
    }

    private void setIntField(VarHandle fieldHandle,
                             int newValue) {
      fieldHandle.setVolatile(pageSegment, recordOffsetInPage, newValue);
    }

    private boolean setIntFieldIfChanged(VarHandle fieldHandle,
                                         int newValue) {
      int oldValue = (int)fieldHandle.getVolatile(pageSegment, recordOffsetInPage);
      if (oldValue != newValue) {
        fieldHandle.setVolatile(pageSegment, recordOffsetInPage, newValue);
        return true;
      }
      return false;
    }
  }

  private static final class HeaderAccessor implements HeaderForUpdate {
    private final @NotNull PersistentFSRecordsOverMMappedFile records;

    private HeaderAccessor(@NotNull PersistentFSRecordsOverMMappedFile records) { this.records = records; }

    @Override
    public long getTimestamp() {
      return records.getTimestamp();
    }

    @Override
    public int getVersion() {
      return records.getVersion();
    }

    @Override
    public int getGlobalModCount() {
      return records.getGlobalModCount();
    }

    @Override
    public void setVersion(int version) {
      records.setVersion(version);
    }
  }

  // ==== records operations:  ================================================================ //

  @Override
  public int allocateRecord() throws IOException {
    Page headerPage = headerPage();
    MemorySegment headerPageSegment = headerPage.rawPageSegment();
    int allocatedRecords = (int)FileHeader.RECORDS_ALLOCATED.getAndAdd(headerPageSegment, 0L, 1);
    int newAllocatedRecords = allocatedRecords + 1;
    long recordOffsetInFile = recordOffsetInFile(newAllocatedRecords);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    incrementRecordVersion(pageSegment, recordOffsetOnPage);

    //return newAllocatedRecords=allocatedRecords+1, because NULL_ID=0 is reserved, while valid fileIds start from 1:
    return newAllocatedRecords;
  }

  // 'one field at a time' operations

  @Override
  public void setAttributeRecordId(int recordId,
                                   int attributeRecordId) throws IOException {
    checkValidIdField(recordId, attributeRecordId, "attributeRecordId");
    setIntField(recordId, RecordLayout.ATTR_REF, attributeRecordId);
  }

  @Override
  public int getAttributeRecordId(int recordId) throws IOException {
    return getIntField(recordId, RecordLayout.ATTR_REF);
  }

  @Override
  public int getParent(int recordId) throws IOException {
    return getIntField(recordId, RecordLayout.PARENT_REF);
  }

  @Override
  public void setParent(int recordId,
                        int parentId) throws IOException {
    checkParentIdIsValid(parentId);
    setIntField(recordId, RecordLayout.PARENT_REF, parentId);
  }

  @Override
  public int getNameId(int recordId) throws IOException {
    return getIntField(recordId, RecordLayout.NAME_REF);
  }

  @Override
  public int updateNameId(int recordId,
                          int nameId) throws IOException {
    PersistentFSConnection.ensureIdIsValid(nameId);
    return getAndSetNameId(recordId, nameId);
  }

  @Override
  public boolean setFlags(int recordId,
                          @PersistentFS.Attributes int newFlags) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();

    return setIntFieldIfChanged(pageSegment, recordOffsetOnPage, RecordLayout.FLAGS, newFlags);
  }

  @Override
  public @PersistentFS.Attributes int getFlags(int recordId) throws IOException {
    //noinspection MagicConstant
    return getIntField(recordId, RecordLayout.FLAGS);
  }

  @Override
  public long getLength(int recordId) throws IOException {
    return getLongField(recordId, RecordLayout.LENGTH);
  }

  @Override
  public boolean setLength(int recordId,
                           long newLength) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    long storedLength = (long)RecordLayout.LENGTH.getVolatile(pageSegment, (long)recordOffsetOnPage);
    if (storedLength != newLength) {
      RecordLayout.LENGTH.setVolatile(pageSegment, (long)recordOffsetOnPage, newLength);
      incrementRecordVersion(pageSegment, recordOffsetOnPage);

      return true;
    }
    return false;
  }


  @Override
  public long getTimestamp(int recordId) throws IOException {
    return getLongField(recordId, RecordLayout.TIMESTAMP);
  }

  @Override
  public boolean setTimestamp(int recordId,
                              long newTimestamp) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();

    return setTimestampIfChanged(pageSegment, recordOffsetOnPage, newTimestamp);
  }

  @Override
  public int getModCount(int recordId) throws IOException {
    return getIntField(recordId, RecordLayout.MOD_COUNT);
  }

  @Override
  public int getContentRecordId(int recordId) throws IOException {
    return getIntField(recordId, RecordLayout.CONTENT_REF);
  }

  @Override
  public boolean setContentRecordId(int recordId,
                                    int newContentRecordId) throws IOException {
    checkValidIdField(recordId, newContentRecordId, "contentRecordId");
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    return setIntFieldIfChanged(pageSegment, recordOffsetOnPage, RecordLayout.CONTENT_REF, newContentRecordId);
  }

  @Override
  public void markRecordAsModified(int recordId) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    incrementRecordVersion(page.rawPageSegment(), recordOffsetOnPage);
  }

  @Override
  public void cleanRecord(int recordId) throws IOException {
    checkRecordIdIsValid(recordId);

    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    page.rawPageSegment()
      .asSlice(recordOffsetOnPage, RecordLayout.LAYOUT.byteSize())
      .fill((byte)0);

    //make storage .dirty: usually it is done automatically, since we inc _global_ modCount while updating _record_ modCount,
    // but here we don't update record modCount, so must increment global one explicitly
    incrementGlobalModCount();
  }


  @Override
  public boolean processAllRecords(@NotNull PersistentFSRecordsStorage.FsRecordProcessor processor) throws IOException {
    int recordsCount = maxAllocatedID();
    for (int recordId = MIN_VALID_ID; recordId <= recordsCount; recordId++) {
      processor.process(
        recordId,
        getNameId(recordId),
        getFlags(recordId),
        getParent(recordId),
        getAttributeRecordId(recordId),
        getContentRecordId(recordId),
        /* corrupted = */ false
      );
    }
    return true;
  }


  // ============== storage 'global' properties accessors: ============================= //

  @Override
  public long getTimestamp() {
    return (long)FileHeader.CREATION_TIMESTAMP.getVolatile(headerPage().rawPageSegment(), 0L);
  }

  @Override
  public boolean wasClosedProperly() {
    return wasClosedProperly;
  }

  @Override
  public boolean wasAlwaysClosedProperly() {
    return wasAlwaysClosedProperly;
  }

  /**
   * Tries to acquire an exclusive ownership over the storage, for the process identified by acquiringProcessId.
   * Storages based on memory mapped files _could_ be used from >1 process concurrently -- but current implementation
   * of those storages is not designed for such a use -- and there is no legit scenarios of such a co-use for today.
   * Hence we need a way to protect the storage(s) from multi-process access. This method provides a way to acquire
   * 'ownership' of a storage for given process (identified by integer pid) -- implementation ensures that in a concurrent
   * settings only a single process could successfully acquire ownership (see below definition of 'successful').
   * <p>
   * BEWARE: storage provides a way to acquire ownership, but storage does NOT ensure that only the owner process
   * accesses it. It is the responsibility of the application to check (i.e. try acquiring) the ownership early,
   * before starting any other operations with the storage -- and step back if ownership is already acquired by
   * another process.
   *
   * @param acquiringProcessId must be != 0
   * @return OwnershipInfo(pid, timestamp) of the exclusive owner after the call.
   * If [returned info.pid == acquiringProcessId] => acquiring has succeeded, and acquiringProcessId is the new exclusive owner.
   * Otherwise: returned OwnershipInfo provides an information about who is the storage exclusive owner now.
   */
  public @NotNull OwnershipInfo tryAcquireExclusiveAccess(int acquiringProcessId,
                                                          long acquiringTimestampMs,
                                                          boolean forcibly) throws IOException {
    if (acquiringProcessId == NULL_OWNER_PID) {
      throw new IllegalArgumentException("acquiringPid(=" + acquiringProcessId + ") must be !=0");
    }
    MemorySegment headerPageSegment = headerPage().rawPageSegment();
    while (true) {//CAS loop
      int currentOwnerProcessId = (int)FileHeader.OWNER_PROCESS_ID.getVolatile(headerPageSegment, 0L);
      if (currentOwnerProcessId == acquiringProcessId) {
        //already acquired => nothing to do
        owningProcessId = acquiringProcessId;
        long ownershipAcquiredMs =
          (long)FileHeader.OWNERSHIP_ACQUIRED_TIMESTAMP.getVolatile(headerPageSegment, 0L);
        return new OwnershipInfo(acquiringProcessId, ownershipAcquiredMs);
      }
      if (currentOwnerProcessId != NULL_OWNER_PID && !forcibly) {
        //already acquired by other process => return owner's pid as an indication of failure
        long ownershipAcquiredMs =
          (long)FileHeader.OWNERSHIP_ACQUIRED_TIMESTAMP.getVolatile(headerPageSegment, 0L);
        return new OwnershipInfo(currentOwnerProcessId, ownershipAcquiredMs);
      }
      if (FileHeader.OWNER_PROCESS_ID.compareAndSet(
        headerPageSegment, 0L, currentOwnerProcessId, acquiringProcessId
      )) {
        owningProcessId = acquiringProcessId;
        FileHeader.OWNERSHIP_ACQUIRED_TIMESTAMP.setVolatile(headerPageSegment, 0L, acquiringTimestampMs);
        if (fsyncOnOpen) {
          storage.fsync();//ensure status is persisted
        }
        return new OwnershipInfo(acquiringProcessId, acquiringTimestampMs);
      }
    }
  }

  /**
   * Releases the ownership acquired by {@link #tryAcquireExclusiveAccess(int, long, boolean)}.
   * If {@code tryAcquireExclusiveAccess(pid)} has succeeded, than following {@code tryReleaseExclusiveAccess(pid)} must
   * also succeed (given nobody forcibly overwrites the ownership by calling {@link #tryAcquireExclusiveAccess(int, long, boolean)}
   * with forcible=true).
   *
   * @param ownerProcessId pid of current storage owner. Could be 0 if there is no current owner
   * @return pid of exclusive owner after the call.
   * If returned pid=0 => there is no owner, i.e. ownership was released successfully.
   * Otherwise: returned pid provides an information about who is currently owning the storage.
   * MAYBE RC: return OwnershipInfo, as in {@link #tryAcquireExclusiveAccess(int, long, boolean)}?
   */
  private int tryReleaseExclusiveAccess(int ownerProcessId) {
    MemorySegment headerPageSegment = headerPage().rawPageSegment();
    while (true) {//CAS loop
      int currentOwnerProcessId = (int)FileHeader.OWNER_PROCESS_ID.getVolatile(headerPageSegment, 0L);
      if (currentOwnerProcessId == NULL_OWNER_PID) {
        return NULL_OWNER_PID;//nothing to do (method expected to be idempotent)
      }
      if (currentOwnerProcessId != ownerProcessId) {
        //acquired by another process => return its pid as an indication of failure
        return currentOwnerProcessId;
      }
      if (FileHeader.OWNER_PROCESS_ID.compareAndSet(headerPageSegment, 0L, currentOwnerProcessId, NULL_OWNER_PID)) {
        FileHeader.OWNERSHIP_ACQUIRED_TIMESTAMP.setVolatile(headerPageSegment, 0L, 0L);
        return NULL_OWNER_PID;
      }
    }
  }

  @Override
  public int getErrorsAccumulated() {
    return getIntHeaderField(FileHeader.ERRORS_ACCUMULATED);
  }

  @Override
  public void setErrorsAccumulated(int errors) {
    setIntHeaderField(FileHeader.ERRORS_ACCUMULATED, errors);
    incrementGlobalModCount();
  }

  @Override
  public void setVersion(int version) {
    setIntHeaderField(FileHeader.VERSION, version);
    FileHeader.CREATION_TIMESTAMP.setVolatile(headerPage().rawPageSegment(), 0L, System.currentTimeMillis());
    incrementGlobalModCount();
  }

  @Override
  public int getVersion() {
    return getIntHeaderField(FileHeader.VERSION);
  }

  @Override
  public int getGlobalModCount() {
    return globalModCount.get();
  }

  @Override
  public int getFlags() {
    return getIntHeaderField(FileHeader.FLAGS);
  }

  @Override
  public boolean updateFlags(int flagsToAdd, int flagsToRemove) {
    MemorySegment headerSegment = headerPage().rawPageSegment();

    while (true) {//CAS-loop
      int currentFlags = (int)FileHeader.FLAGS.getVolatile(headerSegment, 0L);
      int newFlags = (currentFlags & ~flagsToRemove) | flagsToAdd;
      if (newFlags == currentFlags) {
        return false;
      }
      if (FileHeader.FLAGS.compareAndSet(headerSegment, 0L, currentFlags, newFlags)) {
        return true;
      }
    }
  }

  @Override
  public int recordsCount() {
    return allocatedRecordsCount();
  }

  @Override
  public int maxAllocatedID() {
    //We assign id starting with 1 (id=0 is reserved as NULL_ID)
    // => (maxId == recordsCount)
    return allocatedRecordsCount();
  }

  @Override
  public boolean isValidFileId(int fileId) {
    if (fileId <= NULL_ID) {
      return false;
    }
    int cachedMaxAllocatedID = this.cachedMaxAllocatedId;
    if (fileId <= cachedMaxAllocatedID) {
      return true;
    }
    //'slow path' is extracted into dedicated method to reduce this method (=fast path) bytecode size,
    // and convince JIT inline it. Slow path inlining is not so important, since it is anyway slow.
    // Actually slow path is also inlined, but only after detected to be 'hot', which takes time.
    // So this 'optimization' mostly helps with speed on startup/warmup  -- which is important for us,
    // and especially with transition to jdk21, there JIT seems to have longer warmup before jumping
    // to full C2
    return isValidFileIdStrict(fileId);
  }

  private boolean isValidFileIdStrict(int fileId) {
    int actualMaxAllocatedID = maxAllocatedID();
    this.cachedMaxAllocatedId = Math.max(cachedMaxAllocatedId, actualMaxAllocatedID);
    if (fileId <= actualMaxAllocatedID) {
      return true;
    }
    return false;
  }

  @Override
  public boolean isDirty() {
    return globalModCount.get() != getIntHeaderField(FileHeader.GLOBAL_MOD_COUNT);
  }

  @Override
  public void force() throws IOException {
    //store globalModCount in apt header field:
    MemorySegment headerPageSegment = headerPage().rawPageSegment();
    while (true) {//CAS loop:
      int currentModCount = globalModCount.get();
      int storedModCount = (int)FileHeader.GLOBAL_MOD_COUNT.getVolatile(headerPageSegment, 0L);
      if (currentModCount <= storedModCount) {
        //Stored modCount is already ahead => we're quite late, someone else is already stored 'fresher' value
        //(modCount always increases => larger value implies 'later' in happens-before sequence)
        break;
      }
      if (FileHeader.GLOBAL_MOD_COUNT.compareAndSet(headerPageSegment, 0L, storedModCount, currentModCount)) {
        break;
      }
    }

    storage.flush();
  }

  @Override
  public void close() throws IOException {
    if (storage.isOpen()) {
      int ourPid = owningProcessId;
      int currentOwnerPid = tryReleaseExclusiveAccess(ourPid);

      force();
      storage.close();

      headerPage = null;

      if (currentOwnerPid != NULL_OWNER_PID) {
        //important to NOT throw an exception here -- close must be successful regardless of success of ownership acquiring
        FSRecords.LOG.warn("Storage is exclusively owned by another process[pid: " + currentOwnerPid + ", our pid: " + ourPid + "]");
      }
    }
  }

  @Override
  public void closeAndUnsafelyUnmap() throws IOException {
    close();
    storage.closeAndUnsafelyUnmap();
  }

  /** Close the storage and remove all its data files */
  @Override
  public void closeAndClean() throws IOException {
    close();
    storage.closeAndClean();
  }

  // =============== implementation: addressing ========================================================= //

  /** Without recordId bounds checking */
  @VisibleForTesting
  public long recordOffsetInFileUnchecked(int recordId) {
    //recordId is 1-based, convert to 0-based recordNo:
    int recordNo = recordId - 1;

    if (recordNo < recordsOnHeaderPage) {
      return FileHeader.HEADER_SIZE + recordNo * (long)RecordLayout.RECORD_SIZE_IN_BYTES;
    }

    //as-if there were no header:
    int fullPages = recordNo / recordsPerPage;
    int recordsOnLastPage = recordNo % recordsPerPage;

    //header on the first page "pushes out" few records:
    int recordsExcessBecauseOfHeader = recordsPerPage - recordsOnHeaderPage;

    //so the last page could turn into +1 page:
    int recordsReallyOnLastPage = recordsOnLastPage + recordsExcessBecauseOfHeader;
    return (long)(fullPages + recordsReallyOnLastPage / recordsPerPage) * pageSize
           + (long)(recordsReallyOnLastPage % recordsPerPage) * RecordLayout.RECORD_SIZE_IN_BYTES;
  }

  private long recordOffsetInFile(int recordId) throws IndexOutOfBoundsException {
    checkRecordIdIsValid(recordId);
    return recordOffsetInFileUnchecked(recordId);
  }


  private void checkRecordIdIsValid(int recordId) throws IndexOutOfBoundsException {
    if (!isValidFileId(recordId)) {
      throw new IndexOutOfBoundsException(
        "recordId(=" + recordId + ") is outside of allocated IDs range (0, " + maxAllocatedID() + "], " +
        "(wasClosedProperly: " + wasClosedProperly() + ", wasAlwaysClosedProperly: " + wasAlwaysClosedProperly() + ")"
      );
    }
  }

  private void checkParentIdIsValid(int parentId) throws IndexOutOfBoundsException {
    if (parentId == NULL_ID) {
      //parentId could be NULL (for root records) -- this is the difference with checkRecordIdIsValid()
      return;
    }
    if (!isValidFileId(parentId)) {
      throw new IndexOutOfBoundsException(
        "parentId(=" + parentId + ") is outside of allocated IDs range [0, " + maxAllocatedID() + "], " +
        "(wasClosedProperly: " + wasClosedProperly() + ", wasAlwaysClosedProperly: " + wasAlwaysClosedProperly() + ")"
      );
    }
  }

  /** @throws IllegalArgumentException if fieldValue is not valid id (>NULL_ID) */
  private static void checkValidIdField(int recordId,
                                        int fieldValue,
                                        @NotNull String fieldName) {
    if (fieldValue < NULL_ID) {
      throw new IllegalArgumentException("file[id: " + recordId + "]." + fieldName + "(=" + fieldValue + ") must be >=0");
    }
  }

  // =============== implementation: record field access ================================================ //

  /**
   * How many records were allocated already. Since id=0 is reserved (NULL_ID), we start assigning ids from 1,
   * and hence (last record id == allocatedRecordsCount)
   */
  private int allocatedRecordsCount() {
    return getIntHeaderField(FileHeader.RECORDS_ALLOCATED);
  }

  private long getLongField(int recordId,
                            VarHandle fieldHandle) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    return (long)fieldHandle.getVolatile(pageSegment, (long)recordOffsetOnPage);
  }

  private boolean setTimestampIfChanged(MemorySegment pageSegment,
                                        long recordOffsetOnPage,
                                        long newValue) {
    long oldValue = (long)RecordLayout.TIMESTAMP.getVolatile(pageSegment, recordOffsetOnPage);
    if (oldValue != newValue) {
      RecordLayout.TIMESTAMP.setVolatile(pageSegment, recordOffsetOnPage, newValue);
      incrementRecordVersion(pageSegment, recordOffsetOnPage);
      return true;
    }
    return false;
  }


  private void setIntField(int recordId,
                           VarHandle fieldHandle,
                           int fieldValue) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    fieldHandle.setVolatile(pageSegment, (long)recordOffsetOnPage, fieldValue);
    incrementRecordVersion(pageSegment, recordOffsetOnPage);
  }

  private int getAndSetNameId(int recordId,
                              int nameId) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    int previousValue = (int)RecordLayout.NAME_REF.getAndSet(pageSegment, (long)recordOffsetOnPage, nameId);
    incrementRecordVersion(pageSegment, recordOffsetOnPage);
    return previousValue;
  }

  private int getIntField(int recordId,
                          VarHandle fieldHandle) throws IOException {
    long recordOffsetInFile = recordOffsetInFile(recordId);
    int recordOffsetOnPage = storage.toOffsetInPage(recordOffsetInFile);
    Page page = storage.pageByOffset(recordOffsetInFile);
    MemorySegment pageSegment = page.rawPageSegment();
    return (int)fieldHandle.getVolatile(pageSegment, (long)recordOffsetOnPage);
  }

  private boolean setIntFieldIfChanged(MemorySegment pageSegment,
                                       long recordOffsetOnPage,
                                       VarHandle fieldHandle,
                                       int newValue) {
    int oldValue = (int)fieldHandle.getVolatile(pageSegment, recordOffsetOnPage);
    if (oldValue != newValue) {
      fieldHandle.setVolatile(pageSegment, recordOffsetOnPage, newValue);
      incrementRecordVersion(pageSegment, recordOffsetOnPage);

      return true;
    }
    return false;
  }


  private void incrementRecordVersion(@NotNull MemorySegment pageSegment,
                                      long recordOffsetOnPage) {
    int globalModCount = incrementGlobalModCount();
    RecordLayout.MOD_COUNT.setVolatile(pageSegment, recordOffsetOnPage, globalModCount);
  }

  private int incrementGlobalModCount() {
    int modCount = globalModCount.incrementAndGet();
    if (modCount < 0) {
      throw new IllegalStateException("GlobalModCount(=" + modCount + ") is negative: overflow?");
    }
    return modCount;
  }

  //============ header fields access: ============================================================ //

  private void setIntHeaderField(VarHandle fieldHandle,
                                 int headerValue) {
    fieldHandle.setVolatile(headerPage().rawPageSegment(), 0L, headerValue);
  }


  private int getIntHeaderField(VarHandle fieldHandle) {
    return (int)fieldHandle.getVolatile(headerPage().rawPageSegment(), 0L);
  }

  private Page headerPage() {
    Page page = headerPage;
    if (page == null) {
      throw new AlreadyDisposedException("File records storage is already closed");
    }
    return page;
  }

  // ========================== debug/diagnostics ========================================================= //

  private void checkUnAllocatedRegionIsZeroed(int recordsToCheck) throws IOException {
    int maxAllocatedID = maxAllocatedID();
    int firstUnAllocatedId = maxAllocatedID + 1;
    long unallocatedRegionStartingOffsetInFile = recordOffsetInFileUnchecked(firstUnAllocatedId);
    int unallocatedRegionStartingOffsetOnPage = storage.toOffsetInPage(unallocatedRegionStartingOffsetInFile);
    long actualFileSize = storage.actualFileSize();
    if (unallocatedRegionStartingOffsetOnPage >= actualFileSize) {
      return;//un-allocated file region is definitely empty
    }

    Page lastPage = storage.pageByOffset(unallocatedRegionStartingOffsetInFile);
    MemorySegment lastPageSegment = lastPage.rawPageSegment();

    int maxBytesRemainsOnPage = Math.toIntExact(lastPageSegment.byteSize()) - unallocatedRegionStartingOffsetOnPage;
    int bytesToCheck = Math.min(
      recordsToCheck * RecordLayout.RECORD_SIZE_IN_BYTES,
      maxBytesRemainsOnPage
    );

    int firstNonZeroOffsetInPage = firstNonZeroByteOffset(lastPageSegment, unallocatedRegionStartingOffsetOnPage, bytesToCheck);
    if (firstNonZeroOffsetInPage >= 0) {
      //if we already found non-0 record, no reason for economy:
      // => better to collect AMAP diagnostic info
      // => lets check more bytes (but not too many: i.e. scanning 64Mb byte-by-byte could be quite offensive for UX,
      // and for our TeamCity tests as well!)
      int bytesToCheckAdditionally = Math.min(maxBytesRemainsOnPage, 1 << 16);
      int lastNonZeroOffsetInPage = lastNonZeroByteOffset(lastPageSegment, unallocatedRegionStartingOffsetOnPage, bytesToCheckAdditionally);
      int nonZeroBytesBeyondEOF = lastNonZeroOffsetInPage - unallocatedRegionStartingOffsetOnPage + 1;
      int nonZeroedRecordsCount = (nonZeroBytesBeyondEOF / RecordLayout.RECORD_SIZE_IN_BYTES) + 1;

      throw new CorruptedException(
        "Non-empty records detected beyond current EOF => storage is corrupted.\n" +
        "\tmax allocated id(=" + maxAllocatedID + ")\n" +
        "\tfirst un-allocated offset: " + unallocatedRegionStartingOffsetInFile + "\n" +
        "\tcontent beyond allocated region(" + recordsToCheck + " records max): \n" +
        dumpRecordsAsHex(firstUnAllocatedId, firstUnAllocatedId + recordsToCheck) + "\n" +
        "=" + nonZeroedRecordsCount + " total non-zero records on the page, in range " +
        "[" + unallocatedRegionStartingOffsetInFile + ".." + (unallocatedRegionStartingOffsetInFile + nonZeroBytesBeyondEOF) + "), " +
        "wasClosedProperly=" + wasClosedProperly + ", wasAlwaysClosedProperly=" + wasAlwaysClosedProperly
      );
    }
  }

  /**
   * @return offset of the first non-zero byte in a range [startingOffset..startingOffset+maxBytesToCheck),
   * or -1 if all bytes in the range are 0
   */
  private static int firstNonZeroByteOffset(@NotNull MemorySegment segment,
                                            int startingOffset,
                                            int maxBytesToCheck) {
    for (int i = 0; i < maxBytesToCheck; i++) {
      byte b = segment.get(ValueLayout.JAVA_BYTE, startingOffset + (long)i);
      if (b != 0) {
        return startingOffset + i;
      }
    }
    return -1;
  }

  /**
   * @return offset of the last non-zero byte in a range [startingOffset..startingOffset+maxBytesToCheck),
   * or -1 if all bytes in the range are 0
   */
  private static int lastNonZeroByteOffset(@NotNull MemorySegment segment,
                                           int startingOffset,
                                           int maxBytesToCheck) {
    int lastNonZeroOffset = -1;
    for (int i = 0; i < maxBytesToCheck; i++) {
      byte b = segment.get(ValueLayout.JAVA_BYTE, startingOffset + (long)i);
      if (b != 0) {
        lastNonZeroOffset = startingOffset + i;
      }
    }
    return lastNonZeroOffset;
  }

  /**
   * Method is for debugging/monitoring purposes
   *
   * @return records [firstRecordId..lastRecordId] (both ends inclusive) hex-formatted, one per line
   */
  public String dumpRecordsAsHex(int firstRecordId,
                                 int lastRecordId) throws IOException {
    if (firstRecordId > lastRecordId) {
      return "<no records in range " + firstRecordId + " .. " + lastRecordId + ">";
    }
    long actualFileSize = storage.actualFileSize();
    StringBuilder sb = new StringBuilder();
    for (int recordId = firstRecordId; recordId <= lastRecordId; recordId++) {
      String recordAsHex;
      if (recordId == NULL_ID) {
        recordAsHex = "<header>";
      }
      else {
        long recordOffsetInFile = recordOffsetInFileUnchecked(recordId);

        if (recordOffsetInFile >= actualFileSize) {
          recordAsHex = "<EOF: outside of allocated file region>";
        }
        else {
          int recordOffsetInPage = storage.toOffsetInPage(recordOffsetInFile);

          Page page = storage.pageByOffset(recordOffsetInFile);
          MemorySegment recordSegment = page.rawPageSegment().asSlice(recordOffsetInPage, RecordLayout.RECORD_SIZE_IN_BYTES);

          recordAsHex = IOUtil.toHexString(recordSegment.asByteBuffer());
        }
      }
      sb.append("[#%06d/max=%06d]: ".formatted(recordId, maxAllocatedID()))
        .append(recordAsHex)
        .append('\n');
    }
    return sb.toString();
  }

  public static final class OwnershipInfo {
    public final int ownerProcessPid;
    public final long ownershipAcquiredAtMs;

    public OwnershipInfo(int ownerProcessPid,
                         long ownershipAcquiredAtMs) {
      if (ownerProcessPid < 0) {
        throw new IllegalArgumentException("pid(=" + ownerProcessPid + ") must be positive");
      }
      this.ownerProcessPid = ownerProcessPid;
      this.ownershipAcquiredAtMs = ownershipAcquiredAtMs;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (o == null || getClass() != o.getClass()) return false;

      OwnershipInfo info = (OwnershipInfo)o;
      return ownerProcessPid == info.ownerProcessPid && ownershipAcquiredAtMs == info.ownershipAcquiredAtMs;
    }

    @Override
    public int hashCode() {
      int result = ownerProcessPid;
      result = 31 * result + Long.hashCode(ownershipAcquiredAtMs);
      return result;
    }

    @Override
    public String toString() {
      return "OwnershipInfo{owner pid: " + ownerProcessPid + ", acquired at: " + ownershipAcquiredAtMs + '}';
    }
  }
}
