// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.copy;

import com.intellij.ide.IdeBundle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.util.io.URLUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The copy options that every language may read.
 */
public final class ModPlanCopyOptions {
  /**
   * The directory that the copies go to: a path relative to the base path of the project, an absolute path, or a URL. A dialog answers the
   * URL; a fallback form shows the path, see {@link #getTargetPath}. A directory that does not exist is created.
   */
  public static final @NotNull ModPlanOption<String> TARGET_PATH =
    ModPlanOption.text("targetPath", "", RefactoringBundle.messagePointer("copy.files.to.directory.label"));

  /**
   * The new name of the only subject: of a file or a directory, or of a class or a declaration, which also names its file. Empty keeps the
   * name. It is ignored for several subjects.
   */
  public static final @NotNull ModPlanOption<String> NEW_NAME =
    ModPlanOption.text("newName", "", RefactoringBundle.messagePointer("copy.files.new.name.label"));

  /** Whether the interactive flow opens the copy in the editor, as the dialog asks. */
  public static final @NotNull ModPlanOption<Boolean> OPEN_IN_EDITOR =
    ModPlanOption.bool("openInEditor", false, RefactoringBundle.messagePointer("open.copy.in.editor"));

  /** The paths of the existing target files that the copies overwrite, one per line. An existing file that is not chosen is skipped. */
  public static final @NotNull ModPlanOption<String> OVERWRITTEN_FILES =
    ModPlanOption.text("overwrittenFiles", "", RefactoringBundle.messagePointer("copy.overwrite.button"));

  /**
   * The paths of the existing target files that the copies are appended to, one per line, as the legacy copy of Kotlin declarations
   * appends; only a file that its provider {@linkplain ModPlanCopyProvider#canAppendTo can append to} is asked. It wins over
   * {@link #OVERWRITTEN_FILES}.
   */
  public static final @NotNull ModPlanOption<String> APPENDED_FILES =
    ModPlanOption.text("appendedFiles", "", IdeBundle.messagePointer("action.append"));

  /**
   * The URL of the directory that the dialog of the target starts with, such as the directory of a paste or of a drop. Only the interactive
   * flow sets it: unlike {@link #TARGET_PATH}, it does not answer the question.
   */
  @ApiStatus.Internal
  public static final @NotNull ModPlanOption<String> INITIAL_DIRECTORY =
    ModPlanOption.text("initialDirectory", "", RefactoringBundle.messagePointer("copy.files.to.directory.label"));

  private ModPlanCopyOptions() {
  }

  /**
   * @return the value of {@link #TARGET_PATH} for the directory {@code directoryUrl}: the path relative to the base path of the project, such
   * as {@code src/main/java/p}, and empty for the base path itself; else the absolute path of a local directory; else the URL
   */
  public static @NotNull String getTargetPath(@NotNull Project project, @NotNull String directoryUrl) {
    if (!directoryUrl.startsWith(StandardFileSystems.FILE_PROTOCOL_PREFIX)) return directoryUrl;
    String path = VfsUtilCore.urlToPath(directoryUrl);
    String basePath = project.getBasePath();
    String relativePath = basePath == null ? null : FileUtil.getRelativePath(basePath, path, '/');
    if (relativePath == null || relativePath.startsWith("..")) return path;
    return relativePath.equals(".") ? "" : relativePath;
  }

  /** @return the URL of the directory of {@code targetPath}, see {@link #getTargetPath}; null for a relative path without a base path */
  public static @Nullable String findTargetDirectoryUrl(@NotNull Project project, @NotNull String targetPath) {
    if (targetPath.contains(URLUtil.SCHEME_SEPARATOR)) return targetPath;
    String basePath = project.getBasePath();
    String path = FileUtil.toSystemIndependentName(targetPath);
    if (!FileUtil.isAbsolute(path)) {
      if (basePath == null) return null;
      path = path.isEmpty() ? basePath : basePath + "/" + path;
    }
    return VfsUtilCore.pathToUrl(FileUtil.toCanonicalPath(path));
  }

  /** @return the URL of the directory of {@link #TARGET_PATH}; empty if it is not answered; null if the path has no URL */
  public static @Nullable String findAnsweredDirectoryUrl(@NotNull Project project, @NotNull ModPlanOptionValues optionValues) {
    return optionValues.has(TARGET_PATH) ? findTargetDirectoryUrl(project, optionValues.get(TARGET_PATH)) : "";
  }
}
