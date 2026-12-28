// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("NameWithListPopup")
@file:ApiStatus.Internal

package com.intellij.codeInspection.ui

import com.intellij.codeInspection.options.OptNameWithList
import com.intellij.codeInspection.options.OptionContainer
import com.intellij.ide.actions.newclass.CreateWithTemplatesDialogPanel
import com.intellij.ide.ui.newItemPopup.NewItemPopupUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.components.JBTextField
import org.jetbrains.annotations.ApiStatus

/**
 * Shows the "New Java Class" popup for [component], and puts the values of the user into [data]. An error of the start values is visible at
 * once, unless the start name is empty.
 *
 * The method returns before the user closes the popup, so the result comes through the callbacks.
 *
 * @param project the project of the window where the popup shows
 * @param data the container with the start values. It also receives the values of the user.
 * @param component the name field and the list of the popup
 * @param title the title of the popup
 * @param onSuccess the code to run after the user accepts valid values
 * @param onCancel the code to run after the user closes the popup without a choice
 */
internal fun showNameWithListPopup(
  project: Project,
  data: OptionContainer,
  component: OptNameWithList,
  title: @NlsContexts.PopupTitle String,
  onSuccess: Runnable,
  onCancel: Runnable,
) {
  val elements = component.list.elements
  val selectedElement = (component.list.getValue(data) as? List<*>)?.firstOrNull()
  // The panel finds a template by its name, and two elements can have the same text. So the index is the name.
  val panel = CreateWithTemplatesDialogPanel(elements.indexOf(selectedElement).toString(), elements.mapIndexed { index, element ->
    CreateWithTemplatesDialogPanel.TemplatePresentation(element.text, (element as? Iconable)?.getIcon(0), index.toString())
  })
  val nameField = panel.nameField
  val label = component.name.splitLabel.label()
  if (label.isNotBlank()) {
    (nameField as? JBTextField)?.emptyText?.text = label
    nameField.accessibleContext.accessibleName = label
  }
  val startName = component.name.getValue(data) as String? ?: ""
  nameField.text = startName
  nameField.selectAll()

  val popup = NewItemPopupUtil.createNewItemPopup(title, panel, nameField)
  Disposer.register(popup, panel)
  popup.addListener(object : JBPopupListener {
    override fun onClosed(event: LightweightWindowEvent) {
      if (!event.isOk) onCancel.run()
    }
  })
  panel.setApplyAction { event ->
    val name = panel.enteredName
    if (name.isEmpty()) return@setApplyAction
    component.name.setValue(data, name)
    component.list.setValue(data, mutableListOf(elements[panel.selectedTemplate.toInt()]))
    val error = findError(project, data, component)
    if (error != null) {
      panel.setError(error)
    }
    else {
      popup.closeOk(event)
      onSuccess.run()
    }
  }
  popup.showCenteredInCurrentWindow(project)
  if (startName.isNotBlank()) {
    findError(project, data, component)?.let(panel::setError)
  }
}

/**
 * Checks the values that are in [data] now: the name first, and then the whole form.
 *
 * @param project the project for the validator of the name
 * @param data the container with the values
 * @param component the name field and the list of the popup
 * @return the error for the popup, or `null` if the values are valid
 */
private fun findError(project: Project, data: OptionContainer, component: OptNameWithList): @NlsContexts.DialogMessage String? =
  component.name.validator?.getErrorMessage(project, component.name.getValue(data) as String) ?: data.findFormError()?.message
