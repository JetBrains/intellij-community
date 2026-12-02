// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import org.jetbrains.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public final class Runner {
  private static final String PATCH_FILE_NAME = "patch-file.zip";
  private static final String LOG_FILE_NAME = "idea_updater.log";
  private static final String ERROR_LOG_FILE_NAME = "idea_updater_error.log";  // must be equal to UpdateCheckerComponent.ERROR_LOG_FILE_NAME

  private static String logPath = null;
  private static @Nullable Path logDir = null;
  private static boolean ourCaseSensitiveFs;

  static final Logger LOG = createLogger();

  public static boolean isCaseSensitiveFs() {
    return ourCaseSensitiveFs;
  }

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  public static void main(String[] args) {
    try {
      initLogger();

      var effectiveArgs = new ArrayList<String>();
      for (var arg : args) {
        if (arg.startsWith("@")) {
          effectiveArgs.addAll(Files.readAllLines(Path.of(arg.substring(1))));
        }
        else {
          effectiveArgs.add(arg);
        }
      }
      _main(effectiveArgs.toArray(String[]::new));
    }
    catch (Throwable t) {
      LOG.log(Level.SEVERE, "internal error", t);
      t.printStackTrace(System.err);
      System.exit(2);
    }
  }

  private static Logger createLogger() {
    System.setProperty("java.util.logging.config.class", Object.class.getName());
    var logger = Logger.getLogger("com.intellij.updater");
    logger.setLevel(Level.OFF);
    return logger;
  }

  private static void initLogger() throws IOException {
    System.setProperty("java.util.logging.config.class", Object.class.getName());

    var dirPath = System.getProperty("idea.updater.log", System.getProperty("java.io.tmpdir", System.getProperty("user.home", ".")));
    logDir = Path.of(dirPath).toAbsolutePath().normalize();
    logPath = logDir.resolve(LOG_FILE_NAME).toString();
    var errorLogPath = logDir.resolve(ERROR_LOG_FILE_NAME).toString();

    var formatter = new Formatter() {
      @Override
      public String format(LogRecord record) {
        var level = record.getLevel();
        var levelName = level == Level.SEVERE ? "ERROR" : level == Level.WARNING ? "WARN" : "INFO";

        var className = record.getSourceClassName();
        if (className != null) {
          className = className.substring(className.lastIndexOf('.') + 1);
        }

        var stacktrace = "";
        if (record.getThrown() != null) {
          var writer = new StringWriter().append(System.lineSeparator());
          record.getThrown().printStackTrace(new PrintWriter(writer));
          stacktrace = writer.getBuffer().toString();
        }

        return String.format(
          "%1$td/%1$tm %1$tH:%1$tM:%1$tS %2$-5s %3$s.%4$s - %5$s%6$s%n",
          record.getMillis(), levelName, className, record.getSourceMethodName(), record.getMessage(), stacktrace
        );
      }
    };

    var cumulativeLog = new FileHandler(logPath, 0L, 1, true);
    cumulativeLog.setEncoding("UTF-8");
    cumulativeLog.setLevel(Level.ALL);
    cumulativeLog.setFormatter(formatter);

    var errorLog = new FileHandler(errorLogPath, 0L, 1, false);
    cumulativeLog.setEncoding("UTF-8");
    errorLog.setLevel(Level.SEVERE);
    errorLog.setFormatter(formatter);

    LOG.addHandler(cumulativeLog);
    LOG.addHandler(errorLog);
    LOG.setLevel(Level.ALL);
    LOG.info("--- Updater started ---");
  }

  private static void _main(String[] args) {
    var jarFile = getArgument(args, "jar");
    if (jarFile == null) {
      jarFile = resolveJarFile();
    }

    LOG.info("args: " + Arrays.toString(args));
    LOG.info(".jar: " + jarFile);

    if (args.length >= 6 && "create".equals(args[0])) {
      var oldVersionDesc = args[1];
      var newVersionDesc = args[2];
      var oldFolder = args[3];
      var newFolder = args[4];
      var patchFile = args[5];

      checkCaseSensitivity(newFolder);

      LOG.info("case-sensitive: " + ourCaseSensitiveFs);

      var strict = hasArgument(args, "strict");

      var root = getArgument(args, "root");
      if (root == null) {
        root = "";
      }
      else if (!root.endsWith("/")) {
        root += "/";
      }

      var ignoredFiles = extractArguments(args, "ignored");
      var strictFiles = extractArguments(args, "strictfiles");
      var criticalFiles = extractArguments(args, "critical");
      var optionalFiles = extractArguments(args, "optional");
      var deleteFiles = extractArguments(args, "delete");

      var timeoutStr = getArgument(args, "timeout");
      var timeout = timeoutStr != null ? Integer.parseInt(timeoutStr) : 0;

      var cacheDir = getArgument(args, "cache-dir");

      var spec = new PatchSpec()
        .setOldVersionDescription(oldVersionDesc)
        .setNewVersionDescription(newVersionDesc)
        .setRoot(root)
        .setOldFolder(oldFolder)
        .setNewFolder(newFolder)
        .setPatchFile(patchFile)
        .setJarFile(jarFile)
        .setStrict(strict)
        .setIgnoredFiles(ignoredFiles)
        .setCriticalFiles(criticalFiles)
        .setStrictFiles(strictFiles)
        .setOptionalFiles(optionalFiles)
        .setDeleteFiles(deleteFiles)
        .setTimeout(timeout);

      var success = create(spec, cacheDir != null ? Path.of(cacheDir) : null);
      System.exit(success ? 0 : 1);
    }
    else if (
      args.length >= 2 && ("install".equals(args[0]) || "apply".equals(args[0])) ||
      args.length >= 3 && ("batch-install".equals(args[0]))
    ) {
      LOG.info("JRE: " + System.getProperty("java.runtime.version", "unknown") + " @ " + System.getProperty("java.home"));
      LOG.info("user.language=" + System.getProperty("user.language") + " user.country=" + System.getProperty("user.country"));

      var destPath = args[1];

      var destDirectory = Path.of(destPath);
      try {
        destDirectory = destDirectory.toRealPath();
      }
      catch (InvalidPathException | IOException e) {
        LOG.log(Level.SEVERE, destPath, e);
      }

      checkCaseSensitivity(destDirectory.toString());

      LOG.info("destination: " + destPath + " (" + destDirectory + "), case-sensitive: " + ourCaseSensitiveFs);

      var ui = "apply".equals(args[0]) ? new ConsoleUpdaterUI(hasArgument(args, "force-replace")) : SwingUpdaterUI.createUI();

      var backup = !hasArgument(args, "no-backup");
      boolean success;
      if (!Files.isDirectory(destDirectory, LinkOption.NOFOLLOW_LINKS)) {
        ui.showError(UpdaterUI.message("invalid.target.directory", destPath));
        success = false;
      }
      else if (!"batch-install".equals(args[0])) {
        success = install(jarFile, destDirectory, ui, backup);
      }
      else {
        var patches = args[2].split(File.pathSeparator);
        success = install(patches, destDirectory, ui, backup);
      }
      System.exit(success ? 0 : 1);
    }
    else {
      printUsage();
      System.exit(1);
    }
  }

  public static String getArgument(String[] args, String name) {
    var flag = "--" + name + "=";
    for (var param : args) {
      if (param.startsWith(flag)) {
        return param.substring(flag.length());
      }
    }
    return null;
  }

  private static boolean hasArgument(String[] args, String name) {
    return List.of(args).contains("--" + name);
  }

  public static void checkCaseSensitivity(String path) {
    var orig = new File(path).exists();
    ourCaseSensitiveFs = (
      orig != new File(path.toUpperCase(Locale.ENGLISH)).exists() ||
      orig != new File(path.toLowerCase(Locale.ENGLISH)).exists()
    );
  }

  public static List<String> extractArguments(String[] args, String paramName) {
    var result = new ArrayList<String>();
    var prefix = paramName + '=';
    for (var param : args) {
      if (param.startsWith(prefix)) {
        var tokenizer = new StringTokenizer(param.substring(prefix.length()), ";");
        while (tokenizer.hasMoreTokens()) {
          result.add(tokenizer.nextToken());
        }
      }
    }
    return result;
  }

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  private static void printUsage() {
    System.err.println("""
      Usage:
        Runner create <old_version> <new_version> <old_folder> <new_folder> <patch_file> [<file_set>=file1;file2;...] [<flags>]
        Runner install <folder>

      Where:
        <old_version>: A description of the version to generate the patch from.
        <new_version>: A description of the version to generate the patch to.
        <old_folder>: The folder where to find the old version.
        <new_folder>: The folder where to find the new version.
        <patch_file>: The .jar patch file to create, which will contain the patch and the patcher.
        <file_set>: Can be one of:
          ignored: The set of files that will not be included in the patch.
          critical: Fully included in the patch, so they can be replaced at the destination even if they have changed.
          strictfiles: A set of files for which conflicts can't be ignored (a mismatch forbids patch installation).
          optional: A set of files that is okay for them not to exist when applying the patch.
          delete: A set of regular expressions for paths that is safe to delete without user confirmation.
        <flags>: Can be:
          --strict:     The created patch will contain extra information to fully validate an installation. A strict
                        patch will only be applied if it is guaranteed that the patched version will match exactly
                        the source of the patch. This means that unexpected files will be deleted and all existing files
                        will be validated
          --cache-dir=<dir>: Sets directory where diffs can be cached.
                        Useful when building several patches on folders with common files.
          --root=<dir>: Sets dir as the root directory of the patch. The root directory is the directory where the patch should be
                        applied to. For example on Mac, you can diff the two .app folders and set Contents as the root.
                        The root directory is relative to <old_folder> and uses forwards-slashes as separators.
          --timeout=<T> A time budget for building a 'bsdiff' patch between a pair of files, in seconds.
                        If exceeded, the new version is included into the patch as a whole.
        <folder>: The folder where product was installed. For example: c:/Program Files/JetBrains/IntelliJ IDEA 2017.3.4"""
    );
  }

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  private static boolean create(PatchSpec spec, Path cacheDir) {
    var success = false;

    try {
      var tempPatchFile = Utils.getTempFile("patch");
      PatchFileCreator.create(spec, tempPatchFile, cacheDir);

      LOG.info("Packing JAR file: " + spec.getPatchFile());
      System.out.println("Packing JAR file '" + spec.getPatchFile() + "'...");

      try (
        var out = new ZipOutputWrapper(Files.newOutputStream(Path.of(spec.getPatchFile()), StandardOpenOption.CREATE_NEW));
        var in = new ZipInputStream(Files.newInputStream(Path.of(spec.getJarFile())))
      ) {
        ZipEntry e;
        while ((e = in.getNextEntry()) != null) {
          out.zipEntry(e, in);
        }
        out.zipFile(PATCH_FILE_NAME, tempPatchFile);
        out.finish();
      }

      success = true;
    }
    catch (Throwable t) {
      LOG.log(Level.SEVERE, "create failed", t);
      t.printStackTrace(System.err);
    }
    finally {
      try {
        System.out.println("Cleaning up...");
        LOG.info("Cleaning up...");
        Utils.cleanup();
      }
      catch (Throwable t) {
        success = false;
        LOG.log(Level.SEVERE, "cleanup failed", t);
        t.printStackTrace(System.err);
      }
    }

    return success;
  }

  private static boolean install(String patch, Path dest, UpdaterUI ui, boolean doBackup) {
    try {
      PatchFileCreator.PreparationResult preparationResult;
      File backupDir = null;
      PatchFileCreator.ApplicationResult applicationResult;

      try {
        var patchFile = Utils.getTempFile("patch");

        LOG.info("Extracting patch file...");
        ui.startProcess(UpdaterUI.message("extracting.patch.file"));
        ui.setProgressIndeterminate();
        try (
          var zipFile = new ZipFile(patch);
          var in = Utils.getEntryInputStream(zipFile, PATCH_FILE_NAME);
          var out = new BufferedOutputStream(Files.newOutputStream(patchFile.toPath()))
        ) {
          in.transferTo(out);
        }

        ui.checkCancelled();

        var destDir = dest.toFile();
        preparationResult = PatchFileCreator.prepareAndValidate(patchFile, destDir, ui);

        var resolutions = askForResolutions(preparationResult.validationResults(), ui);

        if (doBackup) {
          backupDir = Utils.getTempFile("backup");
          if (!backupDir.mkdir()) throw new IOException("Cannot create a backup directory: " + backupDir);
        }

        applicationResult = PatchFileCreator.apply(preparationResult, resolutions, backupDir, ui);

        if (applicationResult.applied()) {
          postUpdateTasks(ui, dest, preparationResult.patch().getNewBuild());
        }
      }
      catch (OperationCancelledException e) {
        LOG.log(Level.WARNING, "cancelled", e);
        return false;
      }
      catch (Throwable t) {
        LOG.log(Level.SEVERE, "prepare failed", t);
        var message = (
          UpdaterUI.message("prepare.failed", t.getClass().getSimpleName(), t.getMessage()) + "\n\n" +
          ui.bold(UpdaterUI.message("nothing.changed.retry")) + "\n\n" +
          UpdaterUI.message("see.log", logPath)
        );
        ui.showError(message);
        return false;
      }

      if (!applicationResult.applied()) {
        var appliedActions = applicationResult.appliedActions();
        var error = applicationResult.error();

        if (error != null) {
          var message = UpdaterUI.message("apply.failed", error.getClass().getSimpleName(), error.getMessage()) + "\n\n";
          if (appliedActions.isEmpty()) {
            message += ui.bold(UpdaterUI.message("nothing.changed.retry"));
          }
          else if (backupDir == null) {
            message += ui.bold(UpdaterUI.message("corrupted.reinstall"));
          }
          else {
            message += ui.bold(UpdaterUI.message("corrupted.reverting"));
          }
          message += "\n\n" + UpdaterUI.message("see.log", logPath);
          ui.showError(message);
        }

        if (!appliedActions.isEmpty() && backupDir != null) {
          try {
            PatchFileCreator.revert(preparationResult, appliedActions, backupDir, ui);
          }
          catch (Throwable t) {
            LOG.log(Level.SEVERE, "revert failed", t);
            var message = (
              UpdaterUI.message("revert.failed", t.getClass().getSimpleName(), t.getMessage()) + "\n\n" +
              ui.bold(UpdaterUI.message("corrupted.reinstall")) + "\n\n" +
              UpdaterUI.message("see.log", logPath)
            );
            ui.showError(message);
          }
        }
      }

      return applicationResult.applied();
    }
    finally {
      try {
        cleanup(ui);
      }
      catch (Throwable t) {
        LOG.log(Level.WARNING, "cleanup failed", t);
      }
    }
  }

  private static boolean install(String[] patches, Path dest, UpdaterUI ui, boolean backup) {
    try {
      var patchFiles = new ArrayList<File>(patches.length);
      var destDir = dest.toFile();
      File backupDir = null;

      String jarName = null;
      try {
        LOG.info("Extracting patch files...");
        ui.startProcess(UpdaterUI.message("extracting.patch.files"));
        for (int i = 0; i < patches.length; i++) {
          jarName = new File(patches[i]).getName();
          LOG.info("Unpacking " + jarName);
          ui.setProgress(100 * i / patches.length);
          var patchFile = Utils.getTempFile("patch" + i);
          patchFiles.add(patchFile);
          try (
            var zipFile = new ZipFile(patches[i]);
            var in = Utils.getEntryInputStream(zipFile, PATCH_FILE_NAME);
            var out = new BufferedOutputStream(Files.newOutputStream(patchFile.toPath()))
          ) {
            in.transferTo(out);
          }
          ui.checkCancelled();
        }
        jarName = null;

        if (backup) {
          backupDir = Utils.getTempFile("backup");
          if (!backupDir.mkdir()) throw new IOException("Cannot create a backup directory: " + backupDir);

          LOG.info("Backing up files...");
          ui.startProcess(UpdaterUI.message("backing.up.files"));
          ui.setProgressIndeterminate();
          Utils.copyDirectory(destDir.toPath(), backupDir.toPath());
        }
      }
      catch (OperationCancelledException e) {
        LOG.log(Level.WARNING, "cancelled", e);
        return false;
      }
      catch (Throwable t) {
        LOG.log(Level.SEVERE, "prepare failed", t);
        var message = (
          (
            jarName != null ?
            UpdaterUI.message("extract.failed", jarName, t.getClass().getSimpleName(), t.getMessage()) :
            UpdaterUI.message("prepare.failed", t.getClass().getSimpleName(), t.getMessage())
          ) + "\n\n" +
          ui.bold(UpdaterUI.message("nothing.changed.retry")) + "\n\n" +
          UpdaterUI.message("see.log", logPath)
        );
        ui.showError(message);
        return false;
      }

      var completed = false;
      var needRestore = false;
      Throwable error = null;
      try {
        String newVersion = null;
        for (var patchFile : patchFiles) {
          var preparationResult = PatchFileCreator.prepareAndValidate(patchFile, destDir, ui);

          var resolutions = askForResolutions(preparationResult.validationResults(), ui);

          var applicationResult = PatchFileCreator.apply(preparationResult, resolutions, null, ui);
          needRestore |= !applicationResult.appliedActions().isEmpty();
          if (!applicationResult.applied()) {
            error = applicationResult.error();
            throw new OperationCancelledException();
          }
          newVersion = preparationResult.patch().getNewBuild();
        }
        completed = true;
        postUpdateTasks(ui, dest, newVersion);
      }
      catch (OperationCancelledException e) {
        LOG.log(Level.WARNING, "cancelled", e);
      }
      catch (Throwable t) {
        LOG.log(Level.SEVERE, "batch failed", t);
        error = t;
      }

      if (error != null) {
        var message = UpdaterUI.message("apply.failed", error.getClass().getSimpleName(), error.getMessage()) + "\n\n";
        if (!needRestore) {
          message += ui.bold(UpdaterUI.message("nothing.changed.retry"));
        }
        else if (backupDir == null) {
          message += ui.bold(UpdaterUI.message("corrupted.reinstall"));
        }
        else {
          message += ui.bold(UpdaterUI.message("corrupted.reverting"));
        }
        message += "\n\n" + UpdaterUI.message("see.log", logPath);
        ui.showError(message);
      }

      ui.setDescription("");

      if (!completed && needRestore && backupDir != null) {
        LOG.info("Reverting...");
        ui.startProcess(UpdaterUI.message("reverting"));
        ui.setProgressIndeterminate();

        try {
          Utils.delete(destDir);
          try {
            LOG.info("move: " + backupDir + " -> " + destDir);
            Files.move(backupDir.toPath(), destDir.toPath());
          }
          catch (IOException e) {
            LOG.log(Level.SEVERE, "move failed", e);
            Utils.delete(destDir);
            Utils.copyDirectory(backupDir.toPath(), destDir.toPath());
          }
        }
        catch (Throwable t) {
          LOG.log(Level.SEVERE, "revert failed", t);
          var message = (
            UpdaterUI.message("revert.failed", t.getClass().getSimpleName(), t.getMessage()) + "\n\n" +
            ui.bold(UpdaterUI.message("corrupted.reinstall")) + "\n\n" +
            UpdaterUI.message("see.log", logPath)
          );
          ui.showError(message);
        }
      }

      return completed;
    }
    finally {
      try {
        cleanup(ui);
      }
      catch (Throwable t) {
        LOG.log(Level.WARNING, "cleanup failed", t);
      }
    }
  }

  private static Map<String, ValidationResult.Option> askForResolutions(List<ValidationResult> problems, UpdaterUI ui) throws OperationCancelledException {
    if (problems.isEmpty()) return Map.of();
    LOG.warning("conflicts:");
    for (var problem : problems) {
      var record = "  " + problem.action().name() + ' ' + problem.path() + ": " + problem.message();
      if (!problem.details().isEmpty()) record += " (" + problem.details() + ')';
      LOG.warning(record);
    }
    var resolutions = ui.askUser(problems);
    LOG.warning("resolutions:");
    for (var entry : resolutions.entrySet()) {
      LOG.warning("  " + entry.getKey() + ": " + entry.getValue());
    }
    return resolutions;
  }

  private static void cleanup(UpdaterUI ui) throws IOException {
    ui.startProcess(UpdaterUI.message("cleaning.up"));
    ui.setProgressIndeterminate();
    LOG.info("Cleaning up...");
    Utils.cleanup();
  }

  private static void postUpdateTasks(UpdaterUI ui, Path targetDir, @Nullable String newVersion) {
    LOG.info("Running post-update tasks (ver=" + newVersion + " mac=" + Utils.IS_MAC + " win=" + Utils.IS_WINDOWS + ')');
    if (Utils.IS_MAC) {
      PostUpdateTasks.refreshAppBundleIcon(targetDir);
    }
    else if (newVersion != null) {
      var parts = Utils.splitVersionString(newVersion);
      if (parts.length == 2) {
        var united = Utils.majorVersion(parts[1]) >= 253;
        if (Utils.IS_WINDOWS) {
          ui.startProcess(UpdaterUI.message("updating.shortcuts"));
          ui.setProgressIndeterminate();
          PostUpdateTasks.updateWindowsRegistry(targetDir, parts[0], parts[1], united);
          PostUpdateTasks.updateWindowsShortcuts(targetDir, parts[0]);
        }
        else if (united) {
          ui.startProcess(UpdaterUI.message("updating.shortcuts"));
          ui.setProgressIndeterminate();
          PostUpdateTasks.updateDesktopEntries(targetDir);
        }
      }
    }
    if (Utils.IS_WINDOWS) {
      ui.startProcess(UpdaterUI.message("running.after.patch"));
      ui.setProgressIndeterminate();
      PostUpdateTasks.runAfterPatch(targetDir, logDir);
    }
  }

  private static String resolveJarFile() {
    var url = Runner.class.getResource(Runner.class.getSimpleName() + ".class");
    if (url == null) throw new IllegalArgumentException("Cannot resolve JAR file path");
    if (!"jar".equals(url.getProtocol())) throw new IllegalArgumentException("Patch file is not a JAR file");

    var path = url.getPath();

    var start = path.indexOf("file:/");
    var end = path.lastIndexOf("!/");
    if (start == -1 || end == -1) throw new IllegalArgumentException("Unknown protocol: " + url);

    var jarFileUrl = path.substring(start, end);

    try {
      return new File(new URI(jarFileUrl)).getAbsolutePath();
    }
    catch (URISyntaxException e) {
      throw new IllegalArgumentException(e);
    }
  }
}
