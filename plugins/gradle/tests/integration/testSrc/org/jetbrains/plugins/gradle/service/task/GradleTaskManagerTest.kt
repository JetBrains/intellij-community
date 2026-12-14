// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.task

import com.intellij.execution.process.ProcessOutputType
import com.intellij.gradle.testFramework.importing.requireJdkHome
import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.gradle.testFramework.util.createBuildFile
import com.intellij.gradle.testFramework.util.getOldestSupportedGradleVersion
import com.intellij.gradle.testFramework.util.getOldestSupportedGradleVersions
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.gradle.tooling.LongRunningOperation
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilder
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionContext
import org.jetbrains.plugins.gradle.service.project.GradleExecutionHelperExtension
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.GradleUtil
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference

@TestApplication
class GradleTaskManagerTest {

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myProject: Project get() = projectFixture.get()
  private lateinit var tm: GradleTaskManager
  private lateinit var taskId: ExternalSystemTaskId
  private lateinit var gradleExecSettings: GradleExecutionSettings

  @BeforeEach
  fun setUp() {
    tm = GradleTaskManager()
    taskId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID,
                                             ExternalSystemTaskType.EXECUTE_TASK,
                                             myProject)
    gradleExecSettings = GradleExecutionSettings()
    gradleExecSettings.distributionType = DistributionType.WRAPPED
  }

  @Test
  fun `test task manager uses wrapper task when configured`() {
    val oldestGradleVersion = getOldestSupportedGradleVersion()
    val output = runHelpTask(oldestGradleVersion)
    assertTrue(
      output.anyLineContains("Welcome to Gradle ${oldestGradleVersion.version}"),
      "Gradle ${oldestGradleVersion.version} should be started"
    )
  }

  @Test
  fun `test task manager calls Operation Helper Extension`(@TestDisposable testRootDisposable: Disposable) {
    val executedSettingsConfiguration = AtomicReference(false)
    val executedOperationConfiguration = AtomicReference(false)
    val extension = object : GradleExecutionHelperExtension {
      override fun configureSettings(settings: GradleExecutionSettings, context: GradleExecutionContext) {
        executedSettingsConfiguration.set(true)
      }
      override fun configureOperation(operation: LongRunningOperation, context: GradleExecutionContext) {
        executedOperationConfiguration.set(true)
      }
    }
    ExtensionTestUtil.maskExtensions(GradleExecutionHelperExtension.EP_NAME, listOf(extension), testRootDisposable, false)
    runHelpTask()
    assertTrue(executedSettingsConfiguration.get(), "Gradle execution settings configurator should be executed")
    assertTrue(executedOperationConfiguration.get(), "Gradle execution operation configurator should be executed")
  }

  @Test
  fun `test gradle-version-specific init scripts executed`() {
    val [previousVersion, oldestVersion] = getOldestSupportedGradleVersions(2)
    val oldMessage = "this should be executed for gradle ${previousVersion.version}"
    val oldVer = PredefinedVersionSpecificInitScript("""println('$oldMessage')""") { v ->
      v == previousVersion
    }
    val intervalMessage = "this should be executed for gradle after ${previousVersion.version} up to ${oldestVersion.version}"
    val intervalVer = PredefinedVersionSpecificInitScript("println('$intervalMessage')") { v ->
      v > previousVersion && v <= oldestVersion
    }
    val newerVerMessage = "this should be executed for gradle ${oldestVersion.version} and newer"
    val newerVer = LazyVersionSpecificInitScript({ "println('$newerVerMessage')" }) { v -> v >= oldestVersion }
    val never = LazyVersionSpecificInitScript({ throw IllegalStateException("Should never be invoked") }) { _ -> false }

    val initScripts = listOf(oldVer, intervalVer, newerVer, never)
    gradleExecSettings.putUserData(GradleTaskManager.VERSION_SPECIFIC_SCRIPTS_KEY, initScripts)

    val output = runHelpTask(oldestVersion)

    assertFalse(output.anyLineContains(oldMessage))
    assertTrue(output.anyLineContains(intervalMessage))
    assertTrue(output.anyLineContains(newerVerMessage))
  }

  @Test
  fun `test task manager uses wrapper task when wrapper already exists`() {
    val [wrapperVersion, executedVersion] = getOldestSupportedGradleVersions(2)
    runWriteActionAndWait {
      val baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(myProject)
      val wrapperProps = baseDir
        .createChildDirectory(this, "gradle")
        .createChildDirectory(this, "wrapper")
        .createChildData(this, "gradle-wrapper.properties")

      VfsUtil.saveText(wrapperProps, """
        distributionBase=GRADLE_USER_HOME
        distributionPath=wrapper/dists
        distributionUrl=${GradleUtil.getWrapperDistributionUri(wrapperVersion)}
        zipStoreBase=GRADLE_USER_HOME
        zipStorePath=wrapper/dists
      """.trimIndent())
    }

    val output = runHelpTask(executedVersion)

    assertTrue(output.anyLineContains("Welcome to Gradle ${executedVersion.version}"),
               "Gradle ${executedVersion.version} should execute 'help' task")
    assertFalse(output.anyLineContains("Welcome to Gradle ${wrapperVersion.version}"),
                "Gradle ${wrapperVersion.version} should not execute 'help' task")
  }

  private fun runHelpTask(gradleVersion: GradleVersion = getOldestSupportedGradleVersion()): TaskExecutionOutput {
    createBuildFile(gradleVersion) {
      withPrefix {
        call("wrapper") {
          assign("gradleVersion", gradleVersion.version)
          assign("distributionUrl" , GradleUtil.getWrapperDistributionUri(gradleVersion).toString())
        }
      }
    }

    gradleExecSettings.javaHome = requireJdkHome(myProject, myProject.getEelDescriptor(), gradleVersion, JavaVersionRestriction.NO)

    val settings = GradleExecutionSettings(gradleExecSettings).apply {
      tasks = listOf("help")
    }

    val listener = TaskExecutionOutput()
    tm.executeTasks(myProject.basePath!!, taskId, settings, listener)
    return listener
  }

  private fun createBuildFile(gradleVersion: GradleVersion, configure: GradleBuildScriptBuilder<*>.() -> Unit) {
    runWriteActionAndWait {
      val projectRoot = PlatformTestUtil.getOrCreateProjectBaseDir(myProject)
      projectRoot.createBuildFile(gradleVersion, configure = configure)
    }
  }
}

class TaskExecutionOutput : ExternalSystemTaskNotificationListener {
  private val storage = mutableListOf<String>()
  override fun onTaskOutput(id: ExternalSystemTaskId, text: String, processOutputType: ProcessOutputType) {
    storage.add(text)
  }

  fun anyLineContains(something: String): Boolean = storage.any { it.contains(something) }
}
