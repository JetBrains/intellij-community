// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner

import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.execution.ui.RunConfigurationFragmentedEditor
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemRunConfiguration
import com.intellij.openapi.ui.ComponentValidator
import com.intellij.openapi.ui.LabeledComponent
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.service.execution.GradleExternalTaskConfigurationType
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.service.execution.GradleTestRepeatMode
import org.jetbrains.plugins.gradle.util.GradleBundle
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import javax.swing.JTextField

@TestApplication
class GradleTestRepeatRunConfigurationExtensionTest {

  private val project by projectFixture()

  @ParameterizedTest
  @CsvSource("7, 7, false", "0, 1, true", "five, 1, true")
  fun `test the editor shows the repeat count of N Times, stores the count field, and marks an invalid count`(
    countText: String,
    expectedCount: Int,
    isInvalid: Boolean,
  ) {
    testEditor(GradleTestRepeatMode.N_TIMES) { configuration, editor, countField ->
      assertThat(countField.isVisible).isTrue()
      assertThat(countField.component.text).isEqualTo("5")

      countField.component.text = countText
      editor.applyTo(configuration)
      flushEditor()

      assertThat(configuration.repeatMode).isEqualTo(GradleTestRepeatMode.N_TIMES)
      assertThat(configuration.repeatCount).isEqualTo(expectedCount)
      // The validation runs on a pooled thread and then installs a validator on the field.
      val deadline = System.currentTimeMillis() + 10_000
      while (ComponentValidator.getInstance(countField.component).isEmpty && System.currentTimeMillis() < deadline) {
        Thread.sleep(10)
        flushEditor()
      }
      val message = ComponentValidator.getInstance(countField.component).get().validationInfo?.message
      assertThat(message).isEqualTo(if (isInvalid) GradleBundle.message("gradle.tasks.test.repeat.count.invalid") else null)
    }
  }

  @Test
  fun `test the editor hides the count field for Once`() {
    testEditor(GradleTestRepeatMode.ONCE) { _, _, countField ->
      assertThat(countField.isVisible).isFalse()
    }
  }

  private fun testEditor(
    repeatMode: GradleTestRepeatMode,
    test: (GradleRunConfiguration, RunConfigurationFragmentedEditor<ExternalSystemRunConfiguration>, LabeledComponent<JTextField>) -> Unit,
  ) {
    runInEdtAndWait {
      val configuration = GradleExternalTaskConfigurationType.getInstance().factory.createTemplateConfiguration(project) as GradleRunConfiguration
      configuration.repeatMode = repeatMode
      configuration.repeatCount = 5
      @Suppress("UNCHECKED_CAST")
      val editor = configuration.configurationEditor as RunConfigurationFragmentedEditor<ExternalSystemRunConfiguration>
      try {
        val root = editor.component
        // The fragments of the dialog, such as "Before launch", need the settings of the configuration before the first reset.
        editor.resetEditorFrom(RunnerAndConfigurationSettingsImpl(RunManagerImpl.getInstanceImpl(project), configuration, false))
        flushEditor()
        editor.resetFrom(configuration)
        flushEditor()
        val countLabel = UIUtil.removeMnemonic(GradleBundle.message("gradle.tasks.test.repeat.count"))
        @Suppress("UNCHECKED_CAST")
        val countField = UIUtil.findComponentsOfType(root, LabeledComponent::class.java)
          .single { it.rawText == countLabel } as LabeledComponent<JTextField>
        test(configuration, editor, countField)
      }
      finally {
        Disposer.dispose(editor)
      }
    }
  }

  /**
   * The editor starts non-blocking read actions, and each one ends with a task on the EDT.
   */
  private fun flushEditor() {
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }
}
