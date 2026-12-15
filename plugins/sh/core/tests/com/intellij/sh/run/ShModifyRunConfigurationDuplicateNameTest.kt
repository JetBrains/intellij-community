// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/shared-run-configuration.spec.md

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.impl.SingleConfigurationConfigurable
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/** Drives the real configurable of the editor dialog: the user renames the new configuration to an existing name and clicks OK. */
@TestApplication
internal class ShModifyRunConfigurationDuplicateNameTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()
  private val starter get() = project.service<ShRunConfigurationStarter>() as ShRunConfigurationStarterImpl
  private val disposable: Disposable = Disposer.newDisposable()

  @AfterEach
  fun tearDown() {
    Disposer.dispose(disposable)
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        val runManager = RunManager.getInstance(project)
        for (settings in runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())) runManager.removeConfiguration(settings)
      }
    }
  }

  private fun clickOkAfterRename(settings: RunnerAndConfigurationSettings, newName: String): Boolean {
    val configurable = SingleConfigurationConfigurable.editSettings<RunConfiguration>(settings, null)
    try {
      configurable.createComponent()
      configurable.reset()
      configurable.setNameText(newName)
      configurable.apply()
    }
    finally {
      configurable.disposeUIResources()
    }
    return true
  }

  @Test
  fun `OK in Modify after a rename to the name of another configuration keeps both configurations`(): Unit = timeoutRunBlocking {
    val directory = project.basePath!!
    val runManager = RunManager.getInstance(project)
    val first = starter.prepareCommand("pwd", directory, "README.md: bash", "bash")
    assertThat(first.name).isEqualTo("README.md: bash")
    starter.setEditorDialog(disposable) { settings, _ -> clickOkAfterRename(settings, "README.md: bash") }

    starter.editCommand("pwd -P", directory, "README.md: bash", "bash")

    val namesByCommand = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).associate { (it.configuration as ShRunConfiguration).scriptText to it.name }
    assertThat(namesByCommand).containsOnly(entry("pwd", "README.md: bash"), entry("pwd -P", "README.md: bash (1)"))
  }
}
