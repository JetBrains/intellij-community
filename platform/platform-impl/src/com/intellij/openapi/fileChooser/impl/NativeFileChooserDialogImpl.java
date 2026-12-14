// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.impl;

import com.intellij.ide.IdeBundle;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.NioFileChooserDialog;
import com.intellij.openapi.fileChooser.PathChooserDialog;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.ui.UIBundle;
import com.intellij.util.Consumer;
import com.intellij.util.ThrowableConsumer;
import com.intellij.util.io.PlatformNioHelper;
import com.intellij.util.ui.OwnerOptional;
import com.jetbrains.JBRFileDialog;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.awt.FileDialog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static java.util.Objects.requireNonNullElseGet;

final class NativeFileChooserDialogImpl implements FileChooserDialog, PathChooserDialog, NioFileChooserDialog {
  private final FileChooserDescriptor myDescriptor;
  private final Component myParent;
  private final FileChooserDialogHelper myHelper;
  private final Project myProject;
  private final @NlsContexts.DialogTitle String myTitle;
  private final FileDialog myFileDialog;
  private VirtualFile[] myChosenFiles = VirtualFile.EMPTY_ARRAY;
  private @Nullable ThrowableConsumer<@NotNull List<@NotNull Path>, @NotNull Exception> myPathValidator;

  NativeFileChooserDialogImpl(@NotNull FileChooserDescriptor descriptor, Component parent, Project project) {
    myDescriptor = descriptor;
    myProject = project;
    myParent = parent != null ? parent : IdeFocusManager.getInstance(project).getFocusOwner();
    myHelper = new FileChooserDialogHelper(descriptor);
    myHelper.setNativeDialogProperties();

    myTitle = requireNonNullElseGet(descriptor.getTitle(), () -> UIBundle.message("file.chooser.default.title"));
    myFileDialog = OwnerOptional.create(
      parent,
      owner -> new FileDialog(owner, myTitle, FileDialog.LOAD),
      owner -> new FileDialog(owner, myTitle, FileDialog.LOAD)
    );

    var jbrDialog = JBRFileDialog.get(myFileDialog);
    if (jbrDialog != null) {
      int hints = jbrDialog.getHints();
      if (myDescriptor.isChooseFolders()) hints |= JBRFileDialog.SELECT_DIRECTORIES_HINT;
      if (myDescriptor.isChooseFiles() || myDescriptor.isChooseJarContents()) hints |= JBRFileDialog.SELECT_FILES_HINT;
      jbrDialog.setHints(hints);
      jbrDialog.setLocalizationString(JBRFileDialog.OPEN_FILE_BUTTON_KEY, IdeBundle.message("windows.native.common.dialog.open"));
      jbrDialog.setLocalizationString(JBRFileDialog.OPEN_DIRECTORY_BUTTON_KEY, IdeBundle.message("windows.native.common.dialog.select.folder"));
      jbrDialog.setLocalizationString(JBRFileDialog.ALL_FILES_COMBO_KEY, IdeBundle.message("windows.native.common.dialog.all"));
      myHelper.setFileFilter(jbrDialog, descriptor);
    }
  }

  @Override
  @SuppressWarnings("removal")
  public void choose(@Nullable VirtualFile toSelect, @SuppressWarnings("UsagesOfObsoleteApi") @NotNull Consumer<? super List<VirtualFile>> callback) {
    if (toSelect != null) {
      if (toSelect.isDirectory()) {
        myFileDialog.setDirectory(toSelect.getPath());
        myFileDialog.setFile(null);
      }
      else if (toSelect.getParent() != null) {
        myFileDialog.setDirectory(toSelect.getParent().getPath());
        myFileDialog.setFile(toSelect.getPath());
      }
    }

    var selectedPaths = showDialogAndGetPaths();
    if (!selectedPaths.isEmpty()) {
      myChosenFiles = myHelper.selectedFiles(selectedPaths, myParent, myTitle);
      if (myChosenFiles.length != 0) {
        callback.consume(List.of(myChosenFiles));
      }
    }
    else if (callback instanceof FileChooser.FileChooserConsumer consumer) {
      consumer.cancelled();
    }
  }

  @Override
  public VirtualFile @NotNull [] choose(@Nullable Project project, VirtualFile @NotNull ... toSelect) {
    choose(toSelect.length > 0 ? toSelect[0] : null, _ -> { });
    return myChosenFiles;
  }

  @Override
  public @NotNull List<@NotNull Path> choose(@SuppressWarnings("SSBasedInspection") @NotNull Path @NotNull [] toSelect, boolean preferLastOverToSelect) {
    var pathToSelect = (Path)null;
    if (preferLastOverToSelect) {
      var last = FileChooserUtil.getLastOpenedFilePath(myProject);
      if (last != null) {
        pathToSelect = NioFiles.toPath(last);
      }
    }
    if (pathToSelect == null && toSelect.length > 0) {
      pathToSelect = toSelect[0];
    }
    if (pathToSelect != null && PlatformNioHelper.isLocalPath(pathToSelect)) {
      if (Files.isDirectory(pathToSelect)) {
        myFileDialog.setDirectory(pathToSelect.toString());
        myFileDialog.setFile(null);
      }
      else if (pathToSelect.getParent() != null) {
        myFileDialog.setDirectory(pathToSelect.getParent().toString());
        myFileDialog.setFile(pathToSelect.toString());
      }
    }

    var selectedPaths = showDialogAndGetPaths();
    if (!selectedPaths.isEmpty()) {
      if (myPathValidator != null && !FileChooserDialogHelper.validatePaths(selectedPaths, myPathValidator, myParent, myTitle)) {
        return List.of();
      }
      FileChooserUtil.setLastOpenedFile(myProject, selectedPaths.getFirst());
    }
    return selectedPaths;
  }

  @SuppressWarnings({"IO_FILE_USAGE", "UnnecessaryFullyQualifiedName"})
  private List<Path> showDialogAndGetPaths() {
    myFileDialog.setMultipleMode(myDescriptor.isChooseMultiple());
    myHelper.showNativeDialog(myFileDialog);
    FileChooserUsageCollector.log(this, myDescriptor, /*nonLocalFiles:*/ false);
    var selectedFiles = myFileDialog.getFiles();
    return selectedFiles.length == 0 ? List.of() : Stream.of(selectedFiles).map(java.io.File::toPath).toList();
  }

  @Override
  public void setPathValidator(@Nullable ThrowableConsumer<@NotNull List<@NotNull Path>, @NotNull Exception> validator) {
    myPathValidator = validator;
  }
}
