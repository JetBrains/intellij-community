// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.zip.ZipFile;

import static com.intellij.updater.Runner.LOG;
import static com.intellij.updater.Runner.isCaseSensitiveFs;

public class Patch {
  private static final int CREATE_ACTION_KEY = 1;
  private static final int UPDATE_ACTION_KEY = 2;
  private static final int DELETE_ACTION_KEY = 4;
  private static final int VALIDATE_ACTION_KEY = 5;

  private final String myOldBuild;
  private final String myNewBuild;
  private final String myRoot;
  private final boolean myIsStrict;
  private final List<String> myDeleteFiles;
  private final int myTimeout;
  private final List<PatchAction> myActions;

  public Patch(PatchSpec spec) throws IOException {
    myOldBuild = spec.getOldVersionDescription();
    myNewBuild = spec.getNewVersionDescription();
    myRoot = spec.getRoot();
    myIsStrict = spec.isStrict();
    myDeleteFiles = spec.getDeleteFiles();
    myTimeout = spec.getTimeout();
    myActions = calculateActions(spec);
  }

  public Patch(InputStream patchIn) throws IOException {
    var in = new DataInputStream(patchIn);
    myOldBuild = in.readUTF();
    myNewBuild = in.readUTF();
    myRoot = in.readUTF();
    /*myIsBinary =*/ in.readBoolean();
    myIsStrict = in.readBoolean();
    /*myIsNormalized =*/ in.readBoolean();
    /*myWarnings =*/ for (int i = 0, size = in.readInt(); i < size; i++) { in.readUTF(); in.readUTF(); }
    myDeleteFiles = readList(in);
    myTimeout = 0;
    myActions = readActions(in);
  }

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  private List<PatchAction> calculateActions(PatchSpec spec) throws IOException {
    LOG.info("Calculating difference...");
    System.out.println("Calculating difference...");

    var olderDir = new File(spec.getOldFolder());
    var newerDir = new File(spec.getNewFolder());

    var ignored = Set.copyOf(spec.getIgnoredFiles());
    var critical = Set.copyOf(spec.getCriticalFiles());
    var optional = Set.copyOf(spec.getOptionalFiles());
    var strict = Set.copyOf(spec.getStrictFiles());

    var oldChecksums = digestFiles(olderDir, ignored);
    var newChecksums = digestFiles(newerDir, ignored);
    var diff = DiffCalculator.calculate(oldChecksums, newChecksums, critical, optional, true);

    LOG.info("Preparing actions...");
    System.out.println("Preparing actions...");

    var actions = new ArrayList<PatchAction>();

    // 'delete' actions before 'create' actions to prevent newly created files to be deleted if the names differ only in case.
    for (var each : diff.filesToDelete().entrySet()) {
      // Add them in reverse order so directory structures start deleting the files before the directory itself.
      actions.add(0, new DeleteAction(this, each.getKey(), each.getValue()));
    }

    for (var each : diff.filesToCreate().keySet()) {
      actions.add(new CreateAction(this, each));
    }

    for (var each : diff.filesToUpdate().entrySet()) {
      var update = each.getValue();
      actions.add(new UpdateAction(this, each.getKey(), update.source(), update.checksum(), update.move()));
    }

    if (spec.isStrict()) {
      for (var each : diff.commonFiles().entrySet()) {
        actions.add(new ValidateAction(this, each.getKey(), each.getValue()));
      }
    }

    for (var action : actions) {
      LOG.info(action.getPath());
      action.setCritical(critical.contains(action.getPath()));
      action.setOptional(optional.contains(action.getPath()));
      action.setStrict(strict.contains(action.getPath()));
    }

    return actions;
  }

  public List<PatchAction> getActions() {
    return myActions;
  }

  public void write(OutputStream out) throws IOException {
    var dataOut = new DataOutputStream(out);
    try {
      dataOut.writeUTF(myOldBuild);
      dataOut.writeUTF(myNewBuild);
      dataOut.writeUTF(myRoot);
      dataOut.writeBoolean(/*myIsBinary*/ true);
      dataOut.writeBoolean(myIsStrict);
      dataOut.writeBoolean(/*myIsNormalized*/ false);
      dataOut.writeInt(0 /*myWarnings*/);
      writeList(dataOut, myDeleteFiles);
      writeActions(dataOut, myActions);
    }
    finally {
      dataOut.flush();
    }
  }

  private static void writeList(DataOutputStream dataOut, List<String> list) throws IOException {
    dataOut.writeInt(list.size());
    for (var string : list) {
      dataOut.writeUTF(string);
    }
  }

  private static void writeActions(DataOutputStream dataOut, List<PatchAction> actions) throws IOException {
    dataOut.writeInt(actions.size());
    for (var each : actions) {
      int key;
      var clazz = each.getClass();
      if (clazz == CreateAction.class) key = CREATE_ACTION_KEY;
      else if (clazz == UpdateAction.class) key = UPDATE_ACTION_KEY;
      else if (clazz == DeleteAction.class) key = DELETE_ACTION_KEY;
      else if (clazz == ValidateAction.class) key = VALIDATE_ACTION_KEY;
      else throw new RuntimeException("Unknown action " + each);
      dataOut.writeInt(key);
      each.write(dataOut);
    }
  }

  private static List<String> readList(DataInputStream in) throws IOException {
    var size = in.readInt();
    var list = new ArrayList<String>(size);
    for (int i = 0; i < size; i++) {
      list.add(in.readUTF());
    }
    return list;
  }

  private List<PatchAction> readActions(DataInputStream in) throws IOException {
    var actions = new ArrayList<PatchAction>();
    var size = in.readInt();
    while (size-- > 0) {
      var key = in.readInt();
      var a = switch (key) {
        case CREATE_ACTION_KEY -> new CreateAction(this, in);
        case UPDATE_ACTION_KEY -> new UpdateAction(this, in);
        case DELETE_ACTION_KEY -> new DeleteAction(this, in);
        case VALIDATE_ACTION_KEY -> new ValidateAction(this, in);
        default -> throw new RuntimeException("Unknown action type " + key);
      };
      actions.add(a);
    }
    return actions;
  }

  private File toBaseDir(File toDir) throws IOException {
    // This removes myRoot from the end of toDir. myRoot is expressed with '/' so converting to URI to normalize separators.
    var path = toDir.toURI().getPath();
    if (!path.endsWith(myRoot)) {
      throw new IOException("The patch must be applied to the root folder " + myRoot);
    }
    return new File(path.substring(0, path.length() - myRoot.length()));
  }

  public List<ValidationResult> validate(File rootDir, UpdaterUI ui) throws IOException, OperationCancelledException {
    var toDir = toBaseDir(rootDir);

    if (myIsStrict) {
      // in the strict mode, add delete actions for unknown files
      var files = Utils.collectRelativePaths(toDir.toPath());
      for (var action : myActions) {
        files.remove(action.getPath());
      }
      for (var file : files) {
        myActions.add(0, new DeleteAction(this, file, Digester.INVALID));
      }
    }

    var results = new ArrayList<ValidationResult>();

    var deletedPaths = new HashSet<String>();
    var deletedLinks = new HashSet<String>();
    forEach(myActions, UpdaterUI.message("validating.installation"), ui, action -> {
      var result = action.validate(toDir);

      if (action instanceof DeleteAction) {
        var path = mapPath(action.getPath());
        deletedPaths.add(path);
        if (Digester.isSymlink(action.getChecksum())) {
          deletedLinks.add(path);
        }
      }
      else if (
        result != null &&
        action instanceof CreateAction &&
        result.message().equals(UpdaterUI.message("file.exists")) &&
        toBeDeleted(mapPath(action.getPath()), deletedPaths, deletedLinks)
      ) {
        result = null;  // do not warn about files going to be deleted
      }

      if (result != null) results.add(result);
    });

    return results;
  }

  private static String mapPath(String path) {
    if (!isCaseSensitiveFs()) {
      path = path.toLowerCase(Locale.getDefault());
    }
    if (path.endsWith("/")) {
      path = path.substring(0, path.length() - 1);
    }
    return path;
  }

  private static boolean toBeDeleted(String path, Set<String> deletedPaths, Set<String> deletedLinks) {
    if (deletedPaths.contains(path)) return true;
    if (!deletedLinks.isEmpty()) {
      var p = path.length();
      while ((p = path.lastIndexOf('/', p - 1)) > 0) {
        if (deletedLinks.contains(path.substring(0, p))) return true;
      }
    }
    return false;
  }

  public PatchFileCreator.ApplicationResult apply(
    ZipFile patchFile,
    File rootDir,
    File backupDir,
    Map<String, ValidationResult.Option> options,
    UpdaterUI ui
  ) throws IOException {
    var toDir = toBaseDir(rootDir);
    var actionsToApply = new ArrayList<PatchAction>(myActions.size());

    try {
      for (var each : myActions) {
        ui.checkCancelled();
        if (each.shouldApply(toDir, options)) {
          actionsToApply.add(each);
        }
      }

      if (actionsToApply.isEmpty()) {
        LOG.info("nothing to apply");
        return new PatchFileCreator.ApplicationResult(false, List.of());
      }

      if (backupDir != null) {
        var _backupDir = backupDir;
        forEach(actionsToApply, UpdaterUI.message("backing.up.files"), ui, action -> action.backup(toDir, _backupDir));
      }
      else {
        var specialActions = actionsToApply.stream().filter(PatchAction::mandatoryBackup).toList();
        if (!specialActions.isEmpty()) {
          backupDir = Utils.getTempFile("partial_backup");
          if (!backupDir.mkdir()) throw new IOException("Cannot create a backup directory: " + backupDir);
          var _backupDir = backupDir;
          forEach(specialActions, UpdaterUI.message("preparing.update"), ui, action -> action.backup(toDir, _backupDir));
        }
      }
    }
    catch (OperationCancelledException e) {
      LOG.log(Level.WARNING, "cancelled", e);
      return new PatchFileCreator.ApplicationResult(false, List.of());
    }

    var appliedActions = new ArrayList<PatchAction>(actionsToApply.size());

    try {
      var _backupDir = backupDir;
      forEach(actionsToApply, UpdaterUI.message("applying.patch"), ui, action -> {
        if (action instanceof CreateAction && !new File(toDir, action.getPath()).getParentFile().exists()) {
          LOG.info("Create action: " + action.getPath() + " skipped. The parent directory is absent.");
        }
        else if (action instanceof UpdateAction && !new File(toDir, action.getPath()).getParentFile().exists() && !action.isCritical()) {
          LOG.info("Update action: " + action.getPath() + " skipped. The parent directory is absent.");
        }
        else {
          appliedActions.add(action);
          action.apply(patchFile, _backupDir, toDir);
        }
      });
    }
    catch (OperationCancelledException e) {
      LOG.log(Level.WARNING, "cancelled", e);
      return new PatchFileCreator.ApplicationResult(false, appliedActions);
    }
    catch (Throwable t) {
      LOG.log(Level.SEVERE, "apply failed", t);
      return new PatchFileCreator.ApplicationResult(false, appliedActions, t);
    }

    return new PatchFileCreator.ApplicationResult(true, appliedActions);
  }

  public void revert(List<PatchAction> actions, File backupDir, File rootDir, UpdaterUI ui) throws IOException {
    LOG.info("Reverting... [" + actions.size() + " actions]");
    ui.startProcess(UpdaterUI.message("reverting"));

    var reverse = new ArrayList<>(actions);
    Collections.reverse(reverse);
    var toDir = toBaseDir(rootDir);

    for (int i = 0; i < reverse.size(); i++) {
      reverse.get(i).revert(toDir, backupDir);
      ui.setProgress((i + 1) * 100 / reverse.size());
    }
  }

  private static void forEach(
    List<PatchAction> actions,
    @UpdaterUI.Title String title,
    UpdaterUI ui,
    ActionProcessor processor
  ) throws OperationCancelledException, IOException {
    LOG.info(title + " [" + actions.size() + " actions]");
    ui.startProcess(title);
    ui.checkCancelled();

    for (int i = 0; i < actions.size(); i++) {
      var each = actions.get(i);
      ui.checkCancelled();
      processor.forEach(each);
      ui.setProgress((i + 1) * 100 / actions.size());
    }

    ui.checkCancelled();
  }

  public long digestFile(File toFile) throws IOException {
    return Digester.digestRegularFile(toFile);
  }

  public long digestFile(Path file) throws IOException {
    return Digester.digest(file);
  }

  public Map<String, Long> digestFiles(File dir, Set<String> ignoredFiles) throws IOException {
    return digestFiles(dir.toPath(), ignoredFiles);
  }

  public Map<String, Long> digestFiles(Path dir, Set<String> ignoredFiles) throws IOException {
    var result = new LinkedHashMap<String, Long>();
    Utils.collectRelativePaths(dir).parallelStream().forEachOrdered(path -> {
      if (!ignoredFiles.contains(path)) {
        try {
          var hash = digestFile(dir.resolve(path));
          synchronized (result) {
            result.put(path, hash);
          }
        }
        catch (IOException e) { throw new UncheckedIOException(e); }
      }
    });
    return result;
  }

  public String getOldBuild() {
    return myOldBuild;
  }

  public String getNewBuild() {
    return myNewBuild;
  }

  public boolean isStrict() {
    return myIsStrict;
  }

  public boolean validateDeletion(String path) {
    for (var delete : myDeleteFiles) {
      if (path.matches(delete)) {
        return false;
      }
    }
    return true;
  }

  public int getTimeout() {
    return myTimeout;
  }

  @FunctionalInterface
  private interface ActionProcessor {
    void forEach(PatchAction action) throws IOException;
  }
}
