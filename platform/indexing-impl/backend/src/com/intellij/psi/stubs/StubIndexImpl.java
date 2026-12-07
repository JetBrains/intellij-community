// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.stubs;

import com.google.common.util.concurrent.Futures;
import com.intellij.openapi.application.AppUIExecutor;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.ThrottledLogger;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.tree.IFileElementType;
import com.intellij.serviceContainer.AlreadyDisposedException;
import com.intellij.util.SystemProperties;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexEx;
import com.intellij.util.indexing.FileBasedIndexExtension;
import com.intellij.util.indexing.FileBasedIndexImpl;
import com.intellij.util.indexing.FileBasedIndexInfrastructureExtension;
import com.intellij.util.indexing.FileContent;
import com.intellij.util.indexing.ID;
import com.intellij.util.indexing.IndexDataInitializer;
import com.intellij.util.indexing.IndexInfrastructure;
import com.intellij.util.indexing.IndexVersion;
import com.intellij.util.indexing.IndexVersionRegistrationSink;
import com.intellij.util.indexing.StorageException;
import com.intellij.util.indexing.UpdatableIndex;
import com.intellij.util.indexing.diagnostic.IndexStatisticGroup;
import com.intellij.util.indexing.impl.IndexStorage;
import com.intellij.util.indexing.impl.MapInputDataDiffBuilder;
import com.intellij.util.indexing.impl.storage.IndexStorageLayoutLocator;
import com.intellij.util.indexing.impl.storage.TransientFileContentIndex;
import com.intellij.util.indexing.storage.VfsAwareIndexStorageLayout;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

@ApiStatus.Internal
public final class StubIndexImpl extends StubIndexEx {
  static final Logger LOG = Logger.getInstance(StubIndexImpl.class);
  static final ThrottledLogger THROTTLED_LOG = new ThrottledLogger(LOG, 1000);

  public enum PerFileElementTypeStubChangeTrackingSource {
    Disabled,
    ChangedFilesCollector
  }

  public static final PerFileElementTypeStubChangeTrackingSource PER_FILE_ELEMENT_TYPE_STUB_CHANGE_TRACKING_SOURCE;

  static {
    int sourceId = SystemProperties.getIntProperty("stub.index.per.file.element.type.stub.change.tracking.source", 1);
    PER_FILE_ELEMENT_TYPE_STUB_CHANGE_TRACKING_SOURCE = PerFileElementTypeStubChangeTrackingSource.values()[sourceId];
  }


  private static final class AsyncState {
    private final Map<StubIndexKey<?, ?>, UpdatableIndex<?, Void, FileContent, ?>> myIndices =
      CollectionFactory.createSmallMemoryFootprintMap();
  }

  private final AtomicBoolean myForcedClean = new AtomicBoolean();
  private volatile CompletableFuture<AsyncState> myStateFuture;
  // computation that initializes StubIndexExtension's. If the IDE decides to terminate early, this future gets canceled
  private volatile Future<?> myGenesisFuture;
  private volatile AsyncState myState;
  private volatile boolean myInitialized;
  // `true` after clearState(): tells 'unloaded' apart from 'never initialized'
  private volatile boolean myUnloaded;

  private final @NotNull PerFileElementTypeStubModificationTracker myPerFileElementTypeStubModificationTracker;

  public StubIndexImpl() {
    StubIndexExtension.EP_NAME.addExtensionPointListener(new ExtensionPointListener<>() {
      @Override
      public void extensionRemoved(@NotNull StubIndexExtension<?, ?> extension, @NotNull PluginDescriptor pluginDescriptor) {
        ID.unloadId(extension.getKey());
      }
    }, null);
    myPerFileElementTypeStubModificationTracker = new PerFileElementTypeStubModificationTracker();
  }

  private AsyncState getAsyncState() {
    AsyncState state = myState; // memory barrier
    if (state == null) {
      if (myStateFuture == null && FileBasedIndex.getInstance() instanceof FileBasedIndexEx index) {
        index.waitUntilIndicesAreInitialized();
      }
      if (ProgressManager.getInstance().isInNonCancelableSection()) {
        try {
          state = Futures.getUnchecked(myStateFuture);
        }
        catch (Exception e) {
          FileBasedIndexImpl.LOG.error(e);
        }
      }
      else {
        CompletableFuture<AsyncState> future = myStateFuture;
        if (future == null) {
          if (myUnloaded) {
            throw new AlreadyDisposedException("Stub Index is already disposed");
          }
          // initializeStubIndexes() was never called => i.e. StubUpdatingIndex registration has failed
          throw new IllegalStateException("Stub Index was not initialized: StubUpdatingIndex registration has failed, see earlier errors");
        }
        state = ProgressIndicatorUtils.awaitWithCheckCanceled(future);
      }
      myState = state;
    }
    return state;
  }

  @Override
  @ApiStatus.Internal
  @TestOnly
  public void waitUntilStubIndexedInitialized() {
    try {
      getAsyncState();
    }
    catch (AlreadyDisposedException ade) {
      // it's ok, nothing to await
    }
  }

  @Override
  public void initializationFailed(@NotNull Throwable error) {
    myStateFuture = new CompletableFuture<>();
    myStateFuture.completeExceptionally(error);
  }

  @SuppressWarnings("SynchronizationOnLocalVariableOrMethodParameter")
  private static <K> void registerIndexer(@NotNull StubIndexExtension<K, ?> extension,
                                          boolean forceClean,
                                          @NotNull AsyncState state,
                                          @NotNull IndexVersionRegistrationSink registrationResultSink)
    throws IOException {
    final StubIndexKey<K, ?> indexKey = extension.getKey();
    final int version = extension.getVersion();
    FileBasedIndexExtension<K, Void> wrappedExtension = wrapStubIndexExtension(extension);
    VfsAwareIndexStorageLayout<K, Void> storageLayout =
      new StubIndexStorageLayout<>(IndexStorageLayoutLocator.getLayout(wrappedExtension));

    Path indexRootDir = IndexInfrastructure.getIndexRootDir(indexKey);
    IndexVersion.IndexVersionDiff versionDiff = forceClean
                                                ? new IndexVersion.IndexVersionDiff.InitialBuild(version)
                                                : IndexVersion.versionDiffers(indexKey, version);

    registrationResultSink.setIndexVersionDiff(indexKey, versionDiff);
    if (versionDiff != IndexVersion.IndexVersionDiff.UP_TO_DATE) {
      storageLayout.clearIndexData();
      if (Files.exists(indexRootDir) && !FileUtil.deleteWithRenaming(indexRootDir)) {
        LOG.warn("Failed to delete stub index files at " + indexRootDir);
      }
      IndexVersion.rewriteVersion(indexKey, version);

      try {
        for (FileBasedIndexInfrastructureExtension ex : FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList()) {
          ex.onStubIndexVersionChanged(indexKey);
        }
      }
      catch (Exception e) {
        LOG.error(e);
      }
    }

    for (int attempt = 0; attempt < 2; attempt++) {
      UpdatableIndex<K, Void, FileContent, ?> index = null;
      try {
        index = TransientFileContentIndex.createIndex(wrappedExtension, storageLayout);

        for (FileBasedIndexInfrastructureExtension infrastructureExtension : FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList()) {
          UpdatableIndex<K, Void, FileContent, ?> intermediateIndex = infrastructureExtension.combineIndex(wrappedExtension, index);
          if (intermediateIndex != null) {
            index = intermediateIndex;
          }
        }

        synchronized (state) {
          state.myIndices.put(indexKey, index);
        }
        break;
      }
      catch (IOException e) {
        registrationResultSink.setIndexVersionDiff(indexKey, new IndexVersion.IndexVersionDiff.CorruptedRebuild(version));
        onExceptionInstantiatingIndex(indexKey, version, e, index, storageLayout);
      }
      catch (RuntimeException e) {
        Throwable cause = FileBasedIndexEx.extractCauseToRebuildIndex(e);
        if (cause == null) {
          throw e;
        }
        onExceptionInstantiatingIndex(indexKey, version, e, index, storageLayout);
      }
    }
  }

  private static <K> void onExceptionInstantiatingIndex(@NotNull StubIndexKey<K, ?> indexKey,
                                                        int version,
                                                        @NotNull Exception e,
                                                        @Nullable UpdatableIndex<?, ?, ?, ?> index,
                                                        @NotNull VfsAwareIndexStorageLayout<?, ?> storageLayout) throws IOException {
    if (index != null) {
      try {
        index.dispose();
      }
      catch (Throwable t) {
        rethrowControlFlowException(t);
        LOG.error(t);
      }
    }
    try {
      storageLayout.clearIndexData();
    }
    catch (Throwable t) {
      rethrowControlFlowException(t);
      LOG.error(t);
    }
    for (FileBasedIndexInfrastructureExtension extension : FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList()) {
      try {
        extension.resetPersistentState(indexKey);
      }
      catch (Exception resetError) {
        rethrowControlFlowException(resetError);
        LOG.error(resetError);
      }
    }
    IndexStatisticGroup.reportIndexRebuild(indexKey, e, true);
    LOG.info(e);
    IndexVersion.rewriteVersion(indexKey, version); // todo snapshots indices
  }

  public long getIndexModificationStamp(@NotNull StubIndexKey<?, ?> indexId, @NotNull Project project) {
    UpdatableIndex<?, Void, FileContent, ?> index = getAsyncState().myIndices.get(indexId);
    if (index != null) {
      FileBasedIndex.getInstance().ensureUpToDate(StubUpdatingIndex.INDEX_ID, project, GlobalSearchScope.allScope(project));
      return index.getModificationStamp();
    }
    return -1;
  }

  /**
   * @implNote obtaining modification stamps might be expensive due to execution of StubIndex update on each invocation
   */
  @ApiStatus.Experimental
  public @NotNull ModificationTracker getIndexModificationTracker(@NotNull StubIndexKey<?, ?> indexId, @NotNull Project project) {
    return () -> getIndexModificationStamp(indexId, project);
  }

  public void flush() throws StorageException {
    if (!myInitialized) {
      return;
    }
    for (UpdatableIndex<?, Void, FileContent, ?> index : getAsyncState().myIndices.values()) {
      index.flush();
    }
  }

  @ApiStatus.Internal
  @Override
  @SuppressWarnings("unchecked")
  protected <Key> UpdatableIndex<Key, Void, FileContent, ?> getIndex(@NotNull StubIndexKey<Key, ?> indexKey) {
    return (UpdatableIndex<Key, Void, FileContent, ?>)getAsyncState().myIndices.get(indexKey);
  }

  @Override
  public void forceRebuild(@NotNull Throwable e) {
    FileBasedIndex.getInstance().requestRebuild(StubUpdatingIndex.INDEX_ID, e);
  }

  @Override
  @ApiStatus.Internal
  public void initializeStubIndexes(boolean isStubUpdatingIndexUpToDate) {
    assert !myInitialized;

    myUnloaded = false;
    myPerFileElementTypeStubModificationTracker.undispose();

    // might be called on the same thread twice if initialization has been failed
    if (myStateFuture == null) {
      // ensure that FileBasedIndex task "FileIndexDataInitialization" submitted first
      FileBasedIndex.getInstance();

      myStateFuture = new CompletableFuture<>();
      myGenesisFuture = IndexDataInitializer.submitGenesisTask(new StubIndexInitialization(isStubUpdatingIndexUpToDate));
    }
  }

  public void dispose() {
    try {
      myPerFileElementTypeStubModificationTracker.dispose();
      Collection<UpdatableIndex<?, Void, FileContent, ?>> values = getAsyncState().myIndices.values();
      Future<?> genesisFuture = myGenesisFuture;
      if (genesisFuture != null) {
        genesisFuture.cancel(false);
      }
      IndexDataInitializer.runParallelTasks(ContainerUtil.map(values, index -> (ThrowableRunnable<Throwable>)() -> {
        try {
          index.dispose();
        }
        catch (Exception e) {
          LOG.error(e);
        }
      }), false);
    }
    finally {
      clearState();
    }
  }

  @Override
  protected void clearState() {
    super.clearState();
    myStateFuture = null;
    myState = null;
    myInitialized = false;
    myUnloaded = true;
    LOG.info("StubIndexExtension-s were unloaded");
  }

  @Override
  @ApiStatus.Internal
  public void setDataBufferingEnabled(final boolean enabled) {
    AsyncState state = ProgressManager.getInstance().computeInNonCancelableSection(this::getAsyncState);
    for (UpdatableIndex<?, ?, ?, ?> index : state.myIndices.values()) {
      index.setBufferingEnabled(enabled);
    }
  }

  @Override
  public void cleanupMemoryStorage() {
    //'eventually consistent'
    for (UpdatableIndex<?, ?, ?, ?> index : getAsyncState().myIndices.values()) {
      index.cleanupMemoryStorage();
    }
  }

  void clearAllIndices() {
    if (!myInitialized) {
      myForcedClean.set(true);
      return;
    }
    for (UpdatableIndex<?, ?, ?, ?> index : getAsyncState().myIndices.values()) {
      try {
        index.clear();
      }
      catch (StorageException e) {
        LOG.error(e);
        throw new RuntimeException(e);
      }
    }
  }

  @SuppressWarnings("unchecked")
  <K> void removeTransientDataForFile(@NotNull StubIndexKey<K, ?> key, int inputId, Map<K, StubIdList> keys) {
    UpdatableIndex<Object, Void, FileContent, ?> index = (UpdatableIndex)getIndex(key);
    index.removeTransientDataForKeys(inputId, new MapInputDataDiffBuilder(inputId, keys));
  }

  @Override
  public @NotNull Logger getLogger() {
    return LOG;
  }

  private static final class StubIndexStorageLayout<K> implements VfsAwareIndexStorageLayout<K, Void> {
    private final VfsAwareIndexStorageLayout<K, Void> delegate;

    private StubIndexStorageLayout(@NotNull VfsAwareIndexStorageLayout<K, Void> delegate) {
      this.delegate = delegate;
    }

    @Override
    public @NotNull IndexStorage<K, Void> openIndexStorage() throws IOException {
      return delegate.openIndexStorage();
    }

    @Override
    public void clearIndexData() {
      delegate.clearIndexData();
    }
  }

  private final class StubIndexInitialization extends IndexDataInitializer<AsyncState> {
    private final boolean myStubUpdatingIndexUpToDate;
    private final AsyncState state = new AsyncState();
    private final IndexVersionRegistrationSink indicesRegistrationSink = new IndexVersionRegistrationSink();

    StubIndexInitialization(boolean isStubUpdatingIndexUpToDate) {
      super("stub index");
      myStubUpdatingIndexUpToDate = isStubUpdatingIndexUpToDate;
    }

    @Override
    protected @NotNull AsyncState finish() {
      indicesRegistrationSink.logChangedAndFullyBuiltIndices(LOG, "Following stub indices will be updated:",
                                                             "Following stub indices will be built:");

      if (indicesRegistrationSink.hasChangedIndexes() || myStubUpdatingIndexUpToDate && indicesRegistrationSink.hasNewIndexes()) {
        final Throwable e = new Throwable(indicesRegistrationSink.changedIndices());
        // avoid direct forceRebuild as it produces dependency cycle (IDEA-105485)
        AppUIExecutor.onWriteThread(ModalityState.nonModal()).later().submit(() -> forceRebuild(e));
      }

      myInitialized = true;
      myStateFuture.complete(state);
      return state;
    }

    @Override
    protected @NotNull Collection<ThrowableRunnable<?>> prepareTasks() {
      Iterator<StubIndexExtension<?, ?>> extensionsIterator;
      if (IndexInfrastructure.hasIndices()) {
        extensionsIterator = StubIndexExtension.EP_NAME.getIterable().iterator();
      }
      else {
        extensionsIterator = Collections.emptyIterator();
      }

      boolean forceClean = myForcedClean.getAndSet(false);
      List<ThrowableRunnable<?>> tasks = new ArrayList<>();
      while (extensionsIterator.hasNext()) {
        ProgressManager.checkCanceled();
        StubIndexExtension<?, ?> extension = extensionsIterator.next();
        if (extension == null) {
          break;
        }
        // initialize stub index keys
        extension.getKey();

        tasks.add(() -> registerIndexer(extension, forceClean, state, indicesRegistrationSink));
      }
      return tasks;
    }

    @Override
    protected @NotNull String getInitializationFinishedMessage(AsyncState initializationResult) {
      return "Initialized stub indexes: " + initializationResult.myIndices.keySet() + ".";
    }
  }

  @Override
  public @NotNull ModificationTracker getPerFileElementTypeModificationTracker(@NotNull IFileElementType fileElementType) {
    return () -> {
      if (PER_FILE_ELEMENT_TYPE_STUB_CHANGE_TRACKING_SOURCE == PerFileElementTypeStubChangeTrackingSource.ChangedFilesCollector) {
        if (StubTreeBuilder.isBuildingStub()) {
          THROTTLED_LOG.error(
            "Stub building must not rely on data from indexes because it introduces circular dependency indexes -> stub building -> resolve -> indexes. " +
                    "File element type: "+ fileElementType);
        }
        ReadAction.runBlocking(() -> {
          if (FileBasedIndex.getInstance() instanceof FileBasedIndexImpl index) {
            index.getChangedFilesCollector().processFilesToUpdateInReadAction();
          }
        });
      }
      return myPerFileElementTypeStubModificationTracker.getModificationStamp(fileElementType);
    };
  }

  @Override
  public @NotNull ModificationTracker getStubIndexModificationTracker(@NotNull Project project) {
    return () -> {
      FileBasedIndex fileBasedIndex = FileBasedIndex.getInstanceIfDefined();
      return fileBasedIndex == null ? 0 : fileBasedIndex.getIndexModificationStamp(StubUpdatingIndex.INDEX_ID, project);
    };
  }

  @Override
  public @NotNull FileUpdateProcessor getPerFileElementTypeModificationTrackerUpdateProcessor() {
    return myPerFileElementTypeStubModificationTracker;
  }
}
