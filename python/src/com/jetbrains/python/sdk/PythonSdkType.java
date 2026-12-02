// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationListener;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.AdditionalDataConfigurable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkAdditionalData;
import com.intellij.openapi.projectRoots.SdkModel;
import com.intellij.openapi.projectRoots.SdkModificator;
import com.intellij.openapi.projectRoots.SdkType;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.platform.eel.provider.EelPathDescriptorKt;
import com.intellij.platform.eel.provider.EelProviderProjectUtilKt;
import com.intellij.platform.eel.provider.LocalEelDescriptor;
import com.intellij.platform.ide.progress.ModalTaskOwner;
import com.intellij.platform.ide.progress.TaskCancellation;
import com.intellij.python.sdk.backend.PyInterpreterLibraryFlowKt;
import com.intellij.python.sdk.backend.PythonBinaryExtKt;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.python.sdk.backend.PythonInterpreterProbe;
import com.intellij.remote.ExceptionFix;
import com.intellij.remote.RemoteSdkException;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.PlatformUtils;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.parser.icons.PythonParserIcons;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor;
import com.jetbrains.python.sdk.impl.SdkInternalUtilKt;
import com.jetbrains.python.sdk.legacy.PythonSdkUtil;
import com.jetbrains.python.target.PyInterpreterVersionUtil;
import com.jetbrains.python.target.PyTargetAwareAdditionalData;
import com.jetbrains.python.venvReader.VirtualEnvReaderKt;
import kotlin.coroutines.Continuation;
import one.util.streamex.StreamEx;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.Icon;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.function.Supplier;

import static com.intellij.platform.ide.progress.TasksKt.runWithModalProgressBlocking;
import static com.jetbrains.python.statistics.PythonSDKUpdaterIdsHolder.REFRESH_SKELETONS_FOR_REMOTE_INTERPRETER_FAILED;

/**
 * Class should be final and singleton since some code checks its instance by ref.
 */
public final class PythonSdkType extends SdkType {

  private static final Logger LOG = Logger.getInstance(PythonSdkType.class);



  public static PythonSdkType getInstance() {
    return findInstance(PythonSdkType.class);
  }

  private PythonSdkType() {
    super(PyNames.PYTHON_SDK_ID_NAME); //don't change this call as the string used for comparison
  }

  @Override
  public Icon getIcon() {
    return PythonParserIcons.PythonFile;
  }

  @Override
  public @NotNull String getHelpTopic() {
    return "reference.project.structure.sdk.python";
  }

  @Override
  @ApiStatus.Internal
  public @Nullable String suggestHomePath(@NotNull Path path) {
    return getHomePaths(EelPathDescriptorKt.getEelDescriptor(path)).stream().findFirst().orElse(null);
  }

  @Override
  @ApiStatus.Internal
  public @Unmodifiable @NotNull Collection<String> suggestHomePaths(@Nullable Project project) {
    EelDescriptor eelDescriptor = null;
    if (project != null) {
      eelDescriptor = EelProviderProjectUtilKt.getEelDescriptor(project);
    }
    return getHomePaths(eelDescriptor);
  }

  /**
   * Gives no entries, so the platform SDK combo box shows no detected Python.
   * <p>
   * The platform creates a detected SDK with {@code ProjectSdksModel.addSdk}, which sets no {@link PythonSdkAdditionalData}.
   * {@link #showCustomCreateUI} creates a Python SDK instead.
   */
  @Override
  @ApiStatus.Internal
  public @Unmodifiable @NotNull Collection<SdkEntry> collectSdkEntries(@Nullable Project project) {
    return Collections.emptyList();
  }

  private static @NotNull Collection<@NotNull String> getHomePaths(@Nullable EelDescriptor eelDescriptor) {
    final String latest =
      StreamEx.of(SdkInternalUtilKt.getBasePythonsPaths(eelDescriptor != null ? eelDescriptor : LocalEelDescriptor.INSTANCE)).findFirst()
        .orElse(null);
    if (latest != null) {
      return Collections.singleton(latest);
    }
    return Collections.emptyList();
  }

  /**
   * This function doesn't support remote SDKs.
   *
   * @deprecated Use {@link PythonInterpreterExtKt#getPythonInfo(PythonInterpreter)}
   */
  @Override
  @Deprecated
  @RequiresBackgroundThread(generateAssertion = false) //No warning yet as there are usages: to be fixed
  public boolean isValidSdkHome(final @NotNull String localPath) {
    try {
      return isLocalPathValid(Paths.get(localPath));
    }
    catch (InvalidPathException e) {
      return false;
    }
  }

  @RequiresBackgroundThread(generateAssertion = false) //No warning yet as there are usages: to be fixed
  @ApiStatus.Internal
  private static boolean isLocalPathValid(@NotNull Path path) {
    return PythonSdkFlavor.getFlavor(path.toString()) != null;
  }

  @ApiStatus.Internal
  @Override
  @RequiresBackgroundThread
  public @NotNull String adjustSelectedSdkHome(@NotNull String homePath) {
    try {
      Path pythonPath = VirtualEnvReaderKt.VirtualEnvReader().findPythonInPythonRoot(Path.of(homePath));
      return pythonPath != null ? pythonPath.toString() : homePath;
    }
    catch (InvalidPathException e) {
      return homePath;
    }
  }

  @Override
  public @NotNull FileChooserDescriptor getHomeChooserDescriptor() {
    final var descriptor = new FileChooserDescriptor(true, true, false, false, false, false) {
      @Override
      public void validateSelectedFiles(VirtualFile @NotNull [] files) throws PySelectInterpreterException {
        if (files.length != 0) {
          VirtualFile file = files[0];

          record ValidationResult(boolean isValid, boolean isDirectory) {
          }

          Supplier<ValidationResult> validation = () -> {
            try {
              Path adjustedPath = Path.of(adjustSelectedSdkHome(file.getPath()));
              // A flavor accepts any executable path, and a directory is one. So a directory is valid only when it holds
              // a Python binary, which the adjusted path then names.
              boolean isValid = !Files.isDirectory(adjustedPath) && isSelectedPathValid(adjustedPath);
              return new ValidationResult(isValid, file.isDirectory());
            }
            catch (InvalidPathException e) {
              return new ValidationResult(false, false);
            }
          };
          // The validation reads the file system. A chooser can call it on the EDT or on a background thread.
          ValidationResult result = ApplicationManager.getApplication().isDispatchThread()
                                    ? runWithModalProgressBlocking(
                                      ModalTaskOwner.guess(), PyBundle.message("modal.progress.title.path.validation"),
                                      TaskCancellation.cancellable(), (scope, continuation) -> validation.get())
                                    : validation.get();

          if (!result.isValid()) {
            String message = result.isDirectory()
                             ? PyBundle.message("python.sdk.error.invalid.venv.selected", file.getName())
                             : PyBundle.message("python.sdk.error.invalid.interpreter.selected", file.getName());
            throw new PySelectInterpreterException(message);
          }
        }
      }

      @Override
      public boolean isFileSelectable(@Nullable VirtualFile file) {
        // A regular file may be a Python binary or a wrapper script (e.g. a .bat/.sh launching Python, PY-89236), and a
        // directory may hold a Python binary (PY-86247). So every file and directory is selectable, and
        // validateSelectedFiles() rejects an invalid one with a message.
        return file != null;
      }
    }
      .withTitle(PyBundle.message("sdk.select.path"))
      .withShowHiddenFiles(SystemInfo.isUnix)
      .withValidationErrorFilter(e -> e instanceof PySelectInterpreterException);

    // XXX: Workaround for PY-21787 and PY-43507 since the native macOS dialog always follows symlinks
    if (SystemInfo.isMac) {
      descriptor.setForcedToUseIdeaFileChooser(true);
    }

    return descriptor;
  }

  /**
   * Checks the files of {@code path} through the file system of its eel. So a UNC path of an eel, such as WSL or a dev
   * container ({@code \\devcontainer.ij\...}), gets the same check as a local path. Only a path with a scheme is rejected.
   */
  @RequiresBackgroundThread(generateAssertion = false)
  private static boolean isSelectedPathValid(@NotNull Path path) {
    return !isPreTargetSdkHomePath(path.toString()) && PythonSdkFlavor.tryDetectFlavorByLocalPath(path) != null;
  }

  /**
   * The SDK of a module or a project is never a Python SDK, so the SDK UI of the platform does not offer to add one, and
   * it does not list the detected ones. A module names its interpreter by its interpreter library entry, see
   * {@link PyInterpreterLibraryFlowKt#isInterpreterLibraryFlowEnabled()}. The interpreter UI of Python adds an interpreter.
   */
  @Override
  public boolean allowCreationByUser() {
    return false;
  }

  /**
   * Alters PATH so that a virtualenv is activated, if present.
   *
   * @param environment the environment to patch
   * @param sdk         SDK we're using
   */
  public static void patchEnvironmentVariablesForVirtualenv(@NotNull Map<String, String> environment,
                                                            @NotNull Sdk sdk) {
    applyActivationEnvironment(environment, SdkExtKt.activationEnvironmentBlocking(sdk).getSuccessOrNull());
  }

  /**
   * Merges an activation environment that the caller already read into {@code environment}.
   * <p>
   * Use this method when the caller runs on the EDT and cannot call {@code SdkExtKt.activationEnvironmentBlocking},
   * which needs a background thread.
   *
   * @param environment the environment to patch
   * @param virtualEnv  the activation environment, or {@code null} when the read failed
   */
  @ApiStatus.Internal
  public static void applyActivationEnvironment(@NotNull Map<String, String> environment,
                                                @Nullable Map<String, String> virtualEnv) {
    if (virtualEnv != null && !virtualEnv.isEmpty()) {
      for (Map.Entry<String, String> entry : virtualEnv.entrySet()) {
        final String key = entry.getKey();
        final String value = entry.getValue();

        if (environment.containsKey(key)) {
          if (key.equalsIgnoreCase("PATH")) {
            PythonEnvUtil.addToPathEnvVar(environment.get(key), value, false);
          }
        }
        else {
          environment.put(key, value);
        }
      }
    }
  }

  @Override
  public @NotNull String suggestSdkName(final @Nullable String currentSdkName, final @NotNull String sdkHome) {
    if (isPreTargetSdkHomePath(sdkHome)) {
      return sdkHome;
    }
    Path pythonBinary;
    try {
      pythonBinary = Path.of(sdkHome);
    }
    catch (InvalidPathException e) {
      LOG.warn("Invalid SDK home path: " + sdkHome, e);
      return sdkHome;
    }
    var pythonEnvironment = PythonBinaryExtKt.detectPythonEnvironment(pythonBinary).getSuccessOrNull();
    if (pythonEnvironment == null) {
      return FileUtil.getLocationRelativeToUserHome(pythonBinary.toAbsolutePath().toString(), false);
    }
    var home = pythonEnvironment.getPythonHomePath();
    var path = home != null ? home : pythonBinary;
    return FileUtil.getLocationRelativeToUserHome(path.toAbsolutePath().toString(), false);
  }

  @Override
  public @Nullable AdditionalDataConfigurable createAdditionalDataConfigurable(final @NotNull SdkModel sdkModel,
                                                                               final @NotNull SdkModificator sdkModificator) {
    return null;
  }

  @Override
  public void saveAdditionalData(final @NotNull SdkAdditionalData additionalData, final @NotNull Element additional) {
    if (additionalData instanceof PythonSdkAdditionalData) {
      ((PythonSdkAdditionalData)additionalData).save(additional);
    }
  }

  @Override
  public SdkAdditionalData loadAdditionalData(final @NotNull Sdk currentSdk, final @NotNull Element additional) {
    String homePath = currentSdk.getHomePath();

    if (homePath != null) {

      var targetAdditionalData = PyTargetAwareAdditionalData.loadTargetAwareData(currentSdk, additional);
      if (targetAdditionalData != null) {
        return targetAdditionalData;
      }
      else if (isPreTargetSdkHomePath(homePath)) {
        throw new AssertionError("Pretarget SDK:" + homePath  + ", please drop it from `jdk.table.xml`");
      }
    }

    var additionalData = PySdkProvider.EP_NAME.getExtensionList().stream()
      .map(ext -> ext.loadAdditionalDataForSdk(additional))
      .filter(data -> data != null)
      .findFirst()
      .orElseGet(() -> PythonSdkAdditionalData.loadFromElement(additional));

    return additionalData;
  }

  /**
   * Returns whether provided Python interpreter path corresponds to custom
   * Python SDK.
   *
   * @param homePath SDK home path
   * @return whether provided Python interpreter path corresponds to custom Python SDK
   */
  @Contract(pure = true)
  @VisibleForTesting
  @ApiStatus.Internal
  public static boolean isCustomPythonSdkHomePath(@NotNull String homePath) {
    return CustomSdkHomePattern.isCustomPythonSdkHomePath(homePath);
  }

  /**
   * Returns whether {@code homePath} belongs to an SDK from before the targets API (`docker://...`, `sftp://...`), which is not supported.
   */
  private static boolean isPreTargetSdkHomePath(@NotNull String homePath) {
    return CustomSdkHomePattern.isSchemePythonSdkHomePath(homePath);
  }

  @Override
  public @NotNull @NonNls String getPresentableName() {
    return "Python SDK";
  }

  @Override
  public @NotNull String sdkPath(@NotNull VirtualFile homePath) {
    String path = super.sdkPath(homePath);
    PythonSdkFlavor flavor = PythonSdkFlavor.getFlavor(path);
    if (flavor != null) {
      VirtualFile sdkPath = flavor.getSdkPath(homePath);
      if (sdkPath != null) {
        return FileUtil.toSystemDependentName(sdkPath.getPath());
      }
    }
    return FileUtil.toSystemDependentName(path);
  }

  /**
   * Sets up a legacy SDK for the platform, which gives no project: it writes the version and the class roots straight
   * into the SDK, see {@link PythonInterpreterProbe#probeLegacySdkBlocking}. It does nothing in the interpreter library
   * flow. The code of this plugin sets up an interpreter through its project instead, see {@code PythonInterpreterFactsReader}.
   */
  @Override
  public void setupSdkPaths(@NotNull Sdk sdk) {
    if (PlatformUtils.isFleetBackend()) return;
    if (!updateLegacySdkPaths(sdk)) {
      ApplicationManager.getApplication().invokeLater(
        () -> Messages.showErrorDialog(PyBundle.message("python.sdk.cannot.setup.sdk", sdk.getName()), PyBundle.message("python.sdk.invalid.python.sdk"))
      );
    }
  }

  /**
   * Reads the version and the local {@code sys.path} of {@code sdk} and writes them straight into it. It shows a modal
   * progress on the EDT, as the interpreter settings do.
   *
   * @return false if the version or the paths could not be read.
   */
  private static boolean updateLegacySdkPaths(@NotNull Sdk sdk) {
    if (PyInterpreterLibraryFlowKt.isInterpreterLibraryFlowEnabled()) return true;
    final ThrowableComputable<Boolean, InvalidSdkException> update = () -> {
      final var error = PythonInterpreterProbe.probeLegacySdkBlocking(sdk).getErrorOrNull();
      if (error != null) {
        throw new InvalidSdkException(PyBundle.message("python.sdk.cannot.evaluate.sdk.version.error.message") + ": " + error.getMessage());
      }
      return true;
    };
    try {
      if (ApplicationManager.getApplication().isDispatchThread()) {
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(update, PyBundle.message("sdk.gen.updating.interpreter"), false, null);
      }
      return update.compute();
    }
    catch (InvalidSdkException e) {
      LOG.warn("Error while evaluating path and version: ", e);
      return false;
    }
  }

  @Override
  public boolean setupSdkPaths(@NotNull Sdk sdk, @NotNull SdkModel sdkModel) {
    return true;  // run setupSdkPaths only once (from PythonSdkDetailsStep). Skip this from showCustomCreateUI
  }

  @ApiStatus.Internal
  public static void notifyRemoteSdkSkeletonsFail(final InvalidSdkException e, final @Nullable Runnable restartAction) {
    NotificationListener notificationListener;
    String notificationMessage;
    if (ExceptionUtil.causedBy(e, ExceptionFix.class)) {
      final ExceptionFix fix = ExceptionUtil.findCause(e, ExceptionFix.class);
      notificationListener =
        (notification, event) -> {
          fix.apply();
          if (restartAction != null) {
            restartAction.run();
          }
        };
      notificationMessage = fix.getNotificationMessage(e.getMessage());
    }
    else {
      notificationListener = null;
      notificationMessage = e.getMessage();
    }

    Notification notification =
      new Notification("Python SDK Updater", PyBundle.message("sdk.gen.failed.notification.title"), notificationMessage,
                       NotificationType.WARNING).setDisplayId(REFRESH_SKELETONS_FOR_REMOTE_INTERPRETER_FAILED);
    if (notificationListener != null) notification.setListener(notificationListener);
    notification.notify(null);
  }

  @ApiStatus.Internal
  public static @NotNull VirtualFile getSdkRootVirtualFile(@NotNull VirtualFile path) {
    String suffix = path.getExtension();
    if (suffix != null) {
      suffix = StringUtil.toLowerCase(suffix); // Why on earth empty suffix is null and not ""?
    }
    if (!path.isDirectory() && ("zip".equals(suffix) || "egg".equals(suffix))) {
      // a .zip / .egg file must have its root extracted first
      final VirtualFile jar = JarFileSystem.getInstance().getJarRootForLocalFile(path);
      if (jar != null) {
        return jar;
      }
    }
    return path;
  }

  /**
   * @deprecated use {@link PythonInterpreterExtKt#getPythonInfo(PythonInterpreter)}
   * or {@link com.intellij.python.community.execService.python.ApiKt#validatePythonAndGetInfo(Path, Continuation)}
   */
  @Deprecated(forRemoval = true)
  @Override
  public String getVersionString(@NotNull Sdk sdk) {
    SdkAdditionalData sdkAdditionalData = sdk.getSdkAdditionalData();
    if (sdkAdditionalData instanceof PyTargetAwareAdditionalData) {
      // TODO [targets] Cache version as for `PyRemoteSdkAdditionalDataBase`
      try {
        return PyInterpreterVersionUtil.getInterpreterVersionForJava((PyTargetAwareAdditionalData)sdkAdditionalData).toPythonVersion();
      }
      catch (RemoteSdkException e) {
        // Null, not a placeholder: an unreachable target says nothing about the interpreter on it, and the version
        // recorded for it is persisted. "undefined" was written to jdk.table.xml and outlived the outage that caused
        // it, leaving the interpreter with no readable version for good.
        LOG.info("Cannot read the version of " + sdk.getName(), e);
        return null;
      }
    }
    else {
      String homePath = sdk.getHomePath();
      return homePath == null ? null : getVersionString(homePath);
    }
  }

  /**
   * @deprecated use {@link PythonInterpreterExtKt#getPythonInfo(PythonInterpreter)}
   * or {@link com.intellij.python.community.execService.python.ApiKt#validatePythonAndGetInfo(Path, Continuation)}
   */
  @Deprecated(forRemoval = true)
  @Override
  public @Nullable String getVersionString(final @NotNull String sdkHome) {
    // Runs nothing: the interpreter updater records the version.
    return null;
  }

  @Override
  public boolean isRootTypeApplicable(final @NotNull OrderRootType type) {
    return type == OrderRootType.CLASSES;
  }

  /**
   * In the interpreter library flow, the SDK combos show a Python SDK as broken: a module names its interpreter by its
   * interpreter library entry, not by an SDK.
   */
  @Override
  public boolean sdkHasValidPath(@NotNull Sdk sdk) {
    if (PyInterpreterLibraryFlowKt.isInterpreterLibraryFlowEnabled()) {
      return false;
    }
    if (PythonSdkUtil.isRemote(sdk)) {
      return true;
    }
    VirtualFile homeDir = sdk.getHomeDirectory();
    return homeDir != null && homeDir.isValid();
  }

  @ApiStatus.Internal
  public static @NotNull String getSdkKey(@NotNull Sdk sdk) {
    return sdk.getName();
  }


  @Override
  public boolean isLocalSdk(@NotNull Sdk sdk) {
    return !PythonSdkUtil.isRemote(sdk);
  }

  /**
   * @deprecated use {@link PythonInterpreterExtKt#getPythonInfo(PythonInterpreter)}
   * or {@link com.intellij.python.community.execService.python.ApiKt#validatePythonAndGetInfo(Path, Continuation)}
   */
  @Deprecated(forRemoval = true)
  public static @NotNull LanguageLevel getLanguageLevelForSdk(@Nullable Sdk sdk) {
    if (sdk != null && PythonSdkUtil.isPythonSdk(sdk)) {
      final PythonSdkFlavor<?> flavor = PythonSdkFlavor.getFlavor(sdk);
      if (flavor != null) {
        return flavor.getLanguageLevel(sdk);
      }
      final String versionString = sdk.getVersionString();
      if (versionString != null) {
        return LanguageLevel.fromPythonVersion(versionString);
      }
    }
    return LanguageLevel.getDefault();
  }

  @Override
  public boolean allowWslSdkForLocalProject() {
    return true;
  }
}
