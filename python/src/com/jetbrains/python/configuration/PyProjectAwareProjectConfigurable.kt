// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.UnnamedConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.jetbrains.python.configuration.interpreter.workspacePyProjectsOf
import com.jetbrains.python.icons.PythonIcons
import com.jetbrains.python.project.PyProject
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import java.awt.CardLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel

/**
 * A settings page with one configurable for each Python project, as [com.intellij.application.options.ModuleAwareProjectConfigurable]
 * has one for each module. It lists the projects of [workspacePyProjectsOf], with a candidate for each other module. One
 * project shows its configurable alone. More projects show a list of them and the configurable of the selected one. The
 * default project shows [createDefaultProjectConfigurable].
 *
 * Each configurable is created on its first display, and only a created one takes part in [isModified], [apply] and
 * [reset].
 */
@ApiStatus.Internal
abstract class PyProjectAwareProjectConfigurable<T : UnnamedConfigurable>(
  protected val project: Project,
  private val displayName: @NlsContexts.ConfigurableName String,
  private val helpTopic: @NonNls String?,
) : SearchableConfigurable, Configurable.NoScroll {
  /** The configurable of each project that the page has shown, and `null` for the default project. */
  private val configurables = LinkedHashMap<PyProject?, T>()

  /** The configurable of [pyProject]. */
  protected abstract fun createPyProjectConfigurable(pyProject: PyProject): T

  /** The configurable of the default project, or `null` to list its projects as for any other project. */
  protected open fun createDefaultProjectConfigurable(): T? = null

  /** Whether the page lists [pyProject]. */
  protected open fun isSuitableFor(pyProject: PyProject): Boolean = true

  override fun getDisplayName(): String = displayName

  override fun getHelpTopic(): String? = helpTopic

  override fun getId(): String = javaClass.name

  override fun createComponent(): JComponent? {
    // The platform can call it again without a dispose between. A configurable of the earlier component has no card here.
    disposeUIResources()
    if (project.isDefault) {
      val configurable = createDefaultProjectConfigurable()
      if (configurable != null) {
        configurables[null] = configurable
        return configurable.createComponent()
      }
    }
    val pyProjects = workspacePyProjectsOf(project, listsEveryModule = true).filter(::isSuitableFor)
    pyProjects.singleOrNull()?.let { only ->
      val configurable = createPyProjectConfigurable(only)
      configurables[only] = configurable
      return configurable.createComponent()
    }

    val layout = CardLayout()
    val cards = JPanel(layout)
    val list = JBList(CollectionListModel(pyProjects)).apply {
      selectionMode = ListSelectionModel.SINGLE_SELECTION
      cellRenderer = listCellRenderer {
        icon(PythonIcons.Python.PythonClosed)
        text(value.name)
      }
    }
    ListSpeedSearch.installOn(list) { it.name }
    list.addListSelectionListener {
      val selected = list.selectedValue ?: return@addListSelectionListener
      if (selected !in configurables) {
        val configurable = createPyProjectConfigurable(selected)
        cards.add(configurable.createComponent() ?: JPanel(), cardKey(selected))
        configurable.reset()
        configurables[selected] = configurable
      }
      layout.show(cards, cardKey(selected))
    }
    if (pyProjects.isNotEmpty()) list.selectedIndex = 0
    return Splitter(false, 0.25f).apply {
      firstComponent = JBScrollPane(list)
      secondComponent = cards
    }
  }

  override fun isModified(): Boolean = created().any { it.isModified }

  override fun apply() {
    created().forEach { it.apply() }
  }

  override fun reset() {
    created().forEach { it.reset() }
  }

  override fun disposeUIResources() {
    created().forEach { it.disposeUIResources() }
    configurables.clear()
  }

  private fun created(): Collection<T> = configurables.values

  /** The card of [pyProject]. Two projects have two base dirs, and a name can repeat between a project and a candidate. */
  private fun cardKey(pyProject: PyProject): String = "pyProject:${pyProject.baseDir}"
}
