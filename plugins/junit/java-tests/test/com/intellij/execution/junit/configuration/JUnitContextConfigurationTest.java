// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.configuration;

import com.intellij.execution.Location;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.junit.AllInPackageConfigurationProducer;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.junit.JUnitUtil;
import com.intellij.execution.junit.TestInClassConfigurationProducer;
import com.intellij.execution.junit2.PsiMemberParameterizedLocation;
import com.intellij.execution.junit2.info.MethodLocation;
import com.intellij.execution.testframework.TestSearchScope;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiPackage;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkClassName;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkMethodName;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkPackage;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.checkTestObject;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.createJUnitConfiguration;
import static com.intellij.execution.junit.configuration.JUnitConfigurationTestUtil.testDataPath;
import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class JUnitContextConfigurationTest {
  private static final String PACKAGE_NAME = "apackage";
  private static final String SHORT_CLASS_NAME = "SampleClass";
  private static final String CLASS_NAME = PACKAGE_NAME + "." + SHORT_CLASS_NAME;
  private static final String METHOD_NAME = "test1";

  private final TestFixture<ConfigurationTestFixture> fixture =
    configurationTestFixture(ConfigurationTestFixture.Options.configuration().withTestDataPath(testDataPath()));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    myFixture.addModule("commonConfiguration");
  }

  @Test
  public void testAbstractJUnit3TestCase() {
    String packageName = "abstractTests";
    String shortName = "AbstractTest";
    String qualifiedName = StringUtil.getQualifiedName(packageName, shortName);
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), qualifiedName);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName(METHOD_NAME, false)[0]);
    JUnitConfiguration configuration = myFixture.createConfiguration(testMethod);

    checkClassName(qualifiedName, configuration);
    checkMethodName(METHOD_NAME, configuration);
    checkPackage(packageName, configuration);
    checkGeneratedName(configuration, shortName + "." + METHOD_NAME);
  }

  @Test
  public void testMethodInAbstractJUnit3TestCase() {
    String packageName = "abstractTests";
    String shortName = "AbstractTestImpl1";
    String qualifiedName = StringUtil.getQualifiedName(packageName, shortName);
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), qualifiedName);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName(METHOD_NAME, true)[0]);

    JUnitConfiguration configuration = ReadAction.computeBlocking(() -> {
      MapDataContext dataContext = new MapDataContext();
      dataContext.put(CommonDataKeys.PROJECT, myFixture.getProject());
      if (PlatformCoreDataKeys.MODULE.getData(dataContext) == null) {
        dataContext.put(PlatformCoreDataKeys.MODULE, ModuleUtilCore.findModuleForPsiElement(testMethod));
      }
      dataContext.put(Location.DATA_KEY, MethodLocation.elementInClass(testMethod, psiClass));

      ConfigurationContext context = ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN);
      RunnerAndConfigurationSettings settings = context.getConfiguration();
      return (JUnitConfiguration)settings.getConfiguration();
    });

    checkClassName(qualifiedName, configuration);
    checkMethodName(METHOD_NAME, configuration);
    checkPackage(packageName, configuration);
    checkGeneratedName(configuration, shortName + "." + METHOD_NAME);
  }

  //fake parameterized by providing corresponding location
  @Test
  public void testMethodInAbstractParameterizedTest() {
    String packageName = "abstractTests";
    String shortName = "AbstractTestImpl1";
    String qualifiedName = StringUtil.getQualifiedName(packageName, shortName);
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), qualifiedName);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName(METHOD_NAME, true)[0]);

    JUnitConfiguration configuration = ReadAction.computeBlocking(() -> {
      MapDataContext dataContext = new MapDataContext();
      dataContext.put(CommonDataKeys.PROJECT, myFixture.getProject());
      if (PlatformCoreDataKeys.MODULE.getData(dataContext) == null) {
        dataContext.put(PlatformCoreDataKeys.MODULE, ModuleUtilCore.findModuleForPsiElement(testMethod));
      }
      dataContext.put(Location.DATA_KEY, new PsiMemberParameterizedLocation(myFixture.getProject(), testMethod, psiClass, "param"));

      ConfigurationContext context = ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN);
      RunnerAndConfigurationSettings settings = context.getConfiguration();
      return (JUnitConfiguration)settings.getConfiguration();
    });

    checkClassName(qualifiedName, configuration);
    checkMethodName(METHOD_NAME, configuration);
    checkPackage(packageName, configuration);
    checkGeneratedName(configuration, shortName + "." + METHOD_NAME);
  }

  @Test
  public void testJUnitMethodTest() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiMethod testMethod = ReadAction.computeBlocking(() -> psiClass.findMethodsByName(METHOD_NAME, false)[0]);
    JUnitConfiguration configuration = myFixture.createConfiguration(testMethod);
    checkTestObject(JUnitConfiguration.TEST_METHOD, configuration);
    checkClassName(CLASS_NAME, configuration);
    checkMethodName(METHOD_NAME, configuration);
    checkPackage(PACKAGE_NAME, configuration);
    checkGeneratedName(configuration, SHORT_CLASS_NAME + "." + METHOD_NAME);
  }

  @Test
  public void testJUnitClassTest() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    final MapDataContext dataContext = new MapDataContext();
    JUnitConfiguration configuration = createJUnitConfiguration(myFixture, psiClass, TestInClassConfigurationProducer.class, dataContext);
    checkTestObject(JUnitConfiguration.TEST_CLASS, configuration);
    checkClassName(CLASS_NAME, configuration);
    checkPackage(PACKAGE_NAME, configuration);
    checkGeneratedName(configuration, SHORT_CLASS_NAME);
  }


  @Test
  public void testRecreateJUnitClass() {
    myFixture.createEmptyModule();
    myFixture.addDependency(myFixture.getModule2(), myFixture.getModule1());
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiPackage psiPackage = ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(psiClass));
    JUnitConfiguration configuration = createJUnitConfiguration(myFixture, psiPackage, AllInPackageConfigurationProducer.class, new MapDataContext());
    configuration.getPersistentData().setScope(TestSearchScope.MODULE_WITH_DEPENDENCIES);
    configuration.setModule(myFixture.getModule2());
    MapDataContext dataContext = new MapDataContext();
    dataContext.put(RunConfiguration.DATA_KEY, configuration);
    configuration = createJUnitConfiguration(myFixture, psiClass, TestInClassConfigurationProducer.class, dataContext);
    checkClassName(ReadAction.computeBlocking(() -> psiClass.getQualifiedName()), configuration);
    assertEquals(Collections.singleton(myFixture.getModule2()), new HashSet(Arrays.asList(configuration.getModules())));
  }

  @Test
  public void testJUnitPackage() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiPackage psiPackage = ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(psiClass));
    final MapDataContext dataContext = new MapDataContext();
    final Module module = ReadAction.computeBlocking(() -> ModuleUtilCore.findModuleForPsiElement(psiClass));
    dataContext.put(PlatformCoreDataKeys.MODULE.getName(), module);
    JUnitConfiguration configuration = createJUnitConfiguration(myFixture, psiPackage, AllInPackageConfigurationProducer.class, dataContext);
    checkTestObject(JUnitConfiguration.TEST_PACKAGE, configuration);
    checkPackage(PACKAGE_NAME, configuration);
    checkGeneratedName(configuration, PACKAGE_NAME + " in " + module.getName());
  }

  @Test
  public void testJUnitDefaultPackage() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiPackage psiPackage = ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(psiClass));
    PsiPackage defaultPackage = ReadAction.computeBlocking(() -> psiPackage.getParentPackage());
    final Module module = ReadAction.computeBlocking(() -> ModuleUtilCore.findModuleForPsiElement(psiClass));
    final MapDataContext dataContext = new MapDataContext();
    dataContext.put(PlatformCoreDataKeys.MODULE.getName(), module);
    JUnitConfiguration configuration = createJUnitConfiguration(myFixture, defaultPackage, AllInPackageConfigurationProducer.class, dataContext);
    checkTestObject(JUnitConfiguration.TEST_PACKAGE, configuration);
    checkPackage("", configuration);
    checkGeneratedName(configuration, "All in " + module.getName());
  }

  @Test
  public void testReusingConfiguration() {
    RunManager runManager = RunManager.getInstance(myFixture.getProject());
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiPackage psiPackage = ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(psiClass));

    ConfigurationContext context = myFixture.createContext(psiClass);
    assertNull(findExisting(context));
    RunnerAndConfigurationSettings testClass = getConfiguration(context);
    runManager.addConfiguration(testClass);
    context = myFixture.createContext(psiClass);
    assertSame(testClass, findExisting(context));

    runManager.setSelectedConfiguration(testClass);
    context = myFixture.createContext(psiPackage);
    assertNull(findExisting(context));
    RunnerAndConfigurationSettings testPackage = getConfiguration(context);
    runManager.addConfiguration(testPackage);
    context = myFixture.createContext(psiPackage);
    assertSame(testPackage, findExisting(context));
    assertSame(testClass, runManager.getSelectedConfiguration());
    runManager.setSelectedConfiguration(findExisting(context));
    assertSame(testPackage, runManager.getSelectedConfiguration());
  }

  @Test
  public void testJUnitGeneratedName() {
    PsiClass psiClass = myFixture.findClass(myFixture.getModule1(), CLASS_NAME);
    PsiPackage psiPackage = ReadAction.computeBlocking(() -> JUnitUtil.getContainingPackage(psiClass));
    JUnitConfiguration configuration = new JUnitConfiguration(null, myFixture.getProject());
    JUnitConfiguration.Data data = configuration.getPersistentData();
    data.PACKAGE_NAME = ReadAction.computeBlocking(() -> psiPackage.getQualifiedName());
    data.TEST_OBJECT = JUnitConfiguration.TEST_PACKAGE;
    assertEquals(PACKAGE_NAME, configuration.suggestedName());
    data.PACKAGE_NAME = "not.existing.pkg";
    assertEquals("not.existing.pkg", configuration.suggestedName());

    data.TEST_OBJECT = JUnitConfiguration.TEST_CLASS;
    data.MAIN_CLASS_NAME = ReadAction.computeBlocking(() -> psiClass.getQualifiedName());
    assertEquals(SHORT_CLASS_NAME, configuration.suggestedName());
    data.MAIN_CLASS_NAME = "not.existing.TestClass";
    assertEquals("TestClass", configuration.suggestedName());
    data.MAIN_CLASS_NAME = "pkg.TestClass.";
    assertEquals("pkg.TestClass.", configuration.suggestedName());
    data.MAIN_CLASS_NAME = "TestClass";
    assertEquals("TestClass", configuration.suggestedName());

    data.TEST_OBJECT = JUnitConfiguration.TEST_METHOD;
    data.MAIN_CLASS_NAME = ReadAction.computeBlocking(() -> psiClass.getQualifiedName());
    data.METHOD_NAME = METHOD_NAME;
    assertEquals(SHORT_CLASS_NAME + "." + METHOD_NAME, configuration.suggestedName());
    data.MAIN_CLASS_NAME = "not.existing.TestClass";
    assertEquals("TestClass." + METHOD_NAME, configuration.suggestedName());
  }

  private static RunnerAndConfigurationSettings findExisting(ConfigurationContext context) {
    return ReadAction.computeBlocking(() -> context.findExisting());
  }

  private static RunnerAndConfigurationSettings getConfiguration(ConfigurationContext context) {
    return ReadAction.computeBlocking(() -> context.getConfiguration());
  }

  private static void checkGeneratedName(JUnitConfiguration configuration, String name) {
    assertEquals(configuration.suggestedName(), configuration.getName());
    assertEquals(name, configuration.getName());
  }

}