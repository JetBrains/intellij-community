// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.impl.local.windows.WindowsBufferedDirectoryStream;
import com.intellij.platform.core.nio.fs.BasicFileAttributesHolder2.FetchAttributesFilter;
import com.intellij.platform.eel.provider.EelProviderUtil;
import com.intellij.platform.eel.provider.LocalEelMachine;
import com.intellij.util.system.OS;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.function.BiPredicate;

@ApiStatus.Internal
public final class PlatformNioHelper {
  private PlatformNioHelper() { }

  /// Returns `true` for a path on the default NIO file system and accessible via the local file API –
  /// so both archives and remote Eel hosts are excluded, but files on a mounted network volume are considered local.
  public static boolean isLocalPath(@NotNull Path path) {
    return path.getFileSystem().equals(FileSystems.getDefault()) && EelProviderUtil.ownsPath(LocalEelMachine.INSTANCE, path);
  }

  private static final class SettingsHolder {
    private static final boolean useWinDirStream = Registry.is("vfs.windows.use.buffered.directory.stream", false);
  }

  public static final class Result<V> {
    private final Object value;

    private Result(Object value) {
      this.value = value;
    }

    @SuppressWarnings("unchecked")
    public V get() throws IOException {
      if (value instanceof RuntimeException re) throw re;
      if (value instanceof IOException ioe) throw ioe;
      return (V)value;
    }
  }

  /// The canned exception that [Result#get] throws when the attribute read was skipped.
  /// See [#visitDirectory(Path, Set, boolean, BiPredicate)] with `readMissingAttributes=false`.
  public static final class AttributesNotReadException extends IOException {
    private AttributesNotReadException() {
      super("The attribute read was skipped");
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
      return this;
    }
  }

  private static final Result<BasicFileAttributes> ATTRIBUTES_NOT_READ = new Result<>(new AttributesNotReadException());

  /// Whether directory enumeration for `directory` should use the Windows-native
  /// [WindowsBufferedDirectoryStream] instead of the stock [Files#newDirectoryStream].
  public static boolean useWindowsBufferedDirectoryStream(@NotNull Path directory) {
    return OS.CURRENT == OS.Windows && SettingsHolder.useWinDirStream && isLocalPath(directory);
  }

  /// A specialized alternative to [Files#newDirectoryStream] and [Files#walkFileTree].
  /// Only children whose names are in the filter set are passed to consumer.
  /// `(filter == null)` means 'no filter', i.e., all children must be passed to consumer; `filter={}` (an empty set) means 'do nothing'.
  ///
  /// @see NioFiles#readAttributes
  public static void visitDirectory(
    @NotNull Path directory,
    @Nullable Set<String> filter,
    @NotNull BiPredicate<Path, Result<BasicFileAttributes>> consumer
  ) throws IOException, SecurityException {
    visitDirectory(directory, filter, true, consumer);
  }

  /// A variant of [#visitDirectory(Path, Set, BiPredicate)] that can skip the attribute read.
  /// When `readMissingAttributes` is `false` and the directory stream did not cache the attributes of an entry,
  /// the consumer receives a result that throws [AttributesNotReadException], and no extra read is made for the entry.
  @SuppressWarnings("UnnecessaryFullyQualifiedName")
  public static void visitDirectory(
    @NotNull Path directory,
    @Nullable Set<String> filter,
    boolean readMissingAttributes,
    @NotNull BiPredicate<Path, Result<BasicFileAttributes>> consumer
  ) throws IOException, SecurityException {
    if (filter != null && filter.isEmpty()) return;  // nothing to read

    if (useWindowsBufferedDirectoryStream(directory)) {
      try (var dirStream = new WindowsBufferedDirectoryStream(directory)) {
        for (var pathAttrs : dirStream) {
          var path = pathAttrs.getFirst();
          var attrs = pathAttrs.getSecond();
          if (!consumer.test(path, new Result<>(attrs))) {
            break;
          }
        }
      }
      return;
    }

    try (var dirStream = Files.newDirectoryStream(directory, FetchAttributesFilter.ACCEPT_ALL)) {
      for (var path : dirStream) {
        if (filter != null && !filter.contains(path.getFileName().toString())) {
          continue;
        }

        var attrs = path instanceof sun.nio.fs.BasicFileAttributesHolder holder ? holder.get() : null;

        Result<BasicFileAttributes> result;
        if (attrs != null) {
          result = new Result<>(attrs);
        }
        else if (!readMissingAttributes) {
          result = ATTRIBUTES_NOT_READ;
        }
        else {
          try {
            result = new Result<>(NioFiles.readAttributes(path));
          }
          catch (IOException | RuntimeException e) {
            result = new Result<>(e);
          }
        }

        if (!consumer.test(path, result)) {
          break;
        }
      }
    }
  }

  /// Recursively walks the directory tree rooted at `root`, driving the given [FileVisitor].
  /// When eligible (see [#useWindowsBufferedDirectoryStream]) directory entries are sourced from the
  /// Windows-native [WindowsBufferedDirectoryStream]; otherwise this delegates to [Files#walkFileTree].
  /// Reproduces [Files#walkFileTree]'s no-options semantics (`NOFOLLOW_LINKS`, unbounded depth).
  public static void walkFileTree(@NotNull Path root, @NotNull FileVisitor<Path> visitor) throws IOException {
    if (useWindowsBufferedDirectoryStream(root)) {
      WindowsBufferedFileTreeWalker.walk(root, visitor);
    }
    else {
      Files.walkFileTree(root, visitor);
    }
  }
}
