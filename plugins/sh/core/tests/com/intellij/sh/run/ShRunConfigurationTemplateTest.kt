// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.impl.callNewConfigurationCreated
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

private const val NEW_EDITOR_REGISTRY_KEY = "sh.run.configuration.new.editor"

@TestApplication
internal class ShRunConfigurationTemplateTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val scriptFixture = sourceRootFixture.psiFileFixture("run.sh", "echo test")
  }

  private val project get() = projectFixture.get()

  private val factory get() = ShConfigurationType.getInstance().configurationFactories.single()

  @Test
  @RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "true")
  fun `with the new editor, the template has the Command run kind`() {
    assertThat(createTemplate().isExecuteScriptFile).isFalse()
  }

  @Test
  @RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "false")
  fun `with the old editor, the template has the Script run kind`() {
    assertThat(createTemplate().isExecuteScriptFile).isTrue()
  }

  @Test
  @RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "true")
  fun `with the new editor, a new configuration gets the Script run kind of the template`() {
    withTemplateRunKind(executeScriptFile = true) {
      assertThat(createNewConfiguration().isExecuteScriptFile).isTrue()
    }
  }

  @Test
  @RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "true")
  fun `with the new editor, a new configuration gets the Command run kind of the template`() {
    withTemplateRunKind(executeScriptFile = false) {
      assertThat(createNewConfiguration().isExecuteScriptFile).isFalse()
    }
  }

  @Test
  fun `a configuration from a script file has the Script run kind for a template with the Command run kind`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val configuration = withTemplateRunKind(executeScriptFile = false) {
      readAction {
        val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(script))
        // The project of the fixture stays in the dumb mode, and getProducers() skips the producer in the dumb mode.
        RunConfigurationProducer.EP_NAME.extensionList
          .single { it.configurationType == ShConfigurationType.getInstance() }
          .createConfigurationFromContext(context)!!
          .configuration as ShRunConfiguration
      }
    }

    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo(script.virtualFile.path)
  }

  private fun createTemplate(): ShRunConfiguration {
    return ShConfigurationType.getInstance().createTemplateConfiguration(project) as ShRunConfiguration
  }

  /** Creates a configuration in the same way as the Add button of the run configuration dialog. */
  private fun createNewConfiguration(): ShRunConfiguration {
    val configuration = RunManager.getInstance(project).createConfiguration("", factory).configuration
    callNewConfigurationCreated(factory, configuration)
    return configuration as ShRunConfiguration
  }

  /**
   * Runs [action] while the template of the project has the run kind of [executeScriptFile].
   * The project is shared, so the template gets its old run kind after [action].
   */
  private inline fun <T> withTemplateRunKind(executeScriptFile: Boolean, action: () -> T): T {
    val template = RunManager.getInstance(project).getConfigurationTemplate(factory).configuration as ShRunConfiguration
    val oldExecuteScriptFile = template.isExecuteScriptFile
    template.isExecuteScriptFile = executeScriptFile
    try {
      return action()
    }
    finally {
      template.isExecuteScriptFile = oldExecuteScriptFile
    }
  }
}
