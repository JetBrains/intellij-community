// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.tooling.builder;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.toolingExtension.impl.model.buildScriptClasspathModel.GradleBuildScriptClasspathModelProvider;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.gradle.tooling.model.DomainObjectSet;
import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaProject;
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilder;
import org.jetbrains.plugins.gradle.frameworkSupport.settingsScript.GradleSettingScriptBuilder;
import org.jetbrains.plugins.gradle.model.GradleBuildScriptClasspathModel;
import org.jetbrains.plugins.gradle.service.modelAction.GradleIdeaModelHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.File;

import static org.jetbrains.plugins.gradle.tooling.builder.GradleModelBuilderFixtures.gradleModelBuilderFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleBuildScriptClasspathModelBuilderTest {

  private final TestFixture<GradleModelBuilderTestFixture> modelBuilderFixture;

  public GradleBuildScriptClasspathModelBuilderTest(String gradleVersion) {
    modelBuilderFixture = gradleModelBuilderFixture(gradleVersion);
  }

  @Test
  public void testModelBuildScriptClasspathBuilder() {
    GradleModelBuilderTestFixture modelBuilder = modelBuilderFixture.get();
    modelBuilder.createProjectFile("settings.gradle", GradleSettingScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .include("moduleWithoutAdditionalClasspath")
      .include("moduleWithAdditionalClasspath")
      .include("baseModule")
      .include("baseModule:moduleWithInheritedClasspath")
      .generate()
    );
    modelBuilder.createProjectFile("build.gradle", GradleBuildScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .withBuildScriptMavenCentral()
      .addBuildScriptClasspath("junit:junit:4.11")
      .addPostfix("""
          allprojects {
            configurations.all {
              // check for configuration which is not in unresolved state - https://youtrack.jetbrains.com/issue/IDEA-124839
              exclude group: 'some-group'
              // check for the usage of custom resolutionStrategy - https://youtrack.jetbrains.com/issue/IDEA-125592
              resolutionStrategy.eachDependency { DependencyResolveDetails details ->
                println details.target
              }
            }
          }"""
      )
      .generate()
    );
    modelBuilder.createProjectFile("moduleWithoutAdditionalClasspath/build.gradle", "");
    modelBuilder.createProjectFile("baseModule/moduleWithInheritedClasspath/build.gradle", "");
    modelBuilder.createProjectFile("moduleWithAdditionalClasspath/build.gradle", """
                        buildscript {
                          dependencies {
                            classpath files("lib/someDep.jar")
                          }
                        }""");
    modelBuilder.createProjectFile("baseModule/build.gradle", """
                        buildscript {
                          dependencies {
                            classpath files("lib/inheritedDep.jar")
                          }
                        }""");

    GradleIdeaModelHolder models = modelBuilder.runBuildAction(new GradleBuildScriptClasspathModelProvider());

    DomainObjectSet<? extends IdeaModule> ideaModules = models.getRootModel(IdeaProject.class).getModules();
    assertEquals(5, ideaModules.size());

    for (IdeaModule module : ideaModules) {
      GradleBuildScriptClasspathModel classpathModel = models.getProjectModel(module, GradleBuildScriptClasspathModel.class);
      assertNotNull(classpathModel, "Null build classpath for module: " + module.getName());

      if (module.getName().equals("moduleWithAdditionalClasspath")) {
        assertEquals(3, classpathModel.getClasspath().size(), "Wrong build classpath for module: " + module.getName());
        assertEquals("junit-4.11.jar",
                     new File(classpathModel.getClasspath().get(0).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
        assertEquals("hamcrest-core-1.3.jar",
                     new File(classpathModel.getClasspath().get(1).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
        assertEquals("someDep.jar",
                     new File(classpathModel.getClasspath().get(2).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
      }
      else if (module.getName().equals("baseModule") ||
               module.getName().equals("moduleWithInheritedClasspath")) {
        assertEquals(3, classpathModel.getClasspath().size(), "Wrong build classpath for module: " + module.getName());
        assertEquals("junit-4.11.jar",
                     new File(classpathModel.getClasspath().get(0).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
        assertEquals("hamcrest-core-1.3.jar",
                     new File(classpathModel.getClasspath().get(1).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
        assertEquals("inheritedDep.jar",
                     new File(classpathModel.getClasspath().get(2).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
      }
      else if (module.getName().equals("moduleWithoutAdditionalClasspath") ||
               module.getName().equals("testModelBuildScriptClasspathBuilder")) {
        assertEquals(2, classpathModel.getClasspath().size(), "Wrong build classpath for module: " + module.getName());
        assertEquals("junit-4.11.jar",
                     new File(classpathModel.getClasspath().get(0).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
        assertEquals("hamcrest-core-1.3.jar",
                     new File(classpathModel.getClasspath().get(1).getClasses().iterator().next()).getName(), "Wrong build classpath for module: " + module.getName());
      }
      else {
        fail("Unexpected module found: " + module.getName());
      }
    }
  }
}
