// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static com.intellij.updater.Runner.LOG;

public class CreateAction extends PatchAction {
  public CreateAction(Patch patch, String path) {
    super(patch, path, Digester.INVALID);
  }

  public CreateAction(Patch patch, DataInputStream in) throws IOException {
    super(patch, in);
  }

  @Override
  protected void doBuildPatchFile(Path olderFile, Path newerFile, ZipOutputStream patchOutput) throws IOException {
    patchOutput.putNextEntry(new ZipEntry(getPath()));

    if (!Files.isDirectory(newerFile, LinkOption.NOFOLLOW_LINKS)) {
      var type = getFileType(newerFile);
      writeFileType(patchOutput, type);
      if (type == FileType.SYMLINK) {
        writeLinkInfo(newerFile, patchOutput);
      }
      else {
        Files.copy(newerFile, patchOutput);
      }
    }

    patchOutput.closeEntry();
  }

  private static void writeLinkInfo(Path file, OutputStream out) throws IOException {
    var target = Files.readSymbolicLink(file).toString();
    if (target.isEmpty()) throw new IOException("Invalid link: " + file);
    var bytes = target.getBytes(StandardCharsets.UTF_8);
    out.write(bytes.length);
    out.write(bytes);
  }

  @Override
  public ValidationResult validate(Path toDir) throws IOException {
    var toFile = getFile(toDir);
    var result = doValidateAccess(toFile, ValidationResult.Action.CREATE, true);
    if (result != null) return result;

    if (!isOptional() && Files.exists(toFile)) {
      var options = (
        myPatch.isStrict()
        ? List.of(ValidationResult.Option.REPLACE)
        : List.of(ValidationResult.Option.REPLACE, ValidationResult.Option.KEEP)
      );
      var message = UpdaterUI.message("file.exists");
      var details = "checksum 0x" + Long.toHexString(myPatch.digestFile(toFile));
      return new ValidationResult(ValidationResult.Kind.CONFLICT, getPath(), ValidationResult.Action.CREATE, message, details, options);
    }
    return null;
  }

  @Override
  protected boolean isModified(Path toFile) {
    return false;
  }

  @Override
  protected void doApply(ZipFile patchFile, Path backupDir, Path toFile) throws IOException {
    LOG.info("Create action. File: " + toFile.toAbsolutePath());
    prepareToWriteFile(toFile);

    var entry = Utils.getZipEntry(patchFile, getPath());
    if (entry.isDirectory()) {
      Files.createDirectory(toFile);
    }
    else {
      try (var in = Utils.findEntryInputStreamForEntry(patchFile, entry)) {
        if (in == null) {
          throw new IOException("Invalid entry " + getPath());
        }

        var type = readFileType(in);
        if (type == FileType.SYMLINK) {
          Utils.createLink(readLinkInfo(in), toFile);
        }
        else {
          Utils.copyStreamToFile(in, toFile);
          if (type == FileType.EXECUTABLE_FILE) {
            Utils.setExecutable(toFile);
          }
        }
      }
    }
  }

  private static void prepareToWriteFile(Path file) throws IOException {
    if (Files.exists(file)) {
      Utils.delete(file);
      return;
    }

    while (file != null && !Files.exists(file)) {
      file = file.getParent();
    }
    if (file != null && !Files.isDirectory(file)) {
      Utils.delete(file);
    }
  }

  private static String readLinkInfo(InputStream in) throws IOException {
    var length = in.read();
    if (length <= 0) throw new IOException("Stream format error");
    var bytes = Utils.readBytes(in, length);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  @Override
  protected void doRevert(Path toFile, Path backupFile) throws IOException {
    Utils.delete(toFile);
  }
}
