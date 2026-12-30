// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.actions;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.python.pyproject.model.api.PyProjectDataKeys;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.namespacePackages.PyMarkAsNamespacePackageAction;
import com.jetbrains.python.namespacePackages.PyNamespacePackagesService;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/actions/MarkAsNamespacePackage")
@Subsystems.IDE
@Layers.Functional
public class PyMarkAsNamespacePackageActionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/actions/MarkAsNamespacePackage");

  private static final String PLAIN_DIR = "plainDirectory";
  private static final String NAMESPACE_PACK_DIR = "namespacePackage";
  private static final String ORDINARY_PACK_DIR = "ordinaryPackage";

  private PyNamespacePackagesService myNspService;

  @BeforeEach
  void setUp() {
    myNspService = PyNamespacePackagesService.getInstance(py.get().getFixture().getModule());
  }

  @Test
  public void testProjectWithoutModule() throws Exception {
    var fixture = py.get().getFixture();
    var directory = fixture.getTempDirFixture().findOrCreateDir("light");
    var project = fixture.getProject();
    var context = SimpleDataContext.builder()
      .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, new VirtualFile[] {directory})
      .add(CommonDataKeys.PROJECT, project)
      .add(PyProjectDataKeys.PY_PROJECT, new PyProject(directory.toNioPath(), project, "light", null))
      .build();
    var action = new PyMarkAsNamespacePackageAction();
    var event = TestActionEvent.createTestEvent(action, context);
    ReadAction.runBlocking(() -> ActionUtil.updateAction(action, event));
    assertFalse(event.getPresentation().isVisible());
    assertFalse(event.getPresentation().isEnabled());
    EdtTestUtil.runInEdtAndWait(() -> action.actionPerformed(event));
  }

  @Test
  public void testPlainDirectory() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doCopyDirectory();

    Presentation presentation = doLaunchAction(PLAIN_DIR);
    assertTrue(presentation.isEnabledAndVisible());
    assertEquals(presentation.getText(), PyBundle.message("python.namespace.package.folder"));
    assertTrue(myNspService.isMarked(myFixture.findFileInTempDir(PLAIN_DIR)));

    presentation = doLaunchAction(PLAIN_DIR);
    assertTrue(presentation.isEnabledAndVisible());
    assertEquals(presentation.getText(), PyBundle.message("python.unmark.as.namespace.package"));
    assertFalse(myNspService.isMarked(myFixture.findFileInTempDir(PLAIN_DIR)));
  }

  @Test
  public void testOrdinaryPackage() {
    doCopyDirectory();

    Presentation presentation = doLaunchAction(ORDINARY_PACK_DIR);
    assertTrue(presentation.isVisible());
    assertFalse(presentation.isEnabled());
    assertFalse(myNspService.isMarked(py.get().getFixture().findFileInTempDir(ORDINARY_PACK_DIR)));
  }

  @Test
  public void testNestedNamespacePackage() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doCopyDirectory();
    EdtTestUtil.runInEdtAndWait(() -> myNspService.toggleMarkingAsNamespacePackage(myFixture.findFileInTempDir(NAMESPACE_PACK_DIR)));
    assertTrue(myNspService.isMarked(myFixture.findFileInTempDir(NAMESPACE_PACK_DIR)));
    EdtTestUtil.runInEdtAndWait(() -> assertTrue(myNspService.isNamespacePackage(myFixture.findFileInTempDir(NAMESPACE_PACK_DIR + "/nestedNamespacePackage"))));

    Presentation presentation = doLaunchAction(NAMESPACE_PACK_DIR + "/nestedNamespacePackage");
    assertTrue(presentation.isVisible());
    assertFalse(presentation.isEnabled());
  }

  @Test
  public void testPlainDirectoryInOrdinaryPackage() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doCopyDirectory();

    Presentation presentation = doLaunchAction(ORDINARY_PACK_DIR + "/nestedPlainDirectory");
    assertTrue(presentation.isEnabledAndVisible());
    assertEquals(presentation.getText(), PyBundle.message("python.namespace.package.folder"));
    assertTrue(myNspService.isMarked(myFixture.findFileInTempDir(ORDINARY_PACK_DIR + "/nestedPlainDirectory")));

    presentation = doLaunchAction(ORDINARY_PACK_DIR + "/nestedPlainDirectory");
    assertTrue(presentation.isEnabledAndVisible());
    assertEquals(presentation.getText(), PyBundle.message("python.unmark.as.namespace.package"));
    assertFalse(myNspService.isMarked(myFixture.findFileInTempDir(ORDINARY_PACK_DIR + "/nestedPlainDirectory")));
  }

  @Test
  public void testSourceRoot() {
    doCopyDirectory();

    py.get().runWithSourceRoots(List.of(py.get().getFixture().findFileInTempDir("sourceRoot")), () -> {
      Presentation presentation = doLaunchAction("sourceRoot");
      assertTrue(presentation.isVisible());
      assertFalse(presentation.isEnabled());
    });
  }

  @Test
  public void testPython2PlainDirectory() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      doCopyDirectory();
      Presentation presentation = doLaunchAction(PLAIN_DIR);
      assertFalse(presentation.isVisible());
      assertFalse(presentation.isEnabled());
    });
  }

  @Test
  public void testNotProjectDirectory() {
    final String libRootPath = py.get().getTestDataPath() + "/" + py.get().getTestName(false);
    final VirtualFile libRoot = StandardFileSystems.local().findFileByPath(libRootPath);
    py.get().runWithAdditionalClassEntryInSdkRoots(libRoot, () -> {
      VirtualFile libPlainDirectory = libRoot.findChild("plainDirectory");
      Presentation presentation = doLaunchAction(libPlainDirectory);
      assertTrue(presentation.isVisible());
      assertFalse(presentation.isEnabled());
    });
  }

  private @NotNull Presentation doLaunchAction(@NotNull String directoryPath) {
    return doLaunchAction(py.get().getFixture().findFileInTempDir(directoryPath));
  }

  private @NotNull Presentation doLaunchAction(@NotNull VirtualFile directory) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    DataContext dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, new VirtualFile[] {directory})
      .add(CommonDataKeys.PROJECT, myFixture.getProject())
      .add(PlatformCoreDataKeys.MODULE, myFixture.getModule())
      .build();

    AnAction action = new PyMarkAsNamespacePackageAction();
    AnActionEvent e = TestActionEvent.createTestEvent(action, dataContext);
    ReadAction.runBlocking(() -> ActionUtil.updateAction(action, e));
    if (e.getPresentation().isEnabledAndVisible()) {
      EdtTestUtil.runInEdtAndWait(() -> ActionUtil.performAction(action, e));
    }

    return e.getPresentation();
  }

  private void doCopyDirectory() {
    py.get().getFixture().copyDirectoryToProject(py.get().getTestName(false), "");
  }
}