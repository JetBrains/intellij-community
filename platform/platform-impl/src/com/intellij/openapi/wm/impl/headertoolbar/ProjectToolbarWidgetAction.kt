// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package com.intellij.openapi.wm.impl.headertoolbar

import com.intellij.icons.AllIcons
import com.intellij.ide.ProjectWidgetGradientLocationService
import com.intellij.ide.ProjectWindowCustomizerService
import com.intellij.ide.RecentProjectListActionProvider
import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.RecentProjectsManager.RecentProjectsChange
import com.intellij.ide.ReopenProjectAction
import com.intellij.ide.UpdatesInfoProviderManager
import com.intellij.ide.impl.ProjectUtilCore
import com.intellij.ide.plugins.newui.ListPluginComponent
import com.intellij.ide.userScaledProjectIconSize
import com.intellij.ide.welcomeScreen.WelcomeUtils
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.ui.popup.ListPopupStep
import com.intellij.openapi.ui.popup.ListSeparator
import com.intellij.openapi.ui.popup.SpeedSearchFilter
import com.intellij.openapi.ui.popup.util.PopupUtil
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.ex.guessProjectDirForUser
import com.intellij.openapi.wm.impl.ExpandableComboAction
import com.intellij.openapi.wm.impl.ToolbarComboButton
import com.intellij.openapi.wm.impl.ToolbarComboButtonModel
import com.intellij.project.ProjectStoreOwner
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ClientProperty
import com.intellij.ui.GroupHeaderSeparator
import com.intellij.ui.IconManager
import com.intellij.ui.IdeUICustomization
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.NonOpaquePanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.EmptySpacingConfiguration
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.popup.ActionPopupOptions
import com.intellij.ui.popup.ActionPopupStep
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.ui.popup.list.ListPopupImpl
import com.intellij.ui.popup.list.ListPopupModel
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.ui.util.maximumWidth
import com.intellij.util.IconUtil
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.AccessibleContextUtil
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.Component
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyBoundsListener
import java.awt.event.HierarchyEvent
import java.beans.PropertyChangeListener
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.Supplier
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.SwingUtilities
import kotlin.io.path.invariantSeparatorsPathString

private const val MAX_RECENT_COUNT = 100
private val projectKey = Key.create<Project>("project-widget-project")
private val showChevronKey = Key.create<Boolean>("project-widget-show-chevron")

internal class DefaultOpenProjectSelectionPredicateSupplier : OpenProjectSelectionPredicateSupplier {
  override fun getPredicate(): Predicate<AnAction> {
    val openProjects = ProjectUtilCore.getOpenProjects()
    val paths = openProjects.mapNotNullTo(HashSet(openProjects.size)) {
      (it as? ProjectStoreOwner ?: return@mapNotNullTo null).componentStore.storeDescriptor.projectIdentityFile.invariantSeparatorsPathString
    }
    return Predicate { action ->
      when (action) {
        is ReopenProjectAction -> paths.contains(action.projectPath)
        is ProjectToolbarWidgetPresentable -> action.status?.isOpened == true
        else -> false
      }
    }
  }
}

@ApiStatus.Internal
open class ProjectToolbarWidgetAction : ExpandableComboAction(), DumbAware {
  override fun createPopup(event: AnActionEvent): JBPopup? {
    val project = event.frameProject
    if (project == null) return null
    val group = createActionGroup(event)
    if (group.childrenCount == 0) return null
    val step = createStep(group, event.dataContext)
    return createPopup(project = project, step = step, popupRowRenderer = createPopupRowRenderers(event))
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun createToolbarComboButton(model: ToolbarComboButtonModel): ToolbarComboButton {
    return super.createToolbarComboButton(model).apply {
      accessibleNamePrefix = IdeUICustomization.getInstance().projectMessage("project.widget.accessible.name.prefix")
    }
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
    return super.createCustomComponent(presentation, place).apply {
      maximumWidth = JBUI.scale(500)
      val widget = this as ToolbarComboButton
      launchOnShow("ProjectWidget") {
        val positionListeners = WidgetPositionListeners(widget, presentation)
        try {
          positionListeners.updatePosition() // this could be in WidgetPositionListeners.init, but it's safer inside the try
          awaitCancellation()
        }
        finally {
          positionListeners.dispose()
        }
      }
    }
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    super.updateCustomComponent(component, presentation)

    val widget = component as? ToolbarComboButton ?: return
    widget.isOpaque = false
    widget.positionListeners?.setProjectFromPresentation(presentation)
    widget.showChevron = presentation.getClientProperty(showChevronKey) ?: false
  }

  override fun update(e: AnActionEvent) {
    val project = e.frameProject
    val projectName = project?.name ?: ""
    // the frame project is in the context only once it is initialized, see ProjectFrameHelper.uiDataSnapshot
    val projectInitialized = e.project != null

    e.presentation.setText(projectName, false)
    e.presentation.putClientProperty(projectKey, project)
    if (projectInitialized) { // compute paths only for fully initialized projects
      // a project with no location for the user shows only its name, see ProjectFrameCapability.SUPPRESS_OWN_LOCATION
      val projectDir = project?.let(::guessProjectDirForUser)
      e.presentation.description = FileUtil.getLocationRelativeToUserHome(projectDir?.path) ?: projectName
    }

    if (projectName.isNotEmpty()) { // chevron appears only when project ready
      e.presentation.putClientProperty(
        showChevronKey,
        !hideProjectSwitching(e) || UpdatesInfoProviderManager.getInstance().getUpdateActions().isNotEmpty())
    }

    if (project != null) {
      val customizer = ProjectWindowCustomizerService.getInstance()
      if (!projectInitialized) {
        // not yet fully initialized project, draw good enough icon
        if (customizer.isAvailable()) {
          e.presentation.icon = projectIcon(project)
        }
      }
      else {
        val icons = buildList {
          UpdatesInfoProviderManager.getInstance().getUpdateIcons().let { updateIcons ->
            for (icon in updateIcons) {
              if (isNotEmpty()) {
                addGap()
              }
              add(icon)
            }
          }

          val projectIcon = if (customizer.isAvailable()) projectIcon(project) else null
          if (projectIcon != null) {
            if (isNotEmpty()) addGap()
            add(projectIcon)
          }
        }
        e.presentation.icon = when (icons.size) {
          0 -> null
          1 -> icons.single()
          else -> IconManager.getInstance().createRowIcon(*icons.toTypedArray())
        }
      }
    }

  }

  /**
   * The icon of [project] in the widget, or `null` for a widget that shows no project icon. The update icons of the
   * widget do not come from here.
   */
  protected open fun projectIcon(project: Project): Icon? = ProjectWindowCustomizerService.getInstance().getProjectIcon(project)

  /**
   * The renderers of the rows of one popup: the function gives the renderer of the rows of an action, or `null` for a row
   * of the platform. `null` keeps the platform look for each row. A product whose popup lists its own rows gives them its
   * own look here. The popup puts the section title above such a row, as above each other row.
   *
   * Each popup calls this once, so a renderer lives as long as its popup and takes the UI settings of the moment.
   * [event] is the event that opens the popup, so a product can keep the platform look in a window that shows no row of
   * its own.
   *
   * The inline buttons of the row keep the behavior of the platform: the popup finds the button under the pointer in the
   * right end of the row, so the renderer draws its buttons there.
   */
  protected open fun createPopupRowRenderers(event: AnActionEvent): ((AnAction) -> ListCellRenderer<PopupFactoryImpl.ActionItem>?)? = null

  /**
   * The filter that gives the speed search of the popup the text of each item. The filter of the platform gives a project
   * row its name and its paths, and each other item its text.
   *
   * A product whose popup lists its own rows gives them their search text here, and asks the filter of the platform for
   * each other item.
   */
  protected open fun createSpeedSearchFilter(): SpeedSearchFilter<PopupFactoryImpl.ActionItem> = ProjectWidgetSpeedsearchFilter()

  private fun createPopup(
    project: Project,
    step: ListPopupStep<PopupFactoryImpl.ActionItem>,
    popupRowRenderer: ((AnAction) -> ListCellRenderer<PopupFactoryImpl.ActionItem>?)?,
  ): ListPopup {
    val widgetRenderer = ProjectWidgetRenderer()
    val renderer = Function<ListCellRenderer<Any>, ListCellRenderer<out Any>> { base ->
      ListCellRenderer<PopupFactoryImpl.ActionItem> { list, value, index, isSelected, cellHasFocus ->
        val action = (value as PopupFactoryImpl.ActionItem).action
        val rowRenderer = popupRowRenderer?.invoke(action)
        if (rowRenderer != null) {
          val row = rowRenderer.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus) as JComponent
          withSeparatorAbove(row, getPopupSeparator(list, value), hideLine = index == 0)
        }
        else if (action is ProjectToolbarWidgetPresentable) {
          widgetRenderer.getListCellRendererComponent(
            list = list,
            value = value,
            index = index,
            isSelected = isSelected,
            cellHasFocus = cellHasFocus,
          )
        }
        else {
          base.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
        }
      }
    }

    val result = JBPopupFactory.getInstance().createListPopup(project, step, renderer)

    if (result is ListPopupImpl) {
      ClientProperty.put(result.list, AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true)
      ClientProperty.put(result.list, JBScrollPane.ONE_UNIT_PER_WHEEL_NOTCH, true)

      ApplicationManager.getApplication().messageBus.connect(result).subscribe(RecentProjectsManager.RECENT_PROJECTS_CHANGE_TOPIC, object : RecentProjectsChange {
        override fun change() {
          updateChildGroupAvailability(result)

          result.list.repaint()
        }
      })
    }

    return result
  }

  private fun updateChildGroupAvailability(listPopup: ListPopupImpl) {
    val popupStep = listPopup.listStep as? ActionPopupStep ?: return
    popupStep.updateStepItems(listPopup.list)
  }

  private fun hideProjectSwitching(e: AnActionEvent): Boolean =
    ProjectWidgetActionsFilter.EP_NAME.extensionList.any { it.shouldHideProjectSwitchingActions(e) }

  private fun createActionGroup(initEvent: AnActionEvent): DefaultActionGroup {
    val result = DefaultActionGroup()

    UpdatesInfoProviderManager.getInstance()
      .getUpdateActions()
      .takeIf { it.isNotEmpty() }
      ?.let {
        result.addAll(it)
        result.addSeparator()
      }

    if (!hideProjectSwitching(initEvent)) {
      addProjectSwitchingActions(result, initEvent)
    }

    return result
  }

  /**
   * Adds the part of the popup that opens or switches a project to [group]: the actions of the group
   * `ProjectWidget.Actions`, then the open projects and the recent projects.
   *
   * A product whose window shows something other than one project overrides this to give its own actions and sections.
   * The popup does not call this when a [ProjectWidgetActionsFilter] hides the project switching.
   */
  protected open fun addProjectSwitchingActions(group: DefaultActionGroup, initEvent: AnActionEvent) {
    val actions = ActionManager.getInstance().getAction("ProjectWidget.Actions") as ActionGroup
    group.addAll(actions.getChildren(initEvent).asList())

    WelcomeUtils.addWelcomeProjectNewAction(initEvent, initEvent.project, group)

    WelcomeUtils.getGotoWelcomeProjectAction()?.let {
      group.addSeparator()
      group.add(it)
    }

    val openProjectsPredicate = OpenProjectSelectionPredicateSupplier.getInstance().getPredicate()
    val actionsMap = RecentProjectListActionProvider.getInstance().getActions(initEvent.project)
      .asSequence()
      .take(MAX_RECENT_COUNT)
      .groupBy { openProjectsPredicate.test(it) }

    actionsMap.get(true)?.let {
      group.addSeparator(IdeUICustomization.getInstance().projectMessage("project.widget.open.projects"))
      group.addAll(it)
    }

    actionsMap.get(false)?.let {
      group.addSeparator(IdeUICustomization.getInstance().projectMessage("project.widget.recent.projects"))
      group.addAll(it)
    }
  }

  private fun createStep(actionGroup: ActionGroup, context: DataContext): ListPopupStep<PopupFactoryImpl.ActionItem> {
    val presentationFactory = PresentationFactory()
    val asyncDataContext: DataContext = Utils.createAsyncDataContext(context)
    val options = ActionPopupOptions.showDisabled()
      .withSpeedSearchFilter(createSpeedSearchFilter())
    return ActionPopupStep.createActionsStep(
      null,
      actionGroup,
      asyncDataContext,
      ActionPlaces.PROJECT_WIDGET_POPUP,
      presentationFactory,
      Supplier { asyncDataContext },
      options,
    )
  }
}

private val widgetPositionListenersKey = Key.create<WidgetPositionListeners>("project-widget-position-listeners")

private val ToolbarComboButton.positionListeners: WidgetPositionListeners?
  get() = getClientProperty(widgetPositionListenersKey) as WidgetPositionListeners?

private class WidgetPositionListeners(private val widget: ToolbarComboButton, presentation: Presentation) {
  private val componentListener = object : ComponentAdapter() {
    override fun componentResized(e: ComponentEvent?) {
      updatePosition() // resize shouldn't affect the position, but in theory it might move the project icon
    }

    override fun componentMoved(e: ComponentEvent?) {
      updatePosition()
    }
  }

  private val hierarchyBoundsListener = object : HierarchyBoundsListener {
    override fun ancestorMoved(e: HierarchyEvent?) {
      updatePosition()
    }

    override fun ancestorResized(e: HierarchyEvent?) {
      updatePosition()
    }
  }

  private val propertyChangeListener = PropertyChangeListener { e ->
    if (e.propertyName == "leftIcons") {
      updatePosition()
    }
  }

  private var project: Project? = null

  init {
    setProjectFromPresentation(presentation)
    ClientProperty.put(widget, widgetPositionListenersKey, this)
    widget.addComponentListener(componentListener)
    widget.addHierarchyBoundsListener(hierarchyBoundsListener)
    widget.addPropertyChangeListener(propertyChangeListener)
  }

  fun dispose() {
    widget.removePropertyChangeListener(propertyChangeListener)
    widget.removeHierarchyBoundsListener(hierarchyBoundsListener)
    widget.removeComponentListener(componentListener)
    ClientProperty.remove(widget, widgetPositionListenersKey)
    project?.service<ProjectWidgetGradientLocationService>()?.setProjectWidgetIconCenterRelativeToRootPane(null)
    project = null
  }

  fun setProjectFromPresentation(presentation: Presentation) {
    val oldProject = project
    project = presentation.getClientProperty(projectKey)
    if (oldProject == null && project != null) {
      updatePosition() // now that the project is finally known, we can tell the service the position
    }
  }

  fun updatePosition() {
    val projectIconWidth = widget.leftIcons.firstOrNull()?.iconWidth?.toFloat() ?: 0f
    val offset = widget.let {
      SwingUtilities.convertPoint(it.parent, it.x, it.y, widget.rootPane).x.toFloat() + it.margin.left.toFloat() + projectIconWidth / 2
    }
    project?.service<ProjectWidgetGradientLocationService>()?.setProjectWidgetIconCenterRelativeToRootPane(offset)
  }
}

private class ProjectWidgetSpeedsearchFilter : SpeedSearchFilter<PopupFactoryImpl.ActionItem> {
  override fun getIndexedString(value: PopupFactoryImpl.ActionItem): String {
    val action = value.action as? ProjectToolbarWidgetPresentable ?: return value.text
    return action.projectNameToDisplay + " " + action.projectPathToDisplay.orEmpty() + " " + action.providerPathToDisplay.orEmpty()
  }
}

private class ProjectWidgetRenderer : ListCellRenderer<PopupFactoryImpl.ActionItem> {
  override fun getListCellRendererComponent(
    list: JList<out PopupFactoryImpl.ActionItem>?,
    value: PopupFactoryImpl.ActionItem?,
    index: Int,
    isSelected: Boolean,
    cellHasFocus: Boolean,
  ): Component {
    return createRecentProjectPane(value as PopupFactoryImpl.ActionItem, isSelected, getPopupSeparator(list, value), index == 0)
  }

  private fun createRecentProjectPane(value: PopupFactoryImpl.ActionItem, isSelected: Boolean, separator: ListSeparator?, hideLine: Boolean): JComponent {
    val action = value.action as ProjectToolbarWidgetPresentable
    lateinit var nameLbl: JLabel
    var providerPathLbl: JLabel? = null
    var projectPathLbl: JLabel? = null

    val content = panel {
      customizeSpacingConfiguration(EmptySpacingConfiguration()) {
        row {
          val rowGaps = UnscaledGaps(bottom = 2, top = 2)

          icon(IconUtil.downscaleIconToSize(action.projectIcon, userScaledProjectIconSize(), userScaledProjectIconSize()))
            .align(AlignY.TOP)
            .customize(rowGaps.copy(right = 8))

          panel {
            row {
              nameLbl = label(action.projectNameToDisplay)
                .customize(rowGaps)
                .applyToComponent {
                  foreground = if (isSelected) NamedColorUtil.getListSelectionForeground(true) else UIUtil.getListForeground()
                }.component

              val projectStatus = action.status
              if (projectStatus?.statusText != null) {
                label(projectStatus.statusText)
                  .customize(rowGaps.copy(left = 4, right = 8))
                  .applyToComponent {
                    font = JBFont.smallOrNewUiMedium()
                    foreground = UIUtil.getLabelInfoForeground()
                  }
              }

              val hasSubmenuArrow = value.isEnabled && action is ActionGroup && !value.isSubstepSuppressed
              if (projectStatus?.progressText != null || hasSubmenuArrow) {
                // UI DSL is broken for AlignX.RIGHT
                val rightPanel = JPanel()
                rightPanel.layout = BoxLayout(rightPanel, BoxLayout.X_AXIS)
                rightPanel.isOpaque = false

                if (projectStatus?.progressText != null) {
                  val progressLabel = JBLabel(projectStatus.progressText).apply {
                    icon = AnimatedIcon.Default.INSTANCE
                    font = JBFont.smallOrNewUiMedium()
                  }
                  rightPanel.add(progressLabel)
                }

                if (hasSubmenuArrow) {
                  val arrowLabel = JBLabel().apply {
                    icon = if (isSelected) AllIcons.Icons.Ide.MenuArrowSelected else AllIcons.Icons.Ide.MenuArrow
                    border = JBUI.Borders.emptyLeft(6)
                  }
                  rightPanel.add(arrowLabel)
                }

                cell(rightPanel)
                  .align(AlignY.CENTER)
                  .align(AlignX.RIGHT)
              }
            }
            val providerPath = action.providerPathToDisplay
            if (providerPath != null) {
              row {
                providerPathLbl = label(providerPath)
                  .customize(rowGaps)
                  .applyToComponent {
                    icon = action.providerIcon ?: AllIcons.Welcome.RecentProjects.RemoteProject
                    font = JBFont.smallOrNewUiMedium()
                    foreground = UIUtil.getLabelInfoForeground()
                  }.component
              }
            }
            val projectPathToDisplay = action.projectPathToDisplay
            if (projectPathToDisplay != null) {
              row {
                projectPathLbl = label(projectPathToDisplay)
                  .customize(rowGaps)
                  .applyToComponent {
                    font = JBFont.smallOrNewUiMedium()
                    foreground = UIUtil.getLabelInfoForeground()
                  }.component
              }
            }
            action.branchName?.let {
              row {
                label(it)
                  .customize(rowGaps)
                  .applyToComponent {
                    icon = IconUtil.colorize(AllIcons.Vcs.Branch, UIUtil.getLabelInfoForeground(), keepGray = false, keepBrightness = false)
                    font = JBFont.smallOrNewUiMedium()
                    foreground = UIUtil.getLabelInfoForeground()
                  }.component
              }
            }
          }
        }
      }
    }.apply {
      border = JBUI.Borders.empty(6, 0)
      isOpaque = false
    }

    val result = SelectablePanel.wrap(content, JBUI.CurrentTheme.Popup.BACKGROUND)
    PopupUtil.configListRendererFlexibleHeight(result)
    if (isSelected) {
      result.selectionColor = ListPluginComponent.SELECTION_COLOR
    }

    AccessibleContextUtil.setCombinedName(result, nameLbl, " - ", providerPathLbl, " - ", projectPathLbl)
    AccessibleContextUtil.setCombinedDescription(result, nameLbl, " - ", providerPathLbl, " - ", projectPathLbl)

    return withSeparatorAbove(result, separator, hideLine)
  }
}

/** The separator that the popup model of [list] has above [value], or `null` when it has none. */
private fun getPopupSeparator(list: JList<out PopupFactoryImpl.ActionItem>?, value: PopupFactoryImpl.ActionItem?): ListSeparator? {
  val model = list?.model as? ListPopupModel<*> ?: return null
  val hasSeparator = model.isSeparatorAboveOf(value)
  if (!hasSeparator) {
    return null
  }
  return ListSeparator(model.getCaptionAboveOf(value))
}

/** [row] with [separator] above it, or [row] itself when there is no separator. [hideLine] hides the line of the separator. */
private fun withSeparatorAbove(row: JComponent, separator: ListSeparator?, hideLine: Boolean): JComponent {
  if (separator == null) {
    return row
  }

  val res = NonOpaquePanel(BorderLayout())
  res.border = JBUI.Borders.empty()
  res.add(createSeparator(separator, hideLine), BorderLayout.NORTH)
  res.add(row, BorderLayout.CENTER)

  AccessibleContextUtil.setName(res, row)
  AccessibleContextUtil.setDescription(res, row)

  return res
}

private fun createSeparator(separator: ListSeparator, hideLine: Boolean): JComponent {
  val res = GroupHeaderSeparator(JBUI.CurrentTheme.Popup.separatorLabelInsets())
  res.caption = separator.text
  res.setHideLine(hideLine)

  val panel = JPanel(BorderLayout())
  panel.border = JBUI.Borders.empty()
  panel.isOpaque = true
  panel.background = JBUI.CurrentTheme.Popup.BACKGROUND
  panel.add(res)

  return panel
}


@JvmDefaultWithCompatibility
interface ProjectToolbarWidgetPresentable {
  val projectNameToDisplay: @NlsSafe String
  val providerPathToDisplay: @NlsSafe String? get() = null
  val projectPathToDisplay: @NlsSafe String?
  val branchName: @NlsSafe String?
  val projectIcon: Icon
  val providerIcon: Icon?
  val activationTimestamp: Long?

  @get:ApiStatus.Internal
  val status: ProjectStatus?
    get() = null

  /**
   * Combined info to be used, when only a single-line-label is applicable.
   */
  val nameToDisplayAsText: @NlsSafe String get() = projectNameToDisplay
}

@ApiStatus.Internal
class ProjectStatus(
  val isOpened: Boolean,
  val statusText: @Nls String?,
  val progressText: @Nls String?,
)

private fun MutableList<in Icon>.addGap() {
  add(EmptyIcon.create(BETWEEN_ICONS_GAP, 1))
}

private const val BETWEEN_ICONS_GAP = 9

/**
 * The project of the frame of the toolbar, else the project of the event. A frame that shows frame guests gives the active guest
 * as its project, see `ProjectFrameHelper.uiDataSnapshot`, and the widget names the project that owns the frame.
 */
private val AnActionEvent.frameProject: Project?
  get() = getData(IdeFrame.KEY)?.project ?: project
