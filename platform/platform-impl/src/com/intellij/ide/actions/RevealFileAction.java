// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.execution.configurations.PathEnvironmentVariableUtil;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessIOExecutorService;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.idea.ActionsBundle;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationListener;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorOpenRequest;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsActions.ActionText;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem;
import com.intellij.psi.SingleRootFileViewProvider;
import com.intellij.util.SystemProperties;
import com.intellij.util.io.PlatformNioHelper;
import com.intellij.util.system.OS;
import com.intellij.util.system.WindowsShellOperations;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.event.HyperlinkEvent;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import static java.util.Objects.requireNonNullElse;
import static java.util.Objects.requireNonNullElseGet;

/// This helpful action opens a file or directory in a system file manager.
///
/// @see ShowFilePathAction
public class RevealFileAction extends DumbAwareAction implements LightEditCompatible, ActionRemoteBehaviorSpecification.Disabled {
  private static final Logger LOG = Logger.getInstance(RevealFileAction.class);

  public static final NotificationListener FILE_SELECTING_LISTENER = new NotificationListener.Adapter() {
    @Override
    protected void hyperlinkActivated(@NotNull Notification notification, @NotNull HyperlinkEvent e) {
      var url = e.getURL();
      if (url != null) {
        try {
          openFile(Path.of(url.toURI()));
        }
        catch (InvalidPathException | URISyntaxException ex) {
          LOG.warn("invalid URL: " + url, ex);
        }
      }
      notification.hideBalloon();
    }
  };

  @ApiStatus.Internal
  public static final class OpenFileLinkListener implements NotificationListener {
    private final String myPath;
    private final Project myProject;
    private final String myLinkDescription;

    public OpenFileLinkListener(@NotNull Project project, @NotNull String path, @NotNull String linkDescription) {
      myPath = path;
      myProject = project;
      myLinkDescription = linkDescription;
    }

    @Override
    public void hyperlinkUpdate(@NotNull Notification notification, @NotNull HyperlinkEvent event) {
      if (!myLinkDescription.equals(event.getDescription()) || event.getEventType() != HyperlinkEvent.EventType.ACTIVATED) return;
      File file = new File(myPath);
      ApplicationManager.getApplication().executeOnPooledThread(() -> {
        VirtualFile virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath());
        if (virtualFile == null) {
          NotificationGroupManager.getInstance().getNotificationGroup(notification.getGroupId())
            .createNotification(
              IdeBundle.message("notification.content.can.t.access.file", myPath),
              NotificationType.WARNING
            ).setDisplayId("FileNotificationListener.cant.access").notify(myProject);
          return;
        }
        VfsUtil.markDirtyAndRefresh(false, false, false, virtualFile);
        ApplicationManager.getApplication().invokeLater(() -> requestShowFile(myProject, virtualFile));
      });
    }

    private static void requestShowFile(@NotNull Project project, @NotNull VirtualFile virtualFile) {
      if (virtualFile.isDirectory()) {
        openDirectory(VfsUtilCore.virtualToIoFile(virtualFile));
        return;
      }
      if (SingleRootFileViewProvider.isTooLargeForIntelligence(virtualFile) || virtualFile.getFileType().isBinary()) {
        openFile(VfsUtilCore.virtualToIoFile(virtualFile));
        return;
      }
      OpenFileDescriptor descriptor = new OpenFileDescriptor(project, virtualFile);
      FileEditorManager.getInstance(project)
        .requestOpenEditor(descriptor, FileEditorOpenRequest.fromDescriptor(descriptor).withRequestFocus(true));
    }
  }

  public RevealFileAction() {
    getTemplatePresentation().setText(getActionName(true));
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    var editor = e.getData(CommonDataKeys.EDITOR);
    e.getPresentation().setEnabledAndVisible(isSupported() && getFile(e) != null && (
      !e.isFromContextMenu() ||
      editor == null ||
      !editor.getSelectionModel().hasSelection() ||
      EditorUtil.contextMenuInvokedOutsideOfSelection(e)
    ));
    e.getPresentation().setText(getActionName(e.getPlace()));
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    var file = getFile(e);
    if (file != null) {
      openFile(file.toNioPath());
    }
  }

  private static @Nullable VirtualFile getFile(AnActionEvent e) {
    return findLocalFile(e.getData(CommonDataKeys.VIRTUAL_FILE));
  }

  /// Whether a system is able to open a directory in a file manager and highlight a file in it.
  public static boolean isSupported() {
    return OS.CURRENT == OS.Windows || OS.CURRENT == OS.macOS || Holder.fileManagerApp != null || Holder.gdbusPresent;
  }

  /// Whether a system is able to open a directory in a file manager.
  public static boolean isDirectoryOpenSupported() {
    return isSupported() || Holder.xdgOpenPresent;
  }

  public static @ActionText @NotNull String getActionName() {
    return getActionName(null);
  }

  public static @ActionText @NotNull String getActionName(@Nullable String place) {
    var shortName = ActionPlaces.REVEAL_IN_POPUP.equals(place);
    return shortName ? getFileManagerName() : getActionName(false);
  }

  private static @ActionText String getActionName(boolean skipDetection) {
    return OS.CURRENT == OS.macOS ? ActionsBundle.message("action.RevealIn.name.mac") : ActionsBundle.message("action.RevealIn.name.other", getFileManagerName(skipDetection));
  }

  @Override
  public void applyTextOverride(@NotNull String place, @NotNull Presentation presentation) {
    if (ActionPlaces.REVEAL_IN_POPUP.equals(place)) {
      presentation.setText(getActionName(place));
    }
    else {
      super.applyTextOverride(place, presentation);
    }
  }

  public static @NotNull @ActionText String getFileManagerName() {
    return getFileManagerName(false);
  }

  public static @NotNull @ActionText String getFileManagerName(boolean skipDetection) {
    return OS.CURRENT == OS.Windows ? IdeBundle.message("action.explorer.text") :
           OS.CURRENT == OS.macOS ? IdeBundle.message("action.finder.text") :
           skipDetection ? IdeBundle.message("action.file.manager.text") :
           requireNonNullElseGet(Holder.fileManagerName, () -> IdeBundle.message("action.file.manager.text"));
  }

  public static @Nullable VirtualFile findLocalFile(@Nullable VirtualFile file) {
    if (file == null || file.isInLocalFileSystem()) {
      return file;
    }

    var fs = file.getFileSystem();
    if (fs instanceof ArchiveFileSystem arcFs && file.getParent() == null) {
      return arcFs.getLocalByEntry(file);
    }

    return null;
  }

  /// Please use [#openFile(Path)] instead.
  @ApiStatus.Obsolete
  @SuppressWarnings({"UnnecessaryFullyQualifiedName", "IO_FILE_USAGE"})
  public static void openFile(@NotNull java.io.File file) {
    openFile(file.toPath());
  }

  /// Opens a system file manager with the given file's parent directory loaded and the file highlighted in it
  /// (note that some platforms do not support the file highlighting).
  ///
  /// @see #isSupported()
  public static void openFile(@NotNull Path file) {
    var parent = canonicalize(file).getParent();
    if (parent != null) {
      doOpen(parent, file);
    }
    else {
      doOpen(file, null);
    }
  }

  /// Please use [#openDirectory(Path)] instead.
  @ApiStatus.Obsolete
  @SuppressWarnings({"UnnecessaryFullyQualifiedName", "IO_FILE_USAGE"})
  public static void openDirectory(@NotNull java.io.File directory) {
    doOpen(directory.toPath(), null);
  }

  /// Opens a system file manager with the given directory loaded in it.
  ///
  /// @see #isDirectoryOpenSupported()
  public static void openDirectory(@NotNull Path directory) {
    doOpen(directory, null);
  }

  private static void doOpen(@NotNull Path _dir, @Nullable Path _toSelect) {
    _dir = canonicalize(_dir).normalize();
    _toSelect = _toSelect != null ? canonicalize(_toSelect).normalize() : null;
    var dir = _dir.toString();
    var toSelect = _toSelect != null ? _toSelect.toString() : null;
    String fmApp;

    if (OS.CURRENT == OS.Windows) {
      openViaShellApi(dir, toSelect);
    }
    else if (OS.CURRENT == OS.macOS) {
      if (toSelect != null) {
        spawn("open", "-R", toSelect);
      }
      else {
        spawn("open", dir);
      }
    }
    else if ((fmApp = Holder.fileManagerApp) != null) {
      if (toSelect != null && fmApp.endsWith("dolphin")) {
        spawn(fmApp, "--select", toSelect);
      }
      else if (toSelect != null && fmApp.endsWith("dde-file-manager")) {
        spawn(fmApp, "--show-item", toSelect);
      }
      else {
        spawn(fmApp, toSelect != null ? toSelect : dir);
      }
    }
    else if (Holder.gdbusPresent) {
      var method = "org.freedesktop.FileManager1." + (toSelect != null ? "ShowItems" : "ShowFolders");
      var uri = (_toSelect != null ? _toSelect : _dir).toUri().toString();
      spawn(
        "gdbus", "call", "--session", "--dest", "org.freedesktop.FileManager1", "--object-path", "/org/freedesktop/FileManager1",
        "--method", method, "['" + uri + "']", ""
      );
    }
    else if (toSelect == null && Holder.xdgOpenPresent) {
      spawn("xdg-open", dir);
    }
    else {
      var message = IdeBundle.message("reveal.unsupported.message", requireNonNullElse(toSelect, dir));
      new Notification("System Messages", message, NotificationType.WARNING)
        .notify(null);
    }
  }

  private static void openViaShellApi(String dir, @Nullable String toSelect) {
    if (LOG.isDebugEnabled()) LOG.debug("shell open: dir=" + dir + " toSelect=" + toSelect);

    ProcessIOExecutorService.INSTANCE.execute(() -> {
      try {
        if (toSelect == null) {
          WindowsShellOperations.openDirectory(Path.of(dir));
        }
        else {
          WindowsShellOperations.selectFile(Path.of(toSelect));
        }
      }
      catch (Throwable failure) {
        LOG.warn("Shell32 open failed: " + dir + ", " + toSelect, failure);
        openViaExplorerCall(dir, toSelect);
      }
    });
  }

  private static Path canonicalize(Path path) {
    if (!PlatformNioHelper.isLocalPath(path)) {
      try {
        return path.toRealPath();
      }
      catch (IOException e) {
        LOG.info("Could not convert " + path + " to canonical path", e);
      }
    }
    return path.toAbsolutePath();
  }

  private static void openViaExplorerCall(String dir, @Nullable String toSelect) {
    spawn("explorer", toSelect != null ? "/select,\"" + toSelect + '"' : "/root,\"" + dir + '"');
  }

  private static void spawn(String... command) {
    if (LOG.isDebugEnabled()) LOG.debug(Arrays.toString(command));

    ProcessIOExecutorService.INSTANCE.execute(() -> {
      try {
        var process = new ProcessBuilder(command).start();
        new CapturingProcessHandler.Silent(process, null, command[0])
          .runProcess(10000, false)
          .checkSuccess(LOG);
      }
      catch (Exception e) {
        LOG.warn(e);
      }
    });
  }

  private static final class Holder {
    private static final @Nullable String fileManagerApp;
    private static final @Nullable @NlsSafe String fileManagerName;
    private static final boolean gdbusPresent;
    private static final boolean xdgOpenPresent;

    static {
      String fmApp = null, fmName = null;
      if (PathEnvironmentVariableUtil.isOnPath("xdg-mime")) {
        try (var reader = new ProcessBuilder("xdg-mime", "query", "default", "inode/directory").start().inputReader()) {
          var desktopEntryName = reader.readLine();
          if (desktopEntryName != null && desktopEntryName.endsWith(".desktop")) {
            var desktopFile = Stream.of(getXdgDataDirectories().split(":"))
              .map(dir -> Path.of(dir, "applications", desktopEntryName))
              .filter(Files::exists)
              .findFirst();
            if (desktopFile.isPresent()) {
              for (var line : Files.readAllLines(desktopFile.get())) {
                if (line.startsWith("Exec=") && fmApp == null) {
                  fmApp = getExecCommand(line.substring(5));
                }
                else if (line.startsWith("Name=") && fmName == null) {
                  fmName = line.substring(5);
                }
                if (fmApp != null && fmName != null) {
                  break;
                }
              }
            }
          }
        }
        catch (Exception e) {
          LOG.info(e);
        }
      }
      fileManagerApp = fmApp;
      fileManagerName = fmName;
      gdbusPresent = PathEnvironmentVariableUtil.isOnPath("gdbus");
      xdgOpenPresent = PathEnvironmentVariableUtil.isOnPath("xdg-open");
    }

    private static String getXdgDataDirectories() {
      return requireNonNullElse(System.getenv("XDG_DATA_HOME"), SystemProperties.getUserHome() + "/.local/share") + ':' +
             requireNonNullElse(System.getenv("XDG_DATA_DIRS"), "/usr/local/share:/usr/share");
    }

    private static String getExecCommand(String value) {
      if (value.startsWith("\"")) {
        int p = value.lastIndexOf('\"');
        if (p > 1) {
          return value.substring(1, p);
        }
      }
      return value.split(" ")[0];
    }
  }
}
