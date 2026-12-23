// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run.configuration

import com.intellij.execution.ui.SettingsEditorFragment
import com.intellij.execution.ui.TagButton
import com.intellij.openapi.application.EDT
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.launchOnShow
import com.jetbrains.python.PyBundle
import com.jetbrains.python.run.PythonRunConfiguration
import com.jetbrains.python.run.features.expandedScriptPath
import com.jetbrains.python.run.features.hasInlineScriptMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.nio.file.Path
import javax.swing.JComponent

/**
 * The "Run as script" tag of the Python run configuration editor.
 *
 * When [PythonRunConfiguration.getRunAsScript] is `null`, the metadata block of the script decides. The tag reads the
 * script in the background and shows the result later. It writes a value only when the user changes the tag, so the
 * configuration stays in this auto mode.
 */
internal class PyRunAsScriptTag {
  /** The script whose metadata decides, or `null` when the configuration does not need detection. */
  private val scriptToDetect = MutableStateFlow<Path?>(null)

  /** The last detection result for [scriptToDetect], `false` until the first one. */
  private var hasMetadata = false

  /** Call this before the reset of the fragment, because the reset shows [hasMetadata]. */
  @RequiresEdt
  fun beforeReset(config: PythonRunConfiguration) {
    val script = if (config.runAsScript == null && config.asBareScriptConfiguration() != null) config.expandedScriptPath() else null
    if (script != scriptToDetect.value) {
      hasMetadata = false
      scriptToDetect.value = script
    }
  }

  /** Creates the tag. Detection runs while [host] is visible, because the tag itself is hidden when it is off. */
  @RequiresEdt
  fun createFragment(host: JComponent): SettingsEditorFragment<PythonRunConfiguration, TagButton> {
    val fragment = SettingsEditorFragment.createTag<PythonRunConfiguration>(
      "py.run.as.script",
      PyBundle.message("python.run.configuration.fragments.run.as.script"),
      PyBundle.message("python.run.configuration.fragments.python.group"),
      { it.asBareScriptConfiguration() != null && it.expandedScriptPath() != null && isOn(it) },
      { config, value -> if (value != isOn(config)) config.runAsScript = value })
    fragment.actionHint = PyBundle.message("python.run.configuration.fragments.run.as.script.hint")

    host.launchOnShow("PyRunAsScriptTag.detection") {
      scriptToDetect.collectLatest { script ->
        if (script == null) return@collectLatest
        val detected = withContext(Dispatchers.IO) { hasInlineScriptMetadata(script) }
        // The listeners of the editor can take a snapshot of the configuration, so this needs more than Dispatchers.UI.
        withContext(Dispatchers.EDT) { showDetected(fragment, detected) }
      }
    }
    return fragment
  }

  private fun isOn(config: PythonRunConfiguration): Boolean = config.runAsScript ?: hasMetadata

  private fun showDetected(fragment: SettingsEditorFragment<PythonRunConfiguration, TagButton>, detected: Boolean) {
    val changedByUser = fragment.isSelected != hasMetadata
    hasMetadata = detected
    if (!changedByUser && fragment.isSelected != detected) {
      fragment.isSelected = detected
    }
  }
}
