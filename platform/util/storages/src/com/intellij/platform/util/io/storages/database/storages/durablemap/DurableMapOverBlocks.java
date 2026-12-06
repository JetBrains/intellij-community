// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.database.storages.durablemap;

import com.intellij.openapi.util.Ref;
import com.intellij.platform.util.io.storages.InlineKeyDescriptorEx;
import com.intellij.platform.util.io.storages.KeyDescriptorEx;
import com.intellij.platform.util.io.storages.UnsupportedFormatException;
import com.intellij.platform.util.io.storages.database.spi.housekeeping.HousekeeperInstaller;
import com.intellij.platform.util.io.storages.database.spi.BlocksStore;
import com.intellij.platform.util.io.storages.database.storages.BlockSizingPolicy;
import com.intellij.platform.util.io.storages.database.storages.appenablerecords.RecordStorageOverBlocks;
import com.intellij.platform.util.io.storages.database.storages.appenablerecords.AppendableRecordsOverBlock;
import com.intellij.platform.util.io.storages.database.storages.extendiblehashmap.ExtendibleHashMapStorageOverLookupBlocks;
import com.intellij.platform.util.io.storages.durablemap.DurableMap;
import com.intellij.platform.util.io.storages.durablemap.EntryExternalizer;
import com.intellij.platform.util.io.storages.durablemap.EntryExternalizer.Entry;
import com.intellij.platform.util.io.storages.durablemap.PatchableDurableMap;
import com.intellij.platform.util.io.storages.intmultimaps.HashUtils;
import com.intellij.platform.util.io.storages.intmultimaps.RecordRefIndex;
import com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap.ExtendibleHashMapInt32ToInt64;
import com.intellij.util.Processor;
import com.intellij.util.containers.hash.EqualityPolicy;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.MeasurableIndexStore;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;
import static com.intellij.platform.util.io.storages.database.DurableMapImplementation.KEY_VALUE_TOGETHER;
import static com.intellij.platform.util.io.storages.database.storages.durablemap.DurableMapBlockCatalog.DurableMapBlockRole.ENTRIES;
import static com.intellij.platform.util.io.storages.database.storages.extendiblehashmap.ExtendibleHashMapStorageOverLookupBlocks.IMPLEMENTATION_ID;
import static com.intellij.platform.util.io.storages.intmultimaps.IntToMultiLongMap.NO_VALUE;
import static com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap.ExtendibleHashMapInt32ToInt64.DEFAULT_SEGMENT_SIZE;
import static com.intellij.util.io.IOUtil.KiB;

/// Stores
/// - key-value entries in `ENTRIES` blocks
/// - `key.hash -> RecordRef` index in `LOOKUP` blocks
@ApiStatus.Internal
public class DurableMapOverBlocks<K, V> implements DurableMap<K, V>, UnusedBlocksRetirement, MeasurableIndexStore {
  static final int IMPLEMENTATION_VERSION = 1;

  public static final int DEFAULT_ENTRIES_BLOCK_CONTENT_LENGTH = 64 * KiB;

  /// 32K is not enough for indexes
  public static final int SEGMENT_SIZE = DEFAULT_SEGMENT_SIZE * 2;

  private final @NotNull DurableMapBlockCatalog blockCatalog;
  private final @NotNull BlocksStore blocksStore;

  /// here `(key, value)` pairs, serialized by [entryExternalizer], are stored
  private final @NotNull RecordStorageOverBlocks entries;

  //@GuardedBy(lock)
  private final @NotNull RecordRefIndex keyHashToRecordRefIndex;

  /// Usually we need just [EqualityPolicy] for keys, while serialization is encapsulated in [[#entryExternalizer],
  /// but for 'inline' keys we may need a full [KeyDescriptorEx]
  private final @NotNull KeyDescriptorEx<K> keyDescriptor;
  private final @Nullable EqualityPolicy<? super V> valueEquality;
  private final @NotNull EntryExternalizer<K, V> entryExternalizer;

  private final transient Object lock = new Object();

  private boolean closed;
  private boolean cleaned;

  private @NotNull AutoCloseable housekeeperRegistration = () -> { };

  private DurableMapOverBlocks(@NotNull DurableMapBlockCatalog blockCatalog,
                               @NotNull BlocksStore blocksStore,
                               @NotNull RecordStorageOverBlocks entries,
                               @NotNull RecordRefIndex keyHashToRecordRefIndex,
                               @NotNull KeyDescriptorEx<K> keyDescriptor,
                               @Nullable EqualityPolicy<? super V> valueEquality,
                               @NotNull EntryExternalizer<K, V> entryExternalizer) {
    this.blockCatalog = blockCatalog;
    this.blocksStore = blocksStore;
    this.entries = entries;
    this.keyHashToRecordRefIndex = keyHashToRecordRefIndex;
    this.keyDescriptor = keyDescriptor;
    this.valueEquality = valueEquality;
    this.entryExternalizer = entryExternalizer;
  }

  /// Opens the map with a persistent lookup in `LOOKUP` blocks
  public static <K, V> @NotNull DurableMapOverBlocks<K, V> open(@NotNull BlocksStore blocksStore,
                                                                int preferredBlockContentLength,
                                                                @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                                @NotNull EntryExternalizer<K, V> entryExternalizer) throws IOException {
    return open(blocksStore, preferredBlockContentLength, keyDescriptor, null, entryExternalizer);
  }

  /// Opens the map with a persistent lookup in `LOOKUP` blocks
  public static <K, V> @NotNull DurableMapOverBlocks<K, V> open(@NotNull BlocksStore blocksStore,
                                                                int preferredBlockContentLength,
                                                                @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                                @Nullable EqualityPolicy<? super V> valueEquality,
                                                                @NotNull EntryExternalizer<K, V> entryExternalizer) throws IOException {
    return open(blocksStore, new BlockSizingPolicy.FixedSize(preferredBlockContentLength), keyDescriptor, valueEquality, entryExternalizer);
  }

  public static <K, V> @NotNull DurableMapOverBlocks<K, V> open(@NotNull BlocksStore blocksStore,
                                                                @NotNull BlockSizingPolicy blockSizePolicy,
                                                                @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                                @Nullable EqualityPolicy<? super V> valueEquality,
                                                                @NotNull EntryExternalizer<K, V> entryExternalizer) throws IOException {
    return open(blocksStore, blockSizePolicy, keyDescriptor, valueEquality, entryExternalizer, /*patchExternalizer: */ null);
  }

  /// Opens a map whose codec can combine snapshots and patches.
  /// Both codecs must use the same value format.
  public static <K, V, P> @NotNull PatchableDurableMap<K, V, P> openPatchable(
    @NotNull BlocksStore blocksStore,
    int preferredBlockContentLength,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull EntryExternalizer<K, V> entryExternalizer,
    @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> patchExternalizer
  ) throws IOException {
    return openPatchable(blocksStore, new BlockSizingPolicy.FixedSize(preferredBlockContentLength), keyDescriptor, valueEquality,
                         entryExternalizer, patchExternalizer);
  }

  public static <K, V, P> @NotNull PatchableDurableMap<K, V, P> openPatchable(
    @NotNull BlocksStore blocksStore,
    @NotNull BlockSizingPolicy blockSizePolicy,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull EntryExternalizer<K, V> entryExternalizer,
    @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> patchExternalizer
  ) throws IOException {
    return asPatchable(
      open(blocksStore, blockSizePolicy, keyDescriptor, valueEquality, entryExternalizer, patchExternalizer)
    );
  }

  private static <K, V> @NotNull DurableMapOverBlocks<K, V> open(
    @NotNull BlocksStore blocksStore,
    @NotNull BlockSizingPolicy blockSizePolicy,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull EntryExternalizer<K, V> entryExternalizer,
    @Nullable PatchableDurableMap.PatchableValueExternalizer<V, ?> patchExternalizer
  ) throws IOException {
    var storeMetadata = blocksStore.storeMetadata();
    DurableMapMetadata mapMetadata;
    if (storeMetadata.version() == 0) {//'not set'
      mapMetadata = DurableMapMetadata.initial(KEY_VALUE_TOGETHER);
      blocksStore.updateStoreMetadata(mapMetadata.toStoreMetadata());
    }
    else {
      mapMetadata = DurableMapMetadata.fromStoreMetadata(storeMetadata);
    }

    if (mapMetadata.mapImplementation() != KEY_VALUE_TOGETHER) {
      throw new CorruptedException("Unexpected durable map implementation " + mapMetadata.mapImplementation());
    }
    if (mapMetadata.mapFormatVersion() != IMPLEMENTATION_VERSION) {
      throw new UnsupportedFormatException("durable map", IMPLEMENTATION_VERSION, mapMetadata.mapFormatVersion());
    }

    if (mapMetadata.lookupImplementationId() != IMPLEMENTATION_ID) {
      throw new CorruptedException("Unknown lookup implementation " + mapMetadata.lookupImplementationId());
    }
    if (mapMetadata.lookupFormatVersion() != ExtendibleHashMapInt32ToInt64.IMPLEMENTATION_VERSION) {
      throw new UnsupportedFormatException(
        "lookup", ExtendibleHashMapInt32ToInt64.IMPLEMENTATION_VERSION, mapMetadata.lookupFormatVersion()
      );
    }
    var blockCatalog = DurableMapBlockCatalog.open(blocksStore);
    var recordIndexStorage = new ExtendibleHashMapStorageOverLookupBlocks(
      blockCatalog.lookupBlocks(mapMetadata.lookupImplementationId(), mapMetadata.lookupGeneration()),
      ExtendibleHashMapInt32ToInt64.REQUIRED_HEADER_SIZE,
      SEGMENT_SIZE
    );
    var rebuildIndex = recordIndexStorage.isEmpty();
    ExtendibleHashMapInt32ToInt64 recordRefIndex;
    try {
      recordRefIndex = new ExtendibleHashMapInt32ToInt64(recordIndexStorage);
    }
    catch (IOException | RuntimeException | Error failure) {
      try {
        recordIndexStorage.closeAndClean();
      }
      catch (RuntimeException | Error closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw failure;
    }


    try {
      if (!rebuildIndex && !recordRefIndex.wasProperlyClosed()) {
        rebuildIndex = true;
        recordRefIndex.clear();
      }
      return open(blocksStore, blockCatalog, blockSizePolicy, recordRefIndex, rebuildIndex, keyDescriptor, valueEquality,
                  entryExternalizer, patchExternalizer);
    }
    catch (IOException | RuntimeException | Error failure) {
      try {
        recordRefIndex.closeKeepingDirty();
        if (rebuildIndex) {
          recordIndexStorage.closeAndClean();
        }
      }
      catch (IOException | RuntimeException | Error closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw failure;
    }
  }

  /// Opens the map with the specified recordRefIndex.
  /// The caller explicitly selects whether to rebuild the recordRefIndex from committed ENTRIES records.
  public static <K, V> @NotNull DurableMapOverBlocks<K, V> open(@NotNull BlocksStore store,
                                                                int preferredBlockContentLength,
                                                                @NotNull RecordRefIndex recordRefIndex,
                                                                boolean rebuildIndex,
                                                                @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                                @NotNull EntryExternalizer<K, V> entryExternalizer) throws IOException {
    return open(store, preferredBlockContentLength, recordRefIndex, rebuildIndex, keyDescriptor, /*valueEquality: */null, entryExternalizer);
  }

  /// Opens the map with the specified recordRefIndex.
  /// The caller explicitly selects whether to rebuild the recordRefIndex from committed ENTRIES records.
  public static <K, V> @NotNull DurableMapOverBlocks<K, V> open(@NotNull BlocksStore blocksStore,
                                                                int preferredBlockContentLength,
                                                                @NotNull RecordRefIndex recordRefIndex,
                                                                boolean rebuildIndex,
                                                                @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                                @Nullable EqualityPolicy<? super V> valueEquality,
                                                                @NotNull EntryExternalizer<K, V> entryExternalizer) throws IOException {
    return open(
      blocksStore, DurableMapBlockCatalog.open(blocksStore),
      new BlockSizingPolicy.FixedSize(preferredBlockContentLength),
      recordRefIndex, rebuildIndex,
      keyDescriptor, valueEquality, entryExternalizer,
      /*patchExternalizer: */ null
    );
  }

  /// Opens a patchable map with an externally managed recordRefIndex.
  /// Both codecs must use the same value format.
  public static <K, V, P> @NotNull PatchableDurableMap<K, V, P> openPatchable(
    @NotNull BlocksStore blocksStore,
    int preferredBlockContentLength,
    @NotNull RecordRefIndex recordRefIndex,
    boolean rebuildIndex,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull EntryExternalizer<K, V> entryExternalizer,
    @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> patchExternalizer
  ) throws IOException {
    return asPatchable(
      open(
        blocksStore, DurableMapBlockCatalog.open(blocksStore),
        new BlockSizingPolicy.FixedSize(preferredBlockContentLength),
        recordRefIndex, rebuildIndex,
        keyDescriptor, valueEquality, entryExternalizer, patchExternalizer
      )
    );
  }

  private static <K, V> @NotNull DurableMapOverBlocks<K, V> open(@NotNull BlocksStore blocksStore,
                                                                 @NotNull DurableMapBlockCatalog blockCatalog,
                                                                 @NotNull BlockSizingPolicy blockSizePolicy,
                                                                 @NotNull RecordRefIndex recordRefIndex,
                                                                 boolean rebuildLookup,
                                                                 @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                                 @Nullable EqualityPolicy<? super V> valueEquality,
                                                                 @NotNull EntryExternalizer<K, V> entryExternalizer,
                                                                 @Nullable PatchableDurableMap.PatchableValueExternalizer<V, ?> patchExternalizer)
    throws IOException {
    if (rebuildLookup && !recordRefIndex.isEmpty()) {
      throw new IllegalArgumentException("The recordRefIndex must be empty before recovery");
    }
    var mapEntries = RecordStorageOverBlocks.open(
      blockCatalog.appendableRecordBlocks(ENTRIES),
      /*appendOnly: */ true,
      blockSizePolicy
    );
    DurableMapOverBlocks<K, V> durableMapImpl;
    if (patchExternalizer == null) {
      durableMapImpl = new DurableMapOverBlocks<>(
        blockCatalog, blocksStore, mapEntries, recordRefIndex, keyDescriptor, valueEquality, entryExternalizer
      );
    }
    else {
      durableMapImpl = new PatchableMap<>(
        blocksStore, blockCatalog, mapEntries, recordRefIndex, keyDescriptor, valueEquality, entryExternalizer, patchExternalizer
      );
    }
    if (rebuildLookup) {
      durableMapImpl.rebuildLookupFromRecords();
    }
    if (blocksStore instanceof HousekeeperInstaller installer) {// not every BlocksStore supports HousekeeperInstaller!
      durableMapImpl.housekeeperRegistration = installer.installHousekeeper(
        new RetireUnusedBlocksHousekeeper(durableMapImpl)
      );
    }
    return durableMapImpl;
  }

  @Override
  public boolean containsMapping(@NotNull K key) throws IOException {
    synchronized (lock) {
      ensureOpen();
      return findRecordRef(key, adjustedHash(key)) != NO_VALUE;
    }
  }

  @Override
  public @Nullable V get(@NotNull K key) throws IOException {
    int adjustedHash = adjustedHash(key);
    synchronized (lock) {
      ensureOpen();
      var entry = findEntry(key, adjustedHash);
      return entry == null ? null : entry.value();
    }
  }

  @Override
  public void put(@NotNull K key, @Nullable V value) throws IOException {
    var keyHash = adjustedHash(key);
    synchronized (lock) {
      ensureOpen();
      var mutationStarted = new Ref<>(false);
      try {
        keyHashToRecordRefIndex.lookupAndModify(keyHash, (oldRecordRef, newRecordRef) -> {
          if (oldRecordRef != NO_VALUE) {
            if (valueEquality != null && value != null) {
              var oldEntry = readEntry(oldRecordRef);
              if (!keyDescriptor.isEqual(key, oldEntry.key())) {
                return true;
              }
              var oldValue = oldEntry.value();
              if (oldValue != null && valueEquality.isEqual(value, oldValue)) {
                return false; //stop: value is already in the map
              }
            }
            else {
              var candidateKey = readKey(oldRecordRef);
              if (candidateKey == null || !keyDescriptor.isEqual(key, candidateKey)) {
                return true;
              }
            }
          }
          else if (value == null) {//skip put(key,null) if value is already null
            return false;
          }

          var writer = entryExternalizer.writerFor(key, value);
          if (!mutationStarted.get()) {
            markLookupDirty();
            mutationStarted.set(true);
          }
          long appendedRecordRef = entries.append(writer.recordSize(), payload -> writer.write(payload, 0));
          newRecordRef.set(value == null ? NO_VALUE : appendedRecordRef);
          return false;
        });
      }
      catch (IOException | RuntimeException | Error failure) {
        if (mutationStarted.get()) {
          closeAfterFailure(failure);
        }
        throw failure;
      }
    }
  }

  /// Serializes patches under the same lock as all other map operations
  protected final <P> void patchValue(@NotNull K key,
                                      @NotNull P patch,
                                      @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> externalizer) throws IOException {
    var keyHash = adjustedHash(key);
    var writer = externalizer.writerForPatch(patch);
    synchronized (lock) {
      ensureOpen();
      var mutationStarted = new Ref<>(false);
      try {
        keyHashToRecordRefIndex.lookupAndModify(keyHash, (oldHead, newHeadRef) -> {
          if (oldHead != NO_VALUE) {
            var candidateKey = readKey(oldHead);
            if (candidateKey == null || !keyDescriptor.isEqual(key, candidateKey)) {
              return true;
            }

            var head = entries.readRecord(oldHead);
            long baseRef = head.previousRef() == NO_VALUE ? oldHead : baseEntryRef(oldHead, head);
            int payloadSize = Math.addExact(Long.BYTES, writer.recordSize());
            if (!mutationStarted.get()) {
              markLookupDirty();
              mutationStarted.set(true);
            }
            var newHead = entries.append(payloadSize, oldHead, payload -> {
              payload.set(ValueLayout.JAVA_LONG_UNALIGNED, 0, baseRef);
              writer.write(payload, Long.BYTES);
            });
            newHeadRef.set(newHead);
            return false;
          }

          var headerWriter = entryExternalizer.writerForEntryHeader(key);
          int headerSize = headerWriter.recordSize();
          int payloadSize = Math.addExact(headerSize, writer.recordSize());
          if (!mutationStarted.get()) {
            markLookupDirty();
            mutationStarted.set(true);
          }
          var newHead = entries.append(payloadSize, payload -> {
            headerWriter.write(payload, 0);
            writer.write(payload, headerSize);
          });
          newHeadRef.set(newHead);
          return false;
        });
      }
      catch (IOException | RuntimeException | Error failure) {
        if (mutationStarted.get()) {
          closeAfterFailure(failure);
        }
        throw failure;
      }
    }
  }

  @Override
  public void remove(@NotNull K key) throws IOException {
    put(key, null);
  }

  @Override
  public boolean processKeys(@NotNull Processor<? super K> processor) throws IOException {
    synchronized (lock) {
      ensureOpen();

      if (keyDescriptor instanceof InlineKeyDescriptorEx<K> inlineDescriptor) {
        //optimize iteration by decoding keyHash to keys:
        return keyHashToRecordRefIndex.forEach((keyHash, recordRef) -> {
          if (!HashUtils.isAdjustedHashAmbiguous(keyHash)) {
            var key = inlineDescriptor.fromInt(keyHash);
            return processor.process(key);
          }
          //hash collision: get the actual key:
          var key = readKey(recordRef);
          if (key == null) throw new CorruptedException("The recordRefIndex references a deleted record " + recordRef);

          return processor.process(key);
        });
      }

      return keyHashToRecordRefIndex.forEach((_, recordRef) -> {
        var key = readKey(recordRef);
        if (key == null) throw new CorruptedException("The recordRefIndex references a deleted record " + recordRef);

        return processor.process(key);
      });
    }
  }

  @Override
  public boolean forEachEntry(@NotNull BiPredicate<? super K, ? super V> processor) throws IOException {
    synchronized (lock) {
      ensureOpen();
      return keyHashToRecordRefIndex.forEach((_, recordRef) -> {
        var entry = readEntry(recordRef);
        return processor.test(entry.key(), entry.value());
      });
    }
  }

  @Override
  public boolean isEmpty() throws IOException {
    synchronized (lock) {
      ensureOpen();
      return keyHashToRecordRefIndex.isEmpty();
    }
  }

  @Override
  public int size() throws IOException {
    synchronized (lock) {
      ensureOpen();
      return keyHashToRecordRefIndex.size();
    }
  }

  @Override
  public int keysCountApproximately() {
    try {
      return size(); // keyHashToRecordRefIndex.size is O(1) => fast enough
    }
    catch (Throwable t) {
      return KEYS_COUNT_UNKNOWN;
    }
  }

  @Override
  public boolean isDirty() {
    return blocksStore.isDirty();
  }

  @Override
  public void force() throws IOException {
    synchronized (lock) {
      ensureOpen();
      blocksStore.flush();
      keyHashToRecordRefIndex.flush();
    }
  }

  @Override
  public boolean isClosed() {
    synchronized (lock) {
      return closed;
    }
  }

  @Override
  public void close() throws IOException {
    closeHousekeeperRegistration();
    synchronized (lock) {
      if (closed) {
        return;
      }
      blocksStore.flush();
      closeLookup();
      closed = true;
    }
  }

  @Override
  public void closeAndClean() throws IOException {
    closeHousekeeperRegistration();
    synchronized (lock) {
      if (!closed) {
        //we don't need closeAndClean(): store.drop() drops all the blocks owned by this storage anyway
        closeLookup();
      }
      if (!cleaned) {
        blocksStore.drop();
        cleaned = true;
      }
      closed = true;
    }
  }

  /// Find store's blocks that are [BlocksStore.Block.LifecycleState#SEALED] and not used by any currently alive records;
  /// => retire those blocks.
  @Override
  public void retireUnusedBlocks(@NotNull BooleanSupplier cancelled) throws IOException {
    DeadBlocksSweepSnapshot snapshot;
    synchronized (lock) {
      if (closed || cancelled.getAsBoolean()) {
        return;
      }
      var headRefs = new LongArrayList();
      keyHashToRecordRefIndex.forEach((_, recordRef) -> {
        headRefs.add(recordRef);
        return true;
      });
      //TODO RC: check is it needed to be done under the lock -- there are some races, but seems like it could be worked around
      var blocksToCheckForRetirement = blockCatalog.blocks(ENTRIES).stream()
        .filter(block -> block.state() == BlocksStore.Block.LifecycleState.SEALED)
        .toList();
      snapshot = new DeadBlocksSweepSnapshot(headRefs, blocksToCheckForRetirement);
    }

    var liveBlockIds = new IntOpenHashSet();
    for (int i = 0; i < snapshot.headRefs().size(); i++) {
      long headRef = snapshot.headRefs().getLong(i);
      if (!collectAliveBlockIdsThroughChain(headRef, liveBlockIds, cancelled)) {
        return; //cancelled
      }
    }
    for (var block : snapshot.sealedBlocksToCheckForRetirement()) {
      if (cancelled.getAsBoolean()) {
        return;
      }
      if (!liveBlockIds.contains(block.id()) && block.state() == BlocksStore.Block.LifecycleState.SEALED) {
        entries.retireSealedBlock(block);
      }
    }
  }

  /// Traverse through the chain of records backref starting from `headRef`, and collect all blockIds along the chain;
  /// @return false if cancelled, true otherwise
  private boolean collectAliveBlockIdsThroughChain(long headRef,
                                                   @NotNull IntOpenHashSet liveBlockIds,
                                                   @NotNull BooleanSupplier cancelled) throws IOException {
    long currentRef = headRef;
    while (currentRef != NO_VALUE) {
      if (cancelled.getAsBoolean()) {
        return false;
      }
      liveBlockIds.add(RecordStorageOverBlocks.blockId(currentRef));
      long previousRef = entries.readRecord(currentRef).previousRef();
      if (previousRef < NO_VALUE || previousRef >= currentRef) {
        throw new CorruptedException("Invalid record predecessor: " + currentRef + " -> " + previousRef);
      }
      currentRef = previousRef;
    }
    return true;
  }

  private record DeadBlocksSweepSnapshot(@NotNull LongArrayList headRefs,
                                         @NotNull List<BlocksStore.Block> sealedBlocksToCheckForRetirement) { }

  private void closeHousekeeperRegistration() throws IOException {
    try {
      housekeeperRegistration.close();
    }
    catch (RuntimeException e) {
      throw e;
    }
    catch (Exception e) {
      rethrowControlFlowException(e);
      if (e instanceof IOException ioException) {
        throw ioException;
      }
      throw new IOException("Failed to remove the map housekeeper", e);
    }
  }

  private void rebuildLookupFromRecords() throws IOException {
    markLookupDirty();
    Long2ObjectMap<HeadState> heads = new Long2ObjectOpenHashMap<>();
    var orphanedPatchRefs = new LongOpenHashSet();
    entries.forEachCommittedRecordWithLinks((recordRef, record) -> {
      long previousRef = record.previousRef();
      if (previousRef != NO_VALUE) {
        long baseRef = baseEntryRef(recordRef, record);
        var previous = heads.remove(previousRef);
        if (previous == null) {
          if (orphanedPatchRefs.contains(previousRef) || !entries.containsRecordBlock(previousRef)) {
            //A record is itself 'dead', and it refers a previous record, which is not only dead, but
            // was located in a now-retired block -- so the reference is 'unresolved' now. Normally,
            // both records shouldn't be reachable at all from LOOKUP -- but on recovery we scan all
            // the records.
            orphanedPatchRefs.add(recordRef);
            return true;
          }
          throw new CorruptedException("The patch does not continue the current chain: " + recordRef);
        }
        if (previous.baseEntryRef() != baseRef) {
          throw new CorruptedException("The patch does not continue the current chain: " + recordRef);
        }
        publishHead(previous.hash(), previousRef, recordRef);
        heads.put(recordRef, previous);
        return true;
      }

      var key = entryExternalizer.readKey(record.payload());
      boolean deleted = key == null;
      if (deleted) {
        key = entryExternalizer.read(record.payload()).key();
      }
      var restoredKey = key;
      int keyHash = adjustedHash(restoredKey);
      var oldRecordRef = new Ref<>(NO_VALUE);
      keyHashToRecordRefIndex.lookupAndModify(keyHash, (candidateRef, newRecordRef) -> {
        if (candidateRef != NO_VALUE) {
          var candidateKey = readKey(candidateRef);
          if (candidateKey == null || !keyDescriptor.isEqual(restoredKey, candidateKey)) {
            return true;
          }
        }
        oldRecordRef.set(candidateRef);
        newRecordRef.set(deleted ? NO_VALUE : recordRef);
        return false;
      });
      heads.remove(oldRecordRef.get().longValue());
      if (!deleted) {
        heads.put(recordRef, new HeadState(keyHash, recordRef));
      }
      return true;
    });
  }

  private record HeadState(int hash, long baseEntryRef) { }

  ///Mark recordRefIndex dirty;
  ///Beware: Index should be marked 'dirty' (=out-of-sync) as soon as an update is stored to entries -- because
  /// as the update is stored in entries, recordRefIndex becomes (potentially) out-of-sync until flush-ed.
  private void markLookupDirty() throws IOException {
    keyHashToRecordRefIndex.markDirty();
  }

  private void publishHead(int keyHash, long oldHead, long newHead) throws IOException {
    boolean updated = oldHead == NO_VALUE
                      ? keyHashToRecordRefIndex.put(keyHash, newHead)
                      : keyHashToRecordRefIndex.replace(keyHash, oldHead, newHead);
    if (!updated) {
      throw new CorruptedException("The record reference disappeared from the recordRefIndex: " + oldHead);
    }
  }

  /// A failed write must keep the recordRefIndex dirty, even when the caller closes the map
  private void closeAfterFailure(@NotNull Throwable failure) {
    closed = true;
    try {
      keyHashToRecordRefIndex.closeKeepingDirty();
    }
    catch (IOException | RuntimeException | Error closeFailure) {
      failure.addSuppressed(closeFailure);
    }
  }

  private void closeLookup() throws IOException {
    keyHashToRecordRefIndex.close();
  }

  private int adjustedHash(@NotNull K key) {
    return HashUtils.adjustHash(keyDescriptor.getHashCode(key));
  }

  private long findRecordRef(@NotNull K key, int adjustedHash) throws IOException {
    return keyHashToRecordRefIndex.lookup(adjustedHash, candidateRef -> {
      var candidateKey = readKey(candidateRef);
      return candidateKey != null && keyDescriptor.isEqual(key, candidateKey);
    });
  }

  private @Nullable Entry<K, V> findEntry(@NotNull K key, int adjustedHash) throws IOException {
    var result = new Ref<Entry<K, V>>();
    keyHashToRecordRefIndex.lookup(adjustedHash, candidateRef -> {
      var record = entries.readRecord(candidateRef);
      Entry<K, V> entry;
      if (record.previousRef() == NO_VALUE) {
        entry = entryExternalizer.readIfKeyMatch(record.payload(), key);
      }
      else {
        var candidateKey = readKey(candidateRef);
        if (candidateKey == null || !keyDescriptor.isEqual(key, candidateKey)) {
          return false;
        }
        entry = readEntry(candidateRef);
      }
      if (entry == null) {
        return false;
      }
      result.set(entry);
      return true;
    });
    return result.get();
  }

  private @Nullable K readKey(long recordRef) throws IOException {
    var record = entries.readRecord(recordRef);
    if (record.previousRef() != NO_VALUE) {
      record = entries.readRecord(baseEntryRef(recordRef, record));
      if (record.previousRef() != NO_VALUE) {
        throw new CorruptedException("The base entry is a patch: " + recordRef);
      }
    }
    return entryExternalizer.readKey(record.payload());
  }

  private @NotNull Entry<K, V> readEntry(long recordRef) throws IOException {
    var record = entries.readRecord(recordRef);
    if (record.previousRef() == NO_VALUE) {
      return entryExternalizer.read(record.payload());
    }

    long baseRef = baseEntryRef(recordRef, record);
    var patches = new ArrayList<MemorySegment>();
    long totalSize = 0;
    long currentRef = recordRef;
    while (currentRef != baseRef) {
      if (record.previousRef() == NO_VALUE || baseEntryRef(currentRef, record) != baseRef) {
        throw new CorruptedException("The patch chain has a different base entry: " + currentRef);
      }
      var patch = record.payload().asSlice(Long.BYTES);
      patches.add(patch);
      totalSize += patch.byteSize();
      currentRef = record.previousRef();
      record = entries.readRecord(currentRef);
    }
    if (record.previousRef() != NO_VALUE || entryExternalizer.readKey(record.payload()) == null) {
      throw new CorruptedException("The patch chain must start with a non-null entry: " + baseRef);
    }
    totalSize += record.payload().byteSize();
    if (totalSize > Integer.MAX_VALUE) {
      throw new IOException("The patched value exceeds the maximum buffer size: " + totalSize);
    }
    var serializedEntry = MemorySegment.ofArray(new byte[(int)totalSize]);
    long offset = record.payload().byteSize();
    MemorySegment.copy(record.payload(), 0, serializedEntry, 0, offset);
    for (int i = patches.size() - 1; i >= 0; i--) {
      var patch = patches.get(i);
      MemorySegment.copy(patch, 0, serializedEntry, offset, patch.byteSize());
      offset += patch.byteSize();
    }
    return entryExternalizer.read(serializedEntry);
  }

  /// @return reference to 'base' record, i.e., first record in a chain of 'patches'
  private static long baseEntryRef(long recordRef, @NotNull AppendableRecordsOverBlock.Record record) throws CorruptedException {
    if (record.payload().byteSize() < Long.BYTES || record.previousRef() <= NO_VALUE || record.previousRef() >= recordRef) {
      throw new CorruptedException("Invalid patch predecessor: " + recordRef);
    }
    long baseRef = record.payload().get(ValueLayout.JAVA_LONG_UNALIGNED, 0);
    if (baseRef <= NO_VALUE || baseRef > record.previousRef()) {
      throw new CorruptedException("Invalid patch base entry: " + recordRef);
    }
    return baseRef;
  }

  @SuppressWarnings("unchecked")
  private static <K, V, P> @NotNull PatchableDurableMap<K, V, P> asPatchable(@NotNull DurableMapOverBlocks<K, V> map) {
    return (PatchableDurableMap<K, V, P>)map;
  }

  ///Opens the 'patching' capability to the shared storage implementation: [#patchValue] method is already implemented
  /// in [DurableMapOverBlocks] superclass, but hidden.
  /// The idea is: we don't want the base [DurableMapOverBlocks] implements [PatchableDurableMap] because some clients may
  /// not want that. So we actually implement the patching in [DurableMapOverBlocks], but not the interface.
  /// MAYBE RC: Don't know how important it is -- maybe better just implement PatchableDurableMap in DurableMapOverBlocks?
  private static final class PatchableMap<K, V, P> extends DurableMapOverBlocks<K, V> implements PatchableDurableMap<K, V, P> {
    private final @NotNull PatchableValueExternalizer<V, P> patchExternalizer;

    private PatchableMap(@NotNull BlocksStore blocksStore,
                         @NotNull DurableMapBlockCatalog blockCatalog,
                         @NotNull RecordStorageOverBlocks entries,
                         @NotNull RecordRefIndex recordRefIndex,
                         @NotNull KeyDescriptorEx<K> keyDescriptor,
                         @Nullable EqualityPolicy<? super V> valueEquality,
                         @NotNull EntryExternalizer<K, V> entryExternalizer,
                         @NotNull PatchableValueExternalizer<V, P> patchExternalizer) {
      super(blockCatalog, blocksStore, entries, recordRefIndex, keyDescriptor, valueEquality, entryExternalizer);
      this.patchExternalizer = patchExternalizer;
    }

    @Override
    public void patchValue(@NotNull K key, @NotNull P patch) throws IOException {
      //the patching is already implemented, but hidden
      super.patchValue(key, patch, patchExternalizer);
    }
  }

  private void ensureOpen() {
    if (closed) {
      throw new IllegalStateException("The map is already closed");
    }
  }
}