// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.AdditionalRunningOptions
import com.intellij.execution.ExecutionBundle
import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.Executor
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.InlineResumeCreator
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ExecutorAction
import com.intellij.execution.actions.RunConfigurationsComboBoxAction
import com.intellij.execution.actions.RunConfigurationsComboBoxAction.SelectConfigAction
import com.intellij.execution.actions.RunCurrentFileExecutorAction
import com.intellij.execution.actions.RunSpecifiedConfigExecutorAction
import com.intellij.execution.compound.CompoundRunConfiguration
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.UnknownConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.getStoppableDescriptors
import com.intellij.execution.impl.ExecutionManagerImpl
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.icons.AllIcons
import com.intellij.ide.ActivityTracker
import com.intellij.ide.dnd.DnDAction
import com.intellij.ide.dnd.DnDDragStartBean
import com.intellij.ide.dnd.DnDEvent
import com.intellij.ide.dnd.DnDManager
import com.intellij.ide.dnd.DnDSource
import com.intellij.ide.dnd.DnDTarget
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionGroupUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeepPopupOnPerform
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehavior
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopupStep
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.StackingPopupDispatcher
import com.intellij.openapi.ui.popup.util.PopupUtil
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsActions
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.ui.ClientProperty
import com.intellij.ui.ColorUtil
import com.intellij.ui.GroupedElementsRenderer
import com.intellij.ui.PopupBorder
import com.intellij.ui.components.JBList
import com.intellij.ui.popup.ActionPopupOptions
import com.intellij.ui.popup.ActionPopupStep
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.ui.popup.WizardPopup
import com.intellij.ui.popup.list.ListPopupImpl
import com.intellij.ui.popup.list.ListPopupModel
import com.intellij.ui.popup.list.PopupListElementRenderer
import com.intellij.util.messages.Topic
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JLabelUtil
import com.intellij.util.ui.SwingTextTrimmer
import com.intellij.util.ui.SwingTextTrimmerStrategy
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.OptionTag
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.Component
import java.awt.Dimension
import java.awt.FontMetrics
import java.awt.Point
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.function.BiFunction
import java.util.function.Predicate
import javax.swing.GroupLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.ListCellRenderer
import javax.swing.UIManager
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.max

private const val RUN: String = DefaultRunExecutor.EXECUTOR_ID
private const val DEBUG: String = ToolWindowId.DEBUG

private val recentLimit: Int
  get() = AdvancedSettings.getInt("max.recent.run.configurations")

@ApiStatus.Internal
@JvmField
val RUN_CONFIGURATION_KEY: DataKey<RunnerAndConfigurationSettings> = DataKey.create("sub.popup.parent.action")

@JvmField
internal val RUN_CONFIGURATION_ID: Key<String> = Key.create("sub.popup.run.configuration.unique.id")

private val NEEDS_RUN_CONFIG_NAME_TRIMMING: Key<Boolean> = Key.create("sub.popup.run.configuration.need.trimming")

/** Cuts the end of a row text that is not the name of a configuration. A new trimmer with it keeps its own trim state. */
private val END_TRIMMER_STRATEGY = object : SwingTextTrimmerStrategy {
  override fun trim(text: String, metrics: FontMetrics, availableWidth: Int): String {
    return SwingTextTrimmer.THREE_DOTS_AT_RIGHT.trim(text, metrics, availableWidth)
  }
}

/** The grey text of a popup row, right after its name: the project of a configuration, the count of a project directory. */
@ApiStatus.Internal
@JvmField
val ROW_GREY_TEXT: Key<@NlsSafe String> = Key.create("run.popup.row.grey.text")

/** The project of a project directory of the popup. The rows of its sub-popup get this project. */
internal val ROW_DIRECTORY_PROJECT: Key<Project> = Key.create("run.popup.row.directory.project")

internal const val TAG_PINNED = "pinned"
internal const val TAG_RECENT = "recent"
private const val TAG_REGULAR_HIDE = "regular-hide" // hidden behind the "All configurations" toggle
internal const val TAG_REGULAR_SHOW = "regular-show" // shown regularly
private const val TAG_REGULAR_DUPE = "regular-dupe" // shown regularly until search (pinned/recent duplicate)
internal const val TAG_HIDDEN = "hidden"             // hidden until search

internal class RunConfigurationsActionGroup : ActionGroup(), ActionRemoteBehaviorSpecification.BackendOnly {
  override fun getChildren(e: AnActionEvent?): Array<AnAction> {
    val project = e?.project ?: return emptyArray()
    val selectedFile = e.getData(PlatformDataKeys.LAST_ACTIVE_FILE_EDITOR)?.file
    val runProjects = FrameRunConfigurations.runProjectsOf(project)
    if (runProjects.size > 1) {
      val currentFileProject = FrameRunConfigurations.currentFileProjectOf(project)
      return createFrameRunConfigurationsActionGroup(runProjects, currentFileProject, selectedFile, recentLimit).toTypedArray()
    }
    return createRunConfigurationsActionGroup(runProjects.singleOrNull() ?: project, selectedFile).toTypedArray()
  }
}

internal fun createRunConfigurationsActionGroup(project: Project, selectedFile: VirtualFile?): List<AnAction> {
  val actions = ArrayList<AnAction>()
  val registry = ExecutorRegistry.getInstance()
  val runExecutor = registry.getExecutorById(RUN) ?: error("No '${RUN}' executor found")
  val debugExecutor = registry.getExecutorById(DEBUG)

  val cfgMap = RunManager.getInstance(project).allSettings.associateBy { it.uniqueID }

  val pinnedIds = RunConfigurationStartHistory.getInstance(project).pinned()
  val historyIds = RunConfigurationStartHistory.getInstance(project).history()
  val pinned = pinnedIds.mapNotNull { cfgMap[it] }
  val recents = (historyIds - pinnedIds).asSequence().mapNotNull { cfgMap[it] }.take(max(recentLimit, 0)).toSet()

  val alreadyShownIds = HashSet<String>()
  if (pinned.isNotEmpty()) {
    actions.add(Separator.create(ExecutionBundle.message("run.toolbar.widget.dropdown.pinned.separator.text")))
    for (conf in pinned) {
      actions.add(createRunConfigurationWithInlines(project, conf, runExecutor, debugExecutor, true).also {
        it.templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, TAG_PINNED)
        it.templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, conf.folderName)
      })
      alreadyShownIds.add(conf.uniqueID)
    }
    actions.add(Separator.create())
  }

  val configurationMap = RunManagerImpl.getInstanceImpl(project).getConfigurationsGroupedByTypeAndFolder(true)
  val configurationCount = configurationMap.values.asSequence().map { it.values }.flatten().map { it.size }.sum()

  val withShowAllToggle = (recents.isNotEmpty() || pinned.isNotEmpty()) && configurationCount >= recentLimit
  if (withShowAllToggle) {
    actions.add(Separator.create(ExecutionBundle.message("run.toolbar.widget.dropdown.recent.separator.text")))
    for (conf in recents) {
      actions.add(createRunConfigurationWithInlines(project, conf, runExecutor, debugExecutor, false).also {
        it.templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, TAG_RECENT)
        it.templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, conf.folderName)
      })
      alreadyShownIds.add(conf.uniqueID)
    }
    actions.add(Separator.create())
    actions.add(ActionManager.getInstance().getAction("AllRunConfigurationsToggle"))
  }
  actions.add(createRunConfigurationActionGroup(configurationMap, alreadyShownIds, withShowAllToggle) {
    createRunConfigurationWithInlines(project, it, runExecutor, debugExecutor, false)
  })
  // the current file of a frame can belong to another project than its only run project
  val currentFileProject = FrameRunConfigurations.currentFileProjectOf(project)
  if (RunConfigurationsComboBoxAction.hasRunCurrentFileItem(currentFileProject)) {
    actions.add(createCurrentFileWithInlineActions(currentFileProject, selectedFile, runExecutor, debugExecutor))
  }
  actions.add(Separator.create())
  actions.add(ActionManager.getInstance().getAction("editRunConfigurations"))
  return actions
}

@ApiStatus.Internal
fun createRunConfigurationActionGroup(typeMap: Map<ConfigurationType, Map<String?, List<RunnerAndConfigurationSettings>>>,
                                      alreadyShownIds: Set<String>,
                                      withShowAllToggle: Boolean,
                                      actionCreator: (RunnerAndConfigurationSettings) -> AnAction): AnAction {
  val regularTag = if (withShowAllToggle) TAG_REGULAR_HIDE else TAG_REGULAR_SHOW
  return object : ActionGroup() {
    override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
      val result = ArrayList<AnAction>()
      val unknown = ArrayList<RunnerAndConfigurationSettings>()
      for ((type, typeFolderMap) in typeMap) {
        if (type is UnknownConfigurationType) {
          unknown.addAll(typeFolderMap.values.flatten())
          continue
        }
        val folderMap = LinkedHashMap<String?, List<RunnerAndConfigurationSettings>>()
        for ((folderName, configurations) in typeFolderMap) {
          val (broken, resolved) = configurations.partition { isEffectivelyUnknown(it) }
          unknown.addAll(broken)
          if (resolved.isNotEmpty()) {
            folderMap.put(folderName, resolved)
          }
        }
        if (folderMap.isEmpty()) continue
        result.add(object : ActionGroup() {
          init {
            templatePresentation.putClientProperty(ActionUtil.ALWAYS_VISIBLE_GROUP, true)
          }
          override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
            val result = ArrayList<AnAction>()
            for (folderEntry in folderMap.entries) {
              val folderName = folderEntry.key
              if (folderName == null) {
                folderEntry.value.forEach { cfg ->
                  val tag = if (alreadyShownIds.contains(cfg.uniqueID)) TAG_REGULAR_DUPE else regularTag
                  result.add(actionCreator(cfg).also {
                    it.templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, tag)
                  })
                }
              }
              else {
                result.add(object : ActionGroup() {
                  init {
                    templatePresentation.isPopupGroup =true
                    templatePresentation.setText(folderName)
                    templatePresentation.setIcon(AllIcons.Nodes.Folder)
                    templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, regularTag)
                    templatePresentation.putClientProperty(ActionUtil.ALWAYS_VISIBLE_GROUP, true)
                  }

                  override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
                    return folderEntry.value.map { cfg ->
                      actionCreator(cfg)
                    }.toTypedArray()
                  }
                })
              }
            }
            for (folderEntry in folderMap.entries) {
              if (folderEntry.key == null) continue
              folderEntry.value.forEach { cfg ->
                if (alreadyShownIds.contains(cfg.uniqueID)) return@forEach
                result.add(actionCreator(cfg).also {
                  it.templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, TAG_HIDDEN)
                  it.templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, folderEntry.key)
                })
              }
            }
            return result.toTypedArray()
          }
        })
        result.add(Separator.getInstance())
      }
      if (unknown.isNotEmpty()) {
        result.add(createUnknownConfigurationsGroup(unknown, regularTag, alreadyShownIds, actionCreator))
        result.add(Separator.getInstance())
      }
      return result.toTypedArray()
    }
  }
}

/** A compound that stores entries, but resolves none of them, is as broken as an unknown configuration. */
private fun isEffectivelyUnknown(settings: RunnerAndConfigurationSettings): Boolean {
  val configuration = settings.configuration
  return configuration is CompoundRunConfiguration &&
         configuration.hasOnlyUnresolvedConfigurations(RunManagerImpl.getInstanceImpl(configuration.project))
}

private fun createUnknownConfigurationsGroup(unknown: List<RunnerAndConfigurationSettings>,
                                             regularTag: String,
                                             alreadyShownIds: Set<String>,
                                             actionCreator: (RunnerAndConfigurationSettings) -> AnAction): AnAction {
  val title = ExecutionBundle.message("run.toolbar.widget.dropdown.unknown.configurations.text")
  return object : ActionGroup() {
    init {
      templatePresentation.putClientProperty(ActionUtil.ALWAYS_VISIBLE_GROUP, true)
    }

    override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
      val result = ArrayList<AnAction>()
      result.add(object : ActionGroup() {
        init {
          templatePresentation.isPopupGroup = true
          templatePresentation.setText(title)
          templatePresentation.setIcon(AllIcons.Actions.Help)
          templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, regularTag)
          templatePresentation.putClientProperty(ActionUtil.ALWAYS_VISIBLE_GROUP, true)
        }

        override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
          return unknown.map { cfg -> actionCreator(cfg) }.toTypedArray()
        }
      })
      for (cfg in unknown) {
        if (alreadyShownIds.contains(cfg.uniqueID)) continue
        result.add(actionCreator(cfg).also {
          it.templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, TAG_HIDDEN)
          it.templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, title)
        })
      }
      return result.toTypedArray()
    }
  }
}

@ApiStatus.Internal
@Topic.ProjectLevel
val VOID_EXECUTION_TOPIC: Topic<Runnable> = Topic("any execution event", Runnable::class.java)

private class RunPopupVoidExecutionListener(project: Project) : MyExecutionListener(
  { _, _, _ -> project.messageBus.syncPublisher(VOID_EXECUTION_TOPIC).run() })

internal class RunConfigurationsActionGroupPopup(actionGroup: ActionGroup,
                                                 dataContext: DataContext,
                                                 disposeCallback: (() -> Unit)?) :
  PopupFactoryImpl.ActionGroupPopup(
    null, null, actionGroup, dataContext,
    ActionPlaces.getPopupPlace("RunToolbarPopup"), PresentationFactory(),
    ActionPopupOptions.create(false, false, true, false, 30, false, null), disposeCallback) {

  private val pinnedSize: Int

  /** The pinned rows of one project are one block. A drag moves a row only inside its block. */
  private val pinnedBlocks: List<PinnedBlock>

  /**
   * Tells if the popup shows the rows of several run projects.
   * A project directory then has folders and rows with sub-popups of their own, and each of them is a [ChildListPopup].
   */
  private val hasSeveralRunProjects: Boolean
  private val serviceState: RunConfigurationStartHistory
  internal var maxWidth: Int = JBUI.scale(MAXIMAL_POPUP_WIDTH)

  /**
   * Gives the sub-step of a row its configuration and the project of that configuration, and the sub-step of a project
   * directory its project. A frame with several run projects shows rows of other projects than the project of the popup.
   */
  private val subStepContextAdjuster = BiFunction<DataContext, AnAction, DataContext> { context, action ->
    val configuration = (action as? SelectConfigAction)?.configuration
                        ?: action.templatePresentation.getClientProperty(RUN_CONFIGURATION_ID)?.let { configId ->
                          RunManager.getInstance(project).allSettings.find { it.uniqueID == configId }
                        }
    val rowProject = configuration?.let { FrameRunConfigurations.projectOf(it, project) }
                     ?: action.templatePresentation.getClientProperty(ROW_DIRECTORY_PROJECT)?.takeIf { !it.isDisposed }
    if (configuration == null && rowProject == null) {
      return@BiFunction context
    }
    CustomizedDataContext.withSnapshot(context) { sink ->
      if (configuration != null) {
        sink[RUN_CONFIGURATION_KEY] = configuration
      }
      if (rowProject != null && rowProject !== CommonDataKeys.PROJECT.getData(context)) {
        sink[CommonDataKeys.PROJECT] = rowProject
      }
    }
  }

  init {
    serviceState = RunConfigurationStartHistory.getInstance(project)
    list.setExpandableItemsEnabled(false)
    (myStep as ActionPopupStep).setSubStepContextAdjuster(subStepContextAdjuster)
    val pinnedItems = (myStep as ActionPopupStep).values.asSequence()
      .filter { it.action !is Separator }
      .takeWhile { it.getClientProperty(ActionUtil.SEARCH_TAG) == TAG_PINNED }
      .toList()
    pinnedSize = pinnedItems.size
    pinnedBlocks = pinnedBlocksOf(pinnedItems)
    if (pinnedSize != 0) {
      val dndManager = DnDManager.getInstance()
      dndManager.registerSource(MyDnDSource(), list, this)
      dndManager.registerTarget(MyDnDTarget(), list, this)
    }
    listModel.syncModel()

    val updateOnExecution = Runnable {
      ApplicationManager.getApplication().invokeLater {
        if (list.isShowing) {
          (myStep as ActionPopupStep).updateStepItems(list)
          val focused = StackingPopupDispatcher.getInstance().focusedPopup
          if (focused != this@RunConfigurationsActionGroupPopup &&
              focused is ListPopupImpl) {
            (focused.step as ActionPopupStep).updateStepItems(focused.list)
          }
        }
      }
    }
    val runProjects = FrameRunConfigurations.runProjectsOf(project)
    hasSeveralRunProjects = runProjects.size > 1
    // the popup of a frame with several run projects shows the configurations of each of them
    for (runProject in (runProjects + project).distinct()) {
      runProject.messageBus.connect(this).subscribe(VOID_EXECUTION_TOPIC, updateOnExecution)
    }
  }

  private class PinnedBlock(val project: Project, val first: Int, val size: Int) {
    operator fun contains(index: Int): Boolean = index >= first && index < first + size
  }

  private fun pinnedBlocksOf(pinnedItems: List<PopupFactoryImpl.ActionItem>): List<PinnedBlock> {
    val blocks = ArrayList<PinnedBlock>()
    var first = 0
    while (first < pinnedItems.size) {
      val blockProject = projectOfRow(pinnedItems[first])
      var end = first + 1
      while (end < pinnedItems.size && projectOfRow(pinnedItems[end]) === blockProject) {
        end++
      }
      blocks.add(PinnedBlock(blockProject, first, end - first))
      first = end
    }
    return blocks
  }

  private fun projectOfRow(item: PopupFactoryImpl.ActionItem): Project {
    return (item.action as? SelectConfigAction)?.configuration?.let { FrameRunConfigurations.projectOf(it, project) } ?: project
  }

  private fun configurationOfRow(item: PopupFactoryImpl.ActionItem): RunnerAndConfigurationSettings? {
    return (item.action as? SelectConfigAction)?.configuration
           ?: item.getClientProperty(RUN_CONFIGURATION_ID)?.let { RunManagerImpl.getInstanceImpl(project).getConfigurationById(it) }
  }

  override fun createContentPanel(
    resizable: Boolean,
    border: PopupBorder,
    isToDrawMacCorner: Boolean,
  ): MyContentPanel {
    return ContentPanelWithMaxWidth(border)
  }

  override fun createPopup(parent: WizardPopup?, step: PopupStep<*>?, parentValue: Any?): WizardPopup {
    return createChildPopup(parent, step, parentValue)
  }

  private fun createChildPopup(parent: WizardPopup?, step: PopupStep<*>?, parentValue: Any?): WizardPopup {
    // a row of a project directory or of a folder has a sub-step of its own, which needs the configuration of the row
    (step as? ActionPopupStep)?.setSubStepContextAdjuster(subStepContextAdjuster)
    val popup = ChildListPopup(parent, step, parentValue)
    popup.minimumSize = JBDimension(MINIMAL_POPUP_WIDTH, 0)
    return popup
  }

  override fun getListElementRenderer(): PopupListElementRenderer<PopupFactoryImpl.ActionItem> {
    return MyListElementRenderer()
  }

  /** A project directory opens on hover. A folder, a compound configuration and the More button of a row open on a click. */
  override fun isSubmenuShownOnHover(value: Any): Boolean {
    return (value as? PopupFactoryImpl.ActionItem)?.getClientProperty(ROW_DIRECTORY_PROJECT) != null
  }

  override fun shouldBeShowing(value: Any?): Boolean {
    @Suppress("SENSELESS_COMPARISON")
    if (serviceState == null) return true
    if (!super.shouldBeShowing(value)) return false
    if (value !is PopupFactoryImpl.ActionItem) return true
    val isFiltering = mySpeedSearch.isHoldingFilter
    val tag = value.getClientProperty(ActionUtil.SEARCH_TAG)
    return when {
      isFiltering -> tag != TAG_REGULAR_DUPE
      tag == TAG_REGULAR_SHOW -> true
      serviceState.state.allConfigurationsExpanded -> tag != TAG_HIDDEN
      else -> tag == null || tag == TAG_PINNED || tag == TAG_RECENT
    }
  }

  override fun getList(): JBList<*> {
    return super.getList() as JBList<*>
  }

  private data class DraggedIndex(val from: Int)

  private fun <E> offsetFromElementTopForDnD(list: JList<E>, dropTargetIndex: Int): Int {
    if (dropTargetIndex == pinnedSize) {
      return 0
    }
    val elementAt = list.model.getElementAt(dropTargetIndex)
    val c: Component = list.cellRenderer.getListCellRendererComponent(list, elementAt, dropTargetIndex, false, false)
    return if (c is GroupedElementsRenderer.MyComponent && StringUtil.isNotEmpty(c.separator.caption)) {
      c.separator.preferredSize.height
    }
    else 0
  }

  private inner class ChildListPopup(
    parent: WizardPopup?,
    step: PopupStep<*>?,
    parentValue: Any?,
  ) : ListPopupImpl(project, parent, step as ListPopupStep<*>, parentValue) {
    init {
      // an expanded row is laid out at its full width, which moves its buttons out of the list
      (list as JBList<*>).setExpandableItemsEnabled(false)
    }

    override fun createContentPanel(
      resizable: Boolean,
      border: PopupBorder,
      isToDrawMacCorner: Boolean,
    ): MyContentPanel {
      @Suppress("UNCHECKED_CAST")
      if ((step as? ListPopupStep<PopupFactoryImpl.ActionItem>)?.values?.any { it.getClientProperty(NEEDS_RUN_CONFIG_NAME_TRIMMING) == true } == true) {
        return ContentPanelWithMaxWidth(border)
      }
      else {
        return super.createContentPanel(resizable, border, isToDrawMacCorner)
      }
    }

    override fun getListElementRenderer(): ListCellRenderer<*> {
      return MyListElementRenderer()
    }

    override fun createPopup(parent: WizardPopup?, step: PopupStep<*>?, parentValue: Any?): WizardPopup {
      return if (hasSeveralRunProjects) createChildPopup(parent, step, parentValue) else super.createPopup(parent, step, parentValue)
    }

    override fun shouldBeShowing(value: Any?): Boolean {
      if (!super.shouldBeShowing(value)) return false
      // the sub-popup of a project directory has the flat copies of the rows of its folders, which only a search shows
      val tag = (value as? PopupFactoryImpl.ActionItem)?.getClientProperty(ActionUtil.SEARCH_TAG)
      return tag != TAG_HIDDEN || mySpeedSearch.isHoldingFilter
    }
  }

  private inner class ContentPanelWithMaxWidth(border: PopupBorder) : MyContentPanel(border) {
    // AbstractPopup only uses the preferred size, so we coerce it instead of overriding the max size.
    override fun getPreferredSize(): Dimension? {
      return super.getPreferredSize().also {
        it.width = it.width.coerceAtMost(maxWidth)
      }
    }
  }

  private inner class MyListElementRenderer : PopupListElementRenderer<PopupFactoryImpl.ActionItem>(this) {
    private lateinit var mainPanel: JComponent
    private lateinit var mainPanelLayout: GroupLayout

    /**
     * A secondary label for a run configuration, right after its name. Separate from the secondary text, which says
     * which folder a configuration lives in and only while the list is being filtered.
     *
     * Created in [relayoutMainPanel], like the fields above: the base constructor lays the item out, so anything
     * initialized here would still be null by then and would overwrite itself afterwards.
     */
    private lateinit var secondaryLabel: JLabel

    override fun isShowSecondaryText(): Boolean = mySpeedSearch.isHoldingFilter

    override fun isShowSecondaryIcon(): Boolean = mySpeedSearch.isHoldingFilter

    override fun customizeComponent(
      list: JList<out PopupFactoryImpl.ActionItem?>?,
      value: PopupFactoryImpl.ActionItem?,
      isSelected: Boolean,
    ) {
      isReserveSpaceForExtraButtons = false // otherwise the name won't fit if the popup has the same width as the button
      val secondaryText = listOfNotNull(
        value?.let { configurationOfRow(it) }?.configuration?.secondaryLabel,
        value?.getClientProperty(ROW_GREY_TEXT),
      ).joinToString("  ").ifEmpty { null }
      secondaryLabel.text = secondaryText
      secondaryLabel.isVisible = secondaryText != null
      mainPanelLayout.invalidateLayout(mainPanel) // clear the cached preferred size
      super.customizeComponent(list, value, isSelected)
      if (value?.getClientProperty(NEEDS_RUN_CONFIG_NAME_TRIMMING) == true) {
        if (!isShowingTooltipForExtraButton) {
          myRendererComponent.setToolTipText(null) // we override the tool tip using getToolTipOverride()
        }
        ClientProperty.put(myTextLabel, SwingTextTrimmer.KEY, SwingTextTrimmer.createCustomTrimmer(object : SwingTextTrimmerStrategy {
          override fun trim(text: @NlsActions.ActionText String, metrics: FontMetrics, availableWidth: Int): String {
            return trimRunConfigurationName(text, availableWidth, GraphicsUtil.fontMetrics(metrics.font))
          }
        }))
        JLabelUtil.setTrimOverflow(myTextLabel, true)
      }
      else {
        // the rows share the renderer, so each row sets its own trimmer; a folder name that does not fit shows in the tooltip
        ClientProperty.put(myTextLabel, SwingTextTrimmer.KEY, SwingTextTrimmer.createCustomTrimmer(END_TRIMMER_STRATEGY))
        JLabelUtil.setTrimOverflow(myTextLabel, true)
      }
    }

    override fun getToolTipOverride(): @NlsContexts.Tooltip String? {
      if (isShowingTooltipForExtraButton) return null
      // A hack: this triggers com.intellij.ide.ui.laf.darcula.ui.DarculaLabelUI.layoutCL and updates the trimmer's status.
      // The width and height we have to trust here because we have nothing else.
      val trimmer = ClientProperty.get(myTextLabel, SwingTextTrimmer.KEY) ?: return null
      // the label calls the trimmer only for a text that does not fit, so the trimmer keeps the state of the last long row
      trimmer.setTrimmed(false)
      myTextLabel.getBaseline(myTextLabel.width, myTextLabel.height)
      return if (trimmer.isTrimmed) StringUtil.escapeXmlEntities(myTextLabel.text) else null
    }

    override fun layoutComponent(middleItemComponent: JComponent): JComponent {
      return super.layoutComponent(middleItemComponent.also { relayoutMainPanel(it) })
    }

    /**
     * A hack to fix the default layout of the renderer.
     *
     * It uses `BorderLayout` by default, which doesn't support shrinking of the west and east components.
     */
    private fun relayoutMainPanel(panel: JComponent) {
      mainPanel = panel
      secondaryLabel = JLabel().also {
        it.isEnabled = false
        it.foreground = UIManager.getColor("MenuItem.acceleratorForeground")
        it.border = JBUI.Borders.emptyLeft(6)
      }
      val components = panel.components.toList()
      panel.removeAll()
      // The secondary label belongs right after the name, before whatever the renderer put next.
      val leftComponents = if (components.isEmpty()) emptyList() else listOf(components.first(), secondaryLabel)
      val rightComponents = components.drop(1)
      val layout = GroupLayout(panel).also { mainPanelLayout = it }
      val hg = layout.createSequentialGroup()
      val vg = layout.createParallelGroup(GroupLayout.Alignment.BASELINE)
      layout.setHorizontalGroup(hg)
      layout.setVerticalGroup(vg)
      val height = JBUI.CurrentTheme.List.rowHeight()

      for ((i, c) in leftComponents.withIndex()) {
        // All the left components should be next to each other, and only the last one should expand, pushing the right components
        // (the secondary text and the shortcut) to the right.
        if (i == leftComponents.lastIndex) {
          hg.addComponent(c, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, 99999)
        }
        else {
          hg.addComponent(c)
        }
      }

      for (c in rightComponents) {
        hg.addComponent(c)
      }

      for (c in leftComponents + rightComponents) {
        // Vertically, they all should be the same size as the rest of the renderer, otherwise alignment issues will occur.
        vg.addComponent(c, height, height, height)
      }

      panel.layout = layout
    }
  }

  private inner class MyDnDTarget : DnDTarget {
    override fun update(aEvent: DnDEvent): Boolean {
      val from = (aEvent.attachedObject as? DraggedIndex)?.from
      if (from is Int) {
        val targetIndex: Int = list.locationToIndex(aEvent.point)
        val block = pinnedBlocks.firstOrNull { from in it }
        val possible: Boolean = block != null && targetIndex >= block.first && targetIndex <= block.first + block.size
        list.setDropTargetIndex(if (possible && wouldActuallyMove(from, targetIndex)) targetIndex else -1)
        aEvent.isDropPossible = possible
      }
      else {
        aEvent.isDropPossible = false
      }
      return false
    }

    override fun drop(aEvent: DnDEvent) {
      list.setDropTargetIndex(-1)
      val from = (aEvent.attachedObject as? DraggedIndex)?.from
      if (from is Int) {
        val targetIndex: Int = list.locationToIndex(aEvent.point)
        val block = pinnedBlocks.firstOrNull { from in it }
        if (block != null && targetIndex >= block.first && targetIndex <= block.first + block.size && wouldActuallyMove(from, targetIndex)) {
          (step as ActionPopupStep).reorderItems(from, targetIndex, 0)
          RunConfigurationStartHistory.getInstance(block.project).reorderItems(from - block.first, targetIndex - block.first)
          listModel.syncModel()
        }
      }
    }

    private fun wouldActuallyMove(from: Int, targetIndex: Int) = from != targetIndex && from + 1 != targetIndex

    override fun cleanUpOnLeave() {
      list.setDropTargetIndex(-1)
    }
  }

  private inner class MyDnDSource : DnDSource {
    override fun canStartDragging(action: DnDAction, dragOrigin: Point): Boolean {
      return (0 until pinnedSize).contains(list.locationToIndex(dragOrigin))
    }

    override fun startDragging(action: DnDAction, dragOrigin: Point): DnDDragStartBean? {
      val index: Int = list.locationToIndex(dragOrigin)
      if (index < 0) return null
      list.setOffsetFromElementTopForDnD { offsetFromElementTopForDnD(list, it) }
      return DnDDragStartBean(DraggedIndex(index))
    }
  }
}

@ApiStatus.Internal
open class AllRunConfigurationsToggle : DumbAwareToggleAction(), ActionRemoteBehaviorSpecification {
  init {
    templatePresentation.keepPopupOnPerform = KeepPopupOnPerform.Always
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
  override fun getBehavior(): ActionRemoteBehavior = ActionRemoteBehavior.FrontendThenBackend

  override fun isSelected(e: AnActionEvent): Boolean = RunConfigurationStartHistory.getInstance(e.project!!).state.allConfigurationsExpanded

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    RunConfigurationStartHistory.getInstance(e.project!!).state.allConfigurationsExpanded = state

    val inputEvent = e.inputEvent ?: return
    val jList = inputEvent.source as? JList<*>
    val listPopupModel = jList?.model as? ListPopupModel<*> ?: return
    listPopupModel.refilter()
    PopupUtil.getPopupContainerFor(jList).pack(true, true)
  }

  override fun update(e: AnActionEvent) {
    val project = e.project ?: run {
      e.presentation.isEnabledAndVisible = false
      return
    }
    super.update(e)
    e.presentation.isEnabledAndVisible = true
    e.presentation.icon =
      if (isSelected(e)) AllIcons.General.ChevronDown
      else AllIcons.General.ChevronRight

    if (e.presentation.text != templatePresentation.text) {
      // do not update the text when already showing
      return
    }

    val count = RunManager.getInstance(project).allSettings.size
    val textColor = ColorUtil.toHex(JBUI.CurrentTheme.StatusBar.Widget.FOREGROUND)
    val message = ExecutionBundle.message("run.toolbar.widget.all.configurations", """<a style="color:#$textColor;">$count</a>""")
    e.presentation.text = "<html>$message</html>"
  }
}

internal fun createRunConfigurationWithInlines(project: Project,
                                              conf: RunnerAndConfigurationSettings,
                                              runExecutor: Executor,
                                              debugExecutor: Executor?,
                                              isPinned: Boolean): AnAction {
  val activeExecutor = getActiveExecutor(project, conf)
  val showRerunAndStopButtons = !conf.configuration.isAllowRunningInParallel && activeExecutor != null
  val resumeAction = InlineResumeCreator.getInstance(project).getInlineResumeCreator(conf, false)

  val inlineActions = listOfNotNull(
    RunSpecifiedConfigExecutorAction(runExecutor, conf, false),
    StopConfigurationInlineAction(runExecutor, conf),
    resumeAction,
    if (debugExecutor != null) RunSpecifiedConfigExecutorAction(debugExecutor, conf, false) else null,
    if (debugExecutor != null) StopConfigurationInlineAction(debugExecutor, conf) else null,
    (if (activeExecutor != null &&
         activeExecutor != runExecutor &&
         activeExecutor != debugExecutor)
      StopConfigurationInlineAction(activeExecutor, conf)
    else null))

  for (it in inlineActions) {
    it.templatePresentation.keepPopupOnPerform = KeepPopupOnPerform.IfRequested
  }

  val inlineActionGroup = DefaultActionGroup(inlineActions)
  val exclude = executorFilterByParentGroupFactory(DefaultActionGroup(inlineActions))
  val extraGroup = AdditionalRunningOptions.getInstance(project).getAdditionalActions(conf, false)
  return object : SelectConfigAction(project, conf) {

    override fun update(e: AnActionEvent) {
      super.update(e)
      // This popup has its own truncation logic, so we replace the shortened name set by super().
      e.presentation.setText(configuration.name, false)
      e.presentation.putClientProperty(NEEDS_RUN_CONFIG_NAME_TRIMMING, true)
      val filtered = filterOutRunIfDebugResumeIsPresent(
        e, ActionGroupUtil.getVisibleActions(inlineActionGroup, e).toList())
      e.presentation.putClientProperty(ActionUtil.INLINE_ACTIONS, filtered)
      if (Registry.`is`("run.popup.show.inlines.for.active.configurations", false)) {
        val isRunning = getActiveExecutor(project, conf) != null
        filtered.forEach {
          e.updateSession.presentation(it).putClientProperty(ActionUtil.ALWAYS_VISIBLE_INLINE_ACTION, isRunning)
        }
      }
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
      var prefix = listOf<AnAction>(extraGroup)
      if (showRerunAndStopButtons) {
        val extraExecutor = if (activeExecutor === runExecutor) debugExecutor else runExecutor
        if (extraExecutor != null) {
          prefix = prefix + RunSpecifiedConfigExecutorAction(extraExecutor, conf, false)
        }
      }
      val pinAction = PinConfigurationAction(conf, isPinned)
      return (prefix + getDefaultChildren(exclude(e)) + pinAction).toTypedArray()
    }
  }
}

internal fun createCurrentFileWithInlineActions(project: Project,
                                               selectedFile: VirtualFile?,
                                               runExecutor: Executor,
                                               debugExecutor: Executor?): AnAction {
  if (DumbService.isDumb(project)) {
    return RunConfigurationsComboBoxAction.RunCurrentFileAction()
  }
  val psiFile = selectedFile?.findPsiFile(project)
  val configs = psiFile?.let { ExecutorAction.getRunConfigsForCurrentFile(it, false) } ?: emptyList()

  val runRunningConfig = configs.firstOrNull { checkIfRunWithExecutor(it, runExecutor, project) }
  val debugRunningConfig = configs.firstOrNull { debugExecutor != null && checkIfRunWithExecutor(it, debugExecutor, project) }

  val inlineActions = listOfNotNull(
    RunCurrentFileExecutorAction(runExecutor),
    runRunningConfig?.let { StopConfigurationInlineAction(runExecutor, it) },
    if (debugExecutor != null) RunCurrentFileExecutorAction(debugExecutor) else null,
    debugRunningConfig?.let { StopConfigurationInlineAction(runExecutor, it) },
  )

  for (it in inlineActions) {
    it.templatePresentation.keepPopupOnPerform = KeepPopupOnPerform.IfRequested
  }

  val exclude = executorFilterByParentGroupFactory(DefaultActionGroup(inlineActions))
  return object : RunConfigurationsComboBoxAction.RunCurrentFileAction() {
    init {
      templatePresentation.putClientProperty(ActionUtil.INLINE_ACTIONS, inlineActions)
    }
    override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
      var prefix = emptyList<AnAction>()
      if (debugRunningConfig != null) prefix = prefix + RunCurrentFileExecutorAction(runExecutor)
      if (runRunningConfig != null && debugExecutor != null) prefix = prefix + RunCurrentFileExecutorAction(debugExecutor)
      return (prefix + getDefaultChildren(exclude(e))).toTypedArray()
    }
  }
}

private fun checkIfRunWithExecutor(config: RunnerAndConfigurationSettings, executor: Executor, project: Project): Boolean {
  if (ProgramRunner.getRunner(executor.id, config.configuration) == null) return false
  return getActiveExecutor(project, config) === executor
}

private fun getActiveExecutor(project: Project, conf: RunnerAndConfigurationSettings): Executor? {
  val executionManager = ExecutionManagerImpl.getInstance(project)
  return executionManager.getRunningDescriptors { conf === it }.flatMap { executionManager.getExecutors(it) }.firstOrNull()
}

fun createStopPopup(context: DataContext, project: Project): JBPopup = createStopPopup(context, listOf(project))

/**
 * The stop popup of the new UI run toolbar: a row for each stoppable descriptor of [projects], in the order of the projects,
 * and the row "Stop All" that stops the stoppable descriptors that [projects] have at the click.
 * A popup for several projects shows the name of the project on each row. A hidden guest is no project for the user, see
 * [IdeFrameGuests.isHiddenGuest]: it does not count as one of several projects, and its rows show no project name.
 */
internal fun createStopPopup(context: DataContext, projects: List<Project>): JBPopup {
  val group = DefaultActionGroup()
  var count = 0
  val namedProjects = projects.filterNot(IdeFrameGuests::isHiddenGuest)
  for (project in projects) {
    for ((descr, settings) in getStoppableDescriptors(project)) {
      val name = settings?.shortenName() ?: descr.displayName
      group.add(DumbAwareAction.create(ExecutionBundle.message("stop.item.new.ui.popup", name)) {
        ExecutionManagerImpl.stopProcess(descr)
      }.also {
        if (namedProjects.size > 1 && project in namedProjects) {
          it.templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, project.name)
        }
      })
      count++
    }
  }
  group.addSeparator()
  val textColor = ColorUtil.toHex(JBUI.CurrentTheme.StatusBar.Widget.FOREGROUND)
  val message = ExecutionBundle.message("stop.all.new.ui.popup", """<a style="color:#$textColor;">$count</a>""")
  group.add(DumbAwareAction.create("""<html>$message</html>""") {
    for (project in projects) {
      if (project.isDisposed) continue
      getStoppableDescriptors(project).forEach { (descr, _) -> ExecutionManagerImpl.stopProcess(descr) }
    }
  }.also {
    it.copyShortcutFrom(ActionManager.getInstance().getAction(IdeActions.ACTION_STOP_PROGRAM))
  })
  return JBPopupFactory.getInstance().createActionGroupPopup(
    null,
    group,
    context,
    JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
    true,
    ActionPlaces.getPopupPlace(ActionPlaces.MAIN_TOOLBAR)
  )
}

fun runCounterToString(e: AnActionEvent, stopCount: Int): String =
  if (stopCount > 9 && e.place == ActionPlaces.NEW_UI_RUN_TOOLBAR) {
    "9+"
  }
  else {
    stopCount.toString()
  }

internal class PinConfigurationAction(val conf: RunnerAndConfigurationSettings, isPinned: Boolean)
  : DumbAwareAction() {
  init {
    templatePresentation.text = getText(isPinned)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  private fun getText(isPinned: Boolean): @Nls String =
    if (isPinned) ExecutionBundle.message("run.toolbar.widget.dropdown.unpin.action.text")
    else ExecutionBundle.message("run.toolbar.widget.dropdown.pin.action.text")

  override fun update(e: AnActionEvent) {
    val project = FrameRunConfigurations.projectOf(conf, e.project ?: return)
    e.presentation.keepPopupOnPerform = KeepPopupOnPerform.IfPreferred
    e.presentation.text = getText(RunConfigurationStartHistory.getInstance(project).pinned().contains(conf.uniqueID))
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = FrameRunConfigurations.projectOf(conf, e.project ?: return)
    RunConfigurationStartHistory.getInstance(project).togglePin(conf)
  }
}

internal class StopConfigurationInlineAction(val executor: Executor, val settings: RunnerAndConfigurationSettings)
  : DumbAwareAction() {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {
    val project = FrameRunConfigurations.projectOf(settings, e.project ?: return)
    getRunningDescriptor(project)?.let { ExecutionManagerImpl.stopProcess(it) }
  }

  override fun update(e: AnActionEvent) {
    val project = e.project?.let { FrameRunConfigurations.projectOf(settings, it) }
    val presentation = e.presentation

    if (project == null) {
      presentation.isEnabledAndVisible = false
      return
    }

    presentation.text = ExecutionBundle.message("run.toolbar.widget.stop.description", settings.shortenName())
    presentation.icon = AllIcons.Actions.Suspend

    presentation.isEnabledAndVisible = getRunningDescriptor(project) != null
  }

  private fun getRunningDescriptor(project: Project): RunContentDescriptor? {
    val executionManager = ExecutionManagerImpl.getInstance(project)
    val runningDescriptors = executionManager.getRunningDescriptors { settings === it }
    for (desc in runningDescriptors) {
      if (executionManager.getExecutors(desc).contains(executor)) return desc
    }

    return null
  }
}

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class RunStatusHistory {
  private val history = WeakHashMap<RunnerAndConfigurationSettings, MutableList<RunElement>>()

  class RunElement(
    val executorId: String,
    var state: RunState
  )

  private val lock = ReentrantReadWriteLock()

  fun changeState(setting: RunnerAndConfigurationSettings, executorId: String, state: RunState): Unit = lock.write {
    val runElements = history.computeIfAbsent(setting) {
      ArrayList(5)
    }
    runElements.firstOrNull { it.executorId == executorId }?.let { it.state = state } ?: runElements.add(RunElement(executorId, state))
  }

  fun firstOrNull(setting: RunnerAndConfigurationSettings?, predicate: Predicate<RunElement> = Predicate { true }): RunElement? = lock.read {
    setting ?: return null

    return history[setting]?.firstOrNull { predicate.test(it) }
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): RunStatusHistory = project.service()
  }
}

@Service(Service.Level.PROJECT)
@State(name = "RunConfigurationStartHistory", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
@ApiStatus.Internal
class RunConfigurationStartHistory(private val project: Project) : PersistentStateComponent<RunConfigurationStartHistory.State> {
  class State {
    @XCollection(style = XCollection.Style.v2)
    @OptionTag("element")
    var history: MutableSet<Element>

    @XCollection(style = XCollection.Style.v2)
    @OptionTag("element")
    var pinned: MutableSet<Element>

    var allConfigurationsExpanded: Boolean

    constructor() {
      history = mutableSetOf()
      pinned = mutableSetOf()
      allConfigurationsExpanded = false
    }

    internal constructor(history: MutableSet<Element>, pinned: MutableSet<Element>, allConfigurationsExpanded: Boolean) {
      this.history = history
      this.pinned = LinkedHashSet(pinned)
      this.allConfigurationsExpanded = allConfigurationsExpanded
    }
  }

  @Tag("element")
  data class Element(
    @Attribute
    var setting: String? = "",
  ) {
    /**
     * The time of the last start in milliseconds, or 0 for an entry of an older version.
     * It orders the recent configurations of the projects of one frame. It is no part of the identity of the entry.
     */
    @Attribute
    var startTime: Long = 0
  }

  fun pinned(): Set<String> {
    return _state.pinned.asSequence().mapNotNull { it.setting }.toSet()
  }

  fun history(): Set<String> {
    return _state.history.asSequence().mapNotNull { it.setting }.toSet()
  }

  /** The unique id and the start time of each entry of the history, the last start first, see [Element.startTime]. */
  internal fun historyStartTimes(): List<Pair<String, Long>> {
    return _state.history.mapNotNull { element -> element.setting?.let { it to element.startTime } }
  }

  fun togglePin(setting: RunnerAndConfigurationSettings) {
    val element = Element(setting.uniqueID)
    val wasPinned = _state.pinned.contains(element)
    val newPinned = _state.pinned.toMutableList().also {
      if (wasPinned) {
        it.remove(element)
      }
      else {
        it.add(element)
      }
    }.toMutableSet()
    _state = State(_state.history, newPinned, _state.allConfigurationsExpanded)
    project.messageBus.syncPublisher(TOPIC).togglePin(setting)
  }

  fun reorderItems(from: Int, where: Int) {
    val list = _state.pinned.toMutableList()
    list.add(where, list[from])
    list.removeAt(if (where < from) from + 1 else from)
    _state = State(_state.history, list.toMutableSet(), _state.allConfigurationsExpanded)
  }

  fun register(setting: RunnerAndConfigurationSettings) {
    _state = State(_state.history.take(max(5, _state.pinned.size + recentLimit * 2)).toMutableList().apply {
      add(0, Element(setting.uniqueID).also { it.startTime = System.currentTimeMillis() })
    }.toMutableSet(), _state.pinned, _state.allConfigurationsExpanded)
    project.messageBus.syncPublisher(TOPIC).register(setting)
  }

  private var _state = State()

  override fun getState(): State = _state

  override fun loadState(state: State) {
    _state = state
  }

  fun reloadState() {
    _state = State(_state.history, _state.pinned, _state.allConfigurationsExpanded)
  }

  interface Listener {
    fun togglePin(setting: RunnerAndConfigurationSettings) {}
    fun register(setting: RunnerAndConfigurationSettings) {}
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): RunConfigurationStartHistory = project.service()

    @Topic.ProjectLevel
    val TOPIC: Topic<Listener> = Topic("RunConfigurationStartHistory events", Listener::class.java)
  }
}

internal class ExecutionReasonableHistoryManager : ProjectActivity {
  override suspend fun execute(project: Project) {
    project.messageBus.simpleConnect().subscribe(ExecutionManager.EXECUTION_TOPIC, MyExecutionListener { executorId, env, state ->
      getPersistedConfiguration(env.runnerAndConfigurationSettings)?.let { conf ->
        RunStatusHistory.getInstance(env.project).changeState(conf, executorId, state)
      }
      ActivityTracker.getInstance().inc() // needed to update the run toolbar
    })
  }
}

private open class MyExecutionListener(
  val onAnyChange: (executorId: String, env: ExecutionEnvironment, reason: RunState) -> Unit
) : ExecutionListener {
  override fun processStartScheduled(executorId: String, env: ExecutionEnvironment) {
    onAnyChange(executorId, env, RunState.SCHEDULED)
  }

  override fun processNotStarted(executorId: String, env: ExecutionEnvironment, cause: Throwable?) {
    onAnyChange(executorId, env, RunState.NOT_STARTED)
  }

  override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
    onAnyChange(executorId, env, RunState.STARTED)
  }

  override fun processTerminating(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
    onAnyChange(executorId, env, RunState.TERMINATING)
  }

  override fun processTerminated(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler, exitCode: Int) {
    onAnyChange(executorId, env, RunState.TERMINATED)
  }
}

@ApiStatus.Internal
enum class RunState {
  UNDEFINED,
  SCHEDULED,
  NOT_STARTED,
  STARTED,
  TERMINATING,
  TERMINATED;
}

private fun getPersistedConfiguration(configuration: RunnerAndConfigurationSettings?): RunnerAndConfigurationSettings? {
  var conf: RunProfile = (configuration ?: return null).configuration
  conf = ExecutionManagerImpl.getDelegatedRunProfile(conf) ?: conf
  val project = configuration.configuration.project ?: return null
  if (project.isDisposed) return null
  return RunManager.getInstance(project).allSettings.find { it.configuration == conf }
}

@Nls
private fun RunnerAndConfigurationSettings.shortenName() = Executor.shortenNameIfNeeded(name)
