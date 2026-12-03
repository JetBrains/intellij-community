// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.impl.local;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileAttributes;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.CheckedDiskQueryRelay;
import com.intellij.openapi.vfs.DiskQueryRelay;
import com.intellij.openapi.vfs.VFileProperty;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFilePointerCapableFileSystem;
import com.intellij.openapi.vfs.impl.SymlinksCapableFileSystem;
import com.intellij.openapi.vfs.impl.local.windows.WindowsBufferedDirectoryStream;
import com.intellij.openapi.vfs.newvfs.FileNavigator;
import com.intellij.openapi.vfs.newvfs.FileStateUnknownException;
import com.intellij.openapi.vfs.newvfs.ManagingFS;
import com.intellij.openapi.vfs.newvfs.NewVirtualFile;
import com.intellij.openapi.vfs.newvfs.RefreshQueue;
import com.intellij.openapi.vfs.newvfs.VfsImplUtil;
import com.intellij.openapi.vfs.newvfs.impl.FakeVirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VirtualFileSystemEntry;
import com.intellij.openapi.vfs.newvfs.persistent.BatchingFileSystem;
import com.intellij.util.ArrayUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.PlatformNioHelper;
import com.intellij.util.system.OS;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.SystemDependent;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.StreamSupport;

import static com.intellij.openapi.vfs.impl.local.LocalFileSystemEelUtil.readAttributesUsingEel;
import static java.util.Objects.requireNonNullElse;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

@ApiStatus.Internal
@SuppressWarnings("removal")
public class LocalFileSystemImpl
  extends LocalFileSystemBase
  implements Disposable, BatchingFileSystem, VirtualFilePointerCapableFileSystem, SymlinksCapableFileSystem
{
  private static final int STATUS_UPDATE_PERIOD = 1000;

  private static final FileAttributes UNC_ROOT_ATTRIBUTES =
    new FileAttributes(true, false, false, false, DEFAULT_LENGTH, DEFAULT_TIMESTAMP, false, FileAttributes.CaseSensitivity.INSENSITIVE);

  /** copied from VfsImplUtil.refreshAndFindFileByPath, just without refreshing on childOf() path */
  private static final FileNavigator<NewVirtualFile> NON_REFRESHING_NAVIGATOR = new FileNavigator<>() {
    @Override
    public @Nullable NewVirtualFile parentOf(@NotNull NewVirtualFile file) {

      if (!file.is(VFileProperty.SYMLINK)) {
        return file.getParent();
      }
      var canonicalPath = file.getCanonicalPath();
      return canonicalPath != null ? VfsImplUtil.refreshAndFindFileByPath(file.getFileSystem(), canonicalPath) : null;
    }

    @Override
    public @Nullable NewVirtualFile childOf(@NotNull NewVirtualFile parent, @NotNull String childName) {
      return parent.findChild(childName);
    }
  };

  private final ManagingFS myManagingFS;
  private final FileWatcher myWatcher;
  private volatile boolean myDisposed;

  private final DiskQueryRelay<VirtualFile, String[]> myChildrenGetter = new DiskQueryRelay<>(dir -> listChildren(dir));
  private final DiskQueryRelay<VirtualFile, Object> myContentGetter = new DiskQueryRelay<>(file -> readContent(file));
  private final CheckedDiskQueryRelay<VirtualFile, FileAttributes, FileStateUnknownException> myAttributeGetter =
    CheckedDiskQueryRelay.create(file -> readAttributesOrThrow(file));
  private final CheckedDiskQueryRelay<Pair<VirtualFile, @Nullable Set<String>>, Map<String, FileAttributes>, FileStateUnknownException> myChildrenAttrGetter =
    CheckedDiskQueryRelay.create(pair -> listWithAttributesOrThrow(pair.first, pair.second));

  protected LocalFileSystemImpl() {
    myManagingFS = ManagingFS.getInstance();
    myWatcher = new FileWatcher(myManagingFS, () -> {
      AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
        () -> {
          var application = ApplicationManager.getApplication();
          try {
            if (application != null && !application.isDisposed()) {
              storeRefreshStatusToFilesInNBRA();
            }
          }
          catch (Throwable e) {
            LOG.warn("Exception while marking changed files dirty", e);
          }
        },
        STATUS_UPDATE_PERIOD, STATUS_UPDATE_PERIOD, MILLISECONDS
      );
    });
    Disposer.register(ApplicationManager.getApplication(), this);
    new SymbolicLinkRefresher(this).refresh();
  }

  public void onDisconnecting() {
    // upon re-establishing the VFS connection, we must clear watch roots
    var watchRoots = WatchRootsServiceImpl.getInstanceIfCreated();
    if (watchRoots != null) {
      watchRoots.clear();
    }
  }

  public @NotNull FileWatcher getFileWatcher() {
    return myWatcher;
  }

  @Override
  public void dispose() {
    myDisposed = true;
    myWatcher.dispose();
  }

  private void storeRefreshStatusToFiles() {
    if (myWatcher.isOperational()) {
      markDirtyPaths(myWatcher.getDirtyPaths());
    }
  }

  /// Logically the same as [storeRefreshStatusToFiles], but wraps [markDirtyPaths] in NBRA which gives retryability
  /// on cancellation, and WA priority -- so it shouldn't freeze
  private void storeRefreshStatusToFilesInNBRA() {
    if (!myWatcher.isOperational()) {
      return;
    }
    // Capture dirty paths once: getDirtyPaths() clears the watcher queue, so we must not call it again on retry.
    var dirtyPaths = myWatcher.getDirtyPaths();
    if (dirtyPaths.isEmpty()) {
      return;
    }
    try {
      // A non-blocking read action:
      // - lets a pending write action preempt the (potentially deep) recursive dirty-marking
      //   (VirtualDirectoryImpl.markDirtyRecursivelyInternal) without blocking the EDT;
      // - also it waits for the write action to finish before retrying;
      //FIXME RC: this should not be needed anymore, after IJPL-248652 fix -> remove
      ReadAction.nonBlocking(() -> {
          //MAYBE RC: NBRA is restarted as a whole, without keeping track of its progress -- so if dirtyPaths is
          //          large, we could spent quite a lot of time on repeating same work -- up to starvation in worst
          //          case scenarios. Could be useful to track dirtyPaths that were already processed -- i.e. remove
          //          the processed paths immediately after they do their job.
          markDirtyPaths(dirtyPaths);
          return null;
        })
        .expireWith(this)
        .executeSynchronously();
    }
    catch (@SuppressWarnings("IncorrectCancellationExceptionHandling") ProcessCanceledException ignore) {
      // The file system is being disposed; the still-dirty paths will be re-detected by the watcher on next start
    }
  }

  private void markDirtyPaths(@NotNull FileWatcher.DirtyPaths dirtyPaths) {
    //TODO RC: this method is sometimes called without RA => it makes some VFS intermediate states visible -- e.g.
    //         the state there file is already marked as removed, but is not yet removed from it's parent.children
    //         list => causes FileDeletedException during path resolution.
    //         We should either:
    //         a) wrap _all_ the calls in RA -- carries an additional overhead
    //         b) or deal with intermediate states without failing: e.g., FileNavigator.retryUpToN() is an attempt
    //            in that direction, and it works, at least partially: most (but not all) of the reports in Diogen
    //            now are from _successful_ retries, i.e. the issue was hidden from the client. But .retryUpToN()
    //            is still not 100% a solution.
    //         I'm yet undecided which approach is the optimal choice...

    markPathsDirty(dirtyPaths.dirtyPaths);
    markFlatDirsDirty(dirtyPaths.dirtyDirectories);
    markRecursiveDirsDirty(dirtyPaths.dirtyPathsRecursive);
  }

  private boolean markPathsDirty(Iterable<String> dirtyPaths) {
    var marked = false;
    for (var dirtyPath : dirtyPaths) {
      ProgressManager.checkCanceled();

      var file = findFileByPathIfCached(dirtyPath);
      if (file instanceof NewVirtualFile nvf) {
        nvf.markDirty();
        marked = true;
      }
    }
    return marked;
  }

  private boolean markFlatDirsDirty(Iterable<String> dirtyPaths) {
    var marked = false;
    for (var dirtyPath : dirtyPaths) {
      ProgressManager.checkCanceled();

      var exactOrParent = findCachedFileByPath(this, dirtyPath);
      NewVirtualFile exactMatchCached = exactOrParent.first;
      NewVirtualFile firstCachedParent = exactOrParent.second;
      if (exactMatchCached != null) {
        exactMatchCached.markDirty();
        for (var child : exactMatchCached.getCachedChildren()) {
          ((NewVirtualFile)child).markDirty();
          marked = true;
        }
      }
      else if (firstCachedParent != null) {
        firstCachedParent.markDirty();
        marked = true;
      }
    }
    return marked;
  }

  private boolean markRecursiveDirsDirty(Iterable<String> dirtyPaths) {
    var marked = false;
    for (var dirtyPath : dirtyPaths) {
      ProgressManager.checkCanceled();

      var exactOrParent = findCachedFileByPath(this, dirtyPath);
      NewVirtualFile exactMatchCached = exactOrParent.first;
      NewVirtualFile firstCachedParent = exactOrParent.second;
      if (exactMatchCached != null) {
        //MAYBE RC: this is potentially the riskiest call in relation to cancellations -- markDirtyRecursively may go down
        //          very deeply, and without _any_ cancellation points inside.
        //          If that is proved to be a real issue, than I suggest NOT adding the cancellation points inside the
        //          markDirtyRecursive() itself -- because (P)CE from it disrupts other callers. Instead, I suggest
        //          unrolling the recursion right here, and add (throttled) cancellation points.
        //          Unrolling the recursion could incur some additional overhead, because some implementation-specific
        //          optimization are not accessible -- but that is the price to pay. Cancellation points are also incur
        //          the overhead by themselves, so... anyway, we're eager to sacrifice everything for cancellation, don't we?
        exactMatchCached.markDirtyRecursively();
        marked = true;
      }
      else if (firstCachedParent != null) {
        firstCachedParent.markDirty();
        marked = true;
      }
    }
    return marked;
  }

  /// If [#myWatcher] is operational => the method marks dirty the dirty files detected by [#myWatcher],
  /// plus `myWatcher.manualWatchRoots` (monitored roots that are un-watchable), recursively.
  /// If [#myWatcher] is !operational (i.e. [#myWatcher] roots can't be trusted) => the method fallbacks
  /// to using `fallbackCandidateRootsToRefresh`, i.e. marks them dirty, recursively
  /// TODO RC: the semantics seems quite tangled to me: the `fallbackCandidateRootsToRefresh` passed in are plainly ignored if
  ///          FileWatcher is operational -- not something a caller would expect. Looks like this is actually a private
  ///          API, exclusively for RefreshSession, there such semantics has sense.
  public void markSuspiciousFilesDirty(@NotNull List<? extends VirtualFile> fallbackCandidateRootsToRefresh) {
    storeRefreshStatusToFiles();

    if (myWatcher.isOperational()) {
      for (var root : myWatcher.getManualWatchRoots()) {
        var suspiciousRoot = findFileByPathIfCached(root);
        if (suspiciousRoot != null) {
          ((NewVirtualFile)suspiciousRoot).markDirtyRecursively();
        }
      }
    }
    else {
      for (var root : fallbackCandidateRootsToRefresh) {
        if (root.getFileSystem() == this) {
          ((NewVirtualFile)root).markDirtyRecursively();
        }
      }
    }
  }

  @Override
  public @Unmodifiable @NotNull Iterable<@NotNull VirtualFile> findCachedFilesForPath(@NotNull String path) {
    return ContainerUtil.mapNotNull(getAliasedPaths(path), path1 -> findFileByPathIfCached(path1));
  }

  // Finds paths that denote the same physical file (canonical path + symlinks).
  // Returns `[canonical_path + symlinks]` if the path is canonical, `[path]` otherwise.
  private List<@SystemDependent String> getAliasedPaths(String path) {
    path = FileUtil.toSystemDependentName(path);
    var aliases = new ArrayList<>(getFileWatcher().mapToAllSymlinks(path));
    assert !aliases.contains(path);
    aliases.addFirst(path);
    return aliases;
  }

  @Override
  public @NotNull Set<WatchRequest> replaceWatchedRoots(
    @NotNull Collection<WatchRequest> watchRequestsToRemove,
    @Nullable Collection<String> recursiveRootsToAdd,
    @Nullable Collection<String> flatRootsToAdd
  ) {
    if (myDisposed) return Set.of();

    var nonNullWatchRequestsToRemove = ContainerUtil.skipNulls(watchRequestsToRemove);
    LOG.assertTrue(nonNullWatchRequestsToRemove.size() == watchRequestsToRemove.size(), "watch requests collection should not contain `null` elements");

    return WatchRootsServiceImpl.getInstance().replaceWatchedRoots(
      nonNullWatchRequestsToRemove,
      requireNonNullElse(recursiveRootsToAdd, List.of()),
      requireNonNullElse(flatRootsToAdd, List.of())
    );
  }

  @Override
  public void refreshWithoutFileWatcher(boolean asynchronous) {
    Runnable heavyRefresh = () -> {
      for (var root : myManagingFS.getRoots(this)) {
        ((NewVirtualFile)root).markDirtyRecursively();
      }
      refresh(asynchronous);
    };

    if (asynchronous && myWatcher.isOperational()) {
      RefreshQueue.getInstance().refresh(true, true, heavyRefresh, myManagingFS.getRoots(this));
    }
    else {
      heavyRefresh.run();
    }
  }

  @Override
  public void refreshNioFiles(@NotNull Iterable<? extends Path> files, boolean async, boolean recursive, @Nullable Runnable onFinish) {
    refreshNioFilesInternal(files);
    refreshFiles(ContainerUtil.mapNotNull(files, this::findFileByNioFile), async, recursive, onFinish);
  }

  public void refreshNioFilesInternal(@NotNull Iterable<? extends Path> files) {
    // simulate logic in VirtualDirectoryImpl.findChild but for all files at once
    Map<VirtualFile, List<String>> newFilesToLoad = new LinkedHashMap<>();
    for (var file : files) {
      String absolutePathStr;
      try {
        absolutePathStr = file.toAbsolutePath().toString();
      }
      catch (InvalidPathException _) {
        continue;
      }
      var result = FileNavigator.navigate(this, absolutePathStr, NON_REFRESHING_NAVIGATOR);
      if (result.isResolved()) {
        continue;
      }
      var lastResolvedFile = result.lastResolvedFile();
      var nextChild = result.getUnresolvedChildName();
      if (lastResolvedFile != null && lastResolvedFile.isDirectory()
          && nextChild != null) {
        var fake = new FakeVirtualFile(lastResolvedFile, nextChild);

        // Performance optimization: If file does not exist, do not run vfs refresh.
        //
        // Also preserves backward compatibility: allow calling this method under read lock if files don't exist.
        // Usually running this method under read lock will result in exception. See [RefreshQueueImpl.execute]
        // However, this check can prevent this
        if (lastResolvedFile.getFileSystem().getAttributes(fake) != null) {
          newFilesToLoad.computeIfAbsent(lastResolvedFile, _ -> new ArrayList<>()).add(nextChild);
        }
      }
    }
    if (!newFilesToLoad.isEmpty()) {
      var session = RefreshQueue.getInstance().createSession(false, false, null);
      for (var entry : newFilesToLoad.entrySet()) {
        session.addNewChildren(entry.getKey(), entry.getValue());
      }
      session.launch();
    }
  }

  @Override
  public boolean areSymlinksSupported() {
    return true;
  }

  @Override
  public final void symlinkUpdated(
    int fileId,
    @Nullable VirtualFile parent,
    @NotNull CharSequence name,
    @NotNull String linkPath,
    @Nullable String linkTarget
  ) {
    if (myDisposed) return;
    if (linkTarget == null || !isRecursiveOrCircularSymlink(parent, name, linkTarget)) {
      WatchRootsServiceImpl.getInstance().updateSymlink(fileId, linkPath, linkTarget);
    }
  }

  @Override
  public final void symlinkRemoved(int fileId) {
    if (myDisposed) return;
    WatchRootsServiceImpl.getInstance().removeSymlink(fileId);
  }

  @Override
  @TestOnly
  public void cleanupForNextTest() {
    super.cleanupForNextTest();
    WatchRootsServiceImpl.getInstance().clear();
  }

  private static boolean isRecursiveOrCircularSymlink(@Nullable VirtualFile parent, CharSequence name, String symlinkTarget) {
    if (startsWith(parent, name, symlinkTarget)) return true;
    if (!(parent instanceof VirtualFileSystemEntry p)) return false;
    // check if it's circular - any symlink above resolves to my target too
    for (; p != null; p = p.getParent()) {
      // if the file has no symlinks up the hierarchy, it's not circular
      if (!p.thisOrParentHaveSymlink()) return false;
      if (p.is(VFileProperty.SYMLINK)) {
        var parentResolved = p.getCanonicalPath();
        if (symlinkTarget.equals(parentResolved)) return true;
      }
    }
    return false;
  }

  private static boolean startsWith(@Nullable VirtualFile parent, CharSequence name, String symlinkTarget) {
    // parent == null means name is root
    return parent != null ? VfsUtilCore.isAncestorOrSelf(StringUtil.trimEnd(symlinkTarget, "/" + name), parent)
                          : StringUtil.equal(name, symlinkTarget, SystemInfo.isFileSystemCaseSensitive);
  }

  @Override
  public String @NotNull [] list(@NotNull VirtualFile file) {
    return file.isDirectory() ? myChildrenGetter.accessDiskWithCheckCanceled(file) : ArrayUtil.EMPTY_STRING_ARRAY;
  }

  private final DiskQueryRelay<Pair<VirtualFile, String>, FileAttributes.CaseSensitivity> caseSensitivityGetter = new DiskQueryRelay<>(
    it -> super.fetchCaseSensitivity(it.first, it.second)
  );

  @Override
  public @NotNull FileAttributes.CaseSensitivity fetchCaseSensitivity(@NotNull VirtualFile parent, @NotNull String childName) {
    return caseSensitivityGetter.accessDiskWithCheckCanceled(Pair.createNonNull(parent, childName));
  }

  @Override
  public byte @NotNull [] contentsToByteArray(@NotNull VirtualFile file) throws IOException {
    var result = myContentGetter.accessDiskWithCheckCanceled(file);
    if (result instanceof IOException e) throw e;
    return (byte[])result;
  }

  @Override
  public FileAttributes getAttributes(@NotNull VirtualFile file) {
    if (isUncRoot(file)) {
      return UNC_ROOT_ATTRIBUTES;
    }

    try {
      return myAttributeGetter.accessDiskWithCheckCanceled(file);
    }
    catch (FileStateUnknownException e) {
      // the public contract has no "unknown" => the answer is "absent", and the error stays only in the log
      logReadError(e.getCause());
      return null;
    }
  }

  @Override
  public @Nullable FileAttributes getAttributesOrThrow(@NotNull VirtualFile file) throws FileStateUnknownException {
    return isUncRoot(file) ? UNC_ROOT_ATTRIBUTES : myAttributeGetter.accessDiskWithCheckCanceled(file);
  }

  private static boolean isUncRoot(VirtualFile file) {
    return OS.CURRENT == OS.Windows && file.getParent() == null && file.getPath().startsWith("//");
  }

  private static String[] listChildren(VirtualFile dir) {
    if (!dir.isDirectory()) {
      return ArrayUtil.EMPTY_STRING_ARRAY;
    }
    var nioPath = Path.of(toIoPath(dir));
    if (PlatformNioHelper.useWindowsBufferedDirectoryStream(nioPath)) {
      try (var dirStream = new WindowsBufferedDirectoryStream(nioPath)) {
        return StreamSupport.stream(dirStream.spliterator(), false)
          .map(it -> it.getFirst())
          .map(LocalFileSystemImpl::getFileNameOrNull)
          .filter(Objects::nonNull)
          .toArray(String[]::new);
      }
      catch (NoSuchFileException e) { LOG.debug(e); }
      catch (IOException | RuntimeException e) { logReadError(e); }
      return ArrayUtil.EMPTY_STRING_ARRAY;
    }
    try (var dirStream = Files.newDirectoryStream(nioPath)) {
      return StreamSupport.stream(dirStream.spliterator(), false)
        .map(LocalFileSystemImpl::getFileNameOrNull)
        .filter(Objects::nonNull)
        .toArray(String[]::new);
    }
    catch (NoSuchFileException e) { LOG.debug(e); }
    catch (IOException | RuntimeException e) { logReadError(e); }
    return ArrayUtil.EMPTY_STRING_ARRAY;
  }

  /// Logs an error that the caller turns into "absent" or "empty", so the log is the only trace of it.
  /// A denied access is a usual state of a protected directory, so it goes to `debug`
  private static void logReadError(@NotNull Throwable e) {
    // the JDK maps `EACCES` to AccessDeniedException, but `EPERM` (e.g. macOS TCC) to a plain FileSystemException.
    // Its reason is the OS message: on a localized OS the check fails, and a denied access goes to `warn`
    boolean accessDenied = (e instanceof AccessDeniedException)
                           || (e instanceof FileSystemException fse && "Operation not permitted".equals(fse.getReason()));
    if (accessDenied) {
      LOG.debug(e);
    }
    else {
      LOG.warn(e);
    }
  }

  private static @Nullable String getFileNameOrNull(@NotNull Path path) {
    try {
      return path.getFileName().toString();
    }
    catch (InvalidPathException _) {
      return null;
    }
  }

  @Override
  public @NotNull Map<@NotNull String, @NotNull FileAttributes> listWithAttributes(@NotNull VirtualFile dir, @Nullable Set<String> childrenNames)
    throws FileStateUnknownException {
    return dir.isDirectory() ? myChildrenAttrGetter.accessDiskWithCheckCanceled(new Pair<>(dir, childrenNames)) : Map.of();
  }

  private static Map<String, FileAttributes> listWithAttributesOrThrow(
    VirtualFile dir,
    @Nullable Set<String> filter
  ) throws FileStateUnknownException {
    try {
      var path = Path.of(toIoPath(dir));
      var paths = LocalFileSystemEelUtil.getAttributeListingPaths(path);
      if (paths.getFirst() != null) {
        return listWithAttributesLocal(paths.getFirst(), filter);
      }
      else if (paths.getSecond() != null) {
        return LocalFileSystemEelUtil.listWithAttributesUsingEel(paths.getSecond(), filter);
      }
    }
    catch (FileStateUnknownException e) { throw e; }
    // the directory does not exist, so it has no children:
    catch (NoSuchFileException | NotDirectoryException e) { LOG.debug(e); }
    catch (InvalidPathException e) { LOG.warn(e); }
    // an error is not equivalent to "empty dir": the refresh deletes each child that the listing lacks
    // (no logging: the caller decides on it, the cause goes with the exception)
    catch (IOException | RuntimeException e) {
      throw new FileStateUnknownException(e);
    }
    return Map.of();
  }

  /// The contract of this method is basically [BatchingFileSystem#listWithAttributes(VirtualFile, Set)] contract,
  /// just with [Path] instead of [VirtualFile]
  private static Map<String, FileAttributes> listWithAttributesLocal(@NotNull Path dir, @Nullable Set<String> filter) throws IOException {
    var expectedSize = filter != null ? filter.size() : 10;
    // we must return a 'normal' (=case-sensitive) map from this method (see the [BatchingFileSystem#listWithAttributes] contract)
    var childrenWithAttributes = CollectionFactory.<FileAttributes>createFilePathMap(expectedSize, /*caseSensitive: */true);

    var entryFailure = new Ref<Exception>();
    PlatformNioHelper.visitDirectory(dir, filter, (file, ioAttributesHolder) -> {
      try {
        var attributes = amendAttributes(file, FileAttributes.fromNio(file, ioAttributesHolder.get()));
        childrenWithAttributes.put(file.getFileName().toString(), attributes);
      }
      // the entry was deleted after the directory read
      catch (NoSuchFileException e) { LOG.debug(e); }
      catch (Exception e) {
        // The entry does exist, but its attributes can't be read => it makes the _whole_ listing unknown.
        // Why: under current BatchingFileSystem.listWithAttributes() contract, either an entry exists & has attributes, or entry
        // is absent => file is absent, and the refresh() deletes it. The contract doesn't define partial-availability state
        // 'entry exists, but its attributes are unavailable', it only defines the state 'whole listing is unavailable' (by
        // throwing FileStateUnknownException) -- so, under this contract we're forced to throw FileStateUnknownException, even
        // though _some_ information is available.
        // The cost: refresh() won't be able to see _new_ children in this directory until full listing become available -- even
        // if these new children are successfully reported by `readdir`, but some _other_ children's attributes fails.
        // refresh() still re-examines the _known_ children one-by-one, but _new_ children remain invisible to VFS.
        // E.g. this happens on each refresh for a directory with `r` but without `x` (POSIX `r--`), and for a FUSE/network FS
        // that fails `stat` of single entries.
        // If such directories are common, we'll need to extend the listWithAttributes() contract with partial-availability option:
        // introduce some way of marking the entry as "the name exists, the attributes are unknown" instead of failing the whole
        // listing.
        entryFailure.set(e);
        return false;
      }
      return true;
    });
    if (!entryFailure.isNull()) {
      throw new FileStateUnknownException(entryFailure.get());
    }

    return childrenWithAttributes;
  }

  private static Object readContent(VirtualFile file) {
    try {
      var nioPath = Path.of(toIoPath(file));
      checkNotSpecialFile(file, nioPath);
      return readIfNotTooLarge(nioPath);
    }
    catch (IOException e) {
      return e;
    }
  }

  private static @Nullable FileAttributes readAttributesOrThrow(VirtualFile file) throws FileStateUnknownException {
    try {
      var nioFile = Path.of(toIoPath(file));
      var attributes = readAttributesUsingEel(nioFile);
      return amendAttributes(nioFile, attributes);
    }
    catch (FileStateUnknownException e) { throw e; }
    catch (NoSuchFileException | NotDirectoryException e) { LOG.debug("File doesn't exist: " + e.getMessage()); }
    catch (InvalidPathException e) { LOG.warn(e); }
    catch (IOException | RuntimeException e) {
      // these errors are not equivalent to "absent file", they are 'unknown state'
      // e.g. the refresh() shouldn't delete this file
      // (no logging: the caller decides on it, the cause goes with the exception)
      throw new FileStateUnknownException(e);
    }
    return null;
  }

  protected static FileAttributes amendAttributes(Path file, FileAttributes attributes) {
    return LocalFileSystemEelUtil.amendAttributes(file, attributes);
  }

  @Override
  public String toString() {
    return "LocalFileSystem";
  }
}
