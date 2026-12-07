// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.compiler.CompilerConfiguration;
import com.intellij.compiler.server.BuildManager;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.DefaultJavaProgramRunner;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.module.ModuleGroupTestsKt;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.compiler.CompilerMessageCategory;
import com.intellij.openapi.extensions.Extensions;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.LanguageLevelUtil;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.JavaSdkVersion;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkModificator;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.CompilerTester;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.intellij.build.dependencies.BuildDependenciesCommunityRoot;
import org.jetbrains.intellij.build.dependencies.JdkDownloader;
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors;
import org.jetbrains.plugins.groovy.runner.GroovyScriptRunConfiguration;
import org.jetbrains.plugins.groovy.runner.GroovyScriptRunConfigurationType;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A heavy Java project that the JPS build compiles, for a Groovy compiler test.
 * Create it with {@link GroovyCompilerFixturesKt#groovyCompilerFixture()}.
 * <p>
 * The project has one main module with the name {@code mainModule}, the language level 11 and a downloaded JDK 11.
 * The build process starts with {@code -XX:TieredStopAtLevel=1}.
 * After the test, the fixture deletes the build system directory of the project.
 * <p>
 * Call a member from the test thread, not from the EDT. A PSI read of the test needs a read action.
 */
@TestOnly
public final class GroovyCompilerFixture {
  private final JavaCodeInsightTestFixture myFixture;
  private CompilerTester myCompilerTester;

  GroovyCompilerFixture(@NotNull JavaCodeInsightTestFixture fixture) {
    myFixture = fixture;
  }

  void setUp() throws Exception {
    myCompilerTester = new CompilerTester(getModule());
    CompilerConfiguration.getInstance(getProject()).setBuildProcessVMOptions("-XX:TieredStopAtLevel=1");// for faster build process startup
    EdtTestUtil.runInEdtAndWait(() -> ModuleGroupTestsKt.renameModule(getModule(), "mainModule"));

    var communityHomePath = Path.of(PathManagerEx.getCommunityHomePath());
    Path javaHomePath = JdkDownloader.INSTANCE.getJdkHomeAndLog(new BuildDependenciesCommunityRoot(communityHomePath), null, null);
    String javaHome = javaHomePath.toAbsolutePath().toString();
    javaHome = StringUtil.trimEnd(StringUtil.trimEnd(javaHome, "/"), "/jre");
    VfsRootAccess.allowRootAccess(getTestRootDisposable(), javaHome);

    final Sdk jdk = JavaSdk.getInstance().createJdk(getModule().getName() + "_jdk", javaHome, false);

    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().runWriteAction(() -> {
        SdkModificator sdkModificator = jdk.getSdkModificator();
        sdkModificator.setVersionString(JavaSdkVersion.JDK_11.getDescription());
        sdkModificator.commitChanges();

        ProjectJdkTable jdkTable = ProjectJdkTable.getInstance();
        jdkTable.addJdk(jdk, getTestRootDisposable());
        ModuleRootModificationUtil.modifyModel(getModule(), model -> {
          model.setSdk(jdk);
          return true;
        });
      });
    });
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());
  }

  /**
   * Tears down the compiler tester on the EDT, and returns the build system directory of the project.
   */
  @NotNull Path tearDown() {
    Path buildDir = BuildManager.getInstance().getBuildSystemDirectory(getProject());
    CompilerTester compilerTester = myCompilerTester;
    myCompilerTester = null;
    if (compilerTester != null) {
      EdtTestUtil.runInEdtAndWait(() -> compilerTester.tearDown());
    }
    return buildDir;
  }

  public @NotNull JavaCodeInsightTestFixture getFixture() {
    return myFixture;
  }

  public @NotNull CompilerTester getCompilerTester() {
    return myCompilerTester;
  }

  public @NotNull Project getProject() {
    return myFixture.getProject();
  }

  public @NotNull Module getModule() {
    return myFixture.getModule();
  }

  public @NotNull Disposable getTestRootDisposable() {
    return myFixture.getTestRootDisposable();
  }

  /**
   * Disposes {@code disposable} after the test.
   */
  public void disposeOnTearDown(@NotNull Disposable disposable) {
    Disposer.register(getTestRootDisposable(), disposable);
  }

  /**
   * Adds the Groovy 2.4 library to {@code to}, and waits for the indexes.
   */
  public void addGroovyLibrary(final Module to) {
    GroovyProjectDescriptors.LIB_GROOVY_2_4.addTo(to);
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());
  }

  /**
   * Replaces the source root of the main module with the source root {@code src} and the test root {@code tests}.
   */
  public void setupTestSources() {
    try {
      WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<Object, IOException>)() -> {
        final ModuleRootManager rootManager = ModuleRootManager.getInstance(getModule());
        final ModifiableRootModel rootModel = rootManager.getModifiableModel();
        final ContentEntry entry = rootModel.getContentEntries()[0];
        entry.removeSourceFolder(entry.getSourceFolders()[0]);
          entry.addSourceFolder(myFixture.getTempDirFixture().findOrCreateDir("src"), false);
          entry.addSourceFolder(myFixture.getTempDirFixture().findOrCreateDir("tests"), true);
        rootModel.commit();
        return null;
      });
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public Module addDependentModule() {
    Module module = addModule("dependent", true);
    ModuleRootModificationUtil.addDependency(module, getModule());
    return module;
  }

  public Module addModule(final String name, final boolean withSource) {
    try {
      return WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<Module, IOException>)() -> {
          final VirtualFile depRoot = myFixture.getTempDirFixture().findOrCreateDir(name);

          final ModifiableModuleModel moduleModel = ModuleManager.getInstance(getProject()).getModifiableModel();
          String moduleName = moduleModel.newModule(depRoot.getPath() + "/" + name + ".iml", JavaModuleType.getModuleType().getId()).getName();
          moduleModel.commit();

          final Module dep = ModuleManager.getInstance(getProject()).findModuleByName(moduleName);
          ModuleRootModificationUtil.setModuleSdk(dep, ModuleRootManager.getInstance(getModule()).getSdk());
          if (withSource) {
            PsiTestUtil.addSourceRoot(dep, depRoot);
          }
          else {
            PsiTestUtil.addContentRoot(dep, depRoot);
          }

          IdeaTestUtil.setModuleLanguageLevel(dep, LanguageLevelUtil.getCustomLanguageLevel(getModule()));

          return dep;
      });
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public void deleteClassFile(final String className) throws IOException {
    myCompilerTester.deleteClassFile(className);
  }

  public @Nullable File findClassFile(String className) {
    return findClassFile(className, getModule());
  }

  public @Nullable File findClassFile(String className, Module module) {
    return myCompilerTester.findClassFile(className, module);
  }

  public void touch(VirtualFile file) throws IOException {
    myCompilerTester.touch(file);
  }

  public void setFileText(final PsiFile file, final String barText) throws IOException {
    myCompilerTester.setFileText(file, barText);
  }

  public void setFileName(final PsiFile bar, final String name) {
    myCompilerTester.setFileName(bar, name);
  }

  public List<CompilerMessage> make() {
    return myCompilerTester.make();
  }

  public List<CompilerMessage> rebuild() {
    return myCompilerTester.rebuild();
  }

  public List<CompilerMessage> compileModule(final Module module) {
    return myCompilerTester.compileModule(module);
  }

  public List<CompilerMessage> compileFiles(final VirtualFile... files) {
    return myCompilerTester.compileFiles(files);
  }

  public void assertOutput(String className, String output) throws ExecutionException {
    assertOutput(className, output, getModule());
  }

  public void assertOutput(String className, String expected, final Module module) throws ExecutionException {
    final StringBuffer sb = new StringBuffer();
    ProcessHandler process = runProcess(className, module, DefaultRunExecutor.class, new ProcessListener() {
      @Override
      public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
        if (!ProcessOutputType.isSystem(outputType)) {
          sb.append(event.getText());
        }
      }
    }, ProgramRunner.PROGRAM_RUNNER_EP.findExtension(DefaultJavaProgramRunner.class));
    process.waitFor();
    String[] lines = StringUtil.splitByLines(StringUtil.convertLineSeparators(sb.toString().trim()));
    String result = Stream.of(lines).filter(line -> {
      return !StringUtil.containsIgnoreCase(line, "illegal") &&
             !line.contains("consider reporting this to the maintainers of org.codehaus.groovy.reflection.CachedClass") &&
             !line.startsWith("Picked up ");
    }).collect(Collectors.joining("\n"));
    assertEquals(expected.trim(), result);
  }

  public ProcessHandler runProcess(String className, Module module,
                                   Class<? extends Executor> executorClass,
                                   ProcessListener listener,
                                   ProgramRunner runner) throws ExecutionException {
    final ApplicationConfiguration configuration = createApplicationConfiguration(className, module);
    return runConfiguration(executorClass, listener, configuration, runner);
  }

  public ApplicationConfiguration createApplicationConfiguration(String className, Module module) {
    final ApplicationConfiguration configuration = new ApplicationConfiguration("app", getProject());
    configuration.setModule(module);
    configuration.setMainClassName(className);
    return configuration;
  }

  public GroovyScriptRunConfiguration createScriptConfiguration(String scriptPath, Module module) {
    final GroovyScriptRunConfiguration configuration =
      new GroovyScriptRunConfiguration("app", getProject(), GroovyScriptRunConfigurationType.getInstance().getConfigurationFactories()[0]);
    configuration.setModule(module);
    configuration.setScriptPath(scriptPath);
    return configuration;
  }

  /**
   * Starts {@code configuration} with the executor {@code executorClass}, and returns the process handler after the process starts.
   */
  public ProcessHandler runConfiguration(Class<? extends Executor> executorClass,
                                         final ProcessListener listener,
                                         RunProfile configuration,
                                         ProgramRunner runner) throws ExecutionException {
    final Executor executor = Extensions.findExtension(Executor.EXECUTOR_EXTENSION_NAME, executorClass);
    ExecutionEnvironmentBuilder builder = new ExecutionEnvironmentBuilder(getProject(), executor).runProfile(configuration);
    if (runner != null) {
      builder.runner(runner);
    }

    Semaphore semaphore = new Semaphore();
    semaphore.down();
    AtomicReference<ProcessHandler> processHandler = new AtomicReference<>();

    ExecutionEnvironment environment = builder.build(descriptor -> {
      if (descriptor == null) {
        throw new AssertionError("Null descriptor!");
      }
      disposeOnTearDown(descriptor);
      final ProcessHandler handler = descriptor.getProcessHandler();
      assertNotNull(handler);
      handler.addProcessListener(listener);
      processHandler.set(handler);
      semaphore.up();
    });

    EdtTestUtil.runInEdtAndWait(() -> environment.getRunner().execute(environment));
    if (!semaphore.waitFor(20000)) {
      throw new AssertionError("Process took too long");
    }
    return processHandler.get();
  }

  public static void shouldFail(List<CompilerMessage> messages) {
    assertTrue(ContainerUtil.exists(messages, m -> m.getCategory().equals(CompilerMessageCategory.ERROR)));
  }

  public static void shouldSucceed(List<CompilerMessage> messages) {
    assertFalse(ContainerUtil.exists(messages, m -> m.getCategory().equals(CompilerMessageCategory.ERROR)));
  }
}
