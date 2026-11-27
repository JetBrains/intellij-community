// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.configuration;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl;
import com.intellij.execution.junit.AllInPackageConfigurationProducer;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.testframework.AbstractJavaTestConfigurationProducer;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestSources;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.project.IntelliJProjectConfiguration;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiPackage;
import com.intellij.refactoring.PackageWrapper;
import com.intellij.refactoring.move.moveClassesOrPackages.MoveClassesOrPackagesProcessor;
import com.intellij.refactoring.move.moveClassesOrPackages.SingleSourceRootMoveDestination;
import com.intellij.refactoring.move.moveMembers.MockMoveMembersOptions;
import com.intellij.refactoring.move.moveMembers.MoveMembersProcessor;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.HashSet;

import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkClassName;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkMethodName;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkPackage;
import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class JUnitConfigurationRefactoringsTest {
  private static final String APPLICATION_CODE = "public class Application {" +
                                                 "  public static void main(String[] args) {\n" +
                                                 "  }" +
                                                 "}";
  private static final String TEST_CODE = "import junit.framework.TestCase;" +
                                          "public class ATest extends TestCase {" +
                                          "public void test() {}" +
                                          "private void otherMethod() {}" +
                                          "}";
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(ConfigurationTestFixture.Options.configuration());
  private ConfigurationTestFixture myFixture;
  private TestSources mySource;
  private static final String NOT_A_TEST = "public class NotATest {" +
                                           "public void test() {}" +
                                           "}";

  @Test
  public void testRenameJUnitPackage() {
    PsiPackage psiPackage = mySource.createPackage("pkg");
    JUnitConfiguration configuration = createJUnitConfiguration(psiPackage, AllInPackageConfigurationProducer.class, new MapDataContext());
    rename(psiPackage, "pkg2");
    checkPackage("pkg2", configuration);
    PsiPackage outer = mySource.createPackage("outerPkg");
    move(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("pkg2")),
         ReadAction.computeBlocking(() -> outer.getQualifiedName()));
    checkPackage("outerPkg.pkg2", configuration);
    rename(outer, "outer2");
    checkPackage("outer2.pkg2", configuration);
  }

  @Test
  public void testRenameJUnitContainingPackage() {
    PsiClass psiClass = mySource.createClass("ATest", TEST_CODE);
    assertNotNull(psiClass);
    JUnitConfiguration configuration = createConfiguration(psiClass);
    PsiPackage psiPackage = mySource.createPackage("pkg");
    move(psiClass, "pkg");
    checkClassName("pkg.ATest", configuration);
    rename(psiPackage, "newPkg");
    checkClassName("newPkg.ATest", configuration);
    psiPackage = mySource.findPackage("newPkg");

    mySource.createPackage("pkg2");
    move(psiPackage, "pkg2");
    checkClassName("pkg2.newPkg.ATest", configuration);
  }

  @Test
  public void testRefactorTestMethod() {
    PsiClass psiClass = mySource.createClass("ATest", TEST_CODE);
    assertNotNull(psiClass);
    PsiClass testCase = psiClass;
    PsiMethod testMethod = ReadAction.computeBlocking(() -> testCase.findMethodsByName("test", false)[0]);
    JUnitConfiguration configuration = createConfiguration(testMethod);
    rename(testMethod, "test1");
    checkMethodName("test1", configuration);
    checkClassName("ATest", configuration);
    assertEquals("ATest.test1", configuration.getName());
    move(psiClass, "pkg");
    checkClassName("pkg.ATest", configuration);
    psiClass = findMainClass(configuration);
    rename(psiClass, "TestClassName");
    assertEquals("TestClassName.test1", configuration.getName());
    psiClass = findMainClass(configuration);

    PsiClass otherTest = mySource.createClass("ATest", TEST_CODE);
    HashSet<PsiMember> members = new HashSet<>();
    assertNotNull(psiClass);
    PsiClass testClass = psiClass;
    members.add(ReadAction.computeBlocking(() -> testClass.findMethodsByName("test1", false)[0]));
    moveMembers(otherTest, members);
    psiClass = findMainClass(configuration);
    checkMethodName("test1", configuration);
    checkClassName("ATest", configuration);
    assertEquals("ATest.test1", configuration.getName());

    assertNotNull(psiClass);
    PsiClass otherClass = psiClass;
    PsiMethod otherMethod = ReadAction.computeBlocking(() -> otherClass.findMethodsByName("otherMethod", false)[0]);
    rename(otherMethod, "newName");
    checkMethodName("test1", configuration);
  }

  @Test
  public void testRenameBadTestClass() {
    PsiClass psiClass = mySource.createClass("NotATest", NOT_A_TEST);
    assertNotNull(psiClass);
    JUnitConfiguration configuration = new JUnitConfiguration("notATest", myFixture.getProject());
    ReadAction.runBlocking(() -> configuration.setMainClass(psiClass));
    configuration.setModule(runInEdtAndGet(() -> configuration.getValidModules()).iterator().next());

    checkConfigurationException("Class 'NotATest' is not a test", configuration);

    RunManagerImpl runManager = (RunManagerImpl)RunManager.getInstance(myFixture.getProject());
    runManager.setTemporaryConfiguration(new RunnerAndConfigurationSettingsImpl(runManager, configuration, false));
    rename(psiClass, "NotATest2");
    JUnitConfiguration.Data data = configuration.getPersistentData();
    assertEquals("NotATest2", data.getMainClassName());

    data.METHOD_NAME = "test";
    data.TEST_OBJECT = JUnitConfiguration.TEST_METHOD;
    checkConfigurationException("Class 'NotATest2' is not a test", configuration);
    rename(ReadAction.computeBlocking(() -> psiClass.findMethodsByName("test", false)[0]), "test2");
    assertEquals("NotATest2", data.getMainClassName());
    assertEquals("test2", data.getMethodName());
  }

  private static void checkConfigurationException(String expectedExceptionMessage, JUnitConfiguration configuration) {
    try {
      ReadAction.runBlocking(() -> configuration.checkConfiguration());
    }
    catch (RuntimeConfigurationException e) {
      assertEquals(expectedExceptionMessage, e.getLocalizedMessage());
      return;
    }
    fail("ConfigurationException expected");
  }

  @Test
  public void testRefactorOtherClass() {
    PsiClass psiClass = mySource.createClass("ATest", TEST_CODE);
    assertNotNull(psiClass);
    JUnitConfiguration configuration = createConfiguration(psiClass);

    psiClass = mySource.createClass("Application", APPLICATION_CODE);
    assertNotNull(psiClass);
    rename(psiClass, "NewName");
    checkClassName("ATest", configuration);
    mySource.createPackage("pkg");

    psiClass = mySource.findClass("NewName");
    assertNotNull(psiClass);
    move(psiClass, "pkg");
    checkClassName("ATest", configuration);
  }

  private void moveMembers(final PsiClass otherTest, final HashSet<PsiMember> members) {
    MockMoveMembersOptions options = new MockMoveMembersOptions(ReadAction.computeBlocking(() -> otherTest.getQualifiedName()), members);
    runInEdtAndWait(() -> new MoveMembersProcessor(myFixture.getProject(), null, options).run());
  }

  private void initModule() {
    mySource.initModule();
    mySource.copyJdkFrom(myFixture.getModule());
    IntelliJProjectConfiguration.LibraryRoots junit4Library = IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4");
    for (File file : junit4Library.getClasses()) {
      VirtualFile libFile = StandardFileSystems.local().findFileByPath(file.getAbsolutePath());
      assertNotNull(libFile);
      mySource.addLibrary(JarFileSystem.getInstance().getJarRootForLocalFile(libFile));
    }
  }

  private void move(final PsiElement psiElement, String packageName) {
    VirtualFile pkgFile = mySource.createPackageDir(packageName);
    final PsiDirectory toDir = ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(pkgFile));
    assertNotNull(toDir);
    PackageWrapper wrapper = ReadAction.computeBlocking(() -> PackageWrapper.create(JavaDirectoryService.getInstance().getPackage(toDir)));
    runInEdtAndWait(() -> new MoveClassesOrPackagesProcessor(myFixture.getProject(), new PsiElement[]{psiElement},
                                                             new SingleSourceRootMoveDestination(wrapper, toDir),
                                                             false, false, null).run());
  }

  private void rename(final PsiElement psiElement, final String newName) {
    runInEdtAndWait(() -> new RenameProcessor(myFixture.getProject(), psiElement, newName, false, false).run());
  }

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    mySource = new TestSources(myFixture.getProject(), myFixture.getTempDir());
    initModule();
  }

  @AfterEach
  void tearDown() {
    mySource.tearDown();
    mySource = null;
  }

  private static PsiClass findMainClass(JUnitConfiguration configuration) {
    return ReadAction.computeBlocking(
      () -> configuration.getConfigurationModule().findClass(configuration.getPersistentData().getMainClassName()));
  }

  private <T extends RunConfiguration> T createConfiguration(@NotNull PsiElement psiClass) {
    T configuration = myFixture.createConfiguration(psiClass, new MapDataContext());
    RunManagerImpl manager = (RunManagerImpl)RunManager.getInstance(myFixture.getProject());
    manager.setTemporaryConfiguration(new RunnerAndConfigurationSettingsImpl(manager, configuration, false));
    return configuration;
  }

  private JUnitConfiguration createJUnitConfiguration(@NotNull PsiElement psiElement,
                                                      @NotNull Class<? extends AbstractJavaTestConfigurationProducer<?>> producerClass,
                                                      @NotNull MapDataContext dataContext) {
    final JUnitConfiguration configuration = JUnitConfigurationTestUtil.createJUnitConfiguration(myFixture, psiElement, producerClass, dataContext);
    RunManagerImpl manager = (RunManagerImpl)RunManager.getInstance(myFixture.getProject());
    manager.setTemporaryConfiguration(new RunnerAndConfigurationSettingsImpl(manager, configuration));
    return configuration;
  }
}
