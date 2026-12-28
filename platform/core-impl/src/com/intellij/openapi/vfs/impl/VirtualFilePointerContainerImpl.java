// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.impl;

import com.intellij.ide.highlighter.ArchiveFileType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TraceableDisposable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileVisitor;
import com.intellij.openapi.vfs.pointers.VirtualFilePointer;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerContainer;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerListener;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ConcurrentList;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.URLUtil;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Predicate;

@ApiStatus.Internal
public final class VirtualFilePointerContainerImpl extends TraceableDisposable implements VirtualFilePointerContainer, Disposable {
  @SuppressWarnings("LoggerInitializedWithForeignClass") private static final Logger LOG = Logger.getInstance(VirtualFilePointerContainer.class);

  public static final String URL_ATTR = "url";
  public static final String JAR_DIRECTORY_ELEMENT = "jarDirectory";
  public static final String RECURSIVE_ATTR = "recursive";

  private static final int UNINITIALIZED = -1;
  private static final boolean TRACE_CREATION = LOG.isDebugEnabled() || ApplicationManager.getApplication().isUnitTestMode();
  private static final AtomicReferenceFieldUpdater<VirtualFilePointerContainerImpl, CachedThings> CACHED_THINGS =
    AtomicReferenceFieldUpdater.newUpdater(VirtualFilePointerContainerImpl.class, CachedThings.class, "myCachedThings");

  private final ConcurrentList<VirtualFilePointer> myList = ContainerUtil.createConcurrentList();
  private final ConcurrentList<VirtualFilePointer> myJarDirectories = ContainerUtil.createConcurrentList();
  private final ConcurrentList<VirtualFilePointer> myJarRecursiveDirectories = ContainerUtil.createConcurrentList();
  private final VirtualFilePointerManager myVirtualFilePointerManager;
  private final Disposable myParent;
  private final VirtualFilePointerListener myListener;
  private volatile CachedThings myCachedThings = CachedThings.empty(UNINITIALIZED);
  private boolean myDisposed;

  @ApiStatus.Internal
  public VirtualFilePointerContainerImpl(
    @NotNull VirtualFilePointerManager manager,
    @NotNull Disposable parentDisposable,
    @Nullable VirtualFilePointerListener listener
  ) {
    super(TRACE_CREATION && !ApplicationManagerEx.isInStressTest());
    myVirtualFilePointerManager = manager;
    myParent = parentDisposable;
    myListener = listener;
  }

  @Override
  public void readExternal(@NotNull Element rootChild, @NotNull String childName, boolean externalizeJarDirectories) throws InvalidDataException {
    List<Element> urls = rootChild.getChildren(childName);
    addAll(ContainerUtil.map(urls, url -> url.getAttributeValue(URL_ATTR)));
    if (externalizeJarDirectories) {
      List<Element> jarDirs = rootChild.getChildren(JAR_DIRECTORY_ELEMENT);
      for (Element jarDir : jarDirs) {
        String url = jarDir.getAttributeValue(URL_ATTR);
        if (url == null) throw new InvalidDataException("path element without url: " + JDOMUtil.getValue(jarDir));
        boolean recursive = Boolean.parseBoolean(jarDir.getAttributeValue(RECURSIVE_ATTR, "false"));
        addJarDirectory(url, recursive);
      }
    }
  }

  @Override
  public void writeExternal(@NotNull Element element, @NotNull String childElementName, boolean externalizeJarDirectories) {
    for (VirtualFilePointer pointer : myList) {
      String url = pointer.getUrl();
      if (url.isEmpty()) continue;  // pointer is disposed, avoid externalizing garbage
      Element rootPathElement = new Element(childElementName);
      rootPathElement.setAttribute(URL_ATTR, url);
      element.addContent(rootPathElement);
    }
    if (externalizeJarDirectories) {
      writeJarDirs(myJarDirectories, element, Boolean.toString(false));
      writeJarDirs(myJarRecursiveDirectories, element, Boolean.toString(true));
    }
  }

  private static void writeJarDirs(List<VirtualFilePointer> jarDirectories, Element element, String recursive) {
    List<VirtualFilePointer> copy = new ArrayList<>(jarDirectories);
    copy.sort(Comparator.comparing(VirtualFilePointer::getUrl, String.CASE_INSENSITIVE_ORDER));
    for (VirtualFilePointer pointer : copy) {
      element.addContent(new Element(JAR_DIRECTORY_ELEMENT)
        .setAttribute(URL_ATTR, pointer.getUrl())
        .setAttribute(RECURSIVE_ATTR, recursive)
      );
    }
  }

  @Override
  public void moveUp(@NotNull String url) {
    int index = indexOf(url);
    if (index <= 0) return;
    ContainerUtil.swapElements(myList, index - 1, index);
    dropCaches();
  }

  @Override
  public void moveDown(@NotNull String url) {
    int index = indexOf(url);
    if (index < 0 || index + 1 >= myList.size()) return;
    ContainerUtil.swapElements(myList, index, index + 1);
    dropCaches();
  }

  private int indexOf(@NotNull String url) {
    for (int i = 0; i < myList.size(); i++) {
      VirtualFilePointer pointer = myList.get(i);
      if (url.equals(pointer.getUrl())) {
        return i;
      }
    }
    return -1;
  }

  @Override
  public void killAll() {
    myList.clear();
    myJarDirectories.clear();
    myJarRecursiveDirectories.clear();
  }

  @Override
  public void add(@NotNull VirtualFile file) {
    checkDisposed();
    myList.addIfAbsent(create(file));
    dropCaches();
  }

  @Override
  public void add(@NotNull String url) {
    checkDisposed();
    myList.addIfAbsent(create(url));
    dropCaches();
  }

  @Override
  public void remove(@NotNull VirtualFilePointer pointer) {
    checkDisposed();
    boolean result = myList.remove(pointer);
    dropCaches();
    LOG.assertTrue(result);
  }

  @Override
  public @NotNull List<VirtualFilePointer> getList() {
    checkDisposed();
    return Collections.unmodifiableList(myList);
  }

  @Override
  public void addAll(@NotNull VirtualFilePointerContainer that) {
    checkDisposed();

    addAll(Arrays.asList(that.getUrls()));

    List<VirtualFilePointer> jarDups = ContainerUtil.map(((VirtualFilePointerContainerImpl)that).myJarDirectories, this::duplicate);
    List<VirtualFilePointer> jarRecursiveDups = ContainerUtil.map(((VirtualFilePointerContainerImpl)that).myJarRecursiveDirectories, this::duplicate);
    myJarDirectories.addAllAbsent(jarDups);
    myJarRecursiveDirectories.addAllAbsent(jarRecursiveDups);
    dropCaches();
  }

  public void addAll(@NotNull Collection<String> urls) {
    // optimization: faster than calling .add() one by one
    myList.addAllAbsent(ContainerUtil.map(urls, url->create(url)));
  }

  /**
   * Call it after each change of the lists.
   * The new instance fails the publication in {@link #cacheThings} of each build that started before the change.
   */
  private void dropCaches() {
    myCachedThings = CachedThings.empty(UNINITIALIZED); // UNINITIALIZED never equals myVirtualFilePointerManager.getModificationCount()
  }

  @Override
  public String @NotNull [] getUrls() {
    if (myCachedThings.modificationCount == UNINITIALIZED) {
      // optimization: when querying urls, and nothing was cached yet, do not access disk (in cacheThings()) - can be expensive
      return ContainerUtil.map2Array(myList, ArrayUtil.EMPTY_STRING_ARRAY, VirtualFilePointer::getUrl);
    }
    return getOrCache().urls;
  }

  private @NotNull CachedThings getOrCache() {
    checkDisposed();
    CachedThings cached = myCachedThings;
    long modificationCount = myVirtualFilePointerManager.getModificationCount();
    return cached.modificationCount == modificationCount ? cached : cacheThings(cached, modificationCount);
  }

  /**
   * Builds the things from the current lists and caches them only when no {@link #dropCaches} happened after {@code cached} was read.
   * The caller reads {@code modificationCount} before the build, so a change of the count during the build makes the cache invalid.
   */
  private @NotNull CachedThings cacheThings(@NotNull CachedThings cached, long modificationCount) {
    CachedThings result;
    if (isEmpty()) {
      result = CachedThings.empty(modificationCount);
    }
    else {
      List<VirtualFile> cachedFiles = new ArrayList<>(myList.size());
      List<String> cachedUrls = new ArrayList<>(myList.size());
      List<VirtualFile> cachedDirectories = new ArrayList<>(myList.size() / 3);
      boolean allFilesAreDirs = true;
      for (VirtualFilePointer v : myList) {
        VirtualFile file = v.getFile();
        String url = v.getUrl();
        cachedUrls.add(url);
        if (file != null) {
          cachedFiles.add(file);
          if (file.isDirectory()) {
            cachedDirectories.add(file);
          }
          else {
            allFilesAreDirs = false;
          }
        }
      }
      for (VirtualFilePointer jarDirectoryPtr : myJarDirectories) {
        VirtualFile jarDirectory = jarDirectoryPtr.getFile();
        if (jarDirectory != null) {
          // getFiles() must return files under jar directories but must not return jarDirectories themselves
          cachedDirectories.remove(jarDirectory);

          VirtualFile[] children = jarDirectory.getChildren();
          for (VirtualFile file : children) {
            if (!file.isDirectory() && FileTypeRegistry.getInstance().getFileTypeByFileName(file.getNameSequence()) == ArchiveFileType.INSTANCE) {
              VirtualFile jarRoot = StandardFileSystems.jar().findFileByPath(file.getPath() + URLUtil.JAR_SEPARATOR);
              if (jarRoot != null) {
                cachedFiles.add(jarRoot);
                cachedDirectories.add(jarRoot);
              }
            }
          }
        }
      }
      for (VirtualFilePointer jarDirectoryPtr : myJarRecursiveDirectories) {
        VirtualFile jarDirectory = jarDirectoryPtr.getFile();
        if (jarDirectory != null) {
          // getFiles() must return files under jar directories but must not return jarDirectories themselves
          cachedDirectories.remove(jarDirectory);

          VfsUtilCore.visitChildrenRecursively(jarDirectory, new VirtualFileVisitor<Void>() {
            @Override
            public boolean visitFile(@NotNull VirtualFile file) {
              if (!file.isDirectory() && FileTypeRegistry.getInstance().getFileTypeByFileName(file.getNameSequence()) == ArchiveFileType.INSTANCE) {
                VirtualFile jarRoot = StandardFileSystems.jar().findFileByPath(file.getPath() + URLUtil.JAR_SEPARATOR);
                if (jarRoot != null) {
                  cachedFiles.add(jarRoot);
                  cachedDirectories.add(jarRoot);
                  return false;
                }
              }
              return true;
            }
          });
        }
      }
      String[] urlsArray = ArrayUtilRt.toStringArray(cachedUrls);
      VirtualFile[] directories = VfsUtilCore.toVirtualFileArray(cachedDirectories);
      VirtualFile[] files = allFilesAreDirs ? directories : VfsUtilCore.toVirtualFileArray(cachedFiles);
      result = new CachedThings(modificationCount, urlsArray, files, directories);
    }
    CACHED_THINGS.compareAndSet(this, cached, result);
    return result;
  }

  @Override
  public boolean isEmpty() {
    return myList.isEmpty() && myJarDirectories.isEmpty() && myJarRecursiveDirectories.isEmpty();
  }

  @Override
  public VirtualFile @NotNull [] getFiles() {
    return getOrCache().files;
  }

  @Override
  public VirtualFile @NotNull [] getDirectories() {
    return getOrCache().directories;
  }

  @Override
  public @Nullable VirtualFilePointer findByUrl(@NotNull String url) {
    checkDisposed();
    for (VirtualFilePointer pointer : ContainerUtil.concat(myList, myJarDirectories, myJarRecursiveDirectories)) {
      if (url.equals(pointer.getUrl())) return pointer;
    }
    return null;
  }

  @Override
  public void clear() {
    killAll();
    dropCaches();
  }

  @Override
  public int size() {
    return myList.size()+myJarDirectories.size()+myJarRecursiveDirectories.size();
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof VirtualFilePointerContainerImpl)) return false;

    VirtualFilePointerContainerImpl impl = (VirtualFilePointerContainerImpl)o;

    return myList.equals(impl.myList) &&
           myJarDirectories.equals(impl.myJarDirectories) &&
           myJarRecursiveDirectories.equals(impl.myJarRecursiveDirectories);
  }

  @Override
  public int hashCode() {
    return myList.hashCode();
  }

  private @NotNull VirtualFilePointer create(@NotNull VirtualFile file) {
    return myVirtualFilePointerManager.create(file, myParent, myListener);
  }

  private @NotNull VirtualFilePointer create(@NotNull String url) {
    return myVirtualFilePointerManager.create(url, myParent, myListener);
  }

  private @NotNull VirtualFilePointer duplicate(@NotNull VirtualFilePointer virtualFilePointer) {
    return myVirtualFilePointerManager.duplicate(virtualFilePointer, myParent, myListener);
  }

  @Override
  public @NotNull String toString() {
    return (
      "VFPContainer: " + myList +
      (myJarDirectories.isEmpty() ? "" : ", jars: " + myJarDirectories) +
      (myJarRecursiveDirectories.isEmpty() ? "" : ", jars(recursively): " + myJarRecursiveDirectories)
    );
  }

  @Override
  public @NotNull VirtualFilePointerContainer clone(@NotNull Disposable parent) {
    return clone(parent, null);
  }

  @Override
  public @NotNull VirtualFilePointerContainer clone(@NotNull Disposable parent, @Nullable VirtualFilePointerListener listener) {
    checkDisposed();
    VirtualFilePointerContainerImpl clone = (VirtualFilePointerContainerImpl)myVirtualFilePointerManager.createContainer(parent, listener);

    List<VirtualFilePointer> toAdd = ContainerUtil.map(myList, p -> clone.create(p.getUrl()));
    clone.myList.addAll(toAdd);
    clone.addAllJarDirectories(ContainerUtil.map(myJarDirectories, VirtualFilePointer::getUrl), false);
    clone.addAllJarDirectories(ContainerUtil.map(myJarRecursiveDirectories, VirtualFilePointer::getUrl), true);
    return clone;
  }

  @Override
  public void dispose() {
    checkDisposed();
    myDisposed = true;
    kill(null);
    clear();
  }

  private void checkDisposed() {
    if (myDisposed) {
      throwDisposalError("Already disposed:\n" + getStackTrace());
    }
  }

  @Override
  public void addJarDirectory(@NotNull String directoryUrl, boolean recursively) {
    VirtualFilePointer pointer = myVirtualFilePointerManager.createDirectoryPointer(directoryUrl, recursively, myParent, myListener);
    (recursively ? myJarRecursiveDirectories : myJarDirectories).addIfAbsent(pointer);
    myList.addIfAbsent(pointer); // hack. jar directories need to be contained in class roots too (for externalization compatibility) but be ignored in getFiles()
    dropCaches();
  }

  /** optimization: faster than calling {@link #addJarDirectory(String, boolean)} one by one */
  public void addAllJarDirectories(@NotNull Collection<String> directoryUrls, boolean recursively) {
    if (directoryUrls.isEmpty()) return;
    List<VirtualFilePointer> pointers = ContainerUtil.map(directoryUrls, url -> myVirtualFilePointerManager.createDirectoryPointer(url, recursively, myParent, myListener));
    (recursively ? myJarRecursiveDirectories : myJarDirectories).addAllAbsent(pointers);
    myList.addAllAbsent(pointers); // hack. jar directories need to be contained in class roots too (for externalization compatibility) but be ignored in getFiles()
    dropCaches();
  }

  @Override
  public boolean removeJarDirectory(@NotNull String directoryUrl) {
    Predicate<VirtualFilePointer> filter = ptr -> FileUtil.pathsEqual(ptr.getUrl(), directoryUrl);
    boolean removed0 = myList.removeIf(filter);
    boolean removed1 = myJarDirectories.removeIf(filter);
    boolean removed2 = myJarRecursiveDirectories.removeIf(filter);
    dropCaches();
    return removed0 || removed1 || removed2;
  }

  @Override
  public @Unmodifiable @NotNull List<Pair<String, Boolean>> getJarDirectories() {
    List<Pair<String, Boolean>> jars = ContainerUtil.map(myJarDirectories, ptr -> Pair.create(ptr.getUrl(), false));
    List<Pair<String, Boolean>> recJars = ContainerUtil.map(myJarRecursiveDirectories, ptr -> Pair.create(ptr.getUrl(), true));
    return ContainerUtil.concat(jars, recJars);
  }

  private static final class CachedThings {
    final long modificationCount;
    final String @NotNull [] urls;
    final VirtualFile @NotNull [] files;
    final VirtualFile @NotNull [] directories;

    CachedThings(long modificationCount,
                 String @NotNull [] urls,
                 VirtualFile @NotNull [] files,
                 VirtualFile @NotNull [] directories) {
      this.modificationCount = modificationCount;
      this.urls = urls;
      this.files = files;
      this.directories = directories;
    }

    /** Returns a new instance on each call, because {@link #cacheThings} compares the instances. */
    static @NotNull CachedThings empty(long modificationCount) {
      return new CachedThings(modificationCount, ArrayUtilRt.EMPTY_STRING_ARRAY, VirtualFile.EMPTY_ARRAY, VirtualFile.EMPTY_ARRAY);
    }
  }
}
