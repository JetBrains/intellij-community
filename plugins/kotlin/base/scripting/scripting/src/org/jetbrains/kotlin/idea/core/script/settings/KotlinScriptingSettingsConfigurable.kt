// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.settings

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.setToolTipText
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.setEmptyState
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBList
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.IntelliJSpacingConfiguration
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.dsl.gridLayout.UnscaledGapsY
import com.intellij.ui.table.TableView
import com.intellij.util.ui.JBUI
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.configuration.KOTLIN_SCRIPTING_SETTINGS_ID
import org.jetbrains.kotlin.idea.core.script.KotlinBaseScriptingBundle
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.core.script.statistics.KotlinScriptingSettingsCollector
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.event.ListDataEvent
import javax.swing.event.ListDataListener

private const val MAX_VISIBLE_LIST_ROWS: Int = 4

private val reloadDisabledTooltip: HtmlChunk
    get() = HtmlChunk.text(KotlinBaseScriptingBundle.message("script.definitions.reload.disabled.tooltip"))

internal const val DISCOVERY_DOCUMENTATION_URL: String = "https://kotlinlang.org/docs/custom-script-deps-tutorial.html"

/** The clean state of a page that shows nothing yet. */
private fun emptySnapshot(): ScriptDefinitionsSnapshot = ScriptDefinitionsSnapshot(emptyList(), emptyList(), emptyList())

/**
 * The settings page owns its scroll pane, so the page always takes the width of the viewport. A wider
 * page would push the Reload button past the right edge.
 */
internal class KotlinScriptingSettingsConfigurable(val project: Project) : SearchableConfigurable, Configurable.NoScroll,
                                                                         Configurable.NoMargin {

    private var appliedSnapshot = emptySnapshot()

    /**
     * The platform can create the page on a background thread, and calls [createComponent] on the EDT.
     * Each Swing component of the page and each model it listens to therefore starts in [createComponent].
     */
    private lateinit var tableView: TableView<ScriptDefinitionTableModel>
    private lateinit var definitionClassesModel: CollectionListModel<String>
    private lateinit var classpathModel: CollectionListModel<String>
    private lateinit var definitionClassesList: JBList<String>
    private lateinit var classpathList: JBList<String>
    private lateinit var reloadButton: JButton
    private lateinit var reloadButtonPanel: Wrapper

    override fun createComponent(): JComponent {
        appliedSnapshot = emptySnapshot()
        tableView = createTableView()
        definitionClassesModel = CollectionListModel()
        classpathModel = CollectionListModel()
        definitionClassesList = createDefinitionList(
            definitionClassesModel,
            ListSelectionModel.SINGLE_SELECTION,
            KotlinBaseScriptingBundle.message("manual.loading.definition.classes.empty"),
        )
        classpathList = createDefinitionList(
            classpathModel,
            ListSelectionModel.MULTIPLE_INTERVAL_SELECTION,
            KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.empty"),
        )
        reloadButton = JButton(
            KotlinBaseScriptingBundle.message("script.definitions.reload.button"), AllIcons.Actions.Refresh
        ).apply {
            addActionListener { reloadDefinitions() }
        }
        reloadButtonPanel = Wrapper(reloadButton).apply {
            setToolTipText(reloadDisabledTooltip)
        }

        val definitionClassesPanel: JComponent = ToolbarDecorator.createDecorator(definitionClassesList)
            .setAddAction { addDefinitionClass() }
            .setEditAction { editDefinitionClass() }
            .disableUpDownActions()
            .createPanel()

        val classpathPanel: JComponent = ToolbarDecorator.createDecorator(classpathList)
            .setAddAction { addClasspathEntries(chooseJars()) }
            .setAddActionName(KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.add.jar"))
            .addExtraAction(AddClasspathDirectoryAction())
            .setEditAction { editClasspathEntry() }
            .disableUpDownActions()
            .createPanel()

        val panel = panel {
            customizeSpacingConfiguration(object : IntelliJSpacingConfiguration() {
                override val verticalComponentGap: Int = 0
            }) {
                row {
                    text(KotlinBaseScriptingBundle.message("script.definitions.discovery.explanation")) {
                        BrowserUtil.browse(DISCOVERY_DOCUMENTATION_URL)
                    }.resizableColumn()
                    cell(reloadButtonPanel).align(AlignX.RIGHT).align(AlignY.CENTER)
                }.customize(UnscaledGapsY(top = 8))
                row {
                    cell(ToolbarDecorator.createDecorator(tableView).disableAddAction().disableRemoveAction().createPanel())
                        .align(Align.FILL)
                }.customize(UnscaledGapsY(top = 12))
                row {
                    comment(KotlinBaseScriptingBundle.message("script.definitions.precedence.comment"))
                }.customize(UnscaledGapsY(top = 8))

                group(KotlinBaseScriptingBundle.message("manual.loading.title"), indent = false) {
                    definitionField(
                        KotlinBaseScriptingBundle.message("manual.loading.definition.classes"),
                        KotlinBaseScriptingBundle.message("manual.loading.definition.classes.hint"),
                        definitionClassesPanel,
                    )
                    definitionField(
                        KotlinBaseScriptingBundle.message("manual.loading.definition.classpath"),
                        KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.hint"),
                        classpathPanel,
                    )
                }.customize(UnscaledGapsY(top = 24))
            }
        }


        // The margin that the settings dialog gives a GridLayout page it scrolls itself.
        panel.border = JBUI.Borders.empty(5, 16, 10, 16)

        installDirtyListeners()
        bindCompactHeight(definitionClassesList, definitionClassesModel, definitionClassesPanel)
        bindCompactHeight(classpathList, classpathModel, classpathPanel)
        return ScrollPaneFactory.createScrollPane(ViewportWidthPanel(panel), true)
    }

    override fun reset() {
        showSnapshot(readSnapshot() ?: return)
    }

    override fun apply() {
        if (!isModified()) return

        tableView.stopEditing()
        val edited = currentSnapshot()
        reportChanges(edited)
        KotlinScriptingSettings.getInstance(project).update { edited.toSettingsState() }
        showSnapshot(readSnapshot() ?: edited)

        KotlinScriptService.getInstance(project).scheduleReloadOutdatedOpenScripts()
    }

    private fun reportChanges(edited: ScriptDefinitionsSnapshot) {
        val before = appliedSnapshot.definitions.map { it.id }
        val after = edited.definitions.map { it.id }
        if (before != after && before.toSet() == after.toSet()) {
            KotlinScriptingSettingsCollector.logDefinitionsReordered(project)
        }

        val addedClasses = (edited.definitionClasses - appliedSnapshot.definitionClasses.toSet()).size
        val addedClasspath = (edited.classpath - appliedSnapshot.classpath.toSet()).size
        if (addedClasses > 0 || addedClasspath > 0) {
            KotlinScriptingSettingsCollector.logManualDefinitionsAdded(project, addedClasses, addedClasspath)
        }
    }

    override fun isModified(): Boolean = currentSnapshot() != appliedSnapshot

    override fun getDisplayName(): String = KotlinBundle.message("script.name.kotlin.scripting")

    override fun getId(): String = KOTLIN_SCRIPTING_SETTINGS_ID

    private fun reloadDefinitions() {
        KotlinScriptingSettingsCollector.logDefinitionsReloaded(project)
        ScriptDefinitionProviderImpl.getInstance(project).scheduleLoading()

        val modality = ModalityState.stateForComponent(reloadButton)
        KotlinScriptService.getInstance(project).scheduleReloadOutdatedOpenScripts().invokeOnCompletion { failure ->
            if (failure != null) return@invokeOnCompletion
            ApplicationManager.getApplication().invokeLater({
                showReloadDoneBalloon()
                showSnapshot(readSnapshot() ?: return@invokeLater)
            }, modality, project.disposed)
        }
    }

    @Suppress("SplitModeApiUsage")
    private fun showReloadDoneBalloon() {
        JBPopupFactory.getInstance()
            .createHtmlTextBalloonBuilder(
                KotlinBaseScriptingBundle.message("script.definitions.reload.done"),
                MessageType.INFO,
                null,
            )
            .setFadeoutTime(3000)
            .createBalloon()
            .show(RelativePoint.getSouthOf(reloadButton), Balloon.Position.below)
    }

    private fun readSnapshot(): ScriptDefinitionsSnapshot? =
        underModalProgress(KotlinBaseScriptingBundle.message("looking.for.script.definitions.in.classpath")) {
            ScriptDefinitionProviderImpl.getInstance(project).awaitLoading()
            readScriptDefinitionsSnapshot(project)
        }

    private fun underModalProgress(
        @NlsContexts.ModalProgressTitle title: String,
        read: suspend () -> ScriptDefinitionsSnapshot,
    ): ScriptDefinitionsSnapshot? = try {
        runWithModalProgressBlocking(ModalTaskOwner.project(project), title, TaskCancellation.cancellable()) { read() }
    } catch (e: Throwable) {
        rethrowControlFlowException(e)
        thisLogger().error(e)
        Messages.showErrorDialog(
            project,
            KotlinBaseScriptingBundle.message("script.definitions.reload.failed"),
            KotlinBaseScriptingBundle.message("script.definitions.reload.failed.title"),
        )
        null
    }

    private fun showSnapshot(snapshot: ScriptDefinitionsSnapshot) {
        tableView.stopEditing()

        tableView.listTableModel.items = snapshot.definitions.map { it.copy() }
        tableView.visibleRowCount = snapshot.definitions.size
        tableView.tableViewModel.fireTableDataChanged()

        definitionClassesModel.replaceAll(snapshot.definitionClasses)
        classpathModel.replaceAll(snapshot.classpath)

        appliedSnapshot = snapshot.detached()
        updateReloadAvailability()
    }

    private fun currentSnapshot(): ScriptDefinitionsSnapshot = ScriptDefinitionsSnapshot(
        tableView.items.map { it.copy() },
        definitionClassesModel.items.toList(),
        classpathModel.items.toList(),
    )

    private fun ScriptDefinitionsSnapshot.detached(): ScriptDefinitionsSnapshot = copy(definitions = definitions.map { it.copy() })

    private fun installDirtyListeners() {
        tableView.listTableModel.addTableModelListener { updateReloadAvailability() }

        val listListener = object : ListDataListener {
            override fun intervalAdded(e: ListDataEvent) = updateReloadAvailability()
            override fun intervalRemoved(e: ListDataEvent) = updateReloadAvailability()
            override fun contentsChanged(e: ListDataEvent) = updateReloadAvailability()
        }
        definitionClassesModel.addListDataListener(listListener)
        classpathModel.addListDataListener(listListener)
    }

    private fun updateReloadAvailability() {
        val clean = !isModified()
        reloadButton.isEnabled = clean
        // An enabled button needs no reason, so the text goes away with the disabled state.
        reloadButton.setToolTipText(if (clean) null else reloadDisabledTooltip)
    }

    private fun bindCompactHeight(list: JBList<String>, model: CollectionListModel<String>, panel: JComponent) {
        fun refresh() {
            list.visibleRowCount = (model.size + 1).coerceIn(1, MAX_VISIBLE_LIST_ROWS)
            panel.preferredSize = null
            panel.maximumSize = Dimension(Int.MAX_VALUE, panel.preferredSize.height)
            panel.revalidate()
        }

        model.addListDataListener(object : ListDataListener {
            override fun intervalAdded(e: ListDataEvent) = refresh()
            override fun intervalRemoved(e: ListDataEvent) = refresh()
            override fun contentsChanged(e: ListDataEvent) = refresh()
        })
        refresh()
    }

    private fun Panel.definitionField(
        @NlsContexts.Label labelText: String,
        @NlsContexts.DetailedDescription hintText: String,
        editor: JComponent,
    ) {
        row {
            label(labelText).customize(UnscaledGaps(right = 8))
            comment(hintText).resizableColumn()
        }.customize(UnscaledGapsY(top = 16))
        row { cell(editor).align(AlignX.FILL) }.customize(UnscaledGapsY(top = 4))
    }

    private fun createTableView(): TableView<ScriptDefinitionTableModel> = TableView(ScriptDefinitionTable(mutableListOf())).apply {
        // A header and a column grid read as a spreadsheet. A definition row carries its own detail.
        tableHeader = null
        showVerticalLines = false
        rowHeight = JBUI.scale(DEFINITION_ROW_HEIGHT)
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        setEmptyState(KotlinBundle.message("status.text.no.definitions"))
        emptyText.isShowAboveCenter = false
    }

    private fun createDefinitionList(
        model: CollectionListModel<String>,
        selectionMode: Int,
        @NlsContexts.StatusText emptyState: String,
    ): JBList<String> = JBList(model).apply {
        this.selectionMode = selectionMode
        cellRenderer = definitionListRenderer()
        setEmptyState(emptyState)
        emptyText.isShowAboveCenter = false
    }

    private fun definitionListRenderer(): DefaultListCellRenderer = object : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
        ): Component = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus).apply {
            (this as JComponent).border = JBUI.Borders.empty(2, DEFINITION_ROW_LEFT_INSET)
        }
    }

    private fun addDefinitionClass() {
        val fqn = askForDefinitionClass(null) ?: return
        definitionClassesModel.add(fqn)
        definitionClassesList.selectedIndex = definitionClassesModel.size - 1
    }

    private fun editDefinitionClass() {
        val index = definitionClassesList.selectedIndex
        if (index < 0) return
        val edited = askForDefinitionClass(definitionClassesModel.getElementAt(index)) ?: return
        definitionClassesModel.setElementAt(edited, index)
    }

    private fun askForDefinitionClass(initial: String?): String? = Messages.showInputDialog(
        project,
        KotlinBaseScriptingBundle.message("manual.loading.definition.classes.dialog.label"),
        KotlinBaseScriptingBundle.message("manual.loading.definition.classes.dialog.title"),
        null,
        initial,
        InputValidatorEx { input ->
            val value = input.trim()
            when {
                value.isEmpty() -> KotlinBaseScriptingBundle.message("manual.loading.definition.classes.error.blank")
                value != initial && definitionClassesModel.items.contains(value) ->
                    KotlinBaseScriptingBundle.message("manual.loading.definition.classes.error.duplicate")

                else -> null
            }
        },
    )?.trim()?.takeIf { it.isNotEmpty() }

    private inner class AddClasspathDirectoryAction : DumbAwareAction(
        KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.add.directory"),
        null,
        AllIcons.Nodes.Folder,
    ) {
        override fun actionPerformed(e: AnActionEvent) {
            addClasspathEntries(chooseDirectories())
        }
    }

    private fun chooseJars(): Array<VirtualFile> {
        val descriptor = FileChooserDescriptor(false, false, true, true)
            .withTitle(KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.chooser.jar.title"))
        return FileChooser.chooseFiles(descriptor, project, null)
    }

    private fun chooseDirectories(): Array<VirtualFile> {
        val descriptor = FileChooserDescriptorFactory.multiDirs()
            .withTitle(KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.chooser.directory.title"))
        return FileChooser.chooseFiles(descriptor, project, null)
    }

    private fun addClasspathEntries(files: Array<VirtualFile>) {
        for (file in files) {
            val entry = VfsUtil.getLocalFile(file).presentableUrl
            if (!classpathModel.items.contains(entry)) {
                classpathModel.add(entry)
            }
        }
    }

    private fun editClasspathEntry() {
        val index = classpathList.selectedIndex
        if (index < 0) return
        val edited = Messages.showInputDialog(
            project,
            KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.dialog.label"),
            KotlinBaseScriptingBundle.message("manual.loading.definition.classpath.dialog.title"),
            null,
            classpathModel.getElementAt(index),
            null,
        )?.trim()?.takeIf { it.isNotEmpty() } ?: return
        classpathModel.setElementAt(edited, index)
    }
}

/** Takes the width of the viewport, so the content wraps instead of scrolling sideways. Below its minimum it scrolls. */
private class ViewportWidthPanel(content: JComponent) : JPanel(BorderLayout()), Scrollable {
    init {
        add(content)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)

    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width

    override fun getScrollableTracksViewportWidth(): Boolean = (parent?.width ?: 0) >= minimumSize.width

    override fun getScrollableTracksViewportHeight(): Boolean = false
}
