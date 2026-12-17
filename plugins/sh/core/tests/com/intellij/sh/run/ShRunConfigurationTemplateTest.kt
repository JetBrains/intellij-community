// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.impl.callNewConfigurationCreated
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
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
  private val disposable by disposableFixture()
  private val defaultShell = FakeDefaultShellPathProvider()

  private val factory get() = ShConfigurationType.getInstance().configurationFactories.single()

  @BeforeEach
  fun setUp() {
    project.registerOrReplaceServiceInstance(ShDefaultShellPathProvider::class.java, defaultShell, disposable)
  }

  @Test
  fun `the template has no interpreter and does not ask for the default shell`() {
    assertThat(createTemplate().interpreterPath).isEmpty()
    assertThat(defaultShell.calls.get()).isZero()
  }

  @Test
  fun `on the EDT, a new configuration gets the default shell, and the terminal is not asked on the EDT`(): Unit = timeoutRunBlocking {
    val configuration = withContext(Dispatchers.EDT) { createNewConfiguration() }

    assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
    assertThat(defaultShell.callsOnEdt.get()).describedAs("calls of the default shell on the EDT").isZero()
  }

  @Test
  fun `a cancel of the progress stops a new configuration at once, also when the lookup does not return`(): Unit = timeoutRunBlocking {
    val answer = CompletableDeferred<Unit>()
    defaultShell.answer = answer
    try {
      val creation = async(Dispatchers.EDT) { runCatching { createNewConfiguration() } }
      defaultShell.called.await()
      CoreProgressManager.getCurrentIndicators().single { it.isModal }.cancel()

      assertThat(creation.await().exceptionOrNull()).isInstanceOf(ProcessCanceledException::class.java)
    }
    finally {
      answer.complete(Unit)
    }
  }

  @Test
  fun `a new configuration keeps the interpreter of the template`() {
    val template = RunManager.getInstance(project).getConfigurationTemplate(factory).configuration as ShRunConfiguration
    val oldInterpreterPath = template.interpreterPath
    template.interpreterPath = "/bin/template-shell"
    try {
      assertThat(createNewConfiguration().interpreterPath).isEqualTo("/bin/template-shell")
      assertThat(defaultShell.calls.get()).isZero()
    }
    finally {
      template.interpreterPath = oldInterpreterPath
    }
  }

  @Test
  fun `a configuration from the context menu of a shell file without a shebang gets the default shell`(): Unit = timeoutRunBlocking {
    val configuration = readAction { createConfigurationFromContext() }

    assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
    assertThat(configuration.interpreterOptions).isEmpty()
  }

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
      readAction { createConfigurationFromContext() }
    }

    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo(script.virtualFile.path)
  }

  private fun createConfigurationFromContext(): ShRunConfiguration {
    val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(scriptFixture.get()))
    // The project of the fixture stays in the dumb mode, and getProducers() skips the producer in the dumb mode.
    return RunConfigurationProducer.EP_NAME.extensionList
      .single { it.configurationType == ShConfigurationType.getInstance() }
      .createConfigurationFromContext(context)!!
      .configuration as ShRunConfiguration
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
