// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs;

import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.annotations.RequiresWriteLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Collections;

public interface FileSystemInterface {
  // default values for missing files (same as in corresponding java.io.File methods)
  long DEFAULT_LENGTH = 0;
  long DEFAULT_TIMESTAMP = 0;

  boolean exists(@NotNull VirtualFile file);

  String @NotNull [] list(@NotNull VirtualFile file);

  boolean isDirectory(@NotNull VirtualFile file);

  long getTimeStamp(@NotNull VirtualFile file);

  void setTimeStamp(@NotNull VirtualFile file, long timeStamp) throws IOException;

  boolean isWritable(@NotNull VirtualFile file);

  void setWritable(@NotNull VirtualFile file, boolean writableFlag) throws IOException;

  boolean isSymLink(@NotNull VirtualFile file);

  @Nullable String resolveSymLink(@NotNull VirtualFile file);

  /**
   * Returns all virtual files under which the given path is known in the VFS, starting with virtual file for the passed path.
   * Please note, that it is guaranteed to find all aliases only if path is canonical.
   */
  default @Unmodifiable @NotNull Iterable<@NotNull VirtualFile> findCachedFilesForPath(@NotNull String path) {
    return Collections.emptyList();
  }

  /**
   * Resolves the path to {@link VirtualFile}, but does not cache anything _new_ during the resolution process.
   * <p>
   * Contrary to {@link com.intellij.openapi.vfs.VirtualFileSystem#findFileByPath(String)} this method wraps an already
   * cached {@link VirtualFile}, if such a file is already cached for a path, but if there is no file cached yet for the
   * path -- this method returns a 'transient' {@link VirtualFile} instance without putting it into VFS cache.
   * <p>
   * In <b>both</b> cases returned {@link VirtualFile} implements {@link CacheAvoidingVirtualFile} interface, and does NOT
   * cache any data about it. So this method uses already cached data, but never caches _new_ data during its execution.
   * Also, returned {@link VirtualFile} instance avoids caching during {@link VirtualFile#getChildren()} calls -- so the
   * in-depth tree walking starting from this file is cache-less.
   *
   * @return {@link VirtualFile} for the path, if it is already resolved and cached, transient file otherwise
   * @see com.intellij.openapi.vfs.VirtualFileManager#findFileByUrlWithoutCaching(String)
   * @see CacheAvoidingVirtualFile
   * @see com.intellij.openapi.vfs.newvfs.TransientVirtualFileImpl
   * @see com.intellij.openapi.vfs.newvfs.CacheAvoidingVirtualFileWrapper
   */
  @ApiStatus.Internal
  default @Nullable VirtualFile findFileByPathWithoutCaching(@NotNull @NonNls String path) {
    throw new UnsupportedOperationException("Method not implemented");
  }

  @RequiresWriteLock
  @NotNull VirtualFile createChildDirectory(@Nullable Object requestor, @NotNull VirtualFile parent, @NotNull String dir)
    throws IOException;

  @RequiresWriteLock
  @NotNull VirtualFile createChildFile(@Nullable Object requestor, @NotNull VirtualFile parent, @NotNull String file) throws IOException;

  @RequiresWriteLock
  void deleteFile(Object requestor, @NotNull VirtualFile file) throws IOException;

  @RequiresWriteLock
  void moveFile(Object requestor, @NotNull VirtualFile file, @NotNull VirtualFile newParent) throws IOException;

  @RequiresWriteLock
  void renameFile(Object requestor, @NotNull VirtualFile file, @NotNull String newName) throws IOException;

  @RequiresWriteLock
  @NotNull VirtualFile copyFile(Object requestor, @NotNull VirtualFile file, @NotNull VirtualFile newParent, @NotNull String copyName)
    throws IOException;

  /**
   * Returns content of a virtual file as a byte array. File content can be obtained eiter from VFS cache or real file system. Side
   * effect of this method is that the content may be cached in the VFS cache.
   *
   * @see com.intellij.openapi.vfs.newvfs.persistent.PersistentFS#contentsToByteArray(VirtualFile, boolean)
   */
  byte @NotNull [] contentsToByteArray(@NotNull VirtualFile file) throws IOException;

  /** Does NOT strip the BOM from the beginning of the stream, unlike the {@link VirtualFile#getInputStream()} */
  @NotNull InputStream getInputStream(@NotNull VirtualFile file) throws IOException;

  /**
   * Same as {@link #contentsToByteArray(VirtualFile)}, but returns only the first {@code prefixLength} bytes of the file content
   * (fewer, if the file is shorter). Does NOT strip the BOM, like {@link #getInputStream(VirtualFile)}.
   * <p/>
   * On file systems with long roundtrip time (e.g. remote file systems) this method could be implemented with a single
   * round-trip, while default implementation via {@link #getInputStream(VirtualFile)} requires >=2 roundtrips.
   */
  @ApiStatus.Internal
  default byte @NotNull [] contentPrefixToByteArray(@NotNull VirtualFile file, int prefixLength) throws IOException {
    try (InputStream stream = getInputStream(file)) {
      byte[] buffer = new byte[prefixLength];
      int total = 0;
      // core-api is Java 8: no InputStream.readNBytes()
      while (total < prefixLength) {
        int n = stream.read(buffer, total, prefixLength - total);
        if (n < 0) break;
        total += n;
      }
      return total == prefixLength ? buffer : Arrays.copyOf(buffer, total);
    }
  }

  /** Does NOT add the BOM to the beginning of the stream, unlike the {@link VirtualFile#getOutputStream(Object)} */
  @NotNull OutputStream getOutputStream(@NotNull VirtualFile file, Object requestor, long modStamp, long timeStamp) throws IOException;
  
  /** @return length of the given file, in bytes, or 0 if the file is not a regular file */
  long getLength(@NotNull VirtualFile file);
}