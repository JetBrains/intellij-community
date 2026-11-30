// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectWizard;

import com.intellij.ide.projectWizard.generators.IntelliJJavaNewProjectWizardData;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.JavaSdkVersion;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SimpleJavaSdkType;
import com.intellij.openapi.projectRoots.impl.JavaSdkImpl;
import com.intellij.openapi.roots.LanguageLevelProjectExtension;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.SystemProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Collection;

import static com.intellij.ide.projectWizard.NewProjectWizardConstants.Language.JAVA;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.createModuleFromTemplateBlocking;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.createProjectFromTemplateBlocking;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.projectWizardFixture;
import static com.intellij.ide.projectWizard.ProjectWizardTestFixture.DEFAULT_SDK;
import static com.intellij.ide.projectWizard.generators.IntelliJJavaNewProjectWizardData.getJavaData;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class NewProjectWizardTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<ProjectWizardTestFixture> wizardFixture = projectWizardFixture(projectFixture);
  private ProjectWizardTestFixture wizards;

  @BeforeEach
  void setUp() {
    wizards = wizardFixture.get();
    wizards.removeOtherSdks();
    wizards.configureJdk();
  }

  @Test
  public void testCreateProject() throws Exception {
    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {});
    assertNotNull(project);
    Sdk sdk = ProjectRootManager.getInstance(project).getProjectSdk();
    assertNotNull(sdk);
    JavaSdkVersion version = JavaSdk.getInstance().getVersion(sdk);
    assertNotNull(version);
    assertEquals(version.getMaxLanguageLevel(), LanguageLevelProjectExtension.getInstance(project).getLanguageLevel());
  }

  @Test
  public void testModuleJdk() throws Exception {
    wizards.configureJdk();

    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {});
    final var manager = ModuleManager.getInstance(project);

    // Default module should have null JDK
    assertEquals(1, manager.getModules().length);
    final var module = manager.getModules()[0];
    assertTrue(ModuleRootManager.getInstance(module).isSdkInherited());
  }

  @Test
  public void testNewModuleJdk() throws Exception {
    final Sdk otherSdk = new SimpleJavaSdkType().createJdk("_other", SystemProperties.getJavaHome());
    final Sdk defaultSdk = ProjectJdkTable.getInstance().findJdk(DEFAULT_SDK);
    final String moduleName = "new_module";

    wizards.addSdk(defaultSdk);
    wizards.addSdk(otherSdk);

    // Project with default JDK
    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {
      getJavaData(step).setJdkIntent(ProjectWizardJdkIntent.Companion.fromJdk(defaultSdk));
    });
    assertEquals(ProjectRootManager.getInstance(project).getProjectSdk().getName(), defaultSdk.getName());

    // Module with custom JDK
    createModuleFromTemplateBlocking(wizards, project, JAVA, step -> {
      getJavaData(step).setJdkIntent(ProjectWizardJdkIntent.Companion.fromJdk(otherSdk));
      getJavaData(step).setModuleName(moduleName);
    });

    final var manager = ModuleManager.getInstance(project);
    assertEquals(2, manager.getModules().length);

    // Module JDK should be _other
    final var module = manager.findModuleByName(moduleName);
    assertNotNull(module);
    assertFalse(ModuleRootManager.getInstance(module).isSdkInherited());
    assertEquals(ModuleRootManager.getInstance(module).getSdk().getName(), otherSdk.getName());
  }

  @Test
  public void testDefaultLanguageLevel13() throws Exception {
    Project project = doLanguageLevelTest(LanguageLevel.JDK_1_3);
    assertFalse(LanguageLevelProjectExtension.getInstance(project).getDefault());
  }

  @Test
  public void testDefaultLanguageLevel19() throws Exception {
    Project project = doLanguageLevelTest(LanguageLevel.JDK_1_9);
    assertFalse(LanguageLevelProjectExtension.getInstance(project).getDefault());
  }

  @Test
  public void testDefaultLanguageLevel() throws Exception {
    final Sdk defaultSdk = ProjectJdkTable.getInstance().findJdk(DEFAULT_SDK);

    JavaSdkVersion version = JavaSdk.getInstance().getVersion(defaultSdk);
    assertNotNull(version);

    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {
    });
    Boolean def = LanguageLevelProjectExtension.getInstance(project).getDefault();
    LanguageLevel level = LanguageLevelProjectExtension.getInstance(project).getLanguageLevel();
    assertEquals(version.getMaxLanguageLevel(), level);
    assertTrue(def);
  }

  @Test
  public void testChangeSdk() throws Exception {
    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {});
    Sdk jdk17 = IdeaTestUtil.getMockJdk17();
    wizards.addSdk(jdk17);
    setProjectSdk(project, jdk17);
    LanguageLevelProjectExtension extension = LanguageLevelProjectExtension.getInstance(project);
    assertTrue(extension.isDefault());
    assertNotSame(LanguageLevel.JDK_1_8, extension.getLanguageLevel());
    Sdk jdk18 = IdeaTestUtil.getMockJdk18();
    wizards.addSdk(jdk18);
    setProjectSdk(project, jdk18);
    assertEquals(LanguageLevel.JDK_1_8, extension.getLanguageLevel());
  }

  @Test
  public void testMigrateFromOldDefaults() throws Exception {
    LanguageLevelProjectExtension defaultExt = LanguageLevelProjectExtension.getInstance(ProjectManager.getInstance().getDefaultProject());
    WriteAction.runAndWait(() -> {
      defaultExt.setLanguageLevel(LanguageLevel.JDK_1_4);
      defaultExt.setDefault(null); // emulate migration from previous build
    });

    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {});
    LanguageLevelProjectExtension extension = LanguageLevelProjectExtension.getInstance(project);
    Sdk sdk = ProjectRootManager.getInstance(project).getProjectSdk();
    JavaSdkVersion version = JavaSdk.getInstance().getVersion(sdk);
    assertEquals(version.getMaxLanguageLevel(), extension.getLanguageLevel());
  }

  @Test
  public void testSampleCode() throws Exception {
    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {
      getJavaData(step).setAddSampleCode(true);
    });
    final var mainSearch = ReadAction.computeBlocking(
      () -> FilenameIndex.getVirtualFilesByName("Main.java", GlobalSearchScope.projectScope(project)));
    assertFalse(mainSearch.isEmpty());
  }

  @Test
  public void testSampleCodeInstanceMethodWithoutPackages() throws Exception {
    Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {
      IntelliJJavaNewProjectWizardData data = getJavaData(step);
      final Sdk sdk = new JavaSdkImpl().createJdk("java version \"25.0.1\"", SystemProperties.getJavaHome());
      data.setJdkIntent(ProjectWizardJdkIntent.Companion.fromJdk(sdk));
      data.setAddSampleCode(true);
    });
    Collection<VirtualFile> mainSearch = ReadAction.computeBlocking(
      () -> FilenameIndex.getVirtualFilesByName("Main.java", GlobalSearchScope.projectScope(project)));
    VirtualFile virtualFile = mainSearch.iterator().next();
    String path = virtualFile.getPath();
    String text = FileUtilRt.loadFile(new File(path));
    assertTrue(text.contains("\nvoid main()"));
    assertFalse(text.contains("class Main"));
  }

  private static void setProjectSdk(final Project project, final Sdk jdk17) {
    WriteAction.runAndWait(() -> ProjectRootManager.getInstance(project).setProjectSdk(jdk17));
  }

  private Project doLanguageLevelTest(LanguageLevel languageLevel) {
    var regValue = Registry.get("default.language.level.name");

    try {
      regValue.setValue(languageLevel.name());

      Project project = createProjectFromTemplateBlocking(wizards, JAVA, step -> {});
      assertEquals(languageLevel, LanguageLevelProjectExtension.getInstance(project).getLanguageLevel());
      return project;
    }
    finally {
      regValue.setValue(""); // resetToDefault does not clear cache. This is a bug in the RegistryValue.
      regValue.resetToDefault();
    }
  }
}
