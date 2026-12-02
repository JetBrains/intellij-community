// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.where
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.dsl.builder.text
import com.intellij.ui.layout.not
import com.intellij.ui.layout.selected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.NonNls
import javax.swing.JEditorPane
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent

// We chose 500 ms at random. It waits for the user to stop typing the path before the editor runs the CLI again.
private const val PATH_EDIT_DELAY_MS = 500L

/**
 * The values of the form of a CLI provider section.
 *
 * @property automatic true when the connector finds the CLI in the `PATH` of the access environment.
 * @property executable the path of the CLI in the access environment. The connector reads it only when [automatic] is false.
 * @property selector the name of the Docker context or of the Podman system connection. Empty means the default of the CLI.
 */
internal data class CliParameterForm(val automatic: Boolean, val executable: String, val selector: String)

/** The keys of the connection parameters that a CLI provider section edits. */
internal class CliParameterKeys(private val executableKey: @NonNls String, private val selectorKey: @NonNls String) {
  /** An absent or blank executable means automatic detection. */
  fun formOf(parameters: Map<String, String>): CliParameterForm {
    val executable = parameters[executableKey]?.takeIf { it.isNotBlank() }
    return CliParameterForm(automatic = executable == null, executable = executable.orEmpty(), selector = parameters[selectorKey].orEmpty().trim())
  }

  /**
   * Returns [base] with the values of [form]. The other keys of [base] stay.
   * Automatic detection, a blank path and an empty selector give an absent key.
   */
  fun parametersOf(form: CliParameterForm, base: Map<String, String>): Map<String, String> = buildMap {
    putAll(base - executableKey - selectorKey)
    if (!form.automatic && form.executable.isNotBlank()) put(executableKey, form.executable.trim())
    if (form.selector.isNotBlank()) put(selectorKey, form.selector.trim())
  }
}

/**
 * The provider section of an engine with a CLI: the automatic detection of the CLI, the path of the CLI, and an editable selector.
 *
 * The choices of the selector come from the CLI in the background. The selector stays editable, so a failed listing does not block the user.
 * The comment of the selector shows the reason of a failed listing, until a later listing succeeds.
 */
internal abstract class CliParameterEditor(
  final override val providerId: EngineProviderId,
  private val keys: CliParameterKeys,
  private val defaultExecutable: @NonNls String,
) : EngineParameterEditor {
  protected abstract val automaticText: @NlsContexts.Checkbox String
  protected abstract val executableLabel: @NlsContexts.Label String
  protected abstract val selectorLabel: @NlsContexts.Label String
  protected abstract val selectorComment: @NlsContexts.DetailedDescription String

  /** Returns the choices of the selector, or the result of a CLI that is absent, fails or does not answer. */
  protected abstract suspend fun listSelectors(accessEnvironment: EelDescriptor, executable: String): EngineResult<List<String>>

  override fun createSection(panel: Panel, context: EngineParameterContext): EngineParameterSection {
    val initial = keys.formOf(context.parameters)
    val modality = ModalityState.current().asContextElement()
    lateinit var automatic: JBCheckBox
    lateinit var executable: JBTextField
    lateinit var selector: ComboBox<String>
    var selectorCommentPane: JEditorPane? = null
    val choices = CollectionComboBoxModel(listOfNotNull(initial.selector.ifEmpty { null }).toMutableList(), initial.selector)
    var listing: Job? = null

    fun form() = CliParameterForm(automatic.isSelected, executable.text, selector.editor.item?.toString().orEmpty())

    fun executableToRun(): String = if (automatic.isSelected) defaultExecutable else executable.text.trim().ifEmpty { defaultExecutable }

    fun relist(delayMillis: Long) {
      listing?.cancel()
      val toRun = executableToRun()
      listing = context.scope.launch(modality) {
        delay(delayMillis)
        val listed = listSelectors(context.accessEnvironment, toRun)
        val names = when (listed) {
          is EngineResult.Success -> listed.value
          is EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.MissingContainer,
          is EngineResult.Failure,
          -> emptyList()
        }
        val comment = HtmlBuilder().append(selectorComment)
        problemReason(listed)?.let { comment.br().append(it) }
        withContext(Dispatchers.UI) {
          val current = selector.editor.item
          choices.replaceAll(names)
          choices.selectedItem = current
          selectorCommentPane?.text = comment.toString()
        }
      }
    }

    fun showDetectedPath() {
      context.scope.launch(modality) {
        val path = whereExecutable(context.accessEnvironment, defaultExecutable) ?: return@launch
        withContext(Dispatchers.UI) {
          if (automatic.isSelected) executable.text = path
        }
      }
    }

    panel.apply {
      row {
        automatic = checkBox(automaticText).selected(initial.automatic).component
      }
      row(executableLabel) {
        executable = textField().text(initial.executable).columns(COLUMNS_LARGE).align(AlignX.FILL).component
      }.enabledIf(!automatic.selected)
      row(selectorLabel) {
        val selectorCell = comboBox(choices).applyToComponent { isEditable = true }.columns(COLUMNS_LARGE).align(AlignX.FILL)
          .comment(selectorComment)
        selector = selectorCell.component
        selectorCommentPane = selectorCell.comment
      }
    }

    automatic.addItemListener {
      if (automatic.isSelected) showDetectedPath()
      relist(0)
      context.onChanged()
    }
    executable.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        if (!automatic.isSelected) relist(PATH_EDIT_DELAY_MS)
        context.onChanged()
      }
    })
    (selector.editor.editorComponent as? JTextComponent)?.document?.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        context.onChanged()
      }
    })

    if (initial.automatic) showDetectedPath()
    relist(0)
    return EngineParameterSection { keys.parametersOf(form(), context.parameters) }
  }
}

private suspend fun whereExecutable(accessEnvironment: EelDescriptor, executable: String): String? =
  try {
    accessEnvironment.toEelApi().exec.where(executable)?.toString()
  }
  catch (_: EelUnavailableException) {
    null
  }
