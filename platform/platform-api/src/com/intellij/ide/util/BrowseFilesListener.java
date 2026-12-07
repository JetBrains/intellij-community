// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.util;

import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.fileChooser.NioFileChooserBuilder;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JTextField;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class BrowseFilesListener implements ActionListener {
  /** @deprecated mutable object; use {@link FileChooserDescriptorFactory#createSingleFolderDescriptor} instead */
  @Deprecated(forRemoval = true)
  public static final FileChooserDescriptor SINGLE_DIRECTORY_DESCRIPTOR = FileChooserDescriptorFactory.createSingleFolderDescriptor();

  /** @deprecated mutable object; use {@link FileChooserDescriptorFactory#createSingleFileNoJarsDescriptor} instead */
  @Deprecated(forRemoval = true)
  public static final FileChooserDescriptor SINGLE_FILE_DESCRIPTOR = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor();

  private final JTextField myTextField;
  private final @NlsContexts.DialogTitle String myTitle;
  private final @NlsContexts.Label String myDescription;
  protected final FileChooserDescriptor myChooserDescriptor;

  /**
   * @deprecated use {@link BrowseFilesListener#BrowseFilesListener(JTextField, FileChooserDescriptor)}
   * together with {@link FileChooserDescriptor#withTitle} and {@link FileChooserDescriptor#withDescription}
   */
  @Deprecated(forRemoval = true)
  public BrowseFilesListener(
    JTextField textField,
    @NlsContexts.DialogTitle String title,
    @NlsContexts.Label String description,
    FileChooserDescriptor chooserDescriptor
  ) {
    myTextField = textField;
    myTitle = title;
    myDescription = description;
    myChooserDescriptor = chooserDescriptor;
  }

  public BrowseFilesListener(JTextField textField, FileChooserDescriptor chooserDescriptor) {
    myTextField = textField;
    myTitle = null;
    myDescription = null;
    myChooserDescriptor = chooserDescriptor;
  }

  /**
   * The default implementation returns {@code null}.
   * If a subclass returns a file that has a NIO path, {@link #actionPerformed} uses it instead of {@link #getPathToSelect}.
   *
   * @deprecated override {@link #getPathToSelect} instead
   */
  @Deprecated(forRemoval = true)
  protected @Nullable VirtualFile getFileToSelect() {
    return null;
  }

  /**
   * Returns the path that the file chooser selects when it opens.
   * The default implementation takes the text of the text field and returns its nearest existing ancestor.
   * A relative path resolves against the working directory.
   */
  protected @Nullable Path getPathToSelect() {
    var text = myTextField.getText().trim();
    if (text.isEmpty()) return null;
    var path = NioFiles.toPath(text);
    if (path == null) return null;
    path = path.toAbsolutePath();
    while (path != null && !Files.exists(path)) {
      path = path.getParent();
    }
    return path;
  }

  protected void doSetText(final @NotNull String path) {
    myTextField.setText(path);
  }

  @Override
  public void actionPerformed(ActionEvent e ) {
    var builder = new NioFileChooserBuilder(myChooserDescriptor);
    if (myTitle != null) {
      builder.withTitle(myTitle);
    }
    if (myDescription != null) {
      builder.withDescription(myDescription);
    }
    List<Path> paths = builder.chooseFiles(null, getEffectivePathToSelect(), myTextField);
    if (!paths.isEmpty()) {
      doSetText(paths.getFirst().toString());
    }
  }

  private @Nullable Path getEffectivePathToSelect() {
    var file = getFileToSelect();
    var path = file != null ? file.getFileSystem().getNioPath(file) : null;
    return path != null ? path : getPathToSelect();
  }
}
