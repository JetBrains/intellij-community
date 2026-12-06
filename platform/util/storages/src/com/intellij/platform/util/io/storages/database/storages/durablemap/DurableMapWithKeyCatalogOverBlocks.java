// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.database.storages.durablemap;

import com.intellij.openapi.util.IntRef;
import com.intellij.openapi.util.Ref;
import com.intellij.platform.util.io.storages.DataExternalizerEx;
import com.intellij.platform.util.io.storages.KeyDescriptorEx;
import com.intellij.platform.util.io.storages.UnsupportedFormatException;
import com.intellij.platform.util.io.storages.database.spi.BlocksStore;
import com.intellij.platform.util.io.storages.database.storages.BlockSizingPolicy;
import com.intellij.platform.util.io.storages.database.storages.appenablerecords.RecordStorageOverBlocks;
import com.intellij.platform.util.io.storages.database.spi.housekeeping.HousekeeperInstaller;
import com.intellij.platform.util.io.storages.database.storages.extendiblehashmap.ExtendibleHashMapStorageOverLookupBlocks;
import com.intellij.platform.util.io.storages.durablemap.DurableMap;
import com.intellij.platform.util.io.storages.durablemap.PatchableDurableMap;
import com.intellij.platform.util.io.storages.intmultimaps.RecordRefIndex;
import com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap.ExtendibleHashMapInt32ToInt64;
import com.intellij.util.Processor;
import com.intellij.util.containers.hash.EqualityPolicy;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.MeasurableIndexStore;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;
import static com.intellij.platform.util.io.storages.database.DurableMapImplementation.KEY_VALUE_SEPARATELY;
import static com.intellij.platform.util.io.storages.database.storages.durablemap.DurableMapBlockCatalog.DurableMapBlockRole.VALUES;
import static com.intellij.platform.util.io.storages.database.storages.durablemap.ValueRecordLayout.Kind.PATCH;
import static com.intellij.platform.util.io.storages.database.storages.durablemap.ValueRecordLayout.Kind.SNAPSHOT;
import static com.intellij.platform.util.io.storages.database.storages.durablemap.ValueRecordLayout.Kind.TOMBSTONE;
import static com.intellij.platform.util.io.storages.database.storages.extendiblehashmap.ExtendibleHashMapStorageOverLookupBlocks.IMPLEMENTATION_ID;
import static com.intellij.platform.util.io.storages.intmultimaps.IntToMultiLongMap.NO_VALUE;
import static com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap.ExtendibleHashMapInt32ToInt64.DEFAULT_SEGMENT_SIZE;
import static com.intellij.util.io.IOUtil.KiB;

/// Stores stable keys in `KEYS` blocks and value histories in `VALUES` blocks.
@ApiStatus.Internal
public class DurableMapWithKeyCatalogOverBlocks<K, V> implements DurableMap<K, V>, UnusedBlocksRetirement, MeasurableIndexStore {
  static final int IMPLEMENTATION_VERSION = 1;

  public static final int DEFAULT_RECORD_BLOCK_CONTENT_LENGTH = 64 * KiB;
  //TODO RC: segmentSize should be configurable on map creation, and should be a part of map (store) metadata
  private static final int SEGMENT_SIZE = DEFAULT_SEGMENT_SIZE * 2;

  private final @NotNull DurableMapBlockCatalog blockCatalog;
  private final @NotNull BlocksStore blocksStore;

  private final @NotNull RecordRefIndex keyHashToRecordRefIndex;
  private final @NotNull KeyCatalogOverBlocks<K> keyCatalog;
  private final @NotNull RecordStorageOverBlocks values;

  private final @Nullable EqualityPolicy<? super V> valueEquality;
  private final @NotNull DataExternalizerEx<V> valueExternalizer;

  private final transient Object lock = new Object();

  private final LazyActiveEntryCounter activeEntryCount = new LazyActiveEntryCounter();
  private boolean closed;
  private boolean cleaned;

  private @NotNull AutoCloseable housekeeperRegistration = () -> { };

  private DurableMapWithKeyCatalogOverBlocks(@NotNull DurableMapBlockCatalog blockCatalog,
                                             @NotNull BlocksStore blocksStore,
                                             @NotNull KeyCatalogOverBlocks<K> keyCatalog,
                                             @NotNull RecordStorageOverBlocks values,
                                             @NotNull RecordRefIndex keyHashToRecordRefIndex,
                                             @Nullable EqualityPolicy<? super V> valueEquality,
                                             @NotNull DataExternalizerEx<V> valueExternalizer) {
    this.blockCatalog = blockCatalog;
    this.blocksStore = blocksStore;
    this.keyCatalog = keyCatalog;
    this.values = values;
    this.keyHashToRecordRefIndex = keyHashToRecordRefIndex;
    this.valueEquality = valueEquality;
    this.valueExternalizer = valueExternalizer;
  }

  public static <K, V> @NotNull DurableMapWithKeyCatalogOverBlocks<K, V> open(
    @NotNull BlocksStore blocksStore,
    int preferredBlockContentLength,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull DataExternalizerEx<V> valueExternalizer
  ) throws IOException {
    return open(blocksStore, new BlockSizingPolicy.FixedSize(preferredBlockContentLength), keyDescriptor, valueEquality, valueExternalizer);
  }

  public static <K, V> @NotNull DurableMapWithKeyCatalogOverBlocks<K, V> open(
    @NotNull BlocksStore blocksStore,
    @NotNull BlockSizingPolicy blockSizePolicy,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull DataExternalizerEx<V> valueExternalizer
  ) throws IOException {
    return open(blocksStore, blockSizePolicy, keyDescriptor, valueEquality, valueExternalizer, /*patchExternalizer: */ null);
  }

  public static <K, V, P> @NotNull PatchableDurableMap<K, V, P> openPatchable(
    @NotNull BlocksStore blocksStore,
    int preferredBlockContentLength,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> valueExternalizer
  ) throws IOException {
    return openPatchable(blocksStore, new BlockSizingPolicy.FixedSize(preferredBlockContentLength), keyDescriptor, valueEquality, valueExternalizer);
  }

  public static <K, V, P> @NotNull PatchableDurableMap<K, V, P> openPatchable(
    @NotNull BlocksStore blocksStore,
    @NotNull BlockSizingPolicy blockSizePolicy,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> valueExternalizer
  ) throws IOException {
    return asPatchable(
      open(
        blocksStore, blockSizePolicy,
        keyDescriptor, valueEquality, valueExternalizer, valueExternalizer
      )
    );
  }

  private static <K, V> @NotNull DurableMapWithKeyCatalogOverBlocks<K, V> open(
    @NotNull BlocksStore blocksStore,
    @NotNull BlockSizingPolicy blockSizePolicy,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @Nullable EqualityPolicy<? super V> valueEquality,
    @NotNull DataExternalizerEx<V> valueExternalizer,
    @Nullable PatchableDurableMap.PatchableValueExternalizer<V, ?> patchExternalizer
  ) throws IOException {
    var storeMetadata = blocksStore.storeMetadata();
    DurableMapMetadata mapMetadata;
    if (storeMetadata.version() == 0) {
      mapMetadata = DurableMapMetadata.initial(KEY_VALUE_SEPARATELY);
      blocksStore.updateStoreMetadata(mapMetadata.toStoreMetadata());
    }
    else {
      mapMetadata = DurableMapMetadata.fromStoreMetadata(storeMetadata);
    }

    if (mapMetadata.mapImplementation() != KEY_VALUE_SEPARATELY) {
      throw new CorruptedException("Unexpected durable map implementation " + mapMetadata.mapImplementation());
    }
    if (mapMetadata.mapFormatVersion() != IMPLEMENTATION_VERSION) {
      throw new UnsupportedFormatException("key catalog durable map", IMPLEMENTATION_VERSION, mapMetadata.mapFormatVersion());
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
    var freshLookup = recordIndexStorage.isEmpty();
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

    var requiresRecovery = !freshLookup && !recordRefIndex.wasProperlyClosed();
    try {
      var keyCatalog = KeyCatalogOverBlocks.open(blockCatalog, blockSizePolicy, recordRefIndex, keyDescriptor);
      var values = RecordStorageOverBlocks.open(
        blockCatalog.appendableRecordBlocks(VALUES),
        /*appendOnly: */ true,
        blockSizePolicy
      );
      DurableMapWithKeyCatalogOverBlocks<K, V> map;
      if (patchExternalizer == null) {
        map = new DurableMapWithKeyCatalogOverBlocks<>(
          blockCatalog, blocksStore, keyCatalog, values, recordRefIndex, valueEquality, valueExternalizer
        );
      }
      else {
        map = new PatchableMap<>(
          blockCatalog, blocksStore, keyCatalog, values, recordRefIndex, valueEquality, valueExternalizer, patchExternalizer
        );
      }
      if (freshLookup) {
        var hasKeys = new Ref<>(false);
        keyCatalog.processKeys(_ -> {
          hasKeys.set(true);
          return false;
        });
        if (hasKeys.get()) {
          requiresRecovery = true;
        }
      }
      if (requiresRecovery) {
        map.rebuildFromCommittedRecords();
      }
      if (blocksStore instanceof HousekeeperInstaller installer) {
        map.housekeeperRegistration = installer.installHousekeeper(new RetireUnusedBlocksHousekeeper(map));
      }
      return map;
    }
    catch (Throwable failure) {
      try {
        recordRefIndex.closeKeepingDirty();
        if (freshLookup) {
          recordIndexStorage.closeAndClean();
        }
      }
      catch (Throwable closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw failure;
    }
  }

  @Override
  public boolean containsMapping(@NotNull K key) throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      var keyRecordRef = keyCatalog.findRecordRef(key);
      if (keyRecordRef == NO_VALUE) {
        return false;
      }
      var valueRecordRef = keyCatalog.valueRecordRef(keyRecordRef);
      return isActiveValue(keyRecordRef, valueRecordRef);
    }
  }

  @Override
  public @Nullable V get(@NotNull K key) throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      var keyRecordRef = keyCatalog.findRecordRef(key);
      if (keyRecordRef == NO_VALUE) {
        return null;
      }
      var valueRecordRef = keyCatalog.valueRecordRef(keyRecordRef);
      return readValue(keyRecordRef, valueRecordRef);
    }
  }

  @Override
  public void put(@NotNull K key, @Nullable V value) throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      if (value == null) {
        removeLocked(key);
        return;
      }

      // findOrAppend can start a mutation before it returns, so a failure during the call makes map invalid, and
      // it must be closed
      var mutationStarted = true;
      try {
        var findOrAppendResult = keyCatalog.findOrAppend(key);
        mutationStarted = findOrAppendResult.appended();
        long ownerKeyRecordRef = findOrAppendResult.recordRef();
        var oldValueRecordRef = findOrAppendResult.appended() ? NO_VALUE : keyCatalog.valueRecordRef(ownerKeyRecordRef);
        var wasActive = !findOrAppendResult.appended() && isActiveValue(ownerKeyRecordRef, oldValueRecordRef);
        if (wasActive && valueEquality != null) {
          var oldValue = readValue(ownerKeyRecordRef, oldValueRecordRef);
          if (oldValue != null && valueEquality.isEqual(value, oldValue)) {
            return;
          }
        }

        var writer = valueExternalizer.writerFor(value);
        if (!mutationStarted) {
          markDirty();
          mutationStarted = true;
        }
        var newValueRecordRef = appendValue(writer, record -> ValueRecordLayout.initialize(record, SNAPSHOT, ownerKeyRecordRef));
        keyCatalog.updateValueRecordRef(ownerKeyRecordRef, newValueRecordRef);
        if (!wasActive) {
          activeEntryCount.increment();
        }
      }
      catch (IOException | RuntimeException | Error failure) {
        if (mutationStarted) {
          closeAfterFailure(failure);
        }
        throw failure;
      }
    }
  }

  @Override
  public void remove(@NotNull K key) throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      removeLocked(key);
    }
  }

  private void removeLocked(@NotNull K key) throws IOException {
    var keyRecordRef = keyCatalog.findRecordRef(key);
    if (keyRecordRef == NO_VALUE) {
      return;
    }
    var oldValueRecordRef = keyCatalog.valueRecordRef(keyRecordRef);
    if (!isActiveValue(keyRecordRef, oldValueRecordRef)) {
      return;
    }

    var mutationStarted = false;
    try {
      markDirty();
      mutationStarted = true;
      var tombstoneRef = values.append(ValueRecordLayout.recordSize(0), record ->
        ValueRecordLayout.initialize(record, TOMBSTONE, keyRecordRef)
      );
      keyCatalog.updateValueRecordRef(keyRecordRef, tombstoneRef);
      activeEntryCount.decrement();
    }
    catch (IOException | RuntimeException | Error failure) {
      if (mutationStarted) {
        closeAfterFailure(failure);
      }
      throw failure;
    }
  }

  protected final <P> void patchValue(@NotNull K key,
                                      @NotNull P patch,
                                      @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> externalizer) throws IOException {
    var writer = externalizer.writerForPatch(patch);
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      // findOrAppend can start a mutation before it returns, so a failure during the call must close this map.
      var mutationStarted = true;
      try {
        var keyResult = keyCatalog.findOrAppend(key);
        mutationStarted = keyResult.appended();
        var ownerKeyRecordRef = keyResult.recordRef();
        var oldValueRecordRef = keyResult.appended() ? NO_VALUE : keyCatalog.valueRecordRef(ownerKeyRecordRef);
        var wasActive = !keyResult.appended() && isActiveValue(ownerKeyRecordRef, oldValueRecordRef);
        if (!mutationStarted) {
          markDirty();
          mutationStarted = true;
        }
        long newValueRecordRef;
        if (wasActive) {
          newValueRecordRef = appendValue(writer, record -> ValueRecordLayout.initialize(record, PATCH, oldValueRecordRef));
        }
        else {
          newValueRecordRef = appendValue(writer, record -> ValueRecordLayout.initialize(record, SNAPSHOT, ownerKeyRecordRef));
        }
        keyCatalog.updateValueRecordRef(ownerKeyRecordRef, newValueRecordRef);
        if (!wasActive) {
          activeEntryCount.increment();
        }
      }
      catch (IOException | RuntimeException | Error failure) {
        if (mutationStarted) {
          closeAfterFailure(failure);
        }
        throw failure;
      }
    }
  }

  @Override
  public boolean processKeys(@NotNull Processor<? super K> processor) throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      return keyCatalog.processKeysUsingLookupIfInline(processor);
    }
  }

  @Override
  public boolean forEachEntry(@NotNull BiPredicate<? super K, ? super V> processor) throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      return keyCatalog.processKeyRecords((keyRecordRef, key, valueRecordRef) -> {
        var value = readValue(keyRecordRef, valueRecordRef);
        if (value == null) {
          return true;
        }
        return processor.test(key, value);
      });
    }
  }

  @Override
  public boolean isEmpty() throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      return activeEntryCount.get() == 0;
    }
  }

  @Override
  public int size() throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
      return activeEntryCount.get();
    }
  }

  /// @return approximate keys count in the map. It could be an overestimation, including removed keys
  @Override
  public int keysCountApproximately() {
    synchronized (lock) {
      try {
        ensureOpenAndNotCorrupted();
        if (activeEntryCount.hasValue()) {
          return activeEntryCount.get();
        }
        else {
          //this impl doesn't remove keys from keyHashToRecordRefIndex, but marks removed keys with tombstones in KeyCatalogOverBlocks,
          // so keyHashToRecordRefIndex.size() is an overestimation for keys#
          return keyHashToRecordRefIndex.size();
        }
      }
      catch (Throwable e) {
        return KEYS_COUNT_UNKNOWN;
      }
    }
  }

  @Override
  public boolean isDirty() {
    return blocksStore.isDirty();
  }

  @Override
  public void force() throws IOException {
    synchronized (lock) {
      ensureOpenAndNotCorrupted();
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
      keyHashToRecordRefIndex.close();
      closed = true;
    }
  }

  @Override
  public void closeAndClean() throws IOException {
    closeHousekeeperRegistration();
    synchronized (lock) {
      if (!closed) {
        keyHashToRecordRefIndex.close();
      }
      if (!cleaned) {
        blocksStore.drop();
        cleaned = true;
      }
      closed = true;
    }
  }

  private long appendValue(@NotNull DataExternalizerEx.KnownSizeRecordWriter writer,
                           @NotNull ValueRecordInitializer initializer) throws IOException {
    return values.append(ValueRecordLayout.recordSize(writer.recordSize()), record -> {
      initializer.initialize(record);
      writer.write(record, ValueRecordLayout.HEADER_SIZE);
    });
  }

  private @Nullable V readValue(long keyRecordRef, long valueRecordRef) throws IOException {
    if (valueRecordRef == NO_VALUE) {
      return null;
    }
    var patches = new ArrayList<MemorySegment>();
    var currentRef = valueRecordRef;
    while (true) {
      var valueRecord = ValueRecordLayout.read(values.read(currentRef));
      switch (valueRecord.kind()) {
        case TOMBSTONE -> {
          requireSameKeyRecordRef(keyRecordRef, valueRecord.reference(), currentRef);
          if (currentRef != valueRecordRef) {
            throw new CorruptedException("A value chain reaches TOMBSTONE " + currentRef);
          }
          return null;
        }
        case PATCH -> {
          var previousRef = valueRecord.reference();
          if (previousRef <= NO_VALUE || previousRef >= currentRef) {
            throw new CorruptedException("Invalid value predecessor: " + currentRef + " -> " + previousRef);
          }
          patches.add(valueRecord.payload());
          currentRef = previousRef;
        }
        case SNAPSHOT -> {
          requireSameKeyRecordRef(keyRecordRef, valueRecord.reference(), currentRef);
          return deserializeValue(valueRecord.payload(), patches);
        }
      }
    }
  }

  private @Nullable V deserializeValue(@NotNull MemorySegment snapshot,
                                       @NotNull ArrayList<MemorySegment> patches) throws IOException {
    if (patches.isEmpty()) {
      return valueExternalizer.read(snapshot);
    }
    long totalSize = snapshot.byteSize();
    for (var patch : patches) {
      totalSize = Math.addExact(totalSize, patch.byteSize());
    }
    if (totalSize > Integer.MAX_VALUE) {
      throw new IOException("The patched value exceeds the maximum buffer size: " + totalSize);
    }
    var serializedValue = MemorySegment.ofArray(new byte[(int)totalSize]);
    long offset = snapshot.byteSize();
    MemorySegment.copy(snapshot, 0, serializedValue, 0, offset);
    for (int i = patches.size() - 1; i >= 0; i--) {
      var patch = patches.get(i);
      MemorySegment.copy(patch, 0, serializedValue, offset, patch.byteSize());
      offset += patch.byteSize();
    }
    return valueExternalizer.read(serializedValue);
  }

  private boolean isActiveValue(long keyRecordRef, long valueRecordRef) throws IOException {
    if (valueRecordRef == NO_VALUE) {
      return false;
    }
    var record = values.read(valueRecordRef);
    var kind = ValueRecordLayout.kind(record);
    var reference = ValueRecordLayout.reference(record);
    return switch (kind) {
      case SNAPSHOT -> {
        requireSameKeyRecordRef(keyRecordRef, reference, valueRecordRef);
        yield true;
      }
      case PATCH -> {
        if (reference <= NO_VALUE || reference >= valueRecordRef) {
          throw new CorruptedException("Invalid value predecessor: " + valueRecordRef + " -> " + reference);
        }
        yield true;
      }
      case TOMBSTONE -> {
        requireSameKeyRecordRef(keyRecordRef, reference, valueRecordRef);
        yield false;
      }
    };
  }

  /// Verifies that a snapshot or tombstone belongs to the expected key
  /// @param valueRecordRef used only to format an error message if comparison fails
  private static void requireSameKeyRecordRef(long expectedKeyRecordRef,
                                              long actualKeyRecordRef,
                                              long valueRecordRef) throws CorruptedException {
    if (actualKeyRecordRef != expectedKeyRecordRef) {
      throw new CorruptedException(
        "Value record " + valueRecordRef + " belongs to key " + actualKeyRecordRef + ", expected " + expectedKeyRecordRef
      );
    }
  }

  /// Rebuilds all derived state from the committed `KEYS` and `VALUES` records.
  private void rebuildFromCommittedRecords() throws IOException {
    synchronized (lock) {
      keyCatalog.rebuildLookupAndResetValueRecordRefs();
      Long2LongMap keyRecordRefsByActiveHead = new Long2LongOpenHashMap();
      LongSet orphanedPatchRefs = new LongOpenHashSet();

      values.forEachCommittedRecord((valueRecordRef, record) -> {
        replayValueRecord(valueRecordRef, record, keyRecordRefsByActiveHead, orphanedPatchRefs);
        return true;
      });
      activeEntryCount.set(keyRecordRefsByActiveHead.size());
    }
  }

  private void replayValueRecord(long valueRecordRef,
                                 @NotNull MemorySegment record,
                                 @NotNull Long2LongMap keyRecordRefsByActiveHead,
                                 @NotNull LongSet orphanedPatchRefs) throws IOException {
    var kind = ValueRecordLayout.kind(record);
    var reference = ValueRecordLayout.reference(record);
    switch (kind) {
      case SNAPSHOT -> {
        var keyRecordRef = reference;
        keyCatalog.requireKeyRecord(keyRecordRef);
        replaceRecoveredHead(keyRecordRef, valueRecordRef, keyRecordRefsByActiveHead);
        keyRecordRefsByActiveHead.put(valueRecordRef, keyRecordRef);
      }
      case PATCH -> {
        var previousValueRef = reference;
        if (previousValueRef >= valueRecordRef) {
          throw new CorruptedException("Invalid value predecessor: " + valueRecordRef + " -> " + previousValueRef);
        }
        var keyRecordRef = keyRecordRefsByActiveHead.remove(previousValueRef);
        if (keyRecordRef == NO_VALUE) {
          if (orphanedPatchRefs.contains(previousValueRef) || !values.containsRecordBlock(previousValueRef)) {
            orphanedPatchRefs.add(valueRecordRef);
            return;
          }
          throw new CorruptedException("The patch does not continue the current value chain: " + valueRecordRef);
        }
        if (keyCatalog.valueRecordRef(keyRecordRef) != previousValueRef) {
          throw new CorruptedException("The patch does not continue the current value chain: " + valueRecordRef);
        }
        keyCatalog.updateValueRecordRef(keyRecordRef, valueRecordRef);
        keyRecordRefsByActiveHead.put(valueRecordRef, keyRecordRef);
      }
      case TOMBSTONE -> {
        var keyRecordRef = reference;
        keyCatalog.requireKeyRecord(keyRecordRef);
        replaceRecoveredHead(keyRecordRef, valueRecordRef, keyRecordRefsByActiveHead);
      }
    }
  }

  private void replaceRecoveredHead(long keyRecordRef,
                                    long valueRecordRef,
                                    @NotNull Long2LongMap keyRecordRefsByActiveHead) throws IOException {
    var previousHead = keyCatalog.valueRecordRef(keyRecordRef);
    if (previousHead != NO_VALUE) {
      var previousOwner = keyRecordRefsByActiveHead.remove(previousHead);
      if (previousOwner != NO_VALUE && previousOwner != keyRecordRef) {
        throw new CorruptedException("Value head " + previousHead + " belongs to key " + previousOwner + ", expected " + keyRecordRef);
      }
    }
    keyCatalog.updateValueRecordRef(keyRecordRef, valueRecordRef);
  }

  /// Retires sealed `VALUES` blocks that have no live records.
  @Override
  public void retireUnusedBlocks(@NotNull BooleanSupplier cancellationRequested) throws IOException {
    DeadBlocksSweepSnapshot snapshot;
    synchronized (lock) {
      if (closed || cancellationRequested.getAsBoolean()) {
        return;
      }

      var keyRecordRefs = new LongArrayList();
      var valueRecordRefs = new LongArrayList();
      var allValueRefsCollected = keyCatalog.processValueRecordRefs((keyRecordRef, valueRecordRef) -> {
        if (cancellationRequested.getAsBoolean()) {
          return false;
        }
        keyRecordRefs.add(keyRecordRef);
        valueRecordRefs.add(valueRecordRef);
        return true;
      });
      if (!allValueRefsCollected) {
        return;
      }
      if (cancellationRequested.getAsBoolean()) {
        return;
      }
      //TODO RC: keep track of sealed blocks, and skip retirement completely if no new sealed block appears?
      var blocksToCheckForRetirement = blockCatalog.blocks(VALUES).stream()
        .filter(block -> block.state() == BlocksStore.Block.LifecycleState.SEALED)
        .toList();
      snapshot = new DeadBlocksSweepSnapshot(keyRecordRefs, valueRecordRefs, blocksToCheckForRetirement);
    }

    var liveBlockIds = new IntOpenHashSet();
    int keyRecordRefsCount = snapshot.keyRecordRefs().size();
    for (int i = 0; i < keyRecordRefsCount; i++) {
      var keyRecordRef = snapshot.keyRecordRefs().getLong(i);
      var valueRecordRef = snapshot.valueRecordRefs().getLong(i);
      var liveChainCollected = collectLiveValueBlockIds(keyRecordRef, valueRecordRef, liveBlockIds, cancellationRequested);
      if (!liveChainCollected) {
        return;
      }
    }
    for (var block : snapshot.sealedBlocksToCheckForRetirement()) {
      if (cancellationRequested.getAsBoolean()) {
        return;
      }
      if (!liveBlockIds.contains(block.id())
          && block.state() == BlocksStore.Block.LifecycleState.SEALED) {
        values.retireSealedBlock(block);
      }
    }
  }

  /// Traverses records chain starting with valueRecordRef, and collects all blockIds on the way to `liveBlockIds`
  private boolean collectLiveValueBlockIds(long keyRecordRef,
                                           long valueRecordRef,
                                           @NotNull IntOpenHashSet liveBlockIds,
                                           @NotNull BooleanSupplier cancellationRequested) throws IOException {
    if (valueRecordRef == NO_VALUE) {
      return true;
    }
    var currentRef = valueRecordRef;
    while (true) {
      if (cancellationRequested.getAsBoolean()) {
        return false;
      }
      liveBlockIds.add(RecordStorageOverBlocks.blockId(currentRef));
      var record = values.read(currentRef);
      var kind = ValueRecordLayout.kind(record);
      var reference = ValueRecordLayout.reference(record);
      switch (kind) {
        case SNAPSHOT -> {
          requireSameKeyRecordRef(keyRecordRef, reference, currentRef);
          return true;
        }
        case PATCH -> {
          var previousRef = reference;
          if (previousRef <= NO_VALUE || previousRef >= currentRef) {
            throw new CorruptedException("Invalid value predecessor: " + currentRef + " -> " + previousRef);
          }
          currentRef = previousRef;
        }
        case TOMBSTONE -> {
          requireSameKeyRecordRef(keyRecordRef, reference, currentRef);
          if (currentRef != valueRecordRef) {
            throw new CorruptedException("A value chain reaches TOMBSTONE " + currentRef);
          }
          return true;
        }
      }
    }
  }

  private record DeadBlocksSweepSnapshot(@NotNull LongArrayList keyRecordRefs,
                                         @NotNull LongArrayList valueRecordRefs,
                                         @NotNull List<BlocksStore.Block> sealedBlocksToCheckForRetirement) { }

  @SuppressWarnings("DuplicatedCode")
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

  private void markDirty() throws IOException {
    keyHashToRecordRefIndex.markDirty();
  }

  private void closeAfterFailure(@NotNull Throwable failure) {
    closed = true;
    try {
      keyHashToRecordRefIndex.closeKeepingDirty();
    }
    catch (IOException | RuntimeException | Error closeFailure) {
      failure.addSuppressed(closeFailure);
    }
  }

  /// Must be GuardedBy(lock)
  /// @throws IllegalStateException if the map is closed
  /// @throws CorruptedException if a corruption was detected earlier: the map is unusable then, and must be re-created
  private void ensureOpenAndNotCorrupted() throws CorruptedException {
    if (closed) {
      throw new IllegalStateException("The map is already closed");
    }
    activeEntryCount.ensureNotCorrupted();
  }

  /// Active entries count: initialized lazily (by [#size] and [#isEmpty]) to keep the map opening cheap,
  /// because the initialization scans all the keys.
  /// While the value is [#NOT_INITIALIZED], mutations do nothing: the (later) scan sees the up-to-date count anyway.
  /// If a corruption is detected during initialization => value is set to [#CORRUPTION_DETECTED] to prevent
  /// repeating re-initializations.
  ///
  /// Not thread-safe: must be GuardedBy(lock) of the enclosing map
  private final class LazyActiveEntryCounter {
    private static final int NOT_INITIALIZED     = -1;
    private static final int CORRUPTION_DETECTED = -2;

    private int activeEntriesCount = NOT_INITIALIZED;
    private @Nullable CorruptedException lastCorruption = null;

    void increment() {
      if (activeEntriesCount >= 0) {
        activeEntriesCount++;
      }
    }

    void decrement() {
      if (activeEntriesCount >= 0) {
        if (activeEntriesCount == 0) {
          throw new IllegalStateException("activeEntriesCount=0 => can't decrement");
        }
        activeEntriesCount--;
      }
    }

    void set(int actualValue) {
      if (actualValue < 0) {
        throw new IllegalArgumentException("count(=" + actualValue + ") must be >=0");
      }
      activeEntriesCount = actualValue;
    }

    boolean hasValue() {
      return activeEntriesCount >= 0;
    }

    /// @throws CorruptedException if the corruption was detected by an earlier [#get] call
    void ensureNotCorrupted() throws CorruptedException {
      if (activeEntriesCount == CORRUPTION_DETECTED) {
        throw new CorruptedException("Map is corrupted", lastCorruption);
      }
    }

    /// @return actual active entry count -- recalculated by scanning alive keys, if not yet initialized
    int get() throws IOException {
      ensureNotCorrupted(); // do not rescan

      if (activeEntriesCount == NOT_INITIALIZED) {
        //TODO RC: scan whole table is an expensive way to init activeEntryCount.
        //         Alternative is to store activeEntryCount, and recalculate it only on !wasClosedProperly?
        //         (For that a header block per Map will be needed -- which we so far were able to avoid)
        try {
          var count = new IntRef(0);
          keyCatalog.processValueRecordRefs((keyRecordRef, valueRecordRef) -> {
            if (isActiveValue(keyRecordRef, valueRecordRef)) {
              count.inc();
            }
            return true;
          });
          activeEntriesCount = count.get();
        }
        catch (CorruptedException e) {
          activeEntriesCount = CORRUPTION_DETECTED;
          lastCorruption = e;
          throw e;
        }
      }
      return activeEntriesCount;
    }
  }

  @SuppressWarnings("unchecked")
  private static <K, V, P> @NotNull PatchableDurableMap<K, V, P> asPatchable(
    @NotNull DurableMapWithKeyCatalogOverBlocks<K, V> map
  ) {
    return (PatchableDurableMap<K, V, P>)map;
  }

  @FunctionalInterface
  private interface ValueRecordInitializer {
    void initialize(@NotNull MemorySegment record) throws IOException;
  }

  private static final class PatchableMap<K, V, P> extends DurableMapWithKeyCatalogOverBlocks<K, V>
    implements PatchableDurableMap<K, V, P> {
    private final @NotNull PatchableValueExternalizer<V, P> patchExternalizer;

    private PatchableMap(@NotNull DurableMapBlockCatalog blockCatalog,
                         @NotNull BlocksStore blocksStore,
                         @NotNull KeyCatalogOverBlocks<K> keyCatalog,
                         @NotNull RecordStorageOverBlocks values,
                         @NotNull RecordRefIndex keyHashToRecordRefIndex,
                         @Nullable EqualityPolicy<? super V> valueEquality,
                         @NotNull DataExternalizerEx<V> valueExternalizer,
                         @NotNull PatchableValueExternalizer<V, P> patchExternalizer) {
      super(blockCatalog, blocksStore, keyCatalog, values, keyHashToRecordRefIndex, valueEquality, valueExternalizer);
      this.patchExternalizer = patchExternalizer;
    }

    @Override
    public void patchValue(@NotNull K key, @NotNull P patch) throws IOException {
      super.patchValue(key, patch, patchExternalizer);
    }
  }
}