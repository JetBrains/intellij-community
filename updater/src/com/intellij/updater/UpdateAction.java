// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import com.intellij.updater.Utils.OpenByteArrayOutputStream;
import ie.wombat.jbdiff.JBDiff;
import ie.wombat.jbdiff.JBPatch;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static com.intellij.updater.Runner.LOG;

/**
 * <p>
 *   <i>In-place update (standard mode)</i><br/>
 *   Backup: the file is copied to a temporary directory.<br/>
 *   Apply: the file is patched in-place.<br/>
 *   Revert: the file is copied from a temporary directory.<br/>
 * </p>
 * <p>
 *   <i>Move without a change</i><br/>
 *   Backup: - (the file does not exist; the source is backed by a companion DeleteAction).<br/>
 *   Apply: the file is copied from the companion backup.<br/>
 *   Revert: the file is removed (the source is restored by the companion action).<br/>
 * </p>
 * <p>
 *   <i>Move with a change</i><br/>
 *   Backup: - (the file does not exist; the source is backed by a companion DeleteAction).<br/>
 *   Apply: the file is copied from the companion backup and patched.<br/>
 *   Revert: the file is removed (the source is restored by the companion action).<br/>
 * </p>
 */
public class UpdateAction extends PatchAction {
  /**
   * The patch will contain the full file.
   * <p>
   * If the file is marked as {@link PatchAction#isCritical()} the file is always saved full.
   */
  private static final byte RAW = 0;
  /**
   * The patch will contain only a diff between the original and updated files.
   */
  private static final byte COMPRESSED = 1;

  private final String mySource;
  private final boolean myIsMove;
  private final boolean myInPlace;

  public UpdateAction(Patch patch, String path, long checksum) {
    this(patch, path, path, checksum, false);
  }

  public UpdateAction(Patch patch, String path, String source, long checksum, boolean move) {
    super(patch, path, checksum);
    mySource = source;
    myIsMove = move;
    myInPlace = !myIsMove && mySource.equals(getPath());
  }

  public UpdateAction(Patch patch, DataInputStream in) throws IOException {
    super(patch, in);
    mySource = in.readUTF();
    myIsMove = in.readBoolean();
    myInPlace = !myIsMove && mySource.equals(getPath());
  }

  @Override
  protected String getReportPath() {
    return mySource;
  }

  @Override
  public void write(DataOutputStream out) throws IOException {
    super.write(out);
    out.writeUTF(mySource);
    out.writeBoolean(myIsMove);
  }

  private File getSource(File toDir) {
    return new File(toDir, mySource);
  }

  protected boolean isMove() {
    return myIsMove;
  }

  @Override
  protected boolean doShouldApply(File toDir) {
    // if the file is optional in may not exist
    // If file is critical, we can restore it.
    if (isOptional() && !isCritical()) {
      return getSource(toDir).exists();
    }
    return true;
  }

  @Override
  public void buildPatchFile(File olderDir, File newerDir, ZipOutputStream patchOutput) throws IOException {
    doBuildPatchFile(getSource(olderDir), getFile(newerDir), patchOutput);
  }

  @Override
  protected void doBuildPatchFile(File olderFile, File newerFile, ZipOutputStream patchOutput) throws IOException {
    if (!isMove()) {
      patchOutput.putNextEntry(new ZipEntry(getPath()));

      var type = getFileType(newerFile);
      if (type == FileType.SYMLINK) throw new IOException("Unexpected symlink: " + newerFile);
      writeFileType(patchOutput, type);
      try (
        var olderFileIn = new BufferedInputStream(Utils.newFileInputStream(olderFile));
        var newerFileIn = new BufferedInputStream(new FileInputStream(newerFile))
      ) {
        writeDiff(olderFileIn, newerFileIn, patchOutput);
      }

      patchOutput.closeEntry();
    }
  }

  @Override
  public ValidationResult validate(File toDir) throws IOException {
    var fromFile = getSource(toDir);
    var result = doValidateAccess(fromFile, ValidationResult.Action.UPDATE, true);
    if (result != null) return result;
    if (!mySource.isEmpty()) {
      result = doValidateAccess(getFile(toDir), ValidationResult.Action.UPDATE, true);
      if (result != null) return result;
    }
    return doValidateNotChanged(fromFile, ValidationResult.Action.UPDATE);
  }

  @Override
  public boolean mandatoryBackup() {
    return !myInPlace;
  }

  @Override
  public void backup(File toDir, File backupDir) throws IOException {
    if (myInPlace) {
      var fileToBackup = getFile(toDir);
      if (fileToBackup.exists()) {
        Utils.copy(fileToBackup, getFile(backupDir), false);
      }
    }
    else {
      var moveBackup = getSource(backupDir);
      if (!moveBackup.exists()) {
        var fileToBackup = getSource(toDir);
        if (fileToBackup.exists()) {
          Utils.copy(fileToBackup, moveBackup, false);
        }
      }
    }
  }

  @Override
  protected void doApply(ZipFile patchFile, File backupDir, File toFile) throws IOException {
    LOG.info("Update action. File: " + toFile.getAbsolutePath());

    var source = mandatoryBackup() ? getSource(Objects.requireNonNull(backupDir)) : toFile;
    if (!isMove()) {
      try (var in = Utils.findEntryInputStream(patchFile, getPath())) {
        if (in == null) {
          throw new IOException("Invalid entry " + getPath());
        }

        var type = readFileType(in);
        var tempFile = Utils.getTempFile(toFile.getName());
        if (isCritical()) {
          // If the file is critical, we always store the full file in the patch. So, we can just restore it from the patch.
          try (var out = new BufferedOutputStream(new FileOutputStream(tempFile))) {
            applyDiff(in, null, out);
          }
        }
        else {
          try (
            var out = new BufferedOutputStream(new FileOutputStream(tempFile));
            var oldFileIn = source.exists() ? Utils.newFileInputStream(source) : null
          ) {
            applyDiff(in, oldFileIn, out);
          }
        }

        if (type == FileType.EXECUTABLE_FILE) {
          Utils.setExecutable(tempFile);
        }

        source = tempFile;
      }
    }

    // on macOS, code signing caches are bound to file IDs, so the file must be replaced rather than rewritten in place
    Utils.copy(source, toFile, true);
  }

  @Override
  protected void doRevert(File toFile, File backupFile) throws IOException {
    if (myInPlace) {
      if (!Files.exists(toFile.toPath()) || isModified(toFile)) {
        if (backupFile.exists()) {
          Utils.copy(backupFile, toFile, true);
        }
        else {
          // the file didn't exist in the original installation (probably meaning it is corrupted, but still we restore the original state)
          Utils.delete(toFile);
        }
      }
    }
    else {
      Utils.delete(toFile);
    }
  }

  private void writeDiff(InputStream olderFileIn, InputStream newerFileIn, OutputStream patchOutput) throws IOException {
    if (isCritical()) {
      LOG.info("critical: " + mySource);

      patchOutput.write(RAW);
      newerFileIn.transferTo(patchOutput);

      return;
    }

    LOG.info(mySource);
    var diffOutput = new OpenByteArrayOutputStream();
    var newerFileBuffer = JBDiff.bsdiff(olderFileIn, newerFileIn, diffOutput, myPatch.getTimeout());
    diffOutput.close();

    var diffSize = diffOutput.size();
    if (0 < diffSize && diffSize < newerFileBuffer.length) {
      patchOutput.write(COMPRESSED);
      diffOutput.writeTo(patchOutput);
    }
    else {
      patchOutput.write(RAW);
      Utils.writeBytes(newerFileBuffer, newerFileBuffer.length, patchOutput);
      if (diffSize == 0 && newerFileBuffer.length != 0) {
        LOG.warning("*** 'bsdiff' timed out, dumping the file as-is");
      }
    }
  }

  private static void applyDiff(InputStream patchInput, @Nullable InputStream oldFileIn, OutputStream toFileOut) throws IOException {
    switch (patchInput.read()) {
      case COMPRESSED -> {
        if (oldFileIn == null) throw new RuntimeException("File in local installation missing");
        JBPatch.bspatch(oldFileIn, toFileOut, patchInput);
      }
      case RAW -> patchInput.transferTo(toFileOut);
      default -> throw new IOException("Corrupted patch");
    }
  }

  @Override
  public String toString() {
    var text = super.toString();
    if (!myInPlace) {
      text = text.substring(0, text.length() - 1) + ", " + (myIsMove ? '=' : '~') + mySource + ')';
    }
    return text;
  }

  @Override
  public boolean equals(Object o) {
    return this == o || (
      super.equals(o) &&
      o instanceof UpdateAction that &&
      myIsMove == that.myIsMove &&
      Objects.equals(mySource, that.mySource)
    );
  }

  @Override
  public int hashCode() {
    var result = super.hashCode();
    result = 31 * result + (myIsMove ? 1 : 0);
    result = 31 * result + Objects.hashCode(mySource);
    return result;
  }
}
