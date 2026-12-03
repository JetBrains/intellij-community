// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ZipOutputWrapper implements AutoCloseable {
  private final ZipOutputStream myOut;
  private final Set<String> myDirs = new TreeSet<>();

  public ZipOutputWrapper(OutputStream stream) {
    myOut = new ZipOutputStream(new BufferedOutputStream(stream));
  }

  public void zipEntry(ZipEntry entry, InputStream from) throws IOException {
    if (entry.isDirectory()) {
      addDirs(entry.getName(), true);
    }
    else {
      zipEntry(entry.getName(), from);
    }
  }

  public void zipEntry(String entryPath, InputStream from) throws IOException {
    var tempOut = new ByteArrayOutputStream();
    from.transferTo(tempOut);
    zipBytes(entryPath, tempOut);
  }

  public void zipFile(String entryPath, Path file) throws IOException {
    if (Files.isDirectory(file)) {
      throw new IllegalArgumentException("Doesn't make sense");
    }
    try (var from = new BufferedInputStream(Files.newInputStream(file))) {
      zipEntry(new ZipEntry(entryPath), from);
    }
  }

  private void zipBytes(String entryPath, ByteArrayOutputStream byteOut) throws IOException {
    addDirs(entryPath, false);

    var entry = new ZipEntry(entryPath);
    myOut.putNextEntry(entry);
    byteOut.writeTo(myOut);
    myOut.closeEntry();
  }

  private void addDirs(String relPath, boolean isDir) {
    if (isDir && !relPath.endsWith("/")) relPath += "/";
    var index = 0;
    while ((index = relPath.indexOf('/', index + 1)) != -1) {
      myDirs.add(relPath.substring(0, index));
    }
  }

  public void finish() throws IOException {
    for (var each : myDirs) {
      if (!each.endsWith("/")) each += "/";
      var e = new ZipEntry(each);
      e.setMethod(ZipEntry.STORED);
      e.setSize(0);
      e.setCrc(0);
      myOut.putNextEntry(e);
      myOut.closeEntry();
    }
  }

  @Override
  public void close() throws IOException {
    myOut.close();
  }
}
