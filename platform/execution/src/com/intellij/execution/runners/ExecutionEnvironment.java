// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.runners;

import com.intellij.execution.DefaultExecutionTarget;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionTarget;
import com.intellij.execution.Executor;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.ConfigurationPerRunnerSettings;
import com.intellij.execution.configurations.ModuleBasedConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.RunnerSettings;
import com.intellij.execution.target.TargetEnvironment;
import com.intellij.execution.target.TargetEnvironmentAwareRunProfile;
import com.intellij.execution.target.TargetEnvironmentAwareRunProfileState;
import com.intellij.execution.target.TargetEnvironmentConfigurations;
import com.intellij.execution.target.TargetEnvironmentRequest;
import com.intellij.execution.target.TargetProgressIndicator;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.ide.ui.IdeUiService;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.CustomizedDataContext;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DataKey;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Aggregates all the settings, information, target, and program runner required to execute a process.
 *
 * @see <a href="https://plugins.jetbrains.com/docs/intellij/execution.html">Execution (IntelliJ Platform Docs)</a>
 */
public final class ExecutionEnvironment extends UserDataHolderBase implements Disposable {
  private static final Key<Boolean> AUTO_TRIGGERED = Key.create("AUTO_TRIGGERED");

  private static final Logger LOG = Logger.getInstance(ExecutionEnvironment.class);

  private static final AtomicLong myIdHolder = new AtomicLong(1L);

  /** The keys that the data context keeps after the start, see {@link #releaseDataContext()}. */
  private static final List<DataKey<?>> RERUN_DATA_KEYS = List.of(
    CommonDataKeys.PROJECT, PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY, PlatformCoreDataKeys.MODULE, CommonDataKeys.VIRTUAL_FILE);

  private final @NotNull Project myProject;

  private final @NotNull RunProfile myRunProfile;
  private final @NotNull Executor myExecutor;

  private final @NotNull ExecutionTarget myTarget;
  private TargetEnvironmentRequest myTargetEnvironmentRequest;
  private volatile TargetEnvironment myPrepareRemoteEnvironment;

  private @Nullable RunnerSettings myRunnerSettings;
  private @Nullable ConfigurationPerRunnerSettings myConfigurationSettings;
  private final @Nullable RunnerAndConfigurationSettings myRunnerAndConfigurationSettings;
  private @Nullable RunContentDescriptor myContentToReuse;
  private final ProgramRunner<?> myRunner;
  private long myExecutionId = 0;
  private volatile @Nullable DataContext myDataContext;
  private volatile @Nullable DataContext myRerunDataContext;
  private @Nullable String myModulePath;

  private @Nullable ProgramRunner.Callback callback;
  private boolean isHeadless = false;

  /**
   * {@code true} means that a special `Current File` item was selected in the Run Configurations combo box,
   * so the run configuration was auto-created for the file, which was opened in the editor. (See IJP-1167)
   */
  private boolean myRunningCurrentFile;

  @TestOnly
  public ExecutionEnvironment() {
    myProject = null;
    myContentToReuse = null;
    myRunnerAndConfigurationSettings = null;
    myExecutor = null;
    myRunner = null;
    myRunProfile = null;
    myTarget = null;
  }

  public ExecutionEnvironment(@NotNull Executor executor,
                              @NotNull ProgramRunner runner,
                              @NotNull RunnerAndConfigurationSettings settings,
                              @NotNull Project project) {
    this(settings.getConfiguration(),
         executor,
         DefaultExecutionTarget.INSTANCE,
         project,
         settings.getRunnerSettings(runner),
         settings.getConfigurationSettings(runner),
         null,
         settings,
         runner, null);
  }

  ExecutionEnvironment(@NotNull RunProfile runProfile,
                       @NotNull Executor executor,
                       @NotNull ExecutionTarget target,
                       @NotNull Project project,
                       @Nullable RunnerSettings runnerSettings,
                       @Nullable ConfigurationPerRunnerSettings configurationSettings,
                       @Nullable RunContentDescriptor contentToReuse,
                       @Nullable RunnerAndConfigurationSettings settings,
                       @NotNull ProgramRunner<?> runner,
                       @Nullable ProgramRunner.Callback callback) {
    myExecutor = executor;
    myTarget = target;
    myRunProfile = runProfile;
    myRunnerSettings = runnerSettings;
    myConfigurationSettings = configurationSettings;
    myProject = project;
    setContentToReuse(contentToReuse);
    myRunnerAndConfigurationSettings = settings;

    myRunner = runner;
    this.callback = callback;
  }

  public @NotNull TargetEnvironmentRequest getTargetEnvironmentRequest() {
    if (myTargetEnvironmentRequest != null) {
      return myTargetEnvironmentRequest;
    }
    return myTargetEnvironmentRequest = createTargetEnvironmentRequest();
  }

  private @NotNull TargetEnvironmentRequest createTargetEnvironmentRequest() {
    return TargetEnvironmentConfigurations.createEnvironmentRequest(myRunProfile, myProject);
  }

  @ApiStatus.Experimental
  public @NotNull TargetEnvironment getPreparedTargetEnvironment(@NotNull RunProfileState runProfileState,
                                                                 @NotNull TargetProgressIndicator targetProgressIndicator)
    throws ExecutionException {
    if (myPrepareRemoteEnvironment != null) {
      // In a correct implementation that uses the new API this condition is always true.
      return myPrepareRemoteEnvironment;
    }
    // Warning: this method executes in EDT!
    return prepareTargetEnvironment(runProfileState, targetProgressIndicator);
  }

  @ApiStatus.Experimental
  public @NotNull TargetEnvironment prepareTargetEnvironment(@NotNull RunProfileState runProfileState,
                                                             @NotNull TargetProgressIndicator targetProgressIndicator)
    throws ExecutionException {
    TargetEnvironmentRequest request = null;
    if (runProfileState instanceof TargetEnvironmentAwareRunProfileState &&
        myRunProfile instanceof TargetEnvironmentAwareRunProfile &&
        TargetEnvironmentConfigurations.getEffectiveTargetName((TargetEnvironmentAwareRunProfile)myRunProfile, myProject) == null) {
      request = ((TargetEnvironmentAwareRunProfileState)runProfileState).createCustomTargetEnvironmentRequest();
    }
    if (request == null) {
      request = getTargetEnvironmentRequest();
    }
    if (runProfileState instanceof TargetEnvironmentAwareRunProfileState) {
      ((TargetEnvironmentAwareRunProfileState)runProfileState)
        .prepareTargetEnvironmentRequest(request, targetProgressIndicator);
    }
    myPrepareRemoteEnvironment = request.prepareEnvironment(targetProgressIndicator);
    if (runProfileState instanceof TargetEnvironmentAwareRunProfileState) {
      ((TargetEnvironmentAwareRunProfileState)runProfileState)
        .handleCreatedTargetEnvironment(myPrepareRemoteEnvironment, targetProgressIndicator);
    }
    return myPrepareRemoteEnvironment;
  }

  @ApiStatus.Internal
  public void setCallback(@Nullable ProgramRunner.Callback callback) {
    this.callback = callback;
  }

  public @Nullable ProgramRunner.Callback getCallback() {
    return callback;
  }

  @Override
  public void dispose() {
    myContentToReuse = null;
    synchronized (this) {
      myDataContext = null;
      myRerunDataContext = null;
    }
  }

  public @NotNull Project getProject() {
    return myProject;
  }

  public @NotNull ExecutionTarget getExecutionTarget() {
    return myTarget;
  }

  public @NotNull RunProfile getRunProfile() {
    return myRunProfile;
  }

  public @Nullable RunnerAndConfigurationSettings getRunnerAndConfigurationSettings() {
    return myRunnerAndConfigurationSettings;
  }

  public @Nullable RunContentDescriptor getContentToReuse() {
    return myContentToReuse;
  }

  public void setContentToReuse(@Nullable RunContentDescriptor contentToReuse) {
    myContentToReuse = contentToReuse;

    if (contentToReuse != null) {
      Disposer.register(contentToReuse, this);
    }
  }

  public @NotNull ProgramRunner<?> getRunner() {
    return myRunner;
  }

  public @Nullable RunnerSettings getRunnerSettings() {
    return myRunnerSettings;
  }

  public @Nullable ConfigurationPerRunnerSettings getConfigurationSettings() {
    return myConfigurationSettings;
  }

  public @Nullable RunProfileState getState() throws ExecutionException {
    return myRunProfile.getState(myExecutor, this);
  }

  public long assignNewExecutionId() {
    myExecutionId = myIdHolder.incrementAndGet();
    return myExecutionId;
  }

  public void setExecutionId(long executionId) {
    myExecutionId = executionId;
  }

  /**
   * By default, a new unique execution ID is assigned to each new {@link ExecutionEnvironment} (see {@link #assignNewExecutionId}).
   * Can be set manually to create a batch of {@link ExecutionEnvironment} that are semantically a "single launch".
   * {@link RunContentDescriptor}s will not reuse each other tabs if they have the same execution ID.
   *
   * @return An id that will be propagated to resulting {@link RunContentDescriptor}.
   */
  public long getExecutionId() {
    return myExecutionId;
  }

  public @NotNull Executor getExecutor() {
    return myExecutor;
  }

  @Override
  public String toString() {
    if (myRunnerAndConfigurationSettings != null) {
      return myRunnerAndConfigurationSettings.getName();
    }
    return myRunProfile.getName();
  }

  @ApiStatus.Experimental
  public boolean isHeadless() {
    return isHeadless;
  }

  @ApiStatus.Experimental
  public void setHeadless() {
    isHeadless = true;
  }

  @ApiStatus.Internal
  public void setDataContext(@NotNull DataContext dataContext) {
    DataContext asyncContext = IdeUiService.getInstance().createAsyncDataContext(dataContext);
    Project contextProject = CommonDataKeys.PROJECT.getData(asyncContext);
    DataContext startContext = CustomizedDataContext.withSnapshot(asyncContext, sink -> {
      // the context can come from another project of the same frame, and a before-launch task reads the project from the context
      if (contextProject != null && contextProject != myProject) {
        sink.set(CommonDataKeys.PROJECT, myProject);
        // a directory that the context holds wins over the data rule, so the project alone is not enough
        @SuppressWarnings("deprecation") VirtualFile projectDirectory = myProject.getBaseDir();
        if (projectDirectory != null) {
          sink.set(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY, projectDirectory);
        }
        else {
          sink.setNull(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY);
        }
      }
      Module module = null;
      if (myRunnerAndConfigurationSettings != null &&
          myRunnerAndConfigurationSettings.getConfiguration() instanceof ModuleBasedConfiguration<?, ?> configuration) {
        module = configuration.getConfigurationModule().getModule();
      }
      if (module != null) {
        sink.set(PlatformCoreDataKeys.MODULE, module);
      }
      else {
        sink.setNull(PlatformCoreDataKeys.MODULE);
      }
    });
    synchronized (this) {
      myDataContext = startContext;
    }
  }

  /**
   * Returns the data context of the start.
   * After the start, the context holds only the project, the project directory, the module and the file.
   *
   * @see #releaseDataContext()
   */
  public @Nullable DataContext getDataContext() {
    return myDataContext;
  }

  /**
   * Replaces the data context with a copy that holds only the values of {@link #RERUN_DATA_KEYS}.
   * The execution manager calls this method when the start ends.
   * The copy holds no UI component, editor or file editor, so the run content does not retain them.
   * A rerun of this environment gets the copy.
   * The method reads the values in a background read action, because a data rule can supply a value.
   * The read action ends with the project.
   * When the copy fails, the context keeps only the project.
   *
   * @return the promise that resolves when the environment no longer holds the start context
   */
  @ApiStatus.Internal
  public @NotNull Promise<?> releaseDataContext() {
    DataContext context = myDataContext;
    if (context == null || context == myRerunDataContext) {
      return Promises.resolvedPromise();
    }
    AsyncPromise<Void> released = new AsyncPromise<>();
    ReadAction.nonBlocking(() -> createRerunDataContext(context))
      .expireWith(myProject)
      .submit(AppExecutorUtil.getAppExecutorService())
      .onSuccess(rerunContext -> {
        replaceDataContext(context, rerunContext);
        released.setResult(null);
      })
      .onError(e -> {
        // the start context holds the UI of the start, so a failed copy must not keep it
        if (!(e instanceof CancellationException)) {
          LOG.warn("Cannot copy the data context of " + this, e);
        }
        replaceDataContext(context, createFallbackDataContext());
        released.setResult(null);
      });
    return released;
  }

  private synchronized void replaceDataContext(@NotNull DataContext startContext, @NotNull DataContext rerunContext) {
    // a new start can set a new context, and the disposal clears the context
    if (myDataContext == startContext) {
      myDataContext = rerunContext;
      myRerunDataContext = rerunContext;
    }
  }

  /** The context after a failed copy: only the project, and nothing once the project is disposed. */
  private @NotNull DataContext createFallbackDataContext() {
    if (myProject.isDisposed()) {
      return DataContext.EMPTY_CONTEXT;
    }
    return CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT, sink -> sink.set(CommonDataKeys.PROJECT, myProject));
  }

  private static @NotNull DataContext createRerunDataContext(@NotNull DataContext context) {
    return CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT, sink -> {
      for (DataKey<?> key : RERUN_DATA_KEYS) {
        copyData(sink, key, context);
      }
    });
  }

  private static <T> void copyData(@NotNull DataSink sink, @NotNull DataKey<T> key, @NotNull DataContext context) {
    T value = key.getData(context);
    if (value != null) {
      sink.set(key, value);
    }
    else {
      sink.setNull(key);
    }
  }


  void setModulePath(@NotNull String modulePath) {
    this.myModulePath = modulePath;
  }

  public @Nullable String getModulePath() {
    return myModulePath;
  }

  /**
   * @return A valid executionId that was not previously assigned to any {@link ExecutionEnvironment}.
   */
  public static long getNextUnusedExecutionId() {
    return myIdHolder.incrementAndGet();
  }

  public boolean isRunningCurrentFile() {
    return myRunningCurrentFile;
  }

  public void setRunningCurrentFile(boolean runningCurrentFile) {
    myRunningCurrentFile = runningCurrentFile;
  }

  /// Indicates that the run was triggered automatically (e.g., by Auto Test).
  public boolean isAutoTriggered() {
    return Boolean.TRUE.equals(getCopyableUserData(AUTO_TRIGGERED));
  }

  /// Set whether the run was triggered automatically (e.g., by Auto Test).
  public void setAutoTriggered(boolean autoTriggered) {
    putCopyableUserData(AUTO_TRIGGERED, autoTriggered);
  }
}
