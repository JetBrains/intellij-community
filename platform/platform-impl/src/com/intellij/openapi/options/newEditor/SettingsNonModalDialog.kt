// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.options.newEditor

import com.intellij.CommonBundle
import com.intellij.diagnostic.LoadingState
import com.intellij.ide.HelpTooltip
import com.intellij.ide.IdeBundle
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.idea.ActionsBundle
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.plugins.newui.EventHandler
import com.intellij.internal.statistic.eventLog.getUiEventLogger
import com.intellij.openapi.MnemonicHelper
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationBundle
import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.help.HelpManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.ex.ConfigurableWrapper
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.VetoableProjectManagerListener
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ExitActionType
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.NonModalWindowWrapper
import com.intellij.openapi.ui.OnePixelDivider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.ClientProperty
import com.intellij.ui.SearchTextField
import com.intellij.ui.UIBundle
import com.intellij.ui.border.CustomLineBorder
import com.intellij.ui.components.JBLoadingPanel
import com.intellij.ui.components.panels.NonOpaquePanel
import com.intellij.ui.mac.touchbar.Touchbar
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.DialogUtil
import com.intellij.util.ui.GridBag
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.EventQueue
import java.awt.GridBagLayout
import java.awt.Window
import java.awt.event.ActionEvent
import java.awt.event.WindowEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.Box
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.RootPaneContainer
import javax.swing.UIManager
import javax.swing.border.CompoundBorder

/**
 * Non-modal settings window.
 *
 * Supports two modes, toggled via the pin button in the history toolbar:
 * - **Float mode** (pin ON): a non-modal [javax.swing.JDialog] owned by the IDE frame. Stays above the IDE
 *   via Java's window-ownership chain — no `isAlwaysOnTop` required, works on Linux, and modal
 *   dialogs (e.g., "New Project") appear above it naturally. No OS minimize button.
 * - **Window mode** (pin OFF): an independent [javax.swing.JFrame]. Has an OS minimize button; can go behind
 *   the IDE when the IDE is clicked.
 *
 * Switching modes disposes the old AWT window and creates a new window of the other type, moving the shared
 * [mainPanel] (editor + buttons) into it.
 *
 * One instance per application; opening settings from a different project prompts the user to save
 * or discard, closes the current window, and reopens for the new project.
 *
 * Subclasses may override [onShown] (from [NonModalWindowWrapper]), [afterApply], and [afterCancel]
 * to hook into the window lifecycle. Use [SettingsNonModalDialogFactory] to provide a custom subclass.
 */
@ApiStatus.Internal
open class SettingsNonModalDialog private constructor(
  project: Project,
  private var groups: List<ConfigurableGroup>?,
  configurable: Configurable?,
  filter: String?,
  isLoadingWindow: Boolean,
) : NonModalWindowWrapper(project, FLOAT_MODE_KEY, DIMENSION_KEY), SettingsLoadingWindow {

  @ApiStatus.Internal
  constructor(project: Project, groups: List<ConfigurableGroup>, configurable: Configurable?, filter: String?) :
    this(project, groups, configurable, filter, isLoadingWindow = false)

  internal constructor(project: Project) : this(project, null, null, null, isLoadingWindow = true)

  companion object {
    private val LOG = logger<SettingsNonModalDialog>()

    /** Stored preference key: `true` = Float mode, `false` = Window mode. Default: Float. */
    private const val FLOAT_MODE_KEY = "ide.settings.window.float"

    /** Window state service key for persisting size and position. Shared with [SettingsDialog] */
    private const val DIMENSION_KEY = "SettingsEditor"

    @Volatile
    private var ourInstance: SettingsNonModalDialog? = null

    private val spotlightPainterFactory = object : SpotlightPainterFactory {
      override fun createSpotlightPainter(
        project: Project, target: JComponent, parent: com.intellij.openapi.Disposable, updater: (SpotlightPainter) -> Unit,
      ): SpotlightPainter = SpotlightPainter(target, updater)
    }

    /** Returns `true` when the non-modal Settings window of [project] is open. The result is a snapshot off the EDT. */
    fun isOpen(project: Project): Boolean {
      val existing = ourInstance ?: return false
      return !existing.isDisposed && existing.project == project
    }

    /** Shows the window of [project] with a loading panel. Returns `null` when a Settings window is open. */
    @RequiresEdt
    fun showLoading(project: Project): SettingsLoadingWindow? {
      val existing = ourInstance
      if (existing != null && !existing.isDisposed) return null

      return SettingsNonModalDialog(project).also { dialog ->
        ourInstance = dialog
        dialog.show()
      }
    }

    /**
     * Returns the single app-wide settings window, creating it if necessary.
     * - Same project: navigates to `configurable(existing groups)` / applies [filter]; returns the
     *   existing window. [groups] is not called, so no configurable tree is built.
     * - Different project or no window: calls [groups], and resolves the target in that tree.
     *   For a different project it prompts the user to save/discard, closes the current window, and
     *   creates a new one. If the user canceled or apply failed, returns the existing window unchanged.
     *   With no existing window it creates one using [create].
     *
     * The caller must call [show] on the returned dialog.
     *
     * @param create factory function used to create the dialog; defaults to [SettingsNonModalDialog] constructor.
     *               Pass a custom factory from [SettingsNonModalDialogFactory] to get a subclass.
     */
    @JvmStatic
    fun getOrCreate(
      project: Project,
      groups: () -> List<ConfigurableGroup>,
      configurable: (List<ConfigurableGroup>) -> Configurable?,
      filter: String?,
      create: (Project, List<ConfigurableGroup>, Configurable?, String?) -> SettingsNonModalDialog = ::SettingsNonModalDialog,
    ): SettingsNonModalDialog {
      val existing = ourInstance
      if (existing != null && !existing.isDisposed) {
        if (existing.project == project) {
          // the open window holds its own tree, so [groups] is never called here
          existing.requestNavigation(configurable, filter)
          return existing
        }
        else {
          val newGroups = groups()
          return existing.handleDifferentProject(project, newGroups, configurable(newGroups), filter, create)
        }
      }
      val newGroups = groups()
      return create(project, newGroups, configurable(newGroups), filter).also { ourInstance = it }
    }

    /**
     * Navigates the open settings window of [project] to a configurable, and returns `true`.
     * Returns `false` when no such window is open, so that the caller builds a tree only then.
     *
     * [configurable] receives the groups of the open window, because the tree selects a node by the
     * [Configurable] instance. A configurable from another tree matches no node.
     *
     * This function calls [show] on the window itself.
     */
    @JvmStatic
    fun navigateOpenDialog(
      project: Project,
      filter: String?,
      configurable: (List<ConfigurableGroup>) -> Configurable?,
    ): Boolean {
      val existing = ourInstance ?: return false
      if (existing.isDisposed || existing.project != project) {
        return false
      }
      existing.requestNavigation(configurable, filter)
      existing.show()
      return true
    }

    /**
     * Closes the open settings window of [project], and returns `true`.
     * When the window has unsaved changes, this function first asks the user to apply or discard them.
     * The question shows [message].
     * Returns `null` when no settings dialog was open.
     * Returns `false` when the user cancels dialog close or the modified settings apply fails.
     */
    @JvmStatic
    fun closeOpenDialog(project: Project, @NlsContexts.DialogMessage message: String): Boolean? {
      val existing = ourInstance ?: return null
      if (existing.isDisposed || existing.project != project) {
        return null
      }
      if (!existing.hasEditor) {
        existing.afterCancel()
        existing.close()
        return true
      }
      existing.editor.checkCurrentModified()
      when (existing.resolveUnsavedChanges(message)) {
        UnsavedChangesResult.APPLIED -> existing.afterApply()
        UnsavedChangesResult.NOT_MODIFIED, UnsavedChangesResult.DISCARDED -> existing.afterCancel()
        UnsavedChangesResult.APPLY_FAILED, UnsavedChangesResult.CANCELED -> return false
      }
      existing.close()
      return true
    }

    /**
     * Returns `true` if [window] is the Settings window itself or is owned (directly or
     * transitively) by the Settings window.
     */
    @JvmStatic
    fun isSettingsWindow(window: Window?): Boolean = isInSettingsWindow(window)
  }

  private lateinit var editor: SettingsEditor
  private val mainPanel = JPanel(BorderLayout())
  private var loadingPanel: JBLoadingPanel? = null
  private val pendingNavigations = mutableListOf<PendingNavigation>()
  private var exitActionType: ExitActionType = ExitActionType.UNDEFINED

  private val hasEditor: Boolean
    get() = ::editor.isInitialized

  // ── Initialization ────────────────────────────────────────────────────────────

  init {
    setupLifecycleSubscriptions()

    if (isLoadingWindow) {
      val panel = JBLoadingPanel(BorderLayout(), frameDisposable, 0).apply {
        setLoadingText(IdeBundle.message("settings.loading.message"))
        startLoading()
      }
      loadingPanel = panel
      mainPanel.add(panel, BorderLayout.CENTER)
      initWindow(mainPanel, JBUI.size(900, 700), JBUI.size(900, 700))
    }
    else {
      createEditor(checkNotNull(groups), configurable, filter)
      mainPanel.add(editor, BorderLayout.CENTER)
      val initialSize = editor.getDialogInitialSize()?.takeIf { it.width > 0 && it.height > 0 }
                        ?: JBUI.size(900, 700)
      // activeWindow is set by initWindow(); createButtonPanel() accesses it for the default button.
      // Adding the button panel to mainPanel after initWindow() is fine — Swing re-lays out on show().
      initWindow(mainPanel, JBUI.size(900, 700), initialSize)
      mainPanel.add(createButtonPanel(), BorderLayout.SOUTH)
      MnemonicHelper.init(mainPanel)
    }
  }

  private fun createEditor(groups: List<ConfigurableGroup>, configurable: Configurable?, filter: String?) {
    this.groups = groups
    editor = SettingsEditor(
      frameDisposable, project, groups, configurable, filter,
      true,  // useLeaveState: auto-reset unmodified configurables when navigating back
      ISettingsTreeViewFactory { f, g -> treeViewFactory(f, g) },
      spotlightPainterFactory,
      createModeAction(),
    )
  }

  override val isClosed: Boolean
    get() = isDisposed

  @RequiresEdt
  override fun showContent(groups: List<ConfigurableGroup>, configurable: Configurable?, filter: String?) {
    if (isDisposed || hasEditor) return

    try {
      var selectedConfigurable = configurable
      var selectedFilter = filter
      for (navigation in pendingNavigations) {
        val nextConfigurable = navigation.configurable(groups)
        if (nextConfigurable != null) {
          selectedConfigurable = nextConfigurable
          selectedFilter = navigation.filter
        }
        else {
          navigation.filter?.let { selectedFilter = it }
        }
      }
      pendingNavigations.clear()
      createEditor(groups, selectedConfigurable, selectedFilter)
      loadingPanel?.stopLoading()
      loadingPanel?.let(mainPanel::remove)
      loadingPanel = null
      mainPanel.add(editor, BorderLayout.CENTER)
      mainPanel.add(createButtonPanel(), BorderLayout.SOUTH)
      MnemonicHelper.init(mainPanel)
      mainPanel.revalidate()
      mainPanel.repaint()
      SettingsDialogPerformanceTracker.finishDialogShown()
      EventQueue.invokeLater {
        if (!isDisposed) getPreferredFocusComponent()?.requestFocusInWindow()
      }
    }
    catch (e: Throwable) {
      close()
      throw e
    }
  }

  // ── NonModalWindowWrapper overrides ──────────────────────────────────────────

  override fun getWindowTitle(): String = "${CommonBundle.settingsTitle()} \u2013 ${project.name}"

  override fun getAccessibleWindowName(): String = CommonBundle.settingsTitle()

  override fun getPreferredFocusComponent(): JComponent? =
    if (hasEditor) editor.getPreferredFocusedComponent() ?: mainPanel else mainPanel

  override fun onShown() {
    getUiEventLogger().logShowDialog(SettingsNonModalDialog::class.java)
    if (hasEditor) SettingsDialogPerformanceTracker.finishDialogShown()
  }

  override fun onWindowDeactivated() {
    if (hasEditor) editor.recordWindowLeaveState()
  }

  override fun onWindowActivated() {
    if (hasEditor) editor.resetUnmodifiedOnWindowFocus()
  }

  override fun onWindowClosing(e: WindowEvent) {
    if (!hasEditor || editor.cancel(e)) {
      afterCancel()
      close()
    }
  }

  override fun canClose(e: AWTEvent): Boolean {
    val result = !hasEditor || editor.cancel(e)
    if (result) afterCancel()
    return result
  }

  override fun installAdditionalShortcuts(rootPane: JRootPane) {
    // Cmd/Ctrl+V: enable Settings.Paste in this window and in its sub-dialogs.
    ClientProperty.put(rootPane, SETTINGS_WINDOW_KEY, true)
    // Cmd/Ctrl+F: open the settings search field.
    EventHandler.getShortcuts(IdeActions.ACTION_FIND)?.let { shortcut ->
      SearchTextField.FindAction().registerCustomShortcutSet(shortcut, rootPane, frameDisposable)
    }
  }

  override val dataProject: Project
    get() = if (hasEditor) editor.shownProject ?: project else project

  override fun uiDataSnapshot(sink: DataSink) {
    super.uiDataSnapshot(sink)
    if (hasEditor) sink.uiDataSnapshot(editor)
  }

  override fun dispose() {
    if (ourInstance === this) {
      ourInstance = null
      val exitCode = if (exitActionType == ExitActionType.OK) DialogWrapper.OK_EXIT_CODE else DialogWrapper.CANCEL_EXIT_CODE
      getUiEventLogger().logCloseDialog(SettingsNonModalDialog::class.java, exitCode, exitActionType)
    }
    super.dispose()
  }

  // ── Lifecycle hooks for subclasses ────────────────────────────────────────────

  /**
   * Acquires the write-intent read lock and calls [AbstractEditor.apply].
   *
   * Non-modal windows are not wrapped by [com.intellij.openapi.application.TransactionGuardImpl]
   * the way modal dialogs are, so the write-intent lock is not held automatically on the EDT.
   * Configurables that need a write action would otherwise throw a threading violation.
   */
  private fun applyWithWriteIntent(): Boolean = WriteIntentReadAction.compute { editor.apply() }

  /** Called after settings are successfully applied and before the window closes. Override to react to apply. */
  protected open fun afterApply() {
    exitActionType = ExitActionType.OK
  }

  /** Called when settings are canceled (Cancel button, ESC, or the X button). Override to react to cancel. */
  protected open fun afterCancel() {
    exitActionType = ExitActionType.CANCEL
  }

  /**
   * Runs the same validation-aware cancel as the Cancel button — asks [editor] to discard
   * changes and, if it agrees, marks the exit as canceled and closes the window. Exposed so
   * subclasses can reuse it before navigating away from Settings entirely (e.g. Rider's
   * "Manage Layers" button, added via [createAdditionalLeftSideActions]).
   *
   * @return `true` if the window was actually canceled and closed.
   */
  protected fun performCancel(e: AWTEvent?): Boolean {
    if (hasEditor && !editor.cancel(e)) return false
    afterCancel()
    close()
    return true
  }

  /**
   * Extra [Action]s shown as buttons on the left side of the button panel, after Help. Override
   * to add product-specific navigation the platform doesn't know about — e.g. Rider's
   * "Manage Layers" button, which lived in the button row of the old modal dialog.
   */
  @ApiStatus.Internal
  protected open fun createAdditionalLeftSideActions(): List<Action> = emptyList()

  /**
   * Creates the [SettingsTreeView] used by [editor]. Mirrors [SettingsDialog.treeViewFactory] —
   * override to supply a custom tree view (e.g. Rider's `RiderSettingsTreeView`, which paints a
   * per-configurable scope icon in the tree: a layers icon for ReSharper settings layers, a
   * project icon otherwise).
   */
  @ApiStatus.Internal
  protected open fun treeViewFactory(filter: SettingsFilter, groups: MutableList<out ConfigurableGroup>): SettingsTreeView {
    return SettingsTreeView(filter, groups)
  }

  /**
   * Creates the OK button from [action]. Mirrors [SettingsDialog.createJButtonForAction]'s
   * ability to return a different button for a specific action — override to wrap [action] in an
   * [com.intellij.openapi.ui.OptionAction] before delegating to
   * [DialogWrapper.createJButtonForAction], which then builds a
   * [com.intellij.ui.components.JBOptionButton] automatically (e.g. Rider's "Save to layer"
   * dropdown, shown only for ReSharper settings pages).
   */
  @ApiStatus.Internal
  protected open fun createOkButton(action: Action, rootPane: JRootPane?): JButton {
    return DialogWrapper.createJButtonForAction(action, rootPane)
  }

  /**
   * Mirrors [SettingsDialog.tryAddOptionsListener]: subscribes [colleague] to configurable
   * selection changes in [editor], e.g. to keep a per-page dropdown (see [createOkButton]) in
   * sync with the currently selected page.
   */
  @ApiStatus.Internal
  protected fun tryAddOptionsListener(colleague: OptionsEditorColleague) {
    if (hasEditor) editor.addOptionsListener(colleague)
  }

  /**
   * The Configurable currently selected in the tree, if any. [tryAddOptionsListener] only
   * notifies of selection *changes* from here on, so a colleague built (like the button in
   * [createOkButton]) after the tree already made its first selection needs this to
   * synchronize with that initial page instead of waiting for the next navigation.
   */
  @ApiStatus.Internal
  protected fun getCurrentConfigurable(): Configurable? = if (hasEditor) editor.selectedConfigurable else null

  /**
   * Whether to show the Apply button. Override to suppress it for a product where a separate
   * mid-session-commit action doesn't make sense — e.g. Rider, which instead commits via its
   * OK/Save button (see [createOkButton]).
   */
  @ApiStatus.Internal
  protected open fun isApplyButtonVisible(): Boolean = true

  // ── Lifecycle subscriptions ───────────────────────────────────────────────────

  private fun setupLifecycleSubscriptions() {
    val bus = ApplicationManager.getApplication().messageBus

    // Close window when its project closes.
    bus.connect(frameDisposable).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosed(project: Project) {
        if (project == this@SettingsNonModalDialog.project) close()
      }
    })

    // Veto project close if there are unsaved settings changes.
    val pm = ProjectManager.getInstance()
    val vetoer = object : VetoableProjectManagerListener {
      override fun canClose(p: Project): Boolean {
        if (p != project) {
          // a frame guest of the window keeps its changes in its own pages, so the question covers only these pages
          val currentEditor = if (hasEditor) editor else return true
          return SettingsFrameGuestClose.canClose(currentEditor, p, ::askUnsavedChanges).also { if (!it) bringToFront() }
        }
        return promptUnsavedChangesOrCancel(
          ApplicationBundle.message("settings.close.project.unsaved.message", p.name))
      }
    }
    pm.addProjectManagerListener(vetoer)
    Disposer.register(frameDisposable) { pm.removeProjectManagerListener(vetoer) }

    // Veto IDE exit / restart if there are unsaved settings changes.
    // canRestartApplication defaults to canExitApplication, and the plugin-only filter
    // lives inside promptUnsavedChangesOrCancel, so both restart and exit are covered.
    ApplicationManagerEx.getApplicationEx().addApplicationListener(object : ApplicationListener {
      override fun canExitApplication(): Boolean {
        return promptUnsavedChangesOrCancel(ApplicationBundle.message("settings.close.application.unsaved.message", project.name))
      }
    }, frameDisposable)

  }

  // ── Unsaved-changes resolution ────────────────────────────────────────────────

  /** Outcome of [resolveUnsavedChanges]. */
  private enum class UnsavedChangesResult {
    /** No unsaved changes at all (includes plugin-only modifications, which are cleaned up internally). */
    NOT_MODIFIED,
    /** The user chose Apply and changes were saved successfully. */
    APPLIED,
    /** The user chose Don't Save; changes were discarded via [SettingsEditor.cancel]. */
    DISCARDED,
    /** Apply was requested but failed (e.g., validation error). */
    APPLY_FAILED,
    /** The user chose Cancel — the caller should abort. */
    CANCELED,
  }

  /**
   * Checks for unsaved changes and, when meaningful changes exist, shows an
   * Apply / Don't Save / Cancel dialog. Plugin-only modifications are considered
   * not meaningful because plugin state is managed by its own session.
   *
   * @return the user's choice as an [UnsavedChangesResult].
   */
  private fun resolveUnsavedChanges(@NlsContexts.DialogMessage message: String): UnsavedChangesResult {
    if (!hasEditor || !editor.isModified) return UnsavedChangesResult.NOT_MODIFIED

    val hasNonPluginChanges = editor.modifiedConfigurables.any {
      ConfigurableWrapper.cast(PluginManagerConfigurable::class.java, it) == null
    }
    if (!hasNonPluginChanges) {
      LOG.info("resolveUnsavedChanges: only PluginManagerConfigurable modified, skipping prompt")
      editor.cancel(null)
      return UnsavedChangesResult.NOT_MODIFIED
    }

    return when (askUnsavedChanges(message)) {
      Messages.YES -> {
        if (!applyWithWriteIntent()) return UnsavedChangesResult.APPLY_FAILED
        SaveAndSyncHandler.getInstance().scheduleSave(SaveAndSyncHandler.SaveTask(null, true))
        UnsavedChangesResult.APPLIED
      }
      Messages.NO -> {
        editor.cancel(null)
        UnsavedChangesResult.DISCARDED
      }
      else -> UnsavedChangesResult.CANCELED
    }
  }

  /** Shows the Apply / Don't Save / Cancel question, and gives [Messages.YES], [Messages.NO] or [Messages.CANCEL]. */
  private fun askUnsavedChanges(@NlsContexts.DialogMessage message: String): Int {
    return MessageDialogBuilder.yesNoCancel(
      ApplicationBundle.message("settings.switch.project.unsaved.title"),
      message,
    ).yesText(ApplicationBundle.message("settings.switch.project.button.apply"))
      .noText(ApplicationBundle.message("settings.switch.project.button.dont.save"))
      .cancelText(CommonBundle.getCancelButtonText())
      .asWarning()
      .invocationPlace("Non-modal settings unsaved changes")
      .show(parentComponent = activeWindow)
  }

  private fun requestNavigation(configurable: (List<ConfigurableGroup>) -> Configurable?, filter: String?) {
    val groups = groups
    if (groups == null) {
      pendingNavigations.add(PendingNavigation(configurable, filter))
    }
    else {
      navigateTo(configurable(groups), filter)
    }
  }

  private fun navigateTo(configurable: Configurable?, filter: String?) {
    if (!hasEditor) return
    if (configurable != null) {
      editor.selectWithFilter(configurable, filter)
    }
    else {
      filter?.let { editor.setFilter(it) }
    }
  }

  // ── Different-project handling ────────────────────────────────────────────────

  /**
   * Prompts the user to save or discard changes, closes this window, and creates
   * a new window for [newProject] via [create].
   *
   * If the user canceled or apply failed, returns this (existing) dialog unchanged.
   */
  private fun handleDifferentProject(
    newProject: Project,
    groups: List<ConfigurableGroup>,
    toSelect: Configurable?,
    filter: String?,
    create: (Project, List<ConfigurableGroup>, Configurable?, String?) -> SettingsNonModalDialog,
  ): SettingsNonModalDialog {
    val result = resolveUnsavedChanges(
      ApplicationBundle.message("settings.switch.project.unsaved.message", project.name, newProject.name))
    if (result == UnsavedChangesResult.CANCELED || result == UnsavedChangesResult.APPLY_FAILED) return this

    close()
    return create(newProject, groups, toSelect, filter).also { ourInstance = it }
  }

  /**
   * Shows Apply / Don't Save / Cancel when there are unsaved settings.
   * Returns true if safe to proceed (changes applied or discarded), false if the user canceled.
   */
  private fun promptUnsavedChangesOrCancel(@NlsContexts.DialogMessage message: String): Boolean {
    return when (resolveUnsavedChanges(message)) {
      UnsavedChangesResult.NOT_MODIFIED,
      UnsavedChangesResult.APPLIED,
      UnsavedChangesResult.DISCARDED -> true
      UnsavedChangesResult.APPLY_FAILED,
      UnsavedChangesResult.CANCELED -> {
        bringToFront()
        false
      }
    }
  }

  private fun bringToFront() {
    // After Cancel the IDE-close veto returns; on Windows the IDE main frame reclaims
    // focus, hiding the independent Settings JFrame (Window mode). Restore it on top.
    EventQueue.invokeLater {
      activeWindow.toFront()
      activeWindow.requestFocus()
    }
  }

  // ── Button panel ──────────────────────────────────────────────────────────────

  private fun createHelpButton(): JButton {
    val helpButton = JButton(object : AbstractAction() {
      override fun actionPerformed(e: ActionEvent) {
        HelpManager.getInstance().invokeHelp(editor.getHelpTopic())
      }
    })
    helpButton.putClientProperty("JButton.buttonType", "help")
    helpButton.text = ""
    helpButton.margin = JBInsets.emptyInsets()
    helpButton.addPropertyChangeListener("ancestor") { evt ->
      if (evt.newValue == null) {
        HelpTooltip.dispose(evt.source as JComponent)
      }
    }
    helpButton.accessibleContext.accessibleName = UIBundle.message("dialog.options.help.button.accessible.name")
    helpButton.accessibleContext.accessibleDescription = ActionsBundle.actionDescription("HelpTopics")
    editor.setHelpTooltip(helpButton)
    return helpButton
  }

  private fun createButtonPanel(): JPanel {
    // Matches SettingsDialog's south panel (DialogStyle.COMPACT): 1px top divider, 8×12 insets.
    val dividerColor = UIManager.getColor("DialogWrapper.southPanelDivider")
    val panel = object : JPanel(BorderLayout()) {
      override fun getBackground(): java.awt.Color? =
        UIManager.getColor("DialogWrapper.southPanelBackground") ?: super.getBackground()
    }
    panel.border = CompoundBorder(
      CustomLineBorder(dividerColor ?: OnePixelDivider.BACKGROUND, 1, 0, 0, 0),
      JBUI.Borders.empty(8, 12))

    val okAction = object : AbstractAction(CommonBundle.getOkButtonText()) {
      override fun actionPerformed(e: ActionEvent) {
        UIUtil.stopFocusedEditing(activeWindow)
        if (applyWithWriteIntent()) {
          SaveAndSyncHandler.getInstance().scheduleSave(SaveAndSyncHandler.SaveTask(null, true))
          afterApply()
          close()
        }
      }
    }
    okAction.putValue(DialogWrapper.DEFAULT_ACTION, true)

    val okButton = createOkButton(okAction, (activeWindow as? RootPaneContainer)?.rootPane)

    val cancelButton = DialogWrapper.createJButtonForAction(
      object : AbstractAction(CommonBundle.getCancelButtonText()) {
        override fun actionPerformed(e: ActionEvent) {
          performCancel(e)
        }
      }, null)

    val rawApplyAction = editor.getApplyAction()
    val applyButton = if (isApplyButtonVisible() && rawApplyAction != null) {
      val wrappedApply = object : AbstractAction() {
        init {
          putValue(Action.NAME, rawApplyAction.getValue(Action.NAME))
          isEnabled = rawApplyAction.isEnabled
          rawApplyAction.addPropertyChangeListener { evt ->
            if (evt.propertyName == "enabled") {
              isEnabled = rawApplyAction.isEnabled
            }
            else {
              putValue(evt.propertyName, rawApplyAction.getValue(evt.propertyName))
            }
          }
        }
        override fun actionPerformed(e: ActionEvent) {
          WriteIntentReadAction.run { rawApplyAction.actionPerformed(e) }
          SaveAndSyncHandler.getInstance().scheduleSave(SaveAndSyncHandler.SaveTask(null, true))
        }
      }
      DialogWrapper.createJButtonForAction(wrappedApply, null).also {
        DialogUtil.registerMnemonic(it)
      }
    }
    else null

    val rightButtons = mutableListOf<JButton>()
    if (SystemInfo.isMac) {
      // macOS: Cancel | Apply | OK
      rightButtons.add(cancelButton)
      applyButton?.let { rightButtons.add(it) }
      rightButtons.add(okButton)
    }
    else {
      // Windows/Linux: OK | Cancel | Apply
      rightButtons.add(okButton)
      rightButtons.add(cancelButton)
      applyButton?.let { rightButtons.add(it) }
    }

    val leftButtons = listOf(createHelpButton()) +
                      createAdditionalLeftSideActions().map { action ->
                        DialogWrapper.createJButtonForAction(action, null)
                      }

    val lrPanel = NonOpaquePanel(GridBagLayout())
    val bag = GridBag().setDefaultInsets(JBInsets.emptyInsets())

    lrPanel.add(DialogWrapper.layoutButtonsPanel(leftButtons), bag.next())
    lrPanel.add(Box.createHorizontalGlue(), bag.next().weightx(1.0).fillCellHorizontally())
    lrPanel.add(DialogWrapper.layoutButtonsPanel(rightButtons), bag.next())

    panel.add(lrPanel, BorderLayout.CENTER)
    if (LoadingState.COMPONENTS_REGISTERED.isOccurred && ApplicationManager.getApplication() != null) {
      Touchbar.setButtonActions(panel, leftButtons, rightButtons, null)
    }
    return panel
  }

  private data class PendingNavigation(
    val configurable: (List<ConfigurableGroup>) -> Configurable?,
    val filter: String?,
  )
}
