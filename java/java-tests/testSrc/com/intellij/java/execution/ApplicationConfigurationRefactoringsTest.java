// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.execution.RunManager;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.refactoring.PackageWrapper;
import com.intellij.refactoring.move.moveClassesOrPackages.MoveClassesOrPackagesProcessor;
import com.intellij.refactoring.move.moveClassesOrPackages.SingleSourceRootMoveDestination;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class ApplicationConfigurationRefactoringsTest {
  private static final String APPLICATION_CODE = "public class Application {" +
                                                 "  public static void main(String[] args) {\n" +
                                                 "  }" +
                                                 "}";
  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(ConfigurationTestFixture.Options.configuration());
  private ConfigurationTestFixture myFixture;
  private TestSources mySource;

  @Test
  public void testRenameApplication() {
    PsiClass psiClass = mySource.createClass("Application", APPLICATION_CODE);
    assertNotNull(psiClass);
    ApplicationConfiguration configuration = createConfiguration(psiClass);
    assertNotNull(configuration);
    rename(psiClass, "NewName");
    try {
      ReadAction.runBlocking(() -> configuration.checkConfiguration());
    }
    catch (RuntimeConfigurationException e) {
      fail("Unexpected ConfigurationException: " + e);
    }
    assertEquals("NewName", configuration.getMainClassName());
  }

  @Test
  public void testMoveApplication() {
    PsiClass psiClass = mySource.createClass("Application", APPLICATION_CODE);
    assertNotNull(psiClass);
    ApplicationConfiguration configuration = createConfiguration(psiClass);
    move(psiClass, "pkg");
    try {
      ReadAction.runBlocking(() -> configuration.checkConfiguration());
    }
    catch (RuntimeConfigurationException e) {
      fail("Unexpected ConfigurationException: " + e);
    }

    assertEquals("pkg.Application", configuration.getMainClassName());
    rename(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("pkg")), "pkg2");
    assertEquals("pkg2.Application", configuration.getMainClassName());
  }

  private void initModule() {
    mySource.initModule();
    mySource.copyJdkFrom(myFixture.getModule());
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

  private <T extends RunConfiguration> T createConfiguration(@NotNull PsiElement psiClass) {
    T configuration = myFixture.createConfiguration(psiClass, new MapDataContext());
    RunManagerImpl manager = (RunManagerImpl)RunManager.getInstance(myFixture.getProject());
    manager.setTemporaryConfiguration(new RunnerAndConfigurationSettingsImpl(manager, configuration, false));
    return configuration;
  }
}
