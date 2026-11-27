// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.JavaTestUtil;
import com.intellij.compiler.CompilerConfiguration;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.compiler.options.ExcludeEntryDescription;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.PathsList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ApplicationModulePathTest {
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(ConfigurationTestFixture.Options.configuration());
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  @Test
  public void testAdditionalModules() throws Exception {
    ApplicationConfiguration configuration = setupConfiguration(myFixture.getTestName(true), myFixture.getModule());
    configuration.setVMParameters("--add-modules java.se,java.xml.bind");
    ExecutionEnvironment environment =
      ExecutionEnvironmentBuilder.create(myFixture.getProject(), DefaultRunExecutor.getRunExecutorInstance(), configuration).build();
    Disposer.register(myFixture.getTestRootDisposable(), environment);
    JavaParameters params4Tests =
      new ApplicationConfiguration.JavaApplicationCommandLineState<>(configuration, environment).createJavaParameters4Test();

    PathsList modulePath = params4Tests.getModulePath();
    assertTrue(modulePath.getPathList().contains(getCompilerOutputPath(myFixture.getModule())),
               "module path: " + modulePath.getPathsString());
    //this module and se & xml.bind
    assertThat(modulePath.getPathList()).hasSize(3);

    assertEquals("additional.modules", params4Tests.getModuleName());
    String commandLine = params4Tests.toCommandLine().getCommandLineString();

    assertTrue(commandLine.contains("-m additional.modules/p.Main") || commandLine.contains("--module additional.modules/p.Main"),
               "Command line should contain the module name flag (-m or --module) with the correct module name");
    assertTrue(commandLine.contains("--add-modules java.se,java.xml.bind"),
               "Command line should contain the added modules: --add-modules java.se,java.xml.bind");
    assertTrue(commandLine.contains("-p") || commandLine.contains("--module-path"),
               "Command line should contain the module path flag (-p or --module-path)");
  }

  @Test
  public void testServices() throws ExecutionException {
    Module module2 = myFixture.createEmptyModule();
    setupModule(myFixture.getTestName(true) + "/dep", module2, myFixture.getTestRootDisposable());

    Module module3 = myFixture.createEmptyModule();
    setupModule(myFixture.getTestName(true) + "/dep1", module3, myFixture.getTestRootDisposable());

    ApplicationConfiguration configuration = setupConfiguration(myFixture.getTestName(true), myFixture.getModule());
    ModuleRootModificationUtil.updateModel(myFixture.getModule(), model -> model.addModuleOrderEntry(module2));
    ModuleRootModificationUtil.updateModel(module2, model -> model.addModuleOrderEntry(module3));

    ExecutionEnvironment environment =
      ExecutionEnvironmentBuilder.create(myFixture.getProject(), DefaultRunExecutor.getRunExecutorInstance(), configuration).build();
    Disposer.register(myFixture.getTestRootDisposable(), environment);
    JavaParameters params4Tests =
      new ApplicationConfiguration.JavaApplicationCommandLineState<>(configuration, environment).createJavaParameters4Test();

    PathsList modulePath = params4Tests.getModulePath();
    assertThat(modulePath.getPathList()).hasSize(3);
  }

  @Test
  public void testExcludedModuleInfo() throws ExecutionException {
    ApplicationConfiguration configuration = setupConfiguration(myFixture.getTestName(true), myFixture.getModule());

    VirtualFile moduleInfoFile = getContentRoot(myFixture.getTestName(true))
      .findFileByRelativePath("src/module-info.java");
    assertNotNull(moduleInfoFile, "The file 'src/module-info.java' should exist");

    CompilerConfiguration compilerConfiguration = CompilerConfiguration.getInstance(myFixture.getProject());
    ExcludeEntryDescription excludeEntry = new ExcludeEntryDescription(moduleInfoFile, true, false, myFixture.getProject());
    WriteAction.runAndWait(() -> compilerConfiguration.getExcludedEntriesConfiguration().addExcludeEntryDescription(excludeEntry));

    ExecutionEnvironment environment =
      ExecutionEnvironmentBuilder.create(myFixture.getProject(), DefaultRunExecutor.getRunExecutorInstance(), configuration).build();
    Disposer.register(myFixture.getTestRootDisposable(), environment);
    JavaParameters params4Tests =
      new ApplicationConfiguration.JavaApplicationCommandLineState<>(configuration, environment).createJavaParameters4Test();

    assertNull(params4Tests.getModuleName(), "The module name should be empty");
    String commandLine = params4Tests.toCommandLine().getCommandLineString();

    assertTrue(!commandLine.contains("-m") && !commandLine.contains("--module"),
               "The command line should not contain the module name flag (-m or --module)");
    assertTrue(!commandLine.contains("-p") && !commandLine.contains("--module-path"),
               "The command line should not contain the module path flag (-p or --module-path)");
  }

  @Test
  public void testLightModule() throws ExecutionException {
    ApplicationConfiguration configuration = setupConfiguration(myFixture.getTestName(true), myFixture.getModule());
    configuration.setMainClassName("my.test.launcher.Launcher");

    VirtualFile moduleInfoFile = getContentRoot(myFixture.getTestName(true))
      .findFileByRelativePath("src/module-info.java");
    assertNotNull(moduleInfoFile, "The file 'src/module-info.java' should exist");

    CompilerConfiguration compilerConfiguration = CompilerConfiguration.getInstance(myFixture.getProject());
    ExcludeEntryDescription excludeEntry = new ExcludeEntryDescription(moduleInfoFile, true, false, myFixture.getProject());
    WriteAction.runAndWait(() -> compilerConfiguration.getExcludedEntriesConfiguration().addExcludeEntryDescription(excludeEntry));

    ExecutionEnvironment environment =
      ExecutionEnvironmentBuilder.create(myFixture.getProject(), DefaultRunExecutor.getRunExecutorInstance(), configuration).build();
    Disposer.register(myFixture.getTestRootDisposable(), environment);
    JavaParameters params4Tests = new ApplicationConfiguration.JavaApplicationCommandLineState<>(configuration, environment)
      .createJavaParameters4Test();

    String commandLine = params4Tests.toCommandLine().getCommandLineString();

    assertEquals("my.test.launcher", params4Tests.getModuleName());
    assertTrue(commandLine.contains("-m my.test.launcher/my.test.launcher.Launcher"), "The command line should contain the launcher from a light module");
  }

  @Test
  public void testDisabledModulePath() throws ExecutionException {
    ApplicationConfiguration configuration = setupConfiguration("additionalModules", myFixture.getModule());
    configuration.setUseModulePath(false);
    ExecutionEnvironment environment =
      ExecutionEnvironmentBuilder.create(myFixture.getProject(), DefaultRunExecutor.getRunExecutorInstance(), configuration).build();
    Disposer.register(myFixture.getTestRootDisposable(), environment);
    JavaParameters params4Tests =
      new ApplicationConfiguration.JavaApplicationCommandLineState<>(configuration, environment).createJavaParameters4Test();

    assertThat(params4Tests.getModulePath().getPathList()).as("Module path should be empty when isUseModulePath is false").isEmpty();
    assertNull(params4Tests.getModuleName(), "Module name should be null when isUseModulePath is false");
    String commandLine = params4Tests.toCommandLine().getCommandLineString();
    assertFalse(commandLine.contains("-p ") || commandLine.contains("--module-path"),
                "Command line should not contain --module-path when isUseModulePath is false");
  }

  private ApplicationConfiguration setupConfiguration(String sources, Module module) {
    setupModule(sources, module, myFixture.getTestRootDisposable());


    PsiClass aClass = myFixture.findClass(module, "p.Main");
    assertNotNull(aClass);

    return myFixture.createConfiguration(aClass);
  }

  private static void setupModule(String sources, Module module, Disposable parentDisposable) {
    VirtualFile contentRoot = getContentRoot(sources);
    ModuleRootModificationUtil.updateModel(module, model -> {
      ContentEntry contentEntry = model.addContentEntry(contentRoot);
      contentEntry.addSourceFolder(contentRoot.getUrl() + "/src", false);

      VirtualFile libDir = contentRoot.findChild("lib");
      if (libDir != null) {
        List<String> lib = new ArrayList<>();
        for (VirtualFile jar : libDir.getChildren()) {
          if (jar.isDirectory() || !jar.getName().endsWith(".jar")) continue;
          lib.add(VfsUtil.getUrlForLibraryRoot(jar.toNioPath()));
        }

        ModuleRootModificationUtil.addModuleLibrary(module, "lib", lib, List.of());
      }

      CompilerModuleExtension moduleExtension = model.getModuleExtension(CompilerModuleExtension.class);
      moduleExtension.inheritCompilerOutputPath(false);
      moduleExtension.setCompilerOutputPath(contentRoot.findFileByRelativePath("out/production"));
    });
    Sdk jdk9 = IdeaTestUtil.getMockJdk9();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk9, parentDisposable));
    ModuleRootModificationUtil.setModuleSdk(module, jdk9);
    IndexingTestUtil.waitUntilIndexesAreReady(module.getProject());
  }

  protected static VirtualFile getContentRoot(String path) {
    String filePath = JavaTestUtil.getJavaTestDataPath() + File.separator + "application" + File.separator + "modulePath" +
                      File.separator + path;
    return StandardFileSystems.local().findFileByPath(filePath.replace(File.separatorChar, '/'));
  }

  private static String getCompilerOutputPath(Module module) {
    return PathUtil.getLocalPath(CompilerModuleExtension.getInstance(module).getCompilerOutputPath());
  }
}
