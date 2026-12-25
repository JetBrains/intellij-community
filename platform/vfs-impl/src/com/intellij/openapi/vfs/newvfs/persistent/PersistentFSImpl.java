// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.concurrency.JobSchedulerImpl;
import com.intellij.core.CoreBundle;
import com.intellij.diagnostic.Activity;
import com.intellij.diagnostic.StartUpMeasurer;
import com.intellij.ide.plugins.DynamicPluginListener;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.notification.NotificationGroup;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.ThrottledLogger;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileTypes.InternalFileType;
import com.intellij.openapi.progress.Cancellation;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.util.PingProgress;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectLocator;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ShutDownTracker;
import com.intellij.openapi.util.SystemInfoRt;
import com.intellij.openapi.util.io.BufferExposingByteArrayInputStream;
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream;
import com.intellij.openapi.util.io.ByteArraySequence;
import com.intellij.openapi.util.io.ContentTooBigException;
import com.intellij.openapi.util.io.FileAttributes;
import com.intellij.openapi.util.io.FileAttributes.CaseSensitivity;
import com.intellij.openapi.util.io.OSAgnosticPathUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.text.Strings;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.PersistentFSConstants;
import com.intellij.openapi.vfs.VFileProperty;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.encoding.EncodingManager;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.openapi.vfs.encoding.Utf8BomOptionProvider;
import com.intellij.openapi.vfs.ex.temp.TempFileSystem;
import com.intellij.openapi.vfs.impl.SymlinksCapableFileSystem;
import com.intellij.openapi.vfs.impl.local.LocalFileSystemBase;
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl;
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem;
import com.intellij.openapi.vfs.newvfs.AsyncEventSupport;
import com.intellij.openapi.vfs.newvfs.AsyncableFileSystem;
import com.intellij.openapi.vfs.newvfs.AttributeInputStream;
import com.intellij.openapi.vfs.newvfs.AttributeOutputStream;
import com.intellij.openapi.vfs.newvfs.BackgroundEventSupport;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable;
import com.intellij.openapi.vfs.newvfs.ChildInfoImpl;
import com.intellij.openapi.vfs.newvfs.CompoundVFileEvent;
import com.intellij.openapi.vfs.newvfs.FileAttribute;
import com.intellij.openapi.vfs.newvfs.FileDeletedException;
import com.intellij.openapi.vfs.newvfs.FileStateUnknownException;
import com.intellij.openapi.vfs.newvfs.NewVirtualFile;
import com.intellij.openapi.vfs.newvfs.NewVirtualFileSystem;
import com.intellij.openapi.vfs.newvfs.RefreshQueue;
import com.intellij.openapi.vfs.newvfs.RefreshSession;
import com.intellij.openapi.vfs.newvfs.VfsImplUtil;
import com.intellij.openapi.vfs.newvfs.events.ChildInfo;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.openapi.vfs.newvfs.impl.CachedFileType;
import com.intellij.openapi.vfs.newvfs.impl.FakeVirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.FsRoot;
import com.intellij.openapi.vfs.newvfs.impl.StubVirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsData;
import com.intellij.openapi.vfs.newvfs.impl.VirtualDirectoryImpl;
import com.intellij.openapi.vfs.newvfs.impl.VirtualFileSystemEntry;
import com.intellij.openapi.vfs.newvfs.persistent.IPersistentFSRecordsStorage.RecordForRead;
import com.intellij.openapi.vfs.newvfs.persistent.IPersistentFSRecordsStorage.RecordReader;
import com.intellij.openapi.vfs.newvfs.persistent.recovery.VFSRecoveryInfo;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager;
import com.intellij.platform.diagnostic.telemetry.PlatformScopesKt;
import com.intellij.platform.diagnostic.telemetry.TelemetryManager;
import com.intellij.serviceContainer.AlreadyDisposedException;
import com.intellij.util.ArrayUtil;
import com.intellij.util.BitUtil;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.ExceptionUtilRt;
import com.intellij.util.SmartList;
import com.intellij.util.Suppressions;
import com.intellij.util.ThreeState;
import com.intellij.util.UriUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresWriteLock;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashingStrategy;
import com.intellij.util.containers.MostlySingularMultiMap;
import com.intellij.util.containers.MultiMap;
import com.intellij.util.io.ReplicatorInputStream;
import io.opentelemetry.api.metrics.BatchCallback;
import io.opentelemetry.api.metrics.Meter;
import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenCustomHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static com.intellij.configurationStore.ReloadingStorageWriteRequestorKt.RELOADING_STORAGE_WRITE_REQUESTOR;
import static com.intellij.notification.NotificationType.WARNING;
import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;
import static com.intellij.openapi.vfs.newvfs.AsyncEventSupport.afterVfsChange;
import static com.intellij.openapi.vfs.newvfs.events.VFileEvent.REFRESH_REQUESTOR;
import static com.intellij.openapi.vfs.newvfs.impl.VfsThreadingUtil.runActionOnBackgroundRegardlessOfCurrentThread;
import static com.intellij.openapi.vfs.newvfs.impl.VfsThreadingUtil.runActionOnEdtRegardlessOfCurrentThread;
import static com.intellij.util.ExceptionUtil.runAllAndCollectExceptions;
import static com.intellij.util.SystemProperties.getBooleanProperty;
import static com.intellij.util.SystemProperties.getIntProperty;
import static com.intellij.util.containers.CollectionFactory.createFilePathMap;
import static com.intellij.util.containers.CollectionFactory.createFilePathSet;
import static com.intellij.util.containers.CollectionFactory.createSmallMemoryFootprintSet;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

@SuppressWarnings("NonDefaultConstructor")
@ApiStatus.Internal
public final class PersistentFSImpl extends PersistentFS implements Disposable {

  private static final Logger LOG = Logger.getInstance(PersistentFSImpl.class);
  private static final ThrottledLogger THROTTLED_LOG = new ThrottledLogger(LOG, SECONDS.toMillis(30));

  private static final int READ_ACCESS_CHECK_NONE = 0;
  private static final int READ_ACCESS_CHECK_REQUIRE_RA_SOFT = 1;
  private static final int READ_ACCESS_CHECK_REQUIRE_RA_HARD = 2;
  private static final int READ_ACCESS_CHECK_REQUIRE_NO_RA = 3;
  private static final int READ_ACCESS_CHECK_KIND = getIntProperty("vfs.read-access-check-kind", READ_ACCESS_CHECK_NONE);

  private static final boolean LOG_NON_CACHED_ROOTS_LIST = getBooleanProperty("PersistentFSImpl.LOG_NON_CACHED_ROOTS_LIST", false);


  private final Application app;

  /** Map[rootUrl -> rootEntry] */
  private final Map<String, VirtualFileSystemEntry> rootsByUrl;
  /**
   * Sometimes PFS got request for the files with lost (missed) roots -- i.e. the roots that are absent in persistence.
   * Looking up the roots in persistent storage is quite expensive, so we don't want to repeat the lookup for the
   * same root, if it was already found to be missed.
   * It shouldn't be a frequently called code, so a plain synchronized collection should be enough.
   */
  private final IntSet missedRootIds = IntSets.synchronize(new IntOpenHashSet());

  private final AtomicBoolean connected = new AtomicBoolean(false);
  private volatile FSRecordsImpl vfsPeer = null;
  private volatile VfsData vfsData = null;

  private final AtomicInteger structureModificationCount = new AtomicInteger();

  private BulkFileListener publisher;
  private BulkFileListenerBackgroundable publisherBackgroundable;

  //=========================== statistics:   ======================================================
  private final AtomicLong fileByIdCacheHits = new AtomicLong();
  private final AtomicLong fileByIdCacheMisses = new AtomicLong();

  private final AtomicLong childByName = new AtomicLong();
  /** How many times folder case-sensitivity was read from underlying FS */
  private final AtomicLong caseSensitivityReads = new AtomicLong();

  private final BatchCallback otelMonitoringHandle;


  public PersistentFSImpl(@NotNull Application app) {
    this.app = app;
    rootsByUrl = SystemInfoRt.isFileSystemCaseSensitive
                 ? new ConcurrentHashMap<>(10, 0.4f, JobSchedulerImpl.getCPUCoresCount())
                 : ConcurrentCollectionFactory.createConcurrentMap(10, 0.4f, JobSchedulerImpl.getCPUCoresCount(),
                                                                   HashingStrategy.caseInsensitive());

    AsyncEventSupport.startListening();
    BackgroundEventSupport.startListening();

    app.getMessageBus().simpleConnect().subscribe(DynamicPluginListener.TOPIC, new DynamicPluginListener() {
      @Override
      public void pluginUnloaded(@NotNull IdeaPluginDescriptor pluginDescriptor, boolean isUpdate) {
        PluginId pluginId = pluginDescriptor.getPluginId();
        String requestor = "unloading [" + pluginId + "] plugin";

        //Remove unregistered file system references: plugin provides no explicit information about FileSystem(s) it is
        // registered, so we scan all the FS roots, and check are they still registered in VirtualFileManager:

        var rootsByUrlCopy = new HashMap<>(rootsByUrl);//to prevent concurrent mods while removing roots in loop
        VirtualFileManager virtualFileManager = VirtualFileManager.getInstance();
        for (Map.Entry<String, VirtualFileSystemEntry> entry : rootsByUrlCopy.entrySet()) {
          VirtualFileSystemEntry root = entry.getValue();
          String protocol = root.getFileSystem().getProtocol();
          if (virtualFileManager.getFileSystem(protocol) == null) {// the file-system likely has been unregistered
            LOG.info("Removing [" + root + "] root from VFS: is file system[" + protocol + "] " +
                     "is not available, (likely) because plugin [" + pluginId + "] is unloaded ");
            //We don't use root.delete() since we don't want to delete any actual files (the FileSystem could even be read-only),
            //we want to drop only the VFS structures behind root's subtree:
            executeDelete(new VFileDeleteEvent(requestor, root));
          }
        }

        //MAYBE RC: we should clean the VFS from entries from abandoned FileSystems not only on plugin unload, but just
        //          on startup? Or regularly?
      }
    });

    connect();

    //TODO RC: clearIdCache do nothing now. Are there ways to force some memory to be freed by VFS still?
    //LowMemoryWatcher.register(this::clearIdCache, this);


    //PersistentFSImpl is an application service, and generally disposed as such, via .dispose().
    // But to be on the safe side -- we added a shutdown task also.
    //
    //'Eager' vs 'regular' shutdown task priority: there are 2 priorities of shutdown tasks: regular and eager
    // (=_Cache_ShutdownTask) -- and eager is executed before others. If an application is shutting down by external
    // signal (i.e. OS demands termination because of reboot), it is worth disposing VFS early, and not waiting for
    // all other services disposed first -- because OS could be impatient, and just kill the app if the termination
    // request is not satisfied in 100-200-500ms -- and we don't want to leave VFS in inconsistent state because of
    // that. Now: it's absolutely crucial to shut down VFS _after_ Indexes regardless of the path to shutdown -- or
    // some data might be lost.
    // BEWARE: VFS and Indexes might throw `AlreadyDisposedException`-s after such eager shutdowns -- and we have to
    // deal with such exceptions in other services: by either suppressing them or wrapping them in (P)CE-s.
    ShutDownTracker.getInstance().registerCacheShutdownTask(this::disconnect);

    otelMonitoringHandle = setupOTelMonitoring(TelemetryManager.getInstance().getMeter(PlatformScopesKt.VFS));

    LOG.info("VFS.MAX_FILE_LENGTH_TO_CACHE: " + PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE);
  }

  @ApiStatus.Internal
  public synchronized void connect() {
    LOG.assertTrue(!connected.get());// vfsPeer could be !=null after disconnect
    vfsData = new VfsData(app, this);
    doConnect();
    PersistentFsConnectionListener.EP_NAME.getExtensionList().forEach(PersistentFsConnectionListener::connectionOpen);
  }

  @ApiStatus.Internal
  public synchronized void disconnect() {
    if (connected.compareAndSet(true, false)) {
      for (PersistentFsConnectionListener listener : PersistentFsConnectionListener.EP_NAME.getExtensionList()) {
        listener.beforeConnectionClosed();
      }

      LOG.info("VFS disconnect started");

      long startedAtNs = System.nanoTime();
      List<? extends Throwable> errorsDuringDisconnect = runAllAndCollectExceptions(
        () -> {
          //Give LFSystem a chance to clear caches/stop file watchers:
          //TODO RC: would be much better to use PersistentFsConnectionListener or alike instead of direct calling
          //         (PFSImpl shouldn't even explicitly know that LocalFileSystem needs cleaning)
          ((LocalFileSystemImpl)LocalFileSystem.getInstance()).onDisconnecting();
        },
        () -> {
          // TODO how to make sure we don't have VirtualFiles left in memory after VFS is disconnected?
          rootsByUrl.clear();
          missedRootIds.clear();
        },
        () -> {
          var vfsPeer = this.vfsPeer;
          if (vfsPeer != null && !vfsPeer.isClosed()) {
            vfsPeer.close();
            //Don't clear this.vfsPeer=null, but leave it as-is: on access-after-close we'll get understandable
            // AlreadyDisposedException with additional diagnostic info -- instead of just NPE.
          }
        },
        () -> {
          vfsData.close();//unregisters listener & stops monitoring
          vfsData = null;
        }
      );
      LOG.info("VFS disconnect completed in " + NANOSECONDS.toMillis(System.nanoTime() - startedAtNs) + " ms.");
      if (!errorsDuringDisconnect.isEmpty()) {
        RuntimeException compoundError = new RuntimeException("VFS disconnect produced errors");
        errorsDuringDisconnect.forEach(compoundError::addSuppressed);
        LOG.error("VFS disconnect produced errors", compoundError);
      }
    }
  }

  private void doConnect() {
    if (connected.compareAndSet(false, true)) {
      Activity activity = StartUpMeasurer.startActivity("connect FSRecords");
      FSRecordsImpl _vfsPeer = FSRecords.connect();
      vfsPeer = _vfsPeer;
      activity.end();

      VFSRecoveryInfo recoveryInfo = _vfsPeer.connection().recoveryInfo();
      List<VFSInitException> recoveredErrors = recoveryInfo.recoveredErrors;
      if (!recoveredErrors.isEmpty()) {
        //refresh the folders there something was 'recovered':
        refreshSuspiciousDirectories(recoveryInfo.directoriesIdsToRefresh());
      }
    }
  }

  private void refreshSuspiciousDirectories(@NotNull IntList directoryIdsToRefresh) {
    if (!directoryIdsToRefresh.isEmpty()) {
      try {
        List<NewVirtualFile> directoriesToRefresh = directoryIdsToRefresh.intStream()
          .mapToObj(dirId -> {
            try {
              return findFileById(dirId);
            }
            catch (Throwable t) {
              LOG.info("Directory to refresh [#" + dirId + "] can't be resolved", t);
              return null;
            }
          })
          .filter(Objects::nonNull)
          .toList();
        RefreshQueue.getInstance().refresh(false, false, null, directoriesToRefresh);
      }
      catch (Throwable t) {
        LOG.warn("Can't refresh recovered directories: " + directoryIdsToRefresh, t);
      }
    }
  }

  @ApiStatus.Internal
  public boolean isConnected() {
    return connected.get();
  }

  private @NotNull BulkFileListener getPublisherEdt() {
    BulkFileListener publisher = this.publisher;
    if (publisher == null) {
      // the field cannot be initialized in constructor, to ensure that lazy listeners won't be created too early
      publisher = app.getMessageBus().syncPublisher(VirtualFileManager.VFS_CHANGES);
      this.publisher = publisher;
    }
    return publisher;
  }

  private @NotNull BulkFileListenerBackgroundable getPublisherBackgroundable() {
    BulkFileListenerBackgroundable publisher = this.publisherBackgroundable;
    if (publisher == null) {
      // the field cannot be initialized in constructor, to ensure that lazy listeners won't be created too early
      publisher = app.getMessageBus().syncPublisher(VirtualFileManager.VFS_CHANGES_BG);
      this.publisherBackgroundable = publisher;
    }
    return publisher;
  }

  @Override
  public void dispose() {
    List<? extends Throwable> errorsDuringDispose = runAllAndCollectExceptions(
      () -> {
        try {
          disconnect();
        }
        catch (ProcessCanceledException e) {
          // Application may be closed before `LocalFileSystem` gets initialized()
          //noinspection IncorrectCancellationExceptionHandling
          LOG.warn("Detected cancellation during dispose of PersistentFS. " +
                   "Application was likely closed before VFS got completely initialized", e.getCause());
          throw e;
        }
      },
      () -> {
        otelMonitoringHandle.close();
      }
    );

    if (!errorsDuringDispose.isEmpty()) {
      RuntimeException compoundError = new RuntimeException("VFS disconnect produced errors");
      errorsDuringDispose.forEach(compoundError::addSuppressed);
      LOG.error("VFS dispose produced errors", compoundError);
    }
  }

  @ApiStatus.Experimental
  @Override
  public void flushPendingUpdates() throws IOException {
    for (AsyncableFileSystem asyncableFileSystem : asyncableFileSystems()) {
      asyncableFileSystem.fsync();
    }
  }

  @ApiStatus.Experimental
  @Override
  public void flushPendingUpdates(@NotNull VirtualFile file) throws IOException {
    if (file.getFileSystem() instanceof @NotNull AsyncableFileSystem afs) {
      afs.fsync(file);
    }
  }

  @ApiStatus.Experimental
  @Override
  public void flushPendingUpdatesOrNotify() {
    try {
      flushPendingUpdates();
    }
    catch (Exception e) {
      rethrowControlFlowException(e);

      LOG.error(".fsync() fails", e );
      NotificationGroup notificationGroup = NotificationGroupManager.getInstance().getNotificationGroup("VFS");
      notificationGroup.createNotification(
          CoreBundle.message("vfs.file.save.async.title"),
          e.getMessage(),
          WARNING
        )
        .setImportant(true)
        .notify(null);
    }
  }

  private static @NotNull Iterable<? extends AsyncableFileSystem> asyncableFileSystems() {
    //TODO RC: list all FileSystems available, and filter AsyncableFileSystems
    LocalFileSystem localFileSystem = LocalFileSystem.getInstance();
    if (localFileSystem instanceof AsyncableFileSystem) {
      return List.of((AsyncableFileSystem)localFileSystem);
    }
    return List.of();
  }

  @Override
  public boolean areChildrenLoaded(@NotNull VirtualFile dir) {
    int flags = vfsPeer.getFlags(fileId(dir));
    return FSRecordsImpl.areAllChildrenCached(flags);
  }

  @Override
  public long getCreationTimestamp() {
    return vfsPeer.getCreationTimestamp();
  }

  public VirtualDirectoryImpl getCachedDir(int id) {
    return vfsData.cachedDir(id);
  }

  @ApiStatus.Internal
  public String getNameByNameId(int nameId) {
    return vfsPeer.getNameByNameId(nameId);
  }

  private static @NotNull NewVirtualFileSystem fileSystemOf(@NotNull VirtualFile file) {
    return (NewVirtualFileSystem)file.getFileSystem();
  }

  @Override
  public boolean wereChildrenAccessed(@NotNull VirtualFile dir) {
    checkReadAccess();
    return vfsPeer.wereChildrenAccessed(fileId(dir));
  }

  @Override
  public String @NotNull [] list(@NotNull VirtualFile file) {
    checkReadAccess();

    List<? extends ChildInfo> children = listAll(file);
    return ContainerUtil.map2Array(children, String.class, info -> info.getName().toString());
  }

  @Override
  public String @NotNull [] listPersisted(@NotNull VirtualFile parent) {
    checkReadAccess();

    int parentId = fileId(parent);
    ListResult childrenList = vfsPeer.list(parentId);
    return ContainerUtil.map2Array(childrenList.children, String.class, info -> info.getName().toString());
  }


  /** @return list of dir's children: either already cached in VFS or from an actual FS (and cache them then) */
  @Override
  @ApiStatus.Internal
  public @Unmodifiable @NotNull List<? extends ChildInfo> listAll(@NotNull VirtualFile dir) {
    return listAllChildren(dir).children();
  }

  /// The children of a directory, and whether they are all its children
  @ApiStatus.Internal
  public record DirectoryChildren(@Unmodifiable @NotNull List<? extends ChildInfo> children, boolean complete) {}

  /// [#listAll] that also tells whether the answer is complete. It is not complete if the FS cannot list `dir` now:
  /// then the answer is the children known so far, and the directory is not marked as having all its children cached
  @ApiStatus.Internal
  public @NotNull PersistentFSImpl.DirectoryChildren listAllChildren(@NotNull VirtualFile dir) {
    checkReadAccess();

    int dirId = fileId(dir);
    ListResult childrenList = vfsPeer.list(dirId);
    if (childrenList.allChildrenCached()) {
      return new DirectoryChildren(childrenList.children, /*complete: */ true);
    }

    //children are not (all) cached yet: request the actual children from FS, and cache them:

    NewVirtualFileSystem fs = fileSystemOf(dir);
    boolean caseSensitive = dir.isCaseSensitive();
    //MAYBE RC: .list()/.listWithAttributes() use DiskQueryRelay offloading under the hood -- which seems useless
    //          here, because it seems there is no cancellability deep in VFS anyway, and DiskQueryRelay offloading
    //          only occurs an overhead
    String[] childrenNames;
    Map<String, FileAttributes> childrenWithAttributes;
    if (fs instanceof BatchingFileSystem batchingFileSystem) {
      childrenWithAttributes = listWithAttributesOrNull(batchingFileSystem, dir);
      if (childrenWithAttributes == null) {
        // an unknown listing is not an empty one: keep the children as they are, and do not mark them all cached
        return new DirectoryChildren(childrenList.children, /*complete: */ false);
      }
      childrenNames = VfsUtil.filterNames(ArrayUtil.toStringArray(childrenWithAttributes.keySet()));
    }
    else {
      childrenWithAttributes = null;
      childrenNames = VfsUtil.filterNames(fs.list(dir));
    }

    //MAYBE RC: the .update() below could be re-implemented as read-modify-write, to reduce lock duration.
    //          1. request current directory content in first read-only .update()
    //          2. calculate the difference, request information about new children from FSes (IO) -- outside the lock
    //          3. second .update() modifies directory content speculatively, checking !current.childrenWereChangedSinceLast(vfs)
    //          4. retry if check in (3) fails
    //          ...but with wider adoption of BatchingFileSystem it become less beneficial, since for BatchingFS most IO
    //          (and DiskQueryRelay waiting) is done before the locked region anyway?

    //TODO RC: there are few places in this class .update() is used to update a hierarchy, but there is no consistency
    //         in how those updates are organised: in some cases (events processing) real FS queries and makeChildRecord()
    //         calls are made _inside_ the .update(), i.e. inside the .update()'s lock -- as it is done here.
    //         But in other cases FS requests and corresponding makeChildRecord() calls are done outside the .update() and
    //         it's lock.
    //         This is quite misleading, it makes unclear that is the consistency model of that hierarchy update -- looks like
    //         in some cases we rely on external WA/RA, while in other cases we don't rel on it.
    //         (See also an overall VFS thread-safety rant in FSRecordsImpl)

    //RC: interestingly, here we only _add_ childrenNames returned by FS to the children already in the directory, but
    //    never remove the children that _were_ in the directory, even if FS reports they are not there anymore.
    //    It seems logical to remove those children from the directory, but we don't do that -- why?
    //    Maybe it is because we'll need to remove (=mark deleted) those children, and hence issue a notification(s) about
    //    that -- something we don't want to do here?
    ListResult savedChildren = vfsPeer.update(
      dir,
      dirId,
      current -> {
        List<? extends ChildInfo> currentChildren = current.children;
        if (childrenNames.length == 0 && !currentChildren.isEmpty()) {
          return current;
        }
        // preserve current children which match childrenNames (to have stable id)
        // (on case-insensitive systems, replace those from current with case-changes ones from childrenNames preserving the id)
        // add those from childrenNames which are absent from current
        Set<String> childrenNamesToAdd = createFilePathSet(childrenNames, caseSensitive);
        for (ChildInfo currentChild : currentChildren) {
          childrenNamesToAdd.remove(currentChild.getName().toString());
        }
        if (childrenNamesToAdd.isEmpty()) {
          return current;
        }

        List<ChildInfo> childrenToAdd = childrenWithAttributes != null ? //i.e. (fs is BatchingFileSystem)
                                        createNewChildrenRecords(dir, childrenNamesToAdd, childrenWithAttributes, fs) :
                                        createNewChildrenRecords(dir, childrenNamesToAdd, fs);

        // some clients (e.g. RefreshWorker) expect subsequent list() calls to return equal arrays, so we must
        // provide a stable order:
        childrenToAdd.sort(ChildInfo.BY_ID);
        return current.merge(vfsPeer, childrenToAdd, caseSensitive);
      },
      /*setAllChildrenCached: */ true  //=we're sure we load all the children at this point
    );

    return new DirectoryChildren(savedChildren.children, /*complete: */ true);
  }

  /// @return the children of `dir` with their attributes, or null if the FS cannot list `dir` now
  private static @Nullable Map<String, FileAttributes> listWithAttributesOrNull(@NotNull BatchingFileSystem fs, @NotNull VirtualFile dir) {
    try {
      return fs.listWithAttributes(dir);
    }
    catch (FileStateUnknownException e) {
      // the error ends here, and the FS that threw it does not have to log it
      THROTTLED_LOG.info("listWithAttributes: the listing failed, the directory keeps the children known so far: " + dir + ": " + e.getMessage());
      return null;
    }
  }

  private @NotNull List<ChildInfo> createNewChildrenRecords(@NotNull VirtualFile dir,
                                                            @NotNull Set<String> childrenNamesToAdd,
                                                            @NotNull NewVirtualFileSystem fs) {
    List<ChildInfo> childrenToAdd = new ArrayList<>(childrenNamesToAdd.size());
    Map<String, ChildInfo> justCreated = createFilePathMap(childrenNamesToAdd.size(), dir.isCaseSensitive());
    int dirId = fileId(dir);
    for (String newChildName : childrenNamesToAdd) {
      Pair<@NotNull FileAttributes, String> childData = getChildData(fs, dir, newChildName, null, null);
      if (childData != null) {
        //TODO RC: we use a map here to prevent duplicates -- but we still add those duplicates to childrenToAdd
        //         -- what's the point?
        ChildInfo newChild = justCreated.computeIfAbsent(
          newChildName,
          _newChildName -> makeChildRecord(dir, dirId, _newChildName, childData, fs, null, false)
        );
        childrenToAdd.add(newChild);
      }
    }
    return childrenToAdd;
  }

  private @NotNull List<ChildInfo> createNewChildrenRecords(@NotNull VirtualFile dir,
                                                            @NotNull Set<String> childrenNamesToAdd,
                                                            @NotNull Map<String, FileAttributes> childrenWithAttributes,
                                                            @NotNull NewVirtualFileSystem fs) {
    List<ChildInfo> childrenToAdd = new ArrayList<>(childrenNamesToAdd.size());
    Map<String, ChildInfo> justCreated = createFilePathMap(childrenNamesToAdd.size(), dir.isCaseSensitive());
    int dirId = fileId(dir);
    for (String newChildName : childrenNamesToAdd) {
      FileAttributes childAttrs = childrenWithAttributes.get(newChildName);
      String symLinkTarget = childAttrs.isSymLink() ?
                             fs.resolveSymLink(new FakeVirtualFile(dir, newChildName)) :
                             null;

      //inlined getChildData(fs, dir, newChildName, childAttrs, symLinkTarget):
      Pair<FileAttributes, String> childData = new Pair<>(childAttrs, symLinkTarget);

      //TODO RC: we use a map here to prevent duplicates -- but we still add those duplicates to childrenToAdd
      //         -- what's the point?
      //MAYBE RC: duplicates may indicate wrongly-detected dir.caseSensitivity -- so we should consider re-detect it?
      ChildInfo newChild = justCreated.computeIfAbsent(
        newChildName,
        _newChildName -> makeChildRecord(dir, dirId, _newChildName, childData, fs, null, false)
      );
      childrenToAdd.add(newChild);
    }

    return childrenToAdd;
  }

  @Override
  public @Nullable AttributeInputStream readAttribute(@NotNull VirtualFile file, @NotNull FileAttribute att) {
    checkReadAccess();

    return vfsPeer.readAttribute(fileId(file), att);
  }

  @Override
  public @NotNull AttributeOutputStream writeAttribute(@NotNull VirtualFile file,
                                                       @NotNull FileAttribute attribute) {
    //TODO RC: ThreadingAssertions.assertWriteAccess();
    return vfsPeer.writeAttribute(fileId(file), attribute);
  }

  private @NotNull InputStream readContentById(int contentId) {
    return vfsPeer.readContentById(contentId);
  }

  private @NotNull OutputStream writeContent(@NotNull VirtualFile file,
                                             boolean contentOfFixedSize) {
    ThreadingAssertions.assertWriteAccess();
    return vfsPeer.writeContent(fileId(file), contentOfFixedSize);
  }

  @Override
  public int storeUnlinkedContent(byte @NotNull [] bytes) throws ContentTooBigException {
    //TODO RC: ThreadingAssertions.assertWriteAccess() ?
    return vfsPeer.writeContentRecord(new ByteArraySequence(bytes));
  }

  @SuppressWarnings("removal")
  @Override
  public int getModificationCount(@NotNull VirtualFile file) {
    return vfsPeer.getModCount(fileId(file));
  }

  @Override
  public int getStructureModificationCount() {
    return structureModificationCount.get();
  }

  public void incStructuralModificationCount() {
    structureModificationCount.incrementAndGet();
  }

  @Override
  public long getDirtyFilesModCount() {
    // the count belongs to the in-memory cache of files, so a disconnected VFS has none
    var vfsData = this.vfsData;
    return vfsData == null ? 0 : vfsData.dirtyFilesModCount();
  }

  @Override
  public int getFilesystemModificationCount() {
    return vfsPeer.getPersistentModCount();
  }

  /** @return `nameId` > 0 if write was actually done, -1 if write was bypassed */
  private int writeRootFields(int rootId,
                              @NotNull String name,
                              boolean caseSensitive,
                              @NotNull FileAttributes attributes) {
    assert rootId > 0 : rootId;
    //RC: why we reject the changes in those 2 cases -- what is special with loaded children or
    //    same-name?
    //    A guess: we call the method from findRoot() -- always, even if the root already exists in
    //    persistence -- but we don't want to really overwrite root fields every time -- so we skip
    //    the write here by comparing names?
    if (!name.isEmpty()) {
      if (Comparing.equal(name, vfsPeer.getName(rootId), caseSensitive)) {
        // TODO RC: what if name doesn't change -- but root _attributes_ do? Handle this case also
        return -1;
      }
    }
    else {
      int flags = vfsPeer.getFlags(rootId);
      if (FSRecordsImpl.areAllChildrenCached(flags)) {
        return -1; // TODO: hack
      }
    }

    return vfsPeer.updateRecordFields(rootId, FSRecords.NULL_FILE_ID, attributes, name, /* cleanAttributeRef: */ false);
  }


  @Override
  public @Attributes int getFileAttributes(int id) {
    assert id > 0;
    return vfsPeer.getFlags(id);
  }

  @Override
  public boolean isDirectory(@NotNull VirtualFile file) {
    return isDirectory(getFileAttributes(fileId(file)));
  }

  @Override
  public boolean exists(@NotNull VirtualFile fileOrDirectory) {
    return fileOrDirectory.exists();
  }

  @Override
  public long getTimeStamp(@NotNull VirtualFile file) {
    return vfsPeer.getTimestamp(fileId(file));
  }

  @Override
  public void setTimeStamp(@NotNull VirtualFile file, long modStamp) throws IOException {
    int id = fileId(file);
    vfsPeer.setTimestamp(id, modStamp);
    fileSystemOf(file).setTimeStamp(file, modStamp);
  }

  private static int fileId(@NotNull VirtualFile file) {
    return ((VirtualFileWithId)file).getId();
  }

  @Override
  public boolean isSymLink(@NotNull VirtualFile file) {
    return isSymLink(getFileAttributes(fileId(file)));
  }

  @Override
  public String resolveSymLink(@NotNull VirtualFile file) {
    return vfsPeer.readSymlinkTarget(fileId(file));
  }

  @Override
  public boolean isWritable(@NotNull VirtualFile file) {
    return !BitUtil.isSet(getFileAttributes(fileId(file)), Flags.IS_READ_ONLY);
  }

  @Override
  public boolean isHidden(@NotNull VirtualFile file) {
    return BitUtil.isSet(getFileAttributes(fileId(file)), Flags.IS_HIDDEN);
  }

  @Override
  public void setWritable(@NotNull VirtualFile file,
                          boolean writableFlag) throws IOException {
    ThreadingAssertions.assertWriteAccess();
    fileSystemOf(file).setWritable(file, writableFlag);
    boolean oldWritable = isWritable(file);
    if (oldWritable != writableFlag) {
      processEvent(new VFilePropertyChangeEvent(this, file, VirtualFile.PROP_WRITABLE, oldWritable, writableFlag));
    }
  }

  /**
   * @return data about the child with childName -- either in VFS persistent cache or in the actual file system fs (and cache
   * this information, if not yet cached)
   */
  //@GuardedBy(parent.directoryData)
  @Override
  @ApiStatus.Internal
  public ChildInfo findChildInfo(@NotNull VirtualFile parent,
                                 @NotNull String childName,
                                 @NotNull NewVirtualFileSystem fs) {
    checkReadAccess();

    int parentId = fileId(parent);
    Ref<ChildInfo> foundChildRef = new Ref<>();

    Function<ListResult, ListResult> convertor = children -> {
      ChildInfo child = findExistingChildInfo(children.children, childName, parent.isCaseSensitive());
      if (child != null) {
        foundChildRef.set(child);
        return children;
      }

      //MAYBE RC: why do we access FS on lookup? maybe it is better to look only VFS (i.e. snapshot), and issue
      //          refresh request if children is not loaded -- and rely on automatic refresh to update VFS if
      //          actual FS children are changed?
      //          This way here we'll have read-only scan without concurrent modification problems
      //          I.e. the whole code below is (seems to be) just a 'small local refresh' -- executed during
      //          children lookup, under the VFS lock.
      //          I really want to remove it entirely, and just rely on automatic/explicit refresh, but seems like
      //          there is a lot to do to implement this: i.e. an attempt to skip this 'local refresh' fails tests
      Pair<@NotNull FileAttributes, String> childData = getChildData(fs, parent, childName, null, null);
      if (childData == null) {
        return children;
      }
      //[childData != null]
      // => file DOES exist
      // => We haven't found it yet because either look up the wrong name
      //    or it is the new file, and VFS hasn't received the update yet

      String canonicalName;
      if (parent.isCaseSensitive()) {
        canonicalName = childName;
      }
      else {
        canonicalName = fs.getCanonicallyCasedName(new FakeVirtualFile(parent, childName));
        if (Strings.isEmptyOrSpaces(canonicalName)) {
          return children;
        }

        if (!childName.equals(canonicalName)) {
          child = findExistingChildInfo(children.children, canonicalName, /*caseSensitive: */ false);
        }
      }

      if (child == null) {
        child = makeChildRecord(parent, parentId, canonicalName, childData, fs, null, false);
        foundChildRef.set(child);
        return children.insert(child);
      }
      else {
        foundChildRef.set(child);
        return children;
      }
    };

    vfsPeer.update(parent, parentId, convertor, /*setAllChildrenCached: */ false);
    return foundChildRef.get();
  }

  /**
   * @param caseSensitive is containing folder case-sensitive?
   * @return child from children list, with a given childName, with case sensitivity given by parent
   */
  private ChildInfo findExistingChildInfo(@NotNull List<? extends ChildInfo> children,
                                          @NotNull String childName,
                                          boolean caseSensitive) {
    if (children.isEmpty()) {
      return null;
    }

    // fast path: lookup child by nameId, which is equivalent to case-sensitive name comparison:
    var vfs = vfsPeer;
    int nameId = vfs.getNameId(childName);
    for (ChildInfo info : children) {
      if (nameId == info.getNameId()) {
        return info;
      }
    }

    //if parent is !case-sensitive -- repeat lookup, now by actual name, with case-insensitive comparison:
    if (!caseSensitive) {
      for (ChildInfo info : children) {
        if (Comparing.equal(childName, vfs.getNameByNameId(info.getNameId()),  /* caseSensitive: */ false)) {
          return info;
        }
      }
    }
    return null;
  }

  @Override
  public long getLength(@NotNull VirtualFile file) {
    int fileId = fileId(file);

    //speculate: read under read-lock assuming length is already cached:
    long length = vfsPeer.readRecordFields(fileId, record -> {
      int flags = record.getFlags();
      boolean mustReloadLength = BitUtil.isSet(flags, Flags.MUST_RELOAD_LENGTH);
      long cachedLength = record.getLength();
      if (!mustReloadLength && cachedLength >= 0) {
        return cachedLength;
      }
      return -1L;
    });
    if (length >= 0) {
      return length;
    }

    //speculation failed: re-read, and update cache:
    NewVirtualFileSystem fileSystem = fileSystemOf(file);
    //1) do IO outside lock 2) some FileSystems (e.g. ArchiveFileSystem) .getLength() impl can call other VirtualFile.getLength(),
    // which creates a possibility for deadlock, if lock segments happen to be the same. The downside is that we call
    // getLength() even if the length is already set by racing thread -- but that should be a rare case, so ignore it
    long actualLength = fileSystem.getLength(file);

    long[] lengthRef = new long[1];
    vfsPeer.updateRecordFields(fileId, record -> {
      int flags = record.getFlags();
      boolean mustReloadLength = BitUtil.isSet(flags, Flags.MUST_RELOAD_LENGTH);
      long cachedLength = record.getLength();
      if (!mustReloadLength && cachedLength >= 0) {
        lengthRef[0] = cachedLength;
        return false;
      }

      record.setLength(actualLength);
      record.removeFlags(Flags.MUST_RELOAD_LENGTH);

      lengthRef[0] = actualLength;
      return true;
    });
    return lengthRef[0];
  }

  @Override
  public long getLastRecordedLength(@NotNull VirtualFile file) {
    int id = fileId(file);
    return vfsPeer.getLength(id);
  }

  @Override
  @RequiresWriteLock
  public @NotNull VirtualFile copyFile(Object requestor,
                                       @NotNull VirtualFile file,
                                       @NotNull VirtualFile parent,
                                       @NotNull String name) throws IOException {
    ThreadingAssertions.assertWriteAccess();

    fileSystemOf(file).copyFile(requestor, file, parent, name);

    RefreshSession session = RefreshQueue.getInstance().createSession(false, false, null);
    session.addCopyFile(parent, name, file, requestor);
    session.launch();

    VirtualFile child = parent.findChild(name);
    if (child == null) {
      throw new IOException("Cannot create child");
    }
    return child;
  }

  @RequiresWriteLock
  @Override
  public @NotNull VirtualFile createChildDirectory(Object requestor,
                                                   @NotNull VirtualFile parent,
                                                   @NotNull String childDirectoryName) throws IOException {
    ThreadingAssertions.assertWriteAccess();

    fileSystemOf(parent).createChildDirectory(requestor, parent, childDirectoryName);

    processEvent(new VFileCreateEvent(requestor, parent, childDirectoryName, true, null, null, ChildInfo.EMPTY_ARRAY));
    VFileEvent caseSensitivityEvent = determineCaseSensitivityAndPrepareUpdate(parent, childDirectoryName);
    if (caseSensitivityEvent != null) {
      processEvent(caseSensitivityEvent);
    }

    VirtualFile child = parent.findChild(childDirectoryName);
    if (child == null) {
      throw new IOException("Cannot create child directory '" + childDirectoryName + "' at " + parent.getPath());
    }
    return child;
  }

  @Override
  @RequiresWriteLock
  public @NotNull VirtualFile createChildFile(Object requestor,
                                              @NotNull VirtualFile parent,
                                              @NotNull String childName) throws IOException {
    ThreadingAssertions.assertWriteAccess();

    fileSystemOf(parent).createChildFile(requestor, parent, childName);

    processEvent(new VFileCreateEvent(requestor, parent, childName, false, null, null, null));
    VFileEvent caseSensitivityEvent = determineCaseSensitivityAndPrepareUpdate(parent, childName);
    if (caseSensitivityEvent != null) {
      processEvent(caseSensitivityEvent);
    }

    VirtualFile child = parent.findChild(childName);
    if (child == null) {
      throw new IOException("Cannot create child file '" + childName + "' at " + parent.getPath());
    }
    var fileType = child.getFileType();
    if (child.getCharset().equals(StandardCharsets.UTF_8) &&
        !fileType.isBinary() &&
        !(fileType instanceof InternalFileType) &&
        isUtf8BomRequired(child)) {
      child.setBOM(CharsetToolkit.UTF8_BOM);
    }
    return child;
  }

  private static boolean isUtf8BomRequired(@NotNull VirtualFile file) {
    for (Utf8BomOptionProvider encodingProvider : Utf8BomOptionProvider.EP_NAME.getExtensionList()) {
      ThreeState decision = encodingProvider.getBOMDecisionForNewUtf8File(file);
      if (decision != ThreeState.UNSURE) {
        return decision.toBoolean();
      }
    }
    Project project = ProjectLocator.getInstance().guessProjectForFile(file);
    EncodingManager encodingManager = project == null ? EncodingManager.getInstance() : EncodingProjectManager.getInstance(project);
    return encodingManager.shouldAddBOMForNewUtf8File();
  }

  @Override
  @RequiresWriteLock
  public void deleteFile(Object requestor, @NotNull VirtualFile file) throws IOException {
    ThreadingAssertions.assertWriteAccess();

    NewVirtualFileSystem fs = fileSystemOf(file);
    fs.deleteFile(requestor, file);
    if (!fs.exists(file)) {
      processEvent(new VFileDeleteEvent(requestor, file));
    }
  }

  @RequiresWriteLock
  @Override
  public void renameFile(Object requestor,
                         @NotNull VirtualFile file,
                         @NotNull String newName) throws IOException {
    ThreadingAssertions.assertWriteAccess();

    fileSystemOf(file).renameFile(requestor, file, newName);
    String oldName = file.getName();
    if (!newName.equals(oldName)) {
      processEvent(new VFilePropertyChangeEvent(requestor, file, VirtualFile.PROP_NAME, oldName, newName));
    }
  }

  /** {@inheritDoc} */
  @Override
  public byte @NotNull [] contentsToByteArray(@NotNull VirtualFile file) throws IOException {
    // We _should_ cache every local file's content, because the local history feature and Perforce offline mode depend on the cache
    // But caching of readOnly (which 99% means 'archived') file content is useless
    boolean cacheContent = !fileSystemOf(file).isReadOnly();
    return contentsToByteArray(file, cacheContent);
  }

  /** {@inheritDoc} */
  @Override
  public byte @NotNull [] contentsToByteArray(@NotNull VirtualFile file, boolean mayCacheContent) throws IOException {
    checkReadAccess();

    int fileId = fileId(file);

    LengthAndContentIdReader reader = vfsPeer.readRecordFields(fileId, new LengthAndContentIdReader());
    long length = reader.length;
    int contentRecordId = reader.contentRecordId;


    if (contentRecordId <= 0) {
      NewVirtualFileSystem fs = fileSystemOf(file);

      byte[] content = fs.contentsToByteArray(file);

      if (mayCacheContent && shouldCacheFileContentInVFS(content.length)) {
        updateContentForFile(fileId, new ByteArraySequence(content));
      }
      else {
        //just actualise the length:
        vfsPeer.updateRecordFields(fileId, record -> {
          boolean lengthChanged = record.setLength(content.length);
          int oldFlags = record.getFlags();
          int flags = oldFlags & ~Flags.MUST_RELOAD_LENGTH;
          boolean flagsChanged = record.setFlags(flags);
          return lengthChanged || flagsChanged;
        });
      }

      return content;
    }

    //VFS content storage is append-only, hence doesn't need lock for reading:
    try (InputStream contentStream = vfsPeer.readContentById(contentRecordId)) {
      assert length >= 0 : file;
      return contentStream.readNBytes((int)length);
    }
    catch (IOException e) {
      throw vfsPeer.handleError(e);
    }
  }

  private void updateContentId(int fileId,
                               int newContentRecordId,
                               int newContentLength) {
    vfsPeer.updateRecordFields(fileId, record -> {
      //MAYBE RC: should we keep MUST_RELOAD_CONTENT if newContentRecordId == 0?
      record.removeFlags(Flags.MUST_RELOAD_LENGTH | Flags.MUST_RELOAD_CONTENT);
      record.setContentRecordId(newContentRecordId);
      record.setLength(newContentLength);
      return true;
    });
  }

  @Override
  public byte @NotNull [] contentsToByteArray(int contentId) throws IOException {
    //noinspection resource
    return readContentById(contentId).readAllBytes();
  }

  @Override
  public @NotNull InputStream getInputStream(@NotNull VirtualFile file) throws IOException {
    checkReadAccess();

    int fileId = fileId(file);
    NewVirtualFileSystem fs = fileSystemOf(file);

    final class Result {
      private long actualFileLength;
      private boolean mustReloadContent;
      private int contentRecordId;
    }

    Result result = new Result();

    vfsPeer.updateRecordFields(fileId, record -> {
      long vfsStoredLength = record.getLength();
      int contentRecordId = record.getContentRecordId();
      int flags = record.getFlags();
      boolean mustReloadLength = BitUtil.isSet(flags, Flags.MUST_RELOAD_LENGTH);
      boolean mustReloadContent = BitUtil.isSet(flags, Flags.MUST_RELOAD_CONTENT);
      boolean lengthIsInvalid = mustReloadLength || (vfsStoredLength == -1);

      result.mustReloadContent = mustReloadContent;
      result.contentRecordId = contentRecordId;
      result.actualFileLength = vfsStoredLength;

      if (lengthIsInvalid) {
        //TODO RC: this branch is the only reason for update() instead of read() -- maybe it is better to upgrade the lock
        //         only when we fall here, instead of acquire write lock from the start? (StampedLock allows upgrades)
        //TODO RC: it is not a good idea to request length from actual FS (IO) being under write lock -- but that else could
        //         we do here? we need exclusive lock to prevent other threads from updating
        result.actualFileLength = fs.getLength(file);
        record.setLength(result.actualFileLength);
        record.removeFlags(Flags.MUST_RELOAD_LENGTH);
        return true;
      }

      return false;
    });

    InputStream contentStream;
    if (result.contentRecordId <= 0 || result.mustReloadContent) {
      InputStream fileStream = fs.getInputStream(file);
      if (shouldCacheFileContentInVFS(result.actualFileLength)) {
        contentStream = createReplicatorAndStoreContent(file, fileStream, result.actualFileLength);
      }
      else {
        contentStream = fileStream;
      }
    }
    else {
      contentStream = vfsPeer.readContentById(result.contentRecordId);
    }

    return contentStream;
  }

  private static boolean shouldCacheFileContentInVFS(long fileLength) {
    return fileLength <= PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE;
  }

  private @NotNull InputStream createReplicatorAndStoreContent(@NotNull VirtualFile file,
                                                               @NotNull InputStream nativeStream,
                                                               long fileLength) throws IOException {
    if (nativeStream instanceof BufferExposingByteArrayInputStream byteStream) {
      // optimization
      byte[] bytes = byteStream.getInternalBuffer();
      storeContentToStorage(fileLength, file, bytes, bytes.length);
      return nativeStream;
    }
    BufferExposingByteArrayOutputStream cache = new BufferExposingByteArrayOutputStream((int)fileLength);
    return new ReplicatorInputStream(nativeStream, cache) {
      boolean isClosed;

      @Override
      public void close() throws IOException {
        if (!isClosed) {
          try {
            boolean isEndOfFileReached = false;
            try {
              isEndOfFileReached = available() < 0 || read() == -1;
            }
            catch (Exception ignored) {
              //DO NOT use rethrowControlFlowException() -- close should not (re)throw cancellation, in general.
              // But there is more specific reason for not doing that: if it is a coroutine underneath, and it is canceled
              // => such a coroutine throws _same instance_ of CE every time it is touched. Such a same-instance-throwing
              // interacts badly with try-with-resource flow: if the main body terminates with exception (=mainEx), the
              // exception thrown during .close() is appended to mainEx.addSuppressed() -- which is, in case of cancellation
              // exceptions is mainEx.addSuppressed(mainEx /* thrown again in close */) => IllegalArgumentException('Self-suppression
              // not permitted')
            }
            finally {
              super.close();
            }

            if (isEndOfFileReached) {
              storeContentToStorage(fileLength, file, cache.getInternalBuffer(), cache.size());
            }
          }
          finally {
            isClosed = true;
          }
        }
      }
    };
  }

  private void storeContentToStorage(long fileLength,
                                     @NotNull VirtualFile file,
                                     byte @NotNull [] bytes,
                                     int byteLength) throws IOException, ContentTooBigException {
    int fileId = fileId(file);

    if (byteLength == fileLength) {
      ByteArraySequence newContent = new ByteArraySequence(bytes, 0, byteLength);
      updateContentForFile(fileId, newContent);
    }
    else {
      doCleanPersistedContent(fileId);
    }
  }

  private void updateContentForFile(int fileId,
                                    @NotNull ByteArraySequence newContent) throws ContentTooBigException {
    //VFS content storage is append-only, hence storing could be done outside the lock:
    int newContentId;
    try {
      newContentId = vfsPeer.writeContentRecord(newContent);
    }
    catch (ContentTooBigException e) {
      LOG.warn("file[" + fileId + "]: content[" + newContent.length() + "b uncompressed] is too big -- don't store it in VFS", e);
      newContentId = 0;
    }

    updateContentId(fileId, newContentId, newContent.length());
  }

  /**
   * Puts the {@code content} into the VFS content cache of the {@code file}, and clears the
   * {@link Flags#MUST_RELOAD_CONTENT} flag. The next reader then gets the content from the cache, and does not
   * read the file again.
   *
   * @return true if the VFS cached the content. On false the cache keeps its previous state, and the next reader
   * reads the file again.
   */
  @ApiStatus.Internal
  public boolean cacheFileContent(@NotNull VirtualFile file, byte @NotNull [] content) {
    ThreadingAssertions.assertWriteAccess();

    if (!shouldCacheFileContentInVFS(content.length) || fileSystemOf(file).isReadOnly()) {
      return false;
    }

    int fileId = fileId(file);
    long recordedLength = vfsPeer.readRecordFields(fileId, new LengthAndContentIdReader()).length;
    if (recordedLength != content.length) {
      //the file changed again after the caller read it, or the length is unknown
      return false;
    }

    updateContentForFile(fileId, new ByteArraySequence(content));
    return true;
  }

  /** Method is obsolete, migrate to {@link #contentHashIfStored(VirtualFile)} instance method */
  @TestOnly
  @ApiStatus.Obsolete
  public static byte @Nullable [] getContentHashIfStored(@NotNull VirtualFile file) {
    return FSRecords.getInstance().getContentHash(fileId(file));
  }

  @TestOnly
  public byte @Nullable [] contentHashIfStored(@NotNull VirtualFile file) {
    return FSRecords.getInstance().getContentHash(fileId(file));
  }

  @Override
  public @NotNull OutputStream getOutputStream(@NotNull VirtualFile file, Object requestor, long modStamp, long timeStamp) {
    return new ByteArrayOutputStream() {
      private boolean closed; // protection against user calling .close() twice

      @Override
      public void close() throws IOException {
        if (closed) return;
        super.close();

        ThreadingAssertions.assertWriteAccess();

        try (AccessToken ignored = nonCancellableEventProcessing()) {
          long oldLength = getLastRecordedLength(file);
          VFileContentChangeEvent event = new VFileContentChangeEvent(
            requestor, file, file.getModificationStamp(), modStamp, file.getTimeStamp(), -1, oldLength, count
          );
          List<VFileEvent> events = List.of(event);
          fireBeforeEvents(getPublisherEdt(), getPublisherBackgroundable(), events);

          NewVirtualFileSystem fs = fileSystemOf(file);
          try {
            if (shouldCacheFileContentInVFS(count)) {
              // `FSRecords.ContentOutputStream` is already buffered => no need to wrap in `BufferedStream`
              try (OutputStream persistenceStream = writeContent(file, /*contentOfFixedSize: */ fs.isReadOnly())) {
                persistenceStream.write(buf, 0, count);
              }
            }
            else {
              cleanPersistedContent(fileId(file));//so next turn content will be loaded from FS again
            }
          }
          finally {
            writeToDisk(fs, event, events);
          }
        }
      }

      private void writeToDisk(@NotNull NewVirtualFileSystem fs,
                               @NotNull VFileContentChangeEvent event,
                               @NotNull List<VFileEvent> events) throws IOException {
        boolean writeFails = false;
        try (OutputStream ioFileStream = fs.getOutputStream(file, requestor, modStamp, timeStamp)) {
          ioFileStream.write(buf, 0, count);
        }
        catch (Throwable t) {
          writeFails = true;
          throw t;
        }
        finally {
          closed = true;

          FileAttributes attributes = fs.getAttributes(file);
          // due to FS rounding, the timestamp of the file can differ from the timeStamp just set => re-query it
          long newTimestamp = attributes != null ? attributes.lastModified : DEFAULT_TIMESTAMP;
          //TODO RC: why we even read attribute.length here -- (how) could it be (file.length != count)?
          long newLength = attributes != null ? attributes.length : DEFAULT_LENGTH;

          executeTouch(file, /*reloadContentFromFS: */ writeFails, event.getModificationStamp(), newLength, newTimestamp);
          fireAfterEvents(getPublisherEdt(), getPublisherBackgroundable(), AsyncEventSupport.ChangeAppliers.EMPTY, events);
        }
      }
    };
  }

  @Override
  public int acquireContent(@NotNull VirtualFile file) {
    return vfsPeer.acquireFileContent(fileId(file));
  }

  @Override
  public void releaseContent(int contentId) {
    vfsPeer.releaseContent(contentId);
  }

  @Override
  public int getCurrentContentId(@NotNull VirtualFile file) {
    return vfsPeer.getContentRecordId(fileId(file));
  }

  @ApiStatus.Internal
  public boolean isOwnData(@NotNull VfsData data) {
    return data == vfsData;
  }

  @RequiresWriteLock
  @Override
  public void moveFile(Object requestor, @NotNull VirtualFile file, @NotNull VirtualFile newParent) throws IOException {
    long modCount = newParent.getModificationCount();
    fileSystemOf(file).moveFile(requestor, file, newParent);
    try {
      processEvent(new VFileMoveEvent(requestor, file, newParent));
    }
    catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("newParent.modCount(Before): " + modCount, e);
    }
  }

  private void processEvent(@NotNull VFileEvent event) {
    ThreadingAssertions.assertWriteAccess();

    if (!event.isValid()) return;

    try (AccessToken ignored = nonCancellableEventProcessing()) {
      List<VFileEvent> outValidatedEvents = new ArrayList<>();
      outValidatedEvents.add(event);
      List<Runnable> outApplyActions = new ArrayList<>();
      List<VFileEvent> jarDeleteEvents = VfsImplUtil.getJarInvalidationEvents(event, outApplyActions);
      BulkFileListener publisher = getPublisherEdt();
      BulkFileListenerBackgroundable publisherBackgroundable = getPublisherBackgroundable();
      if (jarDeleteEvents.isEmpty() && outApplyActions.isEmpty()) {
        // optimisation: skip all groupings
        runSuppressing(
          () -> fireBeforeEvents(publisher, publisherBackgroundable, outValidatedEvents),
          () -> applyEvent(event),
          () -> fireAfterEvents(publisher, publisherBackgroundable, AsyncEventSupport.ChangeAppliers.EMPTY, outValidatedEvents)
        );
      }
      else {
        outApplyActions.add(() -> applyEvent(event));
        // there are a number of additional jar events generated
        for (VFileEvent jarDeleteEvent : jarDeleteEvents) {
          outApplyActions.add(() -> applyEvent(jarDeleteEvent));
          outValidatedEvents.add(jarDeleteEvent);
        }
        applyMultipleEvents(publisher, publisherBackgroundable, AsyncEventSupport.ChangeAppliers.EMPTY, outApplyActions, outValidatedEvents, false);
      }
    }
  }

  /**
   * VFS events are applied and published atomically under the write lock.
   * A cancellation of the caller cannot roll the change back once the lock is held, so it must not surface to the listeners
   * as a {@link ProcessCanceledException} in the middle of the event processing: PSI listeners call {@code checkCanceled}
   * while they reload the changed file (IJPL-9299, an explicit save cancelling a running auto-save).
   * The section starts only under the write lock; waiting for the lock stays cancellable.
   */
  @ApiStatus.Internal
  public static @NotNull AccessToken nonCancellableEventProcessing() {
    return Cancellation.withNonCancelableSection();
  }

  private static void runSuppressing(@NotNull Runnable @NotNull ... runnables) {
    Throwable t = null;
    for (Runnable runnable : runnables) {
      try {
        runnable.run();
      }
      catch (Throwable e) {
        t = Suppressions.addSuppressed(t, e);
      }
    }
    if (t != null) {
      ExceptionUtilRt.rethrowUnchecked(t);
    }
  }

  // Tries to find a group of non-conflicting events in range [`startIndex`..`inEvents.size()`).
  // Two events are conflicting if the originating file of one event is an ancestor (non-strict) of the file from the other.
  // E.g., "change(a/b/c/x.txt)" and "delete(a/b/c)" are conflicting because "a/b/c/x.txt" is under the "a/b/c" directory from the other event.
  //
  // returns index after the last grouped event.
  private static int groupByPath(@NotNull List<CompoundVFileEvent> events,
                                 int startIndex,
                                 @NotNull MostlySingularMultiMap<String, VFileEvent> filesInvolved,
                                 @NotNull Set<? super String> middleDirsInvolved,
                                 @NotNull Set<? super VirtualFile> deleted,
                                 @NotNull Map<VirtualDirectoryImpl, Object> toCreate,
                                 // dir -> VFileCreateEvent|Collection<VFileCreateEvent> in this dir
                                 @NotNull Set<? super VFileEvent> eventsToRemove) {
    // storing all paths from all events (including all parents),
    // checking each new event's path against this set, and if it's there, this event is conflicting
    int i;
    for (i = startIndex; i < events.size(); i++) {
      VFileEvent event = events.get(i).getFileEvent();
      String path = event.getPath();
      if (event instanceof VFileDeleteEvent && removeNestedDelete(((VFileDeleteEvent)event).getFile(), deleted)) {
        eventsToRemove.add(event);
        continue;
      }
      if (event instanceof VFileCreateEvent createEvent) {
        VirtualDirectoryImpl parent = (VirtualDirectoryImpl)createEvent.getParent();
        Object createEvents = toCreate.get(parent);
        if (createEvents == null) {
          toCreate.put(parent, createEvent);
        }
        else {
          if (createEvents instanceof VFileCreateEvent prevEvent) {
            Set<VFileCreateEvent> children;
            children = parent.isCaseSensitive() ? new LinkedHashSet<>() : new ObjectLinkedOpenCustomHashSet<>(CASE_INSENSITIVE_STRATEGY);
            children.add(prevEvent);
            toCreate.put(parent, children);
            createEvents = children;
          }
          //noinspection unchecked
          Collection<VFileCreateEvent> children = (Collection<VFileCreateEvent>)createEvents;
          if (!children.add(createEvent)) {
            eventsToRemove.add(createEvent);
            continue;
          }
        }
      }

      if (eventConflictsWithPrevious(event, path, filesInvolved, middleDirsInvolved)) {
        break;
      }
      // Some events are composite (e.g. `VFileMoveEvent` = `VFileDeleteEvent` + `VFileCreateEvent`),
      // so both paths should be checked for conflicts.
      String path2 = getAlternativePath(event);
      if (path2 != null &&
          !(SystemInfoRt.isFileSystemCaseSensitive ? path2.equals(path) : path2.equalsIgnoreCase(path)) &&
          eventConflictsWithPrevious(event, path2, filesInvolved, middleDirsInvolved)) {
        break;
      }
    }

    return i;
  }

  private static String getAlternativePath(@NotNull VFileEvent event) {
    if (event instanceof VFilePropertyChangeEvent pce
        && pce.getPropertyName().equals(VirtualFile.PROP_NAME)) {
      VirtualFile parent = pce.getFile().getParent();
      String newName = (String)pce.getNewValue();
      return parent == null ? newName : parent.getPath() + "/" + newName;
    }
    if (event instanceof VFileCopyEvent) {
      return ((VFileCopyEvent)event).getFile().getPath();
    }
    if (event instanceof VFileMoveEvent vme) {
      String newName = vme.getFile().getName();
      return vme.getNewParent().getPath() + "/" + newName;
    }
    return null;
  }

  // return true if the file or the ancestor of the file is going to be deleted
  private static boolean removeNestedDelete(@NotNull VirtualFile file, @NotNull Set<? super VirtualFile> deleted) {
    if (!deleted.add(file)) {
      return true;
    }
    while (true) {
      file = file.getParent();
      if (file == null) break;
      if (deleted.contains(file)) {
        return true;
      }
    }
    return false;
  }

  private static boolean eventConflictsWithPrevious(@NotNull VFileEvent event,
                                                    @NotNull String path,
                                                    @NotNull MostlySingularMultiMap<String, VFileEvent> files,
                                                    @NotNull Set<? super String> middleDirs) {
    boolean canReconcileEvents = true;
    for (VFileEvent prev : files.get(path)) {
      if (!(isContentChangeLikeHarmlessEvent(event) && isContentChangeLikeHarmlessEvent(prev))) {
        canReconcileEvents = false;
        break;
      }
    }
    if (!canReconcileEvents) {
      // conflicting event found for (non-strict) descendant, stop
      return true;
    }
    if (middleDirs.contains(path)) {
      // conflicting event found for (non-strict) descendant, stop
      return true;
    }
    files.add(path, event);
    int li = path.length();
    while (true) {
      int liPrev = path.lastIndexOf('/', li - 1);
      if (liPrev == -1) break;
      String parentDir = path.substring(0, liPrev);
      if (files.containsKey(parentDir)) {
        // conflicting event found for the ancestor, stop
        return true;
      }
      if (!middleDirs.add(parentDir)) break;  // all parents are already stored; stop
      li = liPrev;
    }

    return false;
  }

  private static boolean isContentChangeLikeHarmlessEvent(@NotNull VFileEvent event) {
    if (event instanceof VFileContentChangeEvent) return true;
    if (event instanceof VFilePropertyChangeEvent) {
      String p = ((VFilePropertyChangeEvent)event).getPropertyName();
      return p.equals(VirtualFile.PROP_WRITABLE) ||
             p.equals(VirtualFile.PROP_ENCODING) ||
             p.equals(VirtualFile.PROP_CHILDREN_CASE_SENSITIVITY);
    }
    return false;
  }

  // Finds a group of non-conflicting events and validates them.
  // The `outApplyActions` will contain handlers for applying grouped events.
  // The `outValidatedEvents` will contain events for which `VFileEvent#isValid` is true.
  //
  // return index after the last processed event
  private int groupAndValidate(@NotNull List<CompoundVFileEvent> events,
                               int startIndex,
                               @NotNull List<? super Runnable> outApplyActions,
                               @NotNull List<? super VFileEvent> outValidatedEvents,
                               @NotNull MostlySingularMultiMap<String, VFileEvent> filesInvolved,
                               @NotNull Set<? super String> middleDirsInvolved,
                               @NotNull Map<VirtualDirectoryImpl, Object> toCreate,
                               @NotNull Set<VFileEvent> toIgnore,
                               @NotNull Set<? super VirtualFile> toDelete,
                               boolean excludeAsyncListeners) {
    int endIndex = groupByPath(events, startIndex, filesInvolved, middleDirsInvolved, toDelete, toCreate, toIgnore);
    assert endIndex > startIndex : events.get(startIndex) + "; files: " + filesInvolved + "; middleDirs: " + middleDirsInvolved;
    // since all events in the group events[`startIndex`..`endIndex`) are mutually non-conflicting, we can re-arrange creations/deletions together
    groupCreations(outValidatedEvents, outApplyActions, toCreate);
    groupDeletions(events, startIndex, endIndex, outValidatedEvents, outApplyActions, toIgnore);
    groupOthers(events, startIndex, endIndex, outValidatedEvents, outApplyActions);

    Set<VirtualFile> inducedDeleteFiles = createSmallMemoryFootprintSet();
    for (int i = startIndex; i < endIndex; i++) {
      CompoundVFileEvent event = events.get(i);

      outApplyActions.addAll(event.getApplyActions());

      if (excludeAsyncListeners && !event.areInducedEventsCalculated()) {
        LOG.error("Nested file events must be processed by async file listeners! Event: " + event);
      }

      for (VFileEvent jarDeleteEvent : event.getInducedEvents()) {
        if (!jarDeleteEvent.isValid()) continue;

        if (jarDeleteEvent instanceof VFileDeleteEvent deleteEvent) {
          VirtualFile file = deleteEvent.getFile();
          if (toDelete.contains(file) || !inducedDeleteFiles.add(file)) continue;
        }

        outApplyActions.add((Runnable)() -> applyEvent(jarDeleteEvent));
        outValidatedEvents.add(jarDeleteEvent);
      }
    }
    return endIndex;
  }

  // Finds all `VFileCreateEvent` instances in [`start`..`end`), groups them by parent directory, validates in bulk for each directory,
  // and returns `applyCreations()` runnable
  private void groupCreations(@NotNull List<? super VFileEvent> outValidated,
                              @NotNull List<? super Runnable> outApplyActions,
                              @NotNull Map<VirtualDirectoryImpl, Object> created) {
    if (!created.isEmpty()) {
      // since the VCreateEvent.isValid() is extremely expensive, combine all creation events for the directory
      // and use VirtualDirectoryImpl.validateChildrenToCreate() optimised for bulk validation
      boolean hasValidEvents = false;
      for (Map.Entry<VirtualDirectoryImpl, Object> entry : created.entrySet()) {
        VirtualDirectoryImpl directory = entry.getKey();
        Object value = entry.getValue();
        //noinspection unchecked
        Set<VFileCreateEvent> createEvents =
          value instanceof VFileCreateEvent ? new HashSet<>(List.of((VFileCreateEvent)value)) : (Set<VFileCreateEvent>)value;
        directory.validateChildrenToCreate(createEvents);
        hasValidEvents |= !createEvents.isEmpty();
        outValidated.addAll(createEvents);
        entry.setValue(createEvents);
      }

      if (hasValidEvents) {
        //noinspection unchecked,rawtypes
        Map<VirtualDirectoryImpl, Set<VFileCreateEvent>> finalGrouped = (Map)created;
        outApplyActions.add((Runnable)() -> {
          applyCreations(finalGrouped);
          incStructuralModificationCount();
        });
      }
    }
  }

  // Finds all `VFileDeleteEvent` instances in [`start`..`end`), groups them by parent directory (can be null),
  // filters out files which parent dir is to be deleted too, and returns `applyDeletions()` runnable.
  private void groupDeletions(@NotNull List<CompoundVFileEvent> events,
                              int start,
                              int end,
                              @NotNull List<? super VFileEvent> outValidated,
                              @NotNull List<? super Runnable> outApplyActions,
                              @NotNull Set<? extends VFileEvent> toIgnore) {
    MultiMap<VirtualDirectoryImpl, VFileDeleteEvent> grouped = null;
    boolean hasValidEvents = false;
    for (int i = start; i < end; i++) {
      VFileEvent event = events.get(i).getFileEvent();
      if (!(event instanceof VFileDeleteEvent de) || toIgnore.contains(event) || !event.isValid()) continue;
      VirtualDirectoryImpl parent = (VirtualDirectoryImpl)de.getFile().getParent();
      if (grouped == null) {
        grouped = new MultiMap<>(end - start);
      }
      grouped.putValue(parent, de);
      outValidated.add(event);
      hasValidEvents = true;
    }

    if (hasValidEvents) {
      MultiMap<VirtualDirectoryImpl, VFileDeleteEvent> finalGrouped = grouped;
      outApplyActions.add((Runnable)() -> {
        applyDeletions(finalGrouped);
        incStructuralModificationCount();
      });
    }
  }

  // Finds events other than `VFileCreateEvent` or `VFileDeleteEvent` in [`start`..`end`), validates,
  // and returns `applyEvent()` runnable for each event because it's assumed there won't be too many of them.
  private void groupOthers(@NotNull List<CompoundVFileEvent> events,
                           int start,
                           int end,
                           @NotNull List<? super VFileEvent> outValidated,
                           @NotNull List<? super Runnable> outApplyActions) {
    for (int i = start; i < end; i++) {
      VFileEvent event = events.get(i).getFileEvent();
      if (event instanceof VFileCreateEvent || event instanceof VFileDeleteEvent || !event.isValid()) continue;
      outValidated.add(event);
      outApplyActions.add((Runnable)() -> applyEvent(event));
    }
  }

  /** Limit initial size, to avoid OOM on million-events processing */
  private static final int INNER_ARRAYS_THRESHOLD = 4096;

  @ApiStatus.Internal
  public void processEventsImpl(@NotNull List<CompoundVFileEvent> events,
                                @NotNull AsyncEventSupport.ChangeAppliers earlyAfterEventChangeAppliers,
                                boolean excludeAsyncListeners) {
    ThreadingAssertions.assertWriteAccess();

    try (AccessToken ignored = nonCancellableEventProcessing()) {
      int startIndex = 0;
      int cappedInitialSize = Math.min(events.size(), INNER_ARRAYS_THRESHOLD);
      List<Runnable> applyActions = new ArrayList<>(cappedInitialSize);
      // even in the unlikely case when case-insensitive maps falsely detect conflicts of case-sensitive paths,
      // the worst outcome will be one extra event batch, which is acceptable
      MostlySingularMultiMap<String, VFileEvent> files = new MostlySingularMultiMap<>(createFilePathMap(cappedInitialSize));
      Set<String> middleDirs = createFilePathSet(cappedInitialSize);

      List<VFileEvent> validated = new ArrayList<>(cappedInitialSize);
      BulkFileListener publisherEdt = getPublisherEdt();
      BulkFileListenerBackgroundable publisherBackgroundable = getPublisherBackgroundable();
      Map<VirtualDirectoryImpl, Object> toCreate = new LinkedHashMap<>();
      Set<VFileEvent> toIgnore = new ReferenceOpenHashSet<>(); // VFileEvent overrides equals(), hence identity-based
      Set<VirtualFile> toDelete = createSmallMemoryFootprintSet();
      while (startIndex != events.size()) {
        PingProgress.interactWithEdtProgress();

        applyActions.clear();
        files.clear();
        middleDirs.clear();
        validated.clear();
        toCreate.clear();
        toIgnore.clear();
        toDelete.clear();
        startIndex = groupAndValidate(events, startIndex, applyActions, validated, files, middleDirs, toCreate, toIgnore, toDelete,
                                      excludeAsyncListeners);

        if (!validated.isEmpty()) {
          applyMultipleEvents(
            publisherEdt,
            publisherBackgroundable,
            earlyAfterEventChangeAppliers,
            applyActions,
            validated,
            excludeAsyncListeners
          );
        }
      }
    }
  }

  @ApiStatus.Internal
  @RequiresWriteLock
  public void fireEventsImpl(@NotNull List<? extends @NotNull VFileEvent> events, @NotNull Runnable applyAction) {
    if (events.isEmpty()) {
      applyAction.run();
      return;
    }
    List<Runnable> applyActions = applyAction == EmptyRunnable.getInstance() ? List.of() : List.of(applyAction);
    applyMultipleEvents(
      getPublisherEdt(),
      getPublisherBackgroundable(),
      AsyncEventSupport.ChangeAppliers.EMPTY,
      applyActions,
      events,
      /*excludeAsyncListeners: */ false
    );
  }

  private static void applyMultipleEvents(@NotNull BulkFileListener publisher,
                                          @NotNull BulkFileListenerBackgroundable publisherBackgroundable,
                                          @NotNull AsyncEventSupport.ChangeAppliers earlyAfterEventChangeAppliers,
                                          @NotNull List<? extends @NotNull Runnable> applyActions,
                                          @NotNull List<? extends @NotNull VFileEvent> applyEvents,
                                          boolean excludeAsyncListeners) {
    PingProgress.interactWithEdtProgress();
    // defensive copying to cope with ill-written listeners that save the passed list for later processing
    List<VFileEvent> toSend = List.of(applyEvents.toArray(new VFileEvent[0]));
    Throwable x = null;

    try {
      if (excludeAsyncListeners) AsyncEventSupport.markAsynchronouslyProcessedEvents(toSend);

      try {
        fireBeforeEvents(publisher, publisherBackgroundable, toSend);
      }
      catch (Throwable t) {
        x = t;
      }

      PingProgress.interactWithEdtProgress();
      for (Runnable runnable : applyActions) {
        try {
          runnable.run();
        }
        catch (Throwable t) {
          if (x != null) t.addSuppressed(x);
          x = t;
        }
      }

      PingProgress.interactWithEdtProgress();
      try {
        fireAfterEvents(publisher, publisherBackgroundable, earlyAfterEventChangeAppliers, toSend);
      }
      catch (Throwable t) {
        if (x != null) t.addSuppressed(x);
        x = t;
      }
    }
    finally {
      if (excludeAsyncListeners) AsyncEventSupport.unmarkAsynchronouslyProcessedEvents(toSend);
      if (x != null) ExceptionUtil.rethrow(x);
    }
  }

  private static void fireBeforeEvents(@NotNull BulkFileListener publisherEdt,
                                       @NotNull BulkFileListenerBackgroundable publisherBackgroundable,
                                       @NotNull List<? extends VFileEvent> toSend) {
    BackgroundEventSupport.markBeforeProcessed(toSend);
    try {
      runSuppressing(
        () -> runActionOnBackgroundRegardlessOfCurrentThread(() -> publisherBackgroundable.before(toSend)),
        () -> runActionOnEdtRegardlessOfCurrentThread(() -> publisherEdt.before(toSend)),
        () -> ((BulkFileListener)VirtualFilePointerManager.getInstance()).before(toSend)
      );
    }
    finally {
      BackgroundEventSupport.unmarkBeforeProcessed(toSend);
    }
  }

  private static void fireAfterEvents(@NotNull BulkFileListener publisherEdt,
                                      @NotNull BulkFileListenerBackgroundable publisherBackgroundable,
                                      @NotNull AsyncEventSupport.ChangeAppliers earlyAfterEventChangeAppliers,
                                      @NotNull List<? extends VFileEvent> toSend) {
    BackgroundEventSupport.markAfterProcessed(toSend);
    try {
      runSuppressing(
        () -> CachedFileType.clearCache(),
        () -> afterVfsChange(earlyAfterEventChangeAppliers),
        () -> ((BulkFileListener)VirtualFilePointerManager.getInstance()).after(toSend),
        () -> AsyncEventSupport.drainEarlyAppliers(toSend),
        () -> runActionOnEdtRegardlessOfCurrentThread(() -> publisherEdt.after(toSend)),
        () -> runActionOnBackgroundRegardlessOfCurrentThread(() -> publisherBackgroundable.after(toSend))
      );
    }
    finally {
      BackgroundEventSupport.unmarkAfterProcessed(toSend);
    }
  }

  // remove children from specified directories using VirtualDirectoryImpl.removeChildren() optimised for bulk removals
  private void applyDeletions(@NotNull MultiMap<VirtualDirectoryImpl, VFileDeleteEvent> deletions) {
    for (Map.Entry<VirtualDirectoryImpl, Collection<VFileDeleteEvent>> entry : deletions.entrySet()) {
      VirtualDirectoryImpl parent = entry.getKey();
      Collection<VFileDeleteEvent> deleteEvents = entry.getValue();
      if (parent == null || !parent.isValid()) {
        // no valid containing directory; applying events the old way - one by one:
        //TODO RC: why do we ever need to process invalid directory?
        //         Shouldn't we just skip it altogether, since it must be already deleted along with it's descendants?
        deleteEvents.forEach(this::applyEvent);
        return;
      }

      int parentId = fileId(parent);
      List<CharSequence> childrenNamesDeleted = new ArrayList<>(deleteEvents.size());
      IntSet childrenIdsDeleted = new IntOpenHashSet(deleteEvents.size());
      List<ChildInfo> deleted = new ArrayList<>(deleteEvents.size());
      for (VFileDeleteEvent event : deleteEvents) {
        VirtualFile child = event.getFile();
        int childId = fileId(child);

        childrenNamesDeleted.add(child.getNameSequence());
        childrenIdsDeleted.add(childId);
        deleted.add(new ChildInfoImpl(childId, ChildInfoImpl.UNKNOWN_ID_YET, null, null, null));
      }

      detachChildrenBeforeDeletion(parent, parentId, deleted, childrenIdsDeleted, childrenNamesDeleted);
      for (VFileDeleteEvent event : deleteEvents) {
        VirtualFile child = event.getFile();
        deleteSubtree((VirtualFileSystemEntry)child, "Bulk file deletions", event);
      }
    }
  }

  /**
   * Detaches children from parent before their records are marked deleted, preserving the invariant that parent.children points only to valid file ids.
   * The order is important because .children processing assumes all child ids point to valid records.
   * Under strict WA/RA access this intermediate state would not be observable, but VFS still has callers outside that protocol.
   */
  private void detachChildrenBeforeDeletion(@NotNull VirtualDirectoryImpl parent,
                                            int parentId,
                                            @NotNull List<ChildInfo> deleted,
                                            @NotNull IntSet childrenIdsDeleted,
                                            @NotNull List<? extends CharSequence> childrenNamesDeleted) {
    if (deleted.size() > 1) {
      deleted.sort(ChildInfo.BY_ID);
    }
    vfsPeer.update(parent, parentId, oldChildren -> oldChildren.subtract(deleted), /*setAllChildrenCached: */ false);
    parent.removeChildren(childrenIdsDeleted, childrenNamesDeleted);
  }

  // add children to specified directories using VirtualDirectoryImpl.createAndAddChildren() optimised for bulk additions
  private void applyCreations(@NotNull Map<VirtualDirectoryImpl, Set<VFileCreateEvent>> creations) {
    for (Map.Entry<VirtualDirectoryImpl, Set<VFileCreateEvent>> entry : creations.entrySet()) {
      VirtualDirectoryImpl parent = entry.getKey();
      Collection<VFileCreateEvent> createEvents = entry.getValue();
      applyCreateEventsInDirectory(parent, createEvents);
    }
  }

  private void applyCreateEventsInDirectory(@NotNull VirtualDirectoryImpl parent,
                                            @NotNull Collection<VFileCreateEvent> createEvents) {
    int parentId = fileId(parent);
    NewVirtualFile vf = findFileById(parentId);
    if (!(vf instanceof VirtualDirectoryImpl parentDir)) {
      return;
    }
    NewVirtualFileSystem fs = fileSystemOf(parentDir);
    boolean caseSensitive = parentDir.isCaseSensitive();

    // Collect child attributes outside the vfsPeer.update()'s lock:
    record PreparedCreation(VFileCreateEvent event, Pair<@NotNull FileAttributes, String> childData) { }
    Map<String, PreparedCreation> preparedCreations = createFilePathMap(createEvents.size(), caseSensitive);
    for (VFileCreateEvent createEvent : createEvents) {
      createEvent.resetCache();
      String name = createEvent.getChildName();
      Pair<@NotNull FileAttributes, String> childData =
        getChildData(fs, createEvent.getParent(), name, createEvent.getAttributes(), createEvent.getSymlinkTarget());
      if (childData != null) {
        preparedCreations.putIfAbsent(name, new PreparedCreation(createEvent, childData));
      }
    }
    var childrenToInitialize = new ArrayList<ChildInfo>(preparedCreations.size());
    vfsPeer.update(parentDir, parentId, oldChildren -> {
      // Child name uniqueness is already checked in dir.validateChildrenToCreate(createEvents) before events are processed,
      // but children could change a) in 'before' listeners, after validation b) by parallel dir.findChild(name) lookup without
      // RA around (aka 'local refresh'). So we _must_ re-check it again, under exclusive lock:
      Map<String, ChildInfo> existingChildren = createFilePathMap(oldChildren.children.size(), caseSensitive);
      for (ChildInfo child : oldChildren.children) {
        existingChildren.put(child.getName().toString(), child);
      }
      for (PreparedCreation prepared : preparedCreations.values()) {
        VFileCreateEvent event = prepared.event();
        String name = event.getChildName();
        ChildInfo existing = existingChildren.get(name);
        if (existing == null) {
          childrenToInitialize.add(makeChildRecord(parentDir, parentId, name, prepared.childData(), fs, event.getChildren(), event.isAllChildren()));
        }
        else {
          FileAttributes fileAttributes = prepared.childData().first;
          String symLinkTarget = prepared.childData().second;
          childrenToInitialize.add(new ChildInfoImpl(existing.getId(), existing.getNameId(), fileAttributes,
                                                     event.getChildren(), symLinkTarget, event.isAllChildren()));
        }
      }
      childrenToInitialize.sort(ChildInfo.BY_ID);
      return oldChildren.merge(vfsPeer, childrenToInitialize, caseSensitive);
    }, /*setAllChildrenCached: */ false);
    //@formatter:off
    parentDir.initializeAndAddChildren(childrenToInitialize, /*allChildrenLoaded: */ false, (__, ___) -> { });
    //@formatter:on

    saveScannedChildrenRecursively(createEvents, fs);
  }

  private void saveScannedChildrenRecursively(@NotNull Collection<VFileCreateEvent> createEvents,
                                              @NotNull NewVirtualFileSystem fs) {
    for (VFileCreateEvent createEvent : createEvents) {
      ChildInfo[] children = createEvent.getChildren();
      if (children == null || !createEvent.isDirectory()) continue;
      // todo avoid expensive findFile
      VirtualFile createdDir = createEvent.getFile();
      if (createdDir instanceof VirtualDirectoryImpl) {
        saveScannedChildrenRecursively((VirtualDirectoryImpl)createdDir, children, createEvent.isAllChildren(), fs);
      }
    }
  }

  private void saveScannedChildrenRecursively(@NotNull VirtualDirectoryImpl createdDirectory,
                                              @NotNull ChildInfo[] children,
                                              boolean allChildren,
                                              @NotNull NewVirtualFileSystem fs) {
    record ScannedChildren(VirtualDirectoryImpl directory, ChildInfo[] children, boolean allChildren) { }
    // Keep scanned descendants together with attributes prepared before the parent lock is taken
    record PreparedChild(ChildInfo childInfo, Pair<@NotNull FileAttributes, String> childData) { }
    Queue<ScannedChildren> queue = new ArrayDeque<>();
    queue.add(new ScannedChildren(createdDirectory, children, allChildren));
    while (!queue.isEmpty()) {
      ScannedChildren queued = queue.remove();
      VirtualDirectoryImpl directory = queued.directory();
      boolean isCaseSensitive = directory.isCaseSensitive();
      List<ChildInfo> scannedChildren = Arrays.asList(queued.children());
      int directoryId = directory.getId();
      var preparedChildren = new ArrayList<PreparedChild>(scannedChildren.size());
      for (ChildInfo childInfo : scannedChildren) {
        CharSequence childName = childInfo.getName();
        Pair<@NotNull FileAttributes, String> childData =
          getChildData(fs, directory, childName.toString(), childInfo.getFileAttributes(), childInfo.getSymlinkTarget());
        if (childData != null) {
          preparedChildren.add(new PreparedChild(childInfo, childData));
        }
      }

      var childrenToInitialize = new ArrayList<ChildInfo>(preparedChildren.size());
      // set "all children cached" only when the scanned list is complete; partial lists must stay partial
      ListResult persistedChildren = vfsPeer.update(
        directory, directoryId,
        oldChildren -> {
          //See comment in applyCreateEventsInDirectory about why we need to re-check children names uniqueness here:
          Map<String, ChildInfo> existingChildren = createFilePathMap(oldChildren.children.size(), isCaseSensitive);
          for (ChildInfo child : oldChildren.children) {
            existingChildren.put(child.getName().toString(), child);
          }
          var processedNames = createFilePathSet(preparedChildren.size(), isCaseSensitive);
          for (PreparedChild prepared : preparedChildren) {
            ChildInfo scanned = prepared.childInfo();
            String name = scanned.getName().toString();
            if (!processedNames.add(name)) continue;
            ChildInfo existing = existingChildren.get(name);
            if (existing == null) {
              childrenToInitialize.add(makeChildRecord(directory, directoryId, name, prepared.childData(), fs,
                                                        scanned.getChildren(), scanned.isAllChildren()));
            }
            else {
              childrenToInitialize.add(new ChildInfoImpl(existing.getId(), existing.getNameId(), prepared.childData().first,
                                                         scanned.getChildren(), prepared.childData().second, scanned.isAllChildren()));
            }
          }
          childrenToInitialize.sort(ChildInfo.BY_ID);
          return oldChildren.merge(vfsPeer, childrenToInitialize, isCaseSensitive);
        },
        /*setAllChildrenCached: */ queued.allChildren()
      );
      // A lookup can persist extra children after the scan; leave them available for a later load
      boolean allChildrenInMemory = queued.allChildren() && childrenToInitialize.size() == persistedChildren.children.size();
      directory.initializeAndAddChildren(childrenToInitialize, /*allChildrenLoaded: */ allChildrenInMemory, (_, _) -> { });
      // enqueue recursive children, including descendants of directories that were already loaded
      for (PreparedChild prepared : preparedChildren) {
        ChildInfo childInfo = prepared.childInfo();
        if (childInfo.getChildren() == null) continue;
        VirtualFile child = directory.findChildIfCached(childInfo.getName().toString());
        if (child instanceof VirtualDirectoryImpl childDirectory) {
          queue.add(new ScannedChildren(childDirectory, childInfo.getChildren(), childInfo.isAllChildren()));
        }
      }
    }
  }

  @Override
  public @Nullable VirtualFileSystemEntry findRoot(@NotNull String path, @NotNull NewVirtualFileSystem fs) {
    if (!connected.get()) {
      LOG.info("VFS disconnected. Can't provide root for " + path + " in " + fs);
      return null;
    }
    if (path.isEmpty()) {
      LOG.error("Invalid root, fs=" + fs);
      return null;
    }

    //RC: Why do we strip the trailing '/'? This makes rootUrl not a correct URL anymore, e.g.:
    //   'file:///' -> 'file:'
    //   'jar:///rt.jar!/' -> 'jar:///rt.jar!'
    String rootUrl = UriUtil.trimTrailingSlashes(VirtualFileManager.constructUrl(fs.getProtocol(), path));
    VirtualFileSystemEntry root = rootsByUrl.get(rootUrl);
    if (root != null) return root;

    String rootName;
    String rootPath;
    FileAttributes attributes;
    if (fs instanceof ArchiveFileSystem afs) {
      //RC: I suspect that in most cases this will be an identity transformation:
      //   path(/x/y/z.jar!/) -> localFile(/x/y/z.jar) -> rootPath(/x/y/z.jar!/)
      //   So this branch is basically assigns rootName to jar-file name (instead of root path)
      //   and attributes to _archive_ attributes, instead of file attributes
      VirtualFile localFile = afs.findLocalByRootPath(path);
      if (localFile == null) return null;
      rootName = localFile.getName();
      rootPath = afs.getRootPathByLocal(localFile);// '/x/y/z.jar' -> '/x/y/z.jar!/'
      rootUrl = UriUtil.trimTrailingSlashes(VirtualFileManager.constructUrl(fs.getProtocol(), rootPath));
      attributes = afs.getArchiveRootAttributes(new StubVirtualFile(fs) {
        @Override
        public @NotNull String getPath() { return rootPath; }

        @Override
        public @Nullable VirtualFile getParent() { return null; }
      });
    }
    else {
      rootName = rootPath = path;
      attributes = loadAttributes(fs, rootPath);
    }
    failIfPathIsLocalButNotLocalRoot(fs, path, rootPath, rootUrl);

    if (attributes == null || !attributes.isDirectory()) {
      return null;
    }
    // A root can report its actual case sensitivity in the attributes (e.g. a remote root, stat'ed over Eel).
    // Keep the reported value: the FS default describes the local OS, not the machine the root lives on.
    if (attributes.areChildrenCaseSensitive().isUnknown()) {
      attributes = attributes.withCaseSensitivity(
        CaseSensitivity.fromBoolean(fs.isCaseSensitive())
      );
    }

    var vfsPeer = this.vfsPeer;//local copy
    int rootId = vfsPeer.findOrCreateRootRecord(rootUrl);
    vfsPeer.loadRootData(rootId, path, fs);

    boolean markModified;
    FsRoot newRoot;
    synchronized (rootsByUrl) {
      root = rootsByUrl.get(rootUrl);
      if (root != null) return root;

      String pathBeforeSlash = UriUtil.trimTrailingSlashes(rootPath);
      boolean offlineByDefault = isOfflineByDefault(getFileAttributes(rootId));
      VfsData.Segment segment = vfsData.segmentForFileId(rootId, /* create: */ true);
      newRoot = FsRoot.create(rootId, segment, fs, pathBeforeSlash, attributes, offlineByDefault, path);

      incStructuralModificationCount();
      markModified = writeRootFields(rootId, rootName, fs.isCaseSensitive(), attributes) != -1;

      rootsByUrl.put(rootUrl, newRoot);
      //To be on a safe side: remove rootId from missed, to prevent any possibility of hiding an existing root
      missedRootIds.remove(rootId);
    }

    if (!markModified && attributes.lastModified != vfsPeer.getTimestamp(rootId)) {
      newRoot.markDirtyRecursively();
    }

    return newRoot;
  }

  private static void failIfPathIsLocalButNotLocalRoot(@NotNull NewVirtualFileSystem fs,
                                                       @NotNull String path,
                                                       String rootPath,
                                                       String rootUrl) {
    // avoid creating gazillions of roots which are not actual roots
    if (fs instanceof LocalFileSystem) {
      Path parentPath = Path.of(rootPath).getParent();
      if (parentPath != null) {
        FileAttributes parentAttributes = loadAttributes(fs, parentPath.toString());
        if (parentAttributes != null) {
          throw new IllegalArgumentException(
            "Must pass FS root path, but got: '" + path + "' (url: '" + rootUrl + "'), " +
            "which has a parent '" + parentPath + "'. " +
            "Use NewVirtualFileSystem.extractRootPath() for obtaining root path");
        }
      }
    }
  }

  private static @Nullable FileAttributes loadAttributes(@NotNull NewVirtualFileSystem fs, @NotNull String path) {
    return fs.getAttributes(new StubVirtualFile(fs) {
      @Override
      public @NotNull String getPath() { return path; }

      @Override
      public @Nullable VirtualFile getParent() { return null; }
    });
  }

  @Override
  public void clearIdCache() {
    //It actually does nothing: dirByIdCache was merged with VfsData, there is no 2nd-level-VFS-cache to clear anymore
    THROTTLED_LOG.warn(".clearIdCache() method is doing nothing now -> please, remove it's usage");
  }

  @Override
  public @Nullable NewVirtualFile findFileById(int fileId) {
    if (fileId == FSRecords.NULL_FILE_ID) {
      fileByIdCacheHits.incrementAndGet();  //a bit of a stretch, but...
      return null;
    }
    VfsData vfsData = this.vfsData;
    if (vfsData == null) {
      throw new AlreadyDisposedException("VFS is disconnected");
    }
    VirtualDirectoryImpl cached = vfsData.cachedDir(fileId);
    if (cached != null) {
      fileByIdCacheHits.incrementAndGet();
      return cached.isValid() ? cached : null; // invalid == most likely deleted
    }

    fileByIdCacheMisses.incrementAndGet();
    NewVirtualFile file = new FileByIdResolver().resolve(fileId);
    return (file != null && file.isValid()) ? file : null; // invalid == most likely deleted
  }

  /**
   * Usually we cache the roots during {@link #findRoot(String, NewVirtualFileSystem)} call, so at a given
   * moment some roots _could_ be not (yet) cached. So we need to force idToDirCache to cache the root it
   * misses
   */
  private void cacheMissedRootFromPersistence(int rootId) {
    if (missedRootIds.contains(rootId)) {
      THROTTLED_LOG.warn("Can't find root[#" + rootId + "] in persistence");
      //don't repeat long lookup if already know it won't find anything
      return;
    }
    Ref<String> missedRootUrlRef = new Ref<>();
    //TODO RC: according to Diogen, this roots lookup is responsible for ~50% of findFileById() freezes
    //         maybe cache >1 roots per turn to amortise the cost?
    vfsPeer.forEachRoot((rootFileId, rootUrlId) -> {
      if (rootId == rootFileId) {
        missedRootUrlRef.set(getNameByNameId(rootUrlId));
        return false; //stop iteration
      }
      return true;
    });

    if (missedRootUrlRef.isNull()) {
      missedRootIds.add(rootId);
      THROTTLED_LOG.warn("Can't find root[#" + rootId + "] in persistence");
      return;
    }

    //TODO RC: tuple (rootUrl, rootPath/name, rootFS) is better to be wrapped as 'record Root(url,path,fs)',
    //         with all the normalization methods encapsulated. It will be much better than all the components
    //         dancing/messing around individually
    String missedRootUrl = missedRootUrlRef.get();
    String missedRootName = vfsPeer.getName(rootId);
    String missedRootPath = getRootPath(missedRootUrl, missedRootName);
    NewVirtualFile root = ensureRootCached(missedRootPath, missedRootUrl);
    if (root != null) {
      if (root.getId() != rootId) {
        //Diogen reports like 49432216: rootId is _found_ among existing roots, but somehow ensureRootCached(rootPath, rootUrl)
        // leads to insertion of a _new_ root.
        // I suspect this is a bug, and this check is to provide more diagnostics for it:
        //TODO RC: according to Diogen reports, these errors are most likely connected to case-sensitivity, most likely to to WSL
        throw new IllegalStateException(
          "root[#" + rootId + "]{rootName: '" + missedRootName + "', rootPath: '" + missedRootPath + "'} cached to something else: " +
          "cached [#" + root.getId() + "]" +
          "{rootName: '" + root.getName() + "', rootPath: '" + root.getPath() + "', rootUrl: '" + root.getUrl() + "'}, " +
          "defaultCaseSensitivity: " + SystemInfoRt.isFileSystemCaseSensitive
        );
      }
    }
  }

  /**
   * rootPath == rootName in case of roots that are not archives
   * But for archives e.g. jars rootName will be just file name (see {@link PersistentFSImpl#findRoot(String, NewVirtualFileSystem)})
   * so we need to extract a path from url (IDEA-341011)
   * (Path should not end with '!' because then '!' won't be stripped and the apt file won't be found, see
   * {@link ArchiveFileSystem#findLocalByRootPath})
   */
  private static @NotNull String getRootPath(@NotNull String rootUrl, @NotNull String rootName) {
    NewVirtualFileSystem fs = detectFileSystem(rootUrl);
    if (fs instanceof ArchiveFileSystem) {
      String path = VirtualFileManager.extractPath(rootUrl);
      return StringUtil.trimEnd(path, "!");
    }
    return rootName;
  }

  private NewVirtualFile ensureRootCached(@NotNull String missedRootPath,
                                          @NotNull String missedRootUrl) {
    NewVirtualFileSystem fs = detectFileSystem(missedRootUrl);
    if (fs == null) {
      return null;
    }

    try {
      NewVirtualFile cachedRoot = findRoot(missedRootPath, fs);
      if (LOG.isTraceEnabled()) {
        LOG.trace("\tforce caching " + missedRootUrl + " (protocol: " + fs.getProtocol() + ", path: " + missedRootPath + ")" +
                  " -> " + cachedRoot);
      }
      return cachedRoot;
    }
    catch (Throwable t) {
      rethrowControlFlowException(t);
      StringBuilder sb = new StringBuilder();
      vfsPeer.forEachRoot((rootUrl, rootFileId) -> {
        sb.append("[#").append(rootFileId).append("]: '").append(rootUrl).append("'\n");
      });
      LOG.warn("Can't cache root[url: " + missedRootUrl + "][path: " + missedRootPath + "]. \nAll roots: " + sb, t);
      return null;
    }
  }

  @VisibleForTesting
  @ApiStatus.Internal
  public static @Nullable NewVirtualFileSystem detectFileSystem(@NotNull String rootUrl) {
    if (rootUrl.endsWith(":")) {
      if (OSAgnosticPathUtil.startsWithWindowsDrive(rootUrl) && rootUrl.length() == 2) {
        //It shouldn't happen: rootUrl must be an url (even though sometimes not fully correct URL), not a win-path
        // -- but it did happen (IDEA-331415) even though shouldn't.
        // I hope this was just a temporary fluck: i.e. some VFS instances somehow got 'infected' by these wrong root
        // urls, but they washed off with time -- so the exception here is justified
        throw new IllegalArgumentException("detectFileSystem(rootUrl='" + rootUrl + "'): root URL is not an URL, but Win drive path");
      }

      //We truncated all trailing '/' in the .findRoot(), before putting rootUrl into FSRecords.findOrCreateRoot()
      // -- now we need to append them back, otherwise .extractProtocol() won't recognize the protocol
      // E.g. 'file:' -> 'file:///'
      rootUrl += "///";
    }

    String protocol = VirtualFileManager.extractProtocol(rootUrl);
    VirtualFileSystem fs = VirtualFileManager.getInstance().getFileSystem(protocol);
    if (fs instanceof NewVirtualFileSystem) {
      return (NewVirtualFileSystem)fs;
    }

    if (fs == null) {
      THROTTLED_LOG.warn("\tdetectFileSystem(" + rootUrl + ") -> protocol [" + protocol + "] is not registered (yet?)");
    }
    else {
      THROTTLED_LOG.warn("\tdetectFileSystem(" + rootUrl + ") -> protocol [" + protocol + "] -> " + fs + " is not NewVirtualFileSystem");
    }
    return null;
  }

  /**
   * Encapsulates resolution fileId -> {@link VirtualFile} (={@link VirtualFileSystemEntry}).
   * <p/>
   * Namely:
   * <ol>
   * <li>{@link #lookupCachedAncestorOrSelf(int)}: climbs up from fileId, collecting {@link #nonCachedAncestorsIds} (=path), until finds an
   *     ancestor which is already cached in {@link #vfsData}.</li>
   * <li>{@link #resolveDescending(VirtualDirectoryImpl, IntList, int)}: from that cached ancestor climbs down back to fileId,
   *     resolving {@link #nonCachedAncestorsIds} along the way via {@link #findChild(VirtualDirectoryImpl, int)}</li>
   * </ol>
   */
  final class FileByIdResolver {

    /**
     * List of non-cached ancestors' ids towards first cached directory (or the root, that must be cached).
     * Could be null(=empty) if the first ancestor (=parent) is the one cached.
     *
     * <pre>{cachedAncestor} / { nonCachedAncestorsIds[N] / ... / nonCachedAncestorsIds[0] } / fileId</pre>
     */
    private @Nullable IntList nonCachedAncestorsIds;

    public NewVirtualFile resolve(int fileId) {
      assert (fileId != FSRecords.NULL_FILE_ID) : "fileId=NULL_ID(0) must not be passed into resolve()";
      VirtualDirectoryImpl cachedAncestorOrSelf;
      try {
        cachedAncestorOrSelf = lookupCachedAncestorOrSelf(fileId);
        if (cachedAncestorOrSelf == null) {
          //fileId is deleted or orphan (=one of its ancestors is deleted, or it's root is missed)
          return null;
        }
        else if (cachedAncestorOrSelf.getId() == fileId) {
          return cachedAncestorOrSelf;
        }
      }
      catch (Exception e) {
        throw vfsPeer.handleError(e);
      }
      // {cachedAncestor} / { ancestorsIds[N] / ... / ancestorsIds[0] } / fileId
      return resolveDescending(cachedAncestorOrSelf, nonCachedAncestorsIds, fileId);
    }

    /**
     * Climbs up hierarchy, from fileId, until _cached_ ancestor is found, and return this cached ancestor.
     * If the file with fileId itself is cached -- it is returned (which is why ...OrSelf)
     * Collects all the non-cached ancestors along the way into {@link #nonCachedAncestorsIds}
     */
    private @Nullable VirtualDirectoryImpl lookupCachedAncestorOrSelf(int fileId) {
      int currentId = fileId;
      while (true) {
        int parentId = vfsPeer.getParent(currentId);

        if (parentId != FSRecords.NULL_FILE_ID) {
          VirtualDirectoryImpl cachedParent = vfsData.cachedDir(parentId);
          if (cachedParent != null) {
            return cachedParent.isValid() ? cachedParent : null;
          }
        }
        else {
          //RC: [parentId==0] => [currentId] is root, but not cached: it is OK, root _could_ be not (yet) cached,
          //    since roots are cached only during PersistentFSImpl.findRoot() call => it _could_ be that not all
          //    the roots known to FSRecords were requested at a given moment => force caching the root we miss:
          cacheMissedRootFromPersistence(currentId);

          VirtualDirectoryImpl cachedRoot = vfsData.cachedDir(currentId);
          if (cachedRoot != null) {
            if (!cachedRoot.isValid()) {
              return null;
            }

            //currentId was already added into the list, but shouldn't be, since it is == foundParent
            // => remove it:
            if (nonCachedAncestorsIds != null && !nonCachedAncestorsIds.isEmpty()) {
              nonCachedAncestorsIds.removeInt(nonCachedAncestorsIds.size() - 1);
            }
            else {
              nonCachedAncestorsIds = null;
            }

            return cachedRoot;
          }


          //MAYBE RC: despite all the efforts the root entry wasn't found/loaded -- it means VFS is corrupted,
          // and we should throw assertion (VFS rebuild?).
          // But (it seems) the method .findFileById() is used in an assumption it just returns null if 'incorrect'
          // fileId is passed in? -- so I keep that legacy behaviour (just log warning with diagnostic) until I'll
          // be sure all 'legal' cases are covered:
          logVeryDetailedErrorMessageAboutParentNotFound(currentId, fileId);
          return null;
        }


        if (nonCachedAncestorsIds != null && (nonCachedAncestorsIds.size() % 128 == 0 && nonCachedAncestorsIds.contains(parentId))) {
          //circularity check is expensive: do it only once-in-a-while, as path became deep enough
          //  to start suspecting something may be wrong.
          throw new AssertionError(
            "Cyclic parent-child relations: fileId: " + fileId + ", current parentId: " + parentId + ", path: " + nonCachedAncestorsIds
          );
        }

        if (nonCachedAncestorsIds == null) {
          nonCachedAncestorsIds = new IntArrayList(IntArrayList.DEFAULT_INITIAL_CAPACITY);
        }
        nonCachedAncestorsIds.add(parentId);

        currentId = parentId;
      }
    }

    /**
     * Starting from cachedRoot, descends along {@link #nonCachedAncestorsIds}, resolves (=instantiates and caches)
     * {@link VirtualFileSystemEntry} along the way, at the end resolves fileId, and returns it:
     *
     * <pre>{cachedAncestor} -> { nonCachedAncestorsIds[N] -> ... -> nonCachedAncestorsIds[0] } -> fileId</pre>
     */
    private static @Nullable VirtualFileSystemEntry resolveDescending(@NotNull VirtualDirectoryImpl cachedRoot,
                                                                      @Nullable IntList nonCachedAncestorsIds,
                                                                      int fileId) {
      VirtualDirectoryImpl currentDir = cachedRoot;
      if (nonCachedAncestorsIds != null) {
        for (int i = nonCachedAncestorsIds.size() - 1; i >= 0; i--) {
          currentDir = (VirtualDirectoryImpl)findChild(currentDir, nonCachedAncestorsIds.getInt(i));
          if (currentDir == null) {
            return null;//most likely deleted
          }
        }
      }

      return findChild(currentDir, fileId);
    }

    private static @Nullable VirtualFileSystemEntry findChild(@NotNull VirtualDirectoryImpl parent,
                                                              int childId) {
      try {
        return parent.findChildById(childId);
      }
      catch (FileDeletedException e) {
        return null;
      }
    }

    private void logVeryDetailedErrorMessageAboutParentNotFound(int currentId, int startingFileId) {
      String preRootFileName = vfsPeer.getName(currentId);
      int preRootIdFlags = vfsPeer.getFlags(currentId);
      int startingFileFlags = vfsPeer.getFlags(startingFileId);

      THROTTLED_LOG.warn(
        () -> {
          //Check roots and cachedRoots are consistent
          IntOpenHashSet cachedRootsIds = new IntOpenHashSet();
          //TODO RC: request FsRoot from vfsData? Or just drop this error message at all?
          //for (VirtualFileSystemEntry cachedRoot : dirByIdCache.getCachedRootDirs()) {
          //  cachedRootsIds.add(cachedRoot.getId());
          //}
          IntOpenHashSet rootIds = new IntOpenHashSet();
          for (VirtualFile root : PersistentFSImpl.this.getRoots()) {
            rootIds.add(((VirtualFileWithId)root).getId());
          }
          int[] nonCachedRoots = rootIds.intStream()
            .filter(rootId -> !cachedRootsIds.contains(rootId))
            .toArray();
          int[] cachedNonRoots = cachedRootsIds.intStream()
            .filter(rootId -> !rootIds.contains(rootId))
            .toArray();
          int[] fsRootsNonPFSRoots = Arrays.stream(vfsPeer.listRoots())
            .filter(rootId -> !rootIds.contains(rootId))
            .toArray();
          boolean fsRootsHasCurrentId = Arrays.stream(vfsPeer.listRoots())
            .anyMatch(rootId -> rootId == currentId);

          StringBuilder nonCachedRootsPerLine = new StringBuilder();
          if (LOG_NON_CACHED_ROOTS_LIST) {
            vfsPeer.forEachRoot((rootUrl, rootFileId) -> {
              if (vfsData.cachedDir(rootFileId) == null) {
                String rootName = vfsPeer.getName(rootFileId);
                nonCachedRootsPerLine.append("\t").append(rootFileId)
                  .append(": [name:'").append(rootName)
                  .append("'][url:'").append(rootUrl)
                  .append("']\n");
              }
            });
          }

          StringBuilder relativePath = new StringBuilder();
          if (nonCachedAncestorsIds != null) {
            for (int i = nonCachedAncestorsIds.size() - 1; i >= 0; i--) {
              int fileId = nonCachedAncestorsIds.getInt(i);
              String fileName = vfsPeer.getName(fileId);
              relativePath.append('/').append(fileName);
            }
          }


          return
            "file[" + startingFileId + ", flags: " + startingFileFlags + "]: " +
            "top parent (id: " + currentId + ", name: '" + preRootFileName + "', flags: " + preRootIdFlags + " parent: 0), " +
            "is still not in the idToDirCache. " +
            "path: " + nonCachedAncestorsIds + " [" + relativePath + "], " +
            "cachedRoots.size(=" + cachedRootsIds.size() + "), roots.size(=" + rootIds.size() + "), " +
            "pfs.roots.contains(" + currentId + ")=" + rootIds.contains(currentId) + ", " +
            "fs.roots.contains(" + currentId + ")=" + fsRootsHasCurrentId + ", " +
            "non-cached roots: " + nonCachedRoots.length + ", cached non-roots: " + cachedNonRoots.length + ", " +
            "FS roots not PFS roots: " + fsRootsNonPFSRoots.length + ": \n" + nonCachedRootsPerLine;
        }
      );
    }
  }

  @Override
  public VirtualFile @NotNull [] getRoots() {
    return VfsUtilCore.toVirtualFileArray(rootsByUrl.values());
  }

  @Override
  public VirtualFile @NotNull [] getRoots(@NotNull NewVirtualFileSystem fs) {
    List<VirtualFile> roots = new ArrayList<>();

    for (NewVirtualFile root : rootsByUrl.values()) {
      if (root.getFileSystem() == fs) {
        roots.add(root);
      }
    }

    return VfsUtilCore.toVirtualFileArray(roots);
  }

  @Override
  public VirtualFile @NotNull [] getLocalRoots() {
    List<VirtualFile> roots = new SmartList<>();

    for (NewVirtualFile root : rootsByUrl.values()) {
      if (root.isInLocalFileSystem() && !(root.getFileSystem() instanceof TempFileSystem)) {
        roots.add(root);
      }
    }
    return VfsUtilCore.toVirtualFileArray(roots);
  }

  private void applyEvent(@NotNull VFileEvent event) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("Applying " + event);
    }
    try {
      if (event instanceof VFileCreateEvent ce) {
        executeCreateChild(ce.getParent(), ce.getChildName(), ce.getAttributes(), ce.getSymlinkTarget(), ce.isEmptyDirectory());
      }
      else if (event instanceof VFileDeleteEvent deleteEvent) {
        executeDelete(deleteEvent);
      }
      else if (event instanceof VFileContentChangeEvent contentUpdateEvent) {
        VirtualFile file = contentUpdateEvent.getFile();
        long length = contentUpdateEvent.getNewLength();
        long timestamp = contentUpdateEvent.getNewTimestamp();

        if (!contentUpdateEvent.isLengthAndTimestampDiffProvided()) {
          NewVirtualFileSystem fs = fileSystemOf(file);
          FileAttributes attributes = fs.getAttributes(file);
          length = attributes != null ? attributes.length : DEFAULT_LENGTH;
          timestamp = attributes != null ? attributes.lastModified : DEFAULT_TIMESTAMP;
        }

        var reloadContent = contentUpdateEvent.isFromRefresh() || contentUpdateEvent.getRequestor() == RELOADING_STORAGE_WRITE_REQUESTOR;
        executeTouch(file, reloadContent, contentUpdateEvent.getModificationStamp(), length, timestamp);
      }
      else if (event instanceof VFileCopyEvent ce) {
        boolean isEmptyDirectory = ce.getChildren() == null
                                    ? ce.getFile().getChildren().length == 0
                                    : ce.isEmptyDirectory();
        executeCreateChild(ce.getNewParent(), ce.getNewChildName(), ce.getAttributes(), ce.getSymlinkTarget(), isEmptyDirectory);
        ChildInfo[] children = ce.getChildren();
        VirtualFile createdFile = ce.findCreatedFile();
        if (children != null && createdFile instanceof VirtualDirectoryImpl) {
          NewVirtualFileSystem fs = fileSystemOf(ce.getNewParent());
          saveScannedChildrenRecursively(
            (VirtualDirectoryImpl)createdFile, children, ce.isAllChildren(), fs
          );
        }
      }
      else if (event instanceof VFileMoveEvent moveEvent) {
        executeMove(moveEvent.getFile(), moveEvent.getNewParent());
      }
      else if (event instanceof VFilePropertyChangeEvent propertyChangeEvent) {
        VirtualFile file = propertyChangeEvent.getFile();
        Object newValue = propertyChangeEvent.getNewValue();
        switch (propertyChangeEvent.getPropertyName()) {
          // A PROP_NAME event with the same old and new name is a reparse request, see FileContentUtilCore.createReparseEvents.
          // It changes nothing in the VFS, and its file can be outside the persistent FS.
          case VirtualFile.PROP_NAME -> {
            if (!newValue.equals(propertyChangeEvent.getOldValue())) {
              executeRename(file, (String)newValue);
            }
          }
          case VirtualFile.PROP_WRITABLE -> {
            executeSetWritable(file, ((Boolean)newValue).booleanValue());
            if (LOG.isDebugEnabled()) {
              LOG.debug("File " + file + " writable=" + file.isWritable() + " id=" + fileId(file));
            }
          }
          case VirtualFile.PROP_HIDDEN -> executeSetHidden(file, ((Boolean)newValue).booleanValue());
          case VirtualFile.PROP_SYMLINK_TARGET -> executeSetTarget(file, (String)newValue);
          case VirtualFile.PROP_CHILDREN_CASE_SENSITIVITY ->
            executeChangeCaseSensitivity((VirtualDirectoryImpl)file, ((CaseSensitivity)newValue).toBooleanOrFail());
          // PROP_ENCODING has no case here: VirtualFile.setCharset() already stored the charset before it sent the event.
          // The charset cannot wait for this method. Charset detection runs on any thread, often under a read lock only,
          // and the caller decodes the content with the new charset at once.
          // So the event is after-only. See VirtualFile.PROP_ENCODING.
        }
      }
    }
    catch (ProcessCanceledException e) {
      throw e;
    }
    catch (Exception e) {
      LOG.error(e);
    }
  }

  /**
   * Update case-sensitivity of the directory, both in persistent VFS structure, and in in-memory cache.
   * Change doesn't produce a modification event
   */
  @ApiStatus.Internal
  public void executeChangeCaseSensitivity(@NotNull VirtualDirectoryImpl directory,
                                           boolean newIsCaseSensitive) {
    int fileId = fileId(directory);
    vfsPeer.updateRecordFields(fileId, record -> {
      boolean sensitivityChanged = newIsCaseSensitive
                                   ? record.addFlags(Flags.CHILDREN_CASE_SENSITIVE)
                                   : record.removeFlags(Flags.CHILDREN_CASE_SENSITIVE);
      return record.addFlags(Flags.CHILDREN_CASE_SENSITIVITY_CACHED)
             || sensitivityChanged;
    });
    directory.setCaseSensitivityFlag(newIsCaseSensitive);
  }


  /**
   * If the {@code parent} case-sensitivity flag is still not known, try to determine it (via {@link LocalFileSystemBase#fetchCaseSensitivity(VirtualFile, String)}),
   * and if the actual case-sensitivity value determined happens to be different from current -- prepares and returns the
   * appropriate {@link VirtualFile#PROP_CHILDREN_CASE_SENSITIVITY} event for the change.
   * <p>
   * Otherwise, return null.
   */
  @ApiStatus.Internal
  public @Nullable VFilePropertyChangeEvent determineCaseSensitivityAndPrepareUpdate(@NotNull VirtualFile parent,
                                                                                     @NotNull String childName) {
    VirtualDirectoryImpl vDirectory = (VirtualDirectoryImpl)parent;
    if (vDirectory.getChildrenCaseSensitivity().isKnown()) {
      //do not update case-sensitivity once determined: assume folder case-sensitivity is constant through the run
      // time of an app -- which is, strictly speaking, incorrect, but we don't want to process those cases so far
      return null;
    }

    CaseSensitivity actualDirCaseSensitivity = determineCaseSensitivity(vDirectory, childName);
    if (actualDirCaseSensitivity.isUnknown()) {
      return null;
    }

    return prepareCaseSensitivityUpdateIfNeeded(vDirectory, actualDirCaseSensitivity.toBooleanOrFail());
  }

  /** @return actual case-sensitivity for 'parent' directory, or {@link CaseSensitivity#UNKNOWN}, if it can't be determined */
  private @NotNull CaseSensitivity determineCaseSensitivity(@NotNull VirtualFile parent,
                                                            @NotNull String childName) {
    VirtualFileSystem fileSystem = parent.getFileSystem();
    if (!(fileSystem instanceof LocalFileSystemBase)) {//MAYBE RC: introduce CaseSensitivityProvidingFileSystem?
      //For non-local FS we have case-sensitivity defined during RefreshWorker?
      return CaseSensitivity.UNKNOWN;
    }

    CaseSensitivity actualDirCaseSensitivity = ((LocalFileSystemBase)fileSystem).fetchCaseSensitivity(parent, childName);
    //MAYBE RC: also measure and record execution _time_?
    caseSensitivityReads.incrementAndGet();
    return actualDirCaseSensitivity;
  }

  /**
   * Applies case-sensitivity value for the directory, if needed -- either synchronously, or produces a case-sensitivity-changing
   * event, to apply the change later on:
   * If actualIsCaseSensitive is the same, as default file-system case-sensitivity -- updates the value synchronously, and does
   * not produce cs-changing event, since publicly available dir properties do not change.
   * If actualIsCaseSensitive != default file-system case-sensitivity -- updates nothing, but returns a case-sensitivity-changing
   * event to be applied later
   */
  @ApiStatus.Internal
  public VFilePropertyChangeEvent prepareCaseSensitivityUpdateIfNeeded(@NotNull VirtualDirectoryImpl dir,
                                                                       boolean actualIsCaseSensitive) {
    CaseSensitivity currentCaseSensitivity = dir.getChildrenCaseSensitivity();
    boolean currentIsCaseSensitive = dir.isCaseSensitive();
    if (currentIsCaseSensitive == actualIsCaseSensitive) {
      //If [actualIsCaseSensitive == dir.isCaseSensitive()] => externally-visible dir.isCaseSensitive() does NOT change
      if (currentCaseSensitivity.isUnknown()) {
        // But underneath case-sensitivity may be changed from 'UNKNOWN(=FS.default)' to 'known(=actualIsCaseSensitive)':
        // So, we still need to update the values in appropriate fields to avoid repeating case-sensitivity lookup later on:
        executeChangeCaseSensitivity(dir, actualIsCaseSensitive);
      }
      // ... but because externally-visible dir.isCaseSensitive() does NOT change => we don't need to issue the
      // PROP_CHILDREN_CASE_SENSITIVITY event about the change -- this helps us avoid issuing A LOT of useless events:
      return null;
    }

    //dir case-sensitivity is actually changed, and to non-default value: return appropriate event to be applied later:
    return new VFilePropertyChangeEvent(
      REFRESH_REQUESTOR,
      dir,
      VirtualFile.PROP_CHILDREN_CASE_SENSITIVITY,
      currentCaseSensitivity, /* => */ CaseSensitivity.fromBoolean(actualIsCaseSensitive)
    );
  }

  @Override
  public String toString() {
    return "PersistentFSImpl[connected: " + isConnected() + ", ownData: " + vfsData + "]";
  }

  private void executeCreateChild(@NotNull VirtualFile parent,
                                  @NotNull String name,
                                  @Nullable FileAttributes attributes,
                                  @Nullable String symlinkTarget,
                                  boolean isEmptyDirectory) {
    assert (parent instanceof VirtualDirectoryImpl) : parent;
    NewVirtualFileSystem fs = fileSystemOf(parent);
    VirtualDirectoryImpl parentDir = (VirtualDirectoryImpl)parent;
    int parentId = fileId(parent);
    Pair<@NotNull FileAttributes, String> childData = getChildData(fs, parent, name, attributes, symlinkTarget);
    if (childData == null) {
      return;
    }

    boolean isNewEmptyDirectory = isEmptyDirectory && childData.first.isDirectory();

    class ChildInserter implements Function<ListResult, ListResult> {
      ChildInfo insertedChildInfo = null;

      @Override
      public @NotNull ListResult apply(@NotNull ListResult children) {
        // check that names are not duplicated:
        ChildInfo duplicate = findExistingChildInfo(children.children, name, parent.isCaseSensitive());
        if (duplicate != null) return children;

        // (children=[], allChildren=true) is how makeChildRecord() learns that the new directory is empty:
        insertedChildInfo = makeChildRecord(
          parent, parentId, name, childData, fs,
          /*children: */ isNewEmptyDirectory ? ChildInfo.EMPTY_ARRAY : null, /*allChildren: */ isNewEmptyDirectory
        );
        return children.insert(insertedChildInfo);
      }
    }
    ChildInserter inserter = new ChildInserter();

    vfsPeer.update(parent, parentId, inserter, /*setAllChildrenCached: */ false);
    if (inserter.insertedChildInfo == null) {
      return; //nothing has been inserted: child{name} is already exist
    }

    int childId = inserter.insertedChildInfo.getId();
    int nameId = inserter.insertedChildInfo.getNameId();//vfsPeer.getNameId(name);
    VirtualFileSystemEntry child = parentDir.initializeChildDataIfNotYet(
      childId, nameId, fileAttributesToFlags(childData.first), isNewEmptyDirectory
    );
    parentDir.addChild(child);
    incStructuralModificationCount();
  }

  /// Creates a persistent record for a new child of the parent. Does not add the child to the parent's children list.
  /// If a new child is a directory, and known to be empty (children=[], allChildren=true) => marks it with [Flags#CHILDREN_CACHED]
  private @NotNull ChildInfo makeChildRecord(@NotNull VirtualFile parentFile,
                                             int parentId,
                                             @NotNull CharSequence name,
                                             @NotNull Pair<@NotNull FileAttributes, String> childData,
                                             @NotNull NewVirtualFileSystem fs,
                                             @NotNull ChildInfo @Nullable [] children,
                                             boolean allChildren) {
    assert parentId > 0 : parentId; // 0 means it's root => should use .writeRootFields() instead

    FileAttributes attributes = childData.first;
    String symLinkTarget = childData.second;

    //MAYBE RC: .updateRecordFields(id=0, ...) also creates a new record, so .createRecord() could be dropped?
    int newChildId = vfsPeer.createRecord();
    int nameId = vfsPeer.updateRecordFields(newChildId, parentId, attributes, name.toString(), /* cleanAttributeRef: */ true);
    if (attributes.isDirectory()) {
      vfsPeer.loadDirectoryData(newChildId, parentFile, name, fs);

      boolean isEmptyDirectory = allChildren && (children != null && children.length == 0);
      if (isEmptyDirectory) {
        // If children are non-empty => CHILDREN_CACHED must be set true only _after_ the actual children are saved,
        // (see saveScannedChildrenRecursively()) -- but for empty children we can do it immediately:
        vfsPeer.updateRecordFields(
          newChildId,
          record -> record.addFlags(Flags.CHILDREN_CACHED)
        );
        // It is important to set CHILDREN_CACHED on the directory that is now empty: without CHILDREN_CACHED VFS won't
        // deliver a notifications about new file(s) created in the directory later -- because without `CHILDREN_CACHED=true`
        // VFS assumes this new file is not really 'new' (=just created), but rather 'was not yet cached'. CHILDREN_CACHED
        // provides a disambiguation: directory content _was fully cached_, and it was empty then, so if now it is not
        // empty => something has changed
      }
    }

    return new ChildInfoImpl(newChildId, nameId, attributes, children, symLinkTarget, allChildren);
  }

  /**
   * Move all the file-records that are currently children of fromParentId to toParentId.
   * Operates on VFS persistent cache only, doesn't touch actual file system
   */
  public void moveChildren(int fromParentId, int toParentId) {
    if (fromParentId == -1) return;
    if (fromParentId == FSRecords.NULL_FILE_ID) {
      throw new AssertionError("Move(" + fromParentId + " -> " + toParentId + "): can't move root to become non-root");
    }

    vfsPeer.moveChildren(fromParentId, toParentId);
  }

  /** @return [File attributes, symlink target] tuple, or null when the file not found */
  private static @Nullable Pair<@NotNull FileAttributes, String> getChildData(@NotNull NewVirtualFileSystem fs,
                                                                              @NotNull VirtualFile parent,
                                                                              @NotNull String name,
                                                                              @Nullable FileAttributes attributes,
                                                                              @Nullable String symlinkTarget) {
    if (attributes == null) {
      if (".".equals(name) || "..".equals(name)) {
        //these names have special meaning, so FS will report that such children exist, but they must not be added to VFS
        return null;
      }
      FakeVirtualFile virtualFile = new FakeVirtualFile(parent, name);
      attributes = fs.getAttributes(virtualFile);
      symlinkTarget = (attributes != null && attributes.isSymLink()) ?
                      fs.resolveSymLink(virtualFile) :
                      null;
    }
    return attributes == null ? null : new Pair<>(attributes, symlinkTarget);
  }

  private void executeDelete(@NotNull VFileDeleteEvent event) {
    VirtualFile file = event.getFile();
    if (!file.exists()) {
      LOG.error("Deleting a file which does not exist in VFS: #" + ((VirtualFileWithId)file).getId() + ", path: " + file.getPath());
      return;
    }

    int fileIdToDelete = fileId(file);

    VirtualFile parent = file.getParent();
    int parentId = (parent != null) ? fileId(parent) : FSRecords.NULL_FILE_ID;

    if (parentId == FSRecords.NULL_FILE_ID) {
      String rootUrl = UriUtil.trimTrailingSlashes(file.getUrl());
      synchronized (rootsByUrl) {
        rootsByUrl.remove(rootUrl);
        //(deleting root entry from roots catalog) AND (deleting the root record and it's subtree (deleteRecordRecursively))
        // are not executed atomically! So there is a time-window there root file-record is still exist, but roots
        // catalog doesn't contain it. I don't see what could be broken by this order, so I mimic here the regular path
        // (below), there we first remove a file from it's parent children list, and only remove (=mark deleted) the file
        // itself afterward:
        vfsPeer.deleteRootRecord(fileIdToDelete);
      }
    }
    else {
      detachChildrenBeforeDeletion((VirtualDirectoryImpl)parent,
                                   parentId,
                                   List.of(new ChildInfoImpl(fileIdToDelete, ChildInfoImpl.UNKNOWN_ID_YET, null, null, null)),
                                   IntSets.singleton(fileIdToDelete),
                                   List.of(file.getNameSequence()));
    }

    deleteSubtree((VirtualFileSystemEntry)file, "File deleted", event);

    incStructuralModificationCount();
  }

  /**
   * Deletes the root and all its descendants, keeping the invariant "a .children list points only to valid (not-yet-removed) children"
   * on all levels of the subtree.
   * (With this invariant, even a reader without RA never finds a deleted record via a .children list)
   */
  private void deleteSubtree(@NotNull VirtualFileSystemEntry root, @NotNull Object source, @NotNull Object reason) {
    //To keep the invariant, the deletion is done in 3 steps:
    // 1) clear the in-memory .children lists of the root and of all cached descendant directories
    // 2) mark the file records of the subtree as 'deleted'
    // 3) invalidate the cached files: the deepest first, the root last
    //Steps 1 and 3 touch only VfsData (in-memory) structures

    List<VirtualFileSystemEntry> cachedSubtree = new ArrayList<>();
    cachedSubtree.add(root);
    if (root instanceof VirtualDirectoryImpl rootDir) {
      rootDir.detachCachedSubtree(cachedSubtree);
    }

    //persistence still has the hierarchy that we just detach in-memory
    vfsPeer.deleteRecordRecursively(fileId(root));

    // The list is parents-first: go backwards to invalidate the deepest nodes first
    for (int i = cachedSubtree.size() - 1; i >= 0; i--) {
      invalidateSingleNode(cachedSubtree.get(i), source, reason);
    }
  }

  private static void invalidateSingleNode(@NotNull VirtualFileSystemEntry file, @NotNull Object source, @NotNull Object reason) {
    if (file.is(VFileProperty.SYMLINK)) {
      VirtualFileSystem fs = file.getFileSystem();
      if (fs instanceof SymlinksCapableFileSystem scfs && scfs.areSymlinksSupported()) {
        scfs.symlinkRemoved(file.getId());
      }
    }
    file.invalidate(source, reason);
  }

  private void executeRename(@NotNull VirtualFile file, @NotNull String newName) {
    ((VirtualFileSystemEntry)file).setNewName(newName);
    //TODO RC: update symlink?
  }

  private void executeSetWritable(@NotNull VirtualFile file, boolean writableFlag) {
    setFlag(file, Flags.IS_READ_ONLY, !writableFlag);
    ((VirtualFileSystemEntry)file).setWritableFlag(writableFlag);
  }

  private void executeSetHidden(@NotNull VirtualFile file, boolean hiddenFlag) {
    setFlag(file, Flags.IS_HIDDEN, hiddenFlag);
    ((VirtualFileSystemEntry)file).setHiddenFlag(hiddenFlag);
  }

  /** Use instance {@link #offlineByDefault(VirtualFile, boolean)} method instead of static */
  @ApiStatus.Experimental
  @ApiStatus.Obsolete
  public static void setOfflineByDefault(@NotNull VirtualFile file, boolean offlineByDefaultFlag) {
    ((PersistentFSImpl)getInstance()).offlineByDefault(file, offlineByDefaultFlag);
  }

  @ApiStatus.Experimental
  public void offlineByDefault(@NotNull VirtualFile file, boolean offlineByDefaultFlag) {
    setFlag(file, Flags.OFFLINE_BY_DEFAULT, offlineByDefaultFlag);
    if (offlineByDefaultFlag) {
      ((VirtualFileSystemEntry)file).setOffline(true);
    }
  }

  private void executeSetTarget(@NotNull VirtualFile file, @Nullable String target) {
    int id = fileId(file);
    vfsPeer.storeSymlinkTarget(id, target);
    VirtualFileSystem fs = file.getFileSystem();
    if (fs instanceof SymlinksCapableFileSystem scfs && scfs.areSymlinksSupported()) {
      scfs.symlinkUpdated(id, file.getParent(), file.getNameSequence(), file.getPath(), target);
    }
  }

  private void setFlag(@NotNull VirtualFile file, @Attributes int flagsMask, boolean value) {
    int fileId = fileId(file);
    vfsPeer.updateRecordFields(fileId, record -> {
      if (value) {
        return record.addFlags(flagsMask);
      }
      else {
        return record.removeFlags(flagsMask);
      }
    });
  }

  private void executeTouch(@NotNull VirtualFile file,
                            boolean reloadContentFromFS,
                            long newModificationStamp,
                            long newLength,
                            long newTimestamp) {
    int fileId = fileId(file);
    vfsPeer.updateRecordFields(fileId, record -> {
      if (reloadContentFromFS) {
        record.addFlags(Flags.MUST_RELOAD_CONTENT);
      }

      record.setLength(newLength);
      record.removeFlags(Flags.MUST_RELOAD_LENGTH);

      record.setTimestamp(newTimestamp);
      return true;
    });

    ((VirtualFileSystemEntry)file).setModificationStamp(newModificationStamp);
  }

  private void executeMove(@NotNull VirtualFile file, @NotNull VirtualFile newParent) {
    int childToMoveId = fileId(file);
    int newParentId = fileId(newParent);
    VirtualFile oldParent = file.getParent();
    int oldParentId = fileId(oldParent);

    vfsPeer.moveChild(newParent::isCaseSensitive, oldParentId, newParentId, childToMoveId);

    ((VirtualFileSystemEntry)file).setParent(newParent);
    //TODO RC: update symlink?
    //if (fs instanceof LocalFileSystemImpl) {
    //  ((LocalFileSystemImpl)fs).symlinkUpdated(id, file.getParent(), file.getNameSequence(), file.getPath(), target);
    //}
  }

  @Override
  public @NotNull String getName(int fileId) {
    assert fileId > 0;
    return vfsPeer.getName(fileId);
  }

  @VisibleForTesting
  public void cleanPersistedContent(int fileId) {
    doCleanPersistedContent(fileId);
  }

  @TestOnly
  public void cleanPersistedContents() {
    IntArrayList ids = new IntArrayList(vfsPeer.listRoots());
    while (!ids.isEmpty()) {
      int id = ids.popInt();
      if (isDirectory(getFileAttributes(id))) {
        vfsPeer.forEachChildOf(id, childId -> {
          ids.add(childId);
          return false;
        });
      }
      else {
        doCleanPersistedContent(id);
      }
    }
  }

  private void doCleanPersistedContent(int id) {
    vfsPeer.updateRecordFields(id, record -> {
      //current .contentId, if any, should be ignored when MUST_RELOAD_CONTENT flag is set
      return record.addFlags(Flags.MUST_RELOAD_CONTENT | Flags.MUST_RELOAD_LENGTH);
    });
  }

  @Override
  public boolean mayHaveChildren(int id) {
    try {
      return vfsPeer.maybeHaveChildren(id);
    }
    catch (IllegalArgumentException e) {
      //here we +/- sure the id _should_ exist => give VFS a kick to rebuild
      vfsPeer.handleError(e);
      throw e;
    }
  }

  @ApiStatus.Internal
  public FSRecordsImpl peer() {
    return vfsPeer;
  }


  @ApiStatus.Internal
  public void incrementFindChildByNameCount() {
    childByName.incrementAndGet();
  }

  @TestOnly
  @ApiStatus.Internal
  public @NotNull Iterable<? extends VirtualFileSystemEntry> getDirCache() {
    return vfsData.getCachedDirs();
  }

  static @Attributes int fileAttributesToFlags(@NotNull FileAttributes attributes) {
    CaseSensitivity sensitivity = attributes.areChildrenCaseSensitive();
    return fileAttributesToFlags(
      attributes.isDirectory(), attributes.isWritable(), attributes.isSymLink(), attributes.isSpecial(), attributes.isHidden(),
      sensitivity.isKnown(), sensitivity.isSensitive()
    );
  }

  public static @Attributes int fileAttributesToFlags(boolean isDirectory,
                                                      boolean isWritable,
                                                      boolean isSymLink,
                                                      boolean isSpecial,
                                                      boolean isHidden,
                                                      boolean isChildrenCaseSensitivityCached,
                                                      boolean areChildrenCaseSensitive) {
    return (isDirectory ? Flags.IS_DIRECTORY : 0) |
           (isWritable ? 0 : Flags.IS_READ_ONLY) |
           (isSymLink ? Flags.IS_SYMLINK : 0) |
           (isSpecial ? Flags.IS_SPECIAL : 0) |
           (isHidden ? Flags.IS_HIDDEN : 0) |
           (isChildrenCaseSensitivityCached ? Flags.CHILDREN_CASE_SENSITIVITY_CACHED : 0) |
           (areChildrenCaseSensitive ? Flags.CHILDREN_CASE_SENSITIVE : 0);
  }

  private static void checkReadAccess() {
    switch (READ_ACCESS_CHECK_KIND) {
      case READ_ACCESS_CHECK_REQUIRE_RA_SOFT:
        ThreadingAssertions.softAssertReadAccess();
        break;
      case READ_ACCESS_CHECK_REQUIRE_RA_HARD:
        ThreadingAssertions.assertReadAccess();
        break;
      case READ_ACCESS_CHECK_REQUIRE_NO_RA:
        ThreadingAssertions.assertNoReadAccess();
        break;

      case READ_ACCESS_CHECK_NONE:
      default:
        //no check
    }
  }

  private BatchCallback setupOTelMonitoring(@NotNull Meter meter) {
    var fileByIdCacheHitsCounter = meter.counterBuilder("VFS.fileByIdCache.hits").buildObserver();
    var fileByIdCacheMissesCounter = meter.counterBuilder("VFS.fileByIdCache.misses").buildObserver();
    var fileChildByNameCounter = meter.counterBuilder("VFS.fileChildByName").buildObserver();
    var caseSensitivityReadsCounter = meter.counterBuilder("VFS.folderCaseSensitivityReads").buildObserver();
    var rootsCounter = meter.gaugeBuilder("VFS.rootsCount").buildObserver();
    var invertedFileNameIndexRequestsCount = meter.counterBuilder("VFS.invertedFileNameIndex.requests").buildObserver();
    return meter.batchCallback(
      () -> {
        fileByIdCacheHitsCounter.record(fileByIdCacheHits.get());
        fileByIdCacheMissesCounter.record(fileByIdCacheMisses.get());
        fileChildByNameCounter.record(childByName.get());
        caseSensitivityReadsCounter.record(caseSensitivityReads.get());
        rootsCounter.record(rootsByUrl.size());
        FSRecordsImpl vfs = vfsPeer;
        if (vfs != null) {
          invertedFileNameIndexRequestsCount.record(vfs.invertedNameIndexRequestsServed());
        }
      },
      fileByIdCacheHitsCounter, fileByIdCacheMissesCounter, fileChildByNameCounter,
      caseSensitivityReadsCounter,
      rootsCounter,
      invertedFileNameIndexRequestsCount
    );
  }

  private static class LengthAndContentIdReader implements RecordReader<LengthAndContentIdReader> {
    private long length;
    private int contentRecordId;

    @Override
    public LengthAndContentIdReader readRecord(@NotNull RecordForRead record) throws IOException {
      int flags = record.getFlags();
      boolean mustReloadLength = BitUtil.isSet(flags, Flags.MUST_RELOAD_LENGTH);
      boolean mustReloadContent = BitUtil.isSet(flags, Flags.MUST_RELOAD_CONTENT);
      length = mustReloadLength ? -1 : record.getLength();
      boolean contentOutdated = (length == -1) || mustReloadContent;
      if (contentOutdated) {
        contentRecordId = -1;
      }
      else {
        // As soon as we got a contentId -- there is no need for locking anymore,
        // since VFSContentStorage is a thread-safe append-only storage
        contentRecordId = record.getContentRecordId();
      }
      return this;
    }
  }

  private static final Hash.Strategy<VFileCreateEvent> CASE_INSENSITIVE_STRATEGY = new Hash.Strategy<>() {
    @Override
    public int hashCode(@Nullable VFileCreateEvent object) {
      return object == null ? 0 : Strings.stringHashCodeInsensitive(object.getChildName());
    }

    @Override
    public boolean equals(VFileCreateEvent o1, VFileCreateEvent o2) {
      if (o1 == o2) {
        return true;
      }
      return o2 != null && o1.getChildName().equalsIgnoreCase(o2.getChildName());
    }
  };
}