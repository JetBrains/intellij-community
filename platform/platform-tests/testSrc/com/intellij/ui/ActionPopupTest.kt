// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui

import com.intellij.ide.ui.IdeUiService
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.util.text.TextWithMnemonic
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.popup.ActionPopupOptions
import com.intellij.ui.popup.ActionPopupStep
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.ui.popup.WizardPopup
import com.intellij.ui.popup.async.AsyncPopupStep
import com.intellij.ui.popup.list.ListPopupImpl
import com.intellij.ui.popup.list.PopupListElementRenderer
import org.jetbrains.concurrency.AsyncPromise
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertNotNull
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.util.function.Supplier
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JRootPane
import javax.swing.RootPaneContainer
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunInEdt
@TestApplication
class ActionPopupTest {
  @Test
  fun testMnemonicsInActonPopup() {
    val booleans = listOf(false, true)
    for (showNumbers in booleans) {
      for (useAlphaAsNumbers in booleans) {
        for (honorActionMnemonics in booleans) {
          val options = createOptions(showNumbers, useAlphaAsNumbers, honorActionMnemonics)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text With Mnemonic", 'W'), "Text With Mnemonic", options)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text With &Mnemonic", 'W'), "Text With &Mnemonic", options)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text With _Mnemonic", 'W'), "Text With _Mnemonic", options)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text Without Mnemonic"), "Text Without Mnemonic", options)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text_Without_Mnemonic"), "Text_Without_Mnemonic", options)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text &With Mnemonic"), "Text &With Mnemonic", options)
          testActionPresentation(TextWithMnemonic.fromPlainText("Text &&__ Mnemonic"), "Text &&__ Mnemonic", options)
        }
      }
    }
  }

  @Test
  fun testNonJComponentDataContextPopupLocation() {
    val component: Component = HeadlessRootPaneContainer()
    val context = IdeUiService.getInstance().createUiDataContext(component)
    val point = JBPopupFactory.getInstance().guessBestPopupLocation(context)
    assertNotNull(point)
  }

  @Test
  fun testListRendererWithoutIconLabel() {
    val group = DefaultActionGroup()
    group.add(object : AnAction("text") {
      override fun actionPerformed(e: AnActionEvent) {}
    })
    val step = ActionPopupStep.createActionsStep(null, group, SimpleDataContext.EMPTY_CONTEXT, ActionPlaces.PROJECT_WIDGET_POPUP,
                                                 PresentationFactory(), Supplier { SimpleDataContext.EMPTY_CONTEXT },
                                                 createOptions(false, false, false))
    val popup = object : ListPopupImpl(null, step) {
      override fun getListElementRenderer() = object : PopupListElementRenderer<Any>(this) {
        override fun createItemComponent(): JComponent? {
          // Intentionally not creating myIconLabel here, similar to com.intellij.openapi.vcs.ui.PopupListElementRendererWithIcon
          myTextLabel = ErrorLabel()
          return layoutComponent(myTextLabel)
        }
      }
    }
    assertDoesNotThrow {
      popup.list.cellRenderer.getListCellRendererComponent(popup.list, popup.list.model.getElementAt(0), 0, true, false)
    }
  }

  @Test
  fun testActionSearchIndex() {
    val action = DumbAction(TextWithMnemonic.fromPlainText("Markdown File"))
    action.addSynonym { "md" }

    val group = DefaultActionGroup()
    group.add(action)

    val step = ActionPopupStep.createActionsStep(
      null, group, SimpleDataContext.EMPTY_CONTEXT, ActionPlaces.PROJECT_WIDGET_POPUP,
      PresentationFactory(), Supplier { SimpleDataContext.EMPTY_CONTEXT },
      createOptions(false, false, false)
    ) as ActionPopupStep

    val indexedString = step.getIndexedString(step.values.single())
    assertEquals("Markdown File md", indexedString)
    assertNotNull(SpeedSearchComparator(false).matchingFragments("md", indexedString))
  }

  @Test
  fun testSubmenuForFilteredOutItemIsReported() {
    val step = createStepWithSubmenus("Submenu")
    val popup = FilterablePopup(step)
    val item = step.values.single()
    popup.list.setSelectedValue(item, false)
    val subStep = step.onChosen(item, false)

    popup.type("q")
    assertEquals(0, popup.list.model.size)
    // A submenu for an item that is not selected is a caller error, not an NPE
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      popup.handleNextStep(subStep, item)
    }
    assertEquals("Cannot open submenu for 'Submenu' item. The item is not selected", error.message)
  }

  @Test
  fun testAsyncSubmenuForFilteredOutItemIsSkipped() {
    val step = createStepWithSubmenus("Alpha", "Beta")
    val popup = FilterablePopup(step)
    val alpha = step.values[0]
    popup.list.setSelectedValue(alpha, false)
    @Suppress("UNCHECKED_CAST")
    val subStep = step.onChosen(alpha, false) as PopupStep<PopupFactoryImpl.ActionItem>

    val promise = AsyncPromise<PopupStep<PopupFactoryImpl.ActionItem>>()
    popup.handleNextStep(AsyncPopupStep(promise), alpha)
    // The typed letter hides 'Alpha' and moves 'Beta' into the selected row while the step of 'Alpha' loads
    popup.type("b")
    assertEquals(1, popup.list.model.size)
    assertSame(step.values[1], popup.list.selectedValue)
    promise.setResult(subStep)
    assertNull(popup.child)
  }

  @Test
  fun testAdTextFromDescription() {
    val group = createGroupWithDescriptions()
    group.templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT, "Default ad")
    group.templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT_FROM_DESCRIPTION, true)
    withPopup(createStep(group)) { popup ->
      assertAdText(popup, "First description")
      popup.list.selectedIndex = 1
      assertAdText(popup, "Default ad")
      popup.list.selectedIndex = 0
      assertAdText(popup, "First description")
    }
  }

  @Test
  fun testAdTextFromDescriptionInSubmenu() {
    val subGroup = DefaultActionGroup("Submenu", true)
    subGroup.add(DescribedAction("Child", "Child description"))
    val group = DefaultActionGroup(subGroup)
    group.templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT_FROM_DESCRIPTION, true)
    val step = createStep(group)
    val subStep = step.onChosen(step.values.single(), false) as ActionPopupStep
    withPopup(subStep) { popup ->
      assertAdText(popup, "Child description")
    }
  }

  @Test
  fun testAdTextFromDescriptionWithoutDefaultAdText() {
    val group = createGroupWithDescriptions()
    group.templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT_FROM_DESCRIPTION, true)
    withPopup(createStep(group)) { popup ->
      assertAdText(popup, "First description")
      popup.list.selectedIndex = 1
      assertAdText(popup, null)
    }
  }

  @Test
  fun testAdTextIgnoresDescriptionByDefault() {
    val group = createGroupWithDescriptions()
    group.templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT, "Default ad")
    withPopup(createStep(group)) { popup ->
      assertAdText(popup, "Default ad")
      popup.list.selectedIndex = 1
      assertAdText(popup, "Default ad")
    }
  }

  private fun createGroupWithDescriptions(): DefaultActionGroup {
    return DefaultActionGroup(DescribedAction("First", "First description"), DescribedAction("Second", null))
  }

  private fun createStep(group: DefaultActionGroup): ActionPopupStep {
    return ActionPopupStep.createActionsStep(
      null, group, SimpleDataContext.EMPTY_CONTEXT, ActionPlaces.PROJECT_WIDGET_POPUP,
      PresentationFactory(), Supplier { SimpleDataContext.EMPTY_CONTEXT },
      createOptions(false, false, false)
    ) as ActionPopupStep
  }

  private fun withPopup(step: ActionPopupStep, test: (ListPopupImpl) -> Unit) {
    val popup = ListPopupImpl(null, step)
    try {
      test(popup)
    }
    finally {
      Disposer.dispose(popup)
    }
  }

  private fun assertAdText(popup: ListPopupImpl, expected: String?) {
    val label = (popup.content.layout as BorderLayout).getLayoutComponent(BorderLayout.SOUTH) as JLabel?
    if (expected == null) {
      assertTrue(label == null || !label.isVisible, "The ad text must be hidden")
    }
    else {
      assertNotNull(label)
      assertTrue(label.isVisible, "The ad text must be visible")
      assertEquals(expected, StringUtil.removeHtmlTags(label.text).trim())
    }
  }

  private fun createStepWithSubmenus(vararg names: String): ActionPopupStep {
    val group = DefaultActionGroup()
    for (name in names) {
      val subGroup = DefaultActionGroup(name, true)
      subGroup.add(DumbAction(TextWithMnemonic.fromPlainText("Child")))
      group.add(subGroup)
    }
    return ActionPopupStep.createActionsStep(
      null, group, SimpleDataContext.EMPTY_CONTEXT, ActionPlaces.PROJECT_WIDGET_POPUP,
      PresentationFactory(), Supplier { SimpleDataContext.EMPTY_CONTEXT },
      createOptions(false, false, false)
    ) as ActionPopupStep
  }

  private fun testActionPresentation(textWithMnemonic: TextWithMnemonic, expectedText: String, options: ActionPopupOptions) {
    val group = DefaultActionGroup()
    group.add(DumbAction(textWithMnemonic))

    val presentationFactory = PresentationFactory()
    val dataContext: DataContext = SimpleDataContext.EMPTY_CONTEXT
    val step = ActionPopupStep.createActionsStep(null, group, dataContext, ActionPlaces.PROJECT_WIDGET_POPUP, presentationFactory,
                                                 Supplier { dataContext }, options)
    val popup = JBPopupFactory.getInstance().createListPopup(step) as ListPopupImpl
    val renderer = popup.list.cellRenderer.getListCellRendererComponent(popup.list, popup.list.model.getElementAt(0), 0, true, false) as GroupedElementsRenderer.MyComponent
    val text = (renderer.renderer as PopupListElementRenderer<*>).textInTests

    assertEquals(expectedText, text, "Options: ${options.showNumbers()}, ${options.useAlphaAsNumbers()}, ${options.honorActionMnemonics()}")
  }
}

/**
 * An unshown popup has no search field, so [type] mirrors `SpeedSearch.update()` without the field updates.
 */
private class FilterablePopup(step: ActionPopupStep) : ListPopupImpl(null, step) {
  val child: WizardPopup? get() = myChild

  fun type(pattern: String) {
    speedSearch.updatePattern(pattern)
    onSpeedSearchPatternChanged()
  }

  override fun updateSpeedSearchColors(error: Boolean) {}
}

private class DumbAction(textWithMnemonic: TextWithMnemonic) : AnAction() {
  init {
    templatePresentation.setTextWithMnemonic { textWithMnemonic }
  }

  override fun actionPerformed(e: AnActionEvent) {
  }
}

private class DescribedAction(text: String, description: String?) : AnAction(text, description, null) {
  override fun actionPerformed(e: AnActionEvent) {
  }
}

private fun createOptions(showNumbers: Boolean, useAlphaAsNumbers: Boolean, honorActionMnemonics: Boolean): ActionPopupOptions {
  return ActionPopupOptions.forStepAndItems(showNumbers, useAlphaAsNumbers, true, honorActionMnemonics, false, null, 0)
}

private class HeadlessRootPaneContainer : Component(), RootPaneContainer {
  private val rootPane: JRootPane = JRootPane()
  override fun getRootPane(): JRootPane = rootPane

  override fun setContentPane(contentPane: Container?) = Unit
  override fun getContentPane(): Container? = rootPane.getContentPane()

  override fun setLayeredPane(layeredPane: JLayeredPane?) = Unit
  override fun getLayeredPane(): JLayeredPane? = rootPane.getLayeredPane()

  override fun setGlassPane(glassPane: Component?) = Unit
  override fun getGlassPane(): Component? = rootPane.glassPane
}
