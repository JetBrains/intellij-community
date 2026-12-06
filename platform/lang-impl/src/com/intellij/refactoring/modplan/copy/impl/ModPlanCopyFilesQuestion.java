// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.copy.impl;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.refactoring.copy.CopyFilesOrDirectoriesDialog;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;

/**
 * The question of the target of a copy of files and directories: the dialog of the legacy copy. The answer is
 * {@link ModPlanCopyOptions#TARGET_PATH}, {@link ModPlanCopyOptions#OPEN_IN_EDITOR} and, for one item, {@link ModPlanCopyOptions#NEW_NAME}.
 * The dialog creates the target directory, as in the legacy copy.
 */
@ApiStatus.Internal
public final class ModPlanCopyFilesQuestion implements ModPlanQuestion.Custom {
  private final @NotNull @Unmodifiable List<SymbolPointer> myItems;
  private final @NotNull String myInitialDirectoryUrl;

  /**
   * @param items               the files and the directories that are copied
   * @param initialDirectoryUrl the URL of the directory that the dialog starts with; empty if there is none
   */
  public ModPlanCopyFilesQuestion(@NotNull List<SymbolPointer> items, @NotNull String initialDirectoryUrl) {
    myItems = List.copyOf(items);
    myInitialDirectoryUrl = initialDirectoryUrl;
  }

  @Override
  public @NotNull @Unmodifiable List<ModPlanOption<?>> options() {
    return myItems.size() == 1
           ? List.of(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.NEW_NAME, ModPlanCopyOptions.OPEN_IN_EDITOR)
           : List.of(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.OPEN_IN_EDITOR);
  }

  /** @return whether the target directory has an explicit value; the other options have usable defaults */
  @Override
  public boolean isAnswered(@NotNull ModPlanOptionValues currentValues) {
    return currentValues.has(ModPlanCopyOptions.TARGET_PATH);
  }

  @RequiresEdt
  @Override
  public @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
    List<PsiElement> elements = ContainerUtil.mapNotNull(myItems, SymbolPointer::element);
    if (elements.size() != myItems.size()) return null;
    VirtualFile initialDirectory = myInitialDirectoryUrl.isEmpty() ? null : VirtualFileManager.getInstance().findFileByUrl(myInitialDirectoryUrl);
    PsiDirectory initialPsiDirectory = initialDirectory == null ? null : PsiManager.getInstance(project).findDirectory(initialDirectory);
    CopyFilesOrDirectoriesDialog dialog =
      new CopyFilesOrDirectoriesDialog(elements.toArray(PsiElement.EMPTY_ARRAY), initialPsiDirectory, project, false);
    if (!dialog.showAndGet()) return null;
    PsiDirectory targetDirectory = dialog.getTargetDirectory();
    if (targetDirectory == null) return null;
    ModPlanOptionValues answers = currentValues
      .with(ModPlanCopyOptions.TARGET_PATH, targetDirectory.getVirtualFile().getUrl())
      .with(ModPlanCopyOptions.OPEN_IN_EDITOR, dialog.isOpenInEditor());
    String newName = dialog.getNewName();
    return newName == null ? answers : answers.with(ModPlanCopyOptions.NEW_NAME, newName);
  }

  /**
   * The path of the target directory, and the new name of one item; the form starts with the path of the initial directory and the name of
   * the item.
   * <p>
   * For example, the item is {@code src/source/first.txt}, and the initial directory is the one of the item:
   * <pre>{@code
   * one item   -> targetPath "src/source", newName "first.txt"
   * two items  -> targetPath "src/source", no newName
   * }</pre>
   */
  @Override
  public @NotNull Form fallback() {
    List<ModPlanOption<?>> options = myItems.size() == 1
                                     ? List.of(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.NEW_NAME)
                                     : List.of(ModPlanCopyOptions.TARGET_PATH);
    return Form.of(options, new Storage() {
      @Override
      public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues) {
        PsiElement item = myItems.getFirst().element();
        if (item == null) return optionValues;
        ModPlanOptionValues loaded = optionValues;
        if (!loaded.has(ModPlanCopyOptions.TARGET_PATH) && !myInitialDirectoryUrl.isEmpty()) {
          loaded = loaded.with(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.getTargetPath(item.getProject(), myInitialDirectoryUrl));
        }
        // As CopyFilesOrDirectoriesDialog, the new name of one item starts with its name.
        if (myItems.size() == 1 && !loaded.has(ModPlanCopyOptions.NEW_NAME) && item instanceof PsiFileSystemItem fileSystemItem) {
          loaded = loaded.with(ModPlanCopyOptions.NEW_NAME, fileSystemItem.getName());
        }
        return loaded;
      }

      @Override
      public void store(@NotNull ModPlanOptionValues answers) {
      }
    });
  }
}
