package com.jetbrains.python.packaging;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.python.requirements.parser.PyRequirementParser;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.PackagingRequirements
@Layers.Functional
public class PyPackageTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  // http://legacy.python.org/dev/peps/pep-0386/
  @Test
  public void testIsAtLeastVersionNormal() {
    final PyPackage pyPackage = new PyPackage("somePackage", "1.2.3.4");
    assertTrue(pyPackage.matches(createRequirement("somePackage>=1.2")), "Failed to check normal version");
    assertTrue(pyPackage.matches(createRequirement("somePackage>=1.2.3")), "Failed to check normal version");
    assertTrue(pyPackage.matches(createRequirement("somePackage>=1")), "Failed to check normal version");
    assertTrue(pyPackage.matches(createRequirement("somePackage>=1.2.3.4")), "Failed to check normal version");

    assertFalse(pyPackage.matches(createRequirement("somePackage>=1.2.3.4.5")), "Failed to check normal version");
    assertFalse(pyPackage.matches(createRequirement("somePackage>=2")), "Failed to check normal version");
    assertFalse(pyPackage.matches(createRequirement("somePackage>=2.2")), "Failed to check normal version");
    assertFalse(pyPackage.matches(createRequirement("somePackage>=1.9.1")), "Failed to check normal version");
    assertFalse(pyPackage.matches(createRequirement("somePackage>=1.2.3.5")), "Failed to check normal version");
    assertFalse(pyPackage.matches(createRequirement("PackageFoo>=1.2.3.4")), "Failed to check normal version");
  }

  @Test
  public void testIsAtLeastVersionBeta() {
    final PyPackage pyPackage = new PyPackage("somePackage", "0.5a3");
    assertTrue(pyPackage.matches(createRequirement("somePackage>=0.4")), "Failed to check alpha version");
    assertTrue(pyPackage.matches(createRequirement("somePackage<=0.5")), "Failed to check alpha version");
    assertTrue(pyPackage.matches(createRequirement("somePackage>=0.5a")), "Failed to check alpha version");

    assertFalse(pyPackage.matches(createRequirement("somePackage>=0.6")), "Failed to check alpha version");
    assertFalse(pyPackage.matches(createRequirement("somePackage>=0.5.1")), "Failed to check alpha version");
    assertFalse(pyPackage.matches(createRequirement("somePackage>=1")), "Failed to check alpha version");
  }

  @NotNull
  private static PyRequirement createRequirement(@NotNull String options) {
    final PyRequirement requirement = PyRequirementParser.fromLine(options);
    assertNotNull(requirement);
    return requirement;
  }
}
