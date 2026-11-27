// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.fixtures.PyProjectStructureTestUtilKt;
import com.jetbrains.python.packaging.PyRequirement;
import com.jetbrains.python.packaging.common.PythonPackage;
import com.jetbrains.python.packaging.management.RequirementsProviderType;
import com.jetbrains.python.packaging.management.TestPythonPackageManager;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.sdk.pipenv.PipEnvParser;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.packaging.management.TestPythonPackageManagerService.replacePyPiPackageCacheService;
import static com.jetbrains.python.packaging.management.TestPythonPackageManagerService.replacePythonPackageManagerServiceWithTestInstance;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyPackageRequirementsInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyPackageRequirementsInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyPackageRequirementsInspection.class, List.of(), true, "inspections/PyPackageRequirementsInspection/",
                        PythonTestUtil.getTestDataPath(), ".py", true, PyPackageRequirementsInspectionTest::configureInspection);

  private void setRequirementsProvider(@NotNull RequirementsProviderType type) {
    final PythonInterpreter interpreter = PyProjectStructureTestUtilKt.findPythonInterpreterForTests(inspectionFixture.get().getFixture().getModule());
    assertNotNull(interpreter);
    TestPythonPackageManager.setRequirementsProvider(interpreter, type);
  }

  @BeforeEach
  void setUp() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    var cachedPackages = List.of("opster", "clevercss", "django", "test3", "pyzmq", "markdown", "pytest", "django-simple-captcha");

    replacePyPiPackageCacheService(myFixture.getProject(), cachedPackages);
    replacePythonPackageManagerServiceWithTestInstance(myFixture.getProject(), List.of());
    PyProjectStructureTestUtilKt.awaitPythonInterpreters(myFixture.getProject());
  }

  /** The inspection reads the declared packages of the last load, so the files that the test copied are loaded first. */
  private static void configureInspection(@NotNull PyInspectionTestFixture fixture) {
    PyProjectStructureTestUtilKt.loadDeclaredPackagesForTests(fixture.getFixture().getModule());
    fixture.enableInspectionsAndCheckHighlighting();
  }

  @Test
  public void testPartiallySatisfiedRequirementsTxt() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().doMultiFileTest("test1.py");
  }

  @Test
  public void testPartiallySatisfiedSetupPy() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    setRequirementsProvider(RequirementsProviderType.SETUP_PY);
    myFixture.copyDirectoryToProject(inspectionFixture.get().getTestDirectoryPath(), "");
    myFixture.configureFromTempProjectFile("test1.py");
    inspectionFixture.get().configureInspection();
  }

  @Test
  public void testPartiallySatisfiedEnvironmentYml() {
    setRequirementsProvider(RequirementsProviderType.ENVIRONMENT_YML);
    inspectionFixture.get().doMultiFileTest("test1.py");
  }

  @Test
  public void testImportsNotInRequirementsTxt() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().doMultiFileTest("test1.py");
  }

  @Test
  public void testImportsNotInEnvironmentYml() {
    setRequirementsProvider(RequirementsProviderType.ENVIRONMENT_YML);
    inspectionFixture.get().doMultiFileTest("test1.py");
  }

  @Test
  public void testDuplicateInstallAndTests() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    setRequirementsProvider(RequirementsProviderType.SETUP_PY);
    myFixture.copyDirectoryToProject(inspectionFixture.get().getTestDirectoryPath(), "");
    myFixture.configureFromTempProjectFile("test1.py");
    inspectionFixture.get().configureInspection();
  }

  // PY-16753
  @Test
  public void testIpAddressNotInRequirements() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspectionFixture.get().doMultiFileTest("test1.py"));
  }

  // PY-17422
  @Test
  public void testTypingNotInRequirements() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspectionFixture.get().doMultiFileTest("test1.py"));
  }

  // PY-26725
  @Test
  public void testSecretsNotInRequirements() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspectionFixture.get().doMultiFileTest("test1.py"));
  }

  // PY-11963
  // PY-26050
  @Test
  public void testMismatchBetweenPackageAndRequirement() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().doMultiFileTest("test1.py");
  }

  @Test
  public void testOnePackageManyPossibleRequirements() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().doMultiFileTest("test1.py");
  }

  // PY-20489
  @Test
  public void testPackageInstalledIntoModule() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-27337
  @Test
  public void testPackageInExtrasRequire() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    setRequirementsProvider(RequirementsProviderType.SETUP_PY);
    myFixture.copyDirectoryToProject(inspectionFixture.get().getTestDirectoryPath(), "");
    myFixture.configureFromTempProjectFile("a.py");
    inspectionFixture.get().configureInspection();
  }

  // PY-30803
  @Test
  public void testPipEnvEnvironmentMarkers() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    myFixture.copyDirectoryToProject(inspectionFixture.get().getTestDirectoryPath(), "");
    final VirtualFile pipFileLock = myFixture.findFileInTempDir("Pipfile.lock");
    assertNotNull(pipFileLock);
    final List<PyRequirement> requirements = PipEnvParser.getPipFileLockRequirements(pipFileLock);
    final List<String> names = ContainerUtil.map(requirements, PyRequirement::getName);
    assertThat(names).isNotEmpty();
    assertThat(names).contains("atomicwrites", "attrs", "more-itertools", "pathlib2", "pluggy", "py", "pytest", "six");
  }

  // PY-41106
  @Test
  public void testIgnoredRequirementWithExtras() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();

    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    myFixture.configureByText("requirements.txt", "pkg[extras]");

    final PyPackageRequirementsInspection inspection = new PyPackageRequirementsInspection();
    inspection.ignoredPackages.add("pkg");

    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(true, false, true);
  }

  @TestFor(issues = "PY-93909")
  @Test
  public void testIgnoredPackagesWithNullItem() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    myFixture.configureByText("a.py", "import pkg\n");

    final PyPackageRequirementsInspection inspection = new PyPackageRequirementsInspection();
    inspection.ignoredPackages.add(null);
    inspection.ignoredPackages.add("pkg");

    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(true, false, true);
  }

  // PY-54850
  @Test
  public void testRequirementMismatchWarningDisappearsOnInstall() {
    setRequirementsProvider(RequirementsProviderType.REQUIREMENTS_TXT);
    PythonPackage zopeInterfacePackage = new PythonPackage("zope.interface", "5.4.0", false);

    replacePythonPackageManagerServiceWithTestInstance(inspectionFixture.get().getFixture().getProject(), Collections.singletonList(zopeInterfacePackage));

    inspectionFixture.get().doMultiFileTest("a.py");
  }
}