// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.mmapped;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.ThrottledLogger;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.util.io.CleanableStorage;
import com.intellij.util.io.ClosedStorageException;
import com.intellij.util.io.IOUtil;
import com.intellij.util.io.Unmappable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.Closeable;
import java.io.Flushable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static com.intellij.util.SystemProperties.getBooleanProperty;
import static com.intellij.util.SystemProperties.getIntProperty;
import static java.nio.ByteOrder.nativeOrder;
import static java.nio.channels.FileChannel.MapMode.READ_WRITE;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * Storage over memory-mapped file.
 * Hides most of the peculiarities of mmapped-files.
 * But still very low-level, so use with caution -- or better don't. Better use higher-level components, like
 * {@link com.intellij.openapi.vfs.newvfs.persistent.mapped.MappedFileStorageHelper} or {@link com.intellij.openapi.vfs.newvfs.persistent.dev.FastFileAttributes}
 * For create/open use {@link MMappedFileStorageFactory} instead of ctor
 */
@ApiStatus.Internal
public final class MMappedFileStorage implements Closeable, Flushable, Unmappable, CleanableStorage {
  static final Logger LOG = Logger.getInstance(MMappedFileStorage.class);
  private static final ThrottledLogger THROTTLED_LOG = new ThrottledLogger(LOG, 1000);

  /**
   * Use fsync() on .flush() by default? <br/>
   * Under normal conditions, there is no need to issue .fsync() on mapped storages -- OS is responsible
   * for page flushing even if an app crashes.<br/>
   * The only reason for doing .fsync() is to prevent data loss on OS crash/power outage, which is
   * a) quite rare cases
   * b) I doubt our persistent data structures really <i>could</i> provide reliability in such cases anyway
   * -- so the flag is false by default.<br/>
   * The flag seems quite generic, so made public, for all memory-mapped storages to refer.
   */
  public static final boolean FSYNC_ON_FLUSH_BY_DEFAULT = getBooleanProperty("MMappedFileStorage.FSYNC_BY_DEFAULT_ON_FLUSH", false);


  /** Do file-expansion in such a way that it could be continued & finished even if the application crashed & restarted in the middle */
  private static final boolean CRASH_TOLERANT_EXPANSION = getBooleanProperty("MMappedFileStorage.CRASH_TOLERANT_EXPANSION", true);

  /// Defines the _default_ page region allocator for all storages
  static final FileRegionAllocatorFactory PAGE_REGION_ALLOCATOR_BY_DEFAULT =
    switch (System.getProperty("MMappedFileStorage.DEFAULT_REGION_ALLOCATION", "ZERO_FILLING")) {
      case "ZERO_FILLING" -> FileRegionAllocatorFactory.ZERO_FILLING;
      case "WRITE_BEYOND_EOF" -> FileRegionAllocatorFactory.WRITE_BEYOND_EOF;
      case "NATIVE_JDK" -> FileRegionAllocatorFactory.NATIVE_JDK;
      default -> {
        LOG.warn(
          "`MMappedFileStorage.DEFAULT_REGION_ALLOCATION` is invalid: [" +
          System.getProperty("MMappedFileStorage.DEFAULT_REGION_ALLOCATION", "ZERO_FILLING") +
          "] -> fallback to ZERO_FILLING"
        );
        yield FileRegionAllocatorFactory.ZERO_FILLING;
      }
    };

  /**
   * On .close() check that storage file and parent folder do exist.
   * Log warning if they don't -- which means that storage file(s) was removed from disk _before_ close.
   */
  private static final boolean WARN_OF_DELETED_STORAGES_USE = getBooleanProperty("MMappedFileStorage.WARN_OF_DELETED_STORAGES_USE", true);

  //============== statistics/monitoring: ===================================================================

  //Keep track of mapped buffers allocated & their total size, numbers are reported to OTel.Metrics.
  //Why: mapped buffers are limited resources (~16k on linux by default?), so it is worth monitoring
  //     how we use them, and issuing an alarm early on, as we start to use too many

  /** Log warn if > PAGES_TO_WARN_THRESHOLD pages were mapped */
  private static final int PAGES_TO_WARN_THRESHOLD = getIntProperty("vfs.memory-mapped-storage.pages-to-warn-threshold", 1024);


  private static volatile int openedStoragesCount = 0;
  private static final AtomicInteger totalPagesMapped = new AtomicInteger();
  private static final AtomicLong totalBytesMapped = new AtomicLong();
  /** total time (nanos) spent inside {@link Page#map(FileRegionAllocatorFactory.FileRegionAllocator, int, Arena)} call */
  private static final AtomicLong totalTimeForPageMapNs = new AtomicLong();

  /** Track opened storages to prevent open the same file more than once: Map[absolutePath -> storage] */
  //@GuardedBy(openedStorages)
  private static final Map<Path, MMappedFileStorage> openedStorages = new HashMap<>();

  //=========================================================================================================


  private final Path storagePath;

  private final int pageSize;
  private final int pageSizeMask;
  private final int pageSizeBits;

  /** Controls all pages lifespan; 'shared' to make mapped pages accessible from all threads */
  private final Arena pagesArena = Arena.ofShared();

  private final transient Object pagesLock = new Object();
  /** see comments in {@link #pageByIndex(int)} */
  @SuppressWarnings("FieldAccessedSynchronizedAndUnsynchronized")
  private Page[] pages;

  private final boolean fsyncOnFlush;

  /// Owns the storage file: the storage does all the file IO through it
  private final FileRegionAllocatorFactory.FileRegionAllocator regionAllocator;

  /// Have storage resources been released?
  /// There is a difference between 'closed' and 'resources released': storage is open until `regionAllocator.isOpen()`, but it
  /// could be `!regionAllocator.isOpen()` while resources is not yet closed -- e.g. the file could be closed from outside this
  /// class, by `interrupt()`-ing its operations => we need a separate flag
  private volatile boolean resourcesReleased = false;
  /**
   * Stack trace of {@linkplain #close()} call -- stored to provide more information to 'already closed' exception
   * in use-after-close scenario
   */
  //@GuardedBy(pagesLock)
  private transient Exception closeStackTrace = null;

  /** Use {@link MMappedFileStorageFactory} */
  MMappedFileStorage(@NotNull Path path,
                     int pageSize,
                     @NotNull FileRegionAllocatorFactory pageRegionAllocator,
                     boolean fsyncOnFlush) throws IOException {
    this(path, pageSize, 0, pageRegionAllocator, fsyncOnFlush);
  }

  private MMappedFileStorage(Path path,
                             int pageSize,
                             int pagesCountToMapInitially,
                             @NotNull FileRegionAllocatorFactory pageRegionAllocator,
                             boolean fsyncOnFlush) throws IOException {
    if (pageSize <= 0) {
      throw new IllegalArgumentException("pageSize(=" + pageSize + ") must be >0");
    }
    if (Integer.bitCount(pageSize) != 1) {
      throw new IllegalArgumentException("pageSize(=" + pageSize + ") must be a power of 2");
    }
    if (pagesCountToMapInitially < 0) {
      throw new IllegalArgumentException("pagesCountToMapInitially(=" + pagesCountToMapInitially + ") must be >= 0");
    }

    pageSizeBits = Integer.numberOfTrailingZeros(pageSize);
    pageSizeMask = pageSize - 1;
    this.pageSize = pageSize;

    this.fsyncOnFlush = fsyncOnFlush;

    Path absolutePath = path.toAbsolutePath();
    this.storagePath = absolutePath;

    synchronized (openedStorages) {
      MMappedFileStorage alreadyExistingStorage = openedStorages.get(absolutePath);
      if (alreadyExistingStorage != null) {
        if (!alreadyExistingStorage.isOpen()) {
          //ideally, it should be unreachable: storage.close() should remove the storage from openedStorages;
          // but there are some corner-cases there storage is closed implicitly, but interrupt-ing its file
          // IO, in which case storage.close() may be walked around:
          LOG.warn("Storage[" + absolutePath + "] is closed, but not removed from openedStorages registry " +
                   "=> replace it with the newly opened storage");
        }
        else {
          throw new IllegalStateException("Storage[" + absolutePath + "] is already opened (and not yet closed)" +
                                          " -- can't open same file more than once");
        }
      }

      regionAllocator = pageRegionAllocator.open(storagePath);

      //map initial pages:
      pages = new Page[pagesCountToMapInitially];
      for (int i = 0; i < pagesCountToMapInitially; i++) {
        pageByIndex(i);
      }

      openedStorages.put(absolutePath, this);
      //noinspection AssignmentToStaticFieldFromInstanceMethod
      openedStoragesCount++;
    }
  }

  public Path storagePath() {
    return storagePath;
  }

  public int pageSize() {
    return pageSize;
  }

  public ByteOrder byteOrder() {
    return nativeOrder();
  }

  public boolean isOpen() {
    return regionAllocator.isOpen();
  }

  /**
   * @return current file size. Returned size is always N*pageSize
   * </p>
   * <b>BEWARE</b>: file pages are mapped <i>lazily</i>, hence if file size = N*pageSize -- it does NOT mean there
   * are N {@link Page}s currently mapped into memory -- it could be only pages #0, 5, 8, N-1 are mapped, but
   * pages in between those were never requested, hence not mapped (yet?).
   */
  public long actualFileSize() throws IOException {
    synchronized (pagesLock) {
      //MMappedFileStorageFactory.dealWithPageUnAlignedFileSize() ensures channel.size must be aligned with page size.
      // Lock the pages to prevent file expansion (file expansion also acquires .pagesLock, see .pageByOffset())
      //    If file is expanded concurrently with this method, we could see not-pageSize-aligned file size,
      //    which is confusing to deal with.
      //    Better to just prohibit such cases: file expansion (=new page allocation) is a relatively rare
      //    event, so this lock is mostly uncontended, so the cost is negligible.
      long fileSize = regionAllocator.size();
      if ((fileSize & pageSizeMask) != 0) {
        throw new AssertionError("Bug: [" + storagePath + "].fileSize(=" + fileSize + ") is not pageSize(=" + pageSize + ")-aligned");
      }
      return fileSize;
    }
  }

  public @NotNull Page pageByOffset(long offsetInFile) throws IOException {
    int pageIndex = pageIndexByOffset(offsetInFile);
    return pageByIndex(pageIndex);
  }

  public @NotNull Page pageByIndex(int pageIndex) throws IOException {
    //We access .pages through data-race. This is a benign race, though: basically, the only values one could
    // read from .pages[i] is {null, Page(i)} -- because those are the only values that are written to .pages[i]
    // across all the codebase, and JMM guarantees no 'out-of-thin-air' values even in the presence of data race.
    //Now Page class is immutable (all fields final), hence it could be 'safe-published' even through data race,
    // so if we read non-null value from .pages[pageIndex] value -- it is a correctly initialized Page(pageIndex)
    // value that is OK to use. If we read null -- we dive into .pageByIndexLocked() there everything (.pages
    // resizing and new page mapping) happens under good-old exclusive lock, that guarantees visibility of all
    // changes done by other threads, and absence of Page duplicates.
    //
    Page page = pageOrNull(pages, pageIndex);
    if (page == null) {
      page = pageByIndexLocked(pageIndex);
    }
    return page;
  }

  public int pageIndexByOffset(long offsetInFile) {
    if (offsetInFile < 0) {
      throw new IllegalArgumentException("offsetInFile(=" + offsetInFile + ") must be >=0");
    }
    return Math.toIntExact(offsetInFile >> pageSizeBits);
  }

  public int toOffsetInPage(long offsetInFile) {
    return (int)(offsetInFile & pageSizeMask);
  }

  ///Closes the storage and unmaps all its buffers/memory segments.
  ///After this method call accessing any of this storage page-buffers/segments throws an [IllegalStateException].
  @Override
  public void close() throws IOException {
    closeStorageAndUnmapMemory();
  }

  ///Closes the storage and unmaps all its buffers/memory segments.
  ///After this method call accessing any of this storage page-buffers/segments throws an [IllegalStateException].
  ///
  ///Today it is == [close()], left for compatibility with [Unmappable].
  @Override
  public void closeAndUnsafelyUnmap() throws IOException {
    closeStorageAndUnmapMemory();
  }

  /// Issues [fsync] if [fsyncOnFlush] configuration parameter is set, does nothing otherwise.
  ///
  /// For mmapped storages 'flush' has ambiguous semantics: normally 'flush' ~= 'everything is stored on disk', but really
  ///  flush-like methods just write in-memory buffers to a file-handle -- which doesn't guarantee data lends on disk physically,
  ///  usually data just lends in an OS file-cache. Normally, 'flush' doesn't invoke 'fsync' afterward, since it is quite expensive.
  /// For mmapped storages such-defined 'flush' is just noop, since the data is always written into OS file-cache. Which makes the
  ///  developers of mmapped storages to question: 'should I call fsync in my flush to do _something_'? -- and none of the answers
  /// is perfect.
  /// So this method is introduced: one could call it everywhere a regular 'flush' should be called, and configure mmappedStorage
  ///  in ctor about how to react on it. [fsync] is left for the cases the explicit syncing is needed, like guarantee some state
  /// change definitely persists even OS crash.
  @Override
  public void flush() throws IOException {
    if (fsyncOnFlush) {
      fsync();
    }//else -> do nothing
  }

  /// Consider using [flush] in more mundane cases
  public void fsync() throws IOException {
    if (regionAllocator.isOpen()) {
      regionAllocator.fsync();
    }
  }

  @Override
  public void closeAndClean() throws IOException {
    closeStorageAndUnmapMemory();
    FileUtil.delete(storagePath);
  }

  /**
   * Fills with zeroes a region {@code [startOffsetInFile..endOffsetInFile]} (both ends inclusive)
   * </p>
   * <b>BEWARE</b>: Method checks offsets for negativity, and throws {@link IllegalArgumentException}, but doesn't
   * check anything else, just does what was asked: i.e.
   * 1) if (end < start)         => method zeroize nothing
   * 2) if (end   > end-of-file) => method zeroize until the end requested, _expanding_ file along the way
   */
  public void zeroizeRegion(long startOffsetInFile,
                            long endOffsetInFile) throws IOException {
    if (startOffsetInFile < 0) {
      throw new IllegalArgumentException("startOffsetInFile(=" + startOffsetInFile + ") must be >=0");
    }
    if (endOffsetInFile < 0) {
      throw new IllegalArgumentException("endOffsetInFile(=" + endOffsetInFile + ") must be >=0");
    }
    for (long offset = startOffsetInFile; offset <= endOffsetInFile; ) {
      Page page = pageByOffset(offset);

      int startOffsetInPage = toOffsetInPage(offset);
      int endOffsetInPage = endOffsetInFile > page.lastOffsetInFile() ?
                            pageSize - 1 : toOffsetInPage(endOffsetInFile);
      page.pageSegment.asSlice(startOffsetInPage, endOffsetInPage - startOffsetInPage + 1L).fill((byte)0);

      offset += (endOffsetInPage - startOffsetInPage) + 1;
    }
  }

  /**
   * Fills with zeroes a region starting with startOffsetInFile (inclusive) and until the end-of-file.
   * If startOffsetInFile is beyond EOF -- do nothing
   */
  public void zeroizeTillEOF(long startOffsetInFile) throws IOException {
    long actualFileSize = actualFileSize();
    if (actualFileSize == 0) {
      return;
    }
    zeroizeRegion(startOffsetInFile, actualFileSize - 1);
  }

  @Override
  public String toString() {
    return "MMappedFileStorage[" + storagePath + "]" +
           "[" + pages.length + " pages of " + pageSize + "b]{fsyncOnFlush: " + fsyncOnFlush + "}";
  }

  private void closeStorageAndUnmapMemory() throws IOException {
    boolean actuallyClosed = false;// i.e. not already closed
    try {
      synchronized (pagesLock) {
        if (!resourcesReleased) {
          try {
            regionAllocator.close();
          }
          finally {
            if (pagesArena.scope().isAlive()) {
              pagesArena.close();
            }
            for (Page page : pages) {
              if (page != null) {
                unregisterMappedPage(pageSize);
              }
            }
            Arrays.fill(pages, null);
            actuallyClosed = true;

            this.resourcesReleased = true;
            this.closeStackTrace = new Exception("Close stack trace");
          }
        }
      }
    }
    finally {
      synchronized (openedStorages) {
        MMappedFileStorage removed = openedStorages.get(storagePath);
        if (removed == this) {
          //noinspection resource
          openedStorages.remove(storagePath);
          //noinspection AssignmentToStaticFieldFromInstanceMethod
          openedStoragesCount--;
        }
      }
    }

    if (actuallyClosed && WARN_OF_DELETED_STORAGES_USE) {
      Path parent = storagePath.getParent();
      if (!Files.exists(parent)) {
        LOG.warn("Storage parent dir[" + parent.toAbsolutePath() + "] is not exist: storage files were removed while wasn't yet closed!",
                 new IOException("Storage parent dir has disappeared")
        );
      }
      else {
        if (!Files.exists(storagePath)) {
          LOG.warn("Storage[" + storagePath.toAbsolutePath() + "] is not exist: storage file was removed while wasn't yet closed!",
                   new IOException("Storage parent file has disappeared"));
        }
      }
    }
  }

  /** @return stacktrace of place there storage was closed, or null, if it not yet closed */
  public @Nullable Exception getCloseStackTrace() {
    synchronized (pagesLock) {
      return closeStackTrace;
    }
  }

  ///Converts an FFM access failure after close into the storage exception expected by higher layers
  /// How to use:
  /// ```
  /// Page page = storage.pageByOffset(...);
  /// MemorySegment pageMemorySegment = page.rawPageSegment();
  /// try {
  ///   pageMemorySegment.something();
  /// }
  /// catch (IllegalStateException e) {
  ///   throw storage.asClosedStorageException(e);
  /// }
  /// ```
  @ApiStatus.Internal
  public @NotNull ClosedStorageException asClosedStorageException(@NotNull IllegalStateException error) {
    synchronized (pagesLock) {
      if (pagesArena.scope().isAlive()) {
        throw error;
      }

      var exception = new ClosedStorageException("Storage already closed: " + storagePath);
      exception.initCause(error);
      if (closeStackTrace != null) {
        exception.addSuppressed(closeStackTrace);
      }
      return exception;
    }
  }

  private Page pageByIndexLocked(int pageIndex) throws IOException {
    synchronized (pagesLock) {
      if (!regionAllocator.isOpen()) {
        ClosedStorageException ex = new ClosedStorageException("Storage already closed");
        if (closeStackTrace != null) {
          ex.addSuppressed(closeStackTrace);
        }
        throw ex;
      }
      if (pageIndex >= pages.length) {
        pages = Arrays.copyOf(pages, pageIndex + 1);
      }
      Page page = pages[pageIndex];

      if (page == null) {
        page = new Page(regionAllocator, pageIndex, pagesArena, pageSize, byteOrder());
        pages[pageIndex] = page;

        registerMappedPage(pageSize);
      }
      return page;
    }
  }

  private static @Nullable Page pageOrNull(Page[] pages,
                                           int pageIndex) {
    if (0 <= pageIndex && pageIndex < pages.length) {
      return pages[pageIndex];
    }
    return null;
  }

  @ApiStatus.Internal
  public static final class Page {
    private final int pageIndex;
    private final int pageSize;
    private final long offsetInFile;
    private final MemorySegment pageSegment;
    ///A view on [pageSegment] -- left for backward-compatibility
    private final transient ByteBuffer pageBuffer;

    private Page(@NotNull FileRegionAllocatorFactory.FileRegionAllocator regionAllocator,
                 int pageIndex,
                 @NotNull Arena segmentsOwningArena,
                 int pageSize,
                 @NotNull ByteOrder byteOrder) throws IOException {
      this.pageIndex = pageIndex;
      this.pageSize = pageSize;
      this.offsetInFile = pageIndex * (long)pageSize;
      this.pageSegment = map(regionAllocator, pageSize, segmentsOwningArena);
      this.pageBuffer = pageSegment.asByteBuffer().order(byteOrder);
    }

    private MemorySegment map(@NotNull FileRegionAllocatorFactory.FileRegionAllocator regionAllocator,
                              int pageSize,
                              @NotNull Arena pagesArena) throws IOException {
      //MAYBE RC: this could cause noticeable pauses, hence it may worth to enlarge file in advance, async.
      //          i.e. schedule enlargement as soon as last page is 50% full?
      //          It wouldn't work good for completely random-access storages, but most our use-cases are either append-only
      //          logs, or file-attributes, which indexed by fileId, which are growing quite monotonically, so it may work.
      //          ...But it is tricky to implement it on MMappedFileStorage level, since MMappedFileStorage has only info
      //          about page usage, but no info about page content usage -- i.e. MMappedFileStorage doesn't know which bytes
      //          on the page is already accessed by client(s), to forecast how soon the page will be 'exhausted' and the next
      //          page likely requested. 'Clients' on the other side, have this information, so it is much easier to implement
      //          forecasting on the client level -- but making it per-client is much less universal/more intrusive solution.

      long startedAtNs = System.nanoTime();
      try {
        return regionAllocator.mmap(offsetInFile, pageSize, pagesArena);
      }
      finally {
        long timeSpentNs = System.nanoTime() - startedAtNs;
        totalTimeForPageMapNs.addAndGet(timeSpentNs);
      }
    }

    public ByteBuffer rawPageBuffer() {
      return pageBuffer;
    }

    public MemorySegment rawPageSegment() {
      return pageSegment;
    }

    public long firstOffsetInFile() {
      return offsetInFile;
    }

    public long lastOffsetInFile() {
      return offsetInFile + pageSize - 1;
    }

    @Override
    public String toString() {
      return "Page[#" + pageIndex + "]{offset: " + offsetInFile + ", length: " + pageBuffer.capacity() + " b}";
    }
  }

  // ============ statistics accessors ======================================================================

  public static int openedStoragesCount() {
    return openedStoragesCount;
  }

  public static int totalPagesMapped() {
    return totalPagesMapped.get();
  }

  public static long totalBytesMapped() {
    return totalBytesMapped.get();
  }

  /** total time spent inside {@link Page#map(FileRegionAllocatorFactory.FileRegionAllocator, int, Arena)} call (including file expansion/zeroing, if needed) */
  public static long totalTimeForPageMap(@NotNull TimeUnit unit) {
    return unit.convert(totalTimeForPageMapNs.get(), NANOSECONDS);
  }

  // ============ statistics infra  ========================================================================

  private static void registerMappedPage(int pageSize) {
    int pagesMapped = totalPagesMapped.incrementAndGet();
    totalBytesMapped.addAndGet(pageSize);

    if (pagesMapped > PAGES_TO_WARN_THRESHOLD) {
      THROTTLED_LOG.warn("Too many pages were mapped: " + pagesMapped + " > " + PAGES_TO_WARN_THRESHOLD + " threshold. " +
                         "Total mapped size: " + totalBytesMapped.get() + " bytes, storages: " + openedStoragesCount);
    }
  }

  private static void unregisterMappedPage(int pageSize) {
    totalPagesMapped.decrementAndGet();
    totalBytesMapped.addAndGet(-pageSize);
  }

  /**
   * How a storage opens its file, and makes the file region of a new page before it maps the region.
   * The allocator owns the opened file: the storage does all the file IO through it => the allocator
   * decides how to open the file, how to expand it, and how to deal with e.g. expansion interrupted in
   * the middle by app crash, etc.
   * <p/>
   * By default, it gives no concurrency guarantees -- thread-safety is up to clients
   */
  @ApiStatus.Internal
  public interface FileRegionAllocatorFactory {
    /// Opens the storage file, creates it if absent
    /// @return the allocator that owns the opened file
    @NotNull FileRegionAllocator open(@NotNull Path storagePath) throws IOException;

    /// The allocator bound to the particular storage file: owns the opened file until [#close()].
    interface FileRegionAllocator extends Closeable {
      /// Maps the `[offsetInFile, offsetInFile+pageSize)` region into memory.
      /// Ensures the region exists in the file: i.e. expands the file, zeroes the region, if needed -- details are
      /// implementation specific.
      ///
      /// Must not change the part of the region that is already in the file -- unless the allocator knows its previous
      /// allocation of the region was not finished, so the region was never given out for use.
      ///
      /// @return the mapped region, its lifetime is controlled by the `arena`
      @NotNull MemorySegment mmap(long offsetInFile,
                                  int pageSize,
                                  @NotNull Arena arena) throws IOException;

      /// @return the current file size
      long size() throws IOException;

      /// @return false if the file is closed -- i.e. after [#close()], but also if the file was closed by an interrupt of its IO
      boolean isOpen();

      /// Force all the file changes to the disk
      void fsync() throws IOException;

      /// Close the file. Mapped regions stay valid until their arena is closed
      @Override
      void close() throws IOException;
    }

    /// Base for the allocators over a [FileChannel]: a subclass decides only how to allocate a new region.
    /// A factory opens the channel, so it can choose the open options
    abstract class FileChannelRegionAllocator implements FileRegionAllocator {
      protected final @NotNull FileChannel channel;

      protected FileChannelRegionAllocator(@NotNull FileChannel channel) {
        this.channel = channel;
      }

      /// Ensure the region `[offsetInFile, offsetInFile+pageSize)` exists in the file, and its part beyond the current EOF
      /// reads as zeros: see the contract of [#mmap(long, int, Arena)]
      protected abstract void ensureRegionAllocated(long offsetInFile,
                                                    int pageSize) throws IOException;

      @Override
      public @NotNull MemorySegment mmap(long offsetInFile,
                                         int pageSize,
                                         @NotNull Arena arena) throws IOException {
        //Allocate first: mmap of a region beyond EOF is an 'undefined behavior' (see ZeroFillingRegionAllocatorFactory comments)
        ensureRegionAllocated(offsetInFile, pageSize);
        return channel.map(READ_WRITE, offsetInFile, pageSize, arena);
      }

      @Override
      public long size() throws IOException {
        return channel.size();
      }

      @Override
      public boolean isOpen() {
        return channel.isOpen();
      }

      @Override
      public void fsync() throws IOException {
        channel.force(true);
      }

      @Override
      public void close() throws IOException {
        channel.close();
      }
    }

    /// Reliable, but slow for large pages: writes zeros into the whole new region, see [ZeroFillingRegionAllocatorFactory]
    FileRegionAllocatorFactory ZERO_FILLING = new ZeroFillingRegionAllocatorFactory();

    /// Fast, but risky: writes a single byte at the end of the new region, so the file could stay sparse, see
    /// [WriteBeyondEOFRegionAllocatorFactory]
    FileRegionAllocatorFactory WRITE_BEYOND_EOF = new WriteBeyondEOFRegionAllocatorFactory();

    /// Fast, but risky: lets [FileChannel#map] expand the file natively, so the file could stay sparse, see
    /// [NativeJDKExpansionRegionAllocatorFactory]
    FileRegionAllocatorFactory NATIVE_JDK = new NativeJDKExpansionRegionAllocatorFactory();

    /// Writes zeros into the whole new region, so the FS allocates all its blocks right away.
    /// Uses [RegionAllocationAtomicityLock] to finish the allocation after a crash in the middle of it
    final class ZeroFillingRegionAllocatorFactory implements FileRegionAllocatorFactory {
      @Override
      public @NotNull FileRegionAllocator open(@NotNull Path storagePath) throws IOException {
        RegionAllocationAtomicityLock regionAllocationAtomicityLock = RegionAllocationAtomicityLock.defaultLock(storagePath);
        FileChannel channel = FileChannel.open(storagePath, READ, WRITE, CREATE);
        return new FileChannelRegionAllocator(channel) {
          @Override
          protected void ensureRegionAllocated(long offsetInFile,
                                               int pageSize) throws IOException {
            ZeroFillingRegionAllocatorFactory.ensureRegionAllocated(regionAllocationAtomicityLock, channel, offsetInFile, pageSize);
          }
        };
      }

      private static void ensureRegionAllocated(@NotNull RegionAllocationAtomicityLock regionAllocationAtomicityLock,
                                                @NotNull FileChannel channel,
                                                long offsetInFile,
                                                int pageSize) throws IOException {
        //Why do we zero a page via writing to FileChannel, and not just mmap page, and then fill the mmapped buffer with
        // zeros? Because mmap is tricky: it is possible to write to a mmapped buffer beyond current EOF -- but it is
        // an 'undefined behavior', and results vary on different platforms, and could be anything: OK, SIGBUS, very
        // tricky bugs...
        //Why do we write zeros from start to finish, and not just write single 0 at the end of region, and allow OS
        // to expand the file and fill everything until new EOF? Because on many modern FSes file could be sparse, and
        // a single write to the far end of the file could leave a huge unallocated gap in the middle of the file -- the
        // gap which lately could lead to SIGBUS if e.g. there is no disk space to allocate block for it.
        // Filling the file explicitly by writing zeroes _seems to_ (as of today) forces FS to allocate all the blocks
        // immediately -- so lack of disk space or any other disk-related issues present themselves as an IOException,
        // and not as SIGBUS.

        RegionAllocationAtomicityLock.Region region = regionAllocationAtomicityLock.region(offsetInFile, pageSize);

        //The difference between the branches:
        //In the 'correct' branch: we don't touch the already existing part of the file -- because it could be already
        //  written to, and we don't want to write zeroes over that data.
        //In the unfinished (='recovering') branch: we intentionally zero _all_ the region -- because we know we didn't
        //  finish page allocation, so page wasn't published for use => nobody should _legally_ write anything meaningful
        //  into it, but page-zeroing is likely also un-finished, hence it could be some _garbage_ on the page, which we
        //  want to erase
        if (region.isUnfinished()) {
          //recover from page-allocation-and-zeroing-interrupted-in-the-middle
          LOG.warn("mmapped file region " + region + " allocation & zeroing has been started, " +
                   "but hasn't been properly finished -- IDE was crashed/killed? -> try finishing the job");
          IOUtil.fillFileRegionWithZeros(channel, offsetInFile, offsetInFile + pageSize);
          region.finish();//don't use 'finally': we want to mark region 'finished' only if file region allocation & zeroing was _successful_
        }
        else if (channel.size() < offsetInFile + pageSize) {
          //regular path: allocate new region
          region.start();
          IOUtil.allocateFileRegion(channel, offsetInFile + pageSize);
          region.finish();//don't use 'finally': we want to mark region 'finished' only if file region allocation & zeroing was _successful_
        }
        //else: the region is already successfully fully allocated => nothing to allocate => skip the .lock-file create & delete
      }

      @Override
      public String toString() {
        return "ZERO_FILLING";
      }
    }

    /// Writes a single byte at the end of the new region: expect the FS expands (and fill with zeroes) the file up to it.
    /// Usually it is quite faster than [ZeroFillingRegionAllocatorFactory], but the FS can leave the new region unallocated (sparse).
    /// If a lack of disk space shows up later => an attempt by OS to flush the mmapped page would trigger a SIGBUS -- see the comments
    /// in [ZeroFillingRegionAllocatorFactory#ensureRegionAllocated(RegionAllocationAtomicityLock, FileChannel, long, int)].
    ///
    /// Likely behavior on different OSes:
    /// - Linux: most modern FSes make the region 'sparse' -- i.e. file expansion costs ~nothing (some constant overhead), but disk
    ///   space is NOT reserved => SIGBUS risk in case of out-of-disk-space in the future;
    /// - Win/NTFS: likely lazily (asynchronously) fills the region with zeroes, but the disk space is reserved -- so SIGBUS is not
    ///   an issue, but lazy zeroing could induce some cost later on;
    /// - macOS/APFS: according to APFS docs, the region remains 'sparse', i.e. costs ~nothing (probably, the last block is still
    ///   allocated and zeroed?), but disk space is NOT reserved => same SIGBUS risk in case of out-of-disk-space;
    ///
    /// **BEWARE:** it is assumed that an OS expands the file 'atomically' -- it is either expanded, or not, but never in-between
    /// => which is why this allocator doesn't use [RegionAllocationAtomicityLock]. If this assumption turns out to be false,
    ///  [RegionAllocationAtomicityLock] may be needed.
    final class WriteBeyondEOFRegionAllocatorFactory implements FileRegionAllocatorFactory {

      @Override
      public @NotNull FileRegionAllocator open(@NotNull Path storagePath) throws IOException {
        FileChannel channel = FileChannel.open(storagePath, READ, WRITE, CREATE);
        return new FileChannelRegionAllocator(channel) {
          @Override
          protected void ensureRegionAllocated(long offsetInFile,
                                               int pageSize) throws IOException {
            long regionEndOffset = offsetInFile + pageSize;
            if (channel.size() < regionEndOffset) {
              ByteBuffer singleZeroByte = ByteBuffer.wrap(new byte[1]);
              channel.write(singleZeroByte, regionEndOffset - 1);
            }
          }
        };
      }

      @Override
      public String toString() {
        return "WRITE_BEYOND_EOF";
      }
    }

    /// Does nothing on its own: relies on [FileChannel#map] implementation to expand the file if the region is beyond EOF.
    ///
    /// This is an implementation detail: [FileChannel#map] contract doesn't promise file expansion -- quite the opposite,
    /// it warns about writing beyond current EOF being an 'undefined behavior' -- but the actual JDK's implementation does
    /// expand the file natively: with `ftruncate` on Unix, and with `SetFileInformationByHandle` on Windows. In both cases
    /// it seems to be ~the fastest way available to expand the file with 'sparse' region.
    ///
    /// **BEWARE:**
    /// - the new region stays unallocated (sparse) on Linux and macOS/APFS, with the same SIGBUS risk as
    ///   [WriteBeyondEOFRegionAllocatorFactory];
    /// - on Win/NTFS a new region is allocated on disk, so no SIGBUS risk on out-of-disk-space, but zeroing is executed lazily/async,
    ///   so its overhead could still be noticeable later on;
    /// - the file expansion is a JDK [FileChannel] implementation detail, not its contract: another [FileChannel] implementation
    ///   (e.g. a future JBR's) could skip expanding the file -- then the mapping beyond EOF becomes an 'undefined behavior';
    /// - implementation assumes the file expansion is atomic, the same as [WriteBeyondEOFRegionAllocatorFactory] does, so it
    ///   doesn't use [RegionAllocationAtomicityLock]
    final class NativeJDKExpansionRegionAllocatorFactory implements FileRegionAllocatorFactory {
      @Override
      public @NotNull FileRegionAllocator open(@NotNull Path storagePath) throws IOException {
        FileChannel channel = FileChannel.open(storagePath, READ, WRITE, CREATE);
        return new FileChannelRegionAllocator(channel) {
          @Override
          protected void ensureRegionAllocated(long offsetInFile,
                                               int pageSize) {
            //do nothing: rely on channel.map(READ_WRITE, ...) to expand the file itself
          }
        };
      }

      @Override
      public String toString() {
        return "NATIVE_JDK";
      }
    }


    // There is also an option to expand file with RandomAccessFile.setLength(): it has almost the same native
    // implementation as we assume for NativeJDKExpansionRegionAllocatorFactory (ftruncate/SetEndOfFile), but
    // with slightly safer guarantees: .setLength() at least formally promises to expand the file length, while
    // FileChannel.map() doesn't promise anything like that -- and we know that it does that only from JDK sources
    // and experiments.
    // But RandomAccessFile.setLength() has problem: our JBR re-implements java.io via java.nio (to support Eel),
    // and in that re-implementation .setLength() is re-implemented with plain write(zeroes), same as in
    // ZeroFillingRegionAllocatorFactory -- so, in JBR this is not better than ZeroFillingRegionAllocatorFactory.
  }

  /**
   * Expanding & zeroing the file region before the actual mmapping (see {@link FileRegionAllocatorFactory}, e.g. {@link FileRegionAllocatorFactory.ZeroFillingRegionAllocatorFactory})
   * may be non-atomic: i.e. app crash/kill could interrupt the method call in the middle. This could lead to either not-fully-expanded
   * file (i.e. file.length != N*pageSize), or expanded, but not fully zeroed (i.e. there is some garbage in the file).
   * <p/>
   * Both scenarios quite probably were observed: there are quite a lot of EAs (e.g. EA-236640, EA-966425,...) about
   * "fileSize(=8323072 b) is not page(=4194304 b)-aligned", and there are a lot of other bugs that could be explained
   * (maybe partially) by non-zeroed mmapped storage page.
   * <p/>
   * Solution to the issue: somehow register (in a persistent way) the start of region allocation-and-zeroing process,
   * and if the process was interrupted by the application crash -- finish it on app restart.
   * <p/>
   * Different implementations could be used for that 'persistent registering' -- so the interface.
   * The simplest (default) implementation is now based on file-lock.
   * Use:
   * <pre>
   *   Region region = lock.region(regionStartOffset, pageSize)
   *   if(region.isUnfinished()){
   *    //finalize region expansion/zeroing
   *   }
   *   else{
   *     region.start()
   *     //do region expansion/zeroing
   *   }                                  `
   *   region.finish();
   * </pre>
   */
  public interface RegionAllocationAtomicityLock {
    Region region(long regionStartOffset, int pageSize) throws IOException;

    interface Region {
      boolean isUnfinished();

      /** throws exception if already started & not finished */
      void start() throws IOException;

      /** throws exception if not yet started */
      void finish() throws IOException;
    }

    static RegionAllocationAtomicityLock defaultLock(@NotNull Path mainStorageFile) {
      if (CRASH_TOLERANT_EXPANSION) {
        return new FileBasedRegionAllocationLock(mainStorageFile);
      }
      else {
        return new NoLock();
      }
    }

    /**
     * Creates a '.lock' file to mark "file expansion/zeroing is running" -- i.e. relies on file creation/deletion to
     * be atomic on the host machine file-system.
     * <p>
     * Implementation assumes no concurrency: it seems like there is no need to handle concurrency -- region allocation
     * is called under the storage.pagesLock, and it must be only a single storage for the particular file in the JVM
     * -- {@link MMappedFileStorage} ctor checks for that.
     * This constraint could be bypassed by using symlinks or opening file from another process -- but all bets are off then.
     */
    class FileBasedRegionAllocationLock implements RegionAllocationAtomicityLock {

      private final Path mainStoragePath;

      public FileBasedRegionAllocationLock(@NotNull Path mainStoragePath) { this.mainStoragePath = mainStoragePath; }

      @Override
      public Region region(long regionStartOffset,
                           int pageSize) throws IOException {
        Path mappingLockPath = mainStoragePath.resolveSibling("." + mainStoragePath.getFileName() + "." + regionStartOffset + ".lock");
        return new RegionImpl(mainStoragePath, mappingLockPath, regionStartOffset, pageSize);
      }

      private static final class RegionImpl implements Region {
        private final Path mainStoragePath;
        private final Path mappingLockFile;
        private final long regionStartOffset;
        private final int pageSize;

        private RegionImpl(@NotNull Path mainStoragePath, //for debug
                           @NotNull Path mappingLockFile,
                           long regionStartOffset,
                           int pageSize) {
          this.mainStoragePath = mainStoragePath;
          this.mappingLockFile = mappingLockFile;
          this.regionStartOffset = regionStartOffset;
          this.pageSize = pageSize;
        }

        @Override
        public void start() throws IOException {
          try {
            Files.createFile(mappingLockFile);
          }
          catch (NoSuchFileException e) {
            //NoSuchFileException usually means 'parent dir doesn't exist'
            Path parent = mappingLockFile.getParent();
            if (!Files.exists(parent)) {
              //RC: Why not just re-create the parent dirs? Because the mmapped file itself was 100% deleted, together with the folder,
              //    i.e., the data is 100% compromised one way or another -- so better fail early, than continue working pretending
              //    everything is fine, and waiting for some bizarre errors to pop up later on.
              Path firstExistingParent = firstExistingParent(parent);
              throw new IOException("Parent dir[" + parent.toAbsolutePath() + "] is not exist/was removed -- can't create .lock-file.\n" +
                                    "Storage file[" + mainStoragePath + "](exists: " + Files.exists(mainStoragePath) + "), " +
                                    "First existing parent: [" + firstExistingParent + "], " +
                                    "indexes were dropped: " + DEBUG_INDEXES_WAS_DROPPED, e);
            }
            else {
              throw new IOException("Can't create .lock-file for unknown reasons", e);
            }
          }
          catch (FileAlreadyExistsException e) {
            throw new IOException("lock-file[" + mappingLockFile + "] already created -- concurrent access?", e);
          }
        }

        @Override
        public boolean isUnfinished() {
          return Files.exists(mappingLockFile);
        }

        @Override
        public void finish() throws IOException {
          Files.delete(mappingLockFile);
          //MAYBE RC: use FileUtil.delete(mappingLockFile) is safer, but more costly
        }

        @Override
        public String toString() {
          return "FileBasedRegionAllocationLock[" + mappingLockFile + "][" + regionStartOffset + ".. +" + pageSize + "]";
        }

        private static @Nullable Path firstExistingParent(@NotNull Path parent) {
          Path firstExistingParent = parent.toAbsolutePath();
          while (firstExistingParent != null && !Files.exists(firstExistingParent)) {
            firstExistingParent = firstExistingParent.getParent();
          }
          return firstExistingParent;
        }
      }
    }

    class NoLock implements RegionAllocationAtomicityLock {
      @Override
      public Region region(long regionStartOffset, int pageSize) throws IOException {
        return new Region() {
          @Override
          public boolean isUnfinished() {
            return false;
          }

          @Override
          public void start() throws IOException {
            //nothing
          }

          @Override
          public void finish() throws IOException {
            //nothing
          }
        };
      }
    }
  }

  /**
   * Dirty hack to prove indexes dropping is the main reason for apt. error
   * FIXME RC: drop after proved
   */
  @ApiStatus.Internal
  public static boolean DEBUG_INDEXES_WAS_DROPPED = false;
}