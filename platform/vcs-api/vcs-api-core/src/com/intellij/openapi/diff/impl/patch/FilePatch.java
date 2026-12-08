// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diff.impl.patch;

import com.intellij.openapi.util.NlsSafe;
import org.jetbrains.annotations.Nullable;

public abstract class FilePatch {
  private @Nullable String myBeforeName;
  private @Nullable String myAfterName;
  private @Nullable String myBeforeVersionId;
  private @Nullable String myAfterVersionId;
  // store file mode in 6 digit format a.e. 100655, -1 means file mode was not changed in the patch
  private int myNewFileMode = -1;

  /**
   * Returns the path of the file before the change, relative to the base of the patch.
   * <p>
   * The path can be {@code null} only when {@link #isNewFile()} is true.
   * A new file can also have a before path, for example the parser sets it to the after path.
   * Thus, use {@link #isNewFile()} to detect a new file, not a {@code null} before path.
   */
  public @NlsSafe String getBeforeName() {
    return myBeforeName;
  }

  /**
   * Returns the path of the file after the change, relative to the base of the patch.
   * <p>
   * The path can be {@code null} only when {@link #isDeletedFile()} is true.
   * A deleted file can also have an after path, for example the parser sets it to the before path.
   * Thus, use {@link #isDeletedFile()} to detect a deleted file, not a {@code null} after path.
   */
  public @NlsSafe String getAfterName() {
    return myAfterName;
  }

  /**
   * Returns the last segment of {@link #getBeforeName()}, or {@code null} when the before path is {@code null}.
   */
  public @Nullable String getBeforeFileName() {
    if (myBeforeName == null) return null;
    String[] pathNameComponents = myBeforeName.split("/");
    return pathNameComponents[pathNameComponents.length - 1];
  }

  /**
   * Returns the last segment of {@link #getAfterName()}, or {@code null} when the after path is {@code null}.
   */
  public @Nullable String getAfterFileName() {
    if (myAfterName == null) return null;
    String[] pathNameComponents = myAfterName.split("/");
    return pathNameComponents[pathNameComponents.length - 1];
  }

  /**
   * @see #getBeforeName()
   */
  public void setBeforeName(@Nullable String fileName) {
    myBeforeName = fileName;
  }

  /**
   * @see #getAfterName()
   */
  public void setAfterName(@Nullable String fileName) {
    myAfterName = fileName;
  }

  public @Nullable @NlsSafe String getBeforeVersionId() {
    return myBeforeVersionId;
  }

  public void setBeforeVersionId(@Nullable @NlsSafe String beforeVersionId) {
    myBeforeVersionId = beforeVersionId;
  }

  public @Nullable @NlsSafe String getAfterVersionId() {
    return myAfterVersionId;
  }

  public void setAfterVersionId(@Nullable @NlsSafe String afterVersionId) {
    myAfterVersionId = afterVersionId;
  }

  /**
   * Returns true when the patch adds the file.
   */
  public abstract boolean isNewFile();

  /**
   * Returns true when the patch deletes the file.
   */
  public abstract boolean isDeletedFile();

  public int getNewFileMode() {
    return myNewFileMode;
  }

  public void setNewFileMode(int newFileMode) {
    myNewFileMode = newFileMode;
  }

  @Override
  public String toString() {
    return "FilePatch{" +
           "myBeforeName='" + myBeforeName + '\'' +
           ", myAfterName='" + myAfterName + '\'' +
           ", myBeforeVersionId='" + myBeforeVersionId + '\'' +
           ", myAfterVersionId='" + myAfterVersionId + '\'' +
           '}';
  }
}
