package com.jetbrains.python.refactoring;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiManager;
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
import com.jetbrains.python.refactoring.convertModulePackage.PyConvertPackageToModuleAction;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.getVirtualFileByName;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/convertPackageToModule")
@Subsystems.Refactoring
@Layers.Functional
public class PyConvertPackageToModuleTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/refactoring/convertPackageToModule/");

  // PY-4387
  @Test
  public void testSimple() throws Exception {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String rootBeforePath = py.get().getTestName(true) + "/before";
    final String rootAfterPath = py.get().getTestName(true) + "/after";
    final VirtualFile copiedDirectory = myFixture.copyDirectoryToProject(rootBeforePath, "");

    final VirtualFile directory = assertInstanceOf(VirtualFile.class, myFixture.findFileInTempDir("a"));
    final PsiDirectory packageToConvert = ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(directory));
    assertNotNull(packageToConvert);
    EdtTestUtil.runInEdtAndWait(() -> {
      new PyConvertPackageToModuleAction().createModuleFromPackage(packageToConvert);

      PlatformTestUtil.assertDirectoriesEqual(copiedDirectory, getVirtualFileByName(py.get().getTestDataPath() +rootAfterPath));
    });
  }
}
