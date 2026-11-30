// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectWizard;

import com.intellij.ide.actions.ImportModuleAction;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.util.projectWizard.ImportFromSourcesProvider;
import com.intellij.ide.util.projectWizard.ModuleImportProvider;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.libraries.LibraryTable;
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.projectImport.ProjectImportProvider;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.importModuleFromBlocking;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.importProjectFromBlocking;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.projectWizardFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class ImportActionTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private static final TestFixture<Module> moduleFixture = moduleFixture(projectFixture, "main");

  private final TestFixture<Path> tempDirFixture = tempPathFixture();
  private final TestFixture<ProjectWizardTestFixture> wizardFixture = projectWizardFixture(projectFixture);
  private ProjectWizardTestFixture wizards;

  @BeforeEach
  void setUp() {
    moduleFixture.get();
    wizards = wizardFixture.get();
    wizards.removeOtherSdks();
  }

  // testImportModule and testImportModuleFromSources add modules to the project of the class
  @AfterEach
  void tearDown() {
    Project project = projectFixture.get();
    Module mainModule = moduleFixture.get();
    WriteAction.runAndWait(() -> {
      ModuleManager moduleManager = ModuleManager.getInstance(project);
      for (Module module : moduleManager.getModules()) {
        if (module != mainModule) {
          moduleManager.disposeModule(module);
        }
      }
    });
  }

  @Test
  public void testImportModule() {
    String path = PathManagerEx.getTestDataPath("/ide/importAction/module/foo.iml");
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(path);
    assertNotNull(file);
    assertEquals(1, ModuleManager.getInstance(wizards.getProject()).getModules().length);
    Module module = importModuleFromBlocking(wizards, new ModuleImportProvider(), file.getPath());
    assertEquals("foo", module.getName());
    assertEquals(2, ModuleManager.getInstance(wizards.getProject()).getModules().length);
  }

  @Test
  public void testImportModuleFromSources() {
    Module module = importModuleFromBlocking(wizards, new ImportFromSourcesProvider(), PathManagerEx.getTestDataPath("/ide/importAction/sources"));
    assertEquals("importAction", module.getName());
    VirtualFile[] roots = ModuleRootManager.getInstance(module).getSourceRoots();
    assertEquals(1, roots.length);
  }

  @Test
  public void testBalanced() throws IOException {
    String path = getModuleMaximizationPath("balanced");
    Project project = importProjectFromBlocking(wizards, path, null, new ImportFromSourcesProvider()).getProject();
    Module[] modules = ModuleManager.getInstance(project).getModules();
    assertEquals(2, modules.length);
    List<VirtualFile> contentRoots = getSingleContentRoots(modules);
    assertPathsEqual(path + "/m1", contentRoots.get(0).getPath());
    assertPathsEqual(path + "/m2", contentRoots.get(1).getPath());
  }

  @Test
  public void testUnbalanced() throws IOException {
    String path = getModuleMaximizationPath("unbalanced");
    Project project = importProjectFromBlocking(wizards, path, null, new ImportFromSourcesProvider()).getProject();
    Module[] modules = ModuleManager.getInstance(project).getModules();
    assertEquals(2, modules.length);
    List<VirtualFile> contentRoots = getSingleContentRoots(modules);
    assertPathsEqual(path + "/inner/m1", contentRoots.get(0).getPath());
    assertPathsEqual(path + "/inner/m2", contentRoots.get(1).getPath());
  }

  @Test
  public void testSingleModuleInProject() throws IOException {
    String path = getModuleMaximizationPath("single");
    Project project = importProjectFromBlocking(wizards, path, null, new ImportFromSourcesProvider()).getProject();
    Module[] modules = ModuleManager.getInstance(project).getModules();
    assertEquals(1, modules.length);
    List<VirtualFile> contentRoots = getSingleContentRoots(modules);
    assertPathsEqual(path, contentRoots.get(0).getPath());
  }

  private static void assertPathsEqual(String path1, String path2) {
    assertEquals(FileUtil.normalize(path1), FileUtil.normalize(path2));
  }

  // the import saves .idea/workspace.xml in the project directory, so the test imports a copy of the test data
  private String getModuleMaximizationPath(String projectName) throws IOException {
    String basePath = "/ide/importAction/moduleMaximization";
    File copy = Files.createTempDirectory(tempDirFixture.get(), projectName).resolve(projectName).toFile();
    FileUtil.copyDir(new File(PathManagerEx.getTestDataPath(basePath + "/" + projectName)), copy);
    return copy.getPath();
  }

  private static List<VirtualFile> getSingleContentRoots(Module[] modules) {
    List<VirtualFile> contentRoots = new ArrayList<>();
    for (Module module : modules) {
      VirtualFile[] moduleContentRoots = ModuleRootManager.getInstance(module).getContentRoots();
      assertEquals(1, moduleContentRoots.length);
      contentRoots.add(moduleContentRoots[0]);
    }
    return contentRoots;
  }

  @Test
  public void testImportProjectFromSources() throws IOException {
    File file = Files.writeString(Files.createTempDirectory(tempDirFixture.get(), "sources").resolve("Foo.java"), "class Foo {}").toFile();
    Module module = importProjectFromBlocking(wizards, file.getParent(), step -> {
      assertEquals("Existing sources", wizards.getWizard().getSequence().getSelectedType());
    }, new ImportFromSourcesProvider());

    VirtualFile[] roots = ModuleRootManager.getInstance(module).getSourceRoots();
    assertEquals(1, roots.length);
  }

  @Test
  public void testImportProjectWithLibrary() throws IOException {
    File tempDirectory = Files.createTempDirectory(tempDirFixture.get(), "project").toFile();
    FileUtil.copyDir(new File(PathManagerEx.getTestDataPath("/ide/importAction/project")), tempDirectory);
    Module module = importProjectFromBlocking(wizards, tempDirectory.getPath(), null, new ImportFromSourcesProvider());
    LibraryTable table = LibraryTablesRegistrar.getInstance().getLibraryTable(module.getProject());
    Library[] libraries = table.getLibraries();
    assertEquals(1, libraries.length);
    OrderEntry[] entries = ModuleRootManager.getInstance(module).getOrderEntries();
    assertEquals(3, entries.length);
    assertEquals("google-play-services", entries[2].getPresentableName());
  }

  @Test
  public void testProvidersCompatibility() {
    Set<Class<?>> project = ContainerUtil.map2Set(ImportModuleAction.getProviders(null), ProjectImportProvider::getClass);
    assertFalse(project.contains(ModuleImportProvider.class));
    Set<Class<?>> modular = ContainerUtil.map2Set(ImportModuleAction.getProviders(wizards.getProject()), ProjectImportProvider::getClass);
    assertTrue(modular.contains(ModuleImportProvider.class));
  }
}
