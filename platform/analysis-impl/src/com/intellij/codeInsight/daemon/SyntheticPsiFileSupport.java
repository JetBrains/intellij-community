// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.HighlightInfoFilter;
import com.intellij.codeInsight.daemon.impl.IntentionActionFilter;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.util.io.URLUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * We want to highlight some files, that do not belong to the project (ex: previous revisions from VCS).
 * To do so we need some context - SDK, the rest of the project, etc.
 * We can't get "real" context, but local state is often a good enough approximation.
 * <p>
 * This helper is used to hide most errors in such files and to turn off inspections by default,
 * as they tend to be false-positive due to context differences.
 * {@link HighlightFilter} tells which errors stay.
 */
public final class SyntheticPsiFileSupport {
  private static final Key<Boolean> KEY = Key.create("OutsidersPsiFileSupport");
  private static final Key<String> VFS_URL_KEY = Key.create("OutsidersPsiFileSupport.FilePath");

  /**
   * Hides the errors of an outsider file.
   * A syntax error stays, because it depends only on the text of the file.
   */
  @ApiStatus.Internal
  public static class HighlightFilter implements HighlightInfoFilter {
    @Override
    public boolean accept(@NotNull HighlightInfo info, @Nullable PsiFile psiFile) {
      if (psiFile == null || !isOutsiderFile(psiFile)) return true;
      if (info.getSeverity() != HighlightSeverity.ERROR) return true;
      return Arrays.binarySearch(getErrorElementStarts(psiFile), info.getStartOffset()) >= 0;
    }

    /**
     * Returns the start offsets of the {@link PsiErrorElement}s of the file in ascending order.
     */
    private static int @NotNull [] getErrorElementStarts(@NotNull PsiFile psiFile) {
      return CachedValuesManager.getCachedValue(psiFile, () -> {
        IntList starts = new IntArrayList();
        for (PsiErrorElement element : SyntaxTraverser.psiTraverser(psiFile).preOrderDfsTraversal().filter(PsiErrorElement.class)) {
          starts.add(element.getTextRange().getStartOffset());
        }
        return CachedValueProvider.Result.create(starts.toIntArray(), psiFile);
      });
    }
  }

  @ApiStatus.Internal
  public static class IntentionFilter implements IntentionActionFilter {
    @Override
    public boolean accept(@NotNull IntentionAction intentionAction, @Nullable PsiFile psiFile) {
      return !isOutsiderFile(psiFile);
    }
  }

  public static void markFile(@NotNull VirtualFile file) {
    markFileWithUrl(file, null);
  }

  public static void markFile(@NotNull VirtualFile file, @Nullable String originalPath) {
    var vfsUrl = originalPath != null ? VirtualFileManager.constructUrl(URLUtil.FILE_PROTOCOL, originalPath) : null;
    markFileWithUrl(file, vfsUrl);
  }

  /**
   * @param originalVfsUrl The VFS URL of the outsider file's original file as defined by {@link VirtualFile#getUrl}, or `null` if the
   *                       outsider doesn't have an original file.
   */
  public static void markFileWithUrl(@NotNull VirtualFile file, @Nullable String originalVfsUrl) {
    file.putUserData(KEY, Boolean.TRUE);
    if (originalVfsUrl != null) file.putUserData(VFS_URL_KEY, FileUtil.toSystemIndependentName(originalVfsUrl));
  }

  public static boolean isOutsiderFile(@Nullable PsiFile file) {
    return file != null && isOutsiderFile(file.getVirtualFile());
  }

  public static boolean isOutsiderFile(@Nullable VirtualFile file) {
    return file != null && file.getUserData(KEY) == Boolean.TRUE;
  }

  /**
   * @return The VFS URL of the outsider file's original file as defined by {@link VirtualFile#getUrl}, or `null` if the outsider doesn't
   * have an original file.
   */
  public static @Nullable String getOriginalFileUrl(@NotNull VirtualFile file) {
    return file.getUserData(VFS_URL_KEY);
  }

  public static @Nullable String getOriginalFilePath(@NotNull VirtualFile file) {
    var vfsUrl = getOriginalFileUrl(file);
    return vfsUrl != null ? VirtualFileManager.extractPath(vfsUrl) : null;
  }
}
