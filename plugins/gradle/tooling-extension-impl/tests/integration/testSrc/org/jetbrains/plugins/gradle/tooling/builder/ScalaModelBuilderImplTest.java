// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.tooling.builder;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.gradle.tooling.model.DomainObjectSet;
import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaProject;
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilder;
import org.jetbrains.plugins.gradle.model.scala.ScalaCompileOptions;
import org.jetbrains.plugins.gradle.model.scala.ScalaModel;
import org.jetbrains.plugins.gradle.service.modelAction.GradleIdeaModelHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.File;
import java.util.Set;

import static org.jetbrains.plugins.gradle.tooling.builder.GradleModelBuilderFixtures.gradleModelBuilderFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class ScalaModelBuilderImplTest {

  private final TestFixture<GradleModelBuilderTestFixture> modelBuilderFixture;

  public ScalaModelBuilderImplTest(String gradleVersion) {
    modelBuilderFixture = gradleModelBuilderFixture(gradleVersion);
  }

  @Test
  public void testScalaModel() {
    GradleModelBuilderTestFixture modelBuilder = modelBuilderFixture.get();
    modelBuilder.createProjectFile("build.gradle", GradleBuildScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .applyPlugin("scala")
      .withMavenCentral()
      .addImplementationDependency("org.scala-lang:scala-library:2.11.0")
      .addPostfix(
        "Closure compilerPlugins = {\n" +
        "  String parjar = \"opt\"\n" +
        "  scalaCompileOptions.additionalParameters = [\n" +
        "    \"-opt:$parjar\"\n" +
        "  ]\n" +
        "}\n" +
        "compileScala compilerPlugins\n" +
        "compileTestScala compilerPlugins"
      )
      .generate()
    );

    GradleIdeaModelHolder models = modelBuilder.runBuildAction(ScalaModel.class);

    DomainObjectSet<? extends IdeaModule> ideaModules = models.getRootModel(IdeaProject.class).getModules();
    assertEquals(1, ideaModules.size());
    IdeaModule ideaModule = ideaModules.iterator().next();

    ScalaModel scalaModel = models.getProjectModel(ideaModule, ScalaModel.class);
    ScalaCompileOptions scalaCompileOptions = scalaModel.getScalaCompileOptions();
    assertNotNull(scalaCompileOptions);
    assertEquals(1, scalaCompileOptions.getAdditionalParameters().size());
    assertEquals("-opt:opt", scalaCompileOptions.getAdditionalParameters().iterator().next());
  }

  @Test
  @TargetVersions("6.4+")
  public void testScalaModelWithScalaCompilerPlugins() {
    GradleModelBuilderTestFixture modelBuilder = modelBuilderFixture.get();
    modelBuilder.createProjectFile("build.gradle", GradleBuildScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .applyPlugin("scala")
      .withMavenCentral()
      .addImplementationDependency("org.scala-lang:scala-library:2.13.14")
      .addDependency("scalaCompilerPlugins", "com.olegpy:better-monadic-for_2.13:0.3.1")
      .generate()
    );

    GradleIdeaModelHolder models = modelBuilder.runBuildAction(ScalaModel.class);

    DomainObjectSet<? extends IdeaModule> ideaModules = models.getRootModel(IdeaProject.class).getModules();
    assertEquals(1, ideaModules.size());
    IdeaModule ideaModule = ideaModules.iterator().next();

    ScalaModel scalaModel = models.getProjectModel(ideaModule, ScalaModel.class);
    Set<File> scalaCompilerPlugins = scalaModel.getScalaCompilerPlugins();
    assertNotNull(scalaCompilerPlugins);
    assertEquals(1, scalaCompilerPlugins.size());
    String compilerPluginPath = scalaCompilerPlugins.iterator().next().getPath();
    assertTrue(compilerPluginPath.endsWith("better-monadic-for_2.13-0.3.1.jar"));
  }
}
