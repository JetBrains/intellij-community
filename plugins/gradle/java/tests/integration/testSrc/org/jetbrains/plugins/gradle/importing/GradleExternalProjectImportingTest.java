// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.plugins.gradle.model.ExternalProject;
import org.jetbrains.plugins.gradle.model.ExternalTask;
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache;
import org.jetbrains.plugins.gradle.service.resolve.GradleCommonClassNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.openapi.util.io.NioFiles.copyRecursively;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleExternalProjectImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleExternalProjectImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
  }

  @Test
  public void testDummyJarTask() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      "task myJar(type: Jar)"
    );

    importing.assertModules("project");

    ExternalProject externalProject =
      ExternalProjectDataCache.getInstance(importing.getProject()).getRootExternalProject(importing.getProjectPath());
    ExternalTask task = externalProject.getTasks().get("myJar");
    assertEquals(":myJar", task.getQName());

    assertEquals(GradleCommonClassNames.GRADLE_API_TASKS_BUNDLING_JAR, task.getType());
  }

  @Test
  public void testProjectImportUsingNonRootProjectPath() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    // reuse generated wrapper for root project
    copyRecursively(importing.getProjectPath("gradle"), importing.getProjectPath("../gradle"));

    importing.createProjectSubFile("../settings.gradle", "rootProject.name = 'root'\n" +
                                                         importing.including(importing.getProjectRoot().getParent(), "project",
                                                                             "another_project"));
    importing.createProjectSubFile("../build.gradle", "allprojects { apply plugin: 'java' }");
    importing.importProject("");

    importing.assertModules("root", "root.main", "root.test",
                            "root.project", "root.project.main", "root.project.test",
                            "root.another_project", "root.another_project.main", "root.another_project.test");

    ExternalProject externalProject =
      ExternalProjectDataCache.getInstance(importing.getProject()).getRootExternalProject(importing.getProjectPath());
    assertEquals("root", externalProject.getName());
  }
}
