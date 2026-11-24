// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.tools.sdkTools;

import com.intellij.execution.ExecutionException;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterTestSupportKt;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkModificator;
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.jetbrains.python.sdk.InvalidSdkException;
import com.jetbrains.python.sdk.PythonSdkType;
import com.jetbrains.python.sdk.legacy.PythonSdkUtil;
import com.jetbrains.python.sdk.skeletons.PyTargetsSkeletonGeneratorKt;
import com.jetbrains.python.sdk.targetsFacade.PyTargetsIntrospectionFacade;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;

import java.nio.file.Path;

import static com.intellij.python.venv.VenvKt.createVenvAdditionalData;
import static com.intellij.python.sdk.backend.PythonInterpreterTestSupportKt.removeTestSdk;
import static com.intellij.python.sdk.backend.PythonInterpreterTestSupportKt.setPythonSdkForTests;


/**
 * Engine to create SDK for tests.
 * See {@link #createTempSdk(VirtualFile, SdkCreationType, Module)}
 *
 * @author Ilya.Kazakevich
 */
public final class PySdkTools {

  private static final Sdk[] NO_SDK = new Sdk[0];

  private PySdkTools() {

  }

  /**
   * Creates SDK by its path and associates it with module (if module provided)
   *
   * @param sdkHome         path to sdk
   * @param sdkCreationType SDK creation strategy (see {@link SdkCreationType} doc)
   * @return sdk
   */
  public static @NotNull Sdk createTempSdk(final @NotNull VirtualFile sdkHome,
                                           final @NotNull SdkCreationType sdkCreationType,
                                           final @Nullable Module module,
                                           @Nullable Disposable parentDisposable
  )
    throws InvalidSdkException {
    final Ref<Sdk> ref = Ref.create();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      // sdkHome guarantees SDK name uniqueness. SdkUtil can't do that since no current SDK are provided.
      var additionalData = module != null
                           ? createVenvAdditionalData(module).getSuccessOrNull()
                           : createVenvAdditionalData(sdkHome.toNioPath().getParent());
      final Sdk sdk = SdkConfigurationUtil.setupSdk(NO_SDK, sdkHome, PythonSdkType.getInstance(), additionalData, sdkHome.getPath());
      Assert.assertNotNull("Failed to create SDK on " + sdkHome, sdk);

      ref.set(sdk);
    });

    // The SDK is in no SDK table. With a module, the Python project of the module holds it as its interpreter, see
    // generateTempSkeletonsOrPackages, and it goes with the module's project or with parentDisposable.
    final Sdk sdk = ref.get();
    if (module != null) {
      setPythonSdkForTests(module, sdk);
      if (parentDisposable != null) {
        Disposer.register(parentDisposable, () -> removeTestSdk(module, sdk));
      }
    }
    if (sdkCreationType != SdkCreationType.EMPTY_SDK) {
      generateTempSkeletonsOrPackagesOffEdt(sdk, sdkCreationType == SdkCreationType.SDK_PACKAGES_AND_SKELETONS, module);
    }
    return sdk;
  }

  /**
   * Runs {@link #generateTempSkeletonsOrPackages} on a background thread, and reports a failed generation as an
   * {@link InvalidSdkException}. On the EDT, it waits under a modal progress, which keeps the EDT running for the commits
   * of the roots.
   */
  private static void generateTempSkeletonsOrPackagesOffEdt(@NotNull Sdk sdk, boolean addSkeletons, @Nullable Module module)
    throws InvalidSdkException {
    final ThrowableComputable<Void, InvalidSdkException> generation = () -> {
      try {
        generateTempSkeletonsOrPackages(sdk, addSkeletons, module);
      }
      catch (ExecutionException e) {
        throw new InvalidSdkException("Can't generate skeleton packages", e);
      }
      return null;
    };
    if (ApplicationManager.getApplication().isDispatchThread()) {
      ProgressManager.getInstance().runProcessWithProgressSynchronously(generation, "", false, module != null ? module.getProject() : null);
    }
    else {
      generation.compute();
    }
  }

  /**
   * Adds installed eggs to SDK and generates skeletons (optionally).
   *
   * @param sdk          sdk to process
   * @param addSkeletons add skeletons or only packages
   * @param module       module whose project reads the interpreter paths (if provided)
   * @throws InvalidSdkException bas sdk
   */
  @RequiresBackgroundThread(generateAssertion = false)
  static void generateTempSkeletonsOrPackages(final @NotNull Sdk sdk,
                                              final boolean addSkeletons,
                                              final @Nullable Module module)
    throws InvalidSdkException, ExecutionException {
    Project project = null;

    if (module != null) {
      project = module.getProject();
    }
    if (project == null) {
      project = ProjectManager.getInstance().getDefaultProject();
    }


    final SdkModificator modificator = sdk.getSdkModificator();

    final PythonInterpreter interpreter = PythonInterpreterTestSupportKt.buildInterpreterOrThrowForTests(sdk, project);
    for (final String path : PyTargetsIntrospectionFacade.create(interpreter).getInterpreterPaths()) {
      addTestSdkRoot(modificator, path);
    }
    if (!addSkeletons) {
      commitChangesObeyWriteAction(modificator);
      return;
    }

    final String skeletonsPath = PythonSdkUtil.getSkeletonsPath(PathManager.getSystemPath(), sdk.getHomePath());
    addTestSdkRoot(modificator, skeletonsPath);

    commitChangesObeyWriteAction(modificator);

    PyTargetsSkeletonGeneratorKt.skeletonRefresherOf(interpreter, Path.of(skeletonsPath), null, null).regenerateSkeletons();
  }

  /**
   * {@link SdkModificator#commitChanges()} is marked with {@link com.intellij.util.concurrency.annotations.RequiresWriteLock} and can't be called without it
   */
  private static void commitChangesObeyWriteAction(@NotNull SdkModificator modificator) {
    var app = ApplicationManager.getApplication();
    app.invokeAndWait(() -> {
      if (app.isWriteAccessAllowed()) {
        modificator.commitChanges();
      }
      else {
        WriteAction.run(() -> {
          modificator.commitChanges();
        });
      }
    });
  }

  public static void addTestSdkRoot(@NotNull SdkModificator sdkModificator, @NotNull String path) {
    final VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(path);
    if (file != null) {
      sdkModificator.addRoot(PythonSdkType.getSdkRootVirtualFile(file), OrderRootType.CLASSES);
    }
  }
}
