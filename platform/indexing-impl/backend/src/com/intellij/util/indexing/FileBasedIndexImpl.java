// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing;

import com.google.common.collect.Iterators;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.ide.AppLifecycleListener;
import com.intellij.ide.startup.ServiceNotReadyException;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.ThrottledLogger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.impl.EditorHighlighterCache;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.fileTypes.ex.FileTypeManagerEx;
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.util.PingProgress;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.DumbServiceImpl;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.NoAccessDuringPsiEvents;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectCoreUtil;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.project.UnindexedFilesScannerExecutor;
import com.intellij.openapi.roots.ContentIterator;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NotNullLazyValue;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ShutDownTracker;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.text.Strings;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileFilter;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.newvfs.AsyncEventSupport;
import com.intellij.openapi.vfs.newvfs.ManagingFS;
import com.intellij.openapi.vfs.newvfs.NewVirtualFile;
import com.intellij.openapi.vfs.newvfs.persistent.FSRecords;
import com.intellij.platform.diagnostic.telemetry.TelemetryManager;
import com.intellij.psi.PsiBinaryFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.impl.PsiDocumentTransactionListener;
import com.intellij.psi.impl.cache.impl.id.PlatformIdTableBuilding;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.search.DelegatingGlobalSearchScope;
import com.intellij.psi.search.FileTypeIndex;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.impl.VirtualFileEnumeration;
import com.intellij.psi.stubs.SerializedStubTree;
import com.intellij.psi.stubs.StubTreeBuilder;
import com.intellij.psi.stubs.StubUpdatingIndex;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.reference.SoftReference;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.FlushingDaemon;
import com.intellij.util.ObjectUtils;
import com.intellij.util.Processor;
import com.intellij.util.SlowOperations;
import com.intellij.util.SmartFMap;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.FactoryMap;
import com.intellij.util.containers.SmartHashSet;
import com.intellij.util.gist.GistManager;
import com.intellij.util.indexing.FileIndexingResult.ApplicationMode;
import com.intellij.util.indexing.contentQueue.CachedFileContent;
import com.intellij.util.indexing.contentQueue.dev.IndexWriter;
import com.intellij.util.indexing.dependencies.FileIndexingStamp;
import com.intellij.util.indexing.dependencies.IndexingRequestToken;
import com.intellij.util.indexing.dependencies.IsFileChangedResult;
import com.intellij.util.indexing.dependencies.ProjectIndexingDependenciesService;
import com.intellij.util.indexing.diagnostic.BrokenIndexingDiagnostics;
import com.intellij.util.indexing.diagnostic.IndexStatisticGroup;
import com.intellij.util.indexing.diagnostic.StorageDiagnosticData;
import com.intellij.util.indexing.events.ChangedFilesCollector;
import com.intellij.util.indexing.events.DirtyFiles;
import com.intellij.util.indexing.events.FileIndexingRequest;
import com.intellij.util.indexing.events.FilesToUpdateCollector;
import com.intellij.util.indexing.events.IndexingEventsLogger;
import com.intellij.util.indexing.events.ProjectDirtyFiles;
import com.intellij.util.indexing.impl.MapReduceIndexMappingException;
import com.intellij.util.indexing.impl.storage.IndexStorageLayoutLocator;
import com.intellij.util.indexing.impl.storage.TransientFileContentIndex;
import com.intellij.util.indexing.projectFilter.IncrementalProjectIndexableFilesFilterHolder;
import com.intellij.util.indexing.projectFilter.ProjectIndexableFilesFilterHolder;
import com.intellij.util.indexing.storage.FileBasedIndexLayoutProvider;
import com.intellij.util.indexing.storage.VfsAwareIndexStorageLayout;
import com.intellij.util.indexing.storage.sharding.ShardableIndexExtension;
import com.intellij.util.io.ClosedStorageException;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.IOUtil;
import com.intellij.util.io.storage.HeavyProcessLatch;
import com.intellij.util.messages.MessageBus;
import com.intellij.util.messages.SimpleMessageBusConnection;
import io.opentelemetry.api.metrics.BatchCallback;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import kotlin.Unit;
import kotlinx.coroutines.CoroutineScope;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.concurrency.ConcurrentCollectionFactory.createConcurrentSet;
import static com.intellij.platform.diagnostic.telemetry.PlatformScopesKt.Indexes;
import static com.intellij.util.SystemProperties.getBooleanProperty;
import static com.intellij.util.containers.ContainerUtil.createLockFreeCopyOnWriteList;
import static com.intellij.util.indexing.FileBasedIndexDataInitialization.readAllProjectDirtyFilesQueues;
import static com.intellij.util.indexing.IndexingFlag.cleanProcessingFlag;
import static com.intellij.util.indexing.IndexingFlag.cleanupProcessedFlag;
import static com.intellij.util.indexing.StaleIndexesChecker.shouldCheckStaleIndexesOnStartup;
import static java.util.Collections.emptySet;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

@Internal
public final class FileBasedIndexImpl extends FileBasedIndexEx {
  private static final ThreadLocal<VirtualFile> ourIndexedFile = new ThreadLocal<>();
  private static final ThreadLocal<IndexWritingFile> ourWritingIndexFile = new ThreadLocal<>();
  private static final boolean FORBID_LOOKUP_IN_NON_CANCELLABLE_SECTIONS =
    getBooleanProperty("forbid.index.lookup.in.non.cancellable.section", false);

  @Internal
  public static final Logger LOG = Logger.getInstance(FileBasedIndexImpl.class);
  private static final ThrottledLogger THROTTLED_LOG = new ThrottledLogger(LOG, 1000);
  private static final ThrottledLogger THROTTLED_LOG_FAST = new ThrottledLogger(LOG, 10 /*ms*/);

  /** How often, on average, flush each index to the disk */
  private static final long FLUSHING_PERIOD_MS = SECONDS.toMillis(FlushingDaemon.FLUSHING_PERIOD_IN_SECONDS);

  //@formatter:off
  /** If true: process only requests after the project cursor. If false: use the cursor only to skip an unchanged queue. */
  @VisibleForTesting
  public static final boolean USE_REQUEST_VERSION_TO_SKIP_REPEATING_UPDATES = getBooleanProperty("FileBasedIndexImpl.USE_REQUEST_VERSION_TO_SKIP_REPEATING_UPDATES", true);
  /** If true: periodically clean pending updates: drop from pending the updates that are visited by _all_ currently opened projects */
  @VisibleForTesting
  public static final boolean CLEAN_REQUESTS_VISITED_BY_ALL_PROJECTS = getBooleanProperty("FileBasedIndexImpl.CLEAN_REQUESTS_VISITED_BY_ALL_PROJECTS", true);
  //@formatter:on

  final CoroutineScope coroutineScope;


  private volatile RegisteredIndexes myRegisteredIndexes;
  private volatile @Nullable String myShutdownReason;
  private volatile long vfsCreationStamp;

  private final PerIndexDocumentVersionMap myLastIndexedDocStamps = new PerIndexDocumentVersionMap();

  private final ProjectIndexableFilesFilterHolder myIndexableFilesFilterHolder;

  // findExtensionOrFail is thread safe
  private final NotNullLazyValue<ChangedFilesCollector> myChangedFilesCollector = NotNullLazyValue.createValue(
    () -> AsyncEventSupport.EP_NAME_BACKGROUNDABLE.findExtensionOrFail(ChangedFilesCollector.class)
  );
  private final FilesToUpdateCollector myFilesToUpdateCollector = new FilesToUpdateCollector(CLEAN_REQUESTS_VISITED_BY_ALL_PROJECTS);
  private volatile @Nullable BiConsumer<@Nullable Project, @NotNull List<FileIndexingRequest>> myForceUpdateTestHook;

  private final List<Pair<IndexableFileSet, Project>> myIndexableSets = createLockFreeCopyOnWriteList();

  private final SimpleMessageBusConnection myConnection;
  private final FileDocumentManager myFileDocumentManager;

  private final Set<ID<?, ?>> myUpToDateIndicesForUnsavedOrTransactedDocuments = createConcurrentSet();
  private volatile SmartFMap<Document, PsiFile> myTransactionMap = SmartFMap.emptyMap();

  final boolean myIsUnitTestMode;
  private final @Nullable IndexingRequestsToOTelMetricsReporter myIndexingRequestsToOTelMetricsReporter;

  private @Nullable Runnable myShutDownTask;
  private @Nullable AutoCloseable myFlushingTask;

  private final AtomicInteger myLocalModCount = new AtomicInteger();
  private final IntSet myStaleIds = new IntOpenHashSet();
  /// This [DirtyFiles] container tracks 'leftover' dirty `fileId`:
  /// - the project dirty files left unprocessed from the last session (temporary: until they're scanned and re-inserted
  ///   into the indexing pipeline)
  /// - orphan (no owning project among opened projects)
  /// - rejected by the indexing (e.g., because of errors)
  /// I.e., those are the `fileId` that are not (yet) in any specific phase of the indexing pipeline.
  private final DirtyFiles myDirtyFiles = new DirtyFiles();
  private final ConcurrentMap<Project, Ref<Long>> myLastSeenIndexesInOrphanQueue = new ConcurrentHashMap<>();


  //TODO RC: this lock is used _only in SingleValueApplier/Remover to update unindexedStateForFile()
  final Lock myReadLock;
  public final Lock writeLock;

  private IndexConfiguration getState() {
    final RegisteredIndexes registeredIndexes = myRegisteredIndexes;
    if (registeredIndexes == null) {
      throw new ServiceNotReadyException();
    }
    return registeredIndexes.getConfigurationState();
  }

  void dropRegisteredIndexes() {
    LOG.assertTrue(myFlushingTask == null);
    LOG.assertTrue(myUpToDateIndicesForUnsavedOrTransactedDocuments.isEmpty());
    LOG.assertTrue(myTransactionMap.isEmpty());
    LOG.info("Dropping registered indexes");

    myRegisteredIndexes = null;
  }

  @Internal
  public FileBasedIndexImpl(@NotNull CoroutineScope coroutineScope) {
    LOG.info("Indexing requests optimizations: " +
             "skip already visited pending requests by version=" + USE_REQUEST_VERSION_TO_SKIP_REPEATING_UPDATES +
             ", periodically drop pending requests visited by all opened projects=" + CLEAN_REQUESTS_VISITED_BY_ALL_PROJECTS);

    this.coroutineScope = coroutineScope;
    //TODO RC: better hold a reference to the RRWLock in a field
    ReadWriteLock lock = new ReentrantReadWriteLock();
    myReadLock = lock.readLock();
    writeLock = lock.writeLock();

    // we preload this service, as it may be attempted to initialize latre
    FileTypeManager.getInstance();

    myFileDocumentManager = FileDocumentManager.getInstance();
    myIsUnitTestMode = ApplicationManager.getApplication().isUnitTestMode();
    myIndexingRequestsToOTelMetricsReporter = myIsUnitTestMode
                                               ? null
                                               : new IndexingRequestsToOTelMetricsReporter(myFilesToUpdateCollector);

    MessageBus messageBus = ApplicationManager.getApplication().getMessageBus();
    SimpleMessageBusConnection connection = messageBus.simpleConnect();

    connection.subscribe(PsiDocumentTransactionListener.TOPIC, new PsiDocumentTransactionListener() {
      @Override
      public void transactionStarted(@NotNull Document doc, @NotNull PsiFile psiFile) {
        myTransactionMap = myTransactionMap.plus(doc, psiFile);
        clearUpToDateIndexesForUnsavedOrTransactedDocs();
      }

      @Override
      public void transactionCompleted(@NotNull Document doc, @NotNull PsiFile psiFile) {
        myTransactionMap = myTransactionMap.minus(doc);
      }
    });

    connection.subscribe(FileTypeManager.TOPIC, new FileBasedIndexFileTypeListener());

    connection.subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void fileContentReloaded(@NotNull VirtualFile file, @NotNull Document document) {
        cleanupMemoryStorage(true);
      }

      @Override
      public void unsavedDocumentsDropped() {
        cleanupMemoryStorage(false);
      }
    });

    connection.subscribe(AppLifecycleListener.TOPIC, new AppLifecycleListener() {
      @Override
      public void appWillBeClosed(boolean isRestart) {
        if (myRegisteredIndexes != null && !myRegisteredIndexes.areIndexesReady()) {
          WriteIntentReadAction.run(() -> {
            new Task.Modal(null, IndexingBundle.message("indexes.preparing.to.shutdown.message"), false) {
              @Override
              public void run(@NotNull ProgressIndicator indicator) {
                myRegisteredIndexes.waitUntilAllIndicesAreInitialized();
              }
            }.queue();
          });
        }
      }
    });

    myConnection = connection;

    FileBasedIndexExtension.EXTENSION_POINT_NAME.addExtensionPointListener(new ExtensionPointListener<>() {
      @Override
      public void extensionRemoved(@NotNull FileBasedIndexExtension<?, ?> extension, @NotNull PluginDescriptor pluginDescriptor) {
        ID.unloadId(extension.getName());
      }
    }, null);

    myIndexableFilesFilterHolder = new IncrementalProjectIndexableFilesFilterHolder();

    if (!ApplicationManager.getApplication().isUnitTestMode()) {
      StorageDiagnosticData.startPeriodicDumping();
    }
  }

  void scheduleFullIndexesRescan(@NotNull String reason) {
    cleanupProcessedFlag(reason);
    scheduleIndexRescanningForAllProjects(reason);
  }

  @VisibleForTesting
  public void doClearIndices(@NotNull Predicate<? super ID<?, ?>> filter) {
    try {
      waitUntilIndicesAreInitialized();
    }
    catch (@SuppressWarnings("IncorrectCancellationExceptionHandling") ProcessCanceledException e) {
      // will be rebuilt on re-scan
      return;
    }
    IndexingStamp.flushCaches();

    List<ID<?, ?>> clearedIndexes = new ArrayList<>();
    List<ID<?, ?>> survivedIndexes = new ArrayList<>();
    for (ID<?, ?> indexId : getState().getIndexIDs()) {
      if (filter.test(indexId)) {
        try {
          clearIndex(indexId);
        }
        catch (StorageException e) {
          LOG.info(e);
        }
        catch (Exception e) {
          LOG.error(e);
        }
        clearedIndexes.add(indexId);
      }
      else {
        survivedIndexes.add(indexId);
      }
    }

    LOG.info("indexes cleared: " + clearedIndexes.stream().map(IndexId::getName).collect(Collectors.joining(", ")) + "\n" +
             "survived indexes: " + survivedIndexes.stream().map(IndexId::getName).collect(Collectors.joining(", ")));
  }

  @Override
  public void registerProjectFileSets(@NotNull Project project) {
    registerIndexableSet(new IndexableFileSet() {
      @Override
      public boolean isInSet(@NotNull VirtualFile file) {
        return IndexingIteratorsProvider.getInstance(project).shouldBeIndexed(file);
      }
    }, project);
  }

  @Override
  public void onProjectClosing(@NotNull Project project) {
    myIndexableSets.removeIf(p -> p.second.equals(project));

    Ref<Long> lastSeenIndex = myLastSeenIndexesInOrphanQueue.remove(project);
    persistDirtyFiles(project, lastSeenIndex.isNull() ? 0 : lastSeenIndex.get());

    myFilesToUpdateCollector.unregisterProject(project);
    getChangedFilesCollector().getDirtyFiles().removeProject(project);
    myDirtyFiles.removeProject(project);

    myIndexableFilesFilterHolder.onProjectClosing(project, vfsCreationStamp);
  }

  /**
   * Method is used only to _estimate_ size/number of files to be (re)indexed -- to decide to enter dumbMode or not
   *
   * @return false if stopped early (i.e. processor returns false at some point), true if scanned until the end
   */
  boolean processChangedFiles(@NotNull Project project, @NotNull Processor<? super VirtualFile> processor) {
    // can be performance critical, better to use cycle instead of streams
    // avoid missing files when events are processed concurrently
    Iterator<FileIndexingRequest> iterator = Iterators.concat(
      ContainerUtil.mapIterator(getChangedFilesCollector().getEventMerger().getChangedFiles(), FileIndexingRequest::updateRequest),
      myFilesToUpdateCollector.getFilesToUpdateAsIterator()
    );

    HashSet<FileIndexingRequest> checkedFiles = new HashSet<>();
    Predicate<FileIndexingRequest> filterPredicate = filesToBeIndexedForProjectCondition(project);

    while (iterator.hasNext()) {
      FileIndexingRequest indexingRequest = iterator.next();
      if (filterPredicate.test(indexingRequest) && !checkedFiles.contains(indexingRequest)) {
        checkedFiles.add(indexingRequest);
        if (!processor.process(indexingRequest.getFile())) return false;
      }
    }

    return true;
  }

  public RegisteredIndexes getRegisteredIndexes() {
    return myRegisteredIndexes;
  }

  /** @return true when the index shutdown has started, so new index operations must stop */
  @Internal
  public boolean isShutdownStarted() {
    var registeredIndexes = myRegisteredIndexes;
    return registeredIndexes != null && registeredIndexes.isShutdownPerformed();
  }

  void setUpShutDownTask() {
    myShutDownTask = new ShutDownIndexesTask(/*byShutDownHook: */ true);
    ShutDownTracker.getInstance().registerCacheShutdownTask(myShutDownTask);
  }

  void addStaleIds(@NotNull IntSet staleIds) {
    synchronized (myStaleIds) {
      myStaleIds.addAll(staleIds);
    }
  }

  @NotNull
  DirtyFiles getDirtyFiles() {
    return myDirtyFiles;
  }

  void registerProject(@NotNull Project project, @NotNull Collection<Integer> projectDirtyFileIdsFromLastSession) {
    getChangedFilesCollector().getDirtyFiles().addProject(project);
    myFilesToUpdateCollector.registerProject(project);
    myLastSeenIndexesInOrphanQueue.put(project, new Ref<>(null));
    // don't lose these ids if the project is closed before indexes are removed
    myDirtyFiles.addProject(project).addFiles(projectDirtyFileIdsFromLastSession);
  }

  void setLastSeenIndexInOrphanQueue(@NotNull Project project, long index) {
    Ref<Long> ref = myLastSeenIndexesInOrphanQueue.get(project);
    if (ref != null) ref.set(index);
  }

  @Override
  public void requestRebuild(@NotNull ID<?, ?> indexId, @NotNull Throwable throwable) {
    IndexStatisticGroup.reportIndexRebuild(indexId, throwable, false);
    LOG.info("Requesting index rebuild for: " + indexId.getName(), throwable);
    if (FileBasedIndexScanUtil.isManuallyManaged(indexId)) {
      advanceIndexVersion(indexId);
    }
    else if (!myRegisteredIndexes.isExtensionsDataLoaded()) {
      IndexDataInitializer.submitGenesisTask(coroutineScope, () -> {
        // should be always true here since the genesis pool is sequential
        waitUntilIndicesAreInitialized();
        doRequestRebuild(indexId, throwable);
        return null;
      });
    }
    else {
      doRequestRebuild(indexId, throwable);
    }
  }

  public static boolean isProjectOrWorkspaceFile(@NotNull VirtualFile file, @Nullable FileType fileType) {
    return ProjectCoreUtil.isProjectOrWorkspaceFile(file, fileType);
  }

  @Override
  public void requestReindex(@NotNull VirtualFile file) {
    requestReindex(file, true);
  }

  @Override
  @Internal
  public void requestReindex(@NotNull VirtualFile file, boolean forceRebuild) {
    GistManager.getInstance().invalidateData(file);
    IndexingEventsLogger.tryLog("explicit_request_reindex", file);
    // todo: this is the same vfs event handling sequence that is produces after events of FileContentUtilCore.reparseFiles
    // but it is more costly than current code, see IDEA-192192
    //myChangedFilesCollector.invalidateIndicesRecursively(file, false);
    //myChangedFilesCollector.buildIndicesForFileRecursively(file, false);
    ChangedFilesCollector changedFilesCollector = getChangedFilesCollector();
    if (forceRebuild) {
      file.putUserData(IndexingDataKeys.REBUILD_REQUESTED, Boolean.TRUE);
      IndexingFlag.cleanProcessedFlagRecursively(file);
    }
    changedFilesCollector.scheduleForIndexingRecursively(file, /*onlyContent: */  true);
    if (myRegisteredIndexes.isInitialized()) {
      changedFilesCollector.ensureUpToDateAsync();
    }
  }

  @Override
  public synchronized void loadIndexes() {
    if (myRegisteredIndexes == null) {
      LOG.info("Loading indexes");

      super.loadIndexes();

      LOG.assertTrue(myRegisteredIndexes == null);
      myStorageBufferingHandler.resetState();
      myRegisteredIndexes = new RegisteredIndexes(myFileDocumentManager, this);
      myShutdownReason = null;

      // capture VFS creation time. It will be used to identify VFS epoch for dirty files queue.
      // at the moment when we write the queue, VFS might have already been disposed via shutdown hook (in the case on emergency shutdown)
      vfsCreationStamp = ManagingFS.getInstance().getCreationTimestamp();
      // the light mode defers the VFS file-by-name index until the file-based index loads
      if (FileBasedIndexExtension.USE_VFS_FOR_FILENAME_INDEX) {
        FSRecords.startFileNameIndexFill();
      }
    }
    else {
      LOG.info("Indexes are already loaded");
    }
  }

  @Override
  public void resetHints() {
    myRegisteredIndexes.resetHints();
  }

  @Override
  public void waitUntilIndicesAreInitialized() {
    if (myRegisteredIndexes == null) {
      // interrupt all calculation while plugin reload
      throw new ServiceNotReadyException();
    }
    myRegisteredIndexes.waitUntilIndicesAreInitialized();
  }

  static <K, V> IntSet registerIndexer(@NotNull FileBasedIndexExtension<K, V> extension,
                                       @NotNull IndexConfiguration state,
                                       @NotNull IndexVersionRegistrationSink versionRegistrationStatusSink,
                                       @NotNull IntSet dirtyFiles) throws Exception {
    VfsAwareIndexStorageLayout<K, V> layout;
    try {
      layout = IndexStorageLayoutLocator.getLayout(extension);
    }
    catch (Throwable e) {
      // Storage layout failures are outside the retry loop of initIndexStorage: report them the same way,
      // otherwise e.g. the stub index never learns that its initialization has failed
      if (extension instanceof CustomImplementationFileBasedIndexExtension) {
        ((CustomImplementationFileBasedIndexExtension<?, ?>)extension).handleInitializationError(e);
      }
      //noinspection InstanceofCatchParameter
      if(e instanceof CorruptedException) {
        CorruptionMarker.requestInvalidation();
      }
      throw e;
    }
    return registerIndexer(extension, layout, state, versionRegistrationStatusSink, dirtyFiles);
  }

  static <K, V> IntSet registerIndexer(@NotNull FileBasedIndexExtension<K, V> extension,
                                       @NotNull VfsAwareIndexStorageLayout<K, V> layout,
                                       @NotNull IndexConfiguration state,
                                       @NotNull IndexVersionRegistrationSink versionRegistrationStatusSink,
                                       @NotNull IntSet dirtyFiles) throws Exception {
    ID<K, V> name = extension.getName();
    int version = getIndexExtensionVersion(extension) + GlobalIndexFilter.getFiltersVersion(name);

    IndexVersion.IndexVersionDiff diff = IndexVersion.versionDiffers(name, version);
    versionRegistrationStatusSink.setIndexVersionDiff(name, diff);
    if (diff != IndexVersion.IndexVersionDiff.UP_TO_DATE) {
      layout.clearIndexData();
      deleteIndexFiles(extension);
      IndexVersion.rewriteVersion(name, version);

      try {
        for (FileBasedIndexInfrastructureExtension ex : FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList()) {
          ex.onFileBasedIndexVersionChanged(name);
        }
      }
      catch (Exception e) {
        LOG.error(e);
      }
    }

    return initIndexStorage(
      extension, layout, version, diff == IndexVersion.IndexVersionDiff.UP_TO_DATE, state, versionRegistrationStatusSink, dirtyFiles
    );
  }

  private static <K, V> void deleteIndexFiles(@NotNull FileBasedIndexExtension<K, V> extension) throws IOException {
    ID<K, V> name = extension.getName();
    var persistentIndexRootDir = IndexInfrastructure.getPersistentIndexRootDir(name);
    if (Files.exists(persistentIndexRootDir)) {
      if (!FileUtil.deleteWithRenaming(persistentIndexRootDir)) {
        LOG.warn("failed to delete persistent index files at " + persistentIndexRootDir);
      }
    }
    var indexRootDir = IndexInfrastructure.getIndexRootDir(name);
    if (Files.exists(indexRootDir)) {
      if (!FileUtil.deleteWithRenaming(indexRootDir)) {
        LOG.warn("failed to delete index files at " + indexRootDir);
      }
    }
  }

  private static <K, V> IntSet initIndexStorage(@NotNull FileBasedIndexExtension<K, V> extension,
                                                @NotNull VfsAwareIndexStorageLayout<K, V> layout,
                                                int version,
                                                boolean isUpToDate,
                                                @NotNull IndexConfiguration state,
                                                @NotNull IndexVersionRegistrationSink registrationStatusSink,
                                                @NotNull IntSet dirtyFiles) throws Exception {
    ID<K, V> indexId = extension.getName();
    InputFilter inputFilter = extension.getInputFilter();

    UpdatableIndex<K, V, FileContent, ?> index = null;

    int attemptCount = 2;
    for (int attempt = 0; attempt < attemptCount; attempt++) {
      try {
        index = createIndex(extension, layout, isUpToDate);

        for (FileBasedIndexInfrastructureExtension infrastructureExtension : FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList()) {
          UpdatableIndex<K, V, FileContent, ?> intermediateIndex = infrastructureExtension.combineIndex(extension, index);
          if (intermediateIndex != null) {
            index = intermediateIndex;
          }
        }

        state.registerIndex(indexId, index, inputFilter, version);
        break;
      }
      catch (Exception e) {
        //close the (half-)opened index first:
        if (index != null) {
          try {
            index.dispose();
          }
          catch (Throwable t) {
            LOG.error(t);
          }
        }
        try {
          layout.clearIndexData();
        }
        catch (Throwable t) {
          LOG.error(t);
        }

        for (FileBasedIndexInfrastructureExtension ext : FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList()) {
          try {
            ext.resetPersistentState(indexId);
          }
          catch (Exception extEx) {
            LOG.error(extEx);
          }
        }

        registrationStatusSink.setIndexVersionDiff(indexId, new IndexVersion.IndexVersionDiff.CorruptedRebuild(version));
        IndexVersion.rewriteVersion(indexId, version);
        isUpToDate = false;
        IndexStatisticGroup.reportIndexRebuild(indexId, e, true);

        boolean lastAttempt = (attempt == attemptCount - 1);
        if (lastAttempt) {
          state.registerIndexInitializationProblem(indexId, e);
          if (extension instanceof CustomImplementationFileBasedIndexExtension) {
            ((CustomImplementationFileBasedIndexExtension<?, ?>)extension).handleInitializationError(e);
          }
          throw e;
        }
        else if (ApplicationManager.getApplication().isUnitTestMode()) {
          LOG.error(e);
        }
        else {
          String message = "Attempt #" + attemptCount + " to initialize index has failed for " + extension.getName();
          //noinspection InstanceofCatchParameter
          if (e instanceof CorruptedException) {
            LOG.warn(message + " because storage corrupted");
          }
          else {
            LOG.warn(message, e);
          }
        }
      }
    }

    try {
      if (shouldCheckStaleIndexesOnStartup() && StubUpdatingIndex.INDEX_ID.equals(extension.getName()) && index != null) {
        return StaleIndexesChecker.checkIndexForStaleRecords(index, dirtyFiles, true);
      }
    }
    catch (Exception e) {
      LOG.error("Exception while checking for stale records", e);
    }
    return new IntOpenHashSet();
  }

  private static @NotNull <K, V> UpdatableIndex<K, V, FileContent, ?> createIndex(@NotNull FileBasedIndexExtension<K, V> extension,
                                                                                  @NotNull VfsAwareIndexStorageLayout<K, V> layout,
                                                                                  boolean isUpToDate)
    throws StorageException, IOException {
    //noinspection removal
    if (FileBasedIndexExtension.USE_VFS_FOR_FILENAME_INDEX && extension.getName() == FilenameIndex.NAME) {
      //MAYBE RC: make FilenameIndexImpl implements CustomImplementationFileBasedIndexExtension, and return special index
      //          implementation what doesn't 'index' anything, and delegates lookup to VFS?
      //          Pro: we could drop a lot of if-s (like this one) across the codebase, and gather all the code into a nice
      //          FilenameIndexOverVFS class
      //          Cons: lookup with actual indexes involves deeper stacktraces, with many supplementary calls along the way,
      //          so filename lookup may become more expensive being re-implemented that way (not sure it will be noticeable, though)
      return new EmptyIndex<>(extension);
    }
    else if (extension instanceof CustomImplementationFileBasedIndexExtension) {
      @SuppressWarnings("unchecked") UpdatableIndex<K, V, FileContent, ?> index =
        ((CustomImplementationFileBasedIndexExtension<K, V>)extension).createIndexImplementation(extension, layout, isUpToDate);
      return index;
    }
    else {
      return TransientFileContentIndex.createIndex(extension, layout);
    }
  }

  /// Preserves pending changes and orphan queue positions before maintenance clears the in-memory queues
  void persistOpenProjectsDirtyFiles() {
    for (var projects = ProjectUtil.getOpenedProjects().iterator(); projects.hasNext(); ) {
      Project project = projects.next();
      Ref<Long> lastSeenIndex = myLastSeenIndexesInOrphanQueue.get(project);
      persistDirtyFiles(project, lastSeenIndex == null || lastSeenIndex.isNull() ? 0 : lastSeenIndex.get());
    }
  }

  @TestOnly
  private void persistProjectsDirtyFiles() {
    Set<Project> projects = new HashSet<>();
    projects.addAll(getChangedFilesCollector().getDirtyFiles().getProjects());
    projects.addAll(myFilesToUpdateCollector.getDirtyFiles().getProjects());
    for (Project project : projects) {
      persistDirtyFiles(project, myLastSeenIndexesInOrphanQueue.get(project).get());
    }
  }

  private void persistDirtyFiles(@NotNull Project project, long lastSeenIndex) {
    IntSet dirtyFileIds = getAllDirtyFiles(project);
    new ProjectDirtyFilesQueue(dirtyFileIds, lastSeenIndex).store(project, vfsCreationStamp);
  }

  @Internal
  public @NotNull IntSet getAllDirtyFiles(@Nullable Project project) {
    IntSet dirtyFileIds = new IntOpenHashSet();
    dirtyFileIds.addAll(getDirtyFiles(getChangedFilesCollector().getDirtyFiles(), project));
    dirtyFileIds.addAll(getDirtyFiles(myFilesToUpdateCollector.getDirtyFiles(), project));
    dirtyFileIds.addAll(getDirtyFiles(myDirtyFiles, project));
    return dirtyFileIds;
  }

  private @NotNull Collection<Integer> getDirtyFiles(@NotNull DirtyFiles dirtyFiles, @Nullable Project project) {
    IntSet dirtyFileIds = new IntOpenHashSet();
    ProjectDirtyFiles dirtyFilesSet = dirtyFiles.getProjectDirtyFiles(project);
    if (dirtyFilesSet != null) dirtyFilesSet.addAllTo(dirtyFileIds);
    return dirtyFileIds;
  }

  void performShutdown(boolean keepConnection, @NotNull String reason) {
    myShutdownReason = keepConnection ? reason : null;
    if (myIndexingRequestsToOTelMetricsReporter != null) {
      myIndexingRequestsToOTelMetricsReporter.close();
    }
    RegisteredIndexes registeredIndexes = myRegisteredIndexes;
    if (registeredIndexes == null || !registeredIndexes.performShutdown()) {
      return; // already shut down
    }

    ProgressManager.getInstance().executeNonCancelableSection(registeredIndexes::waitUntilAllIndicesAreInitialized);
    try {
      if (myShutDownTask != null) {
        ShutDownTracker.getInstance().unregisterShutdownTask(myShutDownTask);
      }
      if (myFlushingTask != null) {
        try {
          myFlushingTask.close();
        }
        catch (Exception e) {
          LOG.error("Error cancelling flushing task", e);
        }
        myFlushingTask = null;
      }
    }
    finally {
      long ms = System.currentTimeMillis();
      LOG.info("Index dispose started");
      try {
        PersistentIndicesConfiguration.saveConfiguration();

        IntSet unprocessedOrphanDirtyFiles = new IntOpenHashSet();
        OrphanDirtyFilesQueue orphanDirtyFileIds = registeredIndexes.getOrphanDirtyFilesQueue();
        unprocessedOrphanDirtyFiles.addAll(orphanDirtyFileIds.getFileIds());

        if (myIsUnitTestMode) {
          IntSet allStaleIdsToCheck = new IntOpenHashSet();
          allStaleIdsToCheck.addAll(unprocessedOrphanDirtyFiles);
          synchronized (myStaleIds) {
            allStaleIdsToCheck.addAll(myStaleIds);
            myStaleIds.clear();
          }
          // project dirty files are still in ChangedFilesCollector in case FileBasedIndex is restarted using Tumbler (projects are not closed)
          // we need to persist queues, so we can properly re-read them here and in FileBasedIndexDataInitialization
          //noinspection TestOnlyProblems
          persistProjectsDirtyFiles();
          // some deleted files were already saved to project queues and saved to disk during project closing
          // we need to read them to avoid false-positive errors in checkIndexForStaleRecords
          readAllProjectDirtyFilesQueues(allStaleIdsToCheck);

          allStaleIdsToCheck.addAll(getAllDirtyFiles(null));

          UpdatableIndex<Integer, SerializedStubTree, FileContent, ?> index = getState().getIndex(StubUpdatingIndex.INDEX_ID);
          if (index != null) {
            try {
              StaleIndexesChecker.checkIndexForStaleRecords(index, allStaleIdsToCheck, false);
            }
            catch (Throwable t) {
              //LOG.error() throws exception in JUnit tests -- but that exception here ruins the index shutdown sequence,
              //  thus leaving indexes unusable for the next test(s) in the same JVM. Hence, lets convert it to warn:
              //  (TODO RC: this voids Diogen data collection about the issue -- but currently there is no way to have it,
              //   and not have a 100500 tests failures on a single cause)
              LOG.warn(t);
            }
          }
        }

        IntSet orphanDirtyFilesFromThisSession = getAllDirtyFiles(null);
        int maxSize = Registry.intValue("maximum.size.of.orphan.dirty.files.queue", 1000000);
        orphanDirtyFileIds.plus(orphanDirtyFilesFromThisSession).takeLast(maxSize).store(vfsCreationStamp);
        // remove events from event merger, so they don't show up after FileBasedIndex is restarted using tumbler
        getChangedFilesCollector().clear();
        myFilesToUpdateCollector.clear();
        myDirtyFiles.clear();
        vfsCreationStamp = 0;

        // TODO-ank: Should we catch and ignore CancellationException here to allow other lines to execute?
        IndexingStamp.close();
        IndexingFlag.unlockAllFiles();
        IndexingFlag.close();
        // TODO-ank: review all the remaining usages of fast file attributes (IDEA-336540)

        List<ThrowableRunnable<?>> indexDisposeTasks = new ArrayList<>();
        IndexConfiguration state = getState();
        for (ID<?, ?> indexId : state.getIndexIDs()) {
          PingProgress.interactWithEdtProgress();
          indexDisposeTasks.add(() -> {
            try {
              UpdatableIndex<?, ?, FileContent, ?> index = getIndex(indexId);
              if (!RebuildStatus.isOk(indexId)) {
                clearIndex(indexId); // if the index was scheduled for rebuild, only clean it
              }
              index.dispose();
            }
            catch (Throwable throwable) {
              LOG.info("Problem disposing " + indexId, throwable);
            }
          });
        }

        IndexDataInitializer.runParallelTasks(indexDisposeTasks, false);
        FileBasedIndexLayoutProvider.STORAGE_LAYOUT_EP_NAME.forEachExtensionSafe(bean -> {
          try {
            bean.closeLayoutProvider();
          }
          catch (IOException e) {
            LOG.error("Problem closing index storage layout provider " + bean.id, e);
          }
        });
        FileBasedIndexInfrastructureExtension.EP_NAME.getExtensionList().forEach(ex -> ex.shutdown());
        if (!keepConnection) {
          myConnection.disconnect();
        }
        //CorruptionMarker.markIndexesAsClosed();
      }
      catch (CancellationException cex) {//shouldn't happen?
        LOG.error("Index shutdown cancelled (not a good thing: some shutdown ops could be skipped!)", new RuntimeException(cex));
      }
      catch (Throwable e) {
        LOG.error("Problems during index shutdown", e);
      }
      finally {
        IndexVersion.clearCachedIndexVersions();
      }
      LOG.info("Index dispose completed in " + (System.currentTimeMillis() - ms) + "ms.");
    }
  }

  public void removeDataFromIndicesForFile(int fileId, @NotNull VirtualFile file, @NotNull String cause) {
    IndexingEventsLogger.tryLog("REMOVE", file, () -> "cause=" + cause);

    List<ID<?, ?>> states = IndexingStamp.getNontrivialFileIndexedStates(fileId);

    cleanProcessingFlag(fileId);
    if (!states.isEmpty()) {
      ProgressManager.getInstance().executeNonCancelableSection(() -> removeFileDataFromIndices(states, fileId, file));
    }
  }

  public void removeFileDataFromIndices(@NotNull Collection<? extends ID<?, ?>> indexIds, int fileId, @Nullable VirtualFile file) {
    assert ProgressManager.getInstance().isInNonCancelableSection();
    try {
      // document diff can depend on the previous value that will be removed
      removeTransientFileDataFromIndices(indexIds, fileId, file);
      cleanProcessingFlag(fileId);
      Throwable unexpectedError = null;
      for (ID<?, ?> indexId : indexIds) {
        try {
          removeSingleIndexValue(indexId, fileId);
        }
        catch (Throwable e) {
          LOG.debug(e);
          if (unexpectedError == null) {
            unexpectedError = e;
          }
        }
      }

      if (unexpectedError != null && !(isShutdownStarted() && ExceptionUtil.causedBy(unexpectedError, ClosedStorageException.class))) {
        LOG.error(unexpectedError);
      }
    }
    finally {
      IndexingStamp.flushCache(fileId);
    }
  }

  private void removeTransientFileDataFromIndices(@NotNull Collection<? extends ID<?, ?>> indices,
                                                  int inputId,
                                                  @Nullable VirtualFile file) {
    for (ID<?, ?> indexId : indices) {
      getIndex(indexId).removeTransientDataForFile(inputId);
    }

    Document document = (file == null || !file.isValid()) ? null : myFileDocumentManager.getCachedDocument(file);
    if (document != null) {
      myLastIndexedDocStamps.clearForDocument(document);
      document.putUserData(ourFileContentKey, null);
    }

    clearUpToDateIndexesForUnsavedOrTransactedDocs();
  }

  private final ThreadLocal<Boolean> myReentrancyGuard = ThreadLocal.withInitial(() -> Boolean.FALSE);

  /** @return true if some work was done (i.e., there were updates to apply to indexes), false otherwise */
  @Override
  public <K> boolean ensureUpToDate(@NotNull ID<K, ?> indexId,
                                    @Nullable Project project,
                                    @Nullable GlobalSearchScope scope,
                                    @Nullable VirtualFile restrictedFile) {
    String shutdownReason = myShutdownReason;
    if (shutdownReason != null) {
      LOG.info("FileBasedIndex is currently shutdown because: " + shutdownReason);
      return false;
    }
    if (FORBID_LOOKUP_IN_NON_CANCELLABLE_SECTIONS && ProgressManager.getInstance().isInNonCancelableSection()) {
      LOG.error("Indexes should not be accessed in non-cancellable section");
    }
    if (StubTreeBuilder.isBuildingStub()) {
      THROTTLED_LOG.error(
        "Stub building must not rely on data from indexes because it introduces circular dependency indexes -> stub building -> resolve -> indexes.");
    }

    ProgressManager.checkCanceled();
    SlowOperations.assertSlowOperationsAreAllowed();
    getChangedFilesCollector().ensureUpToDate();
    ApplicationManager.getApplication().assertReadAccessAllowed();
    NoAccessDuringPsiEvents.checkCallContext(indexId);

    if (!needsFileContentLoading(indexId)) {
      return true; //indexed eagerly in foreground while building an unindexed file list
    }
    if (scope == GlobalSearchScope.EMPTY_SCOPE ||
        scope instanceof DelegatingGlobalSearchScope && ((DelegatingGlobalSearchScope)scope).unwrap() == GlobalSearchScope.EMPTY_SCOPE) {
      return false;
    }
    if (project == null) {
      LOG.warn("Please provide a GlobalSearchScope with specified project. Otherwise it might lead to performance problems!",
               new Exception());
    }
    if (project != null && project.isDefault()) {
      LOG.error("FileBasedIndex should not receive default project");
    }
    if (FileBasedIndexScanUtil.isManuallyManaged(indexId)) {
      return true;
    }
    if (ActionUtil.isDumbMode(project) && getCurrentDumbModeAccessType_NoDumbChecks() == null) {
      handleDumbMode(project);
    }

    if (myReentrancyGuard.get().booleanValue()) {
      //assert false : "ensureUpToDate() is not reentrant!";
      return true;
    }
    myReentrancyGuard.set(Boolean.TRUE);

    try {
      if (IndexUpToDateCheckIn.isUpToDateCheckEnabled()) {
        try {
          if (!RebuildStatus.isOk(indexId)) {
            if (getCurrentDumbModeAccessType_NoDumbChecks() == null) {
              throw new ServiceNotReadyException("index " + indexId + " has status " + RebuildStatus.getStatus(indexId));
            }
            return false;
          }

          // Make sure that condition for forceUpdate is not more restrictive than condition for indexUnsavedDocuments,
          // because indexUnsavedDocuments builds a diff of in-memory/on-the-disc state.
          // Also make sure that if forceUpdate is invoked, it is invoked before indexUnsavedDocuments

          //TODO RC: why we use projectScope here, ignoring scope parameter altogether?
          GlobalSearchScope projectScope = project == null ? null : GlobalSearchScope.everythingScope(project);
          IdFilter projectIndexableFilesFilter = projectIndexableFiles(project);

          ProjectFilesCondition projectFilterCondition = new ProjectFilesCondition(
            projectIndexableFilesFilter,
            // TODO: index changed documents from other projects too for performance reasons: changed documents will break
            //  fast check (myUpToDateIndicesForUnsavedOrTransactedDocuments) in indexUnsavedDocument
            /*scope: */ projectScope,
            restrictedFile
          );
          if (!ActionUtil.isDumbMode(project) || getCurrentDumbModeAccessType_NoDumbChecks() == null) {
            //RC: if (restrictedFile!=null) we can't advance the project cursor, because we do not process _all_ the new
            //    updates, but only those with (restrictedFile), hence after that processing statement
            //    'all updates up to the snapshot boundary have been processed' is not true.
            //RC: Why can't we just abandon (restrictedFile) filtering altogether, and always apply all the updates available (if any)?
            //    We could, but turns out it opens the Pandora box: we have some deadlocks hidden inside Stubs building (which happens
            //    during indexing by Stubs index), and these deadlocks are unreachable when (restrictedFile) branch is in place -- but
            //    they become reachable if the (restrictedFile) branch is dropped. So we stuck with (restrictedFile) for now.
            forceUpdate(
              project,
              /* advanceProjectCursorIf: */ (restrictedFile == null),
              projectFilterCondition
            );
          }

          indexUnsavedDocuments(indexId, project, projectFilterCondition, restrictedFile);
        }
        catch (RuntimeException e) {
          Throwable cause = e.getCause();
          if (cause instanceof StorageException || cause instanceof IOException) {
            requestRebuild(indexId, e);
          }
          else {
            throw e;
          }
        }
      }
    }
    finally {
      myReentrancyGuard.set(Boolean.FALSE);
    }
    return true;
  }

  @Override
  public <K> boolean processAllKeys(@NotNull ID<K, ?> indexId,
                                    @NotNull Processor<? super K> processor,
                                    @NotNull GlobalSearchScope scope,
                                    @Nullable IdFilter idFilter) {
    Boolean scanResult = FileBasedIndexScanUtil.processAllKeys(indexId, processor, scope, idFilter);
    if (scanResult != null) return scanResult;
    return super.processAllKeys(indexId, processor, scope, idFilter);
  }

  private static void handleDumbMode(@Nullable Project project) throws IndexNotReadyException {
    ProgressManager.checkCanceled();
    throw IndexNotReadyException.create(project == null ? null : DumbService.getInstance(project).getDumbModeStartTrace());
  }


  @Override
  @TestOnly
  public void cleanupForNextTest() {
    getChangedFilesCollector().ensureUpToDate();

    myTransactionMap = SmartFMap.emptyMap();
    for (ID<?, ?> indexId : getState().getIndexIDs()) {
      UpdatableIndex<?, ?, FileContent, ?> index = getIndex(indexId);
      index.cleanupForNextTest();
    }
  }

  @Override
  @TestOnly
  public void waitForVfsEventsExecuted(long timeout, @NotNull TimeUnit unit, @NotNull Runnable dispatchAllInvocationEvents) {
    getChangedFilesCollector().waitForVfsEventsExecuted(timeout, unit, () -> {
      dispatchAllInvocationEvents.run();
      return Unit.INSTANCE;
    });
  }

  @Internal
  public ChangedFilesCollector getChangedFilesCollector() {
    return myChangedFilesCollector.getValue();
  }

  void ensureStaleIdsDeleted() {
    synchronized (myStaleIds) {
      if (myStaleIds.isEmpty()) return;
      try {
        StaleIndexesChecker.clearStaleIndexes(myStaleIds);
      }
      catch (Exception e) {
        LOG.error(e);
      }
      finally {
        myStaleIds.clear();
      }
    }
  }

  void ensureDirtyFileIndexesDeleted(@NotNull Collection<Integer> dirtyFiles) {
    if (dirtyFiles.isEmpty()) return;
    RegisteredIndexes registeredIndexes = myRegisteredIndexes;
    if (registeredIndexes == null) throw new CancellationException("The file-based index is shut down");
    Collection<ID<?, ?>> indexIDs = registeredIndexes.getState().getIndexIDs();
    for (int fileId : dirtyFiles) {
      ProgressManager.checkCanceled();
      // The tumbler and the JVM shutdown hook shut down the index, but they do not cancel the job of the caller.
      if (registeredIndexes.isShutdownPerformed()) throw new CancellationException("The file-based index is shut down");
      ProgressManager.getInstance().executeNonCancelableSection(() -> removeFileDataFromIndices(indexIDs, fileId, null));
    }
  }

  @Override
  public @Nullable IdFilter projectIndexableFiles(@Nullable Project project) {
    if (project == null || project.isDefault()) return null;
    return myIndexableFilesFilterHolder.getProjectIndexableFiles(project);
  }

  public @NotNull ProjectIndexableFilesFilterHolder getIndexableFilesFilterHolder() {
    return myIndexableFilesFilterHolder;
  }

  private static void scheduleIndexRescanningForAllProjects(@NotNull String reason) {
    for (Iterator<@NotNull Project> it = ProjectUtil.getOpenedProjects().iterator(); it.hasNext(); ) {
      Project project = it.next();
      if (!project.isDisposed()) {
        new UnindexedFilesScanner(project, reason).queue();
      }
    }
  }

  void clearIndicesIfNecessary() {
    waitUntilIndicesAreInitialized();
    for (ID<?, ?> indexId : getState().getIndexIDs()) {
      try {
        RebuildStatus.clearIndexIfNecessary(indexId, () -> clearIndex(indexId));
      }
      catch (StorageException e) {
        LOG.error(e);
        requestRebuild(indexId, e);
      }
    }
  }

  void clearIndex(@NotNull ID<?, ?> indexId) throws StorageException {
    if (IOUtil.isSharedCachesEnabled()) {
      IOUtil.OVERRIDE_BYTE_BUFFERS_USE_NATIVE_BYTE_ORDER_PROP.set(false);
    }
    try {
      advanceIndexVersion(indexId);
      getIndex(indexId).clear();
      myLastIndexedDocStamps.clearForIndex(indexId);
      myUpToDateIndicesForUnsavedOrTransactedDocuments.remove(indexId);
    }
    finally {
      IOUtil.OVERRIDE_BYTE_BUFFERS_USE_NATIVE_BYTE_ORDER_PROP.remove();
    }
  }

  private void advanceIndexVersion(ID<?, ?> indexId) {
    try {
      IndexVersion.rewriteVersion(indexId, myRegisteredIndexes.getState().getIndexVersion(indexId));
    }
    catch (IOException e) {
      LOG.error(e);
    }
  }

  private @NotNull Set<Document> getTransactedDocuments() {
    return myTransactionMap.keySet();
  }

  private void indexUnsavedDocuments(@NotNull ID<?, ?> indexId,
                                     @Nullable("All projects") Project project,
                                     @NotNull ProjectFilesCondition filter,
                                     @Nullable VirtualFile restrictedFile) {
    if (myUpToDateIndicesForUnsavedOrTransactedDocuments.contains(indexId)) {
      return; // no need to index unsaved docs        // todo: we only index files for a project, but this service is app-wide
    }

    Document[] unsavedDocuments = myFileDocumentManager.getUnsavedDocuments();
    Set<Document> transactedDocuments = getTransactedDocuments();
    Document[] uncommittedDocuments = project == null ? Document.EMPTY_ARRAY :
                                      PsiDocumentManager.getInstance(project).getUncommittedDocuments();

    if (unsavedDocuments.length == 0 && uncommittedDocuments.length == 0 && transactedDocuments.isEmpty()) return;

    Set<Document> documents = new HashSet<>();
    Collections.addAll(documents, unsavedDocuments);
    documents.addAll(transactedDocuments);
    Collections.addAll(documents, uncommittedDocuments);

    Condition<Document> docFilter = doc -> filter.acceptsFile(myFileDocumentManager.getFile(doc));
    Collection<Document> documentsToProcessForProject = ContainerUtil.filter(documents, docFilter);

    if (!documentsToProcessForProject.isEmpty()) {
      if (project == null) throw new IllegalArgumentException("project must not be null here");

      ExclusiveItemProcessor<Document> processor = myRegisteredIndexes.getUnsavedDataProcessor(indexId);
      assert processor != null : "Processor for unsaved data indexing was not initialized for index " + indexId;

      if (myStorageBufferingHandler.runUpdate(true, () -> processor.processAll(documentsToProcessForProject, project)) &&
          documentsToProcessForProject.size() == documents.size() &&
          !hasActiveTransactions()
      ) {
        myUpToDateIndicesForUnsavedOrTransactedDocuments.add(indexId);
      }
    }
  }

  private boolean hasActiveTransactions() {
    return !myTransactionMap.isEmpty();
  }


  private static final Key<WeakReference<Pair<FileContentImpl, Long>>> ourFileContentKey = Key.create("unsaved.document.index.content");

  // returns false if doc was not indexed because it is already up-to-date
  // return true if the document was indexed
  // caller is responsible to ensure no concurrent same document processing
  void indexUnsavedDocument(@NotNull Document document,
                            @NotNull ID<?, ?> requestedIndexId,
                            @NotNull Project project,
                            @NotNull VirtualFile vFile) {
    PsiFile dominantContentFile = findLatestKnownPsiForUncomittedDocument(document, project);

    DocumentContent content = findLatestContent(document, dominantContentFile);

    long currentDocStamp = PsiDocumentManager.getInstance(project).getLastCommittedStamp(document);

    long previousDocStamp = myLastIndexedDocStamps.get(document, requestedIndexId);
    if (previousDocStamp == currentDocStamp) return;

    CharSequence contentText = content.getText();
    FileTypeManagerEx.getInstanceEx().freezeFileTypeTemporarilyIn(vFile, () -> {
      IndexedFileImpl indexedFile = new IndexedFileImpl(vFile, project);
      if (getRequiredIndexes(indexedFile).contains(requestedIndexId)) {
        int inputId = getFileId(vFile);

        if (!isTooLarge(vFile, (long)contentText.length())) {
          FileContentImpl newFc = getUnsavedDocContent(document, project, vFile, currentDocStamp, contentText);
          tuneFileContent(document, dominantContentFile, content, newFc);

          markFileBeingIndexed(vFile, newFc);
          try {
            updateIndexInNonCancellableSection(requestedIndexId, inputId, newFc);
          }
          finally {
            unmarkBeingIndexed();
            cleanFileContent(newFc, dominantContentFile);
          }
        }
        else { // effectively wipe the data from the indices
          updateIndexInNonCancellableSection(requestedIndexId, inputId, null);
        }
      }

      long previousState = myLastIndexedDocStamps.set(document, requestedIndexId, currentDocStamp);
      assert previousState == previousDocStamp;
    });
  }

  @Internal
  public static @NotNull DocumentContent findLatestContent(@NotNull Document document, @Nullable PsiFile dominantContentFile) {
    return dominantContentFile != null && dominantContentFile.getViewProvider().getModificationStamp() > document.getModificationStamp()
           ? new PsiContent(document, dominantContentFile)
           : new AuthenticContent(document);
  }

  private void updateIndexInNonCancellableSection(@NotNull ID<?, ?> requestedIndexId, int inputId, FileContentImpl newFc) {
    StorageUpdate update = getIndex(requestedIndexId).mapInputAndPrepareUpdate(inputId, newFc);
    ProgressManager.getInstance().executeNonCancelableSection(update::update);
  }

  private static void tuneFileContent(@NotNull Document document,
                                      PsiFile dominantContentFile,
                                      DocumentContent content,
                                      FileContentImpl newFc) {
    initFileContent(newFc, dominantContentFile);
    newFc.ensureThreadSafeLighterAST();
    if (content instanceof AuthenticContent) {
      newFc.putUserData(PlatformIdTableBuilding.EDITOR_HIGHLIGHTER,
                        EditorHighlighterCache.getEditorHighlighterForCachesBuilding(document));
    }
  }

  private static @NotNull FileContentImpl getUnsavedDocContent(@NotNull Document document,
                                                               @NotNull Project project,
                                                               @NotNull VirtualFile vFile,
                                                               long currentDocStamp,
                                                               @NotNull CharSequence contentText) {
    // Reasonably attempt to use the same file content when calculating indices
    // as we can evaluate them several at once and store in file content
    WeakReference<Pair<FileContentImpl, Long>> previousContentAndStampRef = document.getUserData(ourFileContentKey);
    Pair<FileContentImpl, Long> previousContentAndStamp = SoftReference.dereference(previousContentAndStampRef);

    if (previousContentAndStamp != null && currentDocStamp == previousContentAndStamp.getSecond()) {
      FileContentImpl existingFC = previousContentAndStamp.getFirst();
      if (project.equals(existingFC.getProject())) {
        return existingFC;
      }
    }

    FileContentImpl newFc = (FileContentImpl)FileContentImpl.createByText(vFile, contentText, project);
    document.putUserData(ourFileContentKey, new WeakReference<>(Pair.create(newFc, currentDocStamp)));
    return newFc;
  }

  @Override
  public @NotNull <K, V> Collection<VirtualFile> getContainingFiles(@NotNull ID<K, V> indexId,
                                                                    @NotNull K dataKey,
                                                                    @NotNull GlobalSearchScope filter) {
    Collection<VirtualFile> scanResult = FileBasedIndexScanUtil.getContainingFiles(indexId, dataKey, filter);
    if (scanResult != null) return scanResult;
    return super.getContainingFiles(indexId, dataKey, filter);
  }

  @Override
  protected <K, V> boolean processValuesInOneFile(@NotNull ID<K, V> indexId,
                                                  @NotNull K dataKey,
                                                  @NotNull VirtualFile restrictToFile,
                                                  @NotNull GlobalSearchScope scope,
                                                  @NotNull ValueProcessor<? super V> processor) {
    Boolean scanResult = FileBasedIndexScanUtil.processValuesInOneFile(indexId, dataKey, restrictToFile, scope, processor);
    if (scanResult != null) return scanResult;
    return super.processValuesInOneFile(indexId, dataKey, restrictToFile, scope, processor);
  }

  @Override
  protected <K, V> boolean processValuesInScope(@NotNull ID<K, V> indexId,
                                                @NotNull K dataKey,
                                                boolean ensureValueProcessedOnce,
                                                @NotNull GlobalSearchScope scope,
                                                @Nullable IdFilter idFilter,
                                                @NotNull ValueProcessor<? super V> processor) {
    //There is (optional) alternative implementation for few indexes:
    Boolean scanResult =
      FileBasedIndexScanUtil.processValuesInScope(indexId, dataKey, ensureValueProcessedOnce, scope, idFilter, processor);
    if (scanResult != null) return scanResult;
    return super.processValuesInScope(indexId, dataKey, ensureValueProcessedOnce, scope, idFilter, processor);
  }

  @Override
  public <K, V> boolean processFilesContainingAllKeys(@NotNull ID<K, V> indexId,
                                                      @NotNull Collection<? extends K> dataKeys,
                                                      @NotNull GlobalSearchScope filter,
                                                      @Nullable Condition<? super V> valueChecker,
                                                      @NotNull Processor<? super VirtualFile> processor) {
    Boolean scanResult = FileBasedIndexScanUtil.processFilesContainingAllKeys(indexId, dataKeys, filter, valueChecker, processor);
    if (scanResult != null) return scanResult;
    return super.processFilesContainingAllKeys(indexId, dataKeys, filter, valueChecker, processor);
  }

  @Override
  @RequiresBackgroundThread(generateAssertion = false)
  public <K, V> boolean processFilesContainingAnyKey(@NotNull ID<K, V> indexId,
                                                     @NotNull Collection<? extends K> dataKeys,
                                                     @NotNull GlobalSearchScope filter,
                                                     @Nullable IdFilter idFilter,
                                                     @Nullable Condition<? super V> valueChecker,
                                                     @NotNull Processor<? super VirtualFile> processor) {
    IdFilter idFilterAdjusted = idFilter != null ? idFilter : extractIdFilter(filter, filter.getProject());
    Boolean scanResult =
      FileBasedIndexScanUtil.processFilesContainingAnyKey(indexId, dataKeys, filter, idFilterAdjusted, valueChecker, processor);
    if (scanResult != null) return scanResult;
    return super.processFilesContainingAnyKey(indexId, dataKeys, filter, idFilterAdjusted, valueChecker, processor);
  }

  @Override
  public boolean processFilesContainingAllKeys(@NotNull Collection<? extends AllKeysQuery<?, ?>> queries,
                                               @NotNull GlobalSearchScope filter,
                                               @NotNull Processor<? super VirtualFile> processor) {
    Boolean scanResult = FileBasedIndexScanUtil.processFilesContainingAllKeys(queries, filter, processor);
    if (scanResult != null) return scanResult;
    return super.processFilesContainingAllKeys(queries, filter, processor);
  }

  @Override
  public boolean iterateNonIndexableFiles(@NotNull Project project,
                                          @Nullable VirtualFileFilter acceptFilter,
                                          @NotNull ContentIterator processor) {
    return NonIndexableFilesUtils.iterateNonIndexableFilesImpl(project, acceptFilter, processor);
  }

  @Override
  public @Nullable VirtualFile findFileById(int id) {
    return ManagingFS.getInstance().findFileById(id);
  }

  @Override
  public @NotNull Logger getLogger() {
    return LOG;
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private @NotNull <K, V> Map<K, V> getInMemoryData(@NotNull ID<K, V> id, @NotNull VirtualFile virtualFile, @NotNull Project project) {
    PsiFile psiFile = PsiManager.getInstance(project).findFile(virtualFile);
    if (psiFile != null) {
      Map<ID, Map> indexValues = CachedValuesManager.getCachedValue(psiFile, () -> {
        try {
          FileContentImpl fc = psiFile instanceof PsiBinaryFile ? (FileContentImpl)FileContentImpl.createByFile(virtualFile, project)
                                                                : (FileContentImpl)FileContentImpl.createByText(virtualFile,
                                                                                                                psiFile.getViewProvider()
                                                                                                                  .getContents(), project);
          initFileContent(fc, psiFile);
          Map<ID, Map> result = FactoryMap.create(key -> getIndex(key).getExtension().getIndexer().map(fc));
          return CachedValueProvider.Result.createSingleDependency(result, psiFile);
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }
      });
      return indexValues.get(id);
    }
    return Collections.emptyMap();
  }


  private final StorageBufferingHandler myStorageBufferingHandler = new StorageBufferingHandler() {
    @Override
    protected @NotNull Stream<UpdatableIndex<?, ?, ?, ?>> getIndexes() {
      IndexConfiguration state = getState();
      return state.getIndexIDs().stream().map(id -> getIndex(id));
    }
  };

  @TestOnly
  public boolean runUpdate(boolean inMemory, StorageUpdate update) {
    return myStorageBufferingHandler.runUpdate(inMemory, update);
  }

  @Internal
  @Override
  public void runCleanupAction(@NotNull Runnable cleanupAction) {
    StorageUpdate updateComputable = () -> {
      ProgressManager.getInstance().executeNonCancelableSection(cleanupAction);
      return true;
    };
    runUpdateForPersistentData(updateComputable);
    myStorageBufferingHandler.runUpdate(true, updateComputable);
  }

  public void cleanupMemoryStorage(boolean skipContentDependentIndexes) {
    myLastIndexedDocStamps.clear();
    if (myRegisteredIndexes == null) {
      // unsaved doc is dropped while plugin load/unload-ing
      return;
    }
    IndexConfiguration state = myRegisteredIndexes.getState();
    if (state == null) {
      // avoid waiting for the end of indices initialization (IDEA-173382)
      // in memory content will appear on indexing (in read action) and here is event dispatch (write context)
      return;
    }
    for (ID<?, ?> indexId : state.getIndexIDs()) {
      if (skipContentDependentIndexes && myRegisteredIndexes.isContentDependentIndex(indexId)) continue;
      UpdatableIndex<?, ?, FileContent, ?> index = getIndex(indexId);
      index.cleanupMemoryStorage();
    }
  }

  static final class ShutDownIndexesTask implements Runnable {
    private final boolean calledByShutdownHook;

    ShutDownIndexesTask(boolean calledByShutdownHook) { this.calledByShutdownHook = calledByShutdownHook; }

    @Override
    public void run() {
      Application app = ApplicationManager.getApplication();
      if (app == null) {
        return;
      }

      try {
        FileBasedIndex fileBasedIndex = app.getServiceIfCreated(FileBasedIndex.class);
        if (fileBasedIndex instanceof FileBasedIndexImpl fileBasedIndexImpl) {
          if (calledByShutdownHook) {
            //prevent unregistering the task from ShutDownTracker if we're already called from ShutDownTracker:
            // (unregister fails if ShutDownTracker's executing is already triggered)
            fileBasedIndexImpl.myShutDownTask = null;
          }
          fileBasedIndexImpl.performShutdown(false, "IDE shutdown");
        }
      }
      finally {
        if (!calledByShutdownHook && !app.isUnitTestMode()) {
          StorageDiagnosticData.dumpOnShutdown();
        }
      }
    }
  }

  private void doRequestRebuild(@NotNull ID<?, ?> indexId, Throwable throwable) {
    cleanupProcessedFlag("Rebuild requested for index " + indexId);
    if (!myRegisteredIndexes.isExtensionsDataLoaded()) reportUnexpectedAsyncInitState();

    if (RebuildStatus.requestRebuild(indexId)) {
      String message = "Rebuild requested for index " + indexId;
      Application app = ApplicationManager.getApplication();
      if (myIsUnitTestMode && app.isReadAccessAllowed() && !app.isDispatchThread()) {
        // Shouldn't happen in tests in general; so fail early with the exception that caused the index to be rebuilt.
        // Otherwise, reindexing will fail anyway later, but with a much more cryptic assertion
        LOG.error(message, throwable);
      }
      else {
        LOG.info(message, throwable);
      }

      cleanupProcessedFlag(message);

      if (!myRegisteredIndexes.isInitialized()) return;
      advanceIndexVersion(indexId);

      scheduleIndexRescanningForAllProjects(message);
    }
  }

  private static void reportUnexpectedAsyncInitState() {
    LOG.error("Unexpected async indices initialization problem");
  }

  @Override
  @Internal
  public @NotNull <K, V> UpdatableIndex<K, V, FileContent, ?> getIndex(ID<K, V> indexId) {
    UpdatableIndex<K, V, FileContent, ?> index = getState().getIndex(indexId);
    if (index == null) {
      Throwable initializationProblem = getState().getInitializationProblem(indexId);
      String message = "Index is not created for `" + indexId.getName() + "`";
      throw initializationProblem != null
            ? new IllegalStateException(message, initializationProblem)
            : new IllegalStateException(message);
    }
    return index;
  }

  @Unmodifiable
  @NotNull Collection<FileIndexingRequest> getFilesToUpdate(Project project) {
    return ContainerUtil.filter(getAllFilesToUpdate(), filesToBeIndexedForProjectCondition(project)::test);
  }

  private @NotNull Predicate<FileIndexingRequest> filesToBeIndexedForProjectCondition(@NotNull Project project) {
    return indexingRequest -> {
      if (indexingRequest.isDeleteRequest() || !indexingRequest.getFile().isValid()) {
        return true;
      }

      for (Pair<IndexableFileSet, Project> set : myIndexableSets) {
        Project proj = set.second;
        if (proj != null && !proj.equals(project)) {
          continue; // skip this set as associated with a different project
        }
        if (ReadAction.computeBlocking(() -> set.first.isInSet(indexingRequest.getFile()))) {
          return true;
        }
      }
      return false;
    };
  }

  public boolean isFileUpToDate(VirtualFile file) {
    return file instanceof VirtualFileWithId && !myFilesToUpdateCollector.isScheduledForUpdate(file);
  }

  // caller is responsible to ensure no concurrent same document processing
  private void processRefreshedFile(@Nullable Project project,
                                    @NotNull CachedFileContent fileContent,
                                    boolean isDeleteRequest,
                                    @NotNull FileIndexingStamp indexingStamp,
                                    @NotNull FileIndexingRequest coveredRequest) {
    // ProcessCanceledException will cause re-adding the file to the processing list
    VirtualFile file = fileContent.getVirtualFile();
    if (myFilesToUpdateCollector.isScheduledForUpdate(file)) {
      try {
        FileIndexingResult fileIndexingResult = indexFileContent(
          project, fileContent, isDeleteRequest, null, indexingStamp, coveredRequest
        );
        IndexWriter indexWriter = IndexWriter.suitableWriter(
          fileIndexingResult.getApplicationMode(),
          /*forceApplyOnTheSameThread:*/ true
        );
        indexWriter.writeSync(fileIndexingResult, () -> Unit.INSTANCE /* void callback */);
      }
      finally {
        IndexingStamp.flushCache(getFileId(file));
        IndexingFlag.unlockFile(file);
      }
    }
  }

  @Internal
  public @Nullable FileIndexingResult getApplierToRemoveDataFromIndexesForFile(@NotNull VirtualFile file,
                                                                               @NotNull FileIndexingStamp indexingStamp,
                                                                               @NotNull FileIndexingRequest coveredRequest) {

    int fileId = getFileId(file);
    boolean pendingDeletionFileAppearedInIndexableFilter = file.isValid() && !ensureFileBelongsToIndexableFilter(fileId, file).isEmpty();

    if (pendingDeletionFileAppearedInIndexableFilter) {
      return null;
    }

    ProgressManager.checkCanceled();

    ApplicationMode applicationMode = getIndexApplicationMode();
    return new FileIndexingResult(
      this, fileId, file, coveredRequest, indexingStamp,
      /* appliers: */ Collections.emptyList(), /* removers: */ Collections.emptyList(),
      /* removeDataFromIndicesForFile: */ true, /* markFileAsIndexed: */ true, applicationMode,
      UnknownFileType.INSTANCE /*todo?*/, false
    );
  }

  /**
   * Builds indexing changes tied to the request instance that this attempt is allowed to remove
   *
   * @param coveredRequest request by which the indexing is initiated -- this request is the 'task' for the indexing process,
   *                       and this 'task' should be removed from {@link #myFilesToUpdateCollector} after indexing completes
   *                       successfully, or skipped because the request is not applicable -- but it should NOT be removed if
   *                       indexing is failed
   */
  @Internal
  public @NotNull FileIndexingResult indexFileContent(@Nullable Project project,
                                                      @NotNull CachedFileContent content,
                                                      boolean isDeleteRequest,
                                                      @Nullable FileType cachedFileType,
                                                      @NotNull FileIndexingStamp indexingStamp,
                                                      @NotNull FileIndexingRequest coveredRequest) {
    ProgressManager.checkCanceled();
    VirtualFile file = content.getVirtualFile();
    int fileId = getFileId(file);

    ApplicationMode applicationMode = getIndexApplicationMode();
    boolean isValid = file.isValid();
    // If the file was scheduled for update due to vfs events, then it is present in myFilesToUpdate.
    // In this case, we consider that current indexing (out of roots backed CacheUpdater) will cover its content
    if (file.isValid() && content.getTimeStamp() != file.getTimeStamp()) {
      content = new CachedFileContent(file);
    }

    FileIndexingResult fileIndexingResult;
    if (isDeleteRequest || !isValid || isTooLarge(file)) {
      ProgressManager.checkCanceled();
      myIndexableFilesFilterHolder.removeFile(fileId); // in case this is not isDeleteRequest

      FileType fileType = cachedFileType != null ? cachedFileType :
                          //getFileType() must _not_ be called on !valid files (btw, fileType is needed for stats only)
                          (file.isValid() ? file.getFileType() : UnknownFileType.INSTANCE);
      fileIndexingResult = new FileIndexingResult(
        this, fileId, file, coveredRequest, indexingStamp,
        /* appliers: */ Collections.emptyList(), /* removers: */ Collections.emptyList(),
        /*removeDataFromIndexes: */true, /*markFileAsIndexed: */ true, applicationMode,
        fileType,
        /*logEmptyProvidedIndexes: */false
      );
    }
    else {
      fileIndexingResult = doIndexFileContent(project, content, cachedFileType, applicationMode, indexingStamp, coveredRequest);
    }
    return fileIndexingResult;
  }

  private @NotNull FileIndexingResult doIndexFileContent(@Nullable Project project,
                                                         @NotNull CachedFileContent content,
                                                         @Nullable FileType cachedFileType,
                                                         @NotNull ApplicationMode applicationMode,
                                                         FileIndexingStamp indexingStamp,
                                                         @NotNull FileIndexingRequest coveredRequest) {
    ProgressManager.checkCanceled();
    VirtualFile file = content.getVirtualFile();
    Ref<Boolean> setIndexedStatus = Ref.create(Boolean.TRUE);
    Ref<FileType> fileTypeRef = Ref.create();

    //todo check file still from project
    int inputId = getFileId(file);
    Project guessedProject = project != null ? project : findProjectForFileId(inputId);
    IndexedFileImpl indexedFile = new IndexedFileImpl(file, guessedProject);

    List<SingleIndexValueApplier<?>> appliers = new ArrayList<>();
    List<SingleIndexValueRemover> removers = new ArrayList<>();

    FileTypeManagerEx fileTypeManagerEx = FileTypeManagerEx.getInstanceEx();
    if (fileTypeManagerEx instanceof FileTypeManagerImpl) {
      ((FileTypeManagerImpl)fileTypeManagerEx).freezeFileTypeTemporarilyWithProvidedValueIn(file, cachedFileType, () -> {
        ProgressManager.checkCanceled();
        FileContentImpl fileContent = null;

        Set<ID<?, ?>> currentIndexedStates = new HashSet<>(getAppliedIndexes(inputId));
        List<ID<?, ?>> requiredIndexes = getRequiredIndexes(indexedFile);
        for (ID<?, ?> indexId : requiredIndexes) {
          currentIndexedStates.remove(indexId);
          if (FileBasedIndexScanUtil.isManuallyManaged(indexId)) continue;
          ProgressManager.checkCanceled();

          if (fileContent == null) {
            fileContent = (FileContentImpl)FileContentImpl.createByContent(file, () -> content.getBytesOrEmpty(), () -> content.getTextOrEmpty(), guessedProject);
            fileContent.setSubstituteFileType(indexedFile.getFileType());
            ProgressManager.checkCanceled();

            fileTypeRef.set(fileContent.getFileType());

            ProgressManager.checkCanceled();
          }

          boolean shouldUpdate;
          boolean requiredIndexNotUpToDate = getIndexingState(fileContent, indexId, indexingStamp).updateRequired();
          if (requiredIndexNotUpToDate) {
            shouldUpdate = RebuildStatus.isOk(indexId);
            if (!shouldUpdate) {
              setIndexedStatus.set(Boolean.FALSE);
            }
          }
          else {
            shouldUpdate = false;
          }

          if (!shouldUpdate && doTraceStubUpdates(indexId)) {
            String reason;
            if (requiredIndexNotUpToDate) {
              reason = "index is required to rebuild, and indexing does not update such";
            }
            else {
              reason = "update is not required";
            }

            LOG.info("index " + indexId + " should not be updated for " + fileContent.getFileName() + " because " + reason);
          }

          if (shouldUpdate) {
            ProgressManager.checkCanceled();
            SingleIndexValueApplier<?> singleIndexValueApplier = createSingleIndexValueApplier(indexId, file, inputId, fileContent);
            if (singleIndexValueApplier == null) {
              setIndexedStatus.set(Boolean.FALSE);
            }
            else {
              appliers.add(singleIndexValueApplier);
            }
          }
        }

        for (ID<?, ?> indexId : currentIndexedStates) {
          ProgressManager.checkCanceled();
          SingleIndexValueRemover remover = createSingleIndexRemover(indexId, file, fileContent, inputId, applicationMode);
          if (remover == null) {
            setIndexedStatus.set(Boolean.FALSE);
          }
          else {
            removers.add(remover);
          }
        }

        fileTypeRef.set(fileContent != null ? fileContent.getFileType() : file.getFileType());
      });
    }

    file.putUserData(IndexingDataKeys.REBUILD_REQUESTED, null);
    return new FileIndexingResult(this,
                                  inputId, file, coveredRequest, indexingStamp, appliers, removers,
                                  false, setIndexedStatus.get(), applicationMode,
                                  fileTypeRef.get(), doTraceSharedIndexUpdates()
    );
  }

  @Override
  public @NotNull List<ID<?, ?>> getAppliedIndexes(int inputId) {
    return IndexingStamp.getNontrivialFileIndexedStates(inputId);
  }

  @NotNull
  List<ID<?, ?>> getRequiredIndexes(@NotNull IndexedFile indexedFile) {
    if (!myRegisteredIndexes.isInitialized()) {
      // 1. early vfs event that needs invalidation
      // 2. pushers that do synchronous indexing for contentless indices
      waitUntilIndicesAreInitialized();
    }
    return myRegisteredIndexes.getRequiredIndexes(indexedFile);
  }

  private static void cleanFileContent(FileContentImpl fc, PsiFile psiFile) {
    if (fc == null) return;
    if (psiFile != null) psiFile.putUserData(PsiFileImpl.BUILDING_STUB, null);
    fc.putUserData(IndexingDataKeys.PSI_FILE, null);
  }

  private static void initFileContent(@NotNull FileContentImpl fc, PsiFile psiFile) {
    if (psiFile != null) {
      psiFile.putUserData(PsiFileImpl.BUILDING_STUB, true);
      fc.putUserData(IndexingDataKeys.PSI_FILE, psiFile);
    }
  }

  static @NonNls String getFileInfoLogString(int inputId, @Nullable VirtualFile file, @Nullable FileContent currentFC) {
    if (file == null && currentFC == null) {
      return String.valueOf(inputId);
    }
    String fileName = currentFC != null ? currentFC.getFileName() : file.getName();
    return fileName + "(id=" + inputId + ")";
  }

  void requestIndexRebuildOnException(RuntimeException exception, ID<?, ?> indexId) {
    Throwable causeToRebuildIndex = extractCauseToRebuildIndex(exception);
    if (causeToRebuildIndex != null) {
      requestRebuild(indexId, causeToRebuildIndex);
    }
    else {
      throw exception;
    }
  }

  boolean updateSingleIndex(@NotNull ID<?, ?> indexId,
                            @NotNull VirtualFile file,
                            int inputId,
                            @NotNull FileContent currentFC) {
    SingleIndexValueApplier<?> applier = createSingleIndexValueApplier(indexId, file, inputId, currentFC);
    if (applier != null) {
      return applier.apply();
    }
    else {
      return true;
    }
  }

  @Internal
  @Nullable("null in case index update is not needed")
  <FileIndexMetaData> SingleIndexValueApplier<FileIndexMetaData> createSingleIndexValueApplier(
    @NotNull ID<?, ?> indexId,
    @NotNull VirtualFile file,
    int inputId,
    @NotNull FileContent currentFC) {
    if (doTraceStubUpdates(indexId)) {
      LOG.info("index " + indexId + " update requested for " + getFileInfoLogString(inputId, file, currentFC));
    }
    if (!myRegisteredIndexes.isExtensionsDataLoaded()) reportUnexpectedAsyncInitState();
    if (!RebuildStatus.isOk(indexId) && !myIsUnitTestMode) {
      return null; // the index is scheduled for rebuild, no need to update
    }
    increaseLocalModCount();

    //noinspection unchecked
    UpdatableIndex<?, ?, FileContent, FileIndexMetaData> index = (UpdatableIndex<?, ?, FileContent, FileIndexMetaData>)getIndex(indexId);

    ensureFileBelongsToIndexableFilter(inputId, file);

    if (currentFC instanceof FileContentImpl &&
        FileBasedIndex.ourSnapshotMappingsEnabled &&
        (((FileBasedIndexExtension<?, ?>)index.getExtension()).hasSnapshotMapping() ||
         ((FileBasedIndexExtension<?, ?>)index.getExtension()).canBeShared())) {
      // Optimization: initialize indexed file hash eagerly. The hash is calculated by raw content bytes.
      // If we pass the currentFC to an indexer that calls "FileContentImpl.getContentAsText",
      // the raw bytes will be converted to text and assigned to null.
      // Then, to compute the hash, the reverse conversion will be necessary.
      // To avoid this extra conversion, let's initialize the hash eagerly.
      IndexedHashesSupport.getOrInitIndexedHash((FileContentImpl)currentFC);
    }

    markFileBeingIndexed(file, currentFC);
    try {
      FileIndexMetaData fileIndexMetaData = index.getFileIndexMetaData(currentFC);

      long indexEvaluationStartedNs = System.nanoTime();
      StorageUpdate storageUpdate = index.mapInputAndPrepareUpdate(inputId, currentFC);

      return new SingleIndexValueApplier<>(
        this,
        indexId,
        /*shardNo: */ (index.getExtension() instanceof ShardableIndexExtension s) ? s.shardNo(inputId) : 0,
        inputId,
        fileIndexMetaData,
        storageUpdate,
        file,
        currentFC,
        /* indexEvaluationDurationNs: */ System.nanoTime() - indexEvaluationStartedNs
      );
    }
    catch (MapReduceIndexMappingException e) {
      index.setIndexedStateForFile(inputId, currentFC, false);
      BrokenIndexingDiagnostics.INSTANCE.getExceptionListener().onFileIndexMappingFailed(
        inputId,
        currentFC.getFile(),
        currentFC.getFileType(),
        indexId,
        e
      );
      var projects = getContainingProjects(file);
      myDirtyFiles.addFile(projects, inputId); // so `inputId` will be rescanned on restart
      return null;
    }
    catch (RuntimeException exception) {
      requestIndexRebuildOnException(exception, indexId);
      return null;
    }
    finally {
      unmarkBeingIndexed();
    }
  }

  void increaseLocalModCount() {
    myLocalModCount.incrementAndGet();
  }

  private void removeSingleIndexValue(@NotNull ID<?, ?> indexId, int inputId) {
    SingleIndexValueRemover remover = createSingleIndexRemover(indexId, null, null, inputId, getIndexApplicationMode());
    if (remover != null) {
      remover.remove();
    }
  }

  @Internal
  @Nullable("null in case index value removal is not necessary")
  SingleIndexValueRemover createSingleIndexRemover(@NotNull ID<?, ?> indexId,
                                                   @Nullable VirtualFile file,
                                                   @Nullable FileContent fileContent,
                                                   int inputId,
                                                   @NotNull ApplicationMode applicationMode) {
    if (doTraceStubUpdates(indexId)) {
      LOG.info("index " + indexId + " deletion requested for " + getFileInfoLogString(inputId, file, fileContent));
    }
    if (!myRegisteredIndexes.isExtensionsDataLoaded()) reportUnexpectedAsyncInitState();
    if (!RebuildStatus.isOk(indexId) && !myIsUnitTestMode) {
      return null; // the index is scheduled for rebuild, no need to update
    }
    UpdatableIndex<?, ?, FileContent, ?> index = getIndex(indexId);
    return new SingleIndexValueRemover(
      this,
      indexId,
      (index.getExtension() instanceof ShardableIndexExtension s) ? s.shardNo(inputId) : 0, file,
      fileContent,
      inputId,
      applicationMode
    );
  }

  boolean runUpdateForPersistentData(StorageUpdate storageUpdate) {
    //@formatter:off
    return myStorageBufferingHandler.runUpdate(
      /*transientInMemoryIndices: */ false,
      () -> ProgressManager.getInstance().computeInNonCancelableSection(() -> storageUpdate.update())
    );
    //@formatter:on
  }

  public static void markFileBeingIndexed(@Nullable VirtualFile file,
                                          @Nullable FileContent fc) {
    // TODO restore original assertion
    if (fc != null && ourIndexedFile.get() != null) {
      throw new AssertionError("Reentrant indexing");
    }
    ourIndexedFile.set(file);
  }

  public static void unmarkBeingIndexed() {
    ourIndexedFile.remove();
  }

  @Override
  public VirtualFile getFileBeingCurrentlyIndexed() {
    return ourIndexedFile.get();
  }

  static void markFileWritingIndexes(int fileId) {
    if (/*filePath != null &&*/ ourWritingIndexFile.get() != null) {
      throw new AssertionError("Reentrant writing indices");
    }
    ourWritingIndexFile.set(new IndexWritingFile(fileId));
  }

  static void unmarkWritingIndexes() {
    ourWritingIndexFile.remove();
  }

  @Override
  @Internal
  public @Nullable IndexWritingFile getFileWritingCurrentlyIndexes() {
    return ourWritingIndexFile.get();
  }

  /**
   * Index {@link FileIndexingRequest}s -- parse file content and update indexes -- synchronously, in the same thread.
   * This is an alternative path to indexing: {@link PerProjectIndexingQueue} is a regular path, used by
   * {@link UnindexedFilesScanner}, and where files are indexed in many workers, asynchronously.
   * It is much more effective for a larger number of files, but for a small number of files a synchronous way is faster
   * and more predictable.
   */
  private final ExclusiveItemProcessor<FileIndexingRequest> myForceUpdateProcessor = new ExclusiveItemProcessor<>((request, project) -> {
    // snapshot at the beginning: if file changes while being processed, we can detect this on the following scanning
    IndexingRequestToken indexingRequest = project.getService(ProjectIndexingDependenciesService.class).getLatestIndexingRequestToken();
    var stamp = indexingRequest.getFileIndexingStamp(request.getFile());
    processRefreshedFile(project, new CachedFileContent(request.getFile()), request.isDeleteRequest(), stamp, request);
  });

  private void forceUpdate(@Nullable Project project,
                           boolean advanceProjectCursor,
                           @NotNull ProjectFilesCondition filter) {
    if (project == null) {
      THROTTLED_LOG_FAST.debug("project=null -> can't use a request cursor -> process all updates");
    }

    @Nullable Project cursorOwningProject = project;
    var snapshot = myFilesToUpdateCollector.requestsFor(cursorOwningProject, USE_REQUEST_VERSION_TO_SKIP_REPEATING_UPDATES);
    List<FileIndexingRequest> requestsToProcess = snapshot.requests();
    if (cursorOwningProject != null && requestsToProcess.isEmpty()) {
      THROTTLED_LOG_FAST.debug(() -> snapshot + " -> no new requests");
    }

    if (!requestsToProcess.isEmpty()) {
      BiConsumer<@Nullable Project, @NotNull List<FileIndexingRequest>> testHook = myForceUpdateTestHook;
      if (testHook != null) {
        testHook.accept(project, requestsToProcess);
      }
    }

    var requestsBelongToProject = snapshot.filter(filter::acceptsRequest);
    List<FileIndexingRequest> toBeUpdatedForProject = requestsBelongToProject.requests();
    if (!toBeUpdatedForProject.isEmpty()) {
      if (LOG.isDebugEnabled()) {
        List<String> files = ContainerUtil.map(toBeUpdatedForProject, request -> request.getFile().getPath());
        String message = "Indexing the following files because up-to-date indexes were requested by <see the stacktrace>. " +
                         "Number of files: " + files.size() + " paths: " + StringUtil.trimLog(Strings.join(files, ", "), 500);
        LOG.debug(message, new Throwable());
      }

      Objects.requireNonNull(project, "Project can't be null: it is needed to get ProjectIndexingDependenciesService below");
      myForceUpdateProcessor.processAll(toBeUpdatedForProject, project);
    }

    if (advanceProjectCursor && cursorOwningProject != null) {
      myFilesToUpdateCollector.advanceCursor(cursorOwningProject, requestsBelongToProject);
    }
    if (LOG.isDebugEnabled()) {
      LOG.debug("forceUpdate(project: " + (project == null ? "null" : project.getLocationHash()) + ", " + snapshot +
                ", toBeUpdatedForProject: " + toBeUpdatedForProject.size() + ")");
    }
  }

  /** Delivers pending VFS events, then runs the unrestricted project update path without an individual index fast path. */
  @TestOnly
  public void forceUpdateProjectInTest(@NotNull Project project) {
    getChangedFilesCollector().ensureUpToDate();
    forceUpdate(
      project,
      /* advanceProjectCursor: */ true,
      new ProjectFilesCondition(projectIndexableFiles(project), GlobalSearchScope.everythingScope(project), null)
    );
  }

  @Internal
  public @NotNull Collection<FileIndexingRequest> getAllFilesToUpdate() {
    //collected VFS events (for all projects) are processed, and changes delivered
    // into filesToUpdateCollector during ensureUpToDate()
    getChangedFilesCollector().ensureUpToDate();
    //collected files to index:
    return myFilesToUpdateCollector.getFilesToUpdate();
  }

  public boolean needsFileContentLoading(@NotNull ID<?, ?> indexId) {
    return myRegisteredIndexes.isContentDependentIndex(indexId);
  }

  /** @return set of (opened) projects the given file belongs to */
  public @Unmodifiable @NotNull Set<Project> getContainingProjects(@NotNull VirtualFile file) {
    //TODO RC: replace deprecated method with ProjectManager.getInstance().getOpenProjects()?
    Project project = ProjectCoreUtil.theOnlyOpenProject();
    if (project != null) {
      return belongsToIndexableFiles(file) ? Collections.singleton(project) : emptySet();
    }
    else {
      Set<Project> projects = null;
      for (Pair<IndexableFileSet, Project> set : myIndexableSets) {
        if ((projects == null || !projects.contains(set.second)) && set.first.isInSet(file)) {
          if (projects == null) {
            projects = new SmartHashSet<>();
          }
          projects.add(set.second);
        }
      }
      return ContainerUtil.notNullize(projects);
    }
  }

  /** @return true if the file belongs to the specific project's indexable files set */
  @Override
  public boolean belongsToProjectIndexableFiles(@NotNull VirtualFile file, @NotNull Project project) {
    return ContainerUtil.exists(myIndexableSets, pair -> pair.second.equals(project) && pair.first.isInSet(file));
  }

  /** @return true if the file belongs to _any_ registered project's indexable files set */
  public boolean belongsToIndexableFiles(@NotNull VirtualFile file) {
    return ContainerUtil.exists(myIndexableSets, pair -> pair.first.isInSet(file));
  }

  @Internal
  public void dropNontrivialIndexedStates(int inputId) {
    for (ID<?, ?> id : IndexingStamp.getNontrivialFileIndexedStates(inputId)) {
      dropNontrivialIndexedStates(inputId, id);
    }
  }

  @Internal
  public void dropNontrivialIndexedStates(int inputId, ID<?, ?> indexId) {
    UpdatableIndex<?, ?, FileContent, ?> index = getIndex(indexId);
    index.invalidateIndexedStateForFile(inputId);
  }

  public void doTransientStateChangeForFile(int fileId, @NotNull VirtualFile file, @NotNull List<Project> dirtyQueueProjects) {
    Set<Project> containingProjects = getContainingProjects(file);
    if (containingProjects.isEmpty()) {
      doInvalidateIndicesForFile(fileId, file, containingProjects, dirtyQueueProjects);
      return;
    }

    clearUpToDateIndexesForUnsavedOrTransactedDocs();

    Document document = myFileDocumentManager.getCachedDocument(file);
    if (document != null && myFileDocumentManager.isDocumentUnsaved(document)) {   // will be reindexed in indexUnsavedDocuments
      myLastIndexedDocStamps.clearForDocument(document); // Q: non psi indices
      document.putUserData(ourFileContentKey, null);
      IndexingEventsLogger.tryLog(() -> "doTransientStateChangeForFile,inputId=" + fileId + ",unsaved document");
      return;
    }

    Collection<ID<?, ?>> contentDependentIndexes = ContainerUtil.intersection(IndexingStamp.getNontrivialFileIndexedStates(fileId),
                                                                              myRegisteredIndexes.getRequiringContentIndices());
    IndexingEventsLogger.tryLog(
      () -> "doTransientStateChangeForFile,inputId=" + fileId + ",document=" + (document == null ? "null" : "notnull") +
            ",indexesToClean=" + contentDependentIndexes);

    removeTransientFileDataFromIndices(contentDependentIndexes, fileId, file);
    for (ID<?, ?> candidate : contentDependentIndexes) {
      getIndex(candidate).invalidateIndexedStateForFile(fileId);
    }
    IndexingStamp.flushCache(fileId);

    myFilesToUpdateCollector.scheduleForUpdate(FileIndexingRequest.updateRequest(file), containingProjects,
                                               ContainerUtil.union(dirtyQueueProjects, containingProjects));
  }

  public void doInvalidateIndicesForFile(int fileId,
                                         @NotNull VirtualFile file,
                                         @NotNull @Unmodifiable Set<Project> containingProjects,
                                         @NotNull List<Project> dirtyQueueProjects) {
    myIndexableFilesFilterHolder.removeFile(fileId);
    if (containingProjects.isEmpty() && file.isValid()) {
      myDirtyFiles.addFile(Collections.emptyList(), fileId); // can be indexed by project which is currently closed
    }
    IndexingFlag.cleanProcessedFlagRecursively(file);

    List<ID<?, ?>> nontrivialFileIndexedStates = IndexingStamp.getNontrivialFileIndexedStates(fileId);

    // transient index value can depend on disk value because former is diff to latter
    // it doesn't matter content froze or not: indices might depend on file name too
    removeTransientFileDataFromIndices(nontrivialFileIndexedStates, fileId, file);

    // The file was removed
    for (ID<?, ?> indexId : nontrivialFileIndexedStates) {
      if (!myRegisteredIndexes.isContentDependentIndex(indexId)) {
        removeSingleIndexValue(indexId, fileId);
      }
    }
    if (nontrivialFileIndexedStates.isEmpty() || (file.isValid() && file.isDirectory())) {
      //nontrivialFileIndexedStates={} means the file was never indexed -- so, no need to remove it from indexes.
      // but we still need to cancel any queued updates for it (apart from 'remove' updates):
      myFilesToUpdateCollector.removeScheduledFileFromUpdate(file);
    }
    else {
      // its data should be (lazily) wiped for every index
      myFilesToUpdateCollector.scheduleForUpdate(FileIndexingRequest.deleteRequest(file), containingProjects, dirtyQueueProjects);
    }
  }

  @Internal
  public @NotNull FilesToUpdateCollector getFilesToUpdateCollector() {
    return myFilesToUpdateCollector;
  }

  /** Installs a hook that lets tests verify which requests reach project filtering. */
  @TestOnly
  public void installForceUpdateTestHook(@NotNull Disposable disposable,
                                         @NotNull BiConsumer<@Nullable Project, @NotNull List<FileIndexingRequest>> hook) {
    Disposer.register(disposable, () -> {
      if (myForceUpdateTestHook == hook) {
        myForceUpdateTestHook = null;
      }
    });
    myForceUpdateTestHook = hook;
  }

  public void scheduleFileForIncrementalIndexing(int fileId,
                                                 @NotNull VirtualFile file,
                                                 boolean onlyContentChanged,
                                                 @NotNull List<Project> dirtyQueueProjects) {
    Set<Project> containingProjects = getContainingProjects(file);
    if (containingProjects.isEmpty() || !canBeIndexed(file)) {
      // large file might be scheduled for update in before event when its size was not large
      doInvalidateIndicesForFile(fileId, file, containingProjects, dirtyQueueProjects);
      return;
    }
    myIndexableFilesFilterHolder.ensureFileIdPresent(fileId, () -> containingProjects);
    Project projectForFile = ContainerUtil.getFirstItem(containingProjects);
    if (TRACE_STUB_INDEX_UPDATES && containingProjects.size() > 1) {
      LOG.info("File " + fileId + " belongs to " + containingProjects.size() + " projects. " +
               "Indexing in " + projectForFile.getLocationHash());
    }

    var indexingRequest = projectForFile.getService(ProjectIndexingDependenciesService.class).getLatestIndexingRequestToken();
    var indexingStamp = indexingRequest.getFileIndexingStamp(file);

    List<ID<?, ?>> nontrivialFileIndexedStates = IndexingStamp.getNontrivialFileIndexedStates(fileId);

    // transient index value can depend on disk value because the former is diff to latter
    // it doesn't matter content froze or not: indices might depend on file name too
    removeTransientFileDataFromIndices(nontrivialFileIndexedStates, fileId, file);

    IndexedFileImpl indexedFile = new IndexedFileImpl(file, projectForFile);

    // Apply index contentless indexes in-place
    // For 'normal indices' schedule the file for update and reset stamps for all affected indices (there
    // can be a client that used indices between before and after events, in such case indices are up-to-date due to force update
    // with old content)
    FileTypeManagerEx.getInstanceEx().freezeFileTypeTemporarilyIn(file, () -> {
      FileContent fileContent = new IndexedFileWrapper(indexedFile); // constructor is very light-weight, no need to burden with "lazy"

      // TODO-ank (IJPL-412): use UnindexedFilesFinder.getFileStatus instead
      Set<ID<?, ?>> indexesToInvalidate = new HashSet<>(nontrivialFileIndexedStates);
      boolean hasContentlessIndex = false;
      for (ID<?, ?> indexId : getRequiredIndexes(indexedFile)) {
        if (tryIndexWithoutContent(indexId, file, fileId, fileContent, onlyContentChanged)) {
          hasContentlessIndex = true;
          indexesToInvalidate.remove(indexId); // IndexingStamp has been updated by applier just now
        }
        else {
          indexesToInvalidate.add(indexId);
        }
      }

      if (!indexesToInvalidate.isEmpty()) {
        for (ID<?, ?> indexId : indexesToInvalidate) {
          // TODO-ank: also delete unneeded indexed _data_ here? (currently the data will be deleted during indexing)
          getIndex(indexId).invalidateIndexedStateForFile(fileId);
        }

        myFilesToUpdateCollector.scheduleForUpdate(FileIndexingRequest.updateRequest(file), containingProjects,
                                                   ContainerUtil.union(dirtyQueueProjects, containingProjects));
      }
      else {
        IndexingFlag.setFileIndexed(file, indexingStamp);
      }
      if (!indexesToInvalidate.isEmpty() || hasContentlessIndex) {
        IndexingStamp.flushCache(fileId);
      }
    });
  }

  private boolean canBeIndexed(@NotNull VirtualFile file) {
    return file.isValid() && (file.isDirectory() || !isTooLarge(file));
  }

  // TODO-ank (IJPL-412): use UnindexedFilesFinder.tryIndexWithoutContent instead
  private boolean tryIndexWithoutContent(@NotNull ID<?, ?> indexId,
                                         @NotNull VirtualFile file,
                                         int fileId,
                                         @NotNull FileContent fileContent,
                                         boolean onlyContentChanged) {
    if (needsFileContentLoading(indexId)) {
      return false;
    }
    else if (!onlyContentChanged || indexId == FileTypeIndex.NAME) {
      // Mostly to preserve old behavior and to please the test com.intellij.util.indexing.RequestedToRebuildIndexTest. Rationale:
      //   1. Don't update content-independent indexes if only content has changed - indexes didn't change.
      //   2. FileTypeIndex actually depends on content, but pretends to be content-independent. Update it as well.
      // The test fails because scheduleFileForIndexing is invoked twice from ChangedFilesCollector.processFilesToUpdateInReadAction for
      //   files in state CONTENT_CHANGED+ADDED (once with onlyContentChanged=true, and then with onlyContentChanged=false)
      return updateSingleIndex(indexId, file, fileId, fileContent);
    }
    else {
      return true; // no update needed
    }
  }

  public @Nullable Project findProjectForFileId(int fileId) {
    return myIndexableFilesFilterHolder.findProjectForFile(fileId);
  }

  private @NotNull List<Project> ensureFileBelongsToIndexableFilter(int fileId, @NotNull VirtualFile file) {
    return myIndexableFilesFilterHolder.ensureFileIdPresent(fileId, () -> getContainingProjects(file));
  }

  @NotNull
  Collection<ID<?, ?>> getContentLessIndexes(boolean isDirectory) {
    return isDirectory ? myRegisteredIndexes.getIndicesForDirectories() : myRegisteredIndexes.getNotRequiringContentIndices();
  }

  public @NotNull Collection<ID<?, ?>> getContentDependentIndexes() {
    return myRegisteredIndexes.getRequiringContentIndices();
  }

  void clearUpToDateIndexesForUnsavedOrTransactedDocs() {
    if (!myUpToDateIndicesForUnsavedOrTransactedDocuments.isEmpty()) {
      myUpToDateIndicesForUnsavedOrTransactedDocuments.clear();
    }
  }

  @NotNull
  FileIndexingStateWithExplanation getIndexingState(@NotNull IndexedFile file,
                                                    @NotNull ID<?, ?> indexId,
                                                    @NotNull FileIndexingStamp indexingStamp) {
    return getIndexingState(file, getIndex(indexId), indexingStamp);
  }

  @NotNull
  FileIndexingStateWithExplanation getIndexingState(@NotNull IndexedFile file,
                                                    @NotNull UpdatableIndex<?, ?, ?, ?> index,
                                                    @NotNull FileIndexingStamp indexingStamp) {
    VirtualFile virtualFile = file.getFile();
    if (isMock(virtualFile)) return FileIndexingStateWithExplanation.notIndexed();
    if (IndexingFlag.isFileChanged(file.getFile(), indexingStamp) == IsFileChangedResult.YES) {
      return FileIndexingStateWithExplanation.outdated("File has changed according to IndexingFlag");
    }
    return index.getIndexingStateForFile(((NewVirtualFile)virtualFile).getId(), file);
  }

  public static boolean isMock(VirtualFile file) {
    return !(file instanceof NewVirtualFile);
  }

  public boolean isTooLarge(@NotNull VirtualFile file) {
    return isTooLarge(file, null);
  }

  public boolean isTooLarge(@NotNull VirtualFile file,
                            @Nullable("if content size should be retrieved from a file") Long contentSize) {
    return isTooLarge(file, contentSize, myRegisteredIndexes.getNoLimitCheckFileTypes());
  }

  public void registerIndexableSet(@NotNull IndexableFileSet set, @NotNull Project project) {
    myIndexableSets.add(Pair.create(set, project));
  }

  @SuppressWarnings("removal")
  @Override
  public VirtualFile findFileById(Project project, int id) {
    return ManagingFS.getInstance().findFileById(id);
  }

  private static @Nullable PsiFile findLatestKnownPsiForUncomittedDocument(@NotNull Document doc, @NotNull Project project) {
    return PsiDocumentManager.getInstance(project).getCachedPsiFile(doc);
  }

  void setUpFlusher() {
    ScheduledExecutorService scheduler = AppExecutorUtil.getAppScheduledExecutorService();
    myFlushingTask = new SimpleFlusher(scheduler);
    LOG.info("Using simple flusher for indexes");
  }

  @Override
  public void invalidateCaches() {
    CorruptionMarker.requestInvalidation();
  }

  private static final @NotNull IntPredicate ACCEPT_ALL = (fileId -> true);

  @Override
  @Internal
  public @NotNull IntPredicate getAccessibleFileIdFilter(@Nullable Project project) {
    boolean dumb = ActionUtil.isDumbMode(project);
    if (!dumb) return ACCEPT_ALL;

    if (DumbServiceImpl.ALWAYS_SMART && project != null && UnindexedFilesScannerExecutor.isScanningInProgress(project)) {
      return ACCEPT_ALL;
    }

    DumbModeAccessType dumbModeAccessType = getCurrentDumbModeAccessType(project);
    if (dumbModeAccessType == null) {
      //throw new IllegalStateException("index access is not allowed in dumb mode");
      return ACCEPT_ALL;
    }

    if (dumbModeAccessType == DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE) return ACCEPT_ALL;

    assert dumbModeAccessType == DumbModeAccessType.RELIABLE_DATA_ONLY;
    return fileId -> !myFilesToUpdateCollector.containsFileId(fileId);
  }

  @Override
  public @Nullable IdFilter extractIdFilter(@Nullable GlobalSearchScope scope, @Nullable Project project) {
    if (scope == null) return projectIndexableFiles(project);
    IdFilter filter = extractFileEnumeration(scope);
    if (filter != null) return filter;
    return projectIndexableFiles(ObjectUtils.chooseNotNull(project, scope.getProject()));
  }

  @Override
  @Internal
  public void flushIndexes() {
    for (ID<?, ?> id : getRegisteredIndexes().getState().getIndexIDs()) {
      try {
        getIndex(id).flush();
      }
      catch (StorageException e) {
        throw new RuntimeException(e);
      }
    }
  }

  @Internal
  static <K, V> int getIndexExtensionVersion(@NotNull FileBasedIndexExtension<K, V> extension) {
    int version = extension.getVersion();
    if (extension.traceKeyHashToVirtualFileMapping()) {
      //include traceKeyHashToVirtualFileMapping into index version, because traceKeyHashToVirtualFileMapping change
      // requires either removing of old trace-supporting file(s), or creating and filling up new one(s). Since change
      // of traceKeyHashToVirtualFileMapping is rare -- easier to implement this by just full index rebuild:
      version ^= (1 << 30);
    }
    return version;
  }

  private @Nullable IdFilter extractFileEnumeration(@NotNull GlobalSearchScope scope) {
    VirtualFileEnumeration hint = VirtualFileEnumeration.extract(scope);
    if (hint != null) {
      return new IdFilter() {
        @Override
        public boolean containsFileId(int id) {
          return hint.contains(id);
        }

        @Override
        public String toString() {
          return "IdFilter of " + scope;
        }
      };
    }
    Project project = scope.getProject();
    if (project == null) return null;
    // todo support project only content scope
    return projectIndexableFiles(project);
  }

  private static @NotNull ApplicationMode getIndexApplicationMode() {
    return ourWritingIndexValuesSeparatedFromCounting;
  }

  static @NotNull ApplicationMode getContentIndependentIndexesApplicationMode() {
    return ApplicationMode.SameThreadOutsideReadLock;
  }

  static void setupWritingIndexValuesSeparatedFromCounting() {
    ourWritingIndexValuesSeparatedFromCounting =
      IndexWriter.WRITE_INDEXES_ON_SEPARATE_THREAD ? ApplicationMode.AnotherThread : ApplicationMode.SameThreadOutsideReadLock;
  }

  private static volatile ApplicationMode ourWritingIndexValuesSeparatedFromCounting;

  /** Reports the current pending request boundaries for indexing diagnostics. */
  private static final class IndexingRequestsToOTelMetricsReporter implements AutoCloseable {
    private final FilesToUpdateCollector filesToUpdateCollector;
    private final ObservableLongMeasurement minimumCursorGauge;
    private final ObservableLongMeasurement publishedVersionGauge;
    private final BatchCallback batchCallbackHandle;

    private IndexingRequestsToOTelMetricsReporter(@NotNull FilesToUpdateCollector filesToUpdateCollector) {
      this.filesToUpdateCollector = filesToUpdateCollector;

      Meter meter = TelemetryManager.getInstance().getMeter(Indexes);
      minimumCursorGauge = meter.gaugeBuilder("Indexing.pendingRequests.minimumVisitedVersion").ofLongs().buildObserver();
      publishedVersionGauge = meter.gaugeBuilder("Indexing.pendingRequests.publishedVersion").ofLongs().buildObserver();
      batchCallbackHandle = meter.batchCallback(
        this::reportMetrics,
        minimumCursorGauge,
        publishedVersionGauge
      );
    }

    private void reportMetrics() {
      FilesToUpdateCollector.CursorsRange range = filesToUpdateCollector.rangeOfVersions();
      range.minimumCursor().ifPresent(minimumCursorGauge::record);
      publishedVersionGauge.record(range.publishedVersion());
    }

    @Override
    public void close() {
      batchCallbackHandle.close();
    }
  }

  /// Flush indexes periodically.
  ///
  /// Does some basic precautions against contention: e.g. wait for a period without modifications
  /// and with empty index writing queue -- to avoid competing with other threads using indexes
  private final class SimpleFlusher implements Runnable, AutoCloseable {

    private int lastModCount;
    private final Future<?> scheduledFuture;


    private SimpleFlusher(@NotNull ScheduledExecutorService scheduler) {
      this.scheduledFuture = scheduler.scheduleWithFixedDelay(this, FLUSHING_PERIOD_MS, FLUSHING_PERIOD_MS, MILLISECONDS);
    }

    @Override
    public void run() {
      int currentModCount = myLocalModCount.get();
      try {
        flushAllIndices(lastModCount);
      }
      finally {
        lastModCount = currentModCount;
      }
    }

    private void flushAllIndices(int modCount) {
      if (betterSkipFlushing(modCount)) {
        return;
      }

      if (IndexingStamp.isDirty()) {
        IndexingStamp.flushCaches();
      }

      IndexConfiguration state = getState();
      for (ID<?, ?> indexId : state.getIndexIDs()) {
        if (betterToInterruptFlushingEarly(modCount)) {
          return; // do not interfere with 'main' jobs
        }
        try {
          UpdatableIndex<?, ?, FileContent, ?> index = state.getIndex(indexId);
          if (index != null && index.isDirty()) {
            index.flush();
            Thread.yield();//be nice to others wanting to use indexes
          }
        }
        catch (Throwable e) {
          requestRebuild(indexId, e);
        }
      }
    }

    /** More comprehensive, but also more expensive: called once, at the beginning of flushAllIndices() */
    private boolean betterSkipFlushing(int modCount) {
      //Basically, we're trying to flush 'if idle': i.e., we don't want to flush if somebody actively writes to
      // indexes -- because flush will slow them down, if not stall them -- and (regular) flush is less important
      // than e.g., a current UI task.
      // So we skip/interrupt a flushing if:

      if (betterToInterruptFlushingEarly(modCount)) {
        return true;
      }

      //Scanning/Highlighting is in progress (they actively use IndexingStamps & indexes):
      for (Iterator<@NotNull Project> it = ProjectUtil.getOpenedProjects().iterator(); it.hasNext(); ) {
        Project project = it.next();
        if (project.isDisposed()) {
          continue;
        }

        UnindexedFilesScannerExecutor scannerExecutor = project.getServiceIfCreated(UnindexedFilesScannerExecutor.class);
        if (scannerExecutor != null && Boolean.TRUE.equals(scannerExecutor.isRunning().getValue())) {
          return true;
        }

        DaemonCodeAnalyzer daemonCodeAnalyzer = project.getServiceIfCreated(DaemonCodeAnalyzer.class);
        if (daemonCodeAnalyzer != null && daemonCodeAnalyzer.isRunning()) {//=highlighting
          return true;
        }
      }

      return false;
    }

    /** Cheaper version: could be called frequently */
    private boolean betterToInterruptFlushingEarly(int modCount) {
      //Basically, we're trying to flush 'if idle': i.e., we don't want to flush if somebody actively writes to
      // indexes -- because flush will slow them down, if not stall them -- and (regular) flush is less important
      // than e.g., a current UI task.
      // So we interrupt a flushing if:

      //Any heavy processes are in progress:
      if (HeavyProcessLatch.INSTANCE.isRunning()) {
        return true;
      }
      //There are still some updates in the asynchronous writer queue:
      if (IndexWriter.defaultParallelWriter().writesQueued() > 0) {
        return true;
      }
      //There have been some _updates_ in indexes since the last invocation of this method:
      // (implies that someone else _writes_ to indexes -> better not to interfere)
      if (modCount != myLocalModCount.get()) {
        return true;
      }

      return false;
    }

    @Override
    public void close() {
      scheduledFuture.cancel(false);
    }
  }
}