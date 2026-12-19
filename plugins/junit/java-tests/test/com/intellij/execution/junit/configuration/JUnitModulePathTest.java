// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.configuration;

import com.intellij.codeInsight.TestFrameworks;
import com.intellij.execution.JavaTestFrameworkRunnableState;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.ParamsGroup;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.junit.TestObject;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.rt.junit.JUnitStarter;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.PathsList;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.jps.model.java.JavaSourceRootType;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.testDataPath;
import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JUnitModulePathTest {
  private final TestFixture<ConfigurationTestFixture> fixture =
    configurationTestFixture(ConfigurationTestFixture.Options.configuration().withTestDataPath(testDataPath()));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
  }

  @Test
  public void testModuleInfoInProductionNonModularizedJunit() throws Exception {
    Module module = myFixture.createEmptyModule();
    JpsMavenRepositoryLibraryDescriptor nonModularizedJupiterDescription =
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.3.0");
    JUnitConfiguration configuration = setupConfiguration(nonModularizedJupiterDescription, "modulePath/prod1", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--patch-module m1=" + CompilerModuleExtension.getInstance(module).getCompilerOutputPathForTests().getPath() +
                          " --add-reads m1=ALL-UNNAMED" +
                          " --add-opens m1/p=ALL-UNNAMED" +
                          " --add-modules m1", moduleOptions.getParametersList().getParametersString());

    checkLibrariesOnPathList(module, params4Tests.getClassPath());

    //production module output is on the module path
    PathsList modulePath = params4Tests.getModulePath();
    assertTrue(modulePath.getPathList().contains(getCompilerOutputPath(module)), "module path: " + modulePath.getPathsString());
  }

  @Test
  public void testModuleInfoInProductionModularizedJUnit() throws Exception {
    Module module = myFixture.createEmptyModule();
    JUnitConfiguration configuration = setupConfiguration(
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-engine", "5.5.2"),
      "modulePath/prod1", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    // m1 has no 'requires' → getAllRequires is empty → the first opens are only for ALL-UNNAMED;
    // appendJUnitLauncherClasses adds the launcher, and the reads and the opens for the modules of the launcher graph
    assertEquals("--patch-module m1=" + CompilerModuleExtension.getInstance(module).getCompilerOutputPathForTests().getPath() +
                 " --add-reads m1=ALL-UNNAMED" +
                 " --add-opens m1/p=ALL-UNNAMED" +
                 " --add-modules m1" +
                 " --add-modules org.junit.platform.launcher" +
                 " --add-reads m1=" + "org.apiguardian.api,org.junit.jupiter.api,org.junit.jupiter.engine," +
                                "org.junit.platform.commons,org.junit.platform.engine,org.junit.platform.launcher," +
                                "org.opentest4j" +
                 " --add-opens m1/p=" + "org.apiguardian.api,org.junit.jupiter.api,org.junit.jupiter.engine," +
                                "org.junit.platform.commons,org.junit.platform.engine,org.junit.platform.launcher," +
                                "org.opentest4j", moduleOptions.getParametersList().getParametersString());

    PathsList modulePath = params4Tests.getModulePath();
    //production module output is on the module path
    assertTrue(modulePath.getPathList().contains(getCompilerOutputPath(module)), "module path: " + modulePath.getPathsString());
    // engine is moved to module path when isModularized=true to avoid unnamed-module split
    assertTrue(ContainerUtil.exists(modulePath.getPathList(), p -> p.contains("junit-jupiter-engine")), "engine should be on module path: " + modulePath.getPathsString());
    //test output on the classpath
    assertFalse(modulePath.getPathList().contains(getCompilerOutputPath(module, true)), "module path: " + modulePath.getPathsString());
  }

  @Test
  public void testModuleInfoInProductionModularizedJUnitNoEngineDependency() throws Exception {
    doTestModuleInfoInProductionModularizedJUnit(
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.5.2"));
  }

  private void doTestModuleInfoInProductionModularizedJUnit(JpsMavenRepositoryLibraryDescriptor modularizedJupiterDescription)
    throws Exception {
    Module module = myFixture.createEmptyModule();
    JUnitConfiguration configuration = setupConfiguration(modularizedJupiterDescription, "modulePath/prod1", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--patch-module m1=" + CompilerModuleExtension.getInstance(module).getCompilerOutputPathForTests().getPath() +
                 " --add-reads m1=ALL-UNNAMED" +
                 " --add-opens m1/p=ALL-UNNAMED" +
                 " --add-modules m1" +
                 " --add-modules org.junit.platform.launcher" +
                 " --add-reads m1=" + "org.apiguardian.api,org.junit.jupiter.api,org.junit.jupiter.engine," +
                                "org.junit.platform.commons,org.junit.platform.engine,org.junit.platform.launcher," +
                                "org.opentest4j" +
                 " --add-opens m1/p=" + "org.apiguardian.api,org.junit.jupiter.api,org.junit.jupiter.engine," +
                                "org.junit.platform.commons,org.junit.platform.engine,org.junit.platform.launcher," +
                                "org.opentest4j", moduleOptions.getParametersList().getParametersString());

    checkLibrariesOnPathList(module, params4Tests.getClassPath());

    //production module output is on the module path
    PathsList modulePath = params4Tests.getModulePath();
    assertTrue(modulePath.getPathList().contains(getCompilerOutputPath(module)), "module path: " + modulePath.getPathsString());

    //test output on the classpath
    assertFalse(modulePath.getPathList().contains(getCompilerOutputPath(module, true)), "module path: " + modulePath.getPathsString());
  }

  @Test
  public void testModuleInfoInProductionOfLaterJava() throws Exception {
    Module module = myFixture.createEmptyModule();
    // the class file version of out/production/module-info.class is later than the version that the IDE runtime reads
    JUnitConfiguration configuration = setupConfiguration(
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-engine", "5.5.2"),
      "modulePath/prodLaterJava", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--patch-module m1=" + CompilerModuleExtension.getInstance(module).getCompilerOutputPathForTests().getPath() +
                 " --add-reads m1=ALL-UNNAMED" +
                 " --add-opens m1/p=ALL-UNNAMED" +
                 " --add-modules m1" +
                 " --add-modules org.junit.platform.launcher" +
                 " --add-reads m1=" + "org.apiguardian.api,org.junit.jupiter.api,org.junit.jupiter.engine," +
                                "org.junit.platform.commons,org.junit.platform.engine,org.junit.platform.launcher," +
                                "org.opentest4j" +
                 " --add-opens m1/p=" + "org.apiguardian.api,org.junit.jupiter.api,org.junit.jupiter.engine," +
                                "org.junit.platform.commons,org.junit.platform.engine,org.junit.platform.launcher," +
                                "org.opentest4j", moduleOptions.getParametersList().getParametersString());
  }

  @Test
  public void testPatternOpensPackagesOfSelectedClasses() throws Exception {
    Module module = myFixture.createEmptyModule();
    setupConfiguration(new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.3.0"), "modulePath/prod1", module);
    JUnitConfiguration configuration = createPatternConfiguration(module, "p.MyTest", "p.MyTest,foo");
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--patch-module m1=" + CompilerModuleExtension.getInstance(module).getCompilerOutputPathForTests().getPath() +
                 " --add-reads m1=ALL-UNNAMED" +
                 " --add-opens m1/p=ALL-UNNAMED" +
                 " --add-modules m1", moduleOptions.getParametersList().getParametersString());
  }

  @Test
  public void testRegexPatternOpensAllPackages() throws Exception {
    Module module = myFixture.createEmptyModule();
    setupConfiguration(new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.3.0"), "modulePath/prod1", module);
    JUnitConfiguration configuration = createPatternConfiguration(module, "p.MyTest", ".*Test");
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertThat(moduleOptions.getParametersList().getList()).contains("m1/p=ALL-UNNAMED", "m1/q=ALL-UNNAMED");
  }

  private static void checkLibrariesOnPathList(Module module, PathsList classPath) {
    Arrays.stream(
      OrderEnumerator.orderEntries(module).withoutModuleSourceEntries()
        .withoutDepModules()
        .withoutSdk()
        .recursively().exportedOnly().classes().usingCache().getRoots())
      .map(f -> PathUtil.getLocalPath(JarFileSystem.getInstance().getVirtualFileForJar(f)))
      .forEach(path -> assertTrue(classPath.getPathList().contains(path), "path " + path + " is located on the classpath: " + classPath.getPathsString()));
  }

  @Test
  public void testNonModularizedProject() throws Exception {
    Module module = myFixture.createEmptyModule();
    JUnitConfiguration configuration = setupConfiguration(new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.5.2"),
                                                          "modulePath/prod1", module);
    ModuleRootModificationUtil.updateModel(module, model -> {
      ContentEntry entry = model.getContentEntries()[0];
      entry.removeSourceFolder(entry.getSourceFolders(JavaSourceRootType.SOURCE).getFirst());
    });
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    assertThat(params4Tests.getModulePath().getPathList()).isEmpty();
    assertFalse(params4Tests.getVMParametersList().getParametersString().contains("--add-modules"));
  }

  @Test
  public void testModuleInfoInTestNonModularizedJunit() throws Exception {
    Module module = myFixture.createEmptyModule();
    JpsMavenRepositoryLibraryDescriptor nonModularizedJupiterDescription =
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.3.0");
    JUnitConfiguration configuration = setupConfiguration(nonModularizedJupiterDescription, "modulePath/test1", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--add-modules m1", moduleOptions.getParametersList().getParametersString());

    PathsList modulePath = params4Tests.getModulePath();

    assertTrue(ContainerUtil.exists(modulePath.getPathList(), filePath -> filePath.contains("junit-jupiter-api")), "module path: " + modulePath.getPathsString());
    //production module output is not on the module path
    assertFalse(modulePath.getPathList().contains(getCompilerOutputPath(module)), "module path: " + modulePath.getPathsString());
    //test module output is on the module path
    assertTrue(modulePath.getPathList().contains(getCompilerOutputPath(module, true)), "module path: " + modulePath.getPathsString());
    assertThat(modulePath.getPathList()).hasSize(2);

    //launcher should be put on the classpath
    assertTrue(ContainerUtil.exists(params4Tests.getClassPath().getPathList(), filePath -> filePath.contains("launcher")));
  }

  @Test
  public void testModuleInfoInTestModularizedJunit() throws Exception {
    Module module = myFixture.createEmptyModule();
    JpsMavenRepositoryLibraryDescriptor nonModularizedJupiterDescription =
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "5.5.2");
    JUnitConfiguration configuration = setupConfiguration(nonModularizedJupiterDescription, "modulePath/test1", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--add-modules m1" +
                          " --add-modules org.junit.platform.launcher", moduleOptions.getParametersList().getParametersString());

    PathsList classPath = params4Tests.getClassPath();
    assertThat(classPath.getPathList()).contains(TestObject.getJUnitRtPath().getPath());
    assertThat(classPath.getPathList()).contains(TestObject.getJUnitRtFile(JUnitStarter.JUNIT5_PARAMETER).getPath());

    PathsList modulePath = params4Tests.getModulePath();
    checkLibrariesOnPathList(module, modulePath);
    //production module output is not on the module path
    List<String> modulePathList = modulePath.getPathList();
    assertFalse(modulePathList.contains(getCompilerOutputPath(module)), "module path: " + modulePath.getPathsString());
    //test module output is on the module path
    assertTrue(modulePathList.contains(getCompilerOutputPath(module, true)), "module path: " + modulePath.getPathsString());
    assertTrue(ContainerUtil.exists(modulePathList, filePath -> filePath.contains("launcher")));
  }
  
  @Test
  public void testModuleInfoInTestModularizedJunitDependencyOnAnotherModule() throws Exception {
    Module module1 = myFixture.createEmptyModule();
    setupModule("modulePath/prod1", module1);
    Module module = myFixture.createEmptyModule();
    ModuleRootModificationUtil.updateModel(module, model -> {
      model.addModuleOrderEntry(module1);
    });
    JpsMavenRepositoryLibraryDescriptor nonModularizedJupiterDescription =
      new JpsMavenRepositoryLibraryDescriptor("org.junit.jupiter", "junit-jupiter-api", "6.0.0");
    JUnitConfiguration configuration = setupConfiguration(nonModularizedJupiterDescription, "modulePath/test2", module);
    JavaParameters params4Tests = configuration.getTestObject().createJavaParameters4Tests();
    ParamsGroup moduleOptions = JavaTestFrameworkRunnableState.getJigsawOptions(params4Tests);
    assertNotNull(moduleOptions);
    assertEquals("--add-modules m2" +
                          " --add-modules org.junit.platform.launcher", moduleOptions.getParametersList().getParametersString());

    PathsList classPath = params4Tests.getClassPath();
    assertThat(classPath.getPathList()).contains(TestObject.getJUnitRtPath().getPath());
    assertThat(classPath.getPathList()).contains(TestObject.getJUnitRtFile(JUnitStarter.JUNIT6_PARAMETER).getPath());

    PathsList modulePath = params4Tests.getModulePath();
    checkLibrariesOnPathList(module, modulePath);
    List<String> modulePathList = modulePath.getPathList();
    assertFalse(modulePathList.contains(getCompilerOutputPath(module)), "module path: " + modulePath.getPathsString());
    assertTrue(modulePathList.contains(getCompilerOutputPath(module1)), "module path: " + modulePath.getPathsString());
    //test module output is on the module path
    assertTrue(modulePathList.contains(getCompilerOutputPath(module, true)), "module path: " + modulePath.getPathsString());
    assertTrue(ContainerUtil.exists(modulePathList, filePath -> filePath.contains("launcher")));
  }

  private JUnitConfiguration setupConfiguration(JpsMavenRepositoryLibraryDescriptor libraryDescriptor, String sources, Module module) throws Exception {
    setupModule(sources, module);
    TestFrameworkIntegrationUtil.addMavenLibs(module, libraryDescriptor);

    Sdk mockJdk = IdeaTestUtil.getMockJdk9();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(mockJdk, myFixture.getTestRootDisposable()));
    ModuleRootModificationUtil.setModuleSdk(module, mockJdk);

    PsiClass aClass = myFixture.findClass(module, "p.MyTest");
    assertNotNull(aClass);
    assertNotNull(ReadAction.computeBlocking(() -> TestFrameworks.detectFramework(aClass)));

    return myFixture.createConfiguration(aClass);
  }

  private JUnitConfiguration createPatternConfiguration(Module module, String... patterns) {
    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    configuration.getPersistentData().setPatterns(ContainerUtil.newLinkedHashSet(patterns));
    configuration.setModule(module);
    return configuration;
  }

  private void setupModule(String sources, Module module) {
    VirtualFile contentRoot = myFixture.findFile(sources);
    ModuleRootModificationUtil.updateModel(module, model -> {
      ContentEntry contentEntry = model.addContentEntry(contentRoot);
      contentEntry.addSourceFolder(contentRoot.getUrl() + "/src", false);
      contentEntry.addSourceFolder(contentRoot.getUrl() + "/test", true);

      CompilerModuleExtension moduleExtension = model.getModuleExtension(CompilerModuleExtension.class);
      moduleExtension.inheritCompilerOutputPath(false);
      moduleExtension.setCompilerOutputPath(contentRoot.findFileByRelativePath("out/production"));
      moduleExtension.setCompilerOutputPathForTests(contentRoot.findFileByRelativePath("out/test"));
    });
  }

  private static String getCompilerOutputPath(Module module) {
    return getCompilerOutputPath(module, false);
  }

  private static String getCompilerOutputPath(Module module, boolean forTests) {
    CompilerModuleExtension moduleExtension = CompilerModuleExtension.getInstance(module);
    return PathUtil.getLocalPath(forTests ? moduleExtension.getCompilerOutputPathForTests()
                                          : moduleExtension.getCompilerOutputPath());
  }

}
