// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.application.options.PathMacrosImpl;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.execution.Location;
import com.intellij.execution.PsiLocation;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.actions.ConfigurationFromContext;
import com.intellij.execution.actions.RunConfigurationProducer;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.JUnitUtil;
import com.intellij.execution.testframework.AbstractJavaTestConfigurationProducer;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.application.PathMacros;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.compiler.CompilerMessageCategory;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.project.IntelliJProjectConfiguration;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.CompilerTester;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.TemporaryDirectory;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThrowableConsumer;
import com.theoryinpractice.testng.configuration.TestNGConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A heavy Java project for the run configuration tests and the test framework integration tests.
 * <p>
 * Each test gets a new file-based project with one main module.
 * The project and the main module get the name of the test method.
 * The JDK and the language level come from {@link Options}.
 * The helpers create more modules from the test data, find classes and create run configurations from the PSI.
 * <p>
 * With {@link Options#compiling}, the setup also sets up the main module with {@link Options#withSetUpModule}
 * and then rebuilds it with {@link CompilerTester}. The teardown disposes the compiler tester.
 * <p>
 * Call a member from the test thread. The PSI reads of a member run in a read action.
 * Create the fixture with {@link #configurationTestFixture(Options)} and declare it as an instance field.
 */
@TestOnly
public class ConfigurationTestFixture extends HeavyJavaCodeInsightFixture {
  /**
   * The options of a {@link ConfigurationTestFixture}. Create them with {@link #configuration()} or {@link #compiling}.
   */
  public static final class Options {
    private String testDataPath = "";
    private Supplier<Sdk> testProjectJdk = () -> IdeaTestUtil.getMockJdk17();
    private LanguageLevel languageLevel = LanguageLevel.JDK_1_6;
    private @Nullable Function<String, String> testContentRoot;
    private @Nullable ThrowableConsumer<ConfigurationTestFixture, Exception> setUpModule;

    private Options() {
    }

    /**
     * The options of a configuration test: the mock JDK 1.7 and the language level 1.6.
     */
    public static @NotNull Options configuration() {
      return new Options();
    }

    /**
     * The options of a compiling integration test: the mock JDK 1.8 and the language level 1.8.
     * {@code testContentRoot} gets the test name without the {@code test} prefix and with a lowercase first letter,
     * and returns the URL of the content root of the main module.
     */
    public static @NotNull Options compiling(@NotNull Function<String, String> testContentRoot) {
      Options options = new Options();
      options.testContentRoot = testContentRoot;
      options.testProjectJdk = () -> IdeaTestUtil.getMockJdk18();
      options.languageLevel = LanguageLevel.JDK_1_8;
      return options;
    }

    /**
     * The prefix of the paths of {@link #findFile}. The default is an empty path.
     */
    public @NotNull Options withTestDataPath(@NotNull String path) {
      testDataPath = path;
      return this;
    }

    /**
     * The JDK of each module.
     */
    public @NotNull Options withTestProjectJdk(@NotNull Supplier<Sdk> jdk) {
      testProjectJdk = jdk;
      return this;
    }

    /**
     * The language level of the project.
     */
    public @NotNull Options withLanguageLevel(@NotNull LanguageLevel level) {
      languageLevel = level;
      return this;
    }

    /**
     * Sets up the main module of a compiling test before the rebuild.
     * The default is {@link #setUpDefaultModule()}. An action that also needs the default calls it first.
     */
    public @NotNull Options withSetUpModule(@NotNull ThrowableConsumer<ConfigurationTestFixture, Exception> action) {
      setUpModule = action;
      return this;
    }
  }

  private final Options myOptions;
  private final List<Module> myModulesToDispose = new ArrayList<>();
  private @Nullable Path myTempDir;
  private @Nullable CompilerTester myCompilerTester;

  protected ConfigurationTestFixture(@NotNull Context context, @NotNull Options options) {
    super(context, options.testDataPath);
    myOptions = options;
  }

  /**
   * Creates a {@link ConfigurationTestFixture} with a new project for each test. Declare it as an instance field.
   */
  public static @NotNull TestFixture<ConfigurationTestFixture> configurationTestFixture(@NotNull Options options) {
    return heavyJavaCodeInsightTestNamedSubFixture("configurationTestFixture", false,
                                                   context -> new ConfigurationTestFixture(context, options));
  }

  @Override
  protected @NotNull Sdk getTestProjectJdk() {
    return myOptions.testProjectJdk.get();
  }

  @Override
  protected @NotNull LanguageLevel getProjectLanguageLevel() {
    return myOptions.languageLevel;
  }

  @Override
  protected void setUp() {
    super.setUp();
    if (myOptions.testContentRoot != null) {
      try {
        if (myOptions.setUpModule == null) {
          setUpDefaultModule();
        }
        else {
          myOptions.setUpModule.consume(this);
        }
        rebuild();
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    }
  }

  @Override
  protected void tearDown() {
    RunAll.runAll(
      () -> {
        if (myCompilerTester != null) {
          myCompilerTester.tearDown();
          myCompilerTester = null;
        }
      },
      () -> myModulesToDispose.clear(),
      () -> super.tearDown()
    );
  }

  /**
   * The URL of the content root of the main module of a compiling test, from {@link Options#compiling}.
   */
  public @NotNull String getTestContentRoot() {
    Function<String, String> root = myOptions.testContentRoot;
    if (root == null) throw new IllegalStateException("Not a compiling test: set Options.compiling");
    return root.apply(getTestName(true));
  }

  /**
   * Adds the content root and its {@code test} directory as a test source root of the main module.
   */
  public void setUpDefaultModule() {
    String contentRoot = getTestContentRoot();
    ModuleRootModificationUtil.updateModel(getModule(), model -> {
      model.addContentEntry(contentRoot).addSourceFolder(contentRoot + "/test", true);
    });
  }

  private void rebuild() throws Exception {
    PathMacros pathMacros = PathMacros.getInstance();
    String oldMacroValue = pathMacros.getValue(PathMacrosImpl.MAVEN_REPOSITORY);
    pathMacros.setMacro(PathMacrosImpl.MAVEN_REPOSITORY, getDefaultMavenRepositoryPath());
    try {
      myCompilerTester = new CompilerTester(getModule());
      String errors = myCompilerTester.rebuild().stream()
        .filter(message -> message.getCategory() == CompilerMessageCategory.ERROR)
        .map(message -> message.toString())
        .collect(Collectors.joining("\n"));
      if (!errors.isEmpty()) {
        Path optionDir = PathManager.getConfigDir().resolve("options");
        throw new AssertionError(errors + getConfigFile("jdk.table.xml", optionDir) + getConfigFile("path.macros.xml", optionDir));
      }
    }
    finally {
      pathMacros.setMacro(PathMacrosImpl.MAVEN_REPOSITORY, oldMacroValue);
    }
  }

  private static @NotNull String getConfigFile(@NotNull String name, @NotNull Path optionDir) throws IOException {
    try {
      return "\n---\n" + name + " content: " + Files.readString(optionDir.resolve(name)) + "\n---\n";
    }
    catch (NoSuchFileException e) {
      return name + " doesn't exist";
    }
  }

  private static String getDefaultMavenRepositoryPath() {
    String root = System.getProperty("user.home", null);
    return (root == null ? Paths.get(".m2") : Paths.get(root, ".m2")).resolve("repository").toAbsolutePath().toString();
  }

  /**
   * A new directory of the test for the temporary modules and sources.
   */
  public @NotNull Path getTempDir() {
    Path dir = myTempDir;
    if (dir == null) {
      dir = createTempVirtualDir().toNioPath();
      myTempDir = dir;
    }
    return dir;
  }

  public void addModule(String path) {
    addModule(path, true);
  }

  public void addModule(String path, boolean addSource) {
    VirtualFile module1Content = findFile(path);
    createModule(module1Content, addSource);
  }

  public void createModule(VirtualFile module1Content, boolean addSource) {
    createModule(module1Content,
                 addSource,
                 "JUnit4",
                 IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4"));
  }

  public void createModule(VirtualFile module1Content, boolean addSource, String junitLibName) {
    createModule(module1Content, addSource, junitLibName, IntelliJProjectConfiguration.getProjectLibrary(junitLibName));
  }

  public void createModule(VirtualFile module1Content,
                           boolean addSource,
                           String junitLibName,
                           IntelliJProjectConfiguration.LibraryRoots junitLibrary) {
    Module module = createEmptyModule();
    if (addSource) {
      PsiTestUtil.addSourceRoot(module, module1Content, true);
    }
    else {
      PsiTestUtil.addContentRoot(module, module1Content);
    }

    ModuleRootModificationUtil.addModuleLibrary(module, junitLibName, junitLibrary.getClassesUrls(), junitLibrary.getSourcesUrls());
    ModuleRootModificationUtil.setModuleSdk(module, ModuleRootManager.getInstance(getModule()).getSdk());
    GlobalSearchScope scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module);
    if ("JUnit4".equals(junitLibName)) {
      IndexingTestUtil.waitUntilIndexesAreReady(getProject());
      assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass(JUnitUtil.TEST_CASE_CLASS, scope)));
    }
    Module missingModule = createTempModule(getTempDir(), getProject());
    addDependency(module, missingModule);
    WriteAction.runAndWait(() -> ModuleManager.getInstance(getProject()).disposeModule(missingModule));
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());
  }

  /**
   * Creates a new Java module with the module file in the temporary directory of the test.
   * {@link #getModule(int)} finds it by the order of creation.
   */
  public @NotNull Module createEmptyModule() {
    Module module = createTempModule(getTempDir(), getProject());
    myModulesToDispose.add(module);
    return module;
  }

  /**
   * Creates a new Java module with a new module file in {@code tempDir}, and saves the project.
   */
  public static @NotNull Module createTempModule(@NotNull Path tempDir, @NotNull Project project) {
    Path tempPath = TemporaryDirectory.generateTemporaryPath(".iml", tempDir);
    ModuleManager moduleManager = ModuleManager.getInstance(project);
    Module result = WriteAction.computeAndWait(() -> moduleManager.newModule(tempPath, JavaModuleType.getModuleType().getId()));
    PlatformTestUtil.saveProject(project);
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    return result;
  }

  /**
   * Finds the file {@code path} in the {@code configuration} directory of the test data path.
   */
  public VirtualFile findFile(String path) {
    String filePath = getTestDataPath() + File.separatorChar + "configuration" + File.separatorChar + path;
    return StandardFileSystems.local().findFileByPath(filePath.replace(File.separatorChar, '/'));
  }

  public void disposeModule(Module module) {
    assertTrue(myModulesToDispose.remove(module));
    WriteAction.runAndWait(() -> ModuleManager.getInstance(getProject()).disposeModule(module));
  }

  public Module getModule1() {
    return getModule(0);
  }

  public Module getModule(int index) {
    return myModulesToDispose.get(index);
  }

  public Module getModule2() {
    return getModule(1);
  }

  public Module getModule3() {
    return getModule(2);
  }

  public Module getModule4() {
    return getModule(3);
  }

  public PsiClass findClass(@NotNull Module module, String qualifiedName) {
    return findClass(qualifiedName, GlobalSearchScope.moduleScope(module));
  }

  public PsiClass findClass(@NotNull String qualifiedName, @NotNull GlobalSearchScope scope) {
    return ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass(qualifiedName, scope));
  }

  public TestNGConfiguration createTestNGConfiguration(@NotNull PsiElement psiElement,
                                                       @NotNull Class<? extends AbstractJavaTestConfigurationProducer<?>> producerClass,
                                                       @NotNull MapDataContext dataContext) {
    ConfigurationContext context = createContext(psiElement, dataContext);
    RunConfigurationProducer<?> producer = RunConfigurationProducer.getInstance(producerClass);
    ConfigurationFromContext fromContext = ReadAction.computeBlocking(() -> producer.createConfigurationFromContext(context));
    assertThat(fromContext).isNotNull();
    return (TestNGConfiguration)fromContext.getConfiguration();
  }

  public <T extends RunConfiguration> T createConfiguration(@NotNull PsiElement psiElement) {
    return createConfiguration(psiElement, new MapDataContext());
  }

  public <T extends RunConfiguration> T createConfiguration(@NotNull PsiElement psiElement, @NotNull MapDataContext dataContext) {
    ConfigurationContext context = createContext(psiElement, dataContext);
    RunnerAndConfigurationSettings settings = ReadAction.computeBlocking(() -> context.getConfiguration());
    @SuppressWarnings("unchecked") T configuration = settings == null ? null : (T)settings.getConfiguration();
    return configuration;
  }

  public ConfigurationContext createContext(@NotNull PsiElement psiClass) {
    MapDataContext dataContext = new MapDataContext();
    return createContext(psiClass, dataContext);
  }

  public ConfigurationContext createContext(@NotNull PsiElement psiClass, @NotNull MapDataContext dataContext) {
    return ReadAction.computeBlocking(() -> {
      dataContext.put(CommonDataKeys.PROJECT, getProject());
      if (PlatformCoreDataKeys.MODULE.getData(dataContext) == null) {
        dataContext.put(PlatformCoreDataKeys.MODULE, ModuleUtilCore.findModuleForPsiElement(psiClass));
      }
      dataContext.put(Location.DATA_KEY, PsiLocation.fromPsiElement(psiClass));
      return ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN);
    });
  }

  public void addDependency(Module module, Module dependency) {
    ModuleRootModificationUtil.addDependency(module, dependency);
  }
}
