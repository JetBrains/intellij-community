// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.plugins.gradle.service.project.GradleAutoImportAware;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.nio.file.Path;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.gradle.testFramework.importing.GradleImportingTestFixture.assertContain;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleAutoImportAwareTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleAutoImportAwareTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
  }

  @Test
  public void testCompilerOutputNotWatched() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/my/pack/gradle/A.java");
    final VirtualFile file = importing.createProjectSubFile("buildScripts/myScript.gradle");
    importing.importProjectUsingSingeModulePerGradleProject("apply plugin: 'java'");

    importing.assertModules("project");

    final GradleAutoImportAware gradleAutoImportAware = new GradleAutoImportAware();

    final Module module = ModuleManager.getInstance(importing.getProject()).getModules()[0];
    final CompilerModuleExtension compilerModuleExtension = CompilerModuleExtension.getInstance(module);
    final String compilerOutputDir = VfsUtilCore.urlToPath(compilerModuleExtension.getCompilerOutputUrl() + "/my/pack/gradle");
    final String testDataOutputDir = VfsUtilCore.urlToPath(compilerModuleExtension.getCompilerOutputUrlForTests() + "/testData.gradle");

    assertNull(gradleAutoImportAware.getAffectedExternalProjectPath(compilerOutputDir, importing.getProject()));
    assertNull(gradleAutoImportAware.getAffectedExternalProjectPath(testDataOutputDir, importing.getProject()));

    assertNotNull(gradleAutoImportAware.getAffectedExternalProjectPath(file.getPath(), importing.getProject()));
  }

  @Test
  @TargetVersions("7.0.0+")
  public void testLibsVersionTomlIsWatched() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("gradle/libs.versions.toml", """
      [libraries]
      jb-annotations = { module = "org.jetbrains:annotations", version = "16.0.2" }
      """);

    if (GradleVersionUtil.isGradleOlderOrSameAs(importing.getCurrentGradleBaseVersion(), "7.0.2")) {
      importing.createSettingsFile("enableFeaturePreview('VERSION_CATALOGS')");
    }

    importing.importProject();

    final GradleAutoImportAware gradleAutoImportAware = new GradleAutoImportAware();
    assertContain(gradleAutoImportAware.getAffectedExternalProjectFilePaths(importing.getProjectPath(), importing.getProject()),
                  Path.of(importing.getProjectPath(), "gradle", "libs.versions.toml"));
  }

  @Test
  @TargetVersions("7.0.2+")
  public void testCustomVersionCatalogTomlIsWatched() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    var settingsFile = new StringBuilder();

    if (GradleVersionUtil.isGradleOlderOrSameAs(importing.getCurrentGradleBaseVersion(), "7.0.2")) {
      settingsFile.append("enableFeaturePreview('VERSION_CATALOGS')\n\n");
    }

    importing.createSettingsFile(settingsFile.append("""
                         dependencyResolutionManagement {
                             versionCatalogs {
                                 create("libs2") {
                                     from(files("gradle/custom.versions.toml"))
                                 }
                             }
                         }
                         """).toString());

    importing.createProjectSubFile("gradle/custom.versions.toml", """
      [libraries]
      jb-annotations = { module = "org.jetbrains:annotations", version = "16.0.2" }
      """);

    importing.importProject();

    final GradleAutoImportAware gradleAutoImportAware = new GradleAutoImportAware();
    assertContain(gradleAutoImportAware.getAffectedExternalProjectFilePaths(importing.getProjectPath(), importing.getProject()),
                  Path.of(importing.getProjectPath(), "gradle", "custom.versions.toml"));
  }

  @Test
  @TargetVersions("8.8+")
  public void testDaemonJvmCriteriaIsWatched() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("gradle/gradle-daemon-jvm.properties", """
      toolchainVersion=17
      """);

    importing.importProject();

    final GradleAutoImportAware gradleAutoImportAware = new GradleAutoImportAware();
    assertContain(gradleAutoImportAware.getAffectedExternalProjectFilePaths(importing.getProjectPath(), importing.getProject()),
                  Path.of(importing.getProjectPath(), "gradle", "gradle-daemon-jvm.properties"));
  }
}
