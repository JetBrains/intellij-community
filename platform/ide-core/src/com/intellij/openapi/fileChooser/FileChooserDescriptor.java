// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser;

import com.intellij.ide.IdeCoreBundle;
import com.intellij.ide.highlighter.ArchiveFileType;
import com.intellij.openapi.actionSystem.DataKey;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.Strings;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.VFileProperty;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.LayeredIcon;
import com.intellij.util.IconUtil;
import com.intellij.util.PlatformIcons;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Allows customizing {@link FileChooser} dialog options.
 * <p>
 * Please consider using common variants provided by {@link FileChooserDescriptorFactory}.
 */
@SuppressWarnings("UnusedReturnValue")
public class FileChooserDescriptor {
  @ApiStatus.Internal
  public static final DataKey<String> FILTER_TYPE = DataKey.create("file.chooser.filter.kind");

  private final boolean myChooseFiles;
  private final boolean myChooseFolders;
  private final boolean myChooseJarContents;
  private final boolean myChooseMultiple;
  private final @Nullable FileChooserDescriptor myBaseDescriptor;

  private @NlsContexts.DialogTitle String myTitle = IdeCoreBundle.message("file.chooser.default.title");
  private @NlsContexts.Label String myDescription;
  private boolean myHideIgnored = true;
  private final List<VirtualFile> myRoots = new ArrayList<>();
  private final List<Path> myPathRoots = new ArrayList<>();
  private boolean myShowFileSystemRoots = true;
  private boolean myTreeRootVisible = false;
  private boolean myShowHiddenFiles = false;
  private @Nullable Pair<@Nls String, List<String>> myExtensionFilter = null;
  private @Nullable List<FileType> myFileTypeFilter = null;
  private @Nullable Predicate<? super VirtualFile> myFileFilter = null;
  private @Nullable Predicate<? super Path> myPathFilter = null;
  private @Nullable Predicate<? super Exception> myValidationErrorFilter = null;
  private boolean myForcedToUseIdeaFileChooser = false;
  private boolean myEnvironmentRestricted = false;
  private boolean myLocalFileSystem = false;
  private boolean myKeepPopupsOpen = false;

  private final Map<String, Object> myUserData = new HashMap<>();

  /** Use {@link FileChooserDescriptorFactory} instead */
  @ApiStatus.Obsolete
  public FileChooserDescriptor(
    boolean chooseFiles,
    boolean chooseFolders,
    boolean chooseJars,
    boolean chooseJarsAsFiles,
    boolean chooseJarContents,
    boolean chooseMultiple
  ) {
    this(chooseFiles || (chooseJars && !chooseJarContents) || chooseJarsAsFiles, chooseFolders, chooseJarContents, chooseMultiple);
  }

  @ApiStatus.Internal
  public FileChooserDescriptor(boolean chooseFiles, boolean chooseFolders, boolean chooseJarContents, boolean chooseMultiple) {
    this(chooseFiles, chooseFolders, chooseJarContents, chooseMultiple, null);
  }

  private FileChooserDescriptor(
    boolean chooseFiles, boolean chooseFolders, boolean chooseJarContents, boolean chooseMultiple,
    @Nullable FileChooserDescriptor baseDescriptor
  ) {
    myChooseFiles = chooseFiles;
    myChooseFolders = chooseFolders;
    myChooseJarContents = chooseJarContents;
    myChooseMultiple = chooseMultiple;
    myBaseDescriptor = baseDescriptor;
  }

  /**
   * Prefer {@link FileChooserDescriptorFactory} and {@link #withExtensionFilter};
   * use this way only for overriding default behavior.
   */
  public FileChooserDescriptor(@NotNull FileChooserDescriptor d) {
    this(d, d.isChooseFiles(), d.isChooseFolders(), d.isChooseJarContents(), d.isChooseMultiple());
  }

  /**
   * Copies the options of {@code d}, but replaces the kind of the selectable items.
   */
  @ApiStatus.Internal
  public FileChooserDescriptor(
    @NotNull FileChooserDescriptor d,
    boolean chooseFiles, boolean chooseFolders, boolean chooseJarContents, boolean chooseMultiple
  ) {
    this(chooseFiles, chooseFolders, chooseJarContents, chooseMultiple, d);
    myTitle = d.getTitle();
    myDescription = d.getDescription();
    myHideIgnored = d.isHideIgnored();
    myRoots.addAll(d.getRoots());
    myPathRoots.addAll(d.getPathRoots());
    myShowFileSystemRoots = d.isShowFileSystemRoots();
    myTreeRootVisible = d.isTreeRootVisible();
    myShowHiddenFiles = d.isShowHiddenFiles();
    myExtensionFilter = d.myExtensionFilter;
    myFileTypeFilter = d.myFileTypeFilter;
    myFileFilter = d.myFileFilter;
    myPathFilter = d.myPathFilter;
    myValidationErrorFilter = d.myValidationErrorFilter;
    myForcedToUseIdeaFileChooser = false;
    myEnvironmentRestricted = d.myEnvironmentRestricted;
    myLocalFileSystem = d.myLocalFileSystem;
    myUserData.putAll(d.myUserData);
  }

  public boolean isChooseFiles() {
    return myChooseFiles;
  }

  public boolean isChooseFolders() {
    return myChooseFolders;
  }

  public boolean isChooseJarContents() {
    return myChooseJarContents;
  }

  public boolean isChooseMultiple() {
    return myChooseMultiple;
  }

  public @NlsContexts.DialogTitle String getTitle() {
    return myTitle;
  }

  public void setTitle(@NlsContexts.DialogTitle String title) {
    withTitle(title);
  }

  public FileChooserDescriptor withTitle(@NlsContexts.DialogTitle String title) {
    myTitle = title;
    return this;
  }

  public @NlsContexts.Label String getDescription() {
    return myDescription;
  }

  public void setDescription(@NlsContexts.Label String description) {
    withDescription(description);
  }

  public FileChooserDescriptor withDescription(@NlsContexts.Label String description) {
    myDescription = description;
    return this;
  }

  public boolean isHideIgnored() {
    return myHideIgnored;
  }

  public void setHideIgnored(boolean hideIgnored) {
    withHideIgnored(hideIgnored);
  }

  public FileChooserDescriptor withHideIgnored(boolean hideIgnored) {
    myHideIgnored = hideIgnored;
    return this;
  }

  /**
   * @deprecated The method is used in the deprecated FileChooser. For the new {@code UniversalFileChooser}
   * use {@link #getPathRoots()} (Path...)}
   */
  @Deprecated
  public List<VirtualFile> getRoots() {
    return Collections.unmodifiableList(myRoots);
  }

  /**
   * @deprecated The method is used in the deprecated FileChooser. For the new {@code UniversalFileChooser}
   * use {@link #withPathRoots(Path...)}
   */
  @Deprecated
  public void setRoots(VirtualFile @NotNull ... roots) {
    withRoots(roots);
  }

  /**
   * @deprecated The method is used in the deprecated FileChooser. For the new {@code UniversalFileChooser}
   * use {@link #withPathRoots(Path...)}
   */
  @Deprecated
  public void setRoots(@NotNull List<? extends VirtualFile> roots) {
    withRoots(roots);
  }

  /**
   * @deprecated The method is used in the deprecated FileChooser. For the new {@code UniversalFileChooser}
   * use {@link #withPathRoots(Path...)}
   */
  @Deprecated
  public FileChooserDescriptor withRoots(final VirtualFile... roots) {
    return withRoots(Arrays.asList(roots));
  }

  /**
   * @deprecated The method is used in the deprecated FileChooser. For the new {@code UniversalFileChooser}
   * use {@link #withPathRoots(List)}
   */
  @Deprecated
  public FileChooserDescriptor withRoots(@NotNull List<? extends VirtualFile> roots) {
    if (roots.contains(null)) throw new IllegalArgumentException("'null' in roots: " + roots);
    myRoots.clear();
    myRoots.addAll(roots);
    return this;
  }

  /**
   * Returns the roots that {@link #withPathRoots} set.
   */
  public @NotNull List<@NotNull Path> getPathRoots() {
    return Collections.unmodifiableList(myPathRoots);
  }

  /**
   * @see #withPathRoots(List)
   */
  public FileChooserDescriptor withPathRoots(Path @NotNull ... roots) {
    return withPathRoots(Arrays.asList(roots));
  }

  /**
   * Sets the roots as NIO paths.
   * <p>
   * A path root does not need a {@link VirtualFile}. The caller can pass a root
   * that the VFS has not loaded yet, for example a path in a remote environment.
   * The IDE file chooser combines these roots with {@link #getRoots()}.
   * The native choosers ignore them.
   */
  public FileChooserDescriptor withPathRoots(@NotNull List<? extends Path> roots) {
    if (roots.contains(null)) throw new IllegalArgumentException("'null' in roots: " + roots);
    myPathRoots.clear();
    myPathRoots.addAll(roots);
    return this;
  }

  public boolean isShowFileSystemRoots() {
    return myShowFileSystemRoots;
  }

  public void setShowFileSystemRoots(boolean showFileSystemRoots) {
    withShowFileSystemRoots(showFileSystemRoots);
  }

  public FileChooserDescriptor withShowFileSystemRoots(boolean showFileSystemRoots) {
    myShowFileSystemRoots = showFileSystemRoots;
    return this;
  }

  public boolean isTreeRootVisible() {
    return myTreeRootVisible;
  }

  public FileChooserDescriptor withTreeRootVisible(boolean isTreeRootVisible) {
    myTreeRootVisible = isTreeRootVisible;
    return this;
  }

  public boolean isShowHiddenFiles() {
    return myShowHiddenFiles;
  }

  public FileChooserDescriptor withShowHiddenFiles(boolean showHiddenFiles) {
    myShowHiddenFiles = showHiddenFiles;
    return this;
  }

  /**
   * Sets simple boolean condition for use in {@link #isFileVisible(VirtualFile, boolean)} and {@link #isFileSelectable(VirtualFile)}.
   * Not applicable to directories.
   * <p/>
   * In native choosers, has no effect on visibility (use {@link #withExtensionFilter} for that), only on a final eligibility check.
   * So for simple file type- or extension-based filtering it is better to use {@link #withExtensionFilter}.
   *
   * @deprecated The method is used in the deprecated FileChooser. For the new {@code UniversalFileChooser}
   * use {@link #withPathFilter(Condition)} (Path...)}
   */
  @Deprecated
  public FileChooserDescriptor withFileFilter(@Nullable Condition<? super VirtualFile> filter) {
    myFileFilter = filter;
    return this;
  }

  /**
   * Sets a condition for files, like {@link #withFileFilter}, but for an NIO path.
   * The condition applies to the file visibility and to the selection check.
   * Not applicable to directories.
   * <p/>
   * Only the IDE file chooser applies this condition; the native choosers ignore it
   * (use {@link #withExtensionFilter} for them). The condition can touch the file system,
   * so the chooser calls it on a background thread.
   */
  @ApiStatus.Experimental
  public FileChooserDescriptor withPathFilter(@Nullable Condition<? super Path> filter) {
    myPathFilter = filter;
    return this;
  }

  /**
   * Sets a condition for the exceptions of {@link #validateSelectedFiles(VirtualFile[])}.
   * A file chooser shows the message of an exception that matches the condition in an error dialog.
   * It rethrows an exception that does not match, and the platform reports it as an IDE error.
   * Without a condition, the file chooser shows all exceptions.
   * <p/>
   * Use it to show only the exceptions that tell the user about wrong input.
   */
  @ApiStatus.Internal
  public FileChooserDescriptor withValidationErrorFilter(@Nullable Condition<? super Exception> filter) {
    myValidationErrorFilter = filter;
    return this;
  }

  /**
   * @see #withExtensionFilter(String, String...)
   */
  public FileChooserDescriptor withExtensionFilter(@NotNull FileType type) {
    return withExtensionFilter(IdeCoreBundle.message("file.chooser.files.label", type.getName()), type);
  }

  /**
   * @see #withExtensionFilter(String, String...)
   */
  public FileChooserDescriptor withExtensionFilter(@NlsContexts.Label @NotNull String label, @SuppressWarnings("SSBasedInspection") @NotNull FileType @NotNull ... types) {
    if (types.length == 0) throw new IllegalArgumentException("The list must not be empty");
    var extensions = Stream.of(types)
      .flatMap(type -> FileTypeManager.getInstance().getAssociations(type).stream())
      .map(matcher -> matcher instanceof ExtensionFileNameMatcher em ? em.getExtension() : null)
      .filter(Objects::nonNull)
      .toArray(String[]::new);
    myFileTypeFilter = List.of(types);
    return withExtensionFilter(label, extensions);
  }

  /**
   * @see #withExtensionFilter(String, String...)
   */
  public FileChooserDescriptor withExtensionFilter(@NotNull String extension) {
    return withExtensionFilter(IdeCoreBundle.message("file.chooser.files.label", extension.toUpperCase(Locale.ROOT)), extension);
  }

  /**
   * Adds a simple filter based on file extensions that is compatible with native (OS) file chooser dialogs.
   * The behavior is platform-dependent (some dialogs make non-matching files non-selectable, others hide them completely).
   * The {@code label} parameter is used in a combobox to switch between showing only matching or all files
   * in dialogs supporting this feature.
   */
  public FileChooserDescriptor withExtensionFilter(@NlsContexts.Label @NotNull String label, @SuppressWarnings("SSBasedInspection") @NotNull String @NotNull ... extensions) {
    if (extensions.length == 0) throw new IllegalArgumentException("The list must not be empty");
    myExtensionFilter = new Pair<>(label, List.of(extensions));
    return this;
  }

  public FileChooserDescriptor withoutExtensionFilter() {
    myExtensionFilter = null;
    myFileTypeFilter = null;
    return this;
  }

  /** @deprecated ignored by native file choosers; use {@link #withExtensionFilter} instead */
  @Deprecated
  @ApiStatus.NonExtendable
  @SuppressWarnings("DeprecatedIsStillUsed")
  public boolean isFileVisible(VirtualFile file, boolean showHiddenFiles) {
    if (file.is(VFileProperty.SYMLINK) && file.getCanonicalPath() == null) {
      return false;
    }

    if (!file.isDirectory()) {
      if (!myChooseFiles && !(myChooseJarContents && isArchive(file))) {
        return false;
      }
      if (!matchesFilters(file)) {
        return false;
      }
    }

    if (isHideIgnored() && FileTypeManager.getInstance().isFileIgnored(file)) {
      return false;
    }

    if (!showHiddenFiles && FileElement.isFileHidden(file)) {
      return false;
    }

    return true;
  }

  /** @deprecated results in bad UX when used with native file choosers; use {@link #withExtensionFilter} and/or {@link #validateSelectedFiles} instead */
  @Contract("null -> false")
  @Deprecated
  @ApiStatus.NonExtendable
  @SuppressWarnings("DeprecatedIsStillUsed")
  public boolean isFileSelectable(@Nullable VirtualFile file) {
    if (file == null || file.is(VFileProperty.SYMLINK) && file.getCanonicalPath() == null) {
      return false;
    }
    if (file.isDirectory()) {
      return myChooseFolders;
    }
    if (!matchesFilters(file)) {
      return false;
    }
    return myChooseFiles || myChooseJarContents && isArchive(file);
  }

  @ApiStatus.Internal
  @SuppressWarnings("MethodMayBeStatic")
  public final boolean isHidden(@NotNull VirtualFile file) {
    return file.is(VFileProperty.HIDDEN) || file.getName().startsWith(".") || FileTypeManager.getInstance().isFileIgnored(file);
  }

  @ApiStatus.Internal
  public final boolean isSelectable(@NotNull VirtualFile file) {
    if (file.is(VFileProperty.SYMLINK) && file.getCanonicalPath() == null) {
      return false;
    }
    if (file.isDirectory()) {
      return myChooseFolders;
    }
    if (!matchesFilters(file)) {
      return false;
    }
    return myChooseFiles || myChooseJarContents && isArchive(file);
  }

  protected boolean matchesFilters(VirtualFile file) {
    return (
      (myExtensionFilter == null || ContainerUtil.exists(myExtensionFilter.second, ext -> Strings.endsWithIgnoreCase(file.getName(), '.' + ext))) &&
      (myFileTypeFilter == null || ContainerUtil.exists(myFileTypeFilter, type -> FileTypeRegistry.getInstance().isFileOfType(file, type))) &&
      (myFileFilter == null || myFileFilter.test(file))
    );
  }

  private static boolean isArchive(VirtualFile file) {
    return FileTypeRegistry.getInstance().isFileOfType(file, ArchiveFileType.INSTANCE);
  }

  /**
   * Called upon <em>OK</em> action before closing dialog (after closing for native choosers).
   * Override to customize the validation of user input.
   *
   * @param files selected files to be checked
   * @throws Exception if selected files cannot be accepted, the exception message will be shown in the UI
   *                   if {@link #isValidationErrorShown(Exception)} allows it.
   */
  public void validateSelectedFiles(@SuppressWarnings("SSBasedInspection") @NotNull VirtualFile @NotNull [] files) throws Exception {
    if (myBaseDescriptor != null) {
      myBaseDescriptor.validateSelectedFiles(files);
    }
  }

  public Icon getIcon(VirtualFile file) {
    return dressIcon(file, IconUtil.getIcon(file, Iconable.ICON_FLAG_READ_STATUS, null));
  }

  protected static Icon dressIcon(VirtualFile file, Icon baseIcon) {
    return file.isValid() && file.is(VFileProperty.SYMLINK) ? LayeredIcon.layeredIcon(new Icon[]{baseIcon, PlatformIcons.SYMLINK_ICON}) : baseIcon;
  }

  public String getName(VirtualFile file) {
    return file.getPresentableName();
  }

  public @NlsSafe @Nullable String getComment(VirtualFile file) {
    return null;
  }

  public boolean isForcedToUseIdeaFileChooser() {
    return myForcedToUseIdeaFileChooser;
  }

  public void setForcedToUseIdeaFileChooser(boolean forcedToUseIdeaFileChooser) {
    myForcedToUseIdeaFileChooser = forcedToUseIdeaFileChooser;
  }

  /**
   * When {@code true}, the file chooser restricts selection to files reachable in the current execution environment
   * (e.g., a container environment such as WSL or Docker). Works only with {@code UniversalFileChooser}
   */
  public boolean isEnvironmentRestricted() {
    return myEnvironmentRestricted;
  }

  /**
   * @param environmentRestricted Enforces choosing files only in a specific environment
   * @see #isEnvironmentRestricted
   */
  public void setEnvironmentRestricted(boolean environmentRestricted) {
    withEnvironmentRestricted(environmentRestricted);
  }

  /**
   * @see #setEnvironmentRestricted(boolean)
   */
  public FileChooserDescriptor withEnvironmentRestricted(boolean environmentRestricted) {
    myEnvironmentRestricted = environmentRestricted;
    return this;
  }

  /**
   * When {@code true}, the file chooser also exposes the local file system roots in addition
   * to whatever environment the descriptor is otherwise restricted to. Effective only when combined
   * with {@link #withEnvironmentRestricted(boolean)}; without environment restriction all contributors
   * (including local) are shown anyway, and this flag has no effect. Works only with {@code UniversalFileChooser}.
   *
   * @see #withLocalFileSystem()
   * @see #withEnvironmentRestricted(boolean)
   */
  public boolean isLocalFileSystem() {
    return myLocalFileSystem;
  }

  /**
   * Requests that the local file system is shown by the file chooser in addition to the environment
   * selected via {@link #withEnvironmentRestricted(boolean)}. When {@code withEnvironmentRestricted(true)}
   * is used alone, only the current project's context environment is shown. When {@code withLocalFileSystem()}
   * is used together with it, the local file system roots are shown too, <em>in addition</em> to the project
   * context environment. Works only with {@code UniversalFileChooser}.
   *
   * @see #isLocalFileSystem()
   * @see #withEnvironmentRestricted(boolean)
   */
  public FileChooserDescriptor withLocalFileSystem() {
    return withLocalFileSystem(true);
  }

  /**
   * @see #withLocalFileSystem()
   */
  public FileChooserDescriptor withLocalFileSystem(boolean localFileSystem) {
    myLocalFileSystem = localFileSystem;
    return this;
  }

  /// @see #withKeepPopupsOpen
  @ApiStatus.Internal
  public boolean isKeepPopupsOpen() {
    return myKeepPopupsOpen;
  }

  /// Use it for file choosers opened from popups to prevent clicking in the chooser dialog from closing the popup.
  ///
  /// @see com.intellij.openapi.ui.DialogWrapper#setKeepPopupsOpen
  public FileChooserDescriptor withKeepPopupsOpen(boolean keepPopupsOpen) {
    myKeepPopupsOpen = keepPopupsOpen;
    return this;
  }

  @ApiStatus.Internal
  public final @Nullable VirtualFile getFileToSelect(@NotNull VirtualFile file) {
    if (isFileSelectable(file)) {
      if (!file.isDirectory() && myChooseJarContents && isArchive(file)) {
        var path = file.getPath();
        return JarFileSystem.getInstance().findFileByPath(path + JarFileSystem.JAR_SEPARATOR);
      }
      if (file.isDirectory() || myChooseFiles) {
        return file;
      }
    }
    return null;
  }

  @ApiStatus.Internal
  public @Nullable Pair<@Nls String, List<@NlsSafe String>> getExtensionFilter() {
    return myExtensionFilter;
  }

  /**
   * @see #withPathFilter(Condition)
   */
  @ApiStatus.Internal
  public @Nullable Predicate<? super Path> getPathFilter() {
    return myPathFilter;
  }

  public @Nullable Object getUserData(@NotNull String dataId) {
    return myUserData.get(dataId);
  }

  public @Nullable <T> T getUserData(@NotNull DataKey<T> key) {
    if (key == FILTER_TYPE) {
      var result = "";
      if (myExtensionFilter != null) result += 'e';
      if (myFileFilter != null) result += 'f';
      @SuppressWarnings("unchecked") T t = (T)result;
      return t;
    }
    else {
      @SuppressWarnings("unchecked") T t = (T)myUserData.get(key.getName());
      return t;
    }
  }

  public <T> void putUserData(@NotNull DataKey<T> key, @Nullable T data) {
    myUserData.put(key.getName(), data);
  }

  @Override
  public String toString() {
    return "FileChooserDescriptor [" + myTitle + "]";
  }

  /**
   * Tells if a file chooser shows the message of {@code e} from {@link #validateSelectedFiles(VirtualFile[])} in an error dialog.
   *
   * @see #withValidationErrorFilter(Condition)
   */
  @ApiStatus.Internal
  public final boolean isValidationErrorShown(@NotNull Exception e) {
    var filter = myValidationErrorFilter;
    return filter == null || filter.test(e);
  }
}
