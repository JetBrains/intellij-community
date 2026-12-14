package com.intellij.externalSystem;

import com.intellij.buildsystem.model.DeclaredDependency;
import com.intellij.buildsystem.model.unified.UnifiedCoordinates;
import com.intellij.buildsystem.model.unified.UnifiedDependency;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.List;

import static com.intellij.externalSystem.GradleDependencyUpdaterFixtures.gradleDependencyUpdaterFixture;
import static com.intellij.externalSystem.GradleDependencyUpdaterFixtures.isGradleDependencyUpdaterLanguageSupported;
import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
@ParameterizedClass(name = "{2}", quoteTextArguments = false)
@MethodSource("com.intellij.externalSystem.GradleDependencyUpdaterFixtures#gradleDependencyUpdaterArguments")
public class GradleDependencyUpdaterTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleDependencyUpdaterTestFixture> updaterFixture;

  public GradleDependencyUpdaterTest(String gradleVersion, String testDataExtension, String languageName) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> {
      options.setBeforeSetUp(() -> assumeTrue(isGradleDependencyUpdaterLanguageSupported(languageName)));
    });
    updaterFixture = gradleDependencyUpdaterFixture(importingFixture, testDataExtension);
  }

  @Test
  public void testGetDependencies() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();
    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    List<DeclaredDependency> dependencies = updater.getModifierService().declaredDependencies(importing.getModule("project"));
    UnifiedCoordinates artifact = new UnifiedCoordinates("group", "artifact", "1.0");
    UnifiedCoordinates another = new UnifiedCoordinates("another", "artifact", "1.0");
    UnifiedCoordinates shortNotation = new UnifiedCoordinates("shortGroup", "shortArtifact", "1.0");

    assertEquals(artifact, dependencies.get(0).getCoordinates());
    assertEquals(another, dependencies.get(1).getCoordinates());
    assertEquals(shortNotation, dependencies.get(2).getCoordinates());

    assertTrue(dependencies.get(0).getPsiElement().textMatches("group: 'group', name: 'artifact', version: '1.0'"));
    assertTrue(dependencies.get(1).getPsiElement().textMatches("group: 'another', name: 'artifact', version: '1.0'"));
    assertTrue(dependencies.get(2).getPsiElement().textMatches("'shortGroup:shortArtifact:1.0'"));
  }

  @Disabled("AT-3959")
  @Test
  public void testAddDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();
    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().addDependency(importing.getModule("project"),
                                    new UnifiedDependency("group", "artifact", "1.0", "implementation"));

    importing.importProject();
    updater.assertScriptChanged();
    importing.assertModuleLibDep("project.main", "Gradle: group:artifact:1.0");
  }

  @Test
  public void testUpdateDependencyShortNotation() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();

    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().updateDependency(importing.getModule("project"),
                             new UnifiedDependency("group", "artifact", "1.0", "implementation"),
                             new UnifiedDependency("group", "artifact", "2.0", "implementation"));

    importing.importProject();
    updater.assertScriptChanged();
    importing.assertModuleLibDeps("project.main", "Gradle: group:artifact:2.0", "Gradle: another:artifact:1.0");
  }

  @Test
  public void testUpdateDependencyLongNotation() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();

    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().updateDependency(importing.getModule("project"),
                             new UnifiedDependency("group", "artifact", "1.0", "implementation"),
                             new UnifiedDependency("group", "artifact", "2.0", "implementation"));

    importing.importProject();
    updater.assertScriptChanged();
    importing.assertModuleLibDeps("project.main", "Gradle: group:artifact:2.0", "Gradle: another:artifact:1.0");
  }

  @Test
  public void testRemoveDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();

    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().removeDependency(importing.getModule("project"),
                             new UnifiedDependency("group", "artifact", "1.0", "implementation"));

    importing.importProject();
    updater.assertScriptChanged();
    importing.assertModuleLibDeps("project.main", "Gradle: another:artifact:1.0");
  }

  @Test
  public void testUpdateDependencyWithVariableLongNotation() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();

    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().updateDependency(importing.getModule("project"),
                             new UnifiedDependency("group", "artifact", "1.0", "implementation"),
                             new UnifiedDependency("group", "artifact", "2.0", "implementation"));

    importing.importProject();
    updater.assertScriptChanged();
  }

  @Test
  public void testUpdateDependencyWithExtVariableLongNotation() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();

    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().updateDependency(importing.getModule("project"),
                             new UnifiedDependency("group", "artifact", "1.0", "implementation"),
                             new UnifiedDependency("group", "artifact", "2.0", "implementation"));

    importing.importProject();
    updater.assertScriptChanged();
  }
}
