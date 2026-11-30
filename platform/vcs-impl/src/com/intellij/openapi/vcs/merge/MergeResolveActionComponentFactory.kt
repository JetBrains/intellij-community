// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.ide.setToolTipText
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.util.text.HtmlChunk
import javax.swing.JButton
import javax.swing.JComponent

internal const val ITERATIVE_MERGE_DIALOG_ACTION_PLACE: String = "Merge.Dialog.Iterative"

internal class MergeResolveActionComponentController(
  val component: JComponent,
  private val updater: () -> Unit,
) {
  fun update() {
    updater()
    component.parent?.revalidate()
    component.parent?.repaint()
  }
}

/**
 * @param isEnabled false disables each component, whatever its action says. The component stays visible, so the layout does not change.
 */
internal fun createMergeResolveActionComponentControllers(
  mergeContext: MergeResolveActionContext,
  place: String,
  isEnabled: () -> Boolean,
): List<MergeResolveActionComponentController> {
  // Merge dialogs build their UI before the tree applies initial selection. Keep every
  // contributed component and let delegates refresh it when merge selection changes.
  return MergeResolveActionProvider.EP_NAME.extensionList
    .sortedBy(MergeResolveActionProvider::order)
    .map { provider -> createResolveActionComponentController(provider, mergeContext, place, isEnabled) }
}

private fun createResolveActionComponentController(
  provider: MergeResolveActionProvider,
  mergeContext: MergeResolveActionContext,
  place: String,
  isEnabled: () -> Boolean,
): MergeResolveActionComponentController {
  val action = provider.action
  return if (action is CustomComponentAction) {
    createResolveActionCustomComponentController(action, action, mergeContext, place, isEnabled)
  }
  else {
    createResolveActionButtonController(provider, mergeContext, place, isEnabled)
  }
}

private fun createResolveActionButtonController(
  provider: MergeResolveActionProvider,
  mergeContext: MergeResolveActionContext,
  place: String,
  isEnabled: () -> Boolean,
): MergeResolveActionComponentController {
  val button = JButton()
  val controller = MergeResolveActionComponentController(button) {
    updateResolveActionButton(provider, mergeContext, place, button, isEnabled())
  }
  button.addActionListener {
    MergeResolveActionSupport.performAction(provider, mergeContext, button, place)
    controller.update()
  }
  controller.update()
  return controller
}

private fun createResolveActionCustomComponentController(
  customComponentAction: CustomComponentAction,
  action: AnAction,
  mergeContext: MergeResolveActionContext,
  place: String,
  isEnabled: () -> Boolean,
): MergeResolveActionComponentController {
  val presentation = MergeResolveActionSupport.getUpdatedPresentation(action, mergeContext, null, place)
                     ?: action.templatePresentation.clone().apply { isVisible = false }
  val component = customComponentAction.createCustomComponent(presentation, place)
  customComponentAction.updateCustomComponent(component, presentation)
  val wrappedComponent = wrapResolveActionComponent(component, mergeContext)
  return MergeResolveActionComponentController(wrappedComponent) {
    updateResolveActionCustomComponent(customComponentAction, action, component, wrappedComponent, mergeContext, place, isEnabled())
  }.also { it.update() }
}

private fun updateResolveActionCustomComponent(
  action: CustomComponentAction,
  anAction: AnAction,
  component: JComponent,
  wrappedComponent: JComponent,
  mergeContext: MergeResolveActionContext,
  place: String,
  isEnabled: Boolean,
) {
  val presentation = MergeResolveActionSupport.getUpdatedPresentation(anAction, mergeContext, component, place)
  if (presentation == null) {
    component.isVisible = false
    wrappedComponent.isVisible = false
    return
  }

  presentation.isEnabled = presentation.isEnabled && isEnabled
  component.isVisible = true
  action.updateCustomComponent(component, presentation)
  wrappedComponent.isVisible = component.isVisible
}

private fun updateResolveActionButton(
  provider: MergeResolveActionProvider,
  mergeContext: MergeResolveActionContext,
  place: String,
  button: JButton,
  isEnabled: Boolean,
) {
  syncResolveActionButton(button, MergeResolveActionSupport.createActionPresentation(provider, mergeContext, button, place), isEnabled)
}

private fun syncResolveActionButton(button: JButton, presentation: MergeResolveActionPresentation?, isEnabled: Boolean) {
  if (presentation == null) {
    button.isVisible = false
    return
  }

  val isButtonEnabled = presentation.isEnabled && isEnabled
  button.apply {
    text = presentation.text
    icon = presentation.icon
    setToolTipText(presentation.description?.let(HtmlChunk::text))
    this.isEnabled = isButtonEnabled
    isVisible = true
  }
}

private fun wrapResolveActionComponent(
  component: JComponent,
  mergeContext: MergeResolveActionContext,
): JComponent {
  return UiDataProvider.wrapComponent(component) { sink ->
    sink[CommonDataKeys.PROJECT] = mergeContext.project
    sink[PlatformCoreDataKeys.CONTEXT_COMPONENT] = component
    sink[MergeResolveActionContext.KEY] = mergeContext
  }
}
