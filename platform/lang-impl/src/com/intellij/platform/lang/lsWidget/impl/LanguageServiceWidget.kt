// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lang.lsWidget.impl

import com.intellij.icons.AllIcons
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.ui.LafManager
import com.intellij.lang.LangBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.ex.WindowManagerListener
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.openapi.wm.impl.status.TextPanel
import com.intellij.platform.lang.lsWidget.LanguageServiceItemRunningState
import com.intellij.platform.lang.lsWidget.LanguageServicePopupSection.ForCurrentFile
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItem
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItemsProvider
import com.intellij.ui.IconManager
import com.intellij.ui.LayeredIcon
import com.intellij.ui.RowIcon
import com.intellij.util.IconUtil
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import javax.accessibility.AccessibleContext
import javax.swing.Icon
import javax.swing.JPanel

private const val maxIconsInStatusBar = 4
private const val LANGUAGE_SERVER_PLUGIN_SEARCH_TAG = "/tag:\"Language Server\""

internal class LanguageServiceWidget(project: Project, scope: CoroutineScope) : EditorBasedStatusBarPopup(project, false, scope) {
  /**
   * This cache helps to perform some calculations in BGT (in [getWidgetState])
   * and then to use the cached result in EDT (in [createActionGroup]).
   * Specifically, implementing [LanguageServiceWidgetItem.widgetActionLocation] as `by lazy {...}`
   * helps to avoid running costly calculations in EDT.
   */
  private var cachedWidgetItems: List<LanguageServiceWidgetItem> = emptyList()

  @Volatile
  private var registeredProjects: Set<Project> = emptySet()
  private var updatersDisposable: Disposable? = null

  override fun ID(): String = LANGUAGE_SERVICES_WIDGET_ID

  // Create a custom TextPanel that returns a fixed accessible name instead of the text value
  override fun createComponent(): JPanel = LanguageServiceTextPanel()

  override fun createInstance(project: Project): StatusBarWidget = LanguageServiceWidget(project, scope)

  /**
   * Registers the item updaters here, not in the constructor hook `registerCustomListeners`: a provider may call `update`
   * from another thread right away, and before construction ends the update flow of the superclass is still null.
   */
  override fun install(statusBar: StatusBar) {
    registerItemUpdaters(frameProjects())
    val appConnection = ApplicationManager.getApplication().messageBus.connect(this)
    appConnection.subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosed(project: Project) {
        if (project in registeredProjects) update()
      }
    })
    appConnection.subscribe(WindowManagerListener.TOPIC, object : WindowManagerListener {
      override fun onFramesChanged() {}
      override fun onActiveProjectChanged(frameOwner: Project, activeProject: Project) {
        if (frameOwner === project) update()
      }
    })
    super.install(statusBar)
  }

  /** The frame owner and its frame guests: every project whose language services the frame's status bar shows. */
  private fun frameProjects(): List<Project> =
    IdeFrameGuests.orderedProjectsOf(project).filter { it.isInitialized && !it.isDisposed }

  @Synchronized
  private fun registerItemUpdaters(projects: List<Project>) {
    if (projects.toSet() == registeredProjects) return
    updatersDisposable?.let { Disposer.dispose(it) }
    val disposable = Disposer.newDisposable(this, "LanguageServiceWidget item updaters")
    updatersDisposable = disposable
    for (p in projects) {
      LanguageServiceWidgetItemsProvider.EP_NAME.extensionList.forEach { it.registerWidgetUpdaters(p, disposable, ::update) }
    }
    registeredProjects = projects.toSet()
  }

  override fun getWidgetState(file: VirtualFile?): WidgetState {
    val projects = frameProjects()
    registerItemUpdaters(projects)
    // If there are more than maxIconsInStatusBar services, then not all icons show up in the status bar.
    // Sorting helps to make sure that icons with an error marker go first.
    val allItems = projects
      .flatMap { p -> LanguageServiceWidgetItemsProvider.EP_NAME.extensionList.flatMap { it.createWidgetItems(p, file) } }
      .sortedByDescending { it.isError }
    cachedWidgetItems = allItems
    if (allItems.isEmpty()) return WidgetState.HIDDEN

    val fileSpecificItems = file?.let { allItems.filter { it.widgetActionLocation == ForCurrentFile } } ?: emptyList()

    val widgetIcon = (fileSpecificItems.takeIf { it.isNotEmpty() }?.let { createStatusBarIcon(it) }
                      ?: AllIcons.Json.Object)
      .let { addLivenessBadge(it, fileSpecificItems.ifEmpty { allItems }) }

    val widgetText = when {
      fileSpecificItems.size > maxIconsInStatusBar -> "+${fileSpecificItems.size - maxIconsInStatusBar + 1}"
      else -> ""
    }

    @Suppress("DialogTitleCapitalization")
    val tooltip = when {
      fileSpecificItems.isEmpty() -> LangBundle.message("language.services.widget")
      else -> LangBundle.message("language.services.widget.tooltip.running.on.current.file.list",
                                 fileSpecificItems.joinToString(separator = "<br>") { "- ${it.statusBarTooltip}" })
    }

    return WidgetState(tooltip, widgetText, true).apply {
      icon = widgetIcon
    }
  }

  /** The current file's items decide the badge when there are any; a not-yet-ready service wins over a running one. */
  private fun addLivenessBadge(icon: Icon, items: List<LanguageServiceWidgetItem>): Icon = when {
    items.any { it.runningState == LanguageServiceItemRunningState.Initializing } ->
      IconManager.getInstance().withIconBadge(icon, JBUI.CurrentTheme.IconBadge.WARNING)
    items.any { it.runningState == LanguageServiceItemRunningState.Running } ->
      IconManager.getInstance().withIconBadge(icon, JBUI.CurrentTheme.IconBadge.SUCCESS)
    else -> icon
  }

  private fun createStatusBarIcon(widgetItems: List<LanguageServiceWidgetItem>): Icon {
    // either up to maxIconsInStatusBar icons or maxIconsInStatusBar - 1 icons and "+N" text
    val items = if (widgetItems.size <= maxIconsInStatusBar) widgetItems else widgetItems.subList(0, maxIconsInStatusBar - 1)
    if (items.size == 1) return getStatusBarFriendlyIcon(items[0])

    val separatorIcon = EmptyIcon.create(3, 16)
    val icons = items.flatMap { listOf(getStatusBarFriendlyIcon(it), separatorIcon) }.dropLast(1)
    return RowIcon(*icons.toTypedArray())
  }

  private fun getStatusBarFriendlyIcon(item: LanguageServiceWidgetItem): Icon {
    val statusBarFriendlyColor = when {
      LafManager.getInstance().currentUIThemeLookAndFeel.isDark -> JBUI.CurrentTheme.StatusBar.Widget.FOREGROUND
      else -> JBUI.CurrentTheme.StatusBar.Widget.FOREGROUND.brighter() // without `brighter()` icons are too noisy in light themes
    }
    val statusBarFriendlyIcon = IconUtil.colorize(item.statusBarIcon, statusBarFriendlyColor)
    return when {
      item.isError -> LayeredIcon.layeredIcon(arrayOf(statusBarFriendlyIcon, AllIcons.Nodes.ErrorMark))
      else -> statusBarFriendlyIcon
    }
  }

  override fun createPopup(context: DataContext): ListPopup =
    JBPopupFactory.getInstance().createActionGroupPopup(
      LangBundle.message("language.services.widget"),
      createActionGroup(),
      context,
      JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
      true
    ).apply {
      setMinimumSize(JBDimension(300, 1))
    }

  private fun createActionGroup(): ActionGroup {
    val allItems = cachedWidgetItems
    val fileSpecificItems = allItems.filter { it.widgetActionLocation == ForCurrentFile }
    val otherItems = allItems - fileSpecificItems.toSet()

    val group = DefaultActionGroup()

    group.addSeparator(LangBundle.message("language.services.widget.section.running.on.current.file"))
    if (fileSpecificItems.isNotEmpty()) {
      fileSpecificItems.forEach { group.add(it.createWidgetAction()) }
    }
    else {
      group.add(NoServices)
    }

    group.addSeparator(LangBundle.message("language.services.widget.section.running.on.other.files"))
    otherItems.forEach { group.add(it.createWidgetAction()) }
    group.addSeparator()
    group.add(MoreLanguagesAction())

    return group
  }

  private inner class MoreLanguagesAction : AnAction(LangBundle.message("language.services.widget.more.languages")), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
      ShowSettingsUtil.getInstance().showSettingsDialog(project, PluginManagerConfigurable::class.java) {
        it.navigateToMarketplace(LANGUAGE_SERVER_PLUGIN_SEARCH_TAG)
      }
    }
  }

  private object NoServices : AnAction(LangBundle.messagePointer("language.services.widget.no.services")), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = false
    }

    override fun actionPerformed(e: AnActionEvent) {}
  }

  private class LanguageServiceTextPanel : TextPanel.WithIconAndArrows() {
    override fun getAccessibleContext(): AccessibleContext {
      if (accessibleContext == null) {
        accessibleContext = LanguageServiceAccessibleTextPanel()
      }
      return accessibleContext
    }

    private inner class LanguageServiceAccessibleTextPanel : AccessibleTextPanel() {
      override fun getAccessibleName(): String = LangBundle.message("language.services.widget.button")
    }
  }
}
