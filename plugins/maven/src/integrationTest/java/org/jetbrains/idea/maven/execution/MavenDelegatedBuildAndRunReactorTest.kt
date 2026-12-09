// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.execution

import com.intellij.execution.application.ApplicationConfiguration
import com.intellij.maven.testFramework.fixtures.createModulePom
import com.intellij.maven.testFramework.fixtures.createProjectPom
import com.intellij.maven.testFramework.fixtures.createProjectSubFile
import com.intellij.maven.testFramework.fixtures.getModule
import com.intellij.maven.testFramework.fixtures.importProjectAsync
import com.intellij.maven.testFramework.fixtures.mavenImportingFixture
import com.intellij.maven.testFramework.fixtures.projectPath
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.task.ProjectTaskContext
import com.intellij.task.impl.ExecuteRunConfigurationTaskImpl
import com.intellij.task.impl.ModuleBuildTaskImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.concurrency.await
import org.jetbrains.idea.maven.execution.build.MavenProjectTaskRunner
import org.jetbrains.idea.maven.fixtures.execute
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes

/**
 * The `leaf` module of a reactor depends on the `upstream` module. The local repository is empty, so it does not contain `upstream`.
 * A delegated build and a delegated run of `leaf` must then get `upstream` from the project.
 */
@TestApplication
class MavenDelegatedBuildAndRunReactorTest {

  private val maven by mavenImportingFixture(useCleanLocalRepository = true)

  @Test
  fun `delegated build of several modules runs on the reactor`(): Unit = timeoutRunBlocking(timeout = 10.minutes) {
    createReactorProject()
    maven.importProjectAsync()

    // The dependent module is first. A build that uses only the pom of the first module cannot resolve the other module.
    val tasks = listOf("leaf", "upstream").map { ModuleBuildTaskImpl(maven.getModule(it), true, false, false) }
    val result = MavenProjectTaskRunner().run(maven.project, ProjectTaskContext(), *tasks.toTypedArray()).await()

    assertFalse(result.isAborted, "The delegated build failed")
    assertFalse(result.hasErrors(), "The delegated build has errors")
    assertTrue(maven.projectPath.resolve("upstream/target/classes/probe/Upstream.class").exists(), "The build did not compile upstream")
    assertTrue(maven.projectPath.resolve("leaf/target/classes/probe/Main.class").exists(), "The build did not compile leaf")
  }

  @Test
  fun `delegated application run resolves a sibling module from the project`(): Unit = timeoutRunBlocking(timeout = 10.minutes) {
    createReactorProject()
    maven.importProjectAsync()

    val buildResult = maven.execute(
      MavenRunnerParameters(true, maven.projectPath.toCanonicalPath(), "pom.xml", mutableListOf("compile"), emptyList()),
      maxTimeToWait = 3.minutes,
    )
    assertTrue(buildResult.stdout.contains("BUILD SUCCESS"), buildResult.stdout)

    val delegatedParameters = delegatedRunParameters()
    assertEquals(maven.projectPath.resolve("leaf").toCanonicalPath(), delegatedParameters.workingDirPath)
    assertEquals("pom.xml", delegatedParameters.pomFileName)
    assertTrue(delegatedParameters.isResolveToWorkspace)

    // Control run: with the advanced setting off, Maven looks for the sibling module in the repositories and does not find it.
    AdvancedSettings.setBoolean(RESOLVE_WORKSPACE_SETTING, false)
    val repositoryParameters = try {
      delegatedRunParameters()
    }
    finally {
      AdvancedSettings.setBoolean(RESOLVE_WORKSPACE_SETTING, true)
    }
    assertFalse(repositoryParameters.isResolveToWorkspace)
    val repositoryResult = maven.execute(repositoryParameters, maxTimeToWait = 3.minutes)
    assertTrue(repositoryResult.stdout.contains("BUILD FAILURE"), repositoryResult.stdout)
    assertTrue(repositoryResult.stdout.contains("probe:upstream"), repositoryResult.stdout)

    val delegatedResult = maven.execute(delegatedParameters, maxTimeToWait = 3.minutes)
    assertTrue(delegatedResult.stdout.contains("leaf uses $UPSTREAM_VALUE"), delegatedResult.stdout)
    assertTrue(delegatedResult.stdout.contains("BUILD SUCCESS"), delegatedResult.stdout)
  }

  /** The Maven parameters of the delegated run of `probe.Main` in the `leaf` module. */
  private suspend fun delegatedRunParameters(): MavenRunnerParameters {
    val applicationConfiguration = ApplicationConfiguration("Main", maven.project).apply {
      setModule(maven.getModule("leaf"))
      mainClassName = "probe.Main"
    }
    val executionEnvironment = withContext(Dispatchers.EDT) {
      writeIntentReadAction {
        MavenApplicationConfigurationExecutionEnvironmentProvider().createExecutionEnvironment(
          maven.project,
          ExecuteRunConfigurationTaskImpl(applicationConfiguration),
          null,
        )
      }
    }
    assertNotNull(executionEnvironment)
    return (executionEnvironment!!.runProfile as MavenRunConfiguration).runnerParameters
  }

  private fun createReactorProject() {
    maven.createProjectPom("""
      <groupId>probe</groupId>
      <artifactId>root</artifactId>
      <version>1</version>
      <packaging>pom</packaging>
      <properties>
        <maven.compiler.source>8</maven.compiler.source>
        <maven.compiler.target>8</maven.compiler.target>
      </properties>
      <modules>
        <module>upstream</module>
        <module>leaf</module>
      </modules>
    """.trimIndent())
    maven.createModulePom("upstream", """
      <parent>
        <groupId>probe</groupId>
        <artifactId>root</artifactId>
        <version>1</version>
      </parent>
      <artifactId>upstream</artifactId>
    """.trimIndent())
    maven.createModulePom("leaf", """
      <parent>
        <groupId>probe</groupId>
        <artifactId>root</artifactId>
        <version>1</version>
      </parent>
      <artifactId>leaf</artifactId>
      <dependencies>
        <dependency>
          <groupId>probe</groupId>
          <artifactId>upstream</artifactId>
          <version>1</version>
        </dependency>
      </dependencies>
    """.trimIndent())
    maven.createProjectSubFile("upstream/src/main/java/probe/Upstream.java", """
      package probe;

      public class Upstream {
        public static String value() {
          return "$UPSTREAM_VALUE";
        }
      }
    """.trimIndent())
    maven.createProjectSubFile("leaf/src/main/java/probe/Main.java", """
      package probe;

      public class Main {
        public static void main(String[] args) {
          System.out.println("leaf uses " + Upstream.value());
        }
      }
    """.trimIndent())
  }
}

private const val UPSTREAM_VALUE = "upstream-from-the-project"
private const val RESOLVE_WORKSPACE_SETTING = "maven.delegate.run.resolve.workspace"
