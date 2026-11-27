package com.jetbrains.python.refactoring;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.refactoring.convertModulePackage.PyConvertModuleToPackageAction;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.getVirtualFileByName;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/convertModuleToPackage")
@Subsystems.Refactoring
@Layers.Functional
public class PyConvertModuleToPackageTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/refactoring/convertModuleToPackage/");

  // PY-4387
  @Test
  public void testSimple() throws Exception {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String rootBeforePath = py.get().getTestName(true) + "/before";
    final String rootAfterPath = py.get().getTestName(true) + "/after";
    final VirtualFile copiedDirectory = myFixture.copyDirectoryToProject(rootBeforePath, "");
    myFixture.configureByFile("a.py");

    final PyFile moduleToConvert = assertInstanceOf(PyFile.class, myFixture.getFile());
    new PyConvertModuleToPackageAction().createPackageFromModule(moduleToConvert);

    final VirtualFile expectedDirectory = getVirtualFileByName(py.get().getTestDataPath() +rootAfterPath);
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertDirectoriesEqual(copiedDirectory, expectedDirectory));
  }
}
