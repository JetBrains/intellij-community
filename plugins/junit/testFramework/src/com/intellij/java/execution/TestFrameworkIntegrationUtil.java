// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.JavaTestConfigurationBase;
import com.intellij.execution.JavaTestFrameworkRunnableState;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.junit.TestMethods;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.execution.target.local.LocalTargetEnvironment;
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest;
import com.intellij.execution.testframework.JavaTestLocator;
import com.intellij.execution.testframework.SearchForTestsTask;
import com.intellij.execution.testframework.sm.runner.OutputEventSplitter;
import com.intellij.execution.testframework.sm.runner.SMTestProxy;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.testFramework.io.ExternalResourcesChecker;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.containers.ContainerUtil;
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.idea.maven.aether.ProgressConsumer;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.jetbrains.jps.model.serialization.JpsMavenSettings;

import java.io.File;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Starts a test run configuration in a real JVM and adds Maven libraries to a module.
 * <p>
 * Call a helper from the test thread or from the EDT.
 * A helper moves to the EDT only for the calls that need it: the creation of the process and the dispatch of the EDT events.
 */
@TestOnly
public final class TestFrameworkIntegrationUtil {
  private TestFrameworkIntegrationUtil() {
  }

  public static ProcessOutput doStartTestsProcess(RunConfiguration configuration) throws ExecutionException {
    return doStartTestsProcess(configuration, Collections.emptySet());
  }

  public static ProcessOutput doStartTestsProcess(RunConfiguration configuration, Consumer<JavaParameters> parametersCustomizer)
    throws ExecutionException {
    return wait(doStartTestsProcessAsync(configuration, Collections.emptySet(), parametersCustomizer), 10_000);
  }

  public static ProcessOutput doStartTestsProcess(RunConfiguration configuration, Set<String> tests) throws ExecutionException {
    return wait(doStartTestsProcessAsync(configuration, tests), 10_000);
  }

  public static ProcessOutput doStartTestsProcessAsync(RunConfiguration configuration, Set<String> tests) throws ExecutionException {
    return doStartTestsProcessAsync(configuration, tests, null);
  }

  /**
   * Starts the tests of {@code configuration} and returns the output, which the process fills while it runs.
   * The helper runs on the EDT, because the search for the tests schedules its end on the EDT.
   */
  public static ProcessOutput doStartTestsProcessAsync(RunConfiguration configuration,
                                                       Set<String> tests,
                                                       Consumer<JavaParameters> parametersCustomizer)
    throws ExecutionException {
    return EdtTestUtil.runInEdtAndGet(() -> doStartTestsProcessOnEdt(configuration, tests, parametersCustomizer));
  }

  @SuppressWarnings("SameParameterValue")
  private static ProcessOutput wait(ProcessOutput processOutput, long timeoutInMilliseconds) {
    OSProcessHandler process = processOutput.process;
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllEventsInIdeEventQueue());
    process.waitFor(timeoutInMilliseconds);
    process.destroyProcess();
    return processOutput;
  }

  private static ProcessOutput doStartTestsProcessOnEdt(RunConfiguration configuration,
                                                        Set<String> tests,
                                                        Consumer<JavaParameters> parametersCustomizer)
    throws ExecutionException {
    List<SMTestProxy> proxies = ContainerUtil.map(tests, hint -> {
      String path = hint.substring(hint.indexOf("://") + 3);
      String methodName = path.substring(path.lastIndexOf('/') + 1);
      SMTestProxy proxy = new SMTestProxy(methodName, false, hint);
      proxy.setLocator(new JavaTestLocator());
      return proxy;
    });

    Executor executor = DefaultRunExecutor.getRunExecutorInstance();
    Project project = configuration.getProject();
    RunnerAndConfigurationSettingsImpl
      settings = new RunnerAndConfigurationSettingsImpl(RunManagerImpl.getInstanceImpl(project), configuration, false);
    ExecutionEnvironment
      environment = new ExecutionEnvironment(executor, ProgramRunner.getRunner(DefaultRunExecutor.EXECUTOR_ID, settings.getConfiguration()), settings, project);
    JavaTestFrameworkRunnableState<?> state = configuration instanceof JUnitConfiguration jUnitConfiguration && !proxies.isEmpty()
                                              ? new TestMethods(jUnitConfiguration, environment, proxies)
                                              : ((JavaTestConfigurationBase)configuration).getState(executor, environment);
    state.downloadAdditionalDependencies(state.getJavaParameters());
    state.appendForkInfo(executor);
    state.appendRepeatMode();

    JavaParameters parameters = state.getJavaParameters();
    if (parametersCustomizer != null) parametersCustomizer.accept(parameters);
    parameters.setUseDynamicClasspath(project);
    state.resolveServerSocketPort(new LocalTargetEnvironment(new LocalTargetEnvironmentRequest()));
    //parameters.getVMParametersList().addParametersString("-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=*:5007");
    GeneralCommandLine commandLine = parameters.toCommandLine();

    OSProcessHandler process = new OSProcessHandler(commandLine);
    SearchForTestsTask searchForTestsTask = state.createSearchingForTestsTask(new LocalTargetEnvironment(new LocalTargetEnvironmentRequest()));
    if (searchForTestsTask != null) {
      ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
        searchForTestsTask.run(new EmptyProgressIndicator());
        ApplicationManager.getApplication().invokeLater(() -> searchForTestsTask.onSuccess());
      }, "", false, project, null);
    }

    ProcessOutput processOutput = new ProcessOutput(process);
    process.addProcessListener(new ProcessListener() {
      final OutputEventSplitter splitter = new OutputEventSplitter() {
        @Override
        public void onTextAvailable(@NotNull String text, @NotNull Key<?> outputType) {
          if (StringUtil.isEmptyOrSpaces(text)) return;
          try {
            if (ProcessOutputType.isStdout(outputType)) {
              ServiceMessage serviceMessage = ServiceMessage.parse(text.trim());
              if (serviceMessage == null) {
                processOutput.out.add(text);
              }
              else {
                processOutput.messages.add(serviceMessage);
              }
            }

            if (ProcessOutputType.isSystem(outputType)) {
              processOutput.sys.add(text);
            }

            if (ProcessOutputType.isStderr(outputType)) {
              processOutput.err.add(text);
            }
          }
          catch (ParseException e) {
            e.printStackTrace();
            System.err.println(text);
          }
        }
      };
      @Override
      public void startNotified(@NotNull ProcessEvent event) {
        if (searchForTestsTask != null) {
          searchForTestsTask.finish();
        }
      }

      @Override
      public void processTerminated(@NotNull ProcessEvent event) {
        splitter.flush();
      }

      @Override
      public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
        splitter.process(event.getText(), outputType);
      }
    });
    process.startNotify();
    return processOutput;
  }

  public static void addMavenLibs(Module module,
                                  JpsMavenRepositoryLibraryDescriptor descriptor) throws Exception {
    addMavenLibs(module, descriptor, getRepoManager());
  }

  public static void addMavenLibs(Module module,
                                  JpsMavenRepositoryLibraryDescriptor descriptor,
                                  ArtifactRepositoryManager repoManager) throws Exception {

    Collection<File> files = null;
    try {
      files = repoManager.resolveDependency(descriptor.getGroupId(), descriptor.getArtifactId(), descriptor.getVersion(),
                                            descriptor.isIncludeTransitiveDependencies(), descriptor.getExcludedDependencies());
    }
    catch (Exception e) {
      ExternalResourcesChecker.reportUnavailability("Maven artifact " + descriptor.getMavenId(), e);
    }
    if (files.isEmpty()) {
      throw new AssertionError("No files retrieved for: " + descriptor.getGroupId());
    }
    for (File artifact : files) {
      VirtualFile libJarLocal = StandardFileSystems.local().findFileByPath(artifact.getAbsolutePath());
      if (libJarLocal == null) {
        throw new AssertionError(artifact.getAbsolutePath());
      }
      VirtualFile jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(libJarLocal);
      ModuleRootModificationUtil.addModuleLibrary(module, jarRoot.getUrl());
    }
    IndexingTestUtil.waitUntilIndexesAreReady(module.getProject());
  }

  public static ArtifactRepositoryManager getRepoManager() {
    File localRepo = new File(JpsMavenSettings.getMavenRepositoryPath());
    return new ArtifactRepositoryManager(
      localRepo,
      Collections.singletonList(ArtifactRepositoryManager.createRemoteRepository("maven", "https://cache-redirector.jetbrains.com/maven-central")),
      new ProgressConsumer() {
        @Override
        public void consume(String message) {
          System.out.println(message);
        }
      }
    );
  }

  /**
   * The output of a process that {@link #doStartTestsProcessAsync} starts.
   */
  public static final class ProcessOutput {
    public List<String> out = new ArrayList<>();
    public List<String> err = new ArrayList<>();
    public List<String> sys = new ArrayList<>();
    public List<ServiceMessage> messages = new ArrayList<>();
    public final OSProcessHandler process;

    public ProcessOutput(OSProcessHandler process) { this.process = process; }
  }
}
