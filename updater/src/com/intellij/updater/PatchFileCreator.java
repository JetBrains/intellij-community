// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static com.intellij.updater.Runner.LOG;

public final class PatchFileCreator {
  private static final String PATCH_INFO_FILE_NAME = ".patch-info";

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  public static Patch create(PatchSpec spec, File patchFile, Path cacheDir) throws IOException {
    LOG.info("Creating the patch file '" + patchFile + "'...");
    System.out.println("Creating the patch file '" + patchFile + "'...");

    var patchInfo = new Patch(spec);

    LOG.info("Packing entries...");
    System.out.println("Packing entries...");

    var actions = patchInfo.getActions();
    var olderDir = new File(spec.getOldFolder());
    var newerDir = new File(spec.getNewFolder());
    var executor = Executors.newFixedThreadPool(Math.max(Runtime.getRuntime().availableProcessors() - 1, 1));
    var tasks = new ConcurrentHashMap<PatchAction, Future<Path>>();

    for (int i = 0; i < actions.size(); i++) {
      var action = actions.get(i);
      if (action instanceof UpdateAction updateAction && !action.isCritical()) {
        var _i = i;
        tasks.put(action, executor.submit(() -> {
          Path cached = null;
          if (cacheDir != null) {
            var cachedName = getCachedFileName(updateAction, newerDir);
            if (cachedName != null) {
              cached = cacheDir.resolve(cachedName);
              if (Files.exists(cached) && Files.isRegularFile(cached)) {
                LOG.info("Reusing diff for " + action.getPath() + " : " + cachedName);
                return cached;
              }
            }
          }
          var temp = Utils.getTempFile("diff_" + _i).toPath();
          try (var out = new ZipOutputStream(Files.newOutputStream(temp))) {
            out.setLevel(0);
            action.buildPatchFile(olderDir, newerDir, out);
          }
          if (cached != null) {
            Files.createDirectories(cached.getParent());
            Files.copy(temp, cached);
            LOG.info("Caching diff for " + action.getPath() + " : " + cached.getFileName());
          }
          return temp;
        }));
      }
    }

    try (var out = new ZipOutputStream(new FileOutputStream(patchFile))) {
      out.setLevel(9);

      LOG.info("Packing " + PATCH_INFO_FILE_NAME);
      out.putNextEntry(new ZipEntry(PATCH_INFO_FILE_NAME));
      patchInfo.write(out);
      out.closeEntry();

      for (var action : actions) {
        LOG.info("Packing " + action.getPath());
        var task = tasks.get(action);
        if (task == null) {
          action.buildPatchFile(olderDir, newerDir, out);
        }
        else {
          try {
            var temp = task.get();
            try (var in = new ZipInputStream(Files.newInputStream(temp))) {
              ZipEntry entry;
              while ((entry = in.getNextEntry()) != null) {
                out.putNextEntry(new ZipEntry(entry.getName()));
                in.transferTo(out);
                out.closeEntry();
              }
            }
          }
          catch (InterruptedException e) { throw new IOException(e); }
          catch (ExecutionException e) {
            var cause = e.getCause();
            if (cause instanceof IOException ioe) throw ioe;
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error err) throw err;
            throw new RuntimeException(e);
          }
        }
      }
    }

    executor.shutdown();

    return patchInfo;
  }

  private static String getCachedFileName(UpdateAction action, File newerDir) {
    if (action.isMove()) return null;
    if (!Digester.isFile(action.getChecksum())) return null;
    // Single file diff is a zip file with single entry corresponding to target file name, so entry name should be part of caching key
    // Also both source and target digests are part of key
    try {
      return (
        "diff-v1-" +
        action.getPath().replaceAll("[^A-Za-z0-9_\\-]","_") + '-' +
        Long.toHexString(action.getChecksum()) + '-' +
        Long.toHexString(Digester.digestRegularFile(action.getFile(newerDir)))
      );
    }
    catch (IOException ignored) {
      return null;
    }
  }

  public static PreparationResult prepareAndValidate(File patchFile,
                                                     File toDir,
                                                     UpdaterUI ui) throws IOException, OperationCancelledException {
    Patch patch;

    try (
      var zipFile = new ZipFile(patchFile);
      var in = Utils.getEntryInputStream(zipFile, PATCH_INFO_FILE_NAME)
    ) {
      patch = new Patch(in);
    }

    LOG.info(patch.getOldBuild() + " -> " + patch.getNewBuild());
    var oldVersion = Utils.splitVersionString(patch.getOldBuild())[0];
    var newVersion = Utils.splitVersionString(patch.getNewBuild())[0];
    ui.setDescription(UpdaterUI.message("updating.x.to.y", oldVersion, newVersion));

    var validationResults = patch.validate(toDir, ui);
    return new PreparationResult(patch, patchFile, toDir, validationResults);
  }

  public static ApplicationResult apply(
    PreparationResult preparationResult,
    Map<String, ValidationResult.Option> options,
    File backupDir,
    UpdaterUI ui
  ) throws IOException {
    try (var zipFile = new ZipFile(preparationResult.patchFile())) {
      return preparationResult.patch().apply(zipFile, preparationResult.toDir(), backupDir, options, ui);
    }
  }

  public static void revert(
    PreparationResult preparationResult,
    List<PatchAction> actionsToRevert,
    File backupDir,
    UpdaterUI ui
  ) throws IOException {
    preparationResult.patch().revert(actionsToRevert, backupDir, preparationResult.toDir(), ui);
  }

  public record PreparationResult(Patch patch, File patchFile, File toDir, List<ValidationResult> validationResults) { }

  public record ApplicationResult(boolean applied, List<PatchAction> appliedActions, Throwable error) {
    public ApplicationResult(boolean applied, List<PatchAction> appliedActions) {
      this(applied, appliedActions, null);
    }
  }
}
