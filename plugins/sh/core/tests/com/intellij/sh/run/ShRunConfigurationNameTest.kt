// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.impl.NameGeneratingListenerDecorator
import com.intellij.execution.impl.ProjectRunConfigurationConfigurable
import com.intellij.execution.impl.SingleConfigurationConfigurable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.sh.ShBundle
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.ui.components.fields.ExpandableTextField
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.text.JTextComponent

private const val NEW_EDITOR_REGISTRY_KEY = "sh.run.configuration.new.editor"

@TestApplication
@RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "true")
internal class ShRunConfigurationNameTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val scriptFixture = sourceRootFixture.psiFileFixture("run.sh", "echo test")
  }

  private val project get() = projectFixture.get()

  private val factory get() = ShConfigurationType.getInstance().configurationFactories.single()

  @Test
  fun `a new configuration gets the name of its command`(): Unit = timeoutRunBlocking {
    withDialog { dialog ->
      val configurable = dialog.createNewConfiguration(factory)

      type(commandField(configurable), "npm test")
      assertThat(configurable.nameText).isEqualTo("npm test")

      type(commandField(configurable), "npm run build")
      assertThat(configurable.nameText).isEqualTo("npm run build")
    }
  }

  @Test
  fun `a new configuration gets the file name of its script path`(): Unit = timeoutRunBlocking {
    withDialog { dialog ->
      val configurable = dialog.createNewConfiguration(factory)
      configurable.shConfiguration.isExecuteScriptFile = true
      configurable.reset()

      type(scriptPathField(configurable), "/work/run.sh")
      assertThat(configurable.nameText).isEqualTo("run.sh")

      type(scriptPathField(configurable), "/work/build.sh")
      assertThat(configurable.nameText).isEqualTo("build.sh")
    }
  }

  @Test
  fun `a name that the user changes does not follow the command`(): Unit = timeoutRunBlocking {
    withDialog { dialog ->
      val configurable = dialog.createNewConfiguration(factory)
      type(commandField(configurable), "npm test")
      assertThat(configurable.nameText).isEqualTo("npm test")

      type(configurable.nameTextField, "Tests")
      type(commandField(configurable), "npm run build")

      assertThat(configurable.nameText).isEqualTo("Tests")
      assertThat(configurable.shConfiguration.isGeneratedName).isFalse()
    }
  }

  @Test
  fun `a name that the user changes does not follow the script path`(): Unit = timeoutRunBlocking {
    withDialog { dialog ->
      val configurable = dialog.createNewConfiguration(factory)
      configurable.shConfiguration.isExecuteScriptFile = true
      configurable.reset()
      type(scriptPathField(configurable), "/work/run.sh")
      assertThat(configurable.nameText).isEqualTo("run.sh")

      type(configurable.nameTextField, "Tests")
      type(scriptPathField(configurable), "/work/build.sh")

      assertThat(configurable.nameText).isEqualTo("Tests")
      assertThat(configurable.shConfiguration.isGeneratedName).isFalse()
    }
  }

  @Test
  fun `a saved configuration with a generated name follows the command`(): Unit = timeoutRunBlocking {
    val settings = createSettings("npm test", nameChangedByUser = false)

    withSavedConfiguration(settings) {
      withDialog(settings) { dialog ->
        val configurable = dialog.selectedConfiguration!!

        type(commandField(configurable), "npm run build")

        assertThat(configurable.nameText).isEqualTo("npm run build")
      }
    }
  }

  @Test
  fun `a saved configuration keeps the name that the user gave it`(): Unit = timeoutRunBlocking {
    val settings = createSettings("Tests", nameChangedByUser = true)

    withSavedConfiguration(settings) {
      withDialog(settings) { dialog ->
        val configurable = dialog.selectedConfiguration!!

        type(commandField(configurable), "npm run build")

        assertThat(configurable.nameText).isEqualTo("Tests")
      }
    }
  }

  @Test
  fun `a rename of the script file keeps the name of a configuration without a command`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val configuration = createSettings("run.sh", nameChangedByUser = false).configuration as ShRunConfiguration
    configuration.scriptPath = script.virtualFile.path
    configuration.scriptText = ""

    readAction {
      NameGeneratingListenerDecorator(configuration, configuration.getRefactoringElementListener(script)!!).elementRenamed(script)
    }

    assertThat(configuration.name).isEqualTo("run.sh")
  }

  /** Creates a configuration with the Command run kind and the command "npm test". */
  private suspend fun createSettings(name: String, nameChangedByUser: Boolean): RunnerAndConfigurationSettings {
    val settings = RunManager.getInstanceAsync(project).createConfiguration(name, factory)
    (settings.configuration as ShRunConfiguration).apply {
      isExecuteScriptFile = false
      scriptText = "npm test"
      setNameChangedByUser(nameChangedByUser)
    }
    return settings
  }

  /** Runs [action] while the project has [settings]. The project is shared, so it loses [settings] after [action]. */
  private suspend fun withSavedConfiguration(settings: RunnerAndConfigurationSettings, action: suspend () -> Unit) {
    val runManager = RunManager.getInstanceAsync(project)
    runManager.addConfiguration(settings)
    try {
      action()
    }
    finally {
      runManager.removeConfiguration(settings)
    }
  }

  /**
   * Runs [action] on the EDT with the run configuration dialog, and disposes the dialog without an apply.
   * The dialog selects [selection] when it is not `null`.
   */
  private suspend fun withDialog(selection: RunnerAndConfigurationSettings? = null, action: (ProjectRunConfigurationConfigurable) -> Unit) {
    withContext(Dispatchers.EDT) {
      val dialog = object : ProjectRunConfigurationConfigurable(project) {
        override fun getInitialSelectedConfiguration(): RunnerAndConfigurationSettings? = selection
      }
      try {
        dialog.createComponent()
        if (selection != null) {
          dialog.selectConfigurableOnShow()
          yield()
        }
        action(dialog)
      }
      finally {
        dialog.disposeUIResources()
      }
    }
  }

  /** Replaces the text of [field], and runs the update of the dialog that the change starts. */
  private fun type(field: JTextComponent, text: String) {
    field.text = text
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun commandField(configurable: SingleConfigurationConfigurable<RunConfiguration>): JTextComponent {
    return UIUtil.uiTraverser(configurable.editor.component)
      .filter(ExpandableTextField::class.java)
      .single { it.accessibleContext.accessibleName == ShBundle.message("sh.run.light.command") }
  }

  private fun scriptPathField(configurable: SingleConfigurationConfigurable<RunConfiguration>): JTextComponent {
    return UIUtil.uiTraverser(configurable.editor.component)
      .filter(TextFieldWithBrowseButton::class.java)
      .single { it.accessibleContext.accessibleName == ShBundle.message("sh.run.execute.script.file") }
      .textField
  }

  private val SingleConfigurationConfigurable<RunConfiguration>.shConfiguration: ShRunConfiguration
    get() = configuration as ShRunConfiguration
}
