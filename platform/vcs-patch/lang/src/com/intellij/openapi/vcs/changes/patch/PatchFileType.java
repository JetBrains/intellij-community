// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.openapi.vcs.changes.patch;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.vcs.VcsBundle;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.vcs.patch.lang.PatchLanguage;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.io.File;

public class PatchFileType extends LanguageFileType {
  public static final PatchFileType INSTANCE = new PatchFileType();

  public static final String NAME = "PATCH"; //NON-NLS

  private PatchFileType() {
    super(PatchLanguage.INSTANCE);
  }

  @Override
  public @NotNull @NonNls String getName() {
    return NAME;
  }

  @Override
  public @NotNull String getDescription() {
    return VcsBundle.message("filetype.patch.description");
  }

  @Override
  public @Nls @NotNull String getDisplayName() {
    return VcsBundle.message("filetype.patch.display.name");
  }

  @Override
  public @NotNull @NonNls String getDefaultExtension() {
    return "patch";
  }

  @Override
  public Icon getIcon() {
    return AllIcons.Vcs.Patch_file;
  }

  public static boolean isPatchFile(@Nullable VirtualFile vFile) {
    return vFile != null && FileTypeRegistry.getInstance().isFileOfType(vFile, INSTANCE);
  }

  public static boolean isPatchFile(@NotNull File file) {
    return isPatchFile(VfsUtil.findFileByIoFile(file, true));
  }
}
