// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.configuration;

import com.intellij.execution.CantRunException;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.JUnitBundle;
import com.intellij.execution.RunConfigurationConfigurableAdapter;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.application.ClassEditorField;
import com.intellij.execution.configurations.JavaCommandLine;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.JavaRunConfigurationModule;
import com.intellij.execution.configurations.ParametersList;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunConfigurationModule;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.RuntimeConfigurationError;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl;
import com.intellij.execution.junit.AllInPackageConfigurationProducer;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.junit.JUnitRunnerSelectionPolicy;
import com.intellij.execution.junit.JUnitUtil;
import com.intellij.execution.junit.TestInClassConfigurationProducer;
import com.intellij.execution.junit.TestPackage;
import com.intellij.execution.junit2.configuration.JUnitConfigurationModel;
import com.intellij.execution.junit2.configuration.JUnitSettingsEditor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.target.local.LocalTargetEnvironment;
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest;
import com.intellij.execution.testframework.SearchForTestsTask;
import com.intellij.execution.testframework.TestSearchScope;
import com.intellij.execution.ui.ModuleClasspathCombo;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.compiler.CompilerMessageCategory;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.registry.RegistryValue;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.project.IntelliJProjectConfiguration;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiQualifiedNamedElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.rt.ant.execution.SegmentedOutputStream;
import com.intellij.rt.execution.junit.RepeatCount;
import com.intellij.rt.junit.JUnitStarter;
import com.intellij.testFramework.CompilerTester;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import junit.framework.TestCase;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.StringTokenizer;

import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkClassName;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkMethodName;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkPackage;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkTestObject;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.createJUnitConfiguration;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.testDataPath;
import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class JUnitConfigurationTest {
  private Sdk myJdk;
  private static final String INNER_TEST_NAME = "test1.InnerTest.Inner";
  private static final String RT_INNER_TEST_NAME = "test1.InnerTest$Inner";

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.configuration().withTestDataPath(testDataPath()).withTestProjectJdk(() -> IdeaTestUtil.getMockJdk21()));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    myFixture.addModule("module1");
    myFixture.addModule("module2");
    myFixture.addModule("module3");
    assignJdk(myFixture.getModule1());
  }

  @Test
  public void testSearchScope() throws Exception {
    JUnitConfiguration foo = new JUnitConfiguration("foo", myFixture.getProject());
    Element element = JDOMUtil.load("""
                                      <configuration default="false" name="DjangoTests (1.6)" type="JUnit" factoryName="JUnit">
                                          <option name="TEST_SEARCH_SCOPE">
                                            <value defaultName="moduleWithDependencies" />
                                          </option>
                                        </configuration>""");
    foo.readExternal(element);
    assertEquals(TestSearchScope.MODULE_WITH_DEPENDENCIES, foo.getPersistentData().getScope());
  }

  @Test
  public void testCreateConfiguration() throws ExecutionException {
    Module module1 = myFixture.getModule1();
    PsiClass psiClass = findTestA(module1);
    JUnitConfiguration configuration = myFixture.createConfiguration(psiClass);
    assertThat(configuration.getModules()).containsExactlyInAnyOrder(module1);
    checkClassName(qualifiedName(psiClass), configuration);
    assertEquals(ReadAction.computeBlocking(() -> psiClass.getName()), configuration.getName());
    checkTestObject(JUnitConfiguration.TEST_CLASS, configuration);
    Module module2 = myFixture.getModule2();
    JUnitConfiguration classConfiguration = configuration;
    assertThat(runInEdtAndGet(() -> classConfiguration.getValidModules())).containsExactlyInAnyOrder(module1, module2);

    PsiClass innerTest = myFixture.findClass(module1, INNER_TEST_NAME);
    configuration = createJUnitConfiguration(myFixture, innerTest, TestInClassConfigurationProducer.class, new MapDataContext());
    checkClassName(RT_INNER_TEST_NAME, configuration);
    checkCanRun(configuration);

    PsiMethod[] testMethod = findMethodsByName(innerTest, "test", false);
    assertEquals(1, testMethod.length);
    configuration = myFixture.createConfiguration(testMethod[0]);
    checkClassName(RT_INNER_TEST_NAME, configuration);
    checkMethodName("test", configuration);
    checkTestObject(JUnitConfiguration.TEST_METHOD, configuration);
    checkCanRun(configuration);

    PsiMethod mainMethod = findMethodsByName(innerTest, "main", false)[0];
    ApplicationConfiguration appConfiguration = myFixture.createConfiguration(mainMethod);
    assertEquals(INNER_TEST_NAME, appConfiguration.getMainClassName());
    checkCanRun(configuration);
  }

  @Test
  public void testModulesSelector() throws ConfigurationException {
    if (PlatformTestUtil.COVERAGE_ENABLED_BUILD) return;

    Module module1 = myFixture.getModule1();
    Module module2 = myFixture.getModule2();
    JUnitConfiguration configuration = myFixture.createConfiguration(findTestA(module2));
    runInEdtAndWait(() -> {
      JUnitSettingsEditor editor = new JUnitSettingsEditor(configuration);
      try {
        JComponent root = editor.getComponent(); // To get all the watchers installed.
        initRunnerAndConfigurationFragments(editor, configuration);
        Configurable configurable = new RunConfigurationConfigurableAdapter<>(editor, configuration);
        ModuleClasspathCombo comboBox = findIn(root, ModuleClasspathCombo.class);
        configurable.reset();
        flushEditorAsync();
        assertFalse(configurable.isModified());
        assertEquals(module2.getName(), comboBox.getSelectedModuleName());
        assertEquals(ModuleManager.getInstance(myFixture.getProject()).getModules().length + 1, comboBox.getModel().getSize()); //no module
        comboBox.setSelectedModule(module1);
        assertTrue(configurable.isModified());
        flushEditorAsync();
        configurable.apply();
        flushEditorAsync();
        assertFalse(configurable.isModified());
        assertEquals(Collections.singleton(module1), ContainerUtil.newHashSet(configuration.getModules()));
      }
      finally {
        Disposer.dispose(editor);
      }
    });
  }

  @Test
  public void testCantCreateConfiguration() {
    PsiClass objectClass =
      myFixture.findClass(CommonClassNames.JAVA_LANG_OBJECT, GlobalSearchScope.allScope(myFixture.getProject()));
    assertNull(myFixture.createConfiguration(objectClass));
    assertNull(myFixture.createConfiguration(ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(objectClass))));
  }

  @Test
  public void testRunningJUnit() throws ExecutionException {
    RegistryValue registryValue = Registry.get("idea.test.graceful.shutdown.timeout.seconds");
    int timeout = registryValue.asInteger();
    try {
      registryValue.setValue(400);

      PsiClass testA = findTestA(myFixture.getModule1());
      JUnitConfiguration configuration = myFixture.createConfiguration(testA);
      JavaParameters parameters = checkCanRun(configuration);
      assertEquals("[-ea, -Didea.test.cyclic.buffer.size=1048576, -Didea.test.graceful.shutdown.timeout.seconds=400]", parameters.getVMParametersList().toString());
      final SegmentedOutputStream notifications = new SegmentedOutputStream(System.out);
      assertTrue(JUnitStarter.checkVersion(parameters.getProgramParametersList().getArray(),
                                           new PrintStream(notifications, false, StandardCharsets.UTF_8)));
      assertTrue(parameters.getProgramParametersList().getList().contains(qualifiedName(testA)));
      assertEquals(JUnitStarter.class.getName(), parameters.getMainClass());
      assertEquals(myJdk.getHomeDirectory().getPresentableUrl(), parameters.getJdkPath());
    }
    finally {
      registryValue.setValue(timeout);
    }
  }


  @Test
  public void testRunAllInPackageJUnit5() throws ExecutionException, IOException {
    
    VirtualFile module1Content = myFixture.findFile("module7");
    createModuleWithJUnit5(module1Content);
    Module module = myFixture.getModule(3);
    PsiPackage psiPackage = findPackage("tests1");
    JUnitConfiguration configuration = createConfiguration(psiPackage, module);
    configuration.setSearchScope(TestSearchScope.SINGLE_MODULE);
    JavaParameters parameters = checkCanRun(configuration);
    List<String> lines = extractAllInPackageTests(parameters, psiPackage);
    assertEquals(Arrays.asList("", //category
                               "" //filters
                 ), lines);
  }

  @Test
  public void testPatternConfigurationWith() throws ExecutionException {

    VirtualFile module1Content = myFixture.findFile("moduleWithBothVersions");
    createModuleWithJUnit5(module1Content);

    Module module = myFixture.getModule(3);
    IntelliJProjectConfiguration.LibraryRoots junit4Library = IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4");
    ModuleRootModificationUtil.addModuleLibrary(module, "JUnit4", junit4Library.getClassesUrls(), junit4Library.getSourcesUrls());

    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    configuration.getPersistentData().setPatterns(ContainerUtil.newLinkedHashSet("with4.TestCaseInheritor", "with4.TestCaseInheritorMultipleConstructor"));
    configuration.setModule(module);

    JavaParameters parameters = checkCanRun(configuration);
    ParametersList parametersList = parameters.getProgramParametersList();
    assertTrue(parametersList.getList().contains("-junit4"), "Expected to run as junit4 but program parameters are: " + parametersList.getParametersString());
  }

  @Test
  public void testPackageRunnerPreferredForJUnit3Class() throws ExecutionException {
    myFixture.createModule(myFixture.findFile("moduleWithBothVersions"), true, "JUnit6",
                 IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit6", "JUnit6"));
    Module module = myFixture.getModule(3);
    IntelliJProjectConfiguration.LibraryRoots junit4Library =
      IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4");
    ModuleRootModificationUtil.addModuleLibrary(module, "JUnit4", junit4Library.getClassesUrls(), junit4Library.getSourcesUrls());
    PsiClass testClass = myFixture.findClass(module, "with4.TestCaseInheritor");
    assertNotNull(testClass);
    JUnitConfiguration configuration = myFixture.createConfiguration(testClass);
    assertNotNull(configuration);

    List<String> parameters = checkCanRun(configuration).getProgramParametersList().getList();
    assertTrue(parameters.contains("-junit4"), "Expected to run as junit4 but program parameters are: " + parameters);

    JUnitRunnerSelectionPolicy.EP_NAME.getPoint().registerExtension((project, testModule) -> true, myFixture.getTestRootDisposable());

    parameters = checkCanRun(configuration).getProgramParametersList().getList();
    assertTrue(parameters.contains("-junit6"), "Expected to run as junit6 but program parameters are: " + parameters);
  }

  @Test
  public void testPackageRunnerNotPreferredForAbstractClass() throws ExecutionException {
    myFixture.createModule(myFixture.findFile("moduleWithBothVersions"), true, "JUnit6",
                 IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit6", "JUnit6"));
    Module module = myFixture.getModule(3);
    IntelliJProjectConfiguration.LibraryRoots junit4Library =
      IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4");
    ModuleRootModificationUtil.addModuleLibrary(module, "JUnit4", junit4Library.getClassesUrls(), junit4Library.getSourcesUrls());
    PsiClass testClass = myFixture.findClass(module, "with4.AbstractTestCaseWithInners");
    assertNotNull(testClass);
    JUnitConfiguration configuration = myFixture.createConfiguration(testClass);
    assertNotNull(configuration);

    JUnitRunnerSelectionPolicy.EP_NAME.getPoint().registerExtension((project, testModule) -> true, myFixture.getTestRootDisposable());

    List<String> parameters = checkCanRun(configuration).getProgramParametersList().getList();
    assertTrue(parameters.contains("-junit4"), "Expected to run as junit4 but program parameters are: " + parameters);
  }

  @Test
  public void testRunningAllInPackage() throws IOException, ExecutionException {
    Module module1 = myFixture.getModule1();
    GlobalSearchScope module1AndLibraries = GlobalSearchScope.moduleWithLibrariesScope(module1);
    PsiClass testCase = myFixture.findClass(TestCase.class.getName(), module1AndLibraries);
    PsiClass psiClass = findTestA(module1);
    PsiClass psiClass2 = findTestA(myFixture.getModule2());
    PsiClass derivedTest = myFixture.findClass(module1, "test1.DerivedTest");
    PsiClass baseTestCase = myFixture.findClass("test1.ThirdPartyTest", module1AndLibraries);
    PsiClass testB = myFixture.findClass(myFixture.getModule3(), "test1.TestB");
    assertNotNull(testCase);
    assertNotNull(derivedTest);
    assertNotNull(psiClass);
    ReadAction.runBlocking(() -> {
      assertTrue(psiClass.isInheritor(testCase, false));
      assertEquals(baseTestCase, derivedTest.getSuperClass());
      assertTrue(baseTestCase.isInheritor(testCase, true));
      assertTrue(derivedTest.isInheritor(testCase, true));
    });
    PsiPackage psiPackage = ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(psiClass));
    JUnitConfiguration configuration = createConfiguration(psiPackage, module1);
    JavaParameters parameters = checkCanRun(configuration);
    List<String> lines = extractAllInPackageTests(parameters, psiPackage);
    assertThat(lines).containsExactlyInAnyOrder(
      //category, filters, classNames...
      "", "", qualifiedName(psiClass),
        qualifiedName(derivedTest), RT_INNER_TEST_NAME,
        "test1.nested.TestA",
        "test1.nested.TestWithJunit4",
        "test1.ThirdPartyTest",
        qualifiedName(testB),
        qualifiedName(psiClass2));
  }

  @Test
  public void testConfiguredFromAnotherModuleWhenInitialConfigurationProvidesNoModule() {
    PsiPackage psiPackage = findPackage("");
    JUnitConfiguration allInProjectConfiguration = createConfiguration(psiPackage, null);
    Module module1 = myFixture.getModule1();
    MapDataContext context = new MapDataContext();
    VirtualFile root = ModuleRootManager.getInstance(module1).getContentRoots()[0];
    PsiDirectory psiDirectory = ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(root));
    context.put(PlatformCoreDataKeys.PSI_ELEMENT_ARRAY, new PsiElement[] {psiDirectory});
    context.put(CommonDataKeys.PROJECT, myFixture.getProject());
    context.put(PlatformCoreDataKeys.MODULE, module1);
    assertFalse(ReadAction.computeBlocking(() -> new AllInPackageConfigurationProducer().isConfigurationFromContext(
      allInProjectConfiguration, ConfigurationContext.getFromContext(context, ActionPlaces.UNKNOWN))));
  }

  @Test
  public void testRunningAllInDirectory() throws IOException, ExecutionException {
    Module module1 = myFixture.getModule1();
    PsiClass psiClass = findTestA(module1);

    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_DIRECTORY;
    configuration.getPersistentData().setDirName(
      ReadAction.computeBlocking(() -> psiClass.getContainingFile().getContainingDirectory().getVirtualFile().getParent().getPath()));
    configuration.setModule(module1);
    JavaParameters parameters = checkCanRun(configuration);
    String filePath = ContainerUtil.find(parameters.getProgramParametersList().getArray(),
                                         value -> StringUtil.startsWithChar(value, '@') && !StringUtil.startsWith(value, "@w@")).substring(1);
    List<String> lines = FileUtilRt.loadLines(new File(filePath));
    lines.removeFirst();
    assertThat(lines).containsAll(
      //category, filters, classNames...
      List.of("", "pattern.TestA", "abstractPattern.TestB", "abstractPattern.TestC", qualifiedName(psiClass),
            "test1.DerivedTest", RT_INNER_TEST_NAME,
            "test1.nested.TestA",
            "test1.nested.TestWithJunit4",
            "test1.ThirdPartyTest",
            "TestA"));
  }
  
  @Test
  public void testPattern() throws IOException, ExecutionException {
    Module module1 = myFixture.getModule1();

    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    configuration.getPersistentData().setPatterns(ContainerUtil.newLinkedHashSet("pattern.TestA,test1"));
    configuration.setModule(module1);
    JavaParameters parameters = checkCanRun(configuration);
    String filePath = ContainerUtil.find(parameters.getProgramParametersList().getArray(),
                                         value -> StringUtil.startsWithChar(value, '@') && !StringUtil.startsWith(value, "@w@")).substring(1);
    List<String> lines = FileUtilRt.loadLines(new File(filePath));
    lines.removeFirst();
    assertThat(lines).containsExactlyInAnyOrder(
      //category, filters, classNames...
      "", "", "pattern.TestA,test1");
  }

  @Test
  public void testSameMethodPattern() throws IOException, ExecutionException {
    Module module1 = myFixture.getModule1();

    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_PATTERN;
    configuration.getPersistentData().setPatterns(ContainerUtil.newLinkedHashSet("abstractPattern.TestB,test1", "abstractPattern.TestC,test1"));
    configuration.setModule(module1);
    JavaParameters parameters = checkCanRun(configuration);
    String filePath = ContainerUtil.find(parameters.getProgramParametersList().getArray(),
                                         value -> StringUtil.startsWithChar(value, '@') && !StringUtil.startsWith(value, "@w@")).substring(1);
    List<String> lines = FileUtilRt.loadLines(new File(filePath));
    lines.removeFirst();
    assertThat(lines).containsExactlyInAnyOrder(
      //category, filters, classNames...
      "", "", "abstractPattern.TestB,test1", "abstractPattern.TestC,test1");
  }

  @Test
  public void testRunAllInPackageWhenPackageIsEmptyInModule() throws ExecutionException {
    assignJdk(myFixture.getModule2());
    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_PACKAGE;
    configuration.getPersistentData().PACKAGE_NAME = "test2";
    configuration.getPersistentData().setScope(TestSearchScope.WHOLE_PROJECT);
    assertThat(configuration.getModules()).isEmpty();
    checkCanRun(configuration);
    configuration.getPersistentData().PACKAGE_NAME = "com.abcent";
    assertThat(cantRunReason(configuration)).startsWith("Package 'com.abcent' does not exist");
  }

  @Test
  public void testAllInPackageForCommonAncestorModule() throws IOException, ExecutionException {
    myFixture.disposeModule(myFixture.getModule2());
    myFixture.addModule("module5", true);
    Module ancestor = myFixture.getModule1();
    Module child1 = myFixture.getModule2();
    Module child2 = myFixture.getModule3();
    myFixture.addDependency(ancestor, child1);
    myFixture.addDependency(ancestor, child2);
    PsiPackage psiPackage = findPackage("test1");
    JUnitConfiguration configuration = createJUnitConfiguration(myFixture, psiPackage, AllInPackageConfigurationProducer.class, new MapDataContext());
    configuration.getPersistentData().setScope(TestSearchScope.WHOLE_PROJECT);
    assertNotNull(configuration);
    checkPackage(qualifiedName(psiPackage), configuration);
    assertThat(configuration.getModules()).isEmpty();
    JavaParameters parameters = checkCanRun(configuration);
    List<String> tests = extractAllInPackageTests(parameters, psiPackage);
    String childTest1 = qualifiedName(myFixture.findClass(child1, "test1.TestB"));
    String childTest2 = qualifiedName(myFixture.findClass(child2, "test1.Test5"));
    String ancestorTest = qualifiedName(myFixture.findClass(ancestor, "test1.TestA"));
    assertThat(tests).containsAll(List.of(ancestorTest, childTest1, childTest2));
  }

  @Test
  public void testConstructors() throws IOException, ExecutionException {
    myFixture.addModule("module6", true);
    PsiPackage psiPackage = findPackage("test1");
    JUnitConfiguration configuration = createJUnitConfiguration(myFixture, psiPackage, AllInPackageConfigurationProducer.class, new MapDataContext());
    configuration.getPersistentData().setScope(TestSearchScope.SINGLE_MODULE);
    configuration.setModule(myFixture.getModule(3));
    assertNotNull(configuration);
    checkPackage(qualifiedName(psiPackage), configuration);
    JavaParameters parameters = checkCanRun(configuration);
    List<String> tests = extractAllInPackageTests(parameters, psiPackage);
    assertThat(tests).containsAll(List.of("test1.TestCaseInheritor"));
  }

  @Test
  public void testClasspathConfiguration() throws CantRunException {
    JavaParameters parameters = new JavaParameters();
    RunConfigurationModule module = new JavaRunConfigurationModule(myFixture.getProject(), false);
    Module module1 = myFixture.getModule1();
    Module module2 = myFixture.getModule2();
    myFixture.addDependency(module1, module2);
    Module module3 = myFixture.getModule3();
    myFixture.addDependency(module2, module3);
    myFixture.addDependency(module1, module3);
    addOutputs(module1, 1);
    addOutputs(module2, 2);
    addOutputs(module3, 3);
    module.setModule(module1);
    parameters.configureByModule(module.getModule(), JavaParameters.JDK_AND_CLASSES_AND_TESTS);
    ArrayList<String> classPath = new ArrayList<>();
    StringTokenizer tokenizer = new StringTokenizer(parameters.getClassPath().getPathsString(), File.pathSeparator);
    while (tokenizer.hasMoreTokens()) {
      String token = tokenizer.nextToken();
      classPath.add(token);
    }
    assertThat(classPath).containsOnlyOnce(getOutput(module1, false));
    assertThat(classPath).containsOnlyOnce(getOutput(module1, false));
    assertThat(classPath).containsOnlyOnce(getOutput(module1, true));
    assertThat(classPath).containsOnlyOnce(getOutput(module2, false));
    assertThat(classPath).containsOnlyOnce(getOutput(module2, true));
    assertThat(classPath).containsOnlyOnce(getOutput(module3, false));
    assertThat(classPath).containsOnlyOnce(getOutput(module3, true));
    IntelliJProjectConfiguration.LibraryRoots junit4Library = IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4");
    for (File file : junit4Library.getClasses()) {
      assertThat(classPath).containsOnlyOnce(file.getPath());
    }
  }

  @Test
  public void testExternalizeJUnitConfiguration() {
    Module module = myFixture.getModule1();
    JUnitConfiguration oldRc = myFixture.createConfiguration(findTestA(module));
    oldRc.setWorkingDirectory(module.getModuleFilePath());

    RunManagerImpl runManager = new RunManagerImpl(myFixture.getProject());
    Element element = new RunnerAndConfigurationSettingsImpl(runManager, oldRc, false).writeScheme();

    RunnerAndConfigurationSettingsImpl settings = new RunnerAndConfigurationSettingsImpl(runManager);
    settings.readExternal(element, false);
    JUnitConfiguration newRc = (JUnitConfiguration)settings.getConfiguration();

    checkTestObject(oldRc.getPersistentData().TEST_OBJECT, newRc);
    assertThat(newRc.getModules()).containsOnly(module);
    checkClassName(oldRc.getPersistentData().getMainClassName(), newRc);
  }

  @Test
  public void testTestClassPathWhenRunningConfigurations() throws ExecutionException {
    myFixture.addModule("module4", false);
    Module module4 = myFixture.getModule4();
    assignJdk(module4);
    addSourcePath(module4, "testSrc", true);
    addSourcePath(module4, "src", false);
    String output = setCompilerOutput(module4, "classes", false);
    String testOuput = setCompilerOutput(module4, "testClasses", true);

    ApplicationConfiguration applicationConfiguration = myFixture.createConfiguration(myFixture.findClass(module4, "Application"));
    JavaParameters parameters = checkCanRun(applicationConfiguration);
    String classPath = parameters.getClassPath().getPathsString();
    assertThat(classPath).doesNotContain(testOuput);
    assertThat(classPath).contains(output);

    JUnitConfiguration junitConfiguration =
      createJUnitConfiguration(myFixture, myFixture.findClass(module4, "TestApplication"), TestInClassConfigurationProducer.class, new MapDataContext());
    parameters = checkCanRun(junitConfiguration);
    classPath = parameters.getClassPath().getPathsString();
    assertThat(classPath).contains(testOuput);
    assertThat(classPath).contains(output);

    applicationConfiguration.setMainClassName(junitConfiguration.getPersistentData().getMainClassName());
    classPath = checkCanRun(applicationConfiguration).getClassPath().getPathsString();
    assertThat(classPath).contains(testOuput);
    assertThat(classPath).contains(output);
  }

  @Test
  public void testSameTestAndCommonOutput() throws ExecutionException {
    myFixture.addModule("module4", false);
    Module module = myFixture.getModule4();
    assignJdk(module);
    addSourcePath(module, "src", false);
    addSourcePath(module, "testSrc", false);
    String output = setCompilerOutput(module, "classes", false);
    assertEquals(output, setCompilerOutput(module, "classes", true));

    RunConfiguration configuration = myFixture.createConfiguration(myFixture.findClass(module, "Application"));
    JavaParameters javaParameters = checkCanRun(configuration);
    assertThat(javaParameters.getClassPath().getPathsString()).contains(output);

    configuration = myFixture.createConfiguration(myFixture.findClass(module, "TestApplication"));
    javaParameters = checkCanRun(configuration);
    assertThat(javaParameters.getClassPath().getPathsString()).contains(output);
  }

  @Test
  public void testCreateInnerPackageLocalApplication() throws ExecutionException {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), "test2.NotATest.InnerApplication");
    assertNotNull(psiClass);
    ApplicationConfiguration configuration = myFixture.createConfiguration(psiClass);
    assertEquals("test2.NotATest.InnerApplication", configuration.getMainClassName());
    checkCanRun(configuration);
  }

  @Test
  public void testEditJUnitConfiguration() throws ConfigurationException {
    if (PlatformTestUtil.COVERAGE_ENABLED_BUILD) return;

    PsiClass testA = findTestA(myFixture.getModule2());
    JUnitConfiguration configuration = myFixture.createConfiguration(testA);
    runInEdtAndWait(() -> {
      JUnitSettingsEditor editor = new JUnitSettingsEditor(configuration);
      try {
        JComponent root = editor.getComponent();
        initRunnerAndConfigurationFragments(editor, configuration);
        Configurable configurable = new RunConfigurationConfigurableAdapter<>(editor, configuration);
        // The fragment editor applies the class name through the ClassEditorField branch of
        // JUnitConfigurationModel#applyTo, unlike the old tabbed editor which resolved the class itself.
        ClassEditorField component = findIn(root, ClassEditorField.class);
        configurable.reset();
        flushEditorAsync();
        assertEquals(qualifiedName(testA), component.getText());
        PsiClass otherTest = myFixture.findClass(myFixture.getModule2(), "test2.Test2");
        component.setText(qualifiedName(otherTest));
        configurable.apply();
        flushEditorAsync();
        assertEquals(ReadAction.computeBlocking(() -> otherTest.getName()), configuration.getName());
        String specialName = "My name";
        configuration.setName(specialName);
        configuration.setNameChangedByUser(true);
        configurable.reset();
        flushEditorAsync();
        component.setText(qualifiedName(testA));
        configurable.apply();
        flushEditorAsync();
        assertEquals(specialName, configuration.getName());
      }
      finally {
        Disposer.dispose(editor);
      }
    });
  }

  /**
   * {@code fork_mode} and {@code repeat_mode} are read back from the run configuration XML without validation
   * ({@link JUnitConfiguration#readExternal}), and {@link com.intellij.execution.ui.VariantTagFragment} hands the
   * stored value - not one of the offered variants - to its variant name provider. An unrecognized value must
   * therefore not break the whole editor, and must not survive a trip through the dialog either: the fragment
   * writes back whatever it holds, so the editor clamps the stored value to one it can actually offer.
   */
  @Test
  public void testUnknownForkAndRepeatModeAreNormalizedByEditor() throws ConfigurationException {
    if (PlatformTestUtil.COVERAGE_ENABLED_BUILD) return;

    JUnitConfiguration configuration = myFixture.createConfiguration(findTestA(myFixture.getModule2()));
    configuration.setForkMode("bogusForkMode");
    configuration.setRepeatMode("Bogus Repeat Mode");
    runInEdtAndWait(() -> {
      JUnitSettingsEditor editor = new JUnitSettingsEditor(configuration);
      try {
        editor.getComponent();
        initRunnerAndConfigurationFragments(editor, configuration);
        Configurable configurable = new RunConfigurationConfigurableAdapter<>(editor, configuration);
        configurable.reset();
        flushEditorAsync();
        configurable.apply();
        flushEditorAsync();
        assertEquals(JUnitConfiguration.FORK_NONE, configuration.getForkMode());
        assertEquals(RepeatCount.ONCE, configuration.getRepeatMode());
      }
      finally {
        Disposer.dispose(editor);
      }
    });
  }

  @Test
  public void testUnknownForkAndRepeatModeNamesAreNotRejected() {
    assertNotNull(JUnitConfigurationModel.getForkModeName("bogusForkMode"));
    assertNotNull(JUnitConfigurationModel.getRepeatModeName("Bogus Repeat Mode"));
    // the known values keep their localized presentation
    assertEquals(JUnitBundle.message("junit.configuration.fork.mode.method"), JUnitConfigurationModel.getForkModeName(JUnitConfiguration.FORK_METHOD));
    assertEquals(JUnitBundle.message("junit.configuration.repeat.mode.n.times"), JUnitConfigurationModel.getRepeatModeName(RepeatCount.N));
  }

  @Test
  public void testUnknownForkAndRepeatModesAreClampedToDefaults() {
    assertEquals(JUnitConfiguration.FORK_NONE, JUnitConfigurationModel.normalizeForkMode("bogusForkMode"));
    assertEquals(JUnitConfiguration.FORK_NONE, JUnitConfigurationModel.normalizeForkMode(null));
    // FORK_REPEAT is a run-time translation of method/class and is never persisted
    assertEquals(JUnitConfiguration.FORK_NONE, JUnitConfigurationModel.normalizeForkMode(JUnitConfiguration.FORK_REPEAT));
    assertEquals(RepeatCount.ONCE, JUnitConfigurationModel.normalizeRepeatMode("Bogus Repeat Mode"));
    assertEquals(RepeatCount.ONCE, JUnitConfigurationModel.normalizeRepeatMode(null));
    // the persistable values are kept as-is
    assertEquals(JUnitConfiguration.FORK_KLASS, JUnitConfigurationModel.normalizeForkMode(JUnitConfiguration.FORK_KLASS));
    assertEquals(RepeatCount.UNLIMITED, JUnitConfigurationModel.normalizeRepeatMode(RepeatCount.UNLIMITED));
  }

  @Test
  public void testRunThirdPartyApplication() throws ExecutionException {
    assertNotNull(myFixture.findClass(myFixture.getModule1(), "third.party.Main"));
    ApplicationConfiguration configuration = new ApplicationConfiguration("Third party", myFixture.getProject());
    configuration.setModule(myFixture.getModule1());
    configuration.setMainClassName("third.party.Main");
    checkCanRun(configuration);
  }

  @Test
  public void testAllInPackageForProject() throws ExecutionException {
    // module1 -> module2 -> module3
    // module5
    myFixture.addModule("module5");
    myFixture.addDependency(myFixture.getModule1(), myFixture.getModule2());
    myFixture.addDependency(myFixture.getModule2(), myFixture.getModule3());
    String[][] outputs = new String[4][];
    for (int i = 0; i < 4; i++) {
      outputs[i] = addOutputs(myFixture.getModule(i), i + 1);
    }


    PsiPackage defaultPackage = findPackage("");
    JUnitConfiguration configuration =
      createJUnitConfiguration(myFixture, defaultPackage, AllInPackageConfigurationProducer.class, new MapDataContext());
    configuration.getPersistentData().setScope(TestSearchScope.WHOLE_PROJECT);
    JavaParameters javaParameters = checkCanRun(configuration);
    String classPath = javaParameters.getClassPath().getPathsString();
    assertEquals(-1, classPath.indexOf(JarFileSystem.PROTOCOL_PREFIX));
    assertEquals(-1, classPath.indexOf(LocalFileSystem.PROTOCOL_PREFIX));
    for (int i = 0; i < 4; i++) {
      assertThat(classPath).contains(outputs[i][0]);
      assertThat(classPath).contains(outputs[i][1]);
    }
  }

  @Test
  public void testRunningAllInDirectoryAboveTestSourceRoot() throws IOException, ExecutionException {
    myFixture.addModule("module4", false);
    Module module4 = myFixture.getModule4();
    assignJdk(module4);
    addSourcePath(module4, "testSrc", true);

    VirtualFile contentRoot = ModuleRootManager.getInstance(module4).getContentRoots()[0];

    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_DIRECTORY;
    configuration.getPersistentData().setDirName(contentRoot.getPath());
    configuration.setModule(module4);

    JavaParameters parameters = checkCanRun(configuration);
    String filePath = ContainerUtil.find(parameters.getProgramParametersList().getArray(),
                                         value -> StringUtil.startsWithChar(value, '@') && !StringUtil.startsWith(value, "@w@")).substring(1);
    List<String> lines = FileUtilRt.loadLines(new File(filePath));
    lines.removeFirst();

    assertThat(lines).contains("TestApplication");
  }

  /**
   * The "Before launch" and per-executor fragments are {@link com.intellij.execution.ui.RunConfigurationEditorFragment}s,
   * which are only handed their {@link RunnerAndConfigurationSettingsImpl} through the
   * {@link com.intellij.execution.ui.RunnerAndConfigurationAwareSettingsEditor} path that the Run/Debug Configurations
   * dialog uses. Without it their {@code isInitiallyVisible} throws on the first reset.
   */
  private void initRunnerAndConfigurationFragments(JUnitSettingsEditor editor, JUnitConfiguration configuration) {
    editor.resetEditorFrom(new RunnerAndConfigurationSettingsImpl(RunManagerImpl.getInstanceImpl(myFixture.getProject()), configuration, false));
    flushEditorAsync();
  }

  /**
   * Drains the non-blocking read actions the fragment editor submits (test kind model reload, fragment validation)
   * together with their EDT continuations. Skipping this lets a late continuation fire an event mid-test,
   * or outlive the test and surface as a read action on a disposed project.
   */
  private static void flushEditorAsync() {
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
  }

  /**
   * {@link com.intellij.execution.ui.FragmentedSettingsEditor#getFragments()} is not accessible from here, but every
   * fragment's component is added to the panel regardless of whether the fragment is currently selected.
   */
  private static <T extends JComponent> T findIn(JComponent root, Class<T> cls) {
    T component = UIUtil.findComponentOfType(root, cls);
    assertNotNull(component, cls.getSimpleName() + " not found in " + JUnitSettingsEditor.class.getSimpleName());
    return component;
  }

  private void assignJdk(Module module) {
    myJdk = ModuleRootManager.getInstance(myFixture.getModule()).getSdk();
    ModuleRootModificationUtil.setModuleSdk(module, myJdk);
  }

  private static String getOutput(Module module1, boolean test) {
    CompilerModuleExtension compilerModuleExtension = CompilerModuleExtension.getInstance(module1);
    assertNotNull(compilerModuleExtension);
    VirtualFile output = test ? compilerModuleExtension.getCompilerOutputPathForTests() : compilerModuleExtension.getCompilerOutputPath();
    return getFSPath(output);
  }

  private static String getFSPath(VirtualFile output) {
    return PathUtil.getLocalPath(output);
  }

  private String[] addOutputs(Module module, int index) {
    String[] outputs = new String[2];
    String prefix = "outputs" + File.separatorChar;
    VirtualFile generalOutput = myFixture.findFile(prefix + "general " + index);
    VirtualFile testOutput = myFixture.findFile(prefix + "tests" + index);
    outputs[0] = generalOutput.getPresentableUrl();
    outputs[1] = testOutput.getPresentableUrl();
    PsiTestUtil.setCompilerOutputPath(module, generalOutput.getUrl(), false);
    PsiTestUtil.setCompilerOutputPath(module, testOutput.getUrl(), true);
    Disposer.register(myFixture.getTestRootDisposable(), new Disposable() {
      @Override
      public void dispose() {
        for (File file : new File(outputs[1]).listFiles()) {
          if (file.getName().equals("keep.dir")) continue;
          FileUtil.delete(file);
        }
      }
    });
    return outputs;
  }

  private JavaParameters checkCanRun(RunConfiguration configuration) throws ExecutionException {
    ExecutionEnvironment executionEnvironment =
      ExecutionEnvironmentBuilder.create(DefaultRunExecutor.getRunExecutorInstance(), configuration).build();
    Disposer.register(myFixture.getTestRootDisposable(), executionEnvironment);
    RunProfileState state = executionEnvironment.getState();
    assertNotNull(state);
    assertTrue(state instanceof JavaCommandLine);
    if (state instanceof TestPackage) {
      @SuppressWarnings("UnusedDeclaration")
      final JavaParameters parameters = ((TestPackage)state).getJavaParameters();
      LocalTargetEnvironment environment = new LocalTargetEnvironment(new LocalTargetEnvironmentRequest());
      ((TestPackage)state).resolveServerSocketPort(environment);
      final SearchForTestsTask task = ((TestPackage)state).createSearchingForTestsTask(environment);
      assertNotNull(task);
      Project project = configuration.getProject();
      try {
        if (Registry.is("junit4.search.4.tests.all.in.scope")) {
          ReadAction.runBlocking(() -> task.startSearch());
        }
        else {
          CompilerTester tester = new CompilerTester(project, Arrays.asList(ModuleManager.getInstance(project).getModules()), null);
          try {
            List<CompilerMessage> messages = tester.make();
            assertFalse(ContainerUtil.exists(messages, message -> message.getCategory() == CompilerMessageCategory.ERROR), messages.stream().filter(message -> message.getCategory() == CompilerMessageCategory.ERROR)
                          .map(message -> message.getMessage())
                          .findFirst().orElse("Compiles fine"));
            ReadAction.runBlocking(() -> task.startSearch());
          }
          finally {
            tester.tearDown();
          }
        }
      }
      catch (Exception e) {
        fail(e.getMessage());
      }
    }
    try {
      ReadAction.runBlocking(() -> configuration.checkConfiguration());
    }
    catch (RuntimeConfigurationError e) {
      fail("cannot run: " + e.getLocalizedMessage());
    }
    catch (RuntimeConfigurationException e) {
      //ignore
    }
    return ((JavaCommandLine)state).getJavaParameters();
  }

  /**
   * Fails the test if the configuration can be run.
   *
   * @return the message explaining why it cannot, reported either by validation or while building the command line
   */
  private String cantRunReason(RunConfiguration configuration) throws ExecutionException {
    try {
      ReadAction.runBlocking(() -> configuration.checkConfiguration());
    }
    catch (RuntimeConfigurationException e) {
      return e.getLocalizedMessage();
    }

    RunProfileState state = configuration.getState(DefaultRunExecutor.getRunExecutorInstance(), new ExecutionEnvironmentBuilder(myFixture.getProject(), DefaultRunExecutor.getRunExecutorInstance()).runProfile(configuration).build());
    assertTrue(state instanceof JavaCommandLine);

    try {
      ((JavaCommandLine)state).getJavaParameters();
    }
    catch (Throwable e) {
      return e.getLocalizedMessage();
    }

    fail("Should not run");
    return null;
  }

  private static String setCompilerOutput(Module module, String path, boolean testOutput) {
    VirtualFile output = ModuleRootManager.getInstance(module).getContentEntries()[0].getFile().findChild(path);
    assertNotNull(output);
    PsiTestUtil.setCompilerOutputPath(module, output.getUrl(), testOutput);
    return output.getPath().replace('/', File.separatorChar);
  }

  private void createModuleWithJUnit5(VirtualFile moduleContent) {
    myFixture.createModule(moduleContent, true, "JUnit5",
                 IntelliJProjectConfiguration.getModuleLibrary("intellij.junit.v5.rt", "JUnit5.rt"));
  }

  private static void addSourcePath(Module module, String path, boolean testSource) {
    final ContentEntry entry = ModuleRootManager.getInstance(module).getContentEntries()[0];
    VirtualFile child = entry.getFile().findChild(path);
    assertNotNull(child);
    PsiTestUtil.addSourceRoot(module, child, testSource);
  }

  private JUnitConfiguration createConfiguration(PsiPackage psiPackage, Module module) {
    JUnitConfiguration configuration = new JUnitConfiguration("", myFixture.getProject());
    configuration.getPersistentData().TEST_OBJECT = JUnitConfiguration.TEST_PACKAGE;
    configuration.getPersistentData().PACKAGE_NAME = qualifiedName(psiPackage);
    configuration.getPersistentData().setScope(TestSearchScope.WHOLE_PROJECT);
    configuration.setModule(module);
    return configuration;
  }

  private static String qualifiedName(PsiQualifiedNamedElement element) {
    return ReadAction.computeBlocking(() -> element.getQualifiedName());
  }

  private static PsiMethod[] findMethodsByName(PsiClass psiClass, String name, boolean checkBases) {
    return ReadAction.computeBlocking(() -> psiClass.findMethodsByName(name, checkBases));
  }

  private PsiPackage findPackage(String qualifiedName) {
    return ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage(qualifiedName));
  }

  private PsiClass findTestA(Module module) {
    return myFixture.findClass(module, "test1.TestA");
  }

  private static List<String> extractAllInPackageTests(JavaParameters parameters, PsiPackage psiPackage)
    throws IOException {
    String filePath = ContainerUtil.find(parameters.getProgramParametersList().getArray(),
                                         value -> StringUtil.startsWithChar(value, '@') && !StringUtil.startsWith(value, "@w@")).substring(1);
    List<String> lines = FileUtilRt.loadLines(new File(filePath));
    assertEquals(qualifiedName(psiPackage), lines.getFirst());
    //lines.remove(0);
    lines.removeFirst();
    return lines;
  }

  @AfterEach
  void tearDown() {
    myJdk = null;
  }

}