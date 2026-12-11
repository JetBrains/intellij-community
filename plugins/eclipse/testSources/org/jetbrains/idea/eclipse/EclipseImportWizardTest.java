// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.eclipse;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.projectWizard.ProjectWizardTestFixture;
import com.intellij.ide.util.projectWizard.ImportFromSourcesProvider;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.eclipse.importWizard.EclipseProjectImportProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.importProjectFromBlocking;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.importProjectFromOrNullBlocking;
import static com.intellij.ide.projectWizard.ProjectWizardFixtureKt.projectWizardFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class EclipseImportWizardTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ProjectWizardTestFixture> wizardFixture = projectWizardFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  @BeforeEach
  void setUp() {
    wizardFixture.get().removeOtherSdks();
  }

  @Test
  public void testImportProject() throws Exception {
    Module module = doTest(".project");
    assertEquals("root", module.getName());
  }

  @Test
  public void testImportClasspath() throws Exception {
    Module module = doTest(".classpath");
    assertEquals("root", module.getName());
  }

  @Test
  public void testImportFromDirectory() throws Exception {
    Module module = doTest("");
    assertEquals("root", module.getName());
  }

  @Test
  public void testDontImportOpenProject() throws Exception {
    copyTestData("");
    Module module = importProjectFromOrNullBlocking(wizardFixture.get(), projectFixture.get().getBasePath(), null, new EclipseProjectImportProvider());
    assertNull(module);
  }

  private Module doTest(String filePath) throws IOException {
    copyTestData("subdir");
    return importProjectFromBlocking(wizardFixture.get(), projectFixture.get().getBasePath() + "/subdir/" + filePath, null, new EclipseProjectImportProvider());
  }

  private void copyTestData(String subdirName) throws IOException {
    final File currentTestRoot = new File(PluginPathManager.getPluginHomePath("eclipse") + "/testData", "import");
    VirtualFile vTestRoot = StandardFileSystems.local().findFileByPath(currentTestRoot.getAbsolutePath());
    assertNotNull(vTestRoot);
    VirtualFile baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get());
    VirtualFile subdir = StringUtil.isEmpty(subdirName) ? baseDir :
                         WriteAction.computeAndWait(() -> VfsUtil.createDirectoryIfMissing(baseDir, subdirName));
    copyDirContentsTo(vTestRoot, subdir);
  }

  private static void copyDirContentsTo(VirtualFile vTestRoot, VirtualFile toDir) throws IOException {
    WriteCommandAction.writeCommandAction(null).run(() -> {
      for (VirtualFile file : vTestRoot.getChildren()) {
        VfsUtil.copy(file, file, toDir);
      }
    });
  }

  @Test
  public void testImportingFromTwoProviders() throws Exception {
    File dir = tempDirFixture.get().toFile();
    File file = new File(dir, "Foo.java");
    FileUtil.writeToFile(file, "class Foo {}");
    Module module = importProjectFromBlocking(wizardFixture.get(), file.getParent(), null, new ImportFromSourcesProvider(), new EclipseProjectImportProvider());
    VirtualFile[] sourceRoots = ModuleRootManager.getInstance(module).getSourceRoots();
    assertEquals(1, sourceRoots.length);
    assertEquals(StandardFileSystems.local().findFileByPath(file.getParentFile().getAbsolutePath()), sourceRoots[0]);
  }
}
