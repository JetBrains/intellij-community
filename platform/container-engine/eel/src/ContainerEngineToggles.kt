// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.ui.ClickListener
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.OnOffButton
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.awt.Dimension
import java.awt.event.MouseEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The state of the switch of one engine with a CLI in the row of switches of a list of containers, see [engineToggles].
 * "Connect to Remote" and "File | Open" show the same row.
 *
 * @property providerId the ID of the provider of the engine.
 * @property name the engine name without its context, for example `Docker`. It is the text of the label of the switch.
 * @property isShown true when the list shows the engine. The switch is on then.
 * @property context the current context of the tool of the engine, or null when the engine has no context or the tool gave no answer.
 * The label and the switch of the row show it as their tooltip. The row shows no tooltip for a null context.
 */
@ApiStatus.Internal
data class EngineToggle(
  val providerId: EngineProviderId,
  val name: @NlsSafe String,
  val isShown: Boolean,
  val context: @NlsSafe String? = null,
)

/**
 * Returns one [EngineToggle] for each engine of [statuses], in the order of [statuses].
 * A status of an engine that an earlier status already names gives no second [EngineToggle].
 */
@ApiStatus.Internal
fun engineToggles(statuses: List<ContainerConnectionStatus>): List<EngineToggle> =
  statuses.distinctBy { it.providerId }.map { EngineToggle(it.providerId, it.engineName, isShown = !it.isHidden, context = it.context) }

/**
 * Returns the [EngineToggle] values of [statuses] with the live hidden set [hiddenEngines] in place of the hidden state of the statuses.
 * A status is as old as the last listing, so a click on a switch shows its result at once only through the live set.
 */
@ApiStatus.Internal
fun liveEngineToggles(statuses: List<ContainerConnectionStatus>, hiddenEngines: Set<EngineProviderId>): List<EngineToggle> =
  engineToggles(statuses).map { it.copy(isShown = it.providerId !in hiddenEngines) }

/**
 * Returns true when the row of switches shows: two or more engines have a CLI, or an engine with a CLI is hidden.
 * With one shown engine, a switch has no use. A hidden engine keeps its switch, so the user can show the engine again.
 */
@ApiStatus.Internal
fun showsEngineToggles(toggles: List<EngineToggle>): Boolean = toggles.size >= 2 || toggles.any { !it.isShown }

/** The gap between the label and the switch of one engine, unscaled. */
private const val ENGINE_LABEL_GAP = 4

/** The gap between the pairs of two engines, unscaled. */
private const val ENGINE_PAIR_GAP = 16

/**
 * Creates the row of on/off switches that hides and shows the engines, one pair of a label and a switch for each engine of [toggles].
 *
 * The label has the engine name. A selected switch means that the list shows the engine. Several switches can be selected.
 * A click on a switch or on its label calls [setShown] with the new state of the switch.
 * Each switch takes the focus in the normal tab order, and Space flips it.
 * The row shows the switches that [toggles] gave at its creation. Call [updateEngineToggleRow] to show a later result.
 *
 * Only this function and [updateEngineToggleRow] know the kind of the component, so a later change of the component changes only them.
 */
@ApiStatus.Internal
fun createEngineToggleRow(
  toggles: () -> List<EngineToggle>,
  setShown: (EngineProviderId, Boolean) -> Unit,
): JComponent = EngineToggleRowPanel(toggles, setShown).also { it.update() }

/**
 * Updates [row] from the switch states that [createEngineToggleRow] got. [row] is the result of that function.
 *
 * The selected state of each switch follows [EngineToggle.isShown]. The update does not call `setShown`.
 * The row keeps the component of an engine across updates. It adds or removes a pair only when the engines change.
 * So a switch that stays keeps the keyboard focus.
 */
@ApiStatus.Internal
fun updateEngineToggleRow(row: JComponent) {
  (row as? EngineToggleRowPanel)?.update()
}

/**
 * The logic of the switch of the engine [providerId]: it reads the live switch states and calls [setShown].
 * The class has no Swing code, so a test can check it.
 */
internal class EngineToggleBinding(
  private val providerId: EngineProviderId,
  private val toggles: () -> List<EngineToggle>,
  private val setShown: (EngineProviderId, Boolean) -> Unit,
) {
  /** Returns the live [EngineToggle] of the engine, or null when the engine has no CLI any more. */
  fun toggle(): EngineToggle? = toggles().firstOrNull { it.providerId == providerId }

  /** Returns true when the list shows the engine. */
  fun isSelected(): Boolean = toggle()?.isShown == true

  /** Shows the engine when [state] is true, and hides it otherwise. */
  fun select(state: Boolean) {
    setShown(providerId, state)
  }
}

/** The row of the pairs of a label and a switch, see [createEngineToggleRow]. */
private class EngineToggleRowPanel(
  private val toggles: () -> List<EngineToggle>,
  private val setShown: (EngineProviderId, Boolean) -> Unit,
) : JPanel() {
  private val pairs = LinkedHashMap<EngineProviderId, EnginePair>()

  init {
    layout = BoxLayout(this, BoxLayout.X_AXIS)
    isOpaque = false
    alignmentX = Component.LEFT_ALIGNMENT
  }

  /** Sets the pairs and the state of each switch from the live states. */
  fun update() {
    val current = toggles()
    var isChanged = false
    val goneIds = pairs.keys.filter { id -> current.none { it.providerId == id } }
    for (id in goneIds) {
      remove(pairs.remove(id)!!.panel)
      isChanged = true
    }
    current.forEachIndexed { index, toggle ->
      val pair = pairs.getOrPut(toggle.providerId) { EnginePair(EngineToggleBinding(toggle.providerId, toggles, setShown)) }
      pair.show(toggle, hasGap = index > 0)
      if (index >= componentCount || getComponent(index) !== pair.panel) {
        add(pair.panel, index)
        isChanged = true
      }
    }
    if (isChanged) {
      revalidate()
      repaint()
    }
  }
}

/** The label and the switch of one engine. [panel] holds both. */
private class EnginePair(binding: EngineToggleBinding) {
  private val engineSwitch = OnOffButton()
  private val label = JBLabel()

  val panel: JPanel = object : JPanel() {
    override fun getMaximumSize(): Dimension = preferredSize
  }

  init {
    engineSwitch.addActionListener { binding.select(engineSwitch.isSelected) }
    label.labelFor = engineSwitch
    object : ClickListener() {
      override fun onClick(event: MouseEvent, clickCount: Int): Boolean {
        engineSwitch.doClick()
        return true
      }
    }.installOn(label)
    panel.layout = BoxLayout(panel, BoxLayout.X_AXIS)
    panel.isOpaque = false
    panel.alignmentY = Component.CENTER_ALIGNMENT
    panel.add(label)
    panel.add(Box.createHorizontalStrut(JBUIScale.scale(ENGINE_LABEL_GAP)))
    panel.add(engineSwitch)
  }

  /** Sets the text, the tooltip, the accessible name and the state of the switch. A programmatic state change fires no action. */
  fun show(toggle: EngineToggle, hasGap: Boolean) {
    label.text = toggle.name
    val tooltip = toggle.context?.takeIf { it.isNotBlank() }
    label.toolTipText = tooltip
    engineSwitch.toolTipText = tooltip
    engineSwitch.accessibleContext.accessibleName = toggle.name
    if (engineSwitch.isSelected != toggle.isShown) engineSwitch.isSelected = toggle.isShown
    panel.border = if (hasGap) JBUI.Borders.emptyLeft(ENGINE_PAIR_GAP) else JBUI.Borders.empty()
  }
}
