// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.database.impl;

import com.intellij.platform.util.io.storages.DataExternalizerEx;
import com.intellij.platform.util.io.storages.KeyDescriptorEx;
import com.intellij.platform.util.io.storages.UnsupportedFormatException;
import com.intellij.platform.util.io.storages.database.DurableDatabase;
import com.intellij.platform.util.io.storages.database.DurableMapImplementation;
import com.intellij.platform.util.io.storages.database.impl.housekeeping.DatabaseHousekeepingCoordinator;
import com.intellij.platform.util.io.storages.database.impl.housekeeping.DatabaseHousekeepingScheduler;
import com.intellij.platform.util.io.storages.database.spi.housekeeping.Housekeeper;
import com.intellij.platform.util.io.storages.database.spi.housekeeping.HousekeeperInstaller;
import com.intellij.platform.util.io.storages.database.impl.housekeeping.HousekeepingRegistration;
import com.intellij.platform.util.io.storages.database.spi.BlocksDatabase;
import com.intellij.platform.util.io.storages.database.spi.BlocksStore;
import com.intellij.platform.util.io.storages.database.spi.StoreMetadata;
import com.intellij.platform.util.io.storages.database.spi.metrics.DatabaseMetrics;
import com.intellij.platform.util.io.storages.database.storages.appenablerecords.RecordStorageOverBlocks;
import com.intellij.platform.util.io.storages.database.storages.durablemap.DurableMapMetadata;
import com.intellij.platform.util.io.storages.database.storages.durablemap.DurableMapOverBlocks;
import com.intellij.platform.util.io.storages.database.storages.durablemap.DurableMapWithKeyCatalogOverBlocks;
import com.intellij.platform.util.io.storages.durablemap.DefaultEntryExternalizer;
import com.intellij.platform.util.io.storages.durablemap.DurableMap;
import com.intellij.platform.util.io.storages.durablemap.PatchableDurableMap;
import com.intellij.util.containers.hash.EqualityPolicy;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

/// Provides named durable maps over a block database
@ApiStatus.Internal
public final class DurableDatabaseImpl implements DurableDatabase {
  private final @NotNull BlocksDatabase blocksDatabase;

  private final @NotNull DatabaseHousekeepingCoordinator housekeepingCoordinator;

  private final transient Object lock = new Object();
  /// GuardedBy(lock): the map itself is guarded, an [OpenedMap] could be waited on without the lock
  private final Map<String, OpenedMap> openedMapsByName = new HashMap<>();

  /// Set true when [#close] is initiated
  /// GuardedBy(lock)
  private boolean closed;

  /// Creates a facade that owns the specified block database, without a housekeeping scheduler;
  /// Without housekeeping scheduler regular housekeeping is not run: option for tests, for read-only DB access, or for
  /// quick DB opening for some short tasks.
  public DurableDatabaseImpl(@NotNull BlocksDatabase blocksDatabase) {
    this(blocksDatabase, new DatabaseHousekeepingCoordinator());
  }

  /// Creates a facade that owns the specified block database and uses the configured housekeeping scheduler
  public DurableDatabaseImpl(
    @NotNull BlocksDatabase blocksDatabase,
    @NotNull Function<? super DatabaseHousekeepingCoordinator, ? extends DatabaseHousekeepingScheduler> schedulerFactory
  ) {
    this(blocksDatabase, new DatabaseHousekeepingCoordinator(schedulerFactory));
  }

  private DurableDatabaseImpl(@NotNull BlocksDatabase blocksDatabase,
                              @NotNull DatabaseHousekeepingCoordinator housekeepingCoordinator) {
    this.blocksDatabase = blocksDatabase;
    this.housekeepingCoordinator = housekeepingCoordinator;
    if (blocksDatabase instanceof BlocksDatabaseImpl implementation) {
      housekeepingCoordinator.register(new RetireUnusedChunksHousekeeper(implementation));
    }
  }

  @NotNull HousekeepingRegistration registerHousekeeper(@NotNull Housekeeper housekeeper) {
    return housekeepingCoordinator.register(housekeeper);
  }

  @Override
  public <K, V> @NotNull DurableMap<K, V> openMap(@NotNull String name,
                                                  int dataVersion,
                                                  @NotNull DurableMapImplementation implementation,
                                                  @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                  @NotNull DataExternalizerEx<V> valueExternalizer) throws IOException {
    OpenedMap cachedMap;
    OpenedMap newOpenedMap = null;
    synchronized (lock) {
      ensureNotClosed();
      cachedMap = openedMapsByName.get(name);
      if (cachedMap == null || cachedMap.isClosed()) {
        newOpenedMap = new OpenedMap(dataVersion, implementation);
        openedMapsByName.put(name, newOpenedMap);
      }
    }
    if (newOpenedMap == null) {
      //the map is opened, or is being opened by another thread: wait for it outside the lock
      return cachedMap.ifCompatible(name, dataVersion, implementation);
    }

    //This thread is the only opener of the map: the (slow) open is done outside the lock, so different maps are
    // opened in parallel, and other threads that ask for this map wait on the OpenedMap.map
    try {
      var map = openNewMap(name, dataVersion, implementation, keyDescriptor, valueExternalizer);
      newOpenedMap.mapRef.complete(map);
      return map;
    }
    catch (Throwable e) {
      //Throwable: a future that is never completed would hang all other openers of the map, and close()
      synchronized (lock) {
        openedMapsByName.remove(name, newOpenedMap);
      }
      newOpenedMap.mapRef.completeExceptionally(e);
      throw e;
    }
  }

  private <K, V> @NotNull DurableMap<K, V> openNewMap(@NotNull String name,
                                                      int dataVersion,
                                                      @NotNull DurableMapImplementation implementation,
                                                      @NotNull KeyDescriptorEx<K> keyDescriptor,
                                                      @NotNull DataExternalizerEx<V> valueExternalizer) throws IOException {
    var blocksStore = new HousekeepingBlocksStore(
      blocksDatabase.openStore(name, dataVersion),
      housekeepingCoordinator
    );

    //check implementation is consistent with requested one:
    var storedImplementation = implementationFromMetadata(blocksStore.storeMetadata(), implementation);
    if (storedImplementation != implementation) {
      throw implementationMismatch(name, implementation, storedImplementation);
    }

    EqualityPolicy<? super V> valueEquality = equalityIfSupported(valueExternalizer);
    DurableMap<K, V> map = switch (storedImplementation) {
      case KEY_VALUE_TOGETHER -> {
        var entryExternalizer = new DefaultEntryExternalizer<>(keyDescriptor, valueExternalizer);
        if (valueExternalizer instanceof PatchableDurableMap.PatchableValueExternalizer<V, ?> patchExternalizer) {
          yield DurableMapOverBlocks.openPatchable(
            blocksStore, RecordStorageOverBlocks.ADAPTIVE_BLOCK_SIZE_POLICY, keyDescriptor,
            valueEquality, entryExternalizer, patchExternalizer
          );
        }
        else {
          yield DurableMapOverBlocks.open(
            blocksStore, RecordStorageOverBlocks.ADAPTIVE_BLOCK_SIZE_POLICY, keyDescriptor,
            valueEquality, entryExternalizer
          );
        }
      }
      case KEY_VALUE_SEPARATELY -> {
        if (valueExternalizer instanceof PatchableDurableMap.PatchableValueExternalizer<V, ?> patchExternalizer) {
          yield DurableMapWithKeyCatalogOverBlocks.openPatchable(
            blocksStore, RecordStorageOverBlocks.ADAPTIVE_BLOCK_SIZE_POLICY,
            keyDescriptor, valueEquality, patchExternalizer
          );
        }
        else {
          yield DurableMapWithKeyCatalogOverBlocks.open(
            blocksStore, RecordStorageOverBlocks.ADAPTIVE_BLOCK_SIZE_POLICY,
            keyDescriptor, valueEquality, valueExternalizer
          );
        }
      }
    };
    return map;
  }

  @Override
  public <K, V, P> @NotNull PatchableDurableMap<K, V, P> openMap(
    @NotNull String name,
    int dataVersion,
    @NotNull DurableMapImplementation implementation,
    @NotNull KeyDescriptorEx<K> keyDescriptor,
    @NotNull PatchableDurableMap.PatchableValueExternalizer<V, P> valueExternalizer
  ) throws IOException {
    var map = openMap(name, dataVersion, implementation, keyDescriptor, (DataExternalizerEx<V>)valueExternalizer);
    if (!(map instanceof PatchableDurableMap<?, ?, ?>)) {
      throw new IllegalStateException("The map is already open without patch support: " + name);
    }
    return (PatchableDurableMap<K, V, P>)map;
  }

  private static @NotNull DurableMapImplementation implementationFromMetadata(@NotNull StoreMetadata metadata,
                                                                              @NotNull DurableMapImplementation requested)
    throws IOException {
    if (metadata.version() == 0) {
      return requested;
    }
    return DurableMapMetadata.fromStoreMetadata(metadata).mapImplementation();
  }

  private static @NotNull UnsupportedFormatException implementationMismatch(@NotNull String name,
                                                                            @NotNull DurableMapImplementation expected,
                                                                            @NotNull DurableMapImplementation actual) {
    return new UnsupportedFormatException("map '" + name + "' implementation", expected.name(), actual.name());
  }

  @SuppressWarnings("unchecked")
  private static <V> @Nullable EqualityPolicy<? super V> equalityIfSupported(@NotNull DataExternalizerEx<V> externalizer) {
    return externalizer instanceof EqualityPolicy<?> ? (EqualityPolicy<? super V>)externalizer : null;
  }

  @Override
  public @NotNull List<String> mapNames() {
    synchronized (lock) {
      ensureNotClosed();
      return blocksDatabase.storeNames();
    }
  }

  @Override
  public void dropMap(@NotNull String name) throws IOException {
    synchronized (lock) {
      ensureNotClosed();
      var cachedMap = openedMapsByName.get(name);
      if (cachedMap != null && !cachedMap.isClosed()) {
        throw new IllegalStateException("The map is still open: " + name);
      }
      openedMapsByName.remove(name, cachedMap);

      var store = blocksDatabase.findStore(name);
      if (store != null) {
        store.drop();
      }
    }
  }

  @Override
  public boolean isDirty() {
    return blocksDatabase.isDirty();
  }

  @Override
  public void flush() throws IOException {
    blocksDatabase.flush();
  }

  @Override
  public void fsync() throws IOException {
    blocksDatabase.fsync();
  }

  @Override
  public boolean isClosed() {
    synchronized (lock) {
      return closed;
    }
  }

  @Override
  public void close() throws IOException {
    List<OpenedMap> mapsToClose;
    synchronized (lock) {
      if (closed) {
        return;
      }
      closed = true;
      mapsToClose = List.copyOf(openedMapsByName.values());
    }

    Throwable failure = null;
    try {
      housekeepingCoordinator.close();
    }
    catch (IOException | RuntimeException | Error e) {
      failure = e;
    }

    for (var openedMap : mapsToClose) {
      try {
        //a map that is still being opened is waited for, a map which failed to open has nothing to close
        var map = openedMap.mapRef.exceptionally(e -> null).join();
        if (map != null) {
          map.close();
        }
      }
      catch (IOException | RuntimeException | Error e) {
        failure = collectFailure(failure, e);
      }
    }

    try {
      blocksDatabase.close();
    }
    catch (IOException | RuntimeException | Error e) {
      failure = collectFailure(failure, e);
    }

    throwFailure(failure);
  }

  @Override
  public @NotNull DatabaseMetrics metrics(boolean snapshotMetrics) {
    return blocksDatabase.metrics(snapshotMetrics);
  }

  private static @NotNull Throwable collectFailure(@Nullable Throwable failure, @NotNull Throwable nextFailure) {
    if (failure == null) {
      return nextFailure;
    }
    failure.addSuppressed(nextFailure);
    return failure;
  }

  private static void throwFailure(@Nullable Throwable failure) throws IOException {
    if (failure instanceof IOException e) {
      throw e;
    }
    if (failure instanceof RuntimeException e) {
      throw e;
    }
    if (failure instanceof Error e) {
      throw e;
    }
  }

  @SuppressWarnings("unchecked")
  private static <K, V> @NotNull DurableMap<K, V> castMap(@NotNull DurableMap<?, ?> map) {
    return (DurableMap<K, V>)map;
  }

  /// An entry of the opened maps: the map is open, or is being opened by one thread while others wait for it.
  private static final class OpenedMap {
    private final int dataVersion;
    private final @NotNull DurableMapImplementation implementation;
    private final @NotNull CompletableFuture<DurableMap<?, ?>> mapRef = new CompletableFuture<>();

    private OpenedMap(int dataVersion, @NotNull DurableMapImplementation implementation) {
      this.dataVersion = dataVersion;
      this.implementation = implementation;
    }

    /// A map that is still being opened is not closed
    boolean isClosed() {
      return mapRef.isDone() && !mapRef.isCompletedExceptionally() && mapRef.join().isClosed();
    }

    @NotNull <K, V> DurableMap<K, V> ifCompatible(@NotNull String name,
                                                  int dataVersion,
                                                  @NotNull DurableMapImplementation implementation) throws IOException {
      //fail incompatible request early:
      if (this.dataVersion != dataVersion) {
        throw new UnsupportedFormatException("store '" + name + "'", dataVersion, this.dataVersion);
      }
      if (this.implementation != implementation) {
        throw implementationMismatch(name, implementation, this.implementation);
      }
      return castMap(waitForMapOpening());
    }

    private @NotNull DurableMap<?, ?> waitForMapOpening() throws IOException {
      try {
        return mapRef.get();
      }
      catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("Interrupted while waiting for the map to open");
      }
      catch (ExecutionException e) {
        var cause = e.getCause();
        if (cause instanceof IOException ioe) throw ioe;
        if (cause instanceof RuntimeException re) throw re;
        if (cause instanceof Error error) throw error;
        throw new IOException(cause);
      }
    }
  }

  private void ensureNotClosed() {
    if (closed) {
      throw new IllegalStateException("The database is already closed");
    }
  }

  /// Adds housekeeping registration to a block store without exposing the coordinator to the storage implementation
  static final class HousekeepingBlocksStore implements BlocksStore, HousekeeperInstaller {
    private final @NotNull BlocksStore delegate;
    private final @NotNull DatabaseHousekeepingCoordinator coordinator;

    private @Nullable HousekeepingRegistration registration;
    private boolean registrationClosed;

    HousekeepingBlocksStore(@NotNull BlocksStore delegate,
                            @NotNull DatabaseHousekeepingCoordinator coordinator) {
      this.delegate = delegate;
      this.coordinator = coordinator;
    }

    @Override
    public @NotNull AutoCloseable installHousekeeper(@NotNull Housekeeper housekeeper) {
      synchronized (this) {
        if (registration != null || registrationClosed) {
          throw new IllegalStateException("The store handle already installed a housekeeper");
        }
        registration = coordinator.register(housekeeper);
        return new AutoCloseable() {
          @Override
          public void close() {
            HousekeepingRegistration registrationToClose;
            synchronized (HousekeepingBlocksStore.this) {
              if (registrationClosed) {
                return;
              }
              registrationClosed = true;
              registrationToClose = registration;
            }
            if (registrationToClose != null) {
              registrationToClose.close();
            }
          }
        };
      }
    }

    @Override
    public int dataVersion() {
      return delegate.dataVersion();
    }

    @Override
    public @NotNull StoreMetadata storeMetadata() {
      return delegate.storeMetadata();
    }

    @Override
    public void updateStoreMetadata(@NotNull StoreMetadata storeMetadata) throws IOException {
      delegate.updateStoreMetadata(storeMetadata);
    }

    @Override
    public @NotNull List<Block> blocks() {
      return delegate.blocks();
    }

    @Override
    public @Nullable Block findBlock(int blockId) {
      return delegate.findBlock(blockId);
    }

    @Override
    public @NotNull Block allocateBlock(int role, int minimumContentLength) throws IOException {
      return delegate.allocateBlock(role, minimumContentLength);
    }

    @Override
    public boolean isDirty() {
      return delegate.isDirty();
    }

    @Override
    public void flush() throws IOException {
      delegate.flush();
    }

    @Override
    public void drop() throws IOException {
      delegate.drop();
    }

    @Override
    public String toString() {
      return "HousekeepingBlocksStore{wrapped: " + delegate + "}";
    }
  }
}