// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.vfs.impl.VirtualFileManagerImpl;
import com.intellij.openapi.vfs.newvfs.ManagingFS;
import com.intellij.openapi.vfs.newvfs.RefreshQueue;
import com.intellij.openapi.vfs.newvfs.RefreshSession;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.persistent.FSRecords;
import com.intellij.openapi.vfs.newvfs.persistent.FSRecordsImpl;
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSImpl;
import com.intellij.platform.ide.productMode.IdeProductMode;
import com.intellij.psi.search.impl.VirtualFileEnumeration;
import com.intellij.util.concurrency.annotations.RequiresWriteLock;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

@ApiStatus.Internal
public class PlatformVirtualFileManager extends VirtualFileManagerImpl {
  public PlatformVirtualFileManager() {
    super(Collections.emptyList());
  }

  @Override
  protected final long doRefresh(boolean asynchronous, @Nullable Runnable postAction) {
    if (!asynchronous) {
      ApplicationManager.getApplication().assertWriteIntentLockAcquired();
    }

    // todo: get an idea how to deliver changes from local FS to jar fs before they go refresh
    var session = RefreshQueue.getInstance().createSession(asynchronous, true, postAction);
    session.addAllFiles(ManagingFS.getInstance().getRoots());
    session.launch();

    super.doRefresh(asynchronous, postAction);

    return 0;
  }

  @Override
  public final void notifyPropertyChanged(@NotNull VirtualFile virtualFile,
                                          @VirtualFile.PropName @NotNull String property,
                                          Object oldValue,
                                          Object newValue) {
    VFilePropertyChangeEvent event = new VFilePropertyChangeEvent(this, virtualFile, property, oldValue, newValue);
    RefreshQueue.getInstance().processEvents(true, List.of(event));
  }

  @Override
  public final long getModificationCount() {
    return ManagingFS.getInstance().getFilesystemModificationCount();
  }

  @Override
  public final long getStructureModificationCount() {
    return ManagingFS.getInstance().getStructureModificationCount();
  }

  @Override
  public final VirtualFile findFileById(int id) {
    return ManagingFS.getInstance().findFileById(id);
  }

  @Override
  public final @Nullable VirtualFileEnumeration filesUnderRoots(@NotNull Collection<? extends VirtualFile> roots) {
    if (IdeProductMode.isMonolithLight()) {
      return null; // the file ids are the records of the persistent VFS, and Light has none (until upgrade to monolith)
    }
    IntSet result = new IntOpenHashSet();
    //a stack, not a queue: the traversal order does not matter
    IntArrayList stack = new IntArrayList();
    for (VirtualFile root : roots) {
      if (root instanceof VirtualFileWithId withId) {
        stack.push(withId.getId());
      }
    }
    FSRecordsImpl vfsPeer = FSRecords.getInstance();
    while (!stack.isEmpty()) {
      int recordId = stack.popInt();
      if (result.add(recordId)) {
        ProgressManager.checkCanceled();
        vfsPeer.forEachChildOf(recordId, childId -> {
          stack.push(childId);
          return false;
        });
      }
    }
    return new FileIdsEnumeration(result);
  }

  /// The ids of the files under the roots
  //record: the scopes compare the cached enumerations by the ids
  private record FileIdsEnumeration(@NotNull IntSet ids) implements VirtualFileEnumeration {
    @Override
    public boolean contains(int fileId) {
      return ids.contains(fileId);
    }

    @Override
    public int @NotNull [] asArray() {
      return ids.toIntArray();
    }

    @Override
    public @NotNull String toString() {
      return Arrays.toString(ids.toIntArray());
    }
  }

  @Override
  public final @NotNull CharSequence getVFileName(int nameId) {
    return FSRecords.getInstance().getNameByNameId(nameId);
  }

  @Override
  public final int storeName(@NotNull String name) {
    return FSRecords.getInstance().getNameId(name);
  }

  @Override
  @RequiresWriteLock
  public final void fireEvents(@NotNull List<? extends @NotNull VFileEvent> events, @NotNull Runnable applyAction) {
    if (ManagingFS.getInstance() instanceof PersistentFSImpl persistentFS) {
      persistentFS.fireEventsImpl(events, applyAction);
    }
    else {
      super.fireEvents(events, applyAction);
    }
  }
}
