// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.use
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.importing.syncAction.TestProjectResolverExtension
import org.jetbrains.plugins.gradle.importing.syncAction.gradleProjectResolverFixture
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Path
import java.util.Random
import kotlin.io.path.absolute
import kotlin.io.path.invariantSeparatorsPathString

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleActionWithImportTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val projectResolver by importingFixture.gradleProjectResolverFixture()
  private val buildView by importingFixture.gradleBuildViewFixture(GradleBuildViewKind.BUILD_VIEW_ONLY)

  @Test
  fun `test start tasks can be set by model builder and run on import`() {
    Disposer.newDisposable().use { disposable ->
      projectResolver.addProjectResolverExtension(TestProjectResolverExtension::class.java, disposable) {
        addModelProviders(TestBuildObjectModelProvider())
      }

      val testFile = Path.of(importing.projectPath, "testFile")
      assertThat(testFile).doesNotExist()

      val testFilePath = testFile.absolute().invariantSeparatorsPathString
      val randomKey = Random().nextLong().toString()

      importing.importProject("""
        import org.gradle.api.Project;
        import javax.inject.Inject;
        import org.gradle.tooling.provider.model.ToolingModelBuilder;
        import org.gradle.tooling.provider.model.ToolingModelBuilderRegistry;
        class TestPlugin implements Plugin<Project> {
          private ToolingModelBuilderRegistry registry;

          @Inject
          TestPlugin(ToolingModelBuilderRegistry registry) {
            this.registry = registry;
          }

          void apply(Project project) {
            registry.register(new TestModelBuilder());
          }

          private static class TestModelBuilder implements ToolingModelBuilder {
            boolean canBuild(String modelName) {
              return 'java.lang.Object' == modelName;
            }

          @Override
          Object buildAll(String modelName, Project project) {
              StartParameter startParameter = project.getGradle().getStartParameter();
              Set<String> tasks = new HashSet<>(startParameter.getTaskNames());
              tasks.add("importTestTask");
              startParameter.setTaskNames(tasks);
              return null;
            }
          }
        }
        apply plugin: TestPlugin
        task importTestTask {
          doLast {
            def f = new File('$testFilePath')
            f.write '$randomKey'
          }
        }
      """.trimIndent())

      assertThat(testFile)
        .exists()
        .hasContent(randomKey)

      assertBuildViewTree(buildView.syncView) {
        assertNode("finished") {
          assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
          assertNode(":importTestTask")
        }
      }
    }
  }

  @Test
  fun `test default tasks are not run on import`() {
    Disposer.newDisposable().use { disposable ->
      projectResolver.addProjectResolverExtension(TestProjectResolverExtension::class.java, disposable) {
        addModelProviders(TestBuildObjectModelProvider())
      }

      importing.importProject("""
        defaultTasks "clean", "build"
        
        import org.gradle.api.Project;
        import javax.inject.Inject;
        import org.gradle.tooling.provider.model.ToolingModelBuilder;
        import org.gradle.tooling.provider.model.ToolingModelBuilderRegistry;
        class TestPlugin implements Plugin<Project> {
          private ToolingModelBuilderRegistry registry;

          @Inject
          TestPlugin(ToolingModelBuilderRegistry registry) {
            this.registry = registry;
          }

          void apply(Project project) {
            registry.register(new TestModelBuilder());
          }

          private static class TestModelBuilder implements ToolingModelBuilder {
            boolean canBuild(String modelName) {
              return 'java.lang.Object' == modelName;
            }

          @Override
          Object buildAll(String modelName, Project project) {
              return null;
            }
          }
        }
        apply plugin: TestPlugin
      """.trimIndent())

      assertBuildViewTree(buildView.syncView) {
        assertNode("finished") {
          assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        }
      }
    }
  }
}
