// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.function.Function;

public abstract class ManagingFS implements FileSystemInterface {
  private static ManagingFS ourInstance;

  public static ManagingFS getInstance() {
    ManagingFS instance = ourInstance;
    if (instance == null) {
      instance = ApplicationManager.getApplication().getService(ManagingFS.class);
      ourInstance = instance;
    }
    return instance;
  }

  public static ManagingFS getInstanceOrNull() {
    return ourInstance;
  }

  static {
    ApplicationManager.registerCleaner(() -> ourInstance = null);
  }

  public abstract @Nullable AttributeInputStream readAttribute(@NotNull VirtualFile file, @NotNull FileAttribute att);

  public abstract @NotNull AttributeOutputStream writeAttribute(@NotNull VirtualFile file, @NotNull FileAttribute att);

  /**
   * @return a number that's incremented every time something changes for the file: name, size, flags, content.
   * Optional capability: method may return value <=0 which means 'unsupported'
   * @deprecated low-level method, use {@code com.intellij.openapi.vfs.newvfs.persistent.PersistentFS} if you really need it
   */
  //FIXME RC: drop this method from public API
  @Deprecated(forRemoval = true)
  public abstract int getModificationCount(@NotNull VirtualFile fileOrDirectory);

  /**
   * @return a number that's incremented every time something changes in the VFS structure, i.e. file hierarchy or names.
   * This only counts modifications done in the current IDE session.
   */
  public abstract int getStructureModificationCount();

  /**
   * @return a number that's incremented every time something changes in the VFS: file hierarchy, names, flags, attributes, contents.
   * The number never decreases during the IDE session, so it serves as the modification counter of the whole VFS
   */
  public abstract int getFilesystemModificationCount();

  /// @return a number that grows each time a file in the VFS changes from clean to dirty.
  ///         Monotonic growth is not guaranteed across VFS reconnects: compare it with the previous value for inequality.
  ///         Optional capability: 0 means 'unsupported'
  /// @see NewVirtualFile#markDirty()
  @ApiStatus.Internal
  public long getDirtyFilesModCount() {
    return 0;
  }

  /**
   * @return a timestamp of VFS creation. It should be treated as 'version tag' for VFS: i.e. persistent structures that are tightly
   * tied to VFS (e.g. to VFS-assigned file ids) may use this version tag to know that VFS was re-created, and they should adjust
   * accordingly -- usually by reset and rebuild themselves.
   * The fact that it is really a timestamp -- should be seen as implementation detail sneaked through the API by historical reasons.
   *
   * @deprecated it makes sense only for VFS that persists between sessions, so use it from {@code com.intellij.openapi.vfs.newvfs.persistent.PersistentFS},
   * it is here only for historical reasons. Non-persistent VFS implementation may still return a timestamp, but it is just a new timestamp each session
   */
  @Deprecated
  public abstract long getCreationTimestamp();

  /**
   * @return true if VFS already has fetched (and cached) _all_ dir's children from apt {@link com.intellij.openapi.vfs.VirtualFileSystem}
   * It is not guaranteed that cached children == actual children at the moment: updates from the underling FS could be applied with delay
   */
  public abstract boolean areChildrenLoaded(@NotNull VirtualFile dir);

  /** @return true if VFS already fetches and caches at least _some_ children from apt {@link com.intellij.openapi.vfs.VirtualFileSystem} */
  public abstract boolean wereChildrenAccessed(@NotNull VirtualFile dir);

  public abstract @Nullable NewVirtualFile findRoot(@NotNull String path, @NotNull NewVirtualFileSystem fs);

  public abstract VirtualFile @NotNull [] getRoots();

  public abstract VirtualFile @NotNull [] getRoots(@NotNull NewVirtualFileSystem fs);

  public abstract VirtualFile @NotNull [] getLocalRoots();

  /**
   * @return a file with the given id, or null if there is no such file.
   * File ids are optional: an implementation that does not assign ids to files (see {@link com.intellij.openapi.vfs.VirtualFileWithId})
   * always returns null. A non-persistent implementation keeps ids for the current session only
   */
  public abstract @Nullable VirtualFile findFileById(int id);

  /**
   * Flush pending/in-progress operations (e.g. async IO), if any.
   * <p/>
   * 'Experimental' because in most use-cases you shouldn't need this method: if you access files via VFS only, then VFS
   * hides all the asynchronicity involved.
   * But if you switch between VFS and java.io.File/Path APIs to access files, then the fact that VFS may postpone
   * some IO operations becomes observable -- and you may need this method. Also, it may be necessary when switching
   * outside IDE and then running external processes that access the files modified via VFS.
   */
  @ApiStatus.Experimental
  public abstract void flushPendingUpdates() throws IOException;

  /**
   * Flush pending/in-progress operations (e.g. async IO), if any, for a given file -- i.e., the scope is smaller than
   * for {@linkplain #flushPendingUpdates()}.
   * <p/>
   * 'Experimental' because in most use-cases you shouldn't need this method: if you access files via VFS only, then VFS
   * hides all the asynchronicity involved.
   * But if you switch between VFS and java.io.File/Path APIs to access files, then the fact that VFS may postpone
   * some IO operations becomes observable -- and you may need this method. Also, it may be necessary when switching
   * outside IDE and then running external processes that access the files modified via VFS.
   */
  @ApiStatus.Experimental
  public abstract void flushPendingUpdates(@NotNull VirtualFile file) throws IOException;

  /**
   * Does {@linkplain #flushPendingUpdates()}, catches exceptions if any, and <b>show notification to user</b>.
   * @see #flushPendingUpdates()
   */
  @ApiStatus.Experimental
  public abstract void flushPendingUpdatesOrNotify();


  @ApiStatus.Internal
  protected abstract @NotNull <P, R> Function<P, R> accessDiskWithCheckCanceled(Function<? super P, ? extends R> function);
}
