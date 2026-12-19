// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner

import com.intellij.execution.ui.SettingsEditorFragment
import com.intellij.openapi.externalSystem.service.execution.configuration.ExternalSystemReifiedRunConfigurationExtension
import com.intellij.openapi.externalSystem.service.execution.configuration.fragments.SettingsEditorFragmentContainer
import com.intellij.openapi.externalSystem.service.execution.configuration.fragments.addVariantTag
import com.intellij.openapi.ui.LabeledComponent
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.wm.IdeFocusManager
import org.jetbrains.annotations.Nls
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.service.execution.GradleTestRepeatMode
import org.jetbrains.plugins.gradle.util.GradleBundle
import java.awt.BorderLayout
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JTextField

internal class GradleTestRepeatRunConfigurationExtension
  : ExternalSystemReifiedRunConfigurationExtension<GradleRunConfiguration>(GradleRunConfiguration::class.java) {

  override fun SettingsEditorFragmentContainer<GradleRunConfiguration>.configureFragments(configuration: GradleRunConfiguration) {
    val repeatFragment = addVariantTag(
      "gradle.tasks.test.repeat.fragment",
      GradleBundle.message("gradle.tasks.test.repeat"),
      GradleBundle.message("gradle.settings.title"),
      GradleRunConfiguration::getRepeatMode,
      GradleRunConfiguration::setRepeatMode,
      ::getRepeatModeName
    )
    val countField = LabeledComponent.create(JTextField(), GradleBundle.message("gradle.tasks.test.repeat.count"), BorderLayout.WEST)
    // The validation runs on a pooled thread, so it reads the text that the last apply stored here.
    val countText = AtomicReference("")
    val countFragment = add(SettingsEditorFragment<GradleRunConfiguration, LabeledComponent<JTextField>>(
      "gradle.tasks.test.repeat.count.fragment", null, null, countField,
      { settings, field -> field.component.text = settings.repeatCount.toString() },
      { settings, field ->
        countText.set(field.component.text.trim())
        settings.repeatCount = countText.get().toIntOrNull() ?: 1
      },
      { settings -> settings.repeatMode == GradleTestRepeatMode.N_TIMES }
    ))
    countFragment.setValidation { settings ->
      val count = countText.get().toIntOrNull()
      val isValid = settings.repeatMode != GradleTestRepeatMode.N_TIMES || count != null && count > 0
      val message = if (isValid) "" else GradleBundle.message("gradle.tasks.test.repeat.count.invalid")
      listOf(ValidationInfo(message, countField.component))
    }
    repeatFragment.addSettingsEditorListener {
      val isNTimes = repeatFragment.selectedVariant == GradleTestRepeatMode.N_TIMES
      if (isNTimes) repeatFragment.component().isVisible = false
      countFragment.isSelected = isNTimes
    }
    repeatFragment.setToggleListener {
      if (it == GradleTestRepeatMode.N_TIMES) {
        IdeFocusManager.getInstance(configuration.project).requestFocus(countFragment.editorComponent, false)
      }
    }
  }
}

private fun getRepeatModeName(repeatMode: GradleTestRepeatMode): @Nls String = when (repeatMode) {
  GradleTestRepeatMode.ONCE -> GradleBundle.message("gradle.tasks.test.repeat.mode.once")
  GradleTestRepeatMode.N_TIMES -> GradleBundle.message("gradle.tasks.test.repeat.mode.n.times")
  GradleTestRepeatMode.UNTIL_FAILURE -> GradleBundle.message("gradle.tasks.test.repeat.mode.until.failure")
  GradleTestRepeatMode.UNTIL_SUCCESS -> GradleBundle.message("gradle.tasks.test.repeat.mode.until.success")
  GradleTestRepeatMode.UNTIL_STOPPED -> GradleBundle.message("gradle.tasks.test.repeat.mode.until.stopped")
}
