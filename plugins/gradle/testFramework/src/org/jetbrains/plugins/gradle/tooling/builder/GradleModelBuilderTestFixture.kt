// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleModelBuilderFixtures")

package org.jetbrains.plugins.gradle.tooling.builder

import com.intellij.concurrency.IdeaForkJoinWorkerThreadFactory
import com.intellij.gradle.testFramework.GradleImportingTestVersions
import com.intellij.gradle.testFramework.annotations.TargetJavaVersion
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.jvm.GradleJvmResolver
import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelFetchAction
import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelHolderState
import com.intellij.gradle.toolingExtension.modelProvider.GradleClassBuildModelProvider
import com.intellij.gradle.toolingExtension.modelProvider.GradleClassProjectModelProvider
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.containers.orNull
import com.intellij.util.lang.JavaVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.internal.consumer.DefaultGradleConnector
import org.gradle.tooling.model.idea.IdeaProject
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider
import org.jetbrains.plugins.gradle.service.execution.createMainInitScript
import org.jetbrains.plugins.gradle.service.execution.createTargetPathMapperInitScript
import org.jetbrains.plugins.gradle.service.execution.SystemPropertiesAdjuster
import org.jetbrains.plugins.gradle.service.modelAction.GradleIdeaModelHolder
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings
import org.jetbrains.plugins.gradle.util.GradleUtil
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Creates the JUnit 6 form of the JUnit 4 [AbstractModelBuilderTest].
 *
 * Each test gets a new project directory `<temp>/gradleTests/<test method name>`, so the name of the Gradle root project is the test method name.
 * The setup aborts a test when its Gradle version does not match the [TargetVersions] of the test method.
 * The Gradle JDK follows the [TargetJavaVersion] of the test method.
 * The teardown deletes the project directory.
 *
 * Use it as an instance field of a `@TestApplication` `@ParameterizedClass`:
 * ```
 * @TestApplication
 * @ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
 * @GradleImportingVersionsSource
 * class MyModelBuilderTest(gradleVersion: String) {
 *   private val modelBuilder by gradleModelBuilderFixture(gradleVersion)
 * }
 * ```
 */
@TestOnly
fun gradleModelBuilderFixture(gradleVersion: String): TestFixture<GradleModelBuilderTestFixture> =
  testFixture("gradleModelBuilderFixture($gradleVersion)") { context ->
    val fixture = GradleModelBuilderTestFixture(GradleVersion.version(gradleVersion), context.extensionContext.testMethod.orNull())
    withContext(Dispatchers.IO) {
      fixture.setUp()
    }
    initialized(fixture) {
      withContext(Dispatchers.IO) {
        fixture.tearDown()
      }
    }
  }

/**
 * Runs a Gradle model fetch action on a project directory, as the JUnit 4 [AbstractModelBuilderTest] did.
 * Create it with [gradleModelBuilderFixture].
 */
@TestOnly
class GradleModelBuilderTestFixture internal constructor(
  val gradleVersion: GradleVersion,
  private val testMethod: Method?,
) {

  private var testDirOrNull: File? = null
  private var gradleJvmHomePath: String? = null

  /** The project directory `<temp>/gradleTests/<test method name>`. */
  val testDir: File get() = testDirOrNull!!

  internal fun setUp() {
    val targetVersions = testMethod?.getAnnotation(TargetVersions::class.java)
    Assumptions.assumeTrue(GradleImportingTestVersions.isTargetVersion(gradleVersion.version, targetVersions)) {
      "Expected: ${GradleImportingTestVersions.describeTargetVersions(targetVersions)} but: was \"${gradleVersion.version}\""
    }

    // fix exception of FJP at org.gradle.process.internal.ExecHandleRunner.run => ... => net.rubygrapefruit.platform.internal.DefaultProcessLauncher.start => java.lang.ProcessBuilder.start => java.lang.ProcessHandleImpl.completion
    IdeaForkJoinWorkerThreadFactory.setupForkJoinCommonPool(true)

    gradleJvmHomePath = GradleJvmResolver.resolveGradleJvmHomePath(gradleVersion, javaVersionRestriction())
    val testDir = File(getTempDir(), testMethod?.name ?: "")
    FileUtil.delete(testDir)
    FileUtil.ensureExists(testDir)
    testDirOrNull = testDir
  }

  internal fun tearDown() {
    testDirOrNull?.let { FileUtil.delete(it) }
  }

  private fun javaVersionRestriction(): JavaVersionRestriction {
    val targetJavaVersion = testMethod?.getAnnotation(TargetJavaVersion::class.java)
    return if (targetJavaVersion != null) JavaVersionRestriction.javaRestrictionOf(targetJavaVersion.value) else JavaVersionRestriction.DEFAULT
  }

  /** Writes [content] to the file at [relativePath] in [testDir]. */
  fun createProjectFile(relativePath: String, content: String) {
    FileUtil.writeToFile(testDir.toPath().resolve(relativePath).toFile(), content)
  }

  /** Runs the model fetch action for the project models [projectModels] and the [IdeaProject] build model. */
  fun runBuildAction(vararg projectModels: Class<*>): GradleIdeaModelHolder =
    runBuildAction(GradleClassProjectModelProvider.createAll(*projectModels))

  /** Runs the model fetch action for the model providers [modelProviders] and the [IdeaProject] build model. */
  fun runBuildAction(vararg modelProviders: ProjectImportModelProvider): GradleIdeaModelHolder =
    runBuildAction(modelProviders.asList())

  private fun runBuildAction(modelProviders: List<ProjectImportModelProvider>): GradleIdeaModelHolder {
    val buildAction = GradleModelFetchAction(gradleVersion)
      .addProjectImportModelProviders(GradleClassBuildModelProvider.createAll(IdeaProject::class.java))
      .addProjectImportModelProviders(modelProviders)

    val executionSettings = GradleExecutionSettings()
    executionSettings.addInitScript(createTargetPathMapperInitScript())
    executionSettings.addInitScript(gradleVersion, createMainInitScript(false, emptySet()))
    executionSettings.withVmOptions(getDefaultGradleVmOptions())

    val connector = GradleConnector.newConnector()
      .useDistribution(GradleUtil.getWrapperDistributionUri(gradleVersion))
      .forProjectDirectory(testDir)
    (connector as DefaultGradleConnector).daemonMaxIdleTime(getDaemonMaxIdleTimeSeconds(), TimeUnit.SECONDS)

    connector.connect().use { connection ->
      val models = GradleIdeaModelHolder()
      val state = SystemPropertiesAdjuster.executeAdjusted<GradleModelHolderState>(testDir.absolutePath) {
        val result = connection.action(buildAction)
          .setStandardError(System.err)
          .setStandardOutput(System.out)
          .setJavaHome(File(gradleJvmHomePath!!))
          .withArguments(executionSettings.arguments)
          .withSystemProperties(emptyMap())
          .setJvmArguments(executionSettings.jvmArguments)
          .run()
        assertNotNull(result)
        result
      }
      models.addState(state)
      return models
    }
  }

  private fun getDefaultGradleVmOptions(): List<String> = listOf(
    "-Xmx128m",
    "-Dorg.gradle.warning.mode=fail",
    if (isJava17UsedToRunGradle()) "-XX:MaxMetaspaceSize=256m" else "-XX:MaxPermSize=64m",
  )

  private fun isJava17UsedToRunGradle(): Boolean {
    val daemonJavaVersion = JavaSdk.getInstance().getVersionString(gradleJvmHomePath!!)
    val javaVersion = JavaVersion.tryParse(daemonJavaVersion)
    return javaVersion!!.isAtLeast(17)
  }

  private companion object {
    private var tempDir: File? = null

    @Synchronized
    private fun getTempDir(): File {
      return tempDir ?: File(FileUtil.getTempDirectory(), "gradleTests").also {
        FileUtil.delete(it)
        FileUtil.ensureExists(it)
        tempDir = it
      }
    }

    private fun getDaemonMaxIdleTimeSeconds(): Int = System.getProperty("gradleDaemonMaxIdleTime", "5").toIntOrNull() ?: 5
  }
}
