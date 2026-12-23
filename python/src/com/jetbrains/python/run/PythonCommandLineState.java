// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run;

import com.google.common.annotations.VisibleForTesting;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.python.sdk.backend.PythonInterpreterDetails;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import com.google.common.collect.Streams;
import com.intellij.execution.DefaultExecutionResult;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.CommandLineState;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.GeneralCommandLine.ParentEnvironmentType;
import com.intellij.execution.configurations.ParametersList;
import com.intellij.execution.configurations.PtyCommandLine;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.TextConsoleBuilder;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.filters.UrlFilter;
import com.intellij.execution.impl.ProcessStreamsSynchronizer;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessTerminatedListener;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.execution.target.RunConfigurationTargetEnvironmentAdjuster;
import com.intellij.execution.target.TargetEnvironment;
import com.intellij.execution.target.TargetEnvironmentRequest;
import com.intellij.execution.target.TargetProgressIndicator;
import com.intellij.execution.target.TargetedCommandLine;
import com.intellij.execution.target.local.LocalTargetEnvironment;
import com.intellij.execution.target.value.TargetEnvironmentFunctions;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkAdditionalData;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.remote.ProcessControlWithMappings;
import com.intellij.remote.TargetAwarePathMappingProvider;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.PathMappingSettings;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.execution.ParametersListUtil;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.PyInternalExecApi;
import com.jetbrains.python.console.PyDebugConsoleBuilder;
import com.jetbrains.python.debugger.PyDebuggerOptionsProvider;
import com.jetbrains.python.debugger.PyEelSdkKt;
import com.jetbrains.python.debugger.PyTargetPathMapper;
import com.jetbrains.python.packaging.PyExecutionException;
import com.jetbrains.python.project.PyProject;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.pyproject.model.evolution.PyRunConfigurationInterpreter;
import com.intellij.python.sdk.backend.evolution.EvoPyProject;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.jetbrains.python.remote.PyRemotePathMapper;
import com.jetbrains.python.run.features.PyRunToolParameters;
import com.jetbrains.python.run.target.HelpersAwareTargetEnvironmentRequest;
import com.jetbrains.python.run.target.PySdkTargetPaths;
import com.jetbrains.python.run.target.PythonCommandLineTargetEnvironmentProvider;
import com.jetbrains.python.sdk.PythonEnvUtil;
import com.intellij.python.sdk.backend.PythonInterpreterKt;
import com.jetbrains.python.sdk.PythonSdkAdditionalData;
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor;
import com.jetbrains.python.sdk.flavors.conda.CondaPythonExecKt;
import com.jetbrains.python.target.PyTargetAwareAdditionalData;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static com.intellij.execution.util.EnvFilesUtilKt.configureEnvsFromFiles;
import static com.jetbrains.python.PyEnvConstKt.PYTHONIOENCODING;
import static com.jetbrains.python.run.PythonScriptCommandLineState.getExpandedWorkingDir;

/**
 * Since this state is async, any method could be called on any thread
 *
 * @author traff, Leonid Shalupov
 */
public abstract class PythonCommandLineState extends CommandLineState {
  // command line has a number of fixed groups of parameters; patchers should only operate on them and not the raw list.

  public static final String GROUP_EXE_OPTIONS = "Exe Options";
  public static final String GROUP_DEBUGGER = "Debugger";
  public static final String GROUP_PROFILER = "Profiler";
  public static final String GROUP_COVERAGE = "Coverage";
  /**
   * This group is applied for Python module execution. In this case it
   * contains two parameters: {@code -m} and the module name.
   * <p>
   * For Python script execution this group must be empty.
   * <p>
   * Note that this option <cite>terminates option list</cite> so this group
   * must go <b>after</b> other Python interpreter options. At the same time it
   * must go <b>before</b> <cite>arguments passed to program in
   * sys.argv[1:]</cite>, which are stored in {@link #GROUP_SCRIPT}.
   */
  public static final String GROUP_MODULE = "Module";
  //TODO: DOC ParametersListUtil
  public static final String GROUP_SCRIPT = "Script";
  public static final String MODULE_PARAMETER = "-m";

  /**
   * The port number to use for a server socket. '0' means the port will be automatically allocated.
   */
  private static final int SERVER_SOCKET_PORT = 0;

  /**
   * The length of the backlog to use for a server socket. '0' means the length of queue will be chosen by Java Platform.
   */
  private static final int SERVER_SOCKET_BACKLOG = 0;

  private final AbstractPythonRunConfiguration<?> myConfig;

  private Boolean myMultiprocessDebug = null;
  private boolean myRunWithPty = PtyCommandLine.isEnabled();

  public boolean isDebug() {
    return getEnvironment().getExecutor() instanceof DefaultDebugExecutor &&
           getEnvironment().getRunProfile() instanceof AbstractPythonRunConfiguration;
  }

  public static ServerSocket createServerSocket() throws ExecutionException {
    final ServerSocket serverSocket;
    try {
      serverSocket = new ServerSocket(SERVER_SOCKET_PORT, SERVER_SOCKET_BACKLOG, InetAddress.getLoopbackAddress());
    }
    catch (IOException e) {
      throw new ExecutionException(PyBundle.message("runcfg.error.message.failed.to.find.free.socket.port"), e);
    }
    return serverSocket;
  }

  public PythonCommandLineState(AbstractPythonRunConfiguration<?> runConfiguration, ExecutionEnvironment env) {
    super(env);
    myConfig = runConfiguration;
  }

  public @Nullable PythonSdkFlavor getSdkFlavor() {
    return PythonSdkFlavor.getFlavor(myConfig.getInterpreterPath());
  }

  /** The interpreter that this state runs, see {@link #getPythonInterpreter(Project, PythonRunParams)}. */
  @ApiStatus.Internal
  public @Nullable PythonInterpreter getPythonInterpreter() {
    return getPythonInterpreter(myConfig.getProject(), myConfig);
  }

  public AbstractPythonRunConfiguration<?> getConfig() {
    return myConfig;
  }

  /**
   * Builds the result for a launch whose debuggee somebody else spawns — a debug adapter, or a debuggee that is
   * already running. The console and a placeholder process handler are all this state contributes.
   */
  @Override
  public @NotNull ExecutionResult execute(@NotNull Executor executor, @NotNull ProgramRunner<?> runner) throws ExecutionException {
    return executeWithoutStartProcess(executor);
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  public ExecutionResult execute(Executor executor, CommandLinePatcher... patchers) throws ExecutionException {
    return execute(executor, getDefaultPythonProcessStarter(), patchers);
  }

  public @Nullable ExecutionResult execute(@NotNull Executor executor) throws ExecutionException {
    return execute(executor, (targetEnvironmentRequest, pythonScript) -> pythonScript);
  }

  public final @NotNull List<String> getConfiguredInterpreterParameters() {
    String interpreterOptions = myConfig.getInterpreterOptions();
    if (!StringUtil.isEmptyOrSpaces(interpreterOptions)) {
      return ParametersListUtil.parse(interpreterOptions);
    }
    else {
      return Collections.emptyList();
    }
  }

  /**
   * Puts the parameters that the IDE adds before the parameters that the user configured.
   * <p>
   * The configured parameters can end with a script that wraps the interpreter. Each parameter after that script goes to the script.
   */
  @ApiStatus.Internal
  @PyInternalExecApi
  @VisibleForTesting
  public static @NotNull List<String> joinInterpreterParameters(@NotNull List<String> configuredParameters,
                                                                @NotNull List<String> additionalParameters) {
    return Streams.concat(additionalParameters.stream(), configuredParameters.stream()).toList();
  }

  private @NotNull ExecutionResult executeWithoutStartProcess(@NotNull Executor executor) throws ExecutionException {
    ProcessHandler processHandler = new SimpleProcessHandler();
    ConsoleView console = createAndAttachConsoleInEDT(myConfig.getProject(), processHandler, executor);
    return new DefaultExecutionResult(console, processHandler, createActions(console, processHandler));
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  public ExecutionResult execute(Executor executor,
                                 PythonProcessStarter processStarter,
                                 CommandLinePatcher... patchers) throws ExecutionException {
    final ProcessHandler processHandler = startProcess(processStarter, patchers);
    ConsoleView console = createAndAttachConsoleInEDT(myConfig.getProject(), processHandler, executor);
    return new DefaultExecutionResult(console, processHandler, createActions(console, processHandler));
  }

  /**
   * Builds the console on the EDT and hands it back to the calling background thread.
   */
  @ApiStatus.Internal
  public @NotNull ConsoleView createAndAttachConsoleInEDT(@NotNull Project project, ProcessHandler processHandler, Executor executor)
    throws ExecutionException {
    return computeOnEdt(() -> createAndAttachConsole(project, processHandler, executor));
  }

  /**
   * Runs {@code computable} on the EDT and gives the caller its value, or the failure it ended with.
   */
  // Package-private: the hop belongs to this class, and its test sits in the same package under testSrc.
  static <T> @NotNull T computeOnEdt(@NotNull ThrowableComputable<@NotNull T, ExecutionException> computable)
    throws ExecutionException {
    Ref<T> value = Ref.create();
    Ref<Throwable> failure = Ref.create();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      try {
        value.set(computable.compute());
      }
      catch (Throwable e) {
        failure.set(e);
      }
    });

    Throwable error = failure.get();
    if (error != null) {
      ExceptionUtil.rethrowUnchecked(error);
      throw (ExecutionException)error;
    }
    T result = value.get();
    if (result == null) {
      throw new ExecutionException(PyBundle.message("runcfg.error.message.console.was.not.created"));
    }
    return result;
  }

  /**
   * Please do not overuse {@code null} return value. {@code null} value is utilized by {@link PythonScriptCommandLineState} when starting
   * Python run configurations with "Run with Python Console" flag. It is more a workaround, so please annotate the overridden methods with
   * {@link NotNull} where possible.
   */
  @RequiresBackgroundThread
  public @Nullable ExecutionResult execute(@NotNull Executor executor,
                                           @NotNull PythonScriptTargetedCommandLineBuilder converter) throws ExecutionException {
    final ProcessHandler processHandler = startProcess(converter);
    final ConsoleView console = createAndAttachConsoleInEDT(myConfig.getProject(), processHandler, executor);
    return new DefaultExecutionResult(console, processHandler, createActions(console, processHandler));
  }

  protected @NotNull ConsoleView createAndAttachConsole(Project project, ProcessHandler processHandler, Executor executor)
    throws ExecutionException {
    final ConsoleView consoleView = createConsoleBuilder(project).getConsole();
    consoleView.addMessageFilter(createUrlFilter(processHandler));
    consoleView.addMessageFilter(new PythonImportErrorFilter(project));

    addTracebackFilter(project, consoleView, processHandler);

    consoleView.attachToProcess(processHandler);
    return consoleView;
  }

  protected void addTracebackFilter(@NotNull Project project, @NotNull ConsoleView consoleView, @NotNull ProcessHandler processHandler) {
    // TODO workaround
    PythonInterpreter interpreter = getPythonInterpreter();
    if (interpreter != null && PythonInterpreterExtKt.isOnTarget(interpreter) && processHandler instanceof ProcessControlWithMappings) {
      consoleView
        .addMessageFilter(
          new PyRemoteTracebackFilter(project, getExpandedWorkingDir(myConfig), (ProcessControlWithMappings)processHandler));
    }
    else {
      consoleView.addMessageFilter(new PythonTracebackFilter(project, myConfig.getWorkingDirectorySafe()));
    }
    consoleView.addMessageFilter(createUrlFilter(processHandler)); // Url filter is always nice to have
  }

  private TextConsoleBuilder createConsoleBuilder(Project project) {
    if (isDebug()) {
      return new PyDebugConsoleBuilder(project, getPythonInterpreter());
    }
    else {
      return TextConsoleBuilderFactory.getInstance().createBuilder(project);
    }
  }

  @Override
  protected @NotNull ProcessHandler startProcess() throws ExecutionException {
    return startProcess(getDefaultPythonProcessStarter());
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on {@link GeneralCommandLine}.</i>
   * <p>
   * Patches the command line parameters applying patchers from first to last, and then runs it.
   *
   * @param patchers any number of patchers; any patcher may be null, and the whole argument may be null.
   * @return handler of the started process
   */
  protected @NotNull ProcessHandler startProcess(PythonProcessStarter processStarter, CommandLinePatcher... patchers)
    throws ExecutionException {
    PyLaunchPreparer.prepareAllBlocking(getEnvironment());

    GeneralCommandLine commandLine = generateCommandLine(patchers);

    // Extend command line
    PythonRunConfigurationExtensionsManager.Companion.getInstance()
      .patchCommandLine(myConfig, getRunnerSettings(), commandLine, getEnvironment().getRunner().getRunnerId());

    ProcessHandler processHandler = processStarter.start(myConfig, commandLine);

    // attach extensions
    PythonRunConfigurationExtensionsManager.Companion.getInstance()
      .attachExtensionsToProcess(myConfig, processHandler, getRunnerSettings());

    return processHandler;
  }

  /**
   * Starts the Python script and returns the process handler associated with
   * it.
   * <p>
   * <i>Note that {@code patchCommandLine()} method of
   * {@link PythonRunConfigurationExtensionsManager} cannot be used with
   * {@link TargetedCommandLine} and so it is ignored.</i>
   */
  protected @NotNull ProcessHandler startProcess(@NotNull PythonScriptTargetedCommandLineBuilder builder)
    throws ExecutionException {
    PyLaunchPreparer.prepareAllBlocking(getEnvironment());

    HelpersAwareTargetEnvironmentRequest helpersAwareTargetRequest = getPythonTargetInterpreter();

    PythonInterpreter interpreter = getPythonInterpreter();
    if (interpreter == null) {
      throw new ExecutionException(PyBundle.message("runcfg.unittest.no_valid_sdk"));
    }
    RunConfigurationTargetEnvironmentAdjuster adjuster = PythonInterpreterExtKt.runConfigurationTargetAdjuster(interpreter);
    if (adjuster != null) {
      adjuster.adjust(helpersAwareTargetRequest.getTargetEnvironmentRequest(), myConfig);
    }

    // The original Python script to be executed
    PythonExecution pythonScript = buildPythonExecutionFinal(helpersAwareTargetRequest, interpreter);

    // Python script that may be the debugger script that runs the original script
    PythonExecution realPythonExecution = builder.build(helpersAwareTargetRequest, pythonScript);

    if (myConfig instanceof PythonRunConfiguration pythonConfig) {
      String inputFilePath = pythonConfig.getInputFile();
      if (pythonConfig.isRedirectInput() && !StringUtil.isEmptyOrSpaces(inputFilePath)) {
        realPythonExecution.withInputFile(PythonRunPaths.parseRunPathForRun(inputFilePath, interpreter).toFile());
      }
    }

    // TODO [Targets API] [major] Meaningful progress indicator should be taken
    EmptyProgressIndicator progressIndicator = new EmptyProgressIndicator();
    TargetEnvironment targetEnvironment =
      helpersAwareTargetRequest.getTargetEnvironmentRequest().prepareEnvironment(TargetProgressIndicator.EMPTY);

    // TODO Detect and discard existing overrides of configured parameters.
    List<String> allInterpreterParameters =
      joinInterpreterParameters(getConfiguredInterpreterParameters(), realPythonExecution.getAdditionalInterpreterParameters());

    PyRunToolParameters runToolParameters = PythonCommandLineStateExKt.resolveRunToolParametersForJvm(myConfig, interpreter);

    TargetedCommandLine targetedCommandLine =
      PythonScripts.buildTargetedCommandLine(realPythonExecution, targetEnvironment, interpreter, allInterpreterParameters, myRunWithPty,
                                             runToolParameters);

    // TODO [Targets API] `myConfig.isPassParentEnvs` must be handled (at least for the local case)
    ProcessHandler processHandler = doStartProcess(targetEnvironment, targetedCommandLine, progressIndicator);

    // Attach extensions
    PythonRunConfigurationExtensionsManager.Companion.getInstance()
      .attachExtensionsToProcess(myConfig, processHandler, getRunnerSettings());

    processHandler.addProcessListener(new ProcessListener() {
      @Override
      public void processTerminated(@NotNull ProcessEvent event) {
        targetEnvironment.shutdown();
      }
    });

    return processHandler;
  }

  private @NotNull PythonExecution buildPythonExecutionFinal(HelpersAwareTargetEnvironmentRequest helpersAwareTargetRequest,
                                                             @NotNull PythonInterpreter interpreter) {
    TargetEnvironmentRequest targetEnvironmentRequest = helpersAwareTargetRequest.getTargetEnvironmentRequest();
    PythonExecution pythonExecution = buildPythonExecution(helpersAwareTargetRequest);
    pythonExecution.setWorkingDir(getPythonExecutionWorkingDir(targetEnvironmentRequest));
    initEnvironment(myConfig.getProject(), pythonExecution, myConfig, createRemotePathMapper(), isDebug(), helpersAwareTargetRequest,
                    shouldAddPyCharmHosted(interpreter));
    customizePythonExecutionEnvironmentVars(helpersAwareTargetRequest, pythonExecution.getEnvs(), myConfig.isPassParentEnvs());
    PyProject pyProject = getPyProject(myConfig.getProject(), myConfig);
    PythonScripts.ensureProjectSdkAndModuleDirsAreOnTarget(targetEnvironmentRequest,
                                                           myConfig.getProject(),
                                                           pyProject != null
                                                           ? new PyProject[]{pyProject}
                                                           : new PyProject[0]);
    return pythonExecution;
  }

  /**
   * Returns the promise to the working directory path for this
   * {@link PythonCommandLineState}. The working directory is resolved within
   * the uploads that are registered in the provided request.
   *
   * @param targetEnvironmentRequest the environment to explore for the working directory upload
   * @return the promise to the working directory path
   */
  protected @Nullable Function<TargetEnvironment, String> getPythonExecutionWorkingDir(@NotNull TargetEnvironmentRequest targetEnvironmentRequest) {
    // the following working directory is located on the local machine
    String workingDir = myConfig.getWorkingDirectorySafe();
    if (!StringUtil.isEmptyOrSpaces(workingDir)) {
      return getTargetPath(targetEnvironmentRequest, PythonRunPaths.parseRunPathForRun(workingDir, getPythonInterpreter()));
    }
    return null;
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  protected final @NotNull PythonProcessStarter getDefaultPythonProcessStarter() {
    return (config, commandLine) -> {
      assert getPythonInterpreter() != null : "No interpreter for " + myConfig.getName();
      final ProcessHandler processHandler;
      processHandler = doCreateProcess(commandLine);
      ProcessTerminatedListener.attach(processHandler);
      return processHandler;
    };
  }

  private @NotNull ProcessHandler doStartProcess(@NotNull TargetEnvironment targetEnvironment,
                                                 @NotNull TargetedCommandLine commandLine,
                                                 @NotNull ProgressIndicator progressIndicator) throws ExecutionException {
    final ProcessHandler processHandler;
    Process process = targetEnvironment.createProcess(commandLine, progressIndicator);
    // TODO [Targets API] [major] The command line should be prefixed with the interpreter identifier (f.e. Docker container id)
    PythonInterpreter interpreter = getPythonInterpreter();
    EelDescriptor eel = interpreter != null ? PyEelSdkKt.remoteEelOrNull(interpreter) : null;
    String commandLineString = eel != null
                               ? PyEelSdkKt.commandPresentationOnEel(commandLine.collectCommandsSynchronously(), eel)
                               : StringUtil.join(commandLine.getCommandPresentation(targetEnvironment), " ");
    processHandler = createPtyAwaredProcessHandler(process, commandLineString, targetEnvironment, commandLine);
    ProcessTerminatedListener.attach(processHandler);
    return processHandler;
  }

  protected final @Nullable PyRemotePathMapper createRemotePathMapper() {
    if (myConfig.getMappingSettings() == null) {
      return null;
    }
    else {
      return PyRemotePathMapper.fromSettings(myConfig.getMappingSettings(), PyRemotePathMapper.PyPathMappingType.USER_DEFINED);
    }
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   * <p>
   * Generate command line and apply patchers.
   *
   * @param patchers array of patchers
   * @return generated command line changed by patchers
   */
  public final @NotNull GeneralCommandLine generateCommandLine(CommandLinePatcher @Nullable [] patchers) {
    return applyPatchers(generateCommandLine(), patchers);
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   * <p>
   * Apply patchers to the given command line
   *
   * @param commandLine command line to change
   * @param patchers    array of patchers
   * @return command line changed by patchers
   */
  private static @NotNull GeneralCommandLine applyPatchers(@NotNull GeneralCommandLine commandLine,
                                                           CommandLinePatcher @Nullable [] patchers) {
    if (patchers != null) {
      for (CommandLinePatcher patcher : patchers) {
        if (patcher != null) patcher.patchCommandLine(commandLine);
      }
    }
    return commandLine;
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  protected ProcessHandler doCreateProcess(GeneralCommandLine commandLine) throws ExecutionException {
    return PythonProcessRunner.createProcess(commandLine);
  }

  private @NotNull ProcessHandler createPtyAwaredProcessHandler(@NotNull Process process,
                                                                @NotNull String commandLineString,
                                                                @NotNull TargetEnvironment targetEnvironment,
                                                                @NotNull TargetedCommandLine commandLine) {
    ProcessHandler processHandler = createProcessHandler(process, commandLineString, targetEnvironment, commandLine);
    if (processHandler instanceof OSProcessHandler osProcessHandler) {
      osProcessHandler.setHasPty(myRunWithPty);
    }
    return processHandler;
  }

  protected @NotNull ProcessHandler createProcessHandler(@NotNull Process process,
                                                         @NotNull String commandLineString,
                                                         @NotNull TargetEnvironment targetEnvironment,
                                                         @NotNull TargetedCommandLine commandLine) {
    if (targetEnvironment instanceof LocalTargetEnvironment) {
      // TODO This special treatment of local target must be replaced with a generalized approach
      //  (f.e. with an ability of a target environment to match arbitrary local path to a target one)
      if (isDebug()) {
        PythonInterpreter interpreter = getPythonInterpreter();
        EelDescriptor eel = interpreter != null ? PyEelSdkKt.remoteEelOrNull(interpreter) : null;
        if (eel != null) {
          return new PyEelDebugProcessHandler(process, commandLineString, commandLine.getCharset(), eel);
        }
        return new PyDebugProcessHandler(process, commandLineString, commandLine.getCharset());
      }
      return new PythonProcessHandler(process, commandLineString, commandLine.getCharset());
    }
    PathMappingSettings pathMappingSettings = new PathMappingSettings();
    // add mappings from run configuration on top
    PathMappingSettings runConfigurationPathMappings = myConfig.myMappingSettings;
    if (runConfigurationPathMappings != null) {
      pathMappingSettings.addAll(runConfigurationPathMappings);
    }
    // add the path mappings of the interpreter, they will be handled in second place
    PathMappingSettings sdkPathMappings = getInterpreterPathMappings();
    if (sdkPathMappings != null) {
      // filter out any deployment paths, as we want to resolve sources to their local counterparts when possible rather
      // than the files copied from the remote end
      var deploymentPaths = getDeploymentPaths();
      pathMappingSettings.addAll(
        sdkPathMappings.getPathMappings()
          .stream()
          .filter(mapping -> !deploymentPaths.contains(mapping.getRemoteRoot()))
          .toList()
      );
    }
    final boolean isMostlySilentProcess = false;
    PyTargetPathMapper consolidatedPathMappings = new PyTargetPathMapper(targetEnvironment, pathMappingSettings);
    return ProcessHandlerWithPyPositionConverterKt.createPyProcessHandler(process, targetEnvironment, commandLineString,
                                                                          commandLine.getCharset(), consolidatedPathMappings,
                                                                          isMostlySilentProcess);
  }

  /**
   * Collects deployment paths from suitable mapping providers.
   * <p>
   * An interpreter that runs on no target has none, so the set is empty for it.
   *
   * @return a set of paths on remote file systems
   */
  private @NotNull Set<String> getDeploymentPaths() {
    PythonInterpreter interpreter = getPythonInterpreter();
    Set<String> deploymentPaths = new HashSet<>();
    if (interpreter != null) {
      // The platform providers take the data of the target.
      PyTargetAwareAdditionalData data = PythonInterpreterExtKt.getTargetAdditionalData(interpreter);
      if (data != null) {
        var providers = TargetAwarePathMappingProvider.Companion.getSuitableMappingProviders(data);
        for (TargetAwarePathMappingProvider provider : providers) {
          var pathMappings = provider.getPathMappingSettings(myConfig.getProject(), data).getPathMappings();
          for (PathMappingSettings.PathMapping mapping : pathMappings) {
            deploymentPaths.add(mapping.getRemoteRoot());
          }
        }
      }
    }
    return deploymentPaths;
  }

  private @Nullable PathMappingSettings getInterpreterPathMappings() {
    PythonInterpreter interpreter = getPythonInterpreter();
    return interpreter != null ? PythonInterpreterExtKt.getPathMappings(interpreter) : null;
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   * <p>
   * Generate command line from run configuration.
   * It can be overridden if commandline shouldn't be based on the run configuration or when it requires some additional changes
   * before patchers applying.
   *
   * @return generated command line
   */
  public @NotNull GeneralCommandLine generateCommandLine() {
    GeneralCommandLine commandLine = createPythonCommandLine(myConfig.getProject(), myConfig, isDebug(), myRunWithPty);

    buildCommandLineParameters(commandLine);

    customizeEnvironmentVars(commandLine.getEnvironment(), myConfig.isPassParentEnvs());

    ProcessStreamsSynchronizer.redirectErrorStreamIfNeeded(commandLine);

    return commandLine;
  }

  /**
   * Builds {@link PythonExecution}.
   * <p>
   * User volumes (including the volumes for project files) are expected to be
   * already requested.
   *
   * @param helpersAwareRequest the request
   * @return the representation of Python script or module execution
   */
  @RequiresBackgroundThread
  protected @NotNull PythonExecution buildPythonExecution(@NotNull HelpersAwareTargetEnvironmentRequest helpersAwareRequest) {
    throw new UnsupportedOperationException("The implementation of Run Configuration based on Targets API is absent");
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  public static @NotNull GeneralCommandLine createPythonCommandLine(Project project,
                                                                    PythonRunParams config,
                                                                    boolean isDebug,
                                                                    boolean runWithPty) {
    GeneralCommandLine commandLine = generalCommandLine(runWithPty);

    commandLine.withCharset(EncodingProjectManager.getInstance(project).getDefaultCharset());

    createStandardGroups(commandLine);

    initEnvironment(project, commandLine, config, isDebug);

    setRunnerPath(project, commandLine, config);

    return commandLine;
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  private static GeneralCommandLine generalCommandLine(boolean runWithPty) {
    return runWithPty ? new PtyCommandLine().withConsoleMode(false) : new GeneralCommandLine();
  }

  /**
   * Creates a number of parameter groups in the command line:
   * GROUP_EXE_OPTIONS, GROUP_DEBUGGER, GROUP_SCRIPT.
   * These are necessary for command line patchers to work properly.
   */
  public static void createStandardGroups(GeneralCommandLine commandLine) {
    ParametersList params = commandLine.getParametersList();
    params.addParamsGroup(GROUP_EXE_OPTIONS);
    params.addParamsGroup(GROUP_DEBUGGER);
    params.addParamsGroup(GROUP_PROFILER);
    params.addParamsGroup(GROUP_COVERAGE);
    params.addParamsGroup(GROUP_MODULE);
    params.addParamsGroup(GROUP_SCRIPT);
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  protected static void initEnvironment(Project project,
                                        @NotNull GeneralCommandLine commandLine,
                                        @NotNull PythonRunParams runParams,
                                        boolean isDebug) {
    final Map<String, String> env = prepareEnv(project, runParams, true);
    setupEncodingEnvs(env, commandLine.getCharset());
    commandLine.getEnvironment().clear();
    commandLine.getEnvironment().putAll(env);
    commandLine.withParentEnvironmentType(runParams.isPassParentEnvs() ? ParentEnvironmentType.CONSOLE : ParentEnvironmentType.NONE);

    buildPythonPath(project, commandLine, runParams, isDebug);

    for (PythonCommandLineEnvironmentProvider envProvider : PythonCommandLineEnvironmentProvider.EP_NAME.getExtensionList()) {
      envProvider.extendEnvironment(project, commandLine, runParams);
    }
  }

  @ApiStatus.Internal
  public static void initEnvironment(@NotNull Project project,
                                     @NotNull PythonExecution commandLine,
                                     @NotNull PythonRunParams runParams,
                                     @NotNull HelpersAwareTargetEnvironmentRequest helpersAwareTargetRequest,
                                     @Nullable PyRemotePathMapper pathMapper,
                                     @Nullable PythonInterpreter interpreter) {
    boolean addPyCharmHosted = interpreter == null || shouldAddPyCharmHosted(interpreter);
    initEnvironment(project, commandLine, runParams, pathMapper, false, helpersAwareTargetRequest, addPyCharmHosted);
  }

  /**
   * <i>Note. {@link PythonRunParams#getEnvs()} maps plain {@link String} to
   * {@link String} values and we treat it the same straightforward way.</i>
   */
  private static void initEnvironment(@NotNull Project project,
                                      @NotNull PythonExecution commandLine,
                                      @NotNull PythonRunParams runParams,
                                      @Nullable PyRemotePathMapper pathMapper,
                                      boolean isDebug,
                                      @NotNull HelpersAwareTargetEnvironmentRequest helpersAwareTargetRequest,
                                      boolean addPyCharmHosted) {
    final Map<String, String> env = prepareEnv(project, runParams, addPyCharmHosted);

    setupEncodingEnvs(commandLine, commandLine.getCharset());

    // Carefully patch environment variables
    Map<String, Function<TargetEnvironment, String>> map =
      ContainerUtil.map2Map(env.entrySet(), e -> Pair.create(e.getKey(), TargetEnvironmentFunctions.constant(e.getValue())));
    TargetEnvironmentRequest targetEnvironmentRequest = helpersAwareTargetRequest.getTargetEnvironmentRequest();
    PythonScripts.extendEnvs(commandLine, map, targetEnvironmentRequest.getTargetPlatform());

    buildPythonPath(project, commandLine, runParams, pathMapper, isDebug, targetEnvironmentRequest);

    for (PythonCommandLineTargetEnvironmentProvider envProvider : PythonCommandLineTargetEnvironmentProvider.EP_NAME.getExtensionList()) {
      envProvider.extendTargetEnvironment(project, helpersAwareTargetRequest, commandLine, runParams);
    }
  }

  private static Map<String, String> prepareEnv(@NotNull Project project,
                                                @NotNull PythonRunParams runParams,
                                                boolean addPyCharmHosted) {
    Map<String, String> env = Maps.newHashMap();
    env.putAll(configureEnvsFromFiles(runParams, true));
    if (runParams.getEnvs() != null) {
      env.putAll(runParams.getEnvs());
    }
    addCommonAndVirtualEnvVariables(project, runParams, env, addPyCharmHosted);
    return env;
  }

  /**
   * @see PythonSdkFlavor#providePyCharmHosted()
   */
  @ApiStatus.Internal
  public static boolean shouldAddPyCharmHosted(@NotNull PythonInterpreter interpreter) {
    if (CondaPythonExecKt.getUsePythonForLocalConda()) return true;
    return PythonInterpreterExtKt.getFlavor(interpreter).providePyCharmHosted();
  }

  /**
   * Adds the environment variables every launched Python process is expected to have: the common ones
   * ({@code PYTHONUNBUFFERED}, {@code PYCHARM_HOSTED}, …) and the ones produced by activating the
   * virtualenv of {@link PythonRunParams#getPythonInterpreter()}.
   * <p>
   * {@code env} is expected to already contain the environment variables from the run configuration
   * (env files and {@link PythonRunParams#getEnvs()}), because the user-specified ones win over the
   * activated ones.
   * <p>
   * Meant for launchers that don't build their command line through {@link #startProcess}, most notably
   * the debugpy DAP backend, which passes the environment to the debug adapter instead.
   */
  @ApiStatus.Internal
  public static void addCommonAndVirtualEnvVariables(@NotNull Project project,
                                                     @NotNull PythonRunParams runParams,
                                                     @NotNull Map<String, String> env,
                                                     boolean addPyCharmHosted) {
    addCommonEnvironmentVariables(getInterpreterPath(project, runParams), env, addPyCharmHosted);
    setupVirtualEnvVariables(runParams, env);
  }

  private static void setupVirtualEnvVariables(PythonRunParams runParams, Map<String, String> env) {
    PythonInterpreter pythonInterpreter = runParams.getPythonInterpreter();
    boolean shouldActivate = Registry.is("python.activate.virtualenv.on.run") && pythonInterpreter != null &&
                             PythonInterpreterKt.isDetectedActivatable(pythonInterpreter);
    if (!shouldActivate) return;

    // A failed activation read is already logged by ActivatableEnvironmentService; fall back to no extra vars here.
    Map<String, String> activated = PythonInterpreterExtKt.activationEnvironmentBlocking(pythonInterpreter).getSuccessOrNull();
    if (activated == null) activated = Map.of();
    env.putAll(activated);

    // User-specified env vars override activated ones, with special PATH merging
    for (Map.Entry<String, String> entry : runParams.getEnvs().entrySet()) {
      if (activated.containsKey(entry.getKey())) {
        if ("PATH".equals(entry.getKey())) {
          env.put(entry.getKey(), PythonEnvUtil.addToPathEnvVar(env.get("PATH"), entry.getValue(), true));
        }
        else {
          env.put(entry.getKey(), entry.getValue());
        }
      }
    }
  }

  /**
   * @param addPyCharmHosted see {@link PythonSdkFlavor#providePyCharmHosted()}
   */
  protected static void addCommonEnvironmentVariables(@Nullable String homePath, Map<String, String> env, boolean addPyCharmHosted) {
    PythonEnvUtil.setPythonUnbuffered(env);
    if (homePath != null) {
      PythonEnvUtil.resetHomePathChanges(homePath, env);
    }
    if (addPyCharmHosted) {
      env.put("PYCHARM_HOSTED", "1");
    }
  }

  // TODO add @NotNull for envs
  public void customizeEnvironmentVars(Map<String, String> envs, boolean passParentEnvs) {
  }

  protected void customizePythonExecutionEnvironmentVars(@NotNull HelpersAwareTargetEnvironmentRequest helpersAwareTargetRequest,
                                                         @NotNull Map<String, Function<TargetEnvironment, String>> envs,
                                                         boolean passParentEnvs) {
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  private static void setupEncodingEnvs(Map<String, String> envs, Charset charset) {
    PythonEnvUtil.setupEncodingEnvs(envs, charset);
  }

  /**
   * @see PythonEnvUtil#setupEncodingEnvs(Map, Charset)
   */
  private static void setupEncodingEnvs(@NotNull PythonExecution pythonExecution, @NotNull Charset charset) {
    pythonExecution.addEnvironmentVariable(PYTHONIOENCODING, charset.name());
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  @ApiStatus.Internal
  static void buildPythonPath(@NotNull Project project,
                              @NotNull GeneralCommandLine commandLine,
                              @NotNull PythonRunParams config,
                              boolean isDebug) {
    PythonInterpreter interpreter = getPythonInterpreter(project, config);
    if (interpreter == null) return;
    List<String> pathList = new ArrayList<>(getAddedPaths(interpreter));
    pathList.addAll(collectPyProjectPythonPath(getPyProject(project, config), config.shouldAddContentRoots(), config.shouldAddSourceRoots()));
    initPythonPath(commandLine, config.isPassParentEnvs(), pathList, PythonInterpreterExtKt.getBinaryPathString(interpreter));
  }

  @ApiStatus.Internal
  static void buildPythonPath(@NotNull Project project,
                              @NotNull PythonExecution pythonScript,
                              @NotNull PythonRunParams config,
                              @Nullable PyRemotePathMapper pathMapper,
                              boolean isDebug,
                              @NotNull TargetEnvironmentRequest targetEnvironmentRequest) {
    PythonInterpreter interpreter = getPythonInterpreter(project, config);
    if (interpreter != null) {
      List<Function<TargetEnvironment, String>> pathList = new ArrayList<>(TargetedPythonPaths.getAddedPaths(interpreter));
      pathList.addAll(TargetedPythonPaths.collectPyProjectPythonPath(project, getPyProject(project, config), interpreter, pathMapper,
                                                                     config.shouldAddContentRoots(), config.shouldAddSourceRoots()));
      initPythonPath(pythonScript, config.isPassParentEnvs(), pathList, targetEnvironmentRequest);
    }
  }


  @PyInternalExecApi
  @ApiStatus.Internal
  public static void buildPythonPath(@Nullable Module module,
                                     @NotNull PythonExecution pythonScript,
                                     @NotNull PythonInterpreter interpreter,
                                     @Nullable PyRemotePathMapper pathMapper,
                                     boolean passParentEnvs,
                                     boolean shouldAddContentRoots,
                                     boolean shouldAddSourceRoots,
                                     boolean isDebug,
                                     @NotNull TargetEnvironmentRequest targetEnvironmentRequest) {
    List<Function<TargetEnvironment, String>> pathList = new ArrayList<>(TargetedPythonPaths.getAddedPaths(interpreter));
    pathList.addAll(TargetedPythonPaths.collectPythonPath(interpreter.getProject(), module, interpreter, pathMapper,
                                                          shouldAddContentRoots, shouldAddSourceRoots));
    initPythonPath(pythonScript, passParentEnvs, pathList, targetEnvironmentRequest);
  }

  /**
   * Doesn't support target
   *
   * @deprecated
   */
  @Deprecated
  public static void initPythonPath(@NotNull GeneralCommandLine commandLine,
                                    boolean passParentEnvs,
                                    @NotNull List<String> pathList,
                                    final String interpreterPath) {
    final PythonSdkFlavor<?> flavor = PythonSdkFlavor.getFlavor(interpreterPath);
    if (flavor != null) {
      flavor.initPythonPath(commandLine, passParentEnvs, pathList);
    }
    else {
      PythonEnvUtil.initPythonPath(commandLine.getEnvironment(), passParentEnvs, pathList);
    }
  }

  public static void initPythonPath(@NotNull PythonExecution pythonScript,
                                    boolean passParentEnvs,
                                    @NotNull List<Function<TargetEnvironment, String>> pathList,
                                    @NotNull TargetEnvironmentRequest targetEnvironmentRequest) {
    TargetedPythonPaths.initPythonPath(pythonScript.getEnvs(), passParentEnvs, pathList, targetEnvironmentRequest, true);
  }

  public static @NotNull List<String> getAddedPaths(@NotNull Sdk pythonSdk) {
    final SdkAdditionalData sdkAdditionalData = pythonSdk.getSdkAdditionalData();
    if (sdkAdditionalData instanceof PythonSdkAdditionalData) {
      return getAddedPaths(((PythonSdkAdditionalData)sdkAdditionalData).getAddedPathFiles());
    }
    return new ArrayList<>();
  }

  /**
   * The paths that the user added to the {@code sys.path} of the interpreter of {@code interpreter}, for the
   * {@code PYTHONPATH}. They are facts of the project, see {@link PythonInterpreterDetails}.
   */
  @ApiStatus.Internal
  public static @NotNull List<String> getAddedPaths(@NotNull PythonInterpreter interpreter) {
    List<VirtualFile> files = new ArrayList<>();
    for (Path path : PythonInterpreterDetails.getInstance(interpreter.getProject()).facts(interpreter).getAddedPaths()) {
      VirtualFile file = LocalFileSystem.getInstance().findFileByNioFile(path);
      if (file != null) files.add(file);
    }
    return getAddedPaths(files);
  }

  /**
   * The paths of {@code addedPaths} to put on the {@code PYTHONPATH}.
   */
  @ApiStatus.Internal
  public static @NotNull List<String> getAddedPaths(@NotNull Collection<VirtualFile> addedPaths) {
    List<String> pathList = new ArrayList<>();
    for (VirtualFile file : addedPaths) {
      addToPythonPath(file, pathList);
    }
    return pathList;
  }

  private static void addToPythonPath(VirtualFile file, Collection<String> pathList) {
    if (file.getFileSystem() instanceof JarFileSystem) {
      final VirtualFile realFile = JarFileSystem.getInstance().getVirtualFileForJar(file);
      if (realFile != null) {
        addIfNeeded(realFile, pathList);
      }
    }
    else if (file.isDirectory()) {
      addIfNeeded(file, pathList);
    }
  }

  private static void addIfNeeded(final @NotNull VirtualFile file, final @NotNull Collection<String> pathList) {
    addIfNeeded(pathList, file.getPath());
  }

  protected static void addIfNeeded(Collection<String> pathList, String path) {
    final Set<String> vals = Sets.newHashSet(pathList);
    final String filePath = FileUtil.toSystemDependentName(path);
    if (!vals.contains(filePath)) {
      pathList.add(filePath);
    }
  }

  @VisibleForTesting
  @ApiStatus.Internal
  public static Collection<String> collectPythonPath(Project project, PythonRunParams config) {
    return collectPyProjectPythonPath(getPyProject(project, config), config.shouldAddContentRoots(), config.shouldAddSourceRoots());
  }

  /**
   * The Python project that {@code config} names, or {@code null}. A Python project without a module of the platform
   * runs too. A configuration that names no project gets the one of its working directory in light mode. It does not wait for the model, so the roots of the project go to the {@code PYTHONPATH} also before the
   * first snapshot.
   */
  private static @Nullable PyProject getPyProject(Project project, PythonRunParams config) {
    String name = config.getModuleName();
    return StringUtil.isEmpty(name) ? PyRunConfigurationInterpreter.findRunConfigurationPyProject(project, config.getWorkingDirectory())
                                    : PyProjectRootsKt.findPyProjectByName(project, name);
  }

  /** {@link #getPyProject} as the current snapshot of the model states it, with its interpreter, or {@code null}. */
  private static @Nullable EvoPyProject getEvoPyProject(Project project, PythonRunParams config) {
    PyProject pyProject = getPyProject(project, config);
    return pyProject != null ? EvoPyProjectModelKt.getEvoPyProjectIfReady(pyProject) : null;
  }

  /**
   * The {@code PYTHONPATH} roots of {@code pyProject}. A project on a module gets the roots of its module, see
   * {@link #collectPythonPath(Module, boolean, boolean)}. A project without a module gets its own content and source
   * roots, and the ones of its dependencies.
   */
  private static @NotNull Collection<String> collectPyProjectPythonPath(@Nullable PyProject pyProject,
                                                                        boolean addContentRoots,
                                                                        boolean addSourceRoots) {
    Module module = pyProject != null ? pyProject.getPlatformModule() : null;
    if (pyProject == null || module != null) {
      return collectPythonPath(module, addContentRoots, addSourceRoots);
    }
    Collection<String> pythonPathList = new LinkedHashSet<>();
    List<PyProject> pyProjects = new ArrayList<>();
    pyProjects.add(pyProject);
    pyProjects.addAll(PyProjectRootsKt.getDependencies(pyProject));
    if (addContentRoots) {
      for (PyProject each : pyProjects) {
        addRoots(pythonPathList, PyProjectRootsKt.getContentRoots(each).toArray(VirtualFile.EMPTY_ARRAY));
      }
    }
    if (addSourceRoots) {
      for (PyProject each : pyProjects) {
        addRoots(pythonPathList, PyProjectRootsKt.sourceRoots(each, true).toArray(VirtualFile.EMPTY_ARRAY));
      }
    }
    return pythonPathList;
  }

  @ApiStatus.Internal
  public static @NotNull Collection<String> collectPythonPath(@Nullable Module module) {
    return collectPythonPath(module, true, true);
  }

  public static @NotNull Collection<String> collectPythonPath(@Nullable Module module, boolean addContentRoots,
                                                              boolean addSourceRoots) {
    Collection<String> pythonPathList = new LinkedHashSet<>();
    if (module != null) {
      Set<Module> dependencies = new HashSet<>();
      ModuleUtilCore.getDependencies(module, dependencies);
      PyProject pyProject = PyProjectRootsKt.getPyProject(module);

      if (addContentRoots) {
        if (pyProject != null) {
          addRoots(pythonPathList, PyProjectRootsKt.getContentRoots(pyProject).toArray(VirtualFile.EMPTY_ARRAY));
        }
        for (Module dependency : dependencies) {
          addRoots(pythonPathList, ModuleRootManager.getInstance(dependency).getContentRoots());
        }
      }
      if (addSourceRoots) {
        if (pyProject != null) {
          addRoots(pythonPathList, PyProjectRootsKt.sourceRoots(pyProject, true).toArray(VirtualFile.EMPTY_ARRAY));
        }
        for (Module dependency : dependencies) {
          addRoots(pythonPathList, ModuleRootManager.getInstance(dependency).getSourceRoots());
        }
      }

      addLibrariesFromModule(module, pythonPathList);
      addRootsFromModule(module, pythonPathList);
      for (Module dependency : dependencies) {
        addLibrariesFromModule(dependency, pythonPathList);
        addRootsFromModule(dependency, pythonPathList);
      }
    }
    return pythonPathList;
  }

  private static void addLibrariesFromModule(Module module, Collection<String> list) {
    for (Path root : TargetedPythonPaths.pythonPathLibraryRoots(module)) {
      addIfNeeded(list, root.toString());
    }
  }

  private static void addRootsFromModule(Module module, Collection<String> pythonPathList) {

    // for Jython
    final CompilerModuleExtension extension = CompilerModuleExtension.getInstance(module);
    if (extension != null) {
      final VirtualFile path = extension.getCompilerOutputPath();
      if (path != null) {
        pythonPathList.add(path.getPath());
      }
      final VirtualFile pathForTests = extension.getCompilerOutputPathForTests();
      if (pathForTests != null) {
        pythonPathList.add(pathForTests.getPath());
      }
    }
  }

  private static void addRoots(Collection<String> pythonPathList, VirtualFile[] roots) {
    for (VirtualFile root : roots) {
      addToPythonPath(root, pythonPathList);
    }
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  protected static void setRunnerPath(Project project, GeneralCommandLine commandLine, PythonRunParams config) {
    String interpreterPath = getInterpreterPath(project, config);
    if (StringUtil.isNotEmpty(interpreterPath)) {
      commandLine.setExePath(FileUtil.toSystemDependentName(interpreterPath));
    }
  }

  public static @Nullable String getInterpreterPath(Project project, PythonRunParams config) {
    PythonInterpreter interpreter = getPythonInterpreter(project, config);
    return interpreter != null ? PythonInterpreterExtKt.getBinaryPathString(interpreter) : null;
  }

  /**
   * The interpreter that {@code config} runs: the interpreter of its module when {@link PythonRunParams#isUseModuleSdk()}
   * is set or when {@code config} names none, and otherwise the one it names.
   */
  @ApiStatus.Internal
  public static @Nullable PythonInterpreter getPythonInterpreter(Project project, PythonRunParams config) {
    PythonInterpreter interpreter = config.isUseModuleSdk() ? null : config.getPythonInterpreter();
    if (interpreter != null) return interpreter;
    EvoPyProject evoPyProject = getEvoPyProject(project, config);
    return evoPyProject != null ? evoPyProject.getInterpreter() : null;
  }

  private @NotNull HelpersAwareTargetEnvironmentRequest getPythonTargetInterpreter() throws ExecutionException {
    PythonInterpreter interpreter = getPythonInterpreter();
    if (interpreter == null) {
      throw new PyExecutionException(PyBundle.message("runcfg.error.message.cannot.find.python.interpreter"));
    }
    return PythonInterpreterExtKt.targetEnvironmentRequest(interpreter);
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  protected void buildCommandLineParameters(GeneralCommandLine commandLine) {
  }

  public boolean isMultiprocessDebug() {
    if (myMultiprocessDebug != null) {
      return myMultiprocessDebug;
    }
    else {
      return PyDebuggerOptionsProvider.getInstance(myConfig.getProject()).isAttachToSubprocess();
    }
  }

  public void setRunWithPty(boolean runWithPty) {
    myRunWithPty = runWithPty;
  }

  protected @NotNull UrlFilter createUrlFilter(ProcessHandler handler) {
    return new UrlFilter(myConfig.getProject());
  }

  protected @NotNull Function<TargetEnvironment, String> getTargetPath(@NotNull TargetEnvironmentRequest targetEnvironmentRequest,
                                                                       @NotNull Path scriptPath) {
    return PySdkTargetPaths.getTargetPathForPythonScriptExecution(createRemotePathMapper(), scriptPath);
  }

  /**
   * Decides whether the configuration should run.
   * This check happens at the moment that the run configuration is set to run (e.g., when the
   * user presses the green arrow button to run the configuration).
   *
   * @return Returns `true` if the configuration should be allowed to run, `false` otherwise.
   */
  @RequiresEdt
  @ApiStatus.Internal
  public boolean canRun() {
    return true;
  }

  /**
   * <i>To be deprecated. The part of the legacy implementation based on
   * {@link GeneralCommandLine}.</i>
   */
  public interface PythonProcessStarter {
    @NotNull
    ProcessHandler start(@NotNull AbstractPythonRunConfiguration<?> config,
                         @NotNull GeneralCommandLine commandLine) throws ExecutionException;
  }
}
