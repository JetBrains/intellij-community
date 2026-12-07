// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.observable.properties.AtomicBooleanProperty
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.containerEngine.settings.shared.EngineProviderDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsStateDto
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.CommonActionsPanel
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBList
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.text
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.components.BorderLayoutPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.awt.event.ActionListener
import javax.swing.JComponent
import javax.swing.ListSelectionModel

private val LOG = logger<ContainerEnginesPage>()

private val NO_BREAK_SPACE = 0xA0.toChar()

/**
 * The Swing part of the Container Engines page: the connection list and the detail editor of the selected row.
 *
 * [EngineSettingsModel] holds the state. The page renders it after each change. The page lives on the UI thread.
 * The page reads and changes the engine state only through [ContainerEngineSettingsApi].
 * The page does not wait for the API on the UI thread.
 * The only exception is [apply]: it waits for the save under a modal progress, as the Settings dialog needs the result.
 * [scope] owns the discovery, the reads, and the background work of the detail editor. The owner cancels it when the page goes away.
 */
internal class ContainerEnginesPage(private val scope: CoroutineScope) {
  private val model = EngineSettingsModel()
  private val discovery = EngineDiscovery(scope) { accessEnvironment, providerId ->
    ContainerEngineSettingsApi.getInstance().discover(accessEnvironment, providerId)
  }
  private var providers: List<EngineProviderDto> = emptyList()
  private var environments: List<AccessEnvironmentDto> = emptyList()
  /** Increases with each [apply]. A read that started before an [apply] does not replace the saved connections. */
  private var applyCount = 0
  private val listModel = CollectionListModel<EngineRow>()
  private val list = JBList(listModel)
  private val detailHolder = DetailHolder().apply { border = JBUI.Borders.empty(5, 10) }
  private val noticeHolder = BorderLayoutPanel()
  private var detail: Detail? = null
  private var updatingList = false
  private var rowsKnown = false

  val component: JComponent

  init {
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    list.emptyText.text = ContainerEngineSettingsBundle.message("list.empty")
    list.cellRenderer = listCellRenderer<EngineRow> {
      val row = value
      val name = row.name.ifBlank { ContainerEngineSettingsBundle.message("row.unnamed") }
      icon(engineIcon(row.providerId))
      when (row) {
        is EngineRow.Saved -> text(name)
        is EngineRow.Draft -> text(name) { attributes = SimpleTextAttributes.REGULAR_ITALIC_ATTRIBUTES }
        is EngineRow.Detected -> text(name) { foreground = greyForeground }
      }
      model.tag(row, toolName(row.providerId))?.let { tag ->
        text(tag) { foreground = greyForeground }
      }
      if (!row.accessEnvironment.isLocal) {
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
      .setAddActionUpdater { canAdd() }
      .setRemoveAction { removeSelected() }
      .setRemoveActionUpdater { canRemove(list.selectedValue) }
      .disableUpDownActions()
      .createPanel()
    val detailScroll = DetailScrollPane(detailHolder)
    component = createPageSplitter(BorderLayoutPanel().addToCenter(decorated).addToBottom(noticeHolder), detailScroll)
    AddConnectionAction().registerCustomShortcutSet(CommonActionsPanel.getCommonShortcut(CommonActionsPanel.Buttons.ADD), detailScroll)
    renderEmptyState()
  }

  val isModified: Boolean
    get() = model.isModified

  /** Reads the saved connections, shows them, and starts the discovery in the local environment. */
  fun start() {
    renderList()
    load(::show)
  }

  /**
   * Saves the changes and shows the saved engine connections of the store.
   *
   * @throws ConfigurationException when a name is blank or when the store does not save the changes. The changes stay then.
   */
  @Throws(ConfigurationException::class)
  fun apply() {
    model.firstInvalid()?.let { invalid ->
      renderList(invalid, rebuildDetail = true)
      throw ConfigurationException(ContainerEngineSettingsBundle.message("error.name.blank"))
    }
    val changes = model.changes()
    val title = ContainerEngineSettingsBundle.message("save.progress.title")
    val connections = runWithModalProgressBlocking(ModalTaskOwner.component(component), title) {
      saveChanges(changes) { ContainerEngineSettingsApi.getInstance().save(it) }
    }
    model.onSaved(connections)
    applyCount++
    renderList(detail?.key?.let { changes.savedKeys[it] ?: it }, rebuildDetail = true)
  }

  fun reset() {
    val fallback = when (val row = detail?.key?.let(model::row)) {
      is EngineRow.Draft -> row.candidate?.let { EngineRowKey.Detected(it) }
      is EngineRow.Saved, is EngineRow.Detected -> row.key
      null -> null
    }
    model.reset()
    renderList(fallback, rebuildDetail = true)
    load(::show)
  }

  /**
   * Reads the state of the settings page, and gives it to [onLoaded] on the UI thread.
   * The page drops a state that it read before an [apply].
   * A failed read leaves the list empty, and the empty list tells that the read failed.
   */
  private fun load(onLoaded: (EngineSettingsStateDto) -> Unit) {
    val modality = ModalityState.current().asContextElement()
    val started = applyCount
    scope.launch {
      val state = try {
        ContainerEngineSettingsApi.getInstance().state()
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.warn("The page did not read the engine connections", e)
        null
      }
      withContext(Dispatchers.UI + modality) {
        when {
          started != applyCount -> Unit
          state != null -> onLoaded(state)
          else -> showLoadFailure()
        }
      }
    }
  }

  /** Shows the error of a failed read. The detail area shows no text then. */
  internal fun showLoadFailure() {
    list.emptyText.setText(ContainerEngineSettingsBundle.message("error.load.failed"), SimpleTextAttributes.ERROR_ATTRIBUTES)
    rowsKnown = false
    renderEmptyState()
  }

  /** Shows [state] and starts the discovery in the local environment, when it did not start before. */
  private fun show(state: EngineSettingsStateDto) {
    showState(state)
    localEnvironment()?.let(::startDiscovery)
  }

  /** Shows [state] without the discovery. */
  internal fun showState(state: EngineSettingsStateDto) {
    list.emptyText.text = ContainerEngineSettingsBundle.message("list.empty")
    providers = state.providers
    environments = state.accessEnvironments
    model.load(state.connections)
    rowsKnown = true
    renderList()
  }

  private fun localEnvironment(): AccessEnvironmentDto? = environments.firstOrNull { it.isLocal }

  private fun providerName(providerId: String): String = providers.firstOrNull { it.id == providerId }?.displayName ?: providerId

  private fun toolName(providerId: String): String? = providers.firstOrNull { it.id == providerId }?.toolName

  private fun startDiscovery(accessEnvironment: AccessEnvironmentDto) {
    val modality = ModalityState.current().asContextElement()
    discovery.start(accessEnvironment, providers.map { it.id }, model::onDiscoveryStarted) { environment, providerId, result ->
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
            comment(HtmlChunk.text(noticeText(problem)).toString())
          }
        }
      }
      noticeHolder.addToCenter(BorderLayoutPanel().withBorder(JBUI.Borders.empty(4, 8)).addToCenter(notices))
    }
    noticeHolder.revalidate()
    noticeHolder.repaint()
  }

  private fun noticeText(problem: DiscoveryProblem): @Nls String {
    val provider = providerName(problem.providerId)
    return if (problem.accessEnvironment.isLocal) {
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
      val target = defaultSelection(rows, selectKey)
      val index = rows.indexOfFirst { it.key == target }
      if (index >= 0) list.selectedIndex = index else list.clearSelection()
    }
    finally {
      updatingList = false
    }
    val selected = list.selectedValue?.key
    if (rebuildDetail || selected != detail?.key) showDetail(selected) else renderEmptyState()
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
    val row = key?.let(model::row)
    if (row != null) {
      val shown = Detail(row, scope.childScope("Container engine detail"))
      detail = shown
      detailHolder.showDetail(shown.panel)
    }
    else {
      renderEmptyState()
    }
  }

  /** Adds a connection with the shortcut of the Add button of the list, while the focus is in the detail area. */
  private inner class AddConnectionAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = canAdd()
    }

    override fun actionPerformed(e: AnActionEvent) {
      addDraft()
    }
  }

  private fun canAdd(): Boolean = providers.isNotEmpty() && localEnvironment() != null

  /**
   * Shows the placeholder of the detail area while no detail is shown.
   * The placeholder has no text until the page knows its rows.
   */
  private fun renderEmptyState() {
    if (detail != null) return
    detailHolder.showPlaceholder { emptyText ->
      if (rowsKnown) fillEmptyText(emptyText)
    }
  }

  /** Sets the text of the empty state. The link adds a connection, as the Add button of the list does. */
  private fun fillEmptyText(emptyText: StatusText) {
    val noRows = listModel.isEmpty
    if (noRows) emptyText.appendText(ContainerEngineSettingsBundle.message("detail.empty"))
    if (!canAdd()) return
    val link = ContainerEngineSettingsBundle.message("detail.empty.add")
    val onClick = ActionListener { addDraft() }
    if (noRows) {
      emptyText.appendLine(link, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, onClick)
    }
    else {
      emptyText.appendText(link, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, onClick)
    }
    val shortcut = KeymapUtil.getShortcutText(CommonActionsPanel.getCommonShortcut(CommonActionsPanel.Buttons.ADD))
    if (shortcut.isNotEmpty()) emptyText.appendText("${NO_BREAK_SPACE}$shortcut", SimpleTextAttributes.GRAYED_ATTRIBUTES)
  }

  private fun addDraft() {
    val provider = providers.firstOrNull() ?: return
    val local = localEnvironment() ?: return
    renderList(model.addDraft(provider.displayName, provider.id, local))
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

  /** Local, the environment of each open project when the page read its state, and [current]. The store can save each of them. */
  private fun environments(current: AccessEnvironmentDto): List<AccessEnvironmentDto> = (environments + current).distinct()

  /** The editor of one row. [key] changes when the user adds a detected candidate, and the editor stays. */
  private inner class Detail(row: EngineRow, val scope: CoroutineScope) {
    var key: EngineRowKey = row.key
    private val editable = AtomicBooleanProperty(isEditable(row))
    private val detected = AtomicBooleanProperty(!isEditable(row))
    private var section: EngineParameterSection? = null

    val panel: DialogPanel = panel {
      rowsRange {
        row(ContainerEngineSettingsBundle.message("detail.name.label")) {
          textField().text(row.name).columns(COLUMNS_MEDIUM).shrinkable()
            .applyToComponent { showCutText() }
            .onChanged {
              model.setName(key, it.text)
              renderList()
            }
        }
        row(ContainerEngineSettingsBundle.message("detail.environment.label")) {
          if (isManualDraft(row)) {
            comboBox(environments(row.accessEnvironment), textListCellRenderer<AccessEnvironmentDto?> { it?.name })
              .applyToComponent { selectedItem = row.accessEnvironment }
              .columns(COLUMNS_MEDIUM)
              .shrinkable()
              .onChanged { combo -> (combo.selectedItem as AccessEnvironmentDto?)?.let(::selectEnvironment) }
          }
          else {
            readOnlyText(row.accessEnvironment.name, COLUMNS_MEDIUM)
          }
        }
        row(ContainerEngineSettingsBundle.message("detail.engine.label")) {
          if (isManualDraft(row)) {
            comboBox(providers, listCellRenderer<EngineProviderDto?> {
              val provider = value
              if (provider != null) icon(engineIcon(provider.id))
              text(provider?.displayName ?: "")
            })
              .applyToComponent { selectedItem = providers.firstOrNull { it.id == row.providerId } }
              .columns(COLUMNS_MEDIUM)
              .shrinkable()
              .onChanged { combo -> (combo.selectedItem as EngineProviderDto?)?.let(::selectProvider) }
          }
          else {
            readOnlyText(providerName(row.providerId), COLUMNS_MEDIUM)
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

    private fun Row.readOnlyText(text: String, columns: Int) {
      textField().text(text).columns(columns).shrinkable().applyToComponent {
        isEditable = false
        showCutText()
      }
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

    private fun selectEnvironment(accessEnvironment: AccessEnvironmentDto) {
      model.setAccessEnvironment(key, accessEnvironment)
      startDiscovery(accessEnvironment)
      renderLater(key)
    }

    private fun selectProvider(provider: EngineProviderDto) {
      val current = model.row(key) ?: return
      if (current.providerId == provider.id) return
      val oldName = providers.firstOrNull { it.id == current.providerId }?.displayName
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
