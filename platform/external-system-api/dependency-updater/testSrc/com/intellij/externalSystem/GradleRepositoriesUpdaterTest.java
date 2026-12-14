package com.intellij.externalSystem;

import com.intellij.buildsystem.model.unified.UnifiedDependencyRepository;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;

import static com.intellij.externalSystem.GradleDependencyUpdaterFixtures.gradleDependencyUpdaterFixture;
import static com.intellij.externalSystem.GradleDependencyUpdaterFixtures.isGradleDependencyUpdaterLanguageSupported;
import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
@ParameterizedClass(name = "{2}", quoteTextArguments = false)
@MethodSource("com.intellij.externalSystem.GradleDependencyUpdaterFixtures#gradleDependencyUpdaterArguments")
public class GradleRepositoriesUpdaterTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleDependencyUpdaterTestFixture> updaterFixture;

  public GradleRepositoriesUpdaterTest(String gradleVersion, String testDataExtension, String languageName) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> {
      options.setBeforeSetUp(() -> assumeTrue(isGradleDependencyUpdaterLanguageSupported(languageName)));
    });
    updaterFixture = gradleDependencyUpdaterFixture(importingFixture, testDataExtension);
  }

  @Disabled("AT-3959")
  @Test
  public void testAddRepository() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();
    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().addRepository(importing.getModule("project"), new UnifiedDependencyRepository("myId", "myName", "https://example.com"));
    updater.assertScriptChanged();
  }

  @Test
  public void testDoNotAddRepositoryIfExists() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();
    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService().addRepository(importing.getModule("project"), new UnifiedDependencyRepository("myId", "myName", "https://example.com"));
    updater.assertScriptNotChanged();
  }

  @Disabled("AT-3959")
  @Test
  public void testAddCentralRepositoryAsMethodCall() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleDependencyUpdaterTestFixture updater = updaterFixture.get();
    updater.importProjectFromTemplate();
    assertTrue(updater.getModifierService().supports(importing.getModule("project")));
    updater.getModifierService()
      .addRepository(importing.getModule("project"), new UnifiedDependencyRepository("central", "central", "https://repo1.maven.org/maven2"));
    updater.assertScriptChanged();
  }
}
