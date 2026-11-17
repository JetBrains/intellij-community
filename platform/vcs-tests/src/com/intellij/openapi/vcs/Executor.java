// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

public final class Executor {
  private static final Logger LOG = Logger.getInstance(Executor.class);

  private static String ourCurrentDir;

  private static void cdAbs(@NotNull String absolutePath) {
    ourCurrentDir = absolutePath;
    debug("# cd " + shortenPath(absolutePath));
  }

  public static void debug(@NotNull String msg) {
    if (!StringUtil.isEmptyOrSpaces(msg)) {
      LOG.info(msg);
    }
  }

  private static void cdRel(@NotNull String relativePath) {
    cd(ourCurrentDir().resolve(relativePath));
  }

  public static void cd(@NotNull File dir) {
    cd(dir.toPath());
  }

  public static void cd(@NotNull Path dir) {
    cdAbs(dir.toAbsolutePath().normalize().toString());
  }

  public static void cd(@NotNull String relativeOrAbsolutePath) {
    if (relativeOrAbsolutePath.startsWith("/") ||
        relativeOrAbsolutePath.startsWith("\\\\") ||
        (relativeOrAbsolutePath.length() > 1 && relativeOrAbsolutePath.charAt(1) == ':')) {
      cdAbs(relativeOrAbsolutePath);
    }
    else {
      cdRel(relativeOrAbsolutePath);
    }
  }

  public static void cd(@NotNull VirtualFile dir) {
    cd(dir.toNioPath());
  }

  public static String pwd() {
    return ourCurrentDir;
  }

  public static @NotNull File touch(String filePath) {
    try {
      var file = childNio(filePath);
      assert !Files.exists(file) : "File " + file + " shouldn't exist yet";
      var parent = file.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.createFile(file);
      debug("# touch " + filePath);
      return file.toFile();
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public static @NotNull File touch(@NotNull String fileName, @NotNull String content) {
    File filePath = touch(fileName);
    echo(fileName, content);
    return filePath;
  }

  public static void echo(@NotNull String fileName, @NotNull String content) {
    try {
      appendNio(childNio(fileName), content);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public static void overwrite(@NotNull String fileName, @NotNull String content) throws IOException {
    overwriteNio(childNio(fileName), content);
  }

  public static void overwrite(@NotNull File file, @NotNull String content) throws IOException {
    overwriteNio(file.toPath(), content);
  }

  private static void overwriteNio(@NotNull Path file, @NotNull String content) throws IOException {
    var parent = file.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Files.writeString(file, content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
  }

  public static void append(@NotNull File file, @NotNull String content) throws IOException {
    appendNio(file.toPath(), content);
  }

  public static void append(@NotNull String fileName, @NotNull String content) throws IOException {
    appendNio(childNio(fileName), content);
  }

  private static void appendNio(@NotNull Path file, @NotNull String content) throws IOException {
    var parent = file.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Files.writeString(file, content, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }

  public static void rm(@NotNull String fileName) {
    deleteRecursively(childNio(fileName));
  }

  public static void rm(@NotNull File file) {
    deleteRecursively(file.toPath());
  }

  private static void deleteRecursively(@NotNull Path path) {
    try {
      NioFiles.deleteRecursively(path);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @SuppressWarnings("SplitModeApiUsage")
  public static @NotNull File mkdir(@NotNull String dirName) {
    var dir = childNio(dirName);
    try {
      Files.createDirectories(dir);
    }
    catch (IOException e) {
      throw new RuntimeException("Directory " + dirName + " was not created on [" + dir + "]", e);
    }
    debug("# mkdir " + dirName);
    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(dir);
    return dir.toFile();
  }

  public static @NotNull String cat(@NotNull String fileName) {
    try {
      String content = Files.readString(childNio(fileName));
      debug("# cat " + fileName);
      return content;
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public static void cp(@NotNull String fileName, @NotNull File destinationDir) {
    try {
      var target = destinationDir.toPath().resolve(fileName);
      var parent = target.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.copy(childNio(fileName), target);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public static @NotNull List<String> splitCommandInParameters(@NotNull String command) {
    List<String> split = new ArrayList<>();

    boolean insideParam = false;
    StringBuilder currentParam = new StringBuilder();
    for (char c : command.toCharArray()) {
      boolean flush = false;
      if (insideParam) {
        if (c == '\'') {
          insideParam = false;
          flush = true;
        }
        else {
          currentParam.append(c);
        }
      }
      else if (c == '\'') {
        insideParam = true;
      }
      else if (c == ' ') {
        flush = true;
      }
      else {
        currentParam.append(c);
      }

      if (flush) {
        if (!StringUtil.isEmptyOrSpaces(currentParam.toString())) {
          split.add(currentParam.toString());
        }
        currentParam = new StringBuilder();
      }
    }

    // last flush
    if (!StringUtil.isEmptyOrSpaces(currentParam.toString())) {
      split.add(currentParam.toString());
    }
    return split;
  }



  private static @NotNull String shortenPath(@NotNull String path) {
    String[] split = path.split("/");
    if (split.length > 3) {
      // split[0] is empty, because the path starts from /
      return String.format("/%s/.../%s/%s", split[1], split[split.length - 2], split[split.length - 1]);
    }
    return path;
  }

  public static @NotNull Path childNio(@NotNull String fileName) {
    return ourCurrentDir().resolve(fileName);
  }

  public static @NotNull File child(@NotNull String fileName) {
    return childNio(fileName).toFile();
  }

  public static @NotNull FilePath childPath(@NotNull String fileName) {
    var child = childNio(fileName);
    return VcsUtil.getFilePath(child, Files.isDirectory(child));
  }

  public static @NotNull Path ourCurrentDir() {
    assert ourCurrentDir != null : "Current dir hasn't been initialized yet. Call cd at least once before any other command.";
    return Path.of(ourCurrentDir);
  }
}
