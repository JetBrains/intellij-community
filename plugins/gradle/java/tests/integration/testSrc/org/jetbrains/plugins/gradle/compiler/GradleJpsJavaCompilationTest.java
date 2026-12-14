// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.compiler;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.IOException;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.jetbrains.plugins.gradle.compiler.GradleCompilingFixtures.gradleCompilingFixture;

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleJpsJavaCompilationTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  // JPS builds the project. The class uses no helper of the compiling fixture, only its setup.
  @SuppressWarnings({"unused", "FieldCanBeLocal"})
  private final TestFixture<GradleCompilingTestFixture> compilingFixture;

  public GradleJpsJavaCompilationTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> options.setUseDirectoryBasedStorageFormat(true));
    compilingFixture = gradleCompilingFixture(importingFixture, GradleCompilingMode.JPS);
  }

  @Test
  public void testCustomSourceSetDependencies() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    ExternalProjectsManagerImpl.getInstance(importing.getProject()).setStoreExternally(true);
    importing.createProjectSubFile("src/intTest/java/DepTest.java", "class DepTest extends CommonTest {}");
    importing.createProjectSubFile("src/test/java/CommonTest.java", "public class CommonTest {}");
    importing.importProject("""
                    apply plugin: 'java'
                    sourceSets {
                      intTest {
                         compileClasspath += main.output + test.output  }
                    }""");
    importing.compileModules("project.main", "project.test", "project.intTest");
  }

  @Test
  public void testDifferentTargetCompatibilityForProjectAndModules() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    ExternalProjectsManagerImpl.getInstance(importing.getProject()).setStoreExternally(true);
    importing.createProjectSubFile(
      "src/main/java/Main.java",
      """
        public class Main {
            public static void main(String[] args) {
                run(() -> System.out.println("Hello Home!"));
            }

            public static void run(Runnable runnable) {
                runnable.run();
            }
        }
        """);
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .sourceCompatibility("7")
        .targetCompatibility("7")
        .withPrefix(it -> {
          it.call("compileJava", it1 -> {
            it1.assign("sourceCompatibility", "8");
            it1.assign("targetCompatibility", "8");
          });
        })
        .generate()
    );
    importing.compileModules("project.main");
  }
}
