// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.database.impl;

import com.intellij.execution.process.ProcessIOExecutorService;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.platform.util.io.storages.database.DurableDatabaseSafety;
import com.intellij.platform.util.io.storages.database.spi.metrics.DatabaseMetrics;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.IOUtil;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectSortedMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jetbrains.annotations.NotNull;

import java.io.Closeable;
import java.io.Flushable;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static com.intellij.platform.util.io.storages.database.impl.DatabaseCatalog.ChunkState.ACTIVE;
import static com.intellij.platform.util.io.storages.database.impl.DatabaseCatalog.ChunkState.RETIRED;
import static com.intellij.platform.util.io.storages.database.impl.DatabaseCatalog.ChunkState.SEALED;
import static com.intellij.util.SystemProperties.getBooleanProperty;

/** The set of chunks that belong to the database */
final class DatabaseChunks implements Closeable, Flushable {
  private static final Logger LOG = Logger.getInstance(DatabaseChunks.class);
  /// Enables asynchronous chunk file deletion
  private static final boolean DELETE_FILES_ASYNC = getBooleanProperty("DatabaseChunks.DELETE_FILES_ASYNC", true);

  private static final int MAX_ACTIVE_CHUNKS = 2;

  //TODO RC: use MessageFormat?
  private static final String CHUNK_FILE_PREFIX = "chunk-";
  private static final String CHUNK_FILE_SUFFIX = ".dat";


  private final @NotNull Path databaseDirectory;
  private final @NotNull DatabaseCatalog databaseCatalog;

  private final boolean fsyncOnFlush;

  private final transient @NotNull Object lock = new Object();

  /// Chunks DB currently works with: both active and sealed;
  /// GuardedBy(lock)
  private final Int2ObjectSortedMap<DatabaseChunk> chunksById = new Int2ObjectLinkedOpenHashMap<>();

  /// All active chunks, oldest first.
  /// GuardedBy(lock)
  private final ArrayDeque<DatabaseChunk> activeChunks = new ArrayDeque<>();

  /// All the blocks recovered from the chunks, including retired blocks.
  /// A temporary collection: to be consumed and cleared during DB initialization, so at the end no references to the retired
  /// blocks should remain.
  /// GuardedBy(lock)
  private final List<DatabaseBlock> allRecoveredBlocks = new ArrayList<>();

  /// Retired chunks awaiting resource deallocation, by chunkId.
  /// These chunks have `state=RETIRED` and are removed from [#chunksById] -- i.e., the database API does not expose them.
  /// These chunks could be unmapped & removed ([#dropRetiredChunks()]) only outside normal DB operation, when none of the
  /// clients could possibly have a reference to their mmapped buffers. This is (currently) possible only on startup/shutdown.
  ///
  /// GuardedBy(lock)
  private final Int2ObjectMap<DatabaseChunk> chunksPendingForRelease = new Int2ObjectOpenHashMap<>();

  /// GuardedBy(lock)
  private boolean closed;

  // =========== monitoring counters (guarded by lock): =======================
  private long chunksCreated;
  private long chunksOpened;
  private long chunksSealed;
  private long chunksRetired;
  private long chunksReleased;
  private long chunkFilesDeleted;

  private long chunkStatesReconciled;
  private long chunkTailsRolledBack;
  private long chunkTailBytesRolledBack;
  // ==========================================================================

  /** Creates an empty owner before reconciliation can open mappings */
  private DatabaseChunks(@NotNull Path databaseDirectory, @NotNull DatabaseCatalog databaseCatalog, boolean fsyncOnFlush) {
    this.databaseDirectory = databaseDirectory;
    this.databaseCatalog = databaseCatalog;
    this.fsyncOnFlush = fsyncOnFlush;
  }

  /** Opens every registered non-retired chunk, then deletes unused chunk files */
  static @NotNull DatabaseChunks open(@NotNull Path databaseDirectory, @NotNull DatabaseCatalog databaseCatalog) throws IOException {
    return open(databaseDirectory, databaseCatalog, true);
  }

  static @NotNull DatabaseChunks open(@NotNull Path databaseDirectory,
                                      @NotNull DatabaseCatalog databaseCatalog,
                                      boolean fsyncOnFlush) throws IOException {
    Files.createDirectories(databaseDirectory);
    var chunks = new DatabaseChunks(databaseDirectory, databaseCatalog, fsyncOnFlush);
    try {
      chunks.openRegisteredChunks();
      //TODO RC: this method failures shouldn't prevent DB opening
      chunks.deleteOrphanChunkFiles();
      return chunks;
    }
    catch (IOException openingFailure) {
      try {
        chunks.close();
      }
      catch (IOException closeFailure) {
        openingFailure.addSuppressed(closeFailure);
      }
      throw openingFailure;
    }
  }

  /** Creates a new chunk; saves it & registers it in the catalog; */
  @NotNull DatabaseChunk createChunk() throws IOException {
    synchronized (lock) {
      ensureNotClosed();
      var chunkId = databaseCatalog.nextChunkId();
      var chunk = DatabaseChunk.create(
        chunkPath(databaseDirectory, chunkId),
        databaseCatalog.databaseId(),
        chunkId,
        databaseCatalog.chunkSize(),
        fsyncOnFlush
      );

      //TODO RC: extract common method like closeIfFailed(callable)
      try {
        databaseCatalog.registerNewChunk(chunkId);
      }
      catch (IOException registrationFailure) {
        try {
          chunk.close();
        }
        catch (IOException closeFailure) {
          registrationFailure.addSuppressed(closeFailure);
        }
        throw registrationFailure;
      }

      chunksById.put(chunkId, chunk);
      activeChunks.addLast(chunk);
      chunksCreated++;
      sealOldestActiveChunks();
      LOG.info("Created chunk #" + chunkId + ": " + chunk.mappedSize() + "b; " +
               chunksById.size() + " total chunks, [" + chunk.storagePath() + "]");
      return chunk;
    }
  }

  /** @return a snapshot of open (active & sealed) chunks in `chunkId` order */
  @NotNull List<DatabaseChunk> chunks() {
    synchronized (lock) {
      return chunksById.values().stream()
        .sorted(Comparator.comparingInt(DatabaseChunk::chunkId))
        .toList();
    }
  }

  /// @return all the blocks collected over currently alive chunks, including retired blocks
  ///         the collection is cleared after the call, so 2nd call always returns empty collection
  @NotNull List<DatabaseBlock> consumeRecoveredBlocks() {
    synchronized (lock) {
      try {
        return List.copyOf(allRecoveredBlocks);
      }
      finally {
        allRecoveredBlocks.clear();
      }
    }
  }

  void recordUnlistedRetiredBlock(int chunkId) {
    synchronized (lock) {
      var chunk = chunksById.get(chunkId);
      if (chunk == null) {
        throw new IllegalStateException("Unknown chunkId(=" + chunkId + ")");
      }
      chunk.recordUnlistedRetiredBlock();
    }
  }

  /**
   * Returns an active chunk for the block.
   * Creating a chunk can seal the oldest active chunk.
   */
  @NotNull DatabaseChunk chunkForAllocation(int blockLength) throws IOException {
    if (blockLength <= 0) {
      throw new IllegalArgumentException("blockLength(=" + blockLength + ") must be positive");
    }
    synchronized (lock) {
      ensureNotClosed();
      for (var chunk : activeChunks) {
        ensureChunkStateIsConsistentWithCatalog(chunk);
        if (chunk.canAllocate(blockLength)) {
          return chunk;
        }
      }
      return createChunk();
    }
  }

  private void ensureChunkStateIsConsistentWithCatalog(@NotNull DatabaseChunk chunk) {
    //We checked the consistency once, on DB startup recovery, so this check is only needed if we really go paranoid
    if (DurableDatabaseSafety.selfChecksEnabled()) {
      // Chunk state is duplicated: Catalog keeps it as a part of DB metadata -- while DatabaseChunk itself keeps it in its
      // header. Those states must be in sync, but they could diverge e.g. on crash: chunk header is changed first, DB catalog
      // after it, so there is a time-window for crash to leave chunk updated by DB catalog stale. So, lets re-check:
      DatabaseCatalog.ChunkState catalogChunkState = catalogChunkInfo(chunk.chunkId()).state();
      if (catalogChunkState != chunk.state()) {
        throw new IllegalStateException(
          chunk + ".state(=" + chunk.state() + ") is out of sync with catalog(=" + catalogChunkState + ")"
        );
      }
    }
  }

  private void sealOldestActiveChunks() throws IOException {
    while (activeChunks.size() > MAX_ACTIVE_CHUNKS) {
      // Keep invariant: always[active chunks' chunkId > sealed chunks' chunkId]
      // The invariant is relied upon in block evacuation: we demand that block is always evacuated into a newer (by chunkId) chunk
      var oldest = activeChunks.getFirst();
      ensureChunkStateIsConsistentWithCatalog(oldest);
      sealForAllocation(oldest);
      activeChunks.removeFirstOccurrence(oldest);
    }
  }

  @NotNull List<DatabaseChunk> sealedChunks() {
    synchronized (lock) {
      return chunksById.values().stream()
        .filter(chunk -> chunk.state() == SEALED)
        .sorted(Comparator.comparingInt(DatabaseChunk::chunkId))
        .toList();
    }
  }

  /** Completes the file-first seal transition before removing a chunk from the active queue */
  private void sealForAllocation(@NotNull DatabaseChunk chunk) throws IOException {
    if (chunk.state() != ACTIVE) {
      throw new IllegalStateException("Chunk " + chunk.chunkId() + " state is " + chunk.state() + ", catalog state is " + ACTIVE);
    }

    chunk.seal();
    databaseCatalog.markChunkSealed(chunk.chunkId());
    databaseCatalog.flush();
    chunksSealed++;
  }

  private @NotNull DatabaseCatalog.ChunkInfo catalogChunkInfo(int chunkId) {
    var chunkInfo = databaseCatalog.findChunk(chunkId);
    if (chunkInfo == null) {
      throw new IllegalStateException("Unknown chunkId(=" + chunkId + ")");
    }
    return chunkInfo;
  }

  /// Makes chunk (which should be already retired) unavailable for outside observers, and puts it into queue for resource releasing
  void postponeForRelease(@NotNull DatabaseChunk chunkToRelease) {
    synchronized (lock) {
      if (!chunksById.remove(chunkToRelease.chunkId(), chunkToRelease)) {
        throw new IllegalArgumentException("Unknown chunkId(=" + chunkToRelease.chunkId() + ")");
      }
      chunksPendingForRelease.put(chunkToRelease.chunkId(), chunkToRelease);
      chunksRetired++;
    }
  }

  int chunkSize() {
    return databaseCatalog.chunkSize();
  }

  @NotNull Path databaseDirectory() {
    return databaseDirectory;
  }

  private void openRegisteredChunks() throws IOException {
    synchronized (lock) {
      for (var chunkInfo : databaseCatalog.chunks()) {
        if (chunkInfo.state() == RETIRED) {
          continue;//do not open (mmap) retired chunks
        }
        var chunkPath = chunkPath(databaseDirectory, chunkInfo.chunkId());
        if (!Files.exists(chunkPath)) {
          throw new CorruptedException("[" + chunkPath + "]: the catalog references a missing chunk file");
        }

        var chunkOpenResult = DatabaseChunk.openWithRecovery(
          chunkPath,
          databaseCatalog.databaseId(),
          chunkInfo.chunkId(),
          databaseCatalog.chunkSize(),
          fsyncOnFlush
        );
        var chunk = chunkOpenResult.chunk();
        if (chunkOpenResult.tailBytesRolledBack() > 0) {
          chunkTailsRolledBack++;
          chunkTailBytesRolledBack += chunkOpenResult.tailBytesRolledBack();
        }
        chunksOpened++;
        chunksById.put(chunkInfo.chunkId(), chunk);

        //We do a (limited) recovery/reconciliation here, on DB opening -- but afterward, during normal DB operation,
        // we assume that _no inconsistency could happen_. Hence, we do not look for recovery/reconciliation anywhere
        // else, but on DB opening. This is intentional design choice that simplifies the code.
        reconcileChunkState(chunkInfo, chunk);
        if (chunk.state() == RETIRED) {
          chunk.close();
          chunksById.remove(chunkInfo.chunkId(), chunk);
        }
        else {
          allRecoveredBlocks.addAll(chunkOpenResult.recoveredBlocks());
          if (chunk.state() == ACTIVE) {
            activeChunks.addLast(chunk);
          }
          LOG.info("Opened chunk #" + chunkInfo.chunkId() + " (" + chunk.state() + "), " +
                   chunkOpenResult.recoveredBlocks().size() + " blocks, [" + chunkPath + "]");
        }
      }
      if (activeChunks.size() > MAX_ACTIVE_CHUNKS) {
        var activeCount = activeChunks.size();
        sealOldestActiveChunks();
        LOG.info("Opened database with " + activeCount + " active chunks; sealed " +
                 (activeCount - activeChunks.size()) + " oldest chunks to keep at most " + MAX_ACTIVE_CHUNKS);
      }
    }
  }

  /// Completes state transition after an interrupted DB operation: the chunk header is changed first, then catalog entry,
  /// hence it could be `chunk.state() > DatabaseCatalog.chunkState` => make DB catalog catch up
  private void reconcileChunkState(@NotNull DatabaseCatalog.ChunkInfo chunkInfo,
                                   @NotNull DatabaseChunk chunk) throws IOException {
    var headerState = chunk.state();
    if (headerState == chunkInfo.state()) {
      return;
    }
    if (chunkInfo.state() == ACTIVE && headerState == SEALED) {
      databaseCatalog.markChunkSealed(chunkInfo.chunkId());
    }
    else if (chunkInfo.state() == SEALED && headerState == RETIRED) {
      databaseCatalog.markChunkRetired(chunkInfo.chunkId());
    }
    else {
      throw new CorruptedException(
        "[" + chunk.storagePath() + "]: chunk state is " + headerState + ", catalog state is " + chunkInfo.state()
      );
    }
    databaseCatalog.flush();
    chunkStatesReconciled++;
    LOG.debug(
      "Chunk #" + chunkInfo.chunkId() + ": recovered state {catalog(=" + chunkInfo.state() + ") <> header(=" + headerState + ")} " +
      chunk.storagePath()
    );
  }

  /// Removes files that have chunk-like names, but are not registered in the catalog
  /// (likely remnants of unfinished previous cleanups)
  private void deleteOrphanChunkFiles() throws IOException {
    synchronized (lock) {
      var registeredChunkIds = new IntOpenHashSet();
      for (var chunkInfo : databaseCatalog.chunks()) {
        registeredChunkIds.add(chunkInfo.chunkId());
      }

      try (DirectoryStream<Path> files = Files.newDirectoryStream(databaseDirectory)) {
        for (var file : files) {
          var chunkId = parseChunkId(file.getFileName().toString());
          if (chunkId > 0 &&
              !registeredChunkIds.contains(chunkId) &&
              Files.isRegularFile(file)) {
            requestChunkFileDeletion(file, chunkId, "unregistered");
          }
        }
      }
    }
  }

  /// Deletes all retired chunk files;
  /// Retired chunks that are already opened -- are closed (and unmapped) beforehand.
  ///
  /// This method must be called _only_ when there is no chance chunks [#chunksPendingForRelease] could possibly
  /// be referenced by the clients: since the chunks are unmapped during the method -- all derived memory segments
  /// become invalid without notification.
  void dropRetiredChunks() throws IOException {
    synchronized (lock) {
      ensureNotClosed();
      for (var chunkInfo : databaseCatalog.chunks()) {
        if (chunkInfo.state() == RETIRED) {
          var chunkId = chunkInfo.chunkId();
          var mappedChunk = chunksPendingForRelease.get(chunkId);
          if (mappedChunk != null) {
            mappedChunk.close();
            chunksPendingForRelease.remove(chunkId, mappedChunk);
            chunksReleased++;
          }

          var file = chunkPath(databaseDirectory, chunkId);
          requestChunkFileDeletion(file, chunkId, "retired");
        }
      }
    }
  }

  /// Requests the deletion of the chunk file; the chunk-file might not exist already.
  /// if [#DELETE_FILES_ASYNC]: the deletion is postponed, and executed async -- i.e. this method may return
  /// when the file still exists.
  private void requestChunkFileDeletion(@NotNull Path chunkFile, int chunkId, @NotNull String reason) throws IOException {
    if (!DELETE_FILES_ASYNC) {
      ensureChunkFileDeleted(chunkFile, chunkId, reason);
      return;
    }

    LOG.debug("Deletion of chunk #" + chunkId + " (" + reason + ") queued (chunk file [" + chunkFile + "] may not exist already)");
    ProcessIOExecutorService.INSTANCE.execute(() -> {
      try {
        //TODO RC: we should keep a handle, and ensure this is finished _before_ current db session is closed
        //         otherwise there is a risk of deleting chunks created by the next session!
        ensureChunkFileDeleted(chunkFile, chunkId, reason);
      }
      catch (Throwable t) {
        LOG.warn("Failed to delete chunk #" + chunkId + " (" + reason + ") [" + chunkFile + "]", t);
      }
    });
  }

  private void ensureChunkFileDeleted(@NotNull Path chunkFile, int chunkId, @NotNull String reason) throws IOException {
    boolean wasDeleted = Files.deleteIfExists(chunkFile);
    if (wasDeleted) {
      synchronized (lock) {
        chunkFilesDeleted++;
      }
      LOG.debug("Chunk #" + chunkId + " (" + reason + "): file is deleted [" + chunkFile + "]");
    }
    else {
      LOG.debug("Chunk #" + chunkId + " (" + reason + "): file is already absent [" + chunkFile + "]");
    }
  }

  /// Returns the current chunk metrics.
  ///
  /// @param snapshotValues true requires a consistent snapshot; false permits weakly consistent values without locking
  @NotNull DatabaseMetrics.ChunksMetrics metrics(@SuppressWarnings("unused") boolean snapshotValues) {
    // TODO RC: return weakly consistent values without taking the lock
    synchronized (lock) {
      int activeChunks = 0, sealedChunks = 0;
      int retiredChunks = chunksPendingForRelease.size();
      long totalMappedBytes = 0;
      for (var chunk : chunksById.values()) {
        switch (chunk.state()) {
          case ACTIVE -> activeChunks++;
          case SEALED -> sealedChunks++;
          case RETIRED -> retiredChunks++;
        }
        totalMappedBytes += chunk.mappedSize();
      }
      for (var chunk : chunksPendingForRelease.values()) {
        totalMappedBytes += chunk.mappedSize();
      }
      return new DatabaseMetrics.ChunksMetrics(
        chunksById.size() + retiredChunks, activeChunks, sealedChunks, retiredChunks, totalMappedBytes,
        chunksCreated, chunksOpened, chunksSealed, chunksRetired, chunksReleased,
        chunkStatesReconciled, chunkTailsRolledBack, chunkTailBytesRolledBack, chunkFilesDeleted
      );
    }
  }

  /** @return the canonical file path for a chunkId */
  static @NotNull Path chunkPath(@NotNull Path databaseDirectory, int chunkId) {
    if (chunkId <= 0) {
      throw new IllegalArgumentException("chunkId(=" + chunkId + ") must be positive");
    }
    String chunkFileName = String.format(Locale.ROOT, CHUNK_FILE_PREFIX + "%08d" + CHUNK_FILE_SUFFIX, chunkId);
    return databaseDirectory.resolve(chunkFileName);
  }

  /**
   * Tries to parse a file name as a chunk name
   *
   * @return chunkId, if parsing is successful, -1 if fileName is not chunk name
   */
  private static int parseChunkId(@NotNull String fileName) {
    if (!fileName.startsWith(CHUNK_FILE_PREFIX) || !fileName.endsWith(CHUNK_FILE_SUFFIX)) {
      return -1;
    }

    var numericPart = fileName.substring(CHUNK_FILE_PREFIX.length(), fileName.length() - CHUNK_FILE_SUFFIX.length());
    try {
      var chunkId = Integer.parseInt(numericPart);
      if (chunkId <= 0) {
        return -1;
      }
      return fileName.equals(chunkPath(Path.of(""), chunkId).toString()) ? chunkId : -1;
    }
    catch (NumberFormatException e) {
      return -1;
    }
  }

  /** Flushes every open chunk before the catalog is flushed */
  @Override
  public void flush() throws IOException {
    synchronized (lock) {
      ensureNotClosed();
      for (var chunk : chunksById.values()) {
        chunk.flush();
      }
    }
  }

  /// Only for use from [BlocksDatabaseImpl]
  void fsync() throws IOException {
    // fsync is slow, so call it outside the .lock
    // Doesn't fsync the database _directory_ currently: the new chunks' directory entries may need that in the future
    // (a file entry could be lost on OS crash even if the file content is fsync-ed)
    List<DatabaseChunk> chunksSnapshot;
    synchronized (lock) {
      ensureNotClosed();
      chunksSnapshot = List.copyOf(chunksById.values());
    }
    for (var chunk : chunksSnapshot) {
      try {
        chunk.fsync();
      }
      catch (ClosedChannelException e) {
        //The chunk was retired and released (or the database was closed) after the snapshot was taken: nothing to persist
      }
    }
  }

  boolean isClosed() {
    synchronized (lock) {
      return closed;
    }
  }

  @Override
  public void close() throws IOException {
    synchronized (lock) {
      if (closed) {
        return;
      }
      try {
        var chunks = new DatabaseChunk[chunksById.size() + chunksPendingForRelease.size()];
        var index = 0;
        for (var chunk : chunksById.values()) {
          chunks[index++] = chunk;
        }
        for (var chunk : chunksPendingForRelease.values()) {
          chunks[index++] = chunk;
        }
        IOUtil.closeAllSafely(chunks);
      }
      finally {
        allRecoveredBlocks.clear();
        chunksById.clear();
        chunksPendingForRelease.clear();
        closed = true;
      }
    }
  }

  private void ensureNotClosed() throws IOException {
    if (closed) {
      throw new IOException("Database chunks are already closed: " + databaseDirectory);
    }
  }
}