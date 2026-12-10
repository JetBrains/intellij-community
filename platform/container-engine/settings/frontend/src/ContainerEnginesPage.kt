// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.containerEngine.settings.shared.EngineInspectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsDto
import com.intellij.platform.containerEngine.settings.shared.EngineStatusDto
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.dsl.builder.text
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.Font
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent

private val LOG = logger<ContainerEnginesPage>()

// We chose 500 ms at random. It waits for the user to stop typing the path before the page inspects the engine again.
private const val PATH_EDIT_DELAY_MS = 500L

/** The width of the popup with the details of a failure, in unscaled pixels. */
private const val DETAILS_POPUP_WIDTH = 420

/** The height of the popup with the details of a failure, in unscaled pixels. */
private const val DETAILS_POPUP_HEIGHT = 120

/**
 * The Swing part of the Container Engines page: the list of the engines and the engine panel of the selected engine.
 *
 * The engine panel shows, from top to bottom:
 * - The check box "Detect the CLI automatically". It is on while the engine has no saved custom path.
 * - The CLI path field. While the check box is on, the field is disabled and shows the detected path.
 *   While the check box is off, the field is editable, starts with the detected path or the saved custom path, and has a Browse button.
 *   The Browse button chooses a file of the local file system.
 * - The table of the contexts (Docker) or the system connections (Podman). It is information only. See [ContextTable].
 * - The hint that tells how to change the current context.
 * - The status line: the warning icon, the cause sentence, and the Details link. The link is a focusable cell, and it shows
 *   only when the failure has details.
 *   The success state shows the number of containers.
 *
 * The page saves a custom path only while the check box is off and the path differs from the detected path.
 * An engine with the check box on has no saved path. The page inspects the engine again after each change of the check box and the path.
 * The design decisions are in `platform/container-engine/daemon/docs/containers-target-ux.md`.
 *
 * [EngineSettingsModel] holds the edits. The page renders them after each change. The page lives on the UI thread.
 * The page reads and changes the engine state only through [api]. The page does not wait for the API on the UI thread.
 * The only exception is [apply]: it waits for the save under a modal progress, as the Settings dialog needs the result.
 * [scope] owns the reads and the inspections. The owner cancels it when the page goes away.
 */
internal class ContainerEnginesPage(
  private val scope: CoroutineScope,
  private val api: suspend () -> ContainerEngineSettingsApi = { ContainerEngineSettingsApi.getInstance() },
) {
  private val modality = ModalityState.current().asContextElement()
  private val model = EngineSettingsModel()

  /** The last inspection of each engine. An engine has no entry before its first inspection ends. */
  private val inspections = HashMap<String, EngineInspectionDto>()

  /** The engines with an inspection that did not end. */
  private val checking = HashSet<String>()
  private val inspectionJobs = HashMap<String, Job>()
  private val listModel = CollectionListModel<EngineSettingsDto>()
  private val list = JBList(listModel)
  private val detailHolder = DetailHolder().apply { border = JBUI.Borders.empty(5, 10) }
  private var detail: Detail? = null
  private var updatingList = false

  val component: JComponent

  init {
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    list.emptyText.clear()
    list.cellRenderer = listCellRenderer<EngineSettingsDto> {
      icon(engineIcon(value.providerId))
      text(value.displayName)
      if (isCliMissing(inspections[value.providerId]?.status)) {
        text(ContainerEngineSettingsBundle.message("row.cli.not.found")) { foreground = greyForeground }
      }
    }
    list.addListSelectionListener { event ->
      if (!updatingList && !event.valueIsAdjusting) {
        val providerId = list.selectedValue?.providerId
        if (providerId != detail?.providerId) showDetail(providerId)
      }
    }
    component = createPageSplitter(ScrollPaneFactory.createScrollPane(list, true), DetailScrollPane(detailHolder))
  }

  val isModified: Boolean
    get() = model.isModified

  /** Reads the engines, shows them, and inspects each of them. */
  fun start() {
    scope.launch {
      val engines = try {
        api().engines()
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.warn("The page did not read the engines", e)
        null
      }
      withContext(Dispatchers.UI + modality) {
        if (engines != null) showEngines(engines) else showLoadFailure()
      }
    }
  }

  /**
   * Saves the custom paths and shows them as saved.
   *
   * @throws ConfigurationException when the store does not save the paths. The edits stay then.
   */
  @Throws(ConfigurationException::class)
  fun apply() {
    val customExecutables = model.customExecutables()
    val title = ContainerEngineSettingsBundle.message("save.progress.title")
    runWithModalProgressBlocking(ModalTaskOwner.component(component), title) {
      saveChanges(customExecutables) { api().saveCustomExecutables(it) }
    }
    model.onSaved(customExecutables)
    detail?.render()
  }

  /**
   * Drops the edits. The page shows the saved paths.
   * An engine whose custom path changes by the reset is inspected again, and the call cancels the inspection of the dropped path.
   */
  fun reset() {
    val before = model.rows.associate { it.providerId to model.customExecutable(it.providerId) }
    model.reset()
    showDetail(detail?.providerId)
    for (engine in model.rows) {
      if (model.customExecutable(engine.providerId) != before[engine.providerId]) startInspection(engine.providerId, 0)
    }
  }

  /** Shows the error of a failed read. The engine panel shows no text then. */
  internal fun showLoadFailure() {
    list.emptyText.setText(ContainerEngineSettingsBundle.message("error.load.failed"), SimpleTextAttributes.ERROR_ATTRIBUTES)
  }

  /** Shows [engines] and inspects each of them. The selected engine stays selected, else the first engine is selected. */
  internal fun showEngines(engines: List<EngineSettingsDto>) {
    list.emptyText.clear()
    model.load(engines)
    val selected = (detail?.providerId ?: list.selectedValue?.providerId).takeIf { id -> engines.any { it.providerId == id } }
                   ?: engines.firstOrNull()?.providerId
    updatingList = true
    try {
      listModel.replaceAll(engines)
      val index = engines.indexOfFirst { it.providerId == selected }
      if (index >= 0) list.selectedIndex = index else list.clearSelection()
    }
    finally {
      updatingList = false
    }
    showDetail(selected)
    for (engine in engines) startInspection(engine.providerId, 0)
  }

  /** Shows [inspection] as the last inspection of [providerId]. */
  internal fun showInspection(providerId: String, inspection: EngineInspectionDto) {
    checking.remove(providerId)
    inspections[providerId] = inspection
    model.onInspected(providerId, inspection.detectedExecutable)
    list.repaint()
    detail?.takeIf { it.providerId == providerId }?.render()
  }

  /**
   * Inspects the engine [providerId] with its custom path after [delayMillis], and cancels the inspection that runs for it.
   * The page shows the last inspection of the engine until the new inspection ends.
   */
  private fun startInspection(providerId: String, delayMillis: Long) {
    inspectionJobs.remove(providerId)?.cancel()
    val customExecutable = model.customExecutable(providerId)
    checking += providerId
    detail?.takeIf { it.providerId == providerId }?.renderStatus()
    inspectionJobs[providerId] = scope.launch(modality) {
      delay(delayMillis)
      var failure: EngineStatusDto? = null
      val inspection = try {
        api().inspect(providerId, customExecutable)
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.warn("The inspection of $providerId failed", e)
        failure = cliFailure(e)
        null
      }
      withContext(Dispatchers.UI) {
        if (inspection != null) showInspection(providerId, inspection) else showInspectionFailure(providerId, checkNotNull(failure))
      }
    }
  }

  /**
   * Shows [status] of a failed call as the status of [providerId].
   * The detected path and the contexts stay as the last inspection has them.
   */
  private fun showInspectionFailure(providerId: String, status: EngineStatusDto) {
    val previous = inspections[providerId]
    showInspection(providerId, EngineInspectionDto(previous?.detectedExecutable, previous?.contexts.orEmpty(), status))
  }

  private fun showDetail(providerId: String?) {
    val engine = providerId?.let(model::row)
    if (engine == null) {
      detail = null
      detailHolder.showPlaceholder()
      return
    }
    val shown = Detail(engine)
    detail = shown
    detailHolder.showDetail(shown.panel)
    shown.render()
  }

  /**
   * Shows the details of [problem] in a popup under [owner], see [detailsPopupLocation].
   * The right edge of the popup is on the right edge of [owner].
   * The text area is read-only, selectable, monospaced, and wraps long lines.
   */
  private fun showProblem(problem: EngineProblemDto, owner: JComponent) {
    val area = JBTextArea(problemDetails(problem).joinToString("\n")).apply {
      isEditable = false
      lineWrap = true
      wrapStyleWord = true
      font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
      border = JBUI.Borders.empty(4)
      accessibleContext.accessibleName = ContainerEngineSettingsBundle.message("status.details")
    }
    val scroll = ScrollPaneFactory.createScrollPane(area).apply {
      preferredSize = Dimension(JBUI.scale(DETAILS_POPUP_WIDTH), JBUI.scale(DETAILS_POPUP_HEIGHT))
    }
    val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(scroll, area)
      .setRequestFocus(true)
      .setResizable(true)
      .setMovable(true)
      .createPopup()
    popup.show(RelativePoint(owner, detailsPopupLocation(owner.size, popup.content.preferredSize)))
  }

  /** The engine panel of one engine: the check box and the CLI path field, the contexts, and the status line. */
  private inner class Detail(engine: EngineSettingsDto) {
    val providerId: String = engine.providerId
    private val texts = contextTexts(providerId)
    private val contexts = ContextTable(texts.title, texts.current)
    private val statusIcon = JBLabel()
    private lateinit var statusPane: JEditorPane
    private val detailsLink = ActionLink(ContainerEngineSettingsBundle.message("status.details")) { event ->
      showDetails(event.source as JComponent)
    }
    private lateinit var autoDetect: JBCheckBox
    private lateinit var pathEditor: TextFieldWithBrowseButton
    private lateinit var hint: JEditorPane
    private var rendering = false

    private val field: JTextField get() = pathEditor.textField

    val panel: DialogPanel = panel {
      row {
        icon(engineIcon(providerId)).gap(RightGap.SMALL)
        label(engine.displayName).bold()
      }
      row {
        autoDetect = checkBox(ContainerEngineSettingsBundle.message("detail.cli.detect"))
          .selected(model.isAutoDetect(providerId))
          .component
      }
      row(ContainerEngineSettingsBundle.message("detail.cli.label")) {
        val descriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
          .withTitle(ContainerEngineSettingsBundle.message("detail.cli.browse.title", engine.displayName))
          .withEnvironmentRestricted(true)
          .withLocalFileSystem()
        val cell = textFieldWithBrowseButton(descriptor)
          .columns(COLUMNS_LARGE)
          .shrinkable()
          .comment(hintHtml(), MAX_LINE_LENGTH_WORD_WRAP)
        pathEditor = cell.component
        hint = cell.comment!!
      }
      row {
        label(texts.title).bold()
      }
      row {
        cell(contexts.scrollPane).align(AlignX.FILL).resizableColumn()
      }
      texts.hint?.let { hintText ->
        row {
          comment(hintText)
        }
      }
      row {
        cell(statusIcon).gap(RightGap.SMALL).align(AlignY.TOP)
        statusPane = text("", MAX_LINE_LENGTH_WORD_WRAP)
          .align(AlignX.FILL)
          .resizableColumn()
          .gap(RightGap.SMALL)
          .component
        cell(detailsLink).align(AlignY.TOP)
      }
    }

    init {
      (field as? JBTextField)?.emptyText?.text = ContainerEngineSettingsBundle.message("detail.cli.placeholder", engine.displayName)
      field.showCutText()
      field.accessibleContext.accessibleName = ContainerEngineSettingsBundle.message("detail.cli.label").removeSuffix(":")
      field.text = model.text(providerId)
      autoDetect.addActionListener {
        if (!rendering && model.setAutoDetect(providerId, autoDetect.isSelected)) {
          render()
          startInspection(providerId, 0)
        }
      }
      field.document.addDocumentListener(object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) {
          if (rendering || !model.setText(providerId, field.text)) return
          renderHint()
          startInspection(providerId, PATH_EDIT_DELAY_MS)
        }
      })
    }

    /** Shows the model and the last inspection. */
    fun render() {
      renderPathEditor()
      val inspection = inspections[providerId]
      contexts.update(inspection?.contexts.orEmpty())
      val isConnected = isConnected(inspection?.status)
      contexts.emptyText.text = if (isConnected) texts.empty.orEmpty() else ""
      contexts.scrollPane.isVisible = contexts.rowCount > 0 || (isConnected && texts.empty != null)
      renderStatus()
    }

    /** Shows the check box, the path, and the state of the field and of the Browse button. */
    private fun renderPathEditor() {
      rendering = true
      try {
        val isAuto = model.isAutoDetect(providerId)
        if (autoDetect.isSelected != isAuto) autoDetect.isSelected = isAuto
        val text = model.text(providerId)
        if (field.text != text) field.text = text
        pathEditor.isEnabled = !isAuto
        pathEditor.setButtonVisible(!isAuto)
      }
      finally {
        rendering = false
      }
      renderHint()
    }

    fun renderHint() {
      hint.text = hintHtml()
    }

    /**
     * Shows the status of the last inspection, or the busy text while an inspection runs.
     * A failed engine shows the warning icon, the cause sentence, and the Details link. The sentence wraps when the page is narrow.
     * The Details link shows only when the problem has details.
     */
    fun renderStatus() {
      val status = inspections[providerId]?.status.takeUnless { providerId in checking }
      val problem = status?.let(::problemOf)
      statusPane.text = HtmlChunk.text(statusText(status)).toString()
      detailsLink.isVisible = problem != null && problemDetails(problem).isNotEmpty()
      statusIcon.icon = when (status) {
        null -> AnimatedIcon.Default.INSTANCE
        is EngineStatusDto.CannotConnect -> AllIcons.General.Warning
        is EngineStatusDto.CliNotFound, is EngineStatusDto.Connected -> null
      }
      statusIcon.isVisible = statusIcon.icon != null
    }

    /** Shows the details of the last failure in a popup under [owner]. */
    fun showDetails(owner: JComponent) {
      val problem = inspections[providerId]?.status?.let(::problemOf)
      if (problem != null) showProblem(problem, owner)
    }

    /** The hint under the field. It shows only when the IDE finds no CLI, and it tells how to enter the path. */
    private fun hintHtml(): String {
      if (providerId !in inspections) return ""
      if (!isCliPathMissing(model.text(providerId), inspections[providerId]?.detectedExecutable)) return ""
      val key = if (model.isAutoDetect(providerId)) "detail.cli.hint.not.found.detect" else "detail.cli.hint.not.found"
      return ContainerEngineSettingsBundle.message(key)
    }
  }
}

/** Returns true when the inspection that gave [status] found no CLI. A null [status] is an inspection that did not end. */
private fun isCliMissing(status: EngineStatusDto?): Boolean =
  when (status) {
    null, is EngineStatusDto.Connected, is EngineStatusDto.CannotConnect -> false
    is EngineStatusDto.CliNotFound -> true
  }

private fun isConnected(status: EngineStatusDto?): Boolean =
  when (status) {
    null, is EngineStatusDto.CliNotFound, is EngineStatusDto.CannotConnect -> false
    is EngineStatusDto.Connected -> true
  }

/** Returns the problem of [status], or null when [status] is not a failure to connect. */
private fun problemOf(status: EngineStatusDto): EngineProblemDto? =
  when (status) {
    is EngineStatusDto.CannotConnect -> status.problem
    is EngineStatusDto.CliNotFound, is EngineStatusDto.Connected -> null
  }

private fun cliFailure(e: Throwable): EngineStatusDto =
  EngineStatusDto.CannotConnect(
    EngineProblemDto.Reason(
      ContainerEngineSettingsBundle.message("problem.cannot.check"), outputLines = listOfNotNull(e.message ?: e.javaClass.name),
    ),
  )
