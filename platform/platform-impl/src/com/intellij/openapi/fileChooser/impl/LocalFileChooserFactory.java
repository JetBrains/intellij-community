// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.impl;

import com.intellij.ide.impl.ProjectUtil;
import com.intellij.idea.AppMode;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.ClientFileChooserFactory;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDialog;
import com.intellij.openapi.fileChooser.FileTextField;
import com.intellij.openapi.fileChooser.NioFileChooserDialog;
import com.intellij.openapi.fileChooser.ex.FileChooserDialogImpl;
import com.intellij.openapi.fileChooser.ex.FileSaverDialogImpl;
import com.intellij.openapi.fileChooser.ex.FileTextFieldImpl;
import com.intellij.openapi.fileChooser.ex.LocalFsFinder;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.eel.EelDescriptorWithoutNativeFileChooserSupport;
import com.intellij.platform.eel.provider.EelProviderUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.system.OS;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JTextField;
import java.awt.Component;

@ApiStatus.Internal
public class LocalFileChooserFactory implements ClientFileChooserFactory {
  @Override
  public @NotNull FileChooserDialog createFileChooser(
    @NotNull FileChooserDescriptor descriptor,
    @Nullable Project project,
    @Nullable Component parent
  ) {
    var universal = getUniversalFactory(project);
    return canUseNativeDialog(descriptor, project) ? new NativeFileChooserDialogImpl(descriptor, parent, project) :
           useNewChooser(descriptor) ? new NewFileChooserDialogImpl(descriptor, parent, project) :
           universal != null ? universal.createFileChooser(project, parent, descriptor) :
           parent != null ? new FileChooserDialogImpl(descriptor, parent, project) :
           new FileChooserDialogImpl(descriptor, project);
  }

  @Override
  @SuppressWarnings({"removal", "UnnecessaryFullyQualifiedName"})
  public com.intellij.openapi.fileChooser.@NotNull PathChooserDialog createPathChooser(
    @NotNull FileChooserDescriptor descriptor,
    @Nullable Project project,
    @Nullable Component parent
  ) {
    var universal = getUniversalFactory(project);
    return canUseNativeDialog(descriptor, project) ? new NativeFileChooserDialogImpl(descriptor, parent, project) :
           useNewChooser(descriptor) ? new NewFileChooserDialogImpl(descriptor, parent, project) :
           universal != null ? universal.createPathChooser(project, parent, descriptor) :
           parent != null ? new FileChooserDialogImpl(descriptor, parent, project) :
           new FileChooserDialogImpl(descriptor, project);
  }

  @Override
  public @Nullable NioFileChooserDialog createNioFileChooser(
    @NotNull FileChooserDescriptor descriptor,
    @Nullable Project project,
    @Nullable Component parent
  ) {
    var universal = getUniversalFactory(project);
    return universal != null ? universal.createNioFileChooser(project, parent, descriptor) : null;
  }

  @Override
  public @Nullable NioFileChooserDialog createNativeNioFileChooser(
    @NotNull FileChooserDescriptor descriptor,
    @Nullable Project project,
    @Nullable Component parent
  ) {
    return canUseNativeDialog(descriptor, project) ? new NativeFileChooserDialogImpl(descriptor, parent, project) : null;
  }

  @Override
  public @NotNull FileTextField createFileTextField(@NotNull FileChooserDescriptor descriptor, boolean showHidden, @Nullable Disposable parent) {
    return new FileTextFieldImpl(new JTextField(), new LocalFsFinder(), new LocalFsFinder.FileChooserFilter(descriptor, showHidden),
                                 FileChooserFactoryImpl.getMacroMap(), parent);
  }

  @Override
  @SuppressWarnings("ResultOfObjectAllocationIgnored")
  public void installFileCompletion(
    @NotNull JTextField field,
    @NotNull FileChooserDescriptor descriptor,
    boolean showHidden,
    @Nullable Disposable parent
  ) {
    if (!ApplicationManager.getApplication().isUnitTestMode() && !ApplicationManager.getApplication().isHeadlessEnvironment()) {
      new FileTextFieldImpl(field, new LocalFsFinder(), new LocalFsFinder.FileChooserFilter(descriptor, showHidden),
                            FileChooserFactoryImpl.getMacroMap(), parent);
    }
  }

  @Override
  public @NotNull FileSaverDialog createSaveFileDialog(@NotNull FileSaverDescriptor descriptor, @Nullable Project project) {
    var universal = getUniversalFactory(project);
    return canUseNativeDialog(descriptor, project) ? new NativeFileSaverDialogImpl(descriptor, project) :
           universal != null ? universal.createFileSaver(project, null, descriptor) :
           new FileSaverDialogImpl(descriptor, project);
  }

  @Override
  public @NotNull FileSaverDialog createSaveFileDialog(@NotNull FileSaverDescriptor descriptor, @NotNull Component parent) {
    var universal = getUniversalFactory(null);
    return canUseNativeDialog(descriptor, null) ? new NativeFileSaverDialogImpl(descriptor, parent) :
           universal != null ? universal.createFileSaver(null, parent, descriptor) :
           new FileSaverDialogImpl(descriptor, parent);
  }

  private static @Nullable UniversalFileChooserFactory getUniversalFactory(@Nullable Project project) {
    var factory = UniversalFileChooserFactory.getInstanceOrNull();
    return factory != null && factory.canUseIn(project) ? factory : null;
  }

  /// @deprecated use [#createFileChooser] instead.
  @Deprecated(forRemoval = true)
  @SuppressWarnings({"removal", "UnnecessaryFullyQualifiedName"})
  static com.intellij.openapi.fileChooser.@Nullable PathChooserDialog createNativePathChooserIfEnabled(
    @NotNull FileChooserDescriptor descriptor,
    @Nullable Project project,
    @Nullable Component parent
  ) {
    return canUseNativeDialog(descriptor, project) ? new NativeFileChooserDialogImpl(descriptor, parent, project) : null;
  }

  private static boolean canUseNativeDialog(FileChooserDescriptor descriptor, @Nullable Project project) {
    if (project == null) project = ProjectUtil.getActiveProject();
    return (
      !descriptor.isForcedToUseIdeaFileChooser() &&
      !AppMode.isRemoteDevHost() &&
      SystemInfo.isJetBrainsJvm &&
      (OS.CURRENT == OS.Windows || OS.CURRENT == OS.macOS) &&
      (ApplicationManager.getApplication() == null || AdvancedSettings.getBoolean("ide.ui.native.file.chooser")) &&
      !(project != null && EelProviderUtil.getEelDescriptor(project) instanceof EelDescriptorWithoutNativeFileChooserSupport)
    );
  }

  private static boolean useNewChooser(FileChooserDescriptor descriptor) {
    return Registry.is("ide.ui.new.file.chooser") && ContainerUtil.and(descriptor.getRoots(), VirtualFile::isInLocalFileSystem);
  }
}
