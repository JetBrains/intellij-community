// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static com.intellij.updater.Runner.LOG;

public class DeleteAction extends PatchAction {
  public DeleteAction(Patch patch, String path, long checksum) {
    super(patch, path, checksum);
  }

  public DeleteAction(Patch patch, DataInputStream in) throws IOException {
    super(patch, in);
  }

  @Override
  public void doBuildPatchFile(File olderDir, File newerFile, ZipOutputStream patchOutput) {
    // do nothing
  }

  @Override
  public ValidationResult validate(File toDir) throws IOException {
    var toFile = getFile(toDir);
    var result = doValidateAccess(toFile, ValidationResult.Action.DELETE, false);
    if (result != null) return result;

    if (myPatch.validateDeletion(getPath()) && toFile.exists() && isModified(toFile)) {
      var options = (
        myPatch.isStrict()
        ? List.of(ValidationResult.Option.DELETE)
        : List.of(ValidationResult.Option.DELETE, ValidationResult.Option.KEEP)
      );
      if (getChecksum() == Digester.INVALID) {
        var action = ValidationResult.Action.VALIDATE;
        var details = "checksum 0x" + Long.toHexString(myPatch.digestFile(toFile));
        return new ValidationResult(ValidationResult.Kind.CONFLICT, getPath(), action, UpdaterUI.message("file.unexpected"), details, options);
      }
      else {
        var action = ValidationResult.Action.DELETE;
        var details = "expected 0x" + Long.toHexString(getChecksum()) + ", actual 0x" + Long.toHexString(myPatch.digestFile(toFile));
        return new ValidationResult(ValidationResult.Kind.CONFLICT, getPath(), action, UpdaterUI.message("file.modified"), details, options);
      }
    }

    return null;
  }

  @Override
  protected boolean doShouldApply(File toDir) {
    return getFile(toDir).exists();
  }

  @Override
  protected void doBackup(File toFile, File backupFile) throws IOException {
    Utils.copy(toFile, backupFile, false);
  }

  @Override
  protected void doApply(ZipFile patchFile, File backupDir, File toFile) throws IOException {
    LOG.info("Delete action. File: " + toFile.getAbsolutePath());

    // a directory can be deleted only when it does not contain any user's content
    var canDelete = true;
    if (Files.isDirectory(toFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
      try (var children = Files.list(toFile.toPath())) {
        canDelete = children.findAny().isEmpty();
      }
    }

    if (canDelete) {
      LOG.info("Delete: " + toFile.getAbsolutePath());
      Utils.delete(toFile);
    }
    else {
      LOG.info("Preserved: " + toFile.getAbsolutePath());
    }
  }

  @Override
  protected void doRevert(File toFile, File backupFile) throws IOException {
    if (!Files.exists(toFile.toPath()) || Files.isDirectory(toFile.toPath(), LinkOption.NOFOLLOW_LINKS) || isModified(toFile)) {
      Utils.copy(backupFile, toFile, true);
    }
  }
}
