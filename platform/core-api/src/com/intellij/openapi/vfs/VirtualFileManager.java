// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.CachedSingletonsRegistry;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable;
import com.intellij.openapi.vfs.newvfs.CacheAvoidingVirtualFile;
import com.intellij.openapi.vfs.newvfs.FileSystemInterface;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.psi.search.impl.VirtualFileEnumeration;
import com.intellij.util.concurrency.annotations.RequiresWriteLock;
import com.intellij.util.io.URLUtil;
import com.intellij.util.messages.Topic;
import kotlinx.coroutines.CoroutineScope;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

/**
 * Manages virtual file systems.
 *
 * @see VirtualFileSystem
 */
public abstract class VirtualFileManager implements ModificationTracker {

  /**
   * Consider using {@link VirtualFileManager#VFS_CHANGES_BG} to run your listener on background.
   * <p>
   * Publish events through {@code RefreshQueue} or {@link #fireEvents}, not directly to this topic.
   */
  @Topic.AppLevel
  public static final Topic<BulkFileListener> VFS_CHANGES = new Topic<>(BulkFileListener.class, Topic.BroadcastDirection.TO_DIRECT_CHILDREN, true);

  /**
   * Publish events through {@code RefreshQueue} or {@link #fireEvents}, not directly to this topic.
   */
  @Topic.AppLevel
  public static final Topic<BulkFileListenerBackgroundable> VFS_CHANGES_BG =
    new Topic<>(BulkFileListenerBackgroundable.class, Topic.BroadcastDirection.TO_DIRECT_CHILDREN, true);

  public static final @NotNull ModificationTracker VFS_STRUCTURE_MODIFICATIONS = () -> getInstance().getStructureModificationCount();

  private static final Supplier<VirtualFileManager> ourInstance = CachedSingletonsRegistry.lazy(() -> {
    return ApplicationManager.getApplication().getService(VirtualFileManager.class);
  });

  /**
   * Gets the instance of {@code VirtualFileManager}.
   *
   * @return {@code VirtualFileManager}
   */
  public static @NotNull VirtualFileManager getInstance() {
    return ourInstance.get();
  }

  /**
   * Gets VirtualFileSystem with the specified protocol.
   *
   * @param protocol String representing the protocol
   * @return {@link VirtualFileSystem}
   * @see VirtualFileSystem#getProtocol
   */
  @Contract("null -> null")
  public abstract VirtualFileSystem getFileSystem(@Nullable String protocol);

  /**
   * The method refreshes the whole VFS, which may take time and produce unrelated events. Use {@link VirtualFile#refresh} instead.
   * <p>
   * Besides, the method is blocking and requires a write lock.
   */
  @ApiStatus.Obsolete
  public abstract long syncRefresh();

  /** The method refreshes the whole VFS, which may take time and produce unrelated events. Use {@link VirtualFile#refresh} instead. */
  @ApiStatus.Obsolete
  public abstract long asyncRefresh(@Nullable Runnable postAction);

  /** The method refreshes the whole VFS, which may take time and produce unrelated events. Use {@link VirtualFile#refresh} instead. */
  @ApiStatus.Obsolete
  public final long asyncRefresh() {
    return asyncRefresh(null);
  }

  /** The method refreshes the whole VFS, which may take time and produce unrelated events. Use {@link VfsUtil#markDirtyAndRefresh} instead. */
  @ApiStatus.Obsolete
  public abstract void refreshWithoutFileWatcher(boolean asynchronous);

  /**
   * Searches for a file specified by the given {@link VirtualFile#getUrl() URL}.
   *
   * @param url the URL to find a file by
   * @return <code>{@link VirtualFile}</code> if the file was found, {@code null} otherwise
   * @see VirtualFile#getUrl
   * @see VirtualFileSystem#findFileByPath
   * @see #refreshAndFindFileByUrl
   */
  public @Nullable VirtualFile findFileByUrl(@NonNls @NotNull String url) {
    return null;
  }

  /**
   * Resolves url to {@link VirtualFile}, but does not cache anything.
   * Difference with {@link #findFileByUrl(String)} is that this method finds an already cached {@link VirtualFile}, if such a
   * file was already cached, but if there is no file cached yet for the url -- this method returns a {@link CacheAvoidingVirtualFile}
   * instance, and does NOT cache any data about it.
   * So this method uses already cached data, but never caches _new_ data during its execution.
   * <p/>
   * This method is intended to deal with file-trees outside the main project tree: regular {@link #findFileByUrl(String)}
   * pushes data into the underlying VFS cache (both in-memory and persistent) -- to provide faster access, but also
   * to satisfy some {@link VirtualFile}'s contract statements about equality and {@link com.intellij.openapi.util.UserDataHolder}, etc.
   * Such caching makes sense for +/- frequently accessed files, but makes little sense for rarely accessed files -- while
   * the cached data could grow large and expensive to maintain if there are really a lot of such files.
   * <p/>
   * There are tasks where we'd prefer to use the {@link VirtualFile} VFS API, but we don't want to clutter the VFS cache
   * with the data of all the files accessed -- e.g. because this is a big, but rarely accessed file-tree. This implementation
   * is an experimental approach to deal with such cases -- by sacrificing part of the {@link VirtualFile} contract.
   *
   * @see CacheAvoidingVirtualFile
   * @see com.intellij.openapi.vfs.newvfs.TransientVirtualFileImpl
   */
  @ApiStatus.Internal
  public @Nullable VirtualFile findFileByUrlWithoutCaching(@NotNull String url) {
    int protocolSepIndex = url.indexOf(URLUtil.SCHEME_SEPARATOR);
    VirtualFileSystem fileSystem = protocolSepIndex < 0 ? null : getFileSystem(url.substring(0, protocolSepIndex));
    if (fileSystem == null) {
      return null;
    }

    if (!(fileSystem instanceof FileSystemInterface)) {
      //MAYBE RC: return null, as in a branch above, there fileSystem is not found at all?
      throw new UnsupportedOperationException(
        ".findFileByUrlWithoutCaching(" + url + ") is supported only for fileSystems implementing FileSystemInterface, " +
        "but " + fileSystem + " doesn't"
      );
    }

    String path = url.substring(protocolSepIndex + URLUtil.SCHEME_SEPARATOR.length());
    return ((FileSystemInterface)fileSystem).findFileByPathWithoutCaching(path);
  }

  /**
   * Looks for a related {@link VirtualFile} for a given {@link Path}
   *
   * @return <code>{@link VirtualFile}</code> if the file was found, {@code null} otherwise
   * @see VirtualFile#getUrl
   * @see VirtualFileSystem#findFileByPath
   * @see #refreshAndFindFileByUrl
   */
  public @Nullable VirtualFile findFileByNioPath(@NotNull Path path) {
    return null;
  }

  /**
   * <p>Refreshes only the part of the file system needed for searching the file by the given URL and finds a file by the given URL.</p>
   *
   * <p>This method is useful when the file was created externally, and you need to find a {@link VirtualFile} corresponding to it.</p>
   *
   * <p>If this method is invoked not from Swing event dispatch thread, then it must not happen inside a read action.</p>
   *
   * @param url the URL
   * @return <code>{@link VirtualFile}</code> if the file was found, {@code null} otherwise
   * @see VirtualFileSystem#findFileByPath
   * @see VirtualFileSystem#refreshAndFindFileByPath
   */
  public @Nullable VirtualFile refreshAndFindFileByUrl(@NotNull String url) {
    return null;
  }

  /**
   * <p>Refreshes only the part of the file system needed for searching the file by the given URL and finds a file by the given URL.</p>
   *
   * <p>This method is useful when the file was created externally, and you need to find a {@link VirtualFile} corresponding to it.</p>
   *
   * <p>If this method is invoked not from Swing event dispatch thread, then it must not happen inside a read action.</p>
   *
   * @return <code>{@link VirtualFile}</code> if the file was found, {@code null} otherwise
   * @see VirtualFileSystem#findFileByPath
   * @see VirtualFileSystem#refreshAndFindFileByPath
   **/
  public @Nullable VirtualFile refreshAndFindFileByNioPath(@NotNull Path path) {
    return null;
  }

  /**
   * @deprecated Prefer {@link #addVirtualFileListener(VirtualFileListener, Disposable)} or other VFS listeners.
   */
  @Deprecated
  public abstract void addVirtualFileListener(@NotNull VirtualFileListener listener);

  /**
   * @deprecated When possible, migrate to {@link #addAsyncFileListenerBackgroundable(AsyncFileListener, Disposable)} to process events on a pooled thread.
   * Otherwise, consider using {@link #VFS_CHANGES_BG} message bus topic to avoid early initialization of {@link VirtualFileManager}.
   */
  @Deprecated
  public abstract void addVirtualFileListener(@NotNull VirtualFileListener listener, @NotNull Disposable parentDisposable);

  /**
   * @deprecated Prefer {@link #addVirtualFileListener(VirtualFileListener, Disposable)} or other VFS listeners.
   */
  @Deprecated
  public abstract void removeVirtualFileListener(@NotNull VirtualFileListener listener);

  /**
   * The listeners registered this way will run on EDT.
   *
   * @deprecated When possible, migrate to {@link #addAsyncFileListenerBackgroundable(AsyncFileListener, Disposable)} to process events on a pooled thread.
   * Otherwise, consider using {@link #VFS_CHANGES_BG} message bus topic to avoid early initialization of {@link VirtualFileManager}.
   */
  @Deprecated
  public abstract void addAsyncFileListener(@NotNull AsyncFileListener listener, @NotNull Disposable parentDisposable);

  /**
   * Consider using extension point {@code vfs.asyncListenerBackgroundable}.
   * The listeners registered this way will always to run on background threads.
   */
  public abstract void addAsyncFileListenerBackgroundable(@NotNull AsyncFileListener listener, @NotNull Disposable parentDisposable);

  /**
   * The listeners registered this way will run on EDT.
   *
   * @deprecated When possible, migrate to {@link #addAsyncFileListenerBackgroundable(CoroutineScope, AsyncFileListener)} to process events on a pooled thread.
   * Otherwise, consider using {@link #VFS_CHANGES_BG} message bus topic to avoid early initialization of {@link VirtualFileManager}.
   */
  @Deprecated
  public abstract void addAsyncFileListener(@NotNull CoroutineScope coroutineScope, @NotNull AsyncFileListener listener);

  public abstract void addAsyncFileListenerBackgroundable(@NotNull CoroutineScope coroutineScope, @NotNull AsyncFileListener listener);

  /**
   * Constructs a {@link VirtualFile#getUrl() URL} by specified protocol and path.
   *
   * @param protocol the protocol
   * @param path     the path
   * @return URL
   * @see VirtualFile#getUrl
   */
  public static @NotNull String constructUrl(@NotNull String protocol, @NotNull String path) {
    return protocol + URLUtil.SCHEME_SEPARATOR + path;
  }

  /**
   * Extracts protocol from the given URL. Protocol is a substring from the beginning of the URL till "://".
   *
   * @param url the URL
   * @return protocol or {@code null} if there is no "://" in the URL
   * @see VirtualFileSystem#getProtocol
   */
  public static @Nullable String extractProtocol(@NotNull String url) {
    int index = url.indexOf(URLUtil.SCHEME_SEPARATOR);
    if (index < 0) return null;
    return url.substring(0, index);
  }

  /**
   * @see URLUtil#extractPath(String)
   */
  public static @NotNull String extractPath(@NotNull String url) {
    return URLUtil.extractPath(url);
  }

  public abstract void addVirtualFileManagerListener(@NotNull VirtualFileManagerListener listener, @NotNull Disposable parentDisposable);

  /** @deprecated Use {@link #addVirtualFileManagerListener(VirtualFileManagerListener, Disposable)} */
  @Deprecated
  public abstract void removeVirtualFileManagerListener(@NotNull VirtualFileManagerListener listener);

  /**
   * Sends an asynchronous {@link com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent}
   * for a property that the caller already changed.
   * The listeners get the event after the change. See {@link VirtualFile#PROP_ENCODING}.
   */
  public abstract void notifyPropertyChanged(
    @NotNull VirtualFile virtualFile,
    @VirtualFile.PropName @NotNull String property,
    Object oldValue,
    Object newValue
  );

  /**
   * Publishes {@code events} to {@link #VFS_CHANGES} and {@link #VFS_CHANGES_BG} listeners
   * and runs {@code applyAction} between {@link BulkFileListener#before(List)} and {@link BulkFileListener#after(List)}.
   * <p>
   * This method does not mutate the persistent VFS cache. To validate and apply events to {@code ManagingFS},
   * use {@code RefreshQueue.getInstance().processEvents(false, events)}.
   */
  @RequiresWriteLock
  public abstract void fireEvents(@NotNull List<? extends @NotNull VFileEvent> events, @NotNull Runnable applyAction);

  /**
   * @return a number that's incremented every time something changes in the VFS, i.e., file hierarchy, names, flags, attributes, contents.
   * The number never decreases during the IDE session. Do not compare the values from different IDE sessions.
   * @see #getStructureModificationCount()
   */
  @Override
  public abstract long getModificationCount();

  /**
   * @return a number that's incremented every time something changes in the VFS structure, i.e., file hierarchy or names.
   * This only counts modifications done in the current IDE session.
   * @see #getModificationCount()
   */
  public abstract long getStructureModificationCount();

  /**
   * @return if the manager manages {@link VirtualFileWithId} -- looks up the file by its `fileId`,
   * `null` if the file by `fileId` not found, or the manager does not manage {@link VirtualFileWithId}s (in which case no file
   * could be found by `fileId`)
   */
  @ApiStatus.Internal
  public VirtualFile findFileById(int id) {
    return null;
  }

  /**
   * @return the files under the {@code roots}, the roots included, for the index search, or null if the manager does not support
   * enumerating them.
   * The method is shaped for index search scope building: a root that is not a {@link VirtualFileWithId} is skipped: no file under
   * it has an id => no file under it could be in an index.
   * An empty enumeration means that no file under the roots is in an index.
   * The enumeration can contain more files than a scope with these roots, e.g. excluded ones
   */
  @ApiStatus.Internal
  public @Nullable VirtualFileEnumeration filesUnderRoots(@NotNull Collection<? extends VirtualFile> roots) {
    return null;
  }

  @ApiStatus.Internal
  public abstract int storeName(@NotNull String name);

  @ApiStatus.Internal
  public abstract @NotNull CharSequence getVFileName(int nameId);
}
