// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.observable.properties.AtomicBooleanProperty
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBList
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.text
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.components.BorderLayoutPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import javax.swing.JComponent
import javax.swing.ListSelectionModel

/**
 * The Swing part of the Container Engines page: the connection list and the detail editor of the selected row.
 *
 * [EngineSettingsModel] holds the state. The page renders it after each change. The page lives on the UI thread.
 * [scope] owns the discovery and the background work of the detail editor. The owner cancels it when the page goes away.
 */
internal class ContainerEnginesPage(store: MutableEngineConnectionList, private val scope: CoroutineScope) {
  private val model = EngineSettingsModel(store)
  private val discovery = EngineDiscovery(scope) { providers() }
  private val listModel = CollectionListModel<EngineRow>()
  private val list = JBList(listModel)
  private val detailHolder = BorderLayoutPanel().withBorder(JBUI.Borders.empty(5, 10))
  private val noticeHolder = BorderLayoutPanel()
  private var detail: Detail? = null
  private var updatingList = false

  val component: JComponent

  init {
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    list.emptyText.text = ContainerEngineSettingsBundle.message("list.empty")
    list.cellRenderer = listCellRenderer<EngineRow> {
      val row = value
      val name = row.name.ifBlank { ContainerEngineSettingsBundle.message("row.unnamed") }
      when (row) {
        is EngineRow.Saved -> text(name)
        is EngineRow.Draft -> {
          text(name) { attributes = SimpleTextAttributes.REGULAR_ITALIC_ATTRIBUTES }
          text(ContainerEngineSettingsBundle.message("row.not.saved")) { foreground = greyForeground }
        }
        is EngineRow.Detected -> {
          text(name) { foreground = greyForeground }
          text(ContainerEngineSettingsBundle.message("row.detected")) { foreground = greyForeground }
        }
      }
      if (row.accessEnvironment != LocalEelDescriptor) {
        text(row.accessEnvironment.name) { foreground = greyForeground }
      }
    }
    list.addListSelectionListener { event ->
      if (!updatingList && !event.valueIsAdjusting) {
        val key = list.selectedValue?.key
        if (key != detail?.key) showDetail(key)
      }
    }
    val decorated = ToolbarDecorator.createDecorator(list)
      .setAddAction { addDraft() }
      .setAddActionUpdater { providers().isNotEmpty() }
      .setRemoveAction { removeSelected() }
      .setRemoveActionUpdater { canRemove(list.selectedValue) }
      .disableUpDownActions()
      .createPanel()
    component = OnePixelSplitter(false, "ContainerEngines.splitter.proportion", 0.3f).apply {
      firstComponent = BorderLayoutPanel().addToCenter(decorated).addToBottom(noticeHolder)
      secondComponent = ScrollPaneFactory.createScrollPane(detailHolder, true)
    }
  }

  val isModified: Boolean
    get() = model.isModified

  /** Shows the saved connections and starts the discovery in the local environment. */
  fun start() {
    renderList()
    startDiscovery(LocalEelDescriptor)
  }

  @Throws(ConfigurationException::class)
  fun apply() {
    model.firstInvalid()?.let { invalid ->
      renderList(invalid, rebuildDetail = true)
      throw ConfigurationException(ContainerEngineSettingsBundle.message("error.name.blank"))
    }
    val savedKeys = model.apply()
    renderList(detail?.key?.let { savedKeys[it] ?: it }, rebuildDetail = true)
  }

  fun reset() {
    val fallback = when (val row = detail?.key?.let(model::row)) {
      is EngineRow.Draft -> row.candidate?.let { EngineRowKey.Detected(it) }
      is EngineRow.Saved, is EngineRow.Detected -> row.key
      null -> null
    }
    model.reset()
    renderList(fallback, rebuildDetail = true)
  }

  private fun providers(): List<EngineProvider> = EngineProvider.EP_NAME.extensionList

  private fun startDiscovery(accessEnvironment: EelDescriptor) {
    val modality = ModalityState.current().asContextElement()
    discovery.start(accessEnvironment, model::onDiscoveryStarted) { environment, providerId, result ->
      withContext(Dispatchers.UI + modality) {
        model.onDiscovered(environment, providerId, result)
        renderList()
        renderNotices()
      }
    }
    renderNotices()
  }

  /** Shows a busy line while discovery runs, and one line for each provider whose discovery did not succeed. */
  private fun renderNotices() {
    noticeHolder.removeAll()
    val discovering = model.isDiscovering
    val problems = model.discoveryProblems
    if (discovering || problems.isNotEmpty()) {
      val notices = panel {
        if (discovering) {
          row {
            icon(AnimatedIcon.Default.INSTANCE).gap(RightGap.SMALL)
            comment(ContainerEngineSettingsBundle.message("discovery.running"))
          }
        }
        for (problem in problems) {
          row {
            icon(AllIcons.General.Warning).align(AlignY.TOP).gap(RightGap.SMALL)
            comment(HtmlChunk.text(problemText(problem)).toString())
          }
        }
      }
      noticeHolder.addToCenter(BorderLayoutPanel().withBorder(JBUI.Borders.empty(4, 8)).addToCenter(notices))
    }
    noticeHolder.revalidate()
    noticeHolder.repaint()
  }

  private fun problemText(problem: DiscoveryProblem): @Nls String {
    val provider = EngineProvider.find(problem.providerId)?.displayName ?: problem.providerId.value
    return if (problem.accessEnvironment == LocalEelDescriptor) {
      ContainerEngineSettingsBundle.message("discovery.problem", provider, problem.reason)
    }
    else {
      ContainerEngineSettingsBundle.message("discovery.problem.environment", provider, problem.accessEnvironment.name, problem.reason)
    }
  }

  private fun renderList(selectKey: EngineRowKey? = detail?.key, rebuildDetail: Boolean = false) {
    val rows = model.rows
    updatingList = true
    try {
      listModel.replaceAll(rows)
      val index = rows.indexOfFirst { it.key == selectKey }
      if (index >= 0) list.selectedIndex = index else list.clearSelection()
    }
    finally {
      updatingList = false
    }
    val selected = list.selectedValue?.key
    if (rebuildDetail || selected != detail?.key) showDetail(selected)
  }

  /** Rebuilds the detail editor after the current Swing event. A combo box of the old editor sends that event. */
  private fun renderLater(key: EngineRowKey) {
    val modality = ModalityState.current().asContextElement()
    scope.launch(Dispatchers.UI + modality) {
      renderList(key, rebuildDetail = true)
    }
  }

  private fun showDetail(key: EngineRowKey?) {
    detail?.scope?.cancel()
    detail = null
    detailHolder.removeAll()
    val row = key?.let(model::row)
    if (row != null) {
      val shown = Detail(row, scope.childScope("Container engine detail"))
      detail = shown
      detailHolder.addToCenter(shown.panel)
    }
    detailHolder.revalidate()
    detailHolder.repaint()
  }

  private fun addDraft() {
    val provider = providers().firstOrNull() ?: return
    renderList(model.addDraft(provider.displayName, provider.id, LocalEelDescriptor))
  }

  private fun removeSelected() {
    val key = list.selectedValue?.key ?: return
    val index = list.selectedIndex
    if (!model.remove(key)) return
    val rows = model.rows
    renderList(rows.getOrNull(index.coerceAtMost(rows.size - 1))?.key)
  }

  private fun canRemove(row: EngineRow?): Boolean = when (row) {
    is EngineRow.Saved, is EngineRow.Draft -> true
    is EngineRow.Detected, null -> false
  }

  /** Local, and the environment of each open project. A page can save only these kinds of access environment. */
  private fun environments(current: EelDescriptor): List<EelDescriptor> {
    val projects = ProjectManager.getInstance().openProjects.map { it.getEelDescriptor() }
    return (listOf(LocalEelDescriptor) + projects + current)
      .filter { it == LocalEelDescriptor || it is EelPathBoundDescriptor }
      .distinct()
  }

  /** The editor of one row. [key] changes when the user adds a detected candidate, and the editor stays. */
  private inner class Detail(row: EngineRow, val scope: CoroutineScope) {
    var key: EngineRowKey = row.key
    private val editable = AtomicBooleanProperty(isEditable(row))
    private val detected = AtomicBooleanProperty(!isEditable(row))
    private var section: EngineParameterSection? = null

    val panel: DialogPanel = panel {
      rowsRange {
        row(ContainerEngineSettingsBundle.message("detail.name.label")) {
          textField().text(row.name).columns(COLUMNS_LARGE).align(AlignX.FILL).onChanged {
            model.setName(key, it.text)
            renderList()
          }
        }
        row(ContainerEngineSettingsBundle.message("detail.environment.label")) {
          if (isManualDraft(row)) {
            comboBox(environments(row.accessEnvironment), textListCellRenderer<EelDescriptor?> { it?.name })
              .applyToComponent { selectedItem = row.accessEnvironment }
              .columns(COLUMNS_LARGE)
              .onChanged { combo -> (combo.selectedItem as EelDescriptor?)?.let(::selectEnvironment) }
          }
          else {
            readOnlyText(row.accessEnvironment.name)
          }
        }
        row(ContainerEngineSettingsBundle.message("detail.engine.label")) {
          if (isManualDraft(row)) {
            val providers = providers()
            comboBox(providers, textListCellRenderer<EngineProvider?> { it?.displayName })
              .applyToComponent { selectedItem = providers.firstOrNull { it.id == row.providerId } }
              .columns(COLUMNS_LARGE)
              .onChanged { combo -> (combo.selectedItem as EngineProvider?)?.let(::selectProvider) }
          }
          else {
            readOnlyText(EngineProvider.find(row.providerId)?.displayName ?: row.providerId.value)
          }
        }
        EngineParameterEditor.find(row.providerId)?.let { editor ->
          section = editor.createSection(this, EngineParameterContext(row.accessEnvironment, row.parameters, scope) {
            section?.let {
              model.setParameters(key, it.parameters())
              renderList()
            }
          })
        }
      }.enabledIf(editable)
      row {
        button(ContainerEngineSettingsBundle.message("detail.add.connection")) { adopt() }
      }.visibleIf(detected)
    }

    private fun Row.readOnlyText(text: String) {
      textField().text(text).columns(COLUMNS_LARGE).align(AlignX.FILL).applyToComponent { isEditable = false }
    }

    private fun adopt() {
      val candidateKey = when (val current = key) {
        is EngineRowKey.Detected -> current
        is EngineRowKey.Saved, is EngineRowKey.Draft -> return
      }
      val draftKey = model.adopt(candidateKey) ?: return
      key = draftKey
      editable.set(true)
      detected.set(false)
      renderList(draftKey)
    }

    private fun selectEnvironment(accessEnvironment: EelDescriptor) {
      model.setAccessEnvironment(key, accessEnvironment)
      startDiscovery(accessEnvironment)
      renderLater(key)
    }

    private fun selectProvider(provider: EngineProvider) {
      val current = model.row(key) ?: return
      if (current.providerId == provider.id) return
      val oldName = EngineProvider.find(current.providerId)?.displayName
      if (current.name == oldName || current.name.isBlank()) model.setName(key, provider.displayName)
      model.setProvider(key, provider.id)
      renderLater(key)
    }
  }
}

private fun isEditable(row: EngineRow): Boolean = when (row) {
  is EngineRow.Saved, is EngineRow.Draft -> true
  is EngineRow.Detected -> false
}

private fun isManualDraft(row: EngineRow): Boolean = when (row) {
  is EngineRow.Draft -> row.candidate == null
  is EngineRow.Saved, is EngineRow.Detected -> false
}
