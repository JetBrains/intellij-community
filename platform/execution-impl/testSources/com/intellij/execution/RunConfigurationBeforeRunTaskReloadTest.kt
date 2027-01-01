// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution

import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.impl.RunConfigurationBeforeRunProvider.RunConfigurableBeforeRunTask
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.Icon

private const val TYPE_ID = "BeforeRunTaskReloadTypeForTest"

/**
 * A change of a `*.run.xml` file reloads its run configurations as new settings.
 * A before launch task of another configuration that refers to a reloaded configuration must stay (IJPL-263024).
 */
@TestApplication
class RunConfigurationBeforeRunTaskReloadTest {
  private val projectDir = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDir, openAfterCreation = true)
  private val disposable = disposableFixture()

  @Test
  fun `a change of the target file keeps the before launch task`() {
    checkThatTargetChangeKeepsTask(resolveTaskBeforeChange = false)
  }

  /** A resolved task refers to the old settings by instance, so it must find the new settings. */
  @Test
  fun `a change of the target file keeps the resolved before launch task`() {
    checkThatTargetChangeKeepsTask(resolveTaskBeforeChange = true)
  }

  @Test
  fun `a target removed from its file removes the before launch task`() {
    val targetFile = createConfigurations()
    val runManager = RunManagerImpl.getInstanceImpl(projectFixture.get())

    changeFile(targetFile, configurationFileText("other", "1"))

    assertThat(runManager.allSettings.map { it.name }).containsExactlyInAnyOrder("caller", "other")
    assertThat(callerTasks(runManager)).isEmpty()
  }

  private fun checkThatTargetChangeKeepsTask(resolveTaskBeforeChange: Boolean) {
    val targetFile = createConfigurations()
    val runManager = RunManagerImpl.getInstanceImpl(projectFixture.get())
    val oldTarget = runManager.allSettings.single { it.name == "target" }
    if (resolveTaskBeforeChange) {
      assertThat(callerTasks(runManager).single().getSettings(runManager)).isSameAs(oldTarget)
    }
    val changedNames = mutableListOf<String>()
    projectFixture.get().messageBus.connect(disposable.get()).subscribe(RunManagerListener.TOPIC, object : RunManagerListener {
      override fun runConfigurationChanged(settings: RunnerAndConfigurationSettings, existingId: String?) {
        changedNames.add(settings.name)
      }
    })

    changeFile(targetFile, configurationFileText("target", "2"))

    val newTarget = runManager.allSettings.single { it.name == "target" }
    assertThat(newTarget).isNotSameAs(oldTarget)
    assertThat((newTarget.configuration as BeforeRunTaskReloadConfigurationForTest).value).isEqualTo("2")
    assertThat(callerTasks(runManager).single().getSettings(runManager)).isSameAs(newTarget)
    assertThat(changedNames).doesNotContain("caller")
  }

  /** Returns the file of the target configuration. */
  private fun createConfigurations(): VirtualFile {
    val type = BeforeRunTaskReloadTypeForTest()
    ConfigurationType.CONFIGURATION_TYPE_EP.point.registerExtension(type, disposable.get())
    val contentRoot = projectDir.get().newVirtualDirectory("m")
    val module = projectFixture.get().createModule("m")
    ModuleRootModificationUtil.addContentRoot(module, contentRoot)
    val targetFile = projectDir.get().newVirtualFile("m/target.run.xml", configurationFileText("target", "1").toByteArray())
    projectDir.get().newVirtualFile("m/caller.run.xml", callerFileText().toByteArray())
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())

    val runManager = RunManagerImpl.getInstanceImpl(projectFixture.get())
    assertThat(runManager.allSettings.map { it.name }).containsExactlyInAnyOrder("caller", "target")
    assertThat(callerTasks(runManager)).hasSize(1)
    return targetFile
  }

  private fun changeFile(file: VirtualFile, text: String) {
    runInEdtAndWait {
      runWriteAction { file.setBinaryContent(text.toByteArray()) }
    }
  }

  private fun callerTasks(runManager: RunManagerImpl): List<RunConfigurableBeforeRunTask> {
    val caller = runManager.allSettings.single { it.name == "caller" }
    return caller.configuration.beforeRunTasks.filterIsInstance<RunConfigurableBeforeRunTask>()
  }

  private fun configurationFileText(name: String, value: String): String = """
    <component name="ProjectRunConfigurationManager">
      <configuration name="$name" type="$TYPE_ID" factoryName="$TYPE_ID">
        <option name="value" value="$value" />
        <method v="2" />
      </configuration>
    </component>""".trimIndent()

  private fun callerFileText(): String = """
    <component name="ProjectRunConfigurationManager">
      <configuration name="caller" type="$TYPE_ID" factoryName="$TYPE_ID">
        <option name="value" value="0" />
        <method v="2">
          <option name="RunConfigurationTask" enabled="true" run_configuration_name="target" run_configuration_type="$TYPE_ID" />
        </method>
      </configuration>
    </component>""".trimIndent()
}

private class BeforeRunTaskReloadTypeForTest : ConfigurationType {
  private val factory = object : ConfigurationFactory(this) {
    override fun getId(): String = TYPE_ID

    override fun createTemplateConfiguration(project: Project): RunConfiguration = BeforeRunTaskReloadConfigurationForTest(project, this)

    override fun getOptionsClass(): Class<out BaseState> = BeforeRunTaskReloadOptionsForTest::class.java
  }

  override fun getId(): String = TYPE_ID

  override fun getDisplayName(): String = TYPE_ID

  override fun getConfigurationTypeDescription(): String = TYPE_ID

  override fun getIcon(): Icon? = null

  override fun getConfigurationFactories(): Array<ConfigurationFactory> = arrayOf(factory)
}

private class BeforeRunTaskReloadOptionsForTest : RunConfigurationOptions() {
  var value: String? by string()
}

private class BeforeRunTaskReloadConfigurationForTest(project: Project, factory: ConfigurationFactory)
  : RunConfigurationBase<BeforeRunTaskReloadOptionsForTest>(project, factory, "") {
  val value: String?
    get() = (options as BeforeRunTaskReloadOptionsForTest).value

  override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = throw UnsupportedOperationException()

  override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState? = null
}
