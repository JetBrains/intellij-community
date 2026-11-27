// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplaceNegatedIsEmptyWithIsNotEmpty", "PrivatePropertyName", "ReplacePutWithAssignment")

package com.intellij.openapi.fileEditor.impl

import com.intellij.codeWithMe.ClientId
import com.intellij.diagnostic.Activity
import com.intellij.diagnostic.ActivityCategory
import com.intellij.diagnostic.ActivityImpl
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.diagnostic.StartUpPerformanceService
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.featureStatistics.fusCollectors.FileEditorCollector
import com.intellij.featureStatistics.fusCollectors.FileEditorCollector.EmptyStateCause
import com.intellij.frontend.FrontendApplicationInfo
import com.intellij.frontend.FrontendType
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.readAction
import com.intellij.openapi.client.ClientProjectSession
import com.intellij.openapi.client.ClientSessionsManager
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.ClientFileEditorManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.StartupContent
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.skeleton.rendering.EditorSkeletonFadeIn
import com.intellij.openapi.fileEditor.impl.text.FileEditorDropHandler
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.compositeScopeFor
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabUiListener
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.keymap.Keymap
import com.intellij.openapi.keymap.KeymapManagerListener
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectLocator
import com.intellij.openapi.ui.Divider
import com.intellij.openapi.ui.OnePixelDivider
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileTooBigException
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.FileIdAdapter
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileWithoutContent
import com.intellij.openapi.wm.FocusWatcher
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.IdeFocusTraversalPolicy
import com.intellij.openapi.wm.ex.IdeFrameEx
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.FloatingDecorator
import com.intellij.openapi.wm.impl.FocusManagerImpl
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.FrameTitleBuilder
import com.intellij.openapi.wm.impl.IdeBackgroundUtil
import com.intellij.openapi.wm.impl.IdeFrameImpl
import com.intellij.openapi.wm.impl.ProjectFrameHelper
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.workspace
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.platform.fileEditor.parseFileEntry
import com.intellij.platform.fileEditor.writeWindow
import com.intellij.platform.ide.IdeFingerprint
import com.intellij.platform.ide.ideFingerprint
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.progress.createProgressPipe
import com.intellij.testFramework.LightVirtualFileBase
import com.intellij.ui.BorderPainter
import com.intellij.ui.ClientProperty
import com.intellij.ui.ComponentUtil
import com.intellij.ui.DefaultBorderPainter
import com.intellij.ui.DirtyUI
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.JBColor
import com.intellij.ui.LayeredIcon
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.icons.decodeCachedImageIconFromByteArray
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.ExceptionUtil
import com.intellij.util.IconUtil
import com.intellij.util.PlatformUtils
import com.intellij.util.StartupUiGate
import com.intellij.util.computeFileIconImpl
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.JBRectangle
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.jsonDomToXml
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.awt.AWTEvent
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Font
import java.awt.Graphics
import java.awt.KeyEventPostProcessor
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.AWTEventListener
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.beans.PropertyChangeListener
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicReference
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSplitPane
import javax.swing.SwingUtilities
import javax.swing.TransferHandler
import javax.swing.UIManager
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val OPEN_FILES_ACTIVITY = Key.create<Activity>("open.files.activity")
private val LOG = logger<EditorsSplitters>()
private const val IDE_FINGERPRINT: @NonNls String = "ideFingerprint"
private val DEFAULT_STARTUP_PAINT_REPORT_TIMEOUT = 30.seconds

/** The startup activity of a non-text editor that has no [StartupContent] marker. */
@VisibleForTesting
internal const val NON_TEXT_EDITOR_RESTORING_TILL_PAINT: @NonNls String = "non-text editor restoring till paint"

@Suppress("LeakingThis", "IdentifierGrammar")
@DirtyUI
open class EditorsSplitters internal constructor(
  /** The workspace manager of the tree, or `null` with no workspace. */
  @Internal internal val workspaceManager: WorkspaceFileEditorManagerImpl?,
  // FIXME[khb]: per-project workaround, will be removed
  //  The splitters belong to the tree of one project manager, and their workspace manager can be `null`.
  //  The future form: `private val tree: ProjectEditorTree`, the one tree. It gives `workspaceManager`, never `null`, and `hostProject`.
  private val treeOwner: ProjectFileEditorManager,
  /** `true` for the main splitters of a tree, `false` for a dock window. */
  @Internal internal val isMainTree: Boolean,
  @Internal @JvmField val coroutineScope: CoroutineScope,
) : JPanel(EditorsSplittersLayout()), UISettingsListener {
  // FIXME[khb]: per-project workaround, will be removed
  //  A site of the tab UI can still read the project manager that owns the tree.
  //  The future form: no `manager`. A site reads the project of a composite, `hostProject` or `activeProject`.
  @Deprecated("The tab UI has no project manager. Use the project of a composite.")
  @get:Internal
  val manager: FileEditorManagerImpl
    get() = treeOwner as FileEditorManagerImpl

  /** The workspace of the tree. `null` where the project of the tree has no workspace. */
  @get:ApiStatus.Experimental
  val workspace: Workspace?
    get() = workspaceManager?.workspace

  // FIXME[khb]: per-project workaround, will be removed
  //  The future form: `tree.hostProject`.
  /** The project that owns the frame of the tree. */
  @OptIn(LegacyWorkspaceHostApi::class)
  internal val hostProject: Project
    get() = workspaceManager?.workspace?.hostProject ?: treeOwner.project

  /** The active project of the frame, for a drop and an action with no tab. */
  internal val activeProject: Project
    get() = IdeFrameGuests.activeProjectOf(hostProject)

  // FIXME[khb]: per-project workaround, will be removed
  //  With no workspace manager, the splitters call the listener of the project manager that owns the tree.
  //  The future form: the tab UI publishes only through `workspaceManager.tabUiPublisher`.
  /** The publisher of the tab UI events on the workspace bus. With no workspace, the listener of the manager of the tree. */
  internal val tabUiPublisher: EditorTabUiListener
    get() = workspaceManager?.tabUiPublisher ?: manager.tabUiListener

  /** Tells the listeners that the tab UI holds [composite] no more. When no listener disposed it, this call disposes it. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun releaseComposite(composite: EditorComposite) {
    tabUiPublisher.compositeReleased(composite)
    if (!composite.isDisposeStarted) {
      Disposer.dispose(composite)
    }
  }

  companion object {
    const val SPLITTER_KEY: @NonNls String = "EditorsSplitters"

    fun findDefaultComponentInSplitters(project: Project?): JComponent? {
      val splitters = getSplittersToFocus(project) ?: return null
      // an editor area with no editor in it still has a default component when its empty state claims focus — that is what Focus Editor
      // and a tool window returning focus reach there
      return splitters.currentCompositeFlow.value?.preferredFocusedComponent ?: splitters.emptyStatePreferredFocusedComponent()
    }

    @JvmStatic
    fun focusDefaultComponentInSplittersIfPresent(project: Project): Boolean {
      findDefaultComponentInSplitters(project)?.let {
        // not requestFocusInWindow because if a floating or windowed tool window is deactivated (or, ESC pressed to focus editor),
        // then we should focus our window
        it.requestFocus()
        if (StartupUiUtil.isWaylandToolkit()) {
          ComponentUtil.getWindow(it)?.toFront()
        }
        return true
      }
      return false
    }
  }

  private val _currentWindowFlow = MutableStateFlow<EditorWindow?>(null)

  @JvmField
  internal val currentWindowFlow: StateFlow<EditorWindow?> = _currentWindowFlow.asStateFlow()

  @JvmField
  internal val currentCompositeFlow: StateFlow<EditorComposite?>

  @JvmField
  internal val currentFileEditorFlow: StateFlow<FileEditor?>

  val currentWindow: EditorWindow?
    get() = _currentWindowFlow.value

  internal var lastFocusGainedTime: Long = 0L
    private set

  private var previousFocusGainedTime: Long = 0L

  /** Emits after each write of [lastFocusGainedTime]. */
  private val focusOrderChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  private val windows = CopyOnWriteArraySet<EditorWindow>()
  private val emptyStateComponentController = EditorEmptyStateComponentController(
    splitters = this,
    coroutineScope = coroutineScope,
    showEmptyState = ::shouldShowRichEmptyState,
  )

  // temporarily used during initialization of non-main editor splitters
  private val state = AtomicReference<EditorSplitterState?>()

  private var emptyStatePresentationReady: Boolean = true

  /**
   * The skeleton of the saved layout until the startup restore ends, see [showStartupSkeleton]. Only the EDT writes it.
   */
  @Volatile
  private var startupSkeleton: EditorsSplittersStartupSkeleton? = null

  // the first paint after the startup restore is reported to the startup timeline
  private var reportStartupPaint = false

  // the start of the startup content activity: the start of the editor restore, or the end of a restore that had nothing to restore
  private var startupContentStart = 0L

  private var editorAreaPaintReported = false

  // the restore of this area decides the startup content, see `finishStartupEditorRestore`
  private var ownsStartupContent = false

  private var awaitedStartupContent: StartupContent? = null

  private var startupPaintReportTimeout: Duration = DEFAULT_STARTUP_PAINT_REPORT_TIMEOUT

  private var isShownForStartupPaint: (Component) -> Boolean = Component::isShowing

  /**
   * How many times presentation of the empty state has been held back while project open is still opening editors of its own
   * (see `IdeProjectFrameAllocator`). The empty state is prepared under a hold, but not shown.
   *
   * A counter rather than a flag, so that a repeated or unbalanced release cannot strand presentation held.
   */
  private var startupPresentationHolds: Int = 0

  /**
   * Set once project open has given up on releasing its own hold (see [abandonStartupEmptyStatePresentationHold]).
   *
   * From then on a hold is refused rather than counted, because the code that would have released it is gone: restoring takes its hold
   * uninterruptibly, so it can still arrive after project open has been cancelled, and a hold nobody releases leaves this area blank
   * for as long as the project stays open.
   */
  private var startupPresentationAbandoned: Boolean = false

  /**
   * Whether a hold was ever taken, so that a release nobody paired can be told apart from a release that had nothing to pair with.
   *
   * Project open releases its hold unconditionally, but takes it only once restoring has returned a component — an open cancelled
   * before that point releases a hold it never took, which is ordinary rather than a defect worth warning about.
   */
  private var startupPresentationHoldTaken: Boolean = false

  /**
   * Set when startup finds no editor state to restore (see [markNoEditorsToRestore]).
   *
   * The release of the last startup hold then reports the empty state, because no restore reports it.
   */
  private var noEditorsToRestore: Boolean = false

  private val splittersLayout: EditorsSplittersLayout
    get() = layout as EditorsSplittersLayout

  @JvmField
  internal var insideChange: Int = 0

  private val iconUpdateChannel: MergingUpdateChannel<VirtualFile> = MergingUpdateChannel(delay = 10.milliseconds) { toUpdate ->
    for (file in toUpdate) {
      updateFileIcon(file)
    }
  }

  internal val currentFile: VirtualFile?
    get() = currentCompositeFlow.value?.file

  private fun showEmptyText(): Boolean = (currentWindow?.files() ?: emptySequence()).none()

  private fun shouldShowRichEmptyState(): Boolean = showEmptyText() && emptyStatePresentationReady

  private fun shouldDelayEmptyStatePresentation(state: EditorSplitterState): Boolean = state.hasFileEntries && shouldReopenEditorsOnStartup()

  @TestOnly
  internal fun isEmptyStateComponentCreationPending(): Boolean = emptyStateComponentController.isCreationPending()

  internal fun suppressRichEmptyStateComponents() {
    emptyStateComponentController.suppressRichComponents()
  }

  internal fun enableRichEmptyStateComponents() {
    emptyStateComponentController.enableRichComponents()
  }

  /**
   * Whether this area's empty state takes the focus an editor would have taken, so that whoever else focuses something on an empty
   * editor area — project open activating the Project tool window — can leave it to the empty state instead.
   */
  @Internal
  @RequiresEdt
  fun emptyStateClaimsFocus(): Boolean = emptyStateComponentController.claimsFocus()

  /** The default focus component of an area with no editor in it; `null` unless a mounted empty state claims focus. */
  @Internal
  @RequiresEdt
  fun emptyStatePreferredFocusedComponent(): JComponent? = emptyStateComponentController.preferredFocusedComponent()

  /**
   * Asks this area's empty state to take focus once it is presented — where the platform would have focused an editor: project open
   * that restored none, and an area whose last tab the user just closed.
   *
   * @param onFocusUnclaimed run on the EDT when the claim leaves that focus unclaimed, so that whoever stood down for it can focus its
   * own target after all; see [EditorEmptyStateComponentController.requestFocusWhenPresented].
   */
  @Internal
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun requestEmptyStateFocusWhenPresented(onFocusUnclaimed: (() -> Unit)? = null) {
    emptyStateComponentController.requestFocusWhenPresented(onFocusUnclaimed)
  }

  /** The awaitable form used when a startup owner must not give another component focus before this claim's focus transfer finishes. */
  @RequiresEdt
  internal fun requestEmptyStateFocusWhenPresentedAsync(onFocusUnclaimed: (() -> Unit)? = null): Deferred<Unit> {
    return emptyStateComponentController.requestFocusWhenPresented(onFocusUnclaimed)
  }

  /**
   * Whether this area's empty state has been asked to take focus and has not settled that claim yet, so that whoever else would focus
   * something on an empty editor area can leave it to the empty state — see [requestEmptyStateFocusWhenPresented].
   */
  @Internal
  @RequiresEdt
  fun isEmptyStateFocusRequestPending(): Boolean = emptyStateComponentController.isFocusRequestPending()

  @TestOnly
  internal fun setEmptyStateComponentFocusRequesterForTests(requester: ((JComponent, () -> Unit) -> Unit)?) {
    emptyStateComponentController.setFocusRequesterForTests(requester)
  }

  /**
   * Holds back presentation of the empty state while project open may still open editors of its own — the welcome tab, a README, a
   * file named on the command line, What's New, a file a project wizard generated.
   *
   * The empty state is still prepared under the hold, so the wait costs no latency; see [endStartupEmptyStatePresentationHold].
   *
   * Taking or releasing a hold can settle the empty state on the spot, which mounts or disposes a provider's component and therefore
   * takes the write-intent lock. So this must be called from a context where that lock may be taken — the legacy `Dispatchers.EDT` or
   * `invokeLater`, not the strict `Dispatchers.UI`, which forbids taking it rather than merely not carrying it.
   */
  @RequiresEdt
  internal fun beginStartupEmptyStatePresentationHold() {
    if (startupPresentationAbandoned) {
      return
    }
    startupPresentationHolds++
    startupPresentationHoldTaken = true
    applyStartupPresentationHolds()
  }

  /**
   * Reports that project open is done opening editors, so whatever this area shows now is what it keeps.
   *
   * That is knowledge rather than a guess, so an empty state prepared under the hold is presented without the creation delay that
   * exists only to hide a flash before an editor appears. Rich components are therefore enabled *before* the gate opens: a creation
   * that only becomes possible here then starts under a closed gate and mounts at once, instead of waiting out that delay.
   *
   * Must be called where the write-intent lock may be taken; see [beginStartupEmptyStatePresentationHold].
   */
  @RequiresEdt
  internal fun endStartupEmptyStatePresentationHold() {
    if (startupPresentationHolds > 0) {
      startupPresentationHolds--
    }
    else if (startupPresentationHoldTaken && !startupPresentationAbandoned) {
      // the counter exists so that an unbalanced release cannot strand presentation, not so that one can pass unnoticed
      LOG.warn("Editor empty state presentation hold released more often than it was taken")
    }
    enableRichEmptyStateComponents()
    applyStartupPresentationHolds()
    if (startupPresentationHolds == 0) {
      logEmptyStateIfNoEditorsWereRestored()
    }
  }

  /**
   * Reports that startup found no editor state to restore.
   *
   * Call it under the startup hold, before project open releases it.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun markNoEditorsToRestore() {
    noEditorsToRestore = true
  }

  /**
   * Reports the empty state once, when startup restored no editors and project open opened none of its own.
   */
  private fun logEmptyStateIfNoEditorsWereRestored() {
    if (!noEditorsToRestore) {
      return
    }
    noEditorsToRestore = false
    if (EditorEmptyTextPainter.isEnabled() && showEmptyText()) {
      FileEditorCollector.logEditorEmptyState(hostProject, EmptyStateCause.NO_EDITORS_TO_RESTORE)
    }
  }

  /**
   * Reports that project open will not release the hold it took, because it failed or was cancelled before it got that far.
   *
   * Unlike [endStartupEmptyStatePresentationHold] this does not pair with one hold: it ends the whole startup hold, including a hold
   * still on its way in from a restore that outlived project open. Whatever the editor area shows at that point is what it keeps,
   * which is the same conclusion the ordinary release draws — reached by giving up rather than by finishing.
   *
   * Must be called where the write-intent lock may be taken; see [beginStartupEmptyStatePresentationHold].
   */
  @RequiresEdt
  internal fun abandonStartupEmptyStatePresentationHold() {
    startupPresentationAbandoned = true
    startupPresentationHolds = 0
    enableRichEmptyStateComponents()
    applyStartupPresentationHolds()
  }

  /**
   * Reports that startup editor restoring is over, so the empty state may start being prepared.
   *
   * Whether it is also shown right away is decided separately, by [beginStartupEmptyStatePresentationHold] and its release.
   */
  @RequiresEdt
  internal fun finishStartupEditorRestore() {
    disposeStartupSkeleton()
    emptyStatePresentationReady = true
    if (!coroutineScope.isActive) {
      return
    }
    reportStartupPaint = isMainTree
    // a JetBrains Client restores no editor of its own, so its editors come later, and the daemon reports them
    ownsStartupContent = reportStartupPaint && shouldReopenEditorsOnStartup()
    if (reportStartupPaint) {
      startupContentStart = (manager.project.getUserData(OPEN_FILES_ACTIVITY) as? ActivityImpl)?.start ?: StartUpMeasurer.getCurrentTime()
      // the selected editor can stay hidden, and `isPaintingOrigin` must not stay true for the life of the frame
      val context = Dispatchers.UI + ModalityState.any().asContextElement() + CoroutineName("EditorSplitters startup paint report timeout")
      coroutineScope.launch(context) {
        delay(startupPaintReportTimeout)
        endStartupPaintReportOnTimeout()
      }
    }
    if (isMainTree && shouldReopenEditorsOnStartup()) {
      enableRichEmptyStateComponents()
    }
    // restoring disposes whatever was there before it started, so an update is due whether or not this enabled anything
    updateEmptyStateComponent()
  }

  private fun applyStartupPresentationHolds() {
    emptyStateComponentController.setPresentationAllowed(startupPresentationHolds == 0)
  }

  @TestOnly
  internal fun setEmptyStateComponentCreationDelayForTests(delay: Duration?) {
    emptyStateComponentController.setCreationDelayForTests(delay)
  }

  @TestOnly
  internal fun setEmptyStateComponentPresentationGateTimeoutForTests(timeout: Duration?) {
    emptyStateComponentController.setPresentationGateTimeoutForTests(timeout)
  }

  @TestOnly
  internal fun resetStartupEmptyStatePresentationHoldForTests() {
    startupPresentationHolds = 0
    startupPresentationAbandoned = false
    startupPresentationHoldTaken = false
    noEditorsToRestore = false
    applyStartupPresentationHolds()
  }

  @TestOnly
  internal fun setEmptyStateComponentCreationGateForTests(gate: (suspend () -> Unit)?) {
    emptyStateComponentController.setCreationGateForTests(gate)
  }

  internal val openFileList: List<VirtualFile>
    get() {
      return windows.asSequence()
        .flatMap { window -> window.composites().map { it.file } }
        .distinct()
        .toList()
    }

  val selectedFiles: Array<VirtualFile>
    get() {
      val virtualFiles = VfsUtilCore.toVirtualFileArray(windows.mapNotNull { it.selectedFile })
      currentFile?.let { currentFile ->
        for (i in virtualFiles.indices) {
          if (virtualFiles[i] == currentFile) {
            virtualFiles[i] = virtualFiles[0]
            virtualFiles[0] = currentFile
            break
          }
        }
      }
      return virtualFiles
    }

  init {
    background = JBColor.namedColor("Editor.background", IdeBackgroundUtil.getIdeBackgroundColor())
    val propertyChangeListener = PropertyChangeListener { e ->
      val propName = e.propertyName
      if (propName == "Editor.background" || propName == "Editor.foreground" || propName == "Editor.shortcutForeground") {
        repaint()
      }
    }
    UIManager.getDefaults().addPropertyChangeListener(propertyChangeListener)
    coroutineScope.coroutineContext.job.invokeOnCompletion { UIManager.getDefaults().removePropertyChangeListener(propertyChangeListener) }
    MyFocusWatcher().install(this)

    focusTraversalPolicy = MyFocusTraversalPolicy(this)
    isFocusTraversalPolicyProvider = true
    transferHandler = MyTransferHandler(this)
    ApplicationManager.getApplication().messageBus.connect(coroutineScope)
      .subscribe(KeymapManagerListener.TOPIC, object : KeymapManagerListener {
        override fun activeKeymapChanged(keymap: Keymap?) {
          invalidate()
          repaint()
        }
      })
    EditorEmptyStateComponentProvider.EP_NAME.addChangeListener(coroutineScope) {
      rebuildEmptyStateComponent()
    }
    EditorEmptyTextProvider.EP_NAME.addChangeListener(coroutineScope) {
      rebuildEmptyStateComponent()
    }
    enableEditorActivationOnEscape()

    coroutineScope.launch(CoroutineName("EditorSplitters file icon update")) {
      iconUpdateChannel.start()
    }

    @Suppress("OPT_IN_USAGE")
    currentCompositeFlow = _currentWindowFlow
      .flatMapLatest { editorWindow ->
        if (editorWindow == null) {
          flowOf(null)
        }
        else {
          val flow = editorWindow.currentCompositeFlow
          if (flow.value == null) {
            LOG.debug {
              "editor window is selected but no editor composite yet, please avoid such selection (editorWindow=$editorWindow)"
            }
          }
          flow
        }
      }
      .stateIn(coroutineScope, SharingStarted.Lazily, null)

    @Suppress("OPT_IN_USAGE")
    currentFileEditorFlow = currentCompositeFlow
      .flatMapLatest { composite ->
        composite?.selectedEditorWithProvider?.map { it?.fileEditor } ?: flowOf(null)
      }
      .stateIn(coroutineScope, SharingStarted.Lazily, null)

    coroutineScope.launch(CoroutineName("EditorSplitters frame title update")) {
      @Suppress("OPT_IN_USAGE")
      currentCompositeFlow
        .debounce(100.milliseconds)
        .collectLatest { composite ->
          // some providers depend on editor list (DiffEditorTabTitleProvider)
          composite?.waitForAvailableWithoutTriggeringInit()
          updateFrameTitle()
        }
    }

    coroutineScope.launch(CoroutineName("EditorSplitters current window change")) {
      val publisher = ApplicationManager.getApplication().messageBus.syncPublisher(EditorWindowListener.TOPIC)
      merge(currentWindowFlow, currentCompositeFlow, focusOrderChanges)
        .conflate()
        .collect {
          withContext(Dispatchers.EDT) {
            runCatching { publisher.currentWindowChanged(manager) }.getOrLogException(LOG)
          }
        }
    }

    updateEmptyStateComponent()
  }

  fun clear() {
    val windows = windows.toList()
    this.windows.clear()
    for (window in windows) {
      window.dispose()
    }

    disposeEmptyStateComponents()
    clearEditorComponent()
    setCurrentWindow(window = null)
    updateEmptyStateComponent()
    // revalidate doesn't repaint correctly after "Close All"
    repaint()
  }

  override fun paintComponent(g: Graphics) {
    if (showEmptyText()) {
      val gg = IdeBackgroundUtil.withFrameBackground(g, this)
      super.paintComponent(gg)
      g.color = JBColor.border()
      g.drawLine(0, 0, width, 0)
    }
  }

  internal var borderPainter: BorderPainter = DefaultBorderPainter()

  @Internal
  override fun paintChildren(g: Graphics) {
    borderPainter.paintBeforeChildren(this, g)
    super.paintChildren(g)
    borderPainter.paintAfterChildren(this, g)
    if (reportStartupPaint) {
      reportStartupPaintIfSelectedEditorShown()
    }
  }

  /**
   * Reports the startup content of this area once it is shown, see [StartupContent].
   *
   * A text editor reports only "editor area painted": its `EditorComponentImpl` ends `editor restoring till paint`, and the daemon tells
   * the start-up report that the content is ready after the highlighting. Any other kind also ends its activity and tells the start-up
   * report that the content is ready.
   */
  private fun reportStartupPaintIfSelectedEditorShown() {
    if (!ownsStartupContent && windows.isEmpty()) {
      reportStartupPaint = false
      reportEditorAreaPainted()
      return
    }

    val component: JComponent?
    if (windows.isEmpty()) {
      // the empty state is the startup content, and a creation that is still running decides which component shows it
      if (emptyStateComponentController.isCreationPending()) {
        return
      }
      component = emptyStateComponentController.startupContentComponent()
    }
    else {
      val fileEditor = selectedStartupEditor() ?: return
      // the selected editor comes from the model, so the check does not walk the component tree of a large editor
      val editorComponent = if (fileEditor is TextEditor) fileEditor.editor.contentComponent else fileEditor.component
      if (!isShownForStartupPaint(editorComponent) || editorComponent.width <= 0 || editorComponent.height <= 0) {
        return
      }
      if (fileEditor is TextEditor) {
        reportStartupPaint = false
        reportEditorAreaPainted()
        return
      }
      component = editorComponent
    }

    reportEditorAreaPainted()
    if (!ownsStartupContent) {
      reportStartupPaint = false
      return
    }

    val startupContent = component?.let { ClientProperty.get(it, FileEditorManagerKeys.STARTUP_CONTENT) }
    if (startupContent != null && !startupContent.ready.isCompleted) {
      awaitStartupContent(component, startupContent)
      return
    }

    reportStartupPaint = false
    // a text editor that paints later is not the startup content, so it must not end `editor restoring till paint`
    manager.project.putUserData(OPEN_FILES_ACTIVITY, null)
    val activityName = startupContent?.activityName ?: if (windows.isEmpty()) null else NON_TEXT_EDITOR_RESTORING_TILL_PAINT
    if (activityName != null) {
      StartUpMeasurer.addCompletedActivity(startupContentStart, StartUpMeasurer.getCurrentTime(), activityName, ActivityCategory.DEFAULT, null)
    }
    StartUpPerformanceService.getInstance().startupContentReady()
  }

  private fun selectedStartupEditor(): FileEditor? {
    return (currentWindow?.selectedComposite ?: windows.firstNotNullOfOrNull { it.selectedComposite })?.selectedEditor
  }

  private fun reportEditorAreaPainted() {
    if (!editorAreaPaintReported) {
      editorAreaPaintReported = true
      StartUpMeasurer.addInstantEvent("editor area painted")
    }
  }

  /** Repaints [component] once its content is [StartupContent.ready], so the next paint reports it. */
  private fun awaitStartupContent(component: JComponent, startupContent: StartupContent) {
    if (awaitedStartupContent === startupContent) {
      return
    }

    awaitedStartupContent = startupContent
    val context = Dispatchers.UI + ModalityState.any().asContextElement() + CoroutineName("EditorSplitters startup content")
    coroutineScope.launch(context) {
      startupContent.ready.join()
      component.repaint()
    }
  }

  private fun endStartupPaintReportOnTimeout() {
    if (!reportStartupPaint) {
      return
    }

    reportStartupPaint = false
    if (!ownsStartupContent || (windows.isNotEmpty() && selectedStartupEditor() is TextEditor)) {
      // the daemon reports a text editor, and the highlighting can take longer than this timeout
      return
    }

    LOG.warn("The startup content of the editor area is not shown in $startupPaintReportTimeout, so the start-up report gets no activity for it")
    StartUpMeasurer.addInstantEvent("startup content timeout")
    manager.project.putUserData(OPEN_FILES_ACTIVITY, null)
    StartUpPerformanceService.getInstance().startupContentReady()
  }

  /** Whether this area reports its startup content. Without it, the caller tells the start-up report that the content is ready. */
  internal fun reportsStartupContent(): Boolean = ownsStartupContent

  @TestOnly
  internal fun isStartupPaintReportPending(): Boolean = reportStartupPaint

  @TestOnly
  internal fun setStartupPaintReportTimeoutForTests(timeout: Duration?) {
    startupPaintReportTimeout = timeout ?: DEFAULT_STARTUP_PAINT_REPORT_TIMEOUT
  }

  @TestOnly
  internal fun setStartupPaintShownCheckForTests(isShown: ((Component) -> Boolean)?) {
    isShownForStartupPaint = isShown ?: Component::isShowing
  }

  @Internal
  override fun isPaintingOrigin(): Boolean {
    // a paint that starts at an opaque editor component must pass paintChildren once after the startup restore
    return reportStartupPaint || borderPainter.isPaintingOrigin(this)
  }

  @Internal
  override fun isOptimizedDrawingEnabled(): Boolean {
    return splittersLayout.emptyStateOverlay == null && super.isOptimizedDrawingEnabled()
  }

  @Internal
  fun writeExternal(element: Element) {
    writeExternal(element = element, delayedStates = emptyMap())
  }

  /**
   * Adds the state of the editor windows to [element].
   * While the startup skeleton shows, it adds the saved state that the skeleton shows.
   */
  internal fun writeExternal(element: Element, delayedStates: Map<EditorComposite, FileEntry>) {
    val skeleton = startupSkeleton
    if (skeleton != null) {
      skeleton.writeSavedState(element)
      return
    }
    val component = editorRootComponent() ?: return
    try {
      element.addContent(writePanel(component, delayedStates))
    }
    catch (e: Throwable) {
      LOG.error(e)
    }
  }

  @Internal
  suspend fun restoreEditors(state: EditorSplitterState, requestFocus: Boolean = true, isStartupRestore: Boolean = false) {
    val delayEmptyStatePresentation = shouldDelayEmptyStatePresentation(state)
    withContext(Dispatchers.EDT) {
      if (delayEmptyStatePresentation) {
        emptyStatePresentationReady = false
      }
      disposeEmptyStateComponents()
      clearEditorComponent()
    }

    try {
      if (!shouldReopenEditorsOnStartup()) {
        // Don't restore editors from local files on JetBrains Client, editors are opened from the backend
        return
      }

      UiBuilder(this, isLazyComposite = false).process(state = state, requestFocus = requestFocus) {
        addEditorComponent(it)
        InternalUICustomization.getInstance()?.installEditorBackground(it)
      }
      withContext(Dispatchers.EDT) {
        validate()

        for (window in windows) {
          // clear empty splitters
          if (!window.removeIfEmpty(cause = EmptyStateCause.CONTEXT_RESTORED)) {
            window.tabbedPane.editorTabs.revalidateAndRepaint()
          }
        }
      }
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        if (isStartupRestore) {
          finishStartupEditorRestore()
        }
        else {
          emptyStatePresentationReady = true
          if (coroutineScope.isActive) {
            updateEmptyStateComponent()
          }
        }
      }
    }
  }

  /** Restores [state] as the project open does, so an unselected tab gets a lazy composite. */
  @Internal
  @TestOnly
  suspend fun createTestEditors(state: EditorSplitterState) {
    createEditors(state)
  }

  /**
   * Shows the startup skeleton of [state] until the startup restore of [state] ends, see [EditorsSplittersStartupSkeleton].
   * [savedState] is the element that [state] was read from.
   * The frame calls it when it puts this area into the frame, before the project is ready for the restore.
   * Nothing happens when the area shows a component already, or when [state] has no editor to restore.
   */
  @RequiresEdt
  internal fun showStartupSkeleton(state: EditorSplitterState, savedState: Element) {
    if (startupSkeleton != null || editorRootComponent() != null || !shouldDelayEmptyStatePresentation(state) ||
        !EditorSkeletonPolicy.shouldShowStartupSkeleton(manager.project)) {
      return
    }
    val skeleton = EditorsSplittersStartupSkeleton.create(
      state = state,
      savedState = savedState,
      project = manager.project,
      parentScope = coroutineScope,
    )
    startupSkeleton = skeleton
    val root = skeleton.root.component
    // the same constraint and background as the editor root that the restore adds, see `createEditors`
    add(root, EDITOR_ROOT_COMPONENT_CONSTRAINT)
    InternalUICustomization.getInstance()?.installEditorBackground(root)
    revalidate()
    repaint()
    skeleton.start()
  }

  /**
   * The fade-in of the startup skeleton while it shows, or `null`.
   * The selected composite of each restored window continues it, so the window replaces a leaf of the skeleton without a jump.
   */
  internal val startupSkeletonFadeIn: EditorSkeletonFadeIn?
    get() = startupSkeleton?.fadeIn

  @RequiresEdt
  private fun disposeStartupSkeleton() {
    val skeleton = startupSkeleton ?: return
    skeleton.dispose()
    startupSkeleton = null
  }

  /** Hides the empty state before [createEditors] restores [state], in the EDT event that already runs. */
  @RequiresEdt
  internal fun markStartupEditorRestorePending(state: EditorSplitterState) {
    if (shouldDelayEmptyStatePresentation(state)) {
      emptyStatePresentationReady = false
      updateEmptyStateComponent()
    }
  }

  internal suspend fun createEditors(state: EditorSplitterState, emptyStateHidden: Boolean = false) {
    if (!emptyStateHidden && shouldDelayEmptyStatePresentation(state)) {
      withContext(Dispatchers.EDT) {
        emptyStatePresentationReady = false
        updateEmptyStateComponent()
      }
    }
    startOpenFilesActivity(manager.project)
    var finished = false
    try {
      if (!shouldReopenEditorsOnStartup()) {
        // Don't reopen editors from local files on JetBrains Client, it is done from the backend
        return
      }

      UiBuilder(splitters = this, isLazyComposite = System.getProperty("idea.delayed.editor.composite", "true").toBoolean())
        .process(
          state = state,
          skeleton = startupSkeleton?.root,
          requestFocus = true,
          addChild = {
            addEditorComponent(it)
            InternalUICustomization.getInstance()?.installEditorBackground(it)
          },
        )

      // One EDT block for the count check, the removal and the end of the restore: another coroutine can open a tab into an empty
      // window while a dispatcher switch is pending, and each switch waits behind the EDT queue that the editor creation fills.
      withContext(Dispatchers.EDT) {
        for (window in windows) {
          window.removeIfEmpty(cause = EmptyStateCause.PROJECT_OPENED)
        }
        finishStartupEditorRestore()
        finished = true
      }
    }
    finally {
      if (!finished) {
        withContext(NonCancellable + Dispatchers.EDT) {
          finishStartupEditorRestore()
        }
      }
    }
  }

  private fun shouldReopenEditorsOnStartup(): Boolean {
    if (FileEditorManagerKeys.DO_NOT_REOPEN_FILES.isIn(manager.project)) {
      return false
    }
    if (PlatformUtils.isJetBrainsClient()) {
      val frontendType = FrontendApplicationInfo.getFrontendType()
      return frontendType is FrontendType.Remote && frontendType.isController() && Registry.`is`("editor.rd.reopen.editors.on.frontend")
    }
    return true
  }

  fun addSelectedEditorsTo(result: MutableCollection<FileEditor>) {
    for (window in windows) {
      val editor = window.selectedComposite?.selectedEditor
      if (editor != null && !result.contains(editor)) {
        result.add(editor)
      }
    }

    val currentWindow = currentWindow
    if (currentWindow != null && !windows.contains(currentWindow)) {
      val editor = currentWindow.selectedComposite?.selectedEditor
      if (editor != null && !result.contains(editor)) {
        result.add(editor)
      }
    }
  }

  fun closeAllFiles(repaint: Boolean = true) {
    val oldWindow = currentWindow

    val windows = windows.toList()
    this.windows.clear()
    for (window in windows) {
      window.dispose()
    }
    disposeEmptyStateComponents()
    clearEditorComponent()
    // revalidate doesn't repaint correctly after "Close All"
    if (repaint) {
      repaint()
    }

    for (window in windows) {
      for (file in window.files().toList()) {
        window.closeFile(file = file, disposeIfNeeded = false, transferFocus = false)
      }
    }
    // should be not required - later we should add here assert
    if (oldWindow != null) {
      _currentWindowFlow.compareAndSet(oldWindow, null)
    }
    updateEmptyStateComponent()
  }

  internal fun setCurrentWindow(window: EditorWindow?) {
    LOG.debug {
      "set editor window to $window: ${ExceptionUtil.currentStackTrace()}"
    }
    _currentWindowFlow.value = window
  }

  fun openFilesAsync(requestFocus: Boolean): Job {
    return coroutineScope.launch {
      val stateToRestore = state.getAndSet(null)
      try {
        if (stateToRestore != null) {
          restoreEditors(state = stateToRestore, requestFocus = requestFocus, isStartupRestore = true)
        }
      }
      finally {
        withContext(NonCancellable + Dispatchers.EDT) {
          if (coroutineScope.isActive) {
            enableRichEmptyStateComponents()
          }
        }
      }
    }
  }

  internal fun readExternal(element: Element) {
    val state = EditorSplitterState(element)
    if (shouldDelayEmptyStatePresentation(state)) {
      emptyStatePresentationReady = false
      suppressRichEmptyStateComponents()
    }
    this.state.set(state)
  }

  fun getSelectedEditors(): Array<FileEditor> {
    val windows = HashSet(windows)
    currentWindow?.let {
      windows.add(it)
    }
    val editors = windows.mapNotNull { it.selectedComposite?.selectedEditor }
    return if (editors.isEmpty()) FileEditor.EMPTY_ARRAY else editors.toTypedArray()
  }

  internal fun scheduleUpdateFileIcon(file: VirtualFile) {
    iconUpdateChannel.queue(file)
  }

  internal suspend fun updateFileIcon(file: VirtualFile) {
    val icon = readAction {
      IconUtil.computeFileIcon(file = file, flags = Iconable.ICON_FLAG_READ_STATUS, project = manager.project)
    }
    withContext(Dispatchers.EDT) {
      val uiSettings = UISettings.getInstance()
      for (window in windows) {
        val (composite, tab) = window.findCompositeAndTab(manager.project, file) ?: continue
        tab.setIcon(decorateFileIcon(composite = composite, baseIcon = icon, uiSettings = uiSettings))
      }
    }
  }

  internal fun scheduleUpdateFileColor(file: VirtualFile) {
    coroutineScope.launch {
      updateFileColor(file)
    }
  }

  internal suspend fun updateFileColor(file: VirtualFile) {
    if (windows.isEmpty()) {
      return
    }

    val (fileColor, foregroundFileColor) = readAction {
      manager.getFileColor(file) to getForegroundColorForFile(manager.project, file)
    }

    val colorScheme = serviceAsync<EditorColorsManager>().schemeForCurrentUITheme
    val attributes = if (manager.isProblem(file)) colorScheme.getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES) else null
    withContext(Dispatchers.EDT) {
      for ((composite, tab) in windows().mapNotNull { it.findCompositeAndTab(manager.project, file) }) {
        applyTabColor(
          composite = composite,
          attributes = attributes,
          tab = tab,
          fileColor = fileColor,
          colorScheme = colorScheme,
          foregroundFileColor = foregroundFileColor,
        )
      }
    }
  }

  fun trimToSize() {
    for (window in windows) {
      window.trimToSize(fileToIgnore = window.selectedFile, transferFocus = true)
    }
  }

  internal fun setTabPlacement(tabPlacement: Int) {
    for (window in windows) {
      window.tabbedPane.setTabPlacement(tabPlacement)
    }
  }

  internal fun setTabLayoutPolicy(scrollTabLayout: Int) {
    for (window in windows) {
      window.tabbedPane.setTabLayoutPolicy(scrollTabLayout)
    }
  }

  internal suspend fun updateFrameTitle() {
    val project = manager.project
    val frame = getFrame() ?: return
    // the frame shows the editors of its active project; the editors of another project of the frame leave the title alone
    val frameOwner = frame.project
    fun showsThisProject(): Boolean = frameOwner == null || IdeFrameGuests.activeProjectOf(frameOwner) === project
    if (!showsThisProject()) return
    val composite = currentCompositeFlow.value
    if (composite == null) {
      withContext(Dispatchers.EDT) {
        if (showsThisProject()) frame.setFileTitle(null, null)
      }
    }
    else {
      val file = composite.file
      val title = serviceAsync<FrameTitleBuilder>().getFileTitleAsync(composite.project, file)
      val ioFile = try {
        if (file is LightVirtualFileBase) null else Path.of(file.presentableUrl)
      }
      catch (ignored: InvalidPathException) {
        null
      }
      withContext(Dispatchers.EDT) {
        // the active project can change while the title is computed; the title of the former active project stays out of the frame
        if (showsThisProject()) frame.setFileTitle(title, ioFile)
      }
    }
  }

  private fun getFrame(): IdeFrameEx? {
    val frame = (ComponentUtil.findUltimateParent(this) as? Window) ?: return null
    return if (frame is IdeFrameEx) frame else ProjectFrameHelper.getFrameHelper(frame as Window?)
  }

  internal val isInsideChange: Boolean
    get() = insideChange > 0

  internal fun updateFileBackgroundColorAsync(file: VirtualFile) {
    coroutineScope.launch(ModalityState.any().asContextElement()) {
      updateFileBackgroundColor(file)
    }
  }

  internal suspend fun updateFileBackgroundColor(file: VirtualFile) {
    val color = readAction {
      EditorTabPresentationUtil.getEditorTabBackgroundColor(manager.project, file)
    }

    withContext(Dispatchers.EDT) {
      for (window in windows) {
        window.findTabByFile(manager.project, file)?.setTabColor(color)
      }
    }
  }

  @get:Internal
  val splitCount: Int
    get() = editorRootComponent()?.let(::getSplitCount) ?: 0

  internal open val isSingletonEditorInWindow: Boolean
    get() = false

  /**
   * `true` when another component shows the tabs of these splitters. Each window then hides its own tab row, also after a
   * new tab, a reopen, a split and a settings change, see [EditorWindow.updateTabsVisibility].
   */
  @Internal
  var isTabRowHidden: Boolean = false
    @RequiresEdt
    set(value) {
      if (field == value) return
      field = value
      for (window in windows) {
        window.updateTabsVisibility()
      }
    }

  internal open fun afterFileClosed(file: VirtualFile) {
    cancelEmptyStateComponentCreation()
    if (showEmptyText()) {
      // The closed editor's focus is inherited by what replaces it, and on an area with nothing left that is its empty state; the
      // request is dropped again if this turns out to be a close that another editor takes over (a preview replacement, say).
      // The tool window manager stands down for this claim, so a claim that finds nothing to focus hands that focus back to it.
      requestEmptyStateFocusWhenPresented(onFocusUnclaimed = { focusDefaultToolWindowOnEmptiedArea(this) })
    }
    updateEmptyStateComponent()
  }

  open fun afterFileOpen(file: VirtualFile) {
    cancelEmptyStateComponentCreation()
    updateEmptyStateComponent()
  }

  /**
   * Returns the area of the editor windows in the coordinates of [component]. It is this component without its border.
   */
  @Internal
  fun getEditorArea(component: Component): Rectangle {
    return SwingUtilities.convertRectangle(this, SwingUtilities.calculateInnerArea(this, null), component)
  }

  fun getTabsAt(point: RelativePoint): JBTabs? {
    val thisPoint = point.getPoint(this)
    var c = SwingUtilities.getDeepestComponentAt(this, thisPoint.x, thisPoint.y)
    while (c != null) {
      if (c is JBTabs) {
        return c
      }
      c = c.parent
    }
    return null
  }

  val isEmptyVisible: Boolean
    get() = windows().all { it.isEmptyVisible }

  private fun findNextFile(file: VirtualFile): VirtualFile? {
    for (window in windows) {
      for (composite in window.composites()) {
        // FIXME[khb]: per-project workaround, will be removed
        //  It filters the tabs by the project of the manager that owns the tree.
        //  The future form: `ProjectEditorTree.closeTabsOf(project, request)`, which gets the project from its caller.
        if (composite.project == manager.project && composite.file != file) {
          return composite.file
        }
      }
    }
    return null
  }

  /**
   * Use `FileEditorManager.closeFile(file)`.
   */
  @ApiStatus.Obsolete
  fun closeFile(file: VirtualFile, moveFocus: Boolean) {
    closeFileInWindows(file = file, windows = findWindows(file), moveFocus = moveFocus)
  }

  internal fun closeFileEditor(file: VirtualFile, editor: FileEditor, moveFocus: Boolean) {
    // we can't close individual tab in EditorComposite
    val windows = windows.filter { window ->
      window.composites().any { composite ->
        composite.allEditorsWithProviders.any { it.fileEditor == editor }
      }
    }
    closeFileInWindows(file = file, windows = windows, moveFocus = moveFocus)
  }

  internal fun closeFileInWindows(file: VirtualFile, windows: List<EditorWindow>, moveFocus: Boolean) {
    if (windows.isEmpty()) {
      return
    }

    var isAnyProjectOpen = false
    val nextFile = findNextFile(file)
    for (window in windows) {
      // FIXME[khb]: per-project workaround, will be removed
      //  It closes only the tabs of the project of the manager that owns the tree.
      //  The future form: `ProjectEditorTree.closeTabsOf(project, request)`, which gets the project from its caller.
      val composite = window.getComposite(manager.project, file) ?: continue
      val isProjectOpen = composite.project.isOpen
      isAnyProjectOpen = isAnyProjectOpen || isProjectOpen
      window.closeFile(
        file = file,
        composite = composite,
        disposeIfNeeded = isSingletonFileEditor(composite.selectedEditor),
      )
      if (isProjectOpen &&
          window.tabCount == 0 &&
          !window.isDisposed &&
          nextFile != null && !FileEditorManagerImpl.forbidSplitFor(nextFile)) {
        manager.createCompositeAndModel(file = nextFile, window = window)?.let {
          window.addComposite(
            composite = it,
            file = it.file,
            activation = if (moveFocus) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
            isNewEditor = true,
            preview = if (it.isPreview) EditorTabPreview.PREVIEW else EditorTabPreview.SETTINGS,
          )
        }
      }
    }

    // cleanup windows with no tabs
    if (isAnyProjectOpen) {
      for (window in windows) {
        if (window.isDisposed) { // call to window.unsplit() which might make its sibling disposed
          continue
        }
        if (window.tabCount == 0) {
          window.unsplit(setCurrent = false)
        }
      }
    }
    updateEmptyStateComponent()
  }

  override fun uiSettingsChanged(uiSettings: UISettings) {
    for (window in windows) {
      window.updateTabsVisibility(uiSettings)
    }
    if (!manager.project.isOpen) {
      return
    }

    for (file in openFileList) {
      updateFileBackgroundColorAsync(file)
      scheduleUpdateFileIcon(file)
      scheduleUpdateFileColor(file)
    }
  }

  /**
   * Sets the window of [findCurrentWindow] as the current window, and returns it.
   * Creates the current window when [findCurrentWindow] finds no window.
   */
  internal fun getOrCreateCurrentWindow(file: VirtualFile): EditorWindow {
    val window = findCurrentWindow(file)
    if (window == null) {
      createCurrentWindow()
    }
    else if (window !== currentWindow) {
      setCurrentWindow(window = window)
    }
    return currentWindow!!
  }

  /**
   * Finds the window for [file].
   * Returns null when there is no window.
   * Has no side effects.
   */
  internal fun findCurrentWindow(file: VirtualFile): EditorWindow? {
    val windowsPerFile = findWindows(file)
    fun fallbackWindow(): EditorWindow? = windowsPerFile.firstOrNull() ?: windows.firstOrNull()

    val current = currentWindow ?: return fallbackWindow()
    if (windowsPerFile.isEmpty()) {
      return current
    }
    if (current in windowsPerFile) {
      return current
    }
    return fallbackWindow()
  }

  internal fun createCurrentWindow() {
    LOG.assertTrue(currentWindow == null)
    val window = EditorWindow(owner = this, coroutineScope.childScope("EditorWindow"))
    addEditorComponent(window.component)
    windows.add(window)
    setCurrentWindow(window)
  }

  /**
   * Sets the window passed as a current ('focused') window among all splitters.
   * All file openings will be done inside this current window.
   * @param window a window to be set as current
   * @param requestFocus whether to request focus to the editor, currently selected in this window
   */
  internal fun setCurrentWindow(window: EditorWindow?, requestFocus: Boolean) {
    require(window == null || windows.contains(window)) { "$window is not a member of this container" }
    setCurrentWindow(window)
    if (window != null && requestFocus) {
      window.requestFocus(forced = true)
    }
  }

  internal fun addWindow(window: EditorWindow) {
    windows.add(window)
    cancelEmptyStateComponentCreation()
    updateEmptyStateComponent()
  }

  internal fun removeWindow(window: EditorWindow) {
    windows.remove(window)
    _currentWindowFlow.compareAndSet(window, null)
    cancelEmptyStateComponentCreation()
    updateEmptyStateComponent()
  }

  internal fun containsWindow(window: EditorWindow): Boolean = windows.contains(window)

  fun getAllComposites(): List<EditorComposite> = windows.flatMap { it.composites() }

  /**
   * The composites of [file] in each window, of any project.
   */
  @RequiresEdt
  fun getAllComposites(file: VirtualFile): List<EditorComposite> = windows().mapNotNull { it.getComposite(file) }.toList()

  // FIXME[khb]: per-project workaround, will be removed
  //  It finds only the windows with a tab of the project of the manager that owns the tree.
  //  The future form: `ProjectEditorTree.closeTabsOf(project, request)`, which gets the project from its caller.
  private fun findWindows(file: VirtualFile): List<EditorWindow> = windows.filter { it.getComposite(manager.project, file) != null }

  fun getWindows(): Array<EditorWindow> = windows.toTypedArray()

  @Internal
  fun windows(): Sequence<EditorWindow> = windows.asSequence()

  // collector for windows in tree ordering: get a root component and traverse splitters tree
  @Internal
  fun getOrderedWindows(): MutableList<EditorWindow> {
    val result = ArrayList<EditorWindow>()

    fun collectWindow(component: JComponent) {
      if (component is Splitter) {
        collectWindow(component.firstComponent)
        collectWindow(component.secondComponent)
      }
      else if (component is EditorWindowHolder) {
        result.add(component.editorWindow)
      }
    }

    // get root component and traverse splitters tree
    val component = editorRootComponent()
    if (component != null) {
      collectWindow(component)
    }
    LOG.assertTrue(result.size == windows.size)
    return result
  }

  /** The window after [window] in the order of [getOrderedWindows]. The last window gives the first. `null`: [window] is not here. */
  @Internal
  @RequiresEdt
  fun getNextWindow(window: EditorWindow): EditorWindow? = getNextWindowImpl(window = window, ascending = true)

  /** The window before [window] in the order of [getOrderedWindows]. The first window gives the last. `null`: [window] is not here. */
  @Internal
  @RequiresEdt
  fun getPrevWindow(window: EditorWindow): EditorWindow? = getNextWindowImpl(window = window, ascending = false)

  private fun getNextWindowImpl(window: EditorWindow, ascending: Boolean): EditorWindow? {
    val windows = getOrderedWindows()
    val windowIndex = windows.indexOf(window)
    if (windowIndex == -1) {
      LOG.error("No window found")
      return null
    }
    val nextWindowIndex = windowIndex + (if (ascending) 1 else -1)
    return windows[(nextWindowIndex + windows.size) % windows.size]
  }

  internal fun addEditorComponent(component: JComponent) {
    disposeEmptyStateComponents()
    clearEditorComponent()
    add(component, EDITOR_ROOT_COMPONENT_CONSTRAINT)
  }

  internal fun clearEditorComponent() {
    val editorRoot = splittersLayout.editorRootComponent ?: return
    remove(editorRoot)
  }

  internal fun installEmptyStateOverlay(component: JComponent) {
    splittersLayout.emptyStateOverlay?.let { remove(it) }
    add(component, EMPTY_STATE_COMPONENT_CONSTRAINT, 0)
  }

  internal fun uninstallEmptyStateOverlay(component: JComponent) {
    remove(component)
  }

  @Internal
  fun updateEmptyStateComponent() {
    emptyStateComponentController.update()
  }

  /** Builds the empty state again, for a provider whose answer to `isAvailable` changes while the state shows. */
  @Internal
  fun rebuildEmptyStateComponent() {
    emptyStateComponentController.rebuild()
  }

  private fun cancelEmptyStateComponentCreation() {
    emptyStateComponentController.cancelCreation()
  }

  private fun disposeEmptyStateComponents() {
    emptyStateComponentController.disposeComponents()
  }

  private fun editorRootComponent(): JComponent? {
    return splittersLayout.editorRootComponent
  }

  open val isFloating: Boolean
    get() = false

  private inner class MyFocusWatcher : FocusWatcher() {
    init {
      val focusRequestListener = object : AWTEventListener {
        override fun eventDispatched(event: AWTEvent) {
          if (event.getID() == FocusEvent.FOCUS_GAINED) {
            rollbackFocusGainedIfNecessary(event.source as Component)
          }
        }
      }
      Toolkit.getDefaultToolkit().addAWTEventListener(focusRequestListener, AWTEvent.FOCUS_EVENT_MASK)
      coroutineScope.coroutineContext.job.invokeOnCompletion {
        Toolkit.getDefaultToolkit().removeAWTEventListener(focusRequestListener)
      }
    }

    override fun focusedComponentChanged(component: Component?, cause: AWTEvent?) {
      if (component == null || cause !is FocusEvent || cause.getID() != FocusEvent.FOCUS_GAINED) {
        return
      }

      if (cause.cause == FocusEvent.Cause.ACTIVATION) {
        // The window has just become active. Focus may immediately move away if activation was caused by a click outside the editor.
        previousFocusGainedTime = lastFocusGainedTime
        lastFocusGainedTime = System.currentTimeMillis()
      }
      else {
        lastFocusGainedTime = System.currentTimeMillis()
        previousFocusGainedTime = 0L
      }
      focusOrderChanges.tryEmit(Unit)

      // we must update the current selected editor composite because if an editor is split, no events like "tab changed"
      ComponentUtil.getParentOfType(EditorWindowHolder::class.java, component)?.editorWindow?.let {
        setCurrentWindow(it)
      }
    }

    /**
    Rolls back the last focus gained time if focus change was temporary

    Fixes the following situation:

    1. The user clicks an inactive IDE window.
    2. The window gets focus, the last focused editor becomes focused.
    3. The component that the user clicked becomes focused immediately after that.

    In this case, the IDE should behave as if the editor never received this last focus to begin with.
    However, it's impossible to detect when the editor gains focus.
    At that point, the mouse click may not even be in the event queue yet,
    and it's anyone's guess whether the window was activated by a mouse click or, say, with Alt+Tab.
    Therefore, we update the editor's last focused time anyway, but then roll back if this situation is detected.
     */
    private fun rollbackFocusGainedIfNecessary(newFocusedComponent: Component) {
      if (previousFocusGainedTime == 0L) return // Nothing to roll back.
      if (ComponentUtil.getParentOfType(EditorsSplitters::class.java, newFocusedComponent) == this@EditorsSplitters) {
        // The clicked component is a part of these editor splitters, the user actually requested to focus this specific component.
        previousFocusGainedTime = 0L
        return
      }
      val ourWindow = ComponentUtil.getWindow(this@EditorsSplitters)
      if (ourWindow !is IdeFrameImpl) return // This workaround is only for the main IDE window.
      if (!ourWindow.wasJustActivatedByClick) return
      val newFocusedComponentWindow = ComponentUtil.getWindow(newFocusedComponent)
      if (ourWindow != newFocusedComponentWindow) return // We don't care about focus changes in other windows.
      lastFocusGainedTime = previousFocusGainedTime
      previousFocusGainedTime = 0L
      focusOrderChanges.tryEmit(Unit)
    }
  }

  /**
   * Use `OpenInRightSplitAction.openInRightSplit(project, listOf(file), requestFocus)`.
   */
  @ApiStatus.Obsolete
  @JvmOverloads
  @RequiresEdt
  fun openInRightSplit(file: VirtualFile, requestFocus: Boolean = true, forceFocus: Boolean = false): EditorWindow? {
    val activation = when {
      !requestFocus -> EditorTabActivation.SELECT
      forceFocus -> EditorTabActivation.FORCE_FOCUS
      else -> EditorTabActivation.FOCUS
    }
    return openInRightSplit(
      EditorOpenRequest(
        file, activation, EditorTabPlace.RightSplit, waitForAvailability = false
      ),
      newWindowRequest = null
    )
  }

  /** Opens the tab of [request] in the window on the right of the current window, or in a new split. `null`: no split. */
  internal fun openInRightSplit(request: EditorOpenRequest): EditorWindow? =
    openInRightSplit(request, newWindowRequest = request)

  private fun openInRightSplit(request: EditorOpenRequest, newWindowRequest: EditorOpenRequest?): EditorWindow? {
    val file = request.file
    if (!FileEditorManagerImpl.canOpenInSplit(manager, file, allowSplitCopy = false)) return null
    val window = currentWindow ?: return null
    findRightSplitWindow(window)?.let { rightSplitWindow ->
      val windowRequest = request.copy(place = rightSplitWindow.tabPlace())
      manager.openBlocking(windowRequest)
      return rightSplitWindow
    }
    return window.split(orientation = JSplitPane.HORIZONTAL_SPLIT,
                        forceSplit = true,
                        virtualFile = file,
                        focusNew = request.activation >= EditorTabActivation.FOCUS,
                        forceFocus = request.activation == EditorTabActivation.FORCE_FOCUS,
                        request = newWindowRequest)
  }

  private fun findRightSplitWindow(window: EditorWindow): EditorWindow? {
    val parent = window.component.parent as? Splitter ?: return null
    val component = parent.secondComponent
    if (component === window.component) return null
    return windows.find { SwingUtilities.isDescendingFrom(component, it.component) }
  }
}

private fun writePanel(component: Component, delayedStates: Map<EditorComposite, FileEntry>): Element {
  return when (component) {
    is Splitter -> {
      val result = Element("splitter")
      result.setAttribute("split-orientation", if (component.orientation) "vertical" else "horizontal")
      result.setAttribute("split-proportion", component.proportion.toString())
      val first = Element("split-first")
      first.addContent(writePanel(component.firstComponent, delayedStates))
      val second = Element("split-second")
      second.addContent(writePanel(component.secondComponent, delayedStates))
      result.addContent(first)
      result.addContent(second)
      result
    }
    is EditorWindowHolder -> {
      val window = component.editorWindow
      val result = Element("leaf")
      result.setAttribute(IDE_FINGERPRINT, ideFingerprint().asString())

      ClientProperty.get(window.tabbedPane.component, JBTabsImpl.SIDE_TABS_SIZE_LIMIT_KEY)?.let { limit ->
        result.setAttribute(JBTabsImpl.SIDE_TABS_SIZE_LIMIT_KEY.toString(), limit.toString())
      }
      measureCompositeInsets(window)?.let { result.setAttribute(COMPOSITE_INSETS_ATTRIBUTE, it) }
      writeWindow(result = result, window = window, delayedStates = delayedStates)
      result
    }
    else -> throw IllegalArgumentException(component.javaClass.name)
  }
}

private class MyFocusTraversalPolicy(private val splitters: EditorsSplitters) : IdeFocusTraversalPolicy() {
  override fun getDefaultComponent(focusCycleRoot: Container): Component? {
    return splitters.currentCompositeFlow.value?.focusComponent?.let {
      getPreferredFocusedComponent(it, this)
    } ?: getPreferredFocusedComponent(splitters, this)
  }

  override fun getProject(): Project? = null
}

private class MyTransferHandler(private val splitters: EditorsSplitters) : TransferHandler() {
  private val fileDropHandler = FileEditorDropHandler(null)

  override fun importData(comp: JComponent, t: Transferable): Boolean {
    if (fileDropHandler.canHandleDrop(t.transferDataFlavors)) {
      fileDropHandler.handleDrop(t, splitters.activeProject, splitters.currentWindow)
      return true
    }
    return false
  }

  override fun canImport(comp: JComponent, transferFlavors: Array<DataFlavor>) = fileDropHandler.canHandleDrop(transferFlavors)
}

internal class EditorSplitterStateSplitter(
  @JvmField val firstSplitter: EditorSplitterState,
  @JvmField val secondSplitter: EditorSplitterState,
  splitterElement: Element,
) {
  @JvmField
  val isVertical: Boolean = splitterElement.getAttributeValue("split-orientation") == "vertical"

  @JvmField
  val proportion: Float = splitterElement.getAttributeValue("split-proportion")?.toFloat() ?: 0.5f
}

internal class EditorSplitterStateLeaf(element: Element, storedIdeFingerprint: IdeFingerprint) {
  @JvmField
  val files: List<FileEntry> = (element.getChildren("file")?.map { parseFileEntry(it, storedIdeFingerprint = storedIdeFingerprint) })
                               ?: emptyList()

  @JvmField
  val tabSizeLimit: Int = element.getAttributeValue(JBTabsImpl.SIDE_TABS_SIZE_LIMIT_KEY.toString())?.toIntOrNull() ?: -1

  /**
   * The unscaled insets of the selected composite in the window, see [COMPOSITE_INSETS_ATTRIBUTE], or `null`.
   */
  @JvmField
  val compositeInsets: FloatArray? = parseCompositeInsets(element.getAttributeValue(COMPOSITE_INSETS_ATTRIBUTE))
}

@Internal
class EditorSplitterState(element: Element) {
  @JvmField
  internal val splitters: EditorSplitterStateSplitter?

  @JvmField
  internal val leaf: EditorSplitterStateLeaf?

  @JvmField
  internal val hasFileEntries: Boolean

  init {
    val splitterElement = element.getChild("splitter")
    val first = splitterElement?.getChild("split-first")
    val second = splitterElement?.getChild("split-second")

    if (first == null || second == null) {
      splitters = null
      leaf = element.getChild("leaf")?.let { leafElement ->
        EditorSplitterStateLeaf(
          element = leafElement,
          storedIdeFingerprint = (try {
            leafElement.getAttributeValue(IDE_FINGERPRINT)?.let(::IdeFingerprint)
          }
          catch (ignored: NumberFormatException) {
            null
          }) ?: IdeFingerprint(0),
        )
      }
    }
    else {
      splitters = EditorSplitterStateSplitter(
        firstSplitter = EditorSplitterState(first),
        secondSplitter = EditorSplitterState(second),
        splitterElement = splitterElement,
      )
      leaf = null
    }
    hasFileEntries = leaf?.files?.isNotEmpty() ?: (splitters?.firstSplitter?.hasFileEntries == true ||
                                                    splitters?.secondSplitter?.hasFileEntries == true)
  }
}

private class UiBuilder(private val splitters: EditorsSplitters, private val isLazyComposite: Boolean) {
  /**
   * Builds the editor windows of [state]. [skeleton] is the node of the startup skeleton for [state], or `null`.
   * A split takes the splitter of its node, so the restore replaces only the leaves of the skeleton.
   */
  suspend fun process(
    state: EditorSplitterState,
    skeleton: EditorsSplittersStartupSkeleton.Node? = null,
    requestFocus: Boolean,
    addChild: (child: JComponent) -> Unit,
  ) {
    val splitState = state.splitters
    if (splitState == null) {
      val leaf = state.leaf
      val files = leaf?.files ?: emptyList()
      val trimmedFiles: List<FileEntry>
      var toRemove = files.count { !it.isExcludedFromTabLimit } - EditorWindow.tabLimit
      if (toRemove <= 0) {
        trimmedFiles = files
      }
      else {
        trimmedFiles = ArrayList(files.size)
        // trim to EDITOR_TAB_LIMIT, ignoring CLOSE_NON_MODIFIED_FILES_FIRST policy
        for (fileElement in files) {
          if (toRemove <= 0 || fileElement.pinned || fileElement.isExcludedFromTabLimit) {
            trimmedFiles.add(fileElement)
          }
          else {
            toRemove--
          }
        }
      }

      processFiles(
        fileEntries = trimmedFiles,
        tabSizeLimit = leaf?.tabSizeLimit ?: Int.MAX_VALUE,
        addChild = addChild,
        requestFocus = requestFocus,
      )
    }
    else {
      val skeletonSplit = when (skeleton) {
        is EditorsSplittersStartupSkeleton.Split -> skeleton.takeIf { it.state === state }
        is EditorsSplittersStartupSkeleton.Leaf, null -> null
      }
      val (splitter, takenSplit) = withContext(Dispatchers.EDT) {
        // the splitter of the skeleton is still in place unless the area was cleared before the restore
        val takenSplit = skeletonSplit?.takeIf { it.splitter.parent != null }
        if (takenSplit != null) {
          takenSplit.splitter to takenSplit
        } else {
          val splitter = createEditorsSplitter(splitState)
          addChild(splitter)
          splitter to null
        }
      }

      process(state = splitState.firstSplitter, skeleton = takenSplit?.first, requestFocus = requestFocus) {
        splitter.firstComponent = it
      }
      process(state = splitState.secondSplitter, skeleton = takenSplit?.second, requestFocus = requestFocus) {
        splitter.secondComponent = it
      }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private suspend fun processFiles(
    fileEntries: List<FileEntry>,
    tabSizeLimit: Int,
    addChild: (child: JComponent) -> Unit,
    requestFocus: Boolean,
  ) {
    val fileEditorManager = splitters.manager
    val session = fileEditorManager.project.serviceAsync<ClientSessionsManager<ClientProjectSession>>().getSession(ClientId.current)
    val virtualFileManager = VirtualFileManager.getInstance()
    if (session != null && !session.isLocal) {
      for (fileEntry in fileEntries) {
        val file = resolveFileOrLogError(fileEntry, virtualFileManager, fileEditorManager.project) ?: return
        session.serviceOrNull<ClientFileEditorManager>()?.open(EditorOpenRequest(
          file = file,
          activation = if (fileEntry.currentInTab) EditorTabActivation.SELECT else EditorTabActivation.BACKGROUND,
          pin = fileEntry.pinned,
          preview = if (fileEntry.isPreview) EditorTabPreview.PREVIEW else EditorTabPreview.SETTINGS,
        ))
      }
      return
    }

    val windowCoroutineScope = splitters.coroutineScope.childScope("EditorWindow")
    var windowCreationStarted = false

    val windowDeferred = windowCoroutineScope.async(Dispatchers.UI + ModalityState.any().asContextElement()) {
      splitters.insideChange++
      windowCreationStarted = true
      val editorWindow = EditorWindow(owner = splitters, coroutineScope = windowCoroutineScope)
      editorWindow.component.isFocusable = false
      if (tabSizeLimit != 1) {
        editorWindow.tabbedPane.component.putClientProperty(JBTabsImpl.SIDE_TABS_SIZE_LIMIT_KEY, tabSizeLimit)
      }
      editorWindow
    }

    val delayedTasks = ConcurrentLinkedQueue<Job>()
    val compositeScopes = ConcurrentLinkedQueue<CoroutineScope>()
    val openedFiles = mutableListOf<TabToOpenOnStartup>()
    val windowAddedDeferred = CompletableDeferred<Unit>()
    try {
      val items = span("editor file entries compute") {
        coroutineScope {
          val placeholderIcon by lazy { EmptyIcon.create(AllIcons.FileTypes.Text) }
          fileEntries.map { fileEntry ->
            async(CoroutineName("editor file entry compute")) {
              computeFileEntry(
                virtualFileManager = virtualFileManager,
                fileEntry = fileEntry,
                fileEditorManager = fileEditorManager,
                delayedTasks = delayedTasks,
                placeholderIcon = placeholderIcon,
                splitters = splitters,
                windowAdded = windowAddedDeferred,
                compositeScopes = compositeScopes,
                isLazyComposite = isLazyComposite,
              )
            }
          }
        }.mapNotNull { it.getCompleted() }
      }

      // resolved off the EDT: a suspension inside the EDT block costs a second EDT round trip
      val editorActionGroup = serviceAsync<ActionManager>().getAction("EditorTabActionGroup")
      span("file opening in EDT", Dispatchers.EDT) {
        var window: EditorWindow? = null
        try {
          window = windowDeferred.await()
          fileEditorManager.prepareFilesOnStartupForOpen(
            items = items,
            window = window,
            isLazyComposite = isLazyComposite,
            tabActionGroup = editorActionGroup,
          ).filterNotNullTo(openedFiles)
          fileEditorManager.openTabsOnStartup(
            window = window,
            requestFocus = requestFocus,
            windowAdded = suspend { windowAddedDeferred.await() },
            openedFiles = openedFiles,
          )
          window.updateTabsVisibility()
          addChild(window.component)
          splitters.addWindow(window)
          windowAddedDeferred.complete(Unit)
        }
        finally {
          if (windowCreationStarted) {
            splitters.insideChange--
            windowCreationStarted = false
          }
          if (window != null && windowAddedDeferred.isCompleted) {
            splitters.validate()

            window.tabbedPane.editorTabs.updateListeners()

            window.coroutineScope.launch {
              // every tab update lays out the whole tab strip, so the restored editor comes first
              StartupUiGate.awaitEditorsShown()
              for (delayedTask in delayedTasks) {
                delayedTask.start()
              }
            }
          }
        }
      }
    }
    finally {
      if (!windowAddedDeferred.isCompleted) {
        windowAddedDeferred.cancel()
        windowCoroutineScope.cancel()
        for (scope in compositeScopes) {
          scope.cancel()
        }
        withContext(NonCancellable + Dispatchers.EDT) {
          windowDeferred.join()
          if (windowCreationStarted) {
            splitters.insideChange--
          }
          val window = if (windowDeferred.isCancelled) null else windowDeferred.getCompleted()
          disposeFailedRestore(window, openedFiles.map { it.composite })
        }
      }
    }
  }

  @RequiresEdt
  private fun disposeFailedRestore(window: EditorWindow?, composites: List<EditorComposite>) {
    val fileEditorManager = splitters.manager
    for (composite in composites) {
      if (!composite.isDisposeStarted) {
        splitters.releaseComposite(composite)
      }
    }
    if (window == null) {
      return
    }
    for (composite in composites) {
      fileEditorManager.removeSelectionRecord(composite.file, window)
    }
    window.tabbedPane.editorTabs.removeAllTabs()

    when (val parent = window.component.parent) {
      is Splitter -> {
        if (parent.firstComponent === window.component) {
          parent.firstComponent = null
        }
        else if (parent.secondComponent === window.component) {
          parent.secondComponent = null
        }
      }
      else -> parent?.remove(window.component)
    }
    window.dispose()
  }
}

private suspend fun computeFileEntry(
  virtualFileManager: VirtualFileManager,
  fileEntry: FileEntry,
  fileEditorManager: FileEditorManagerImpl,
  delayedTasks: MutableCollection<Job>,
  placeholderIcon: EmptyIcon,
  splitters: EditorsSplitters,
  windowAdded: Deferred<Unit>,
  compositeScopes: MutableCollection<CoroutineScope>,
  isLazyComposite: Boolean,
): FileToOpen? {
  val notFullyPreparedFile = span("editor file resolve") {
    resolveFileOrLogError(fileEntry, virtualFileManager, fileEditorManager.project)
  } ?: return null
  val compositeCoroutineScope = compositeScopeFor(fileEditorManager.project, splitters, "EditorComposite(file=${fileEntry.url})")
  compositeScopes.add(compositeCoroutineScope)

  // https://youtrack.jetbrains.com/issue/IJPL-157845/Incorrect-encoding-of-file-during-project-opening
  // In the case of the JetBrains client, it's better to avoid a blocking protocol call inside [VirtualFile.contentsToByteArray]
  val [tabFileDeferred, hint] = span("editor composite model") {
    when {
      PlatformUtils.isJetBrainsClient() -> {
        // In the case of the JetBrains client, the editor composite is requested from the backend
        CompletableDeferred(notFullyPreparedFile) to null
      }
      else -> {
        val startEagerly = fileEntry.currentInTab || !isLazyComposite
        // only the startup preparation of an eager composite reads this pipe; a lazy composite reports through its own one
        val startupProgress = if (startEagerly) compositeCoroutineScope.createProgressPipe() else null
        val preparedFile = compositeCoroutineScope.async(CoroutineName("editor file content preload"), start = CoroutineStart.LAZY) {
          if (startupProgress == null) {
            windowAdded.await()
            preloadFileContent(notFullyPreparedFile, fileEditorManager.project)
          }
          else {
            startupProgress.collectProgressUpdates {
              preloadFileContent(notFullyPreparedFile, fileEditorManager.project)
            }
          }
          notFullyPreparedFile
        }

        val model = fileEditorManager.createEditorCompositeModelOnStartup(
          compositeCoroutineScope = compositeCoroutineScope,
          fileProvider = { preparedFile.await() },
          fileEntry = fileEntry,
          publicationReady = windowAdded,
          startupProgress = startupProgress,
        )
        preparedFile to StartupFileEditorOpenOptionsHint(compositeCoroutineScope, model)
      }
    }
  }

  return span("editor tab setup") {
    setupFileTab(compositeCoroutineScope,
                 fileEditorManager,
                 tabFileDeferred,
                 fileEntry,
                 delayedTasks,
                 notFullyPreparedFile,
                 placeholderIcon,
                 hint)
  }
}

private suspend fun preloadFileContent(file: VirtualFile, project: Project) {
  if (file is VirtualFileWithoutContent || file.isCharsetSet) {
    return
  }
  withContext(Dispatchers.IO) {
    withProgressReport {
      ProjectLocator.withPreferredProject(file, project).use {
        try {
          file.contentsToByteArray(true)
        }
        catch (_: FileTooBigException) {
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          LOG.error(e)
        }
      }
    }
  }
}

@Internal
fun setupFileTab(
  compositeCoroutineScope: CoroutineScope,
  fileEditorManager: FileEditorManagerImpl,
  fileDeferred: Deferred<VirtualFile>,
  fileEntry: FileEntry,
  delayedTasks: MutableCollection<Job>,
  notFullyPreparedFile: VirtualFile,
  placeholderIcon: EmptyIcon,
  hint: FileEditorOpenOptionsHint?,
): FileToOpen {
  val tabTitleTask = compositeCoroutineScope.async(context = CoroutineName("editor tab title compute"), start = CoroutineStart.LAZY) {
    EditorTabPresentationUtil.getEditorTabTitleAsync(fileEditorManager.project, fileDeferred.await())
  }
  val tabIconTask = if (UISettings.getInstance().showFileIconInTabs) {
    compositeCoroutineScope.async(context = CoroutineName("editor tab icon compute"), start = CoroutineStart.LAZY) {
      val file = fileDeferred.await()
      readAction {
        computeFileIconImpl(file = file, flags = Iconable.ICON_FLAG_READ_STATUS, project = fileEditorManager.project)
      }
    }
  }
  else {
    null
  }

  // started by `tabColorTask`: an eager start awaits the file of every tab, and that preloads every file before the first paint
  val tabFileColorTask = compositeCoroutineScope.async(CoroutineName("editor tab file status color compute"), start = CoroutineStart.LAZY) {
    val fileStatusManager = fileEditorManager.project.serviceAsync<FileStatusManager>()
    val file = fileDeferred.await()
    readAction {
      (fileStatusManager.getStatus(file).color ?: UIUtil.getLabelForeground()) to
        getForegroundColorForFile(fileEditorManager.project, file)
    }
  }

  val tabEntry = fileEntry.tab
  val initialTabTitle = if (!tabEntry.tabTitle.isNullOrEmpty() && fileEntry.ideFingerprint == ideFingerprint()) {
    delayedTasks.add(tabTitleTask)
    tabEntry.tabTitle
  }
  else {
    tabTitleTask.start()
    notFullyPreparedFile.presentableName
  }

  var cachedIcon: Icon? = null
  val initialTabIcon = if (tabIconTask == null) {
    null
  }
  else {
    cachedIcon = tabEntry.icon
      ?.takeIf { fileEntry.ideFingerprint == ideFingerprint() }
      ?.let { decodeCachedImageIconFromByteArray(it) }
    if (cachedIcon == null) {
      tabIconTask.start()
    }
    else {
      delayedTasks.add(tabIconTask)
    }

    cachedIcon ?: placeholderIcon
  }

  val tabColorTask = compositeCoroutineScope.async(context = CoroutineName("editor tab color compute"), start = CoroutineStart.LAZY) {
    val colorScheme = serviceAsync<EditorColorsManager>().schemeForCurrentUITheme
    val attributes =
      if (fileEditorManager.isProblem(notFullyPreparedFile)) colorScheme.getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES) else null
    val colors = tabFileColorTask.await()

    var effectiveAttributes = if (fileEntry.isPreview) {
      val italic = TextAttributes(null, null, null, null, Font.ITALIC)
      if (attributes == null) italic else TextAttributes.merge(italic, attributes)
    }
    else {
      attributes
    }

    effectiveAttributes = TextAttributes.merge(TextAttributes(), effectiveAttributes).apply {
      foregroundColor = colorScheme.getColor(colors.second)
    }

    colors.first to effectiveAttributes
  }

  val initialTabTextAttributes = if ((tabEntry.textAttributes != null || tabEntry.foregroundColor != null) &&
                                     fileEntry.ideFingerprint == ideFingerprint()) {
    delayedTasks.add(tabColorTask)

    tabEntry.foregroundColor?.let {
      @Suppress("UseJBColor")
      Color(it)
    } to tabEntry.textAttributes?.let { state -> TextAttributes().also { it.readExternal(jsonDomToXml(state)) } }
  }
  else {
    tabColorTask.start()
    null
  }

  return FileToOpen(
    fileEntry = fileEntry,
    file = notFullyPreparedFile,
    hint = hint,
    cachedTabIcon = cachedIcon,
    customizer = { tab ->
      tab.setText(initialTabTitle)
      tab.setIcon(initialTabIcon)

      initialTabTextAttributes?.let {
        tab.setDefaultForegroundAndAttributes(foregroundColor = it.first, attributes = it.second)
      }

      compositeCoroutineScope.launch {
        StartupUiGate.awaitEditorsShown()
        val tooltipText = if (UISettings.getInstance().showTabsTooltips) {
          readAction { fileEditorManager.getFileTooltipText(notFullyPreparedFile, tab.composite) }
        }
        else {
          null
        }
        val title = tabTitleTask.await()
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          tab.setText(title)
          tab.setTooltipText(tooltipText)
        }
      }

      compositeCoroutineScope.launch {
        StartupUiGate.awaitEditorsShown()
        val (foregroundColor, attributes) = tabColorTask.await()
        withContext(Dispatchers.EDT) {
          tab.setDefaultForegroundAndAttributes(
            foregroundColor = foregroundColor,
            attributes = attributes,
          )
        }
      }

      if (tabIconTask != null) {
        compositeCoroutineScope.launch {
          StartupUiGate.awaitEditorsShown()
          val icon = tabIconTask.await()
          withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            tab.setIcon(decorateFileIcon(composite = tab.composite, baseIcon = icon, uiSettings = UISettings.getInstance()))
          }
        }
      }
    },
  )
}

@Internal
data class FileToOpen(
  @JvmField val file: VirtualFile,
  @JvmField val hint: FileEditorOpenOptionsHint?,
  @JvmField val fileEntry: FileEntry,
  @JvmField val cachedTabIcon: Icon? = null,
  @JvmField val customizer: (TabInfo) -> Unit,
)

private fun resolveFileOrLogError(fileEntry: FileEntry, virtualFileManager: VirtualFileManager, project: Project): VirtualFile? {
  val fileIdAdapter = FileIdAdapter.getInstance()

  // In the case of the JetBrains client, it's better to get the file by its ID to avoid a blocking protocol call inside
  // [VirtualFileManager.findFileByUrl]
  val file = LOG.runAndLogException {
    fileIdAdapter.getFile(fileEntry, virtualFileManager, project)
  }
  if (file != null && file.isValid) {
    return file
  }

  val message = "No file exists: ${fileEntry.url}"
  if (ApplicationManager.getApplication().isUnitTestMode) {
    LOG.error(message)
  }
  else {
    LOG.warn(message)
  }
  return null
}

private val ACTIVATE_EDITOR_ON_ESCAPE_HANDLER = KeyEventPostProcessor { e ->
  if (!e.isConsumed && KeymapUtil.isEventForAction(e, IdeActions.ACTION_FOCUS_EDITOR)) {
    var target = e.component
    while (target != null && (target !is Window || target is FloatingDecorator) && target !is EditorsSplitters) {
      target = target.parent
    }
    if (target is IdeFrame) {
      target.project?.let {
        EditorsSplitters.focusDefaultComponentInSplittersIfPresent(it)
        e.consume()
      }
    }
  }
  false
}

private fun enableEditorActivationOnEscape() {
  val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
  kfm.removeKeyEventPostProcessor(ACTIVATE_EDITOR_ON_ESCAPE_HANDLER) // we need only one handler, not one per EditorsSplitters instance
  kfm.addKeyEventPostProcessor(ACTIVATE_EDITOR_ON_ESCAPE_HANDLER)
}

private fun getSplitCount(component: JComponent): Int {
  if (component is Splitter) {
    return getSplitCount(component.firstComponent) + getSplitCount(component.secondComponent)
  }
  return 1
}

/**
 * Focuses what [ToolWindowManagerImpl.focusDefaultToolWindow] focuses when the last editor is closed.
 *
 * It stands down while a claim on the focus of the emptied area is pending, because that focus is the empty state's a creation delay
 * later. This is the other half of standing down — the claim found nothing to focus, so the focus goes where it would have gone.
 */
@RequiresEdt
private fun focusDefaultToolWindowOnEmptiedArea(splitters: EditorsSplitters) {
  val project = splitters.activeProject
  // `hasOpenFiles` is the condition the tool window manager stood down under, so this hands back exactly the focus it gave up: an area
  // this one shares an editor with — a docked editor window — is one it never stood down for
  if (project.isDisposed || FileEditorManager.getInstance(project).hasOpenFiles()) {
    return
  }
  (ToolWindowManager.getInstance(project) as? ToolWindowManagerImpl)?.focusDefaultToolWindow(emptyStateClaimsFocus = false)
}

private fun getSplittersToFocus(suggestedProject: Project?): EditorsSplitters? {
  var project = suggestedProject
  var activeWindow = WindowManagerEx.getInstanceEx().mostRecentFocusedWindow
  if (activeWindow is FloatingDecorator) {
    val lastFocusedFrame = IdeFocusManager.findInstanceByComponent(activeWindow).lastFocusedFrame
    val frameComponent = lastFocusedFrame?.component
    val lastFocusedWindow = if (frameComponent == null) null else SwingUtilities.getWindowAncestor(frameComponent)
    activeWindow = lastFocusedWindow ?: activeWindow
    if (project == null) {
      project = lastFocusedFrame?.project
    }
    return getSplittersForProject(activeWindow = activeWindow, project = project)
  }
  if (activeWindow is IdeFrame.Child) {
    return getSplittersToActivate(activeWindow, project ?: (activeWindow as IdeFrame).project)
  }

  val frame = FocusManagerImpl.getInstance().lastFocusedFrame
  if (frame is IdeFrameImpl && frame.isActive) {
    // a frame that shows frame guests focuses the editors of its active project, see WindowManagerEx.getActiveProject
    val frameProject = ProjectFrameHelper.getFrameHelper(frame)?.project?.let(IdeFrameGuests::activeProjectOf)
    return activeWindow?.let { getSplittersToActivate(activeWindow = it, project = frameProject) }
  }

  // getSplitters is not implemented in unit test mode
  if (project != null && !project.isDefault && !project.isDisposed && !ApplicationManager.getApplication().isUnitTestMode) {
    val workspaceManager = workspaceFileEditorManagerOrNull(project) ?: return FileEditorManagerEx.getInstanceEx(project).splitters
    return workspaceManager.activeSplitters
  }
  return null
}

private fun getSplittersForProject(activeWindow: Window, project: Project?): EditorsSplitters? {
  if (project == null || project.isDisposed) return null
  val workspaceManager = workspaceFileEditorManagerOrNull(project)
  if (workspaceManager == null) {
    val fileEditorManager = FileEditorManagerEx.getInstanceEx(project)
    return fileEditorManager.getSplittersFor(activeWindow) ?: fileEditorManager.splitters
  }
  return if (workspaceManager.getAllSplitters().isEmpty()) null else workspaceManager.getSplittersFor(activeWindow)
}

// When the tool window is hidden by a shortcut, we want focus to return to previously focused splitters.
// When it's hidden by clicking on stripe button, we want focus to stay in the current window.
private fun getSplittersToActivate(activeWindow: Window, project: Project?): EditorsSplitters? {
  if (project == null || project.isDisposed) return null
  val workspaceManager = workspaceFileEditorManagerOrNull(project)
  if (workspaceManager != null && workspaceManager.getAllSplitters().isEmpty()) return null
  if (IdeEventQueue.getInstance().trueCurrentEvent is KeyEvent) {
    val lastFocusedSplitters = if (workspaceManager == null) {
      (FileEditorManagerEx.getInstanceEx(project) as? FileEditorManagerImpl)?.getLastFocusedSplitters()
    }
    else {
      workspaceManager.getLastFocusedSplitters()
    }
    lastFocusedSplitters?.let {
      return it
    }
  }
  return getSplittersForProject(activeWindow, project)
}

/**
 * Creates the splitter of the saved [split] as the restore creates it, see `UiBuilder`.
 */
internal fun createEditorsSplitter(split: EditorSplitterStateSplitter): Splitter {
  val splitter = createSplitter(isVertical = split.isVertical, proportion = split.proportion, minProp = 0.1f, maxProp = 0.9f)
  splitter.putClientProperty(EditorsSplitters.SPLITTER_KEY, true)
  return splitter
}

/** The workspace manager of the workspace of [project]. `null` where the project has no workspace. */
internal fun workspaceFileEditorManagerOrNull(project: Project): WorkspaceFileEditorManagerImpl? {
  return project.workspaceOrNull?.let { WorkspaceFileEditorManager.getInstance(it) as? WorkspaceFileEditorManagerImpl }
}

@Internal
fun createSplitter(isVertical: Boolean, proportion: Float, minProp: Float, maxProp: Float): Splitter {
  return object : Splitter(isVertical, proportion, minProp, maxProp) {
    init {
      setDividerWidth(1)
      setFocusable(false)
    }

    override fun createDivider(): Divider {
      val divider = OnePixelDivider(isVertical, this)
      divider.background = JBColor.namedColor("EditorPane.splitBorder", JBColor.border())
      return divider
    }
  }
}

internal fun decorateFileIcon(composite: EditorComposite, baseIcon: Icon, uiSettings: UISettings): Icon? {
  val showAsterisk = composite.isModified && uiSettings.markModifiedTabsWithAsterisk
  if (!showAsterisk || ExperimentalUI.isNewUI()) {
    return if (uiSettings.showFileIconInTabs) baseIcon else null
  }

  val modifiedIcon = IconUtil.cropIcon(icon = AllIcons.General.Modified, area = JBRectangle(3, 3, 7, 7))
  val result = LayeredIcon(2)
  if (uiSettings.showFileIconInTabs) {
    result.setIcon(baseIcon, 0)
    result.setIcon(modifiedIcon, 1, -modifiedIcon.iconWidth / 2, 0)
  }
  else {
    result.setIcon(EmptyIcon.create(modifiedIcon.iconWidth, baseIcon.iconHeight), 0)
    result.setIcon(modifiedIcon, 1, 0, 0)
  }
  return JBUIScale.scaleIcon(result)
}

private fun applyTabColor(
  composite: EditorComposite,
  attributes: TextAttributes?,
  tab: TabInfo,
  fileColor: Color,
  colorScheme: EditorColorsScheme,
  foregroundFileColor: ColorKey?,
) {
  tab.setDefaultForegroundAndAttributes(
    foregroundColor = fileColor,
    attributes = computeTabTextAttributes(
      composite = composite,
      attributes = attributes,
      colorScheme = colorScheme,
      foregroundFileColor = foregroundFileColor,
    ),
  )
}

/** The text attributes of the tab of [composite]: the problem mark in [attributes], the preview italic, and the file color. */
internal fun computeTabTextAttributes(
  composite: EditorComposite,
  attributes: TextAttributes?,
  colorScheme: EditorColorsScheme,
  foregroundFileColor: ColorKey?,
): TextAttributes {
  val effectiveAttributes = if (composite.isPreview) {
    val italic = TextAttributes(null, null, null, null, Font.ITALIC)
    if (attributes == null) italic else TextAttributes.merge(italic, attributes)
  }
  else {
    attributes
  }
  return TextAttributes.merge(TextAttributes(), effectiveAttributes).apply {
    this.foregroundColor = colorScheme.getColor(foregroundFileColor)
  }
}

/** Starts `editor restoring till paint`, the startup activity of a text editor, see [StartupContent]. */
internal fun startOpenFilesActivity(project: Project) {
  project.putUserData(OPEN_FILES_ACTIVITY, StartUpMeasurer.startActivity(StartUpMeasurer.Activities.EDITOR_RESTORING_TILL_PAINT))
}

/** Ends `editor restoring till paint` at the first paint of a text editor, unless another kind of startup content ended it before. */
internal fun stopOpenFilesActivity(project: Project) {
  project.getUserData(OPEN_FILES_ACTIVITY)?.let { activity ->
    project.putUserData(OPEN_FILES_ACTIVITY, null)
    activity.end()
  }
}

internal class StartupFileEditorOpenOptionsHint(
  val compositeScope: CoroutineScope,
  val model: Flow<EditorCompositeModel>,
) : FileEditorOpenOptionsHint

internal class StartupEditorCompositeProvider : EditorCompositeProvider {
  override fun createComposite(
    project: Project,
    file: VirtualFile,
    window: EditorWindow,
    fileEntry: FileEntry?,
    hint: FileEditorOpenOptionsHint?,
  ): EditorComposite? {
    if (hint !is StartupFileEditorOpenOptionsHint) return null

    val feManager = FileEditorManager.getInstance(project) as FileEditorManagerImpl
    val composite = feManager.createCompositeInstance(
      file = file,
      model = hint.model,
      coroutineScope = hint.compositeScope,
    )
    composite?.isRestoredOnStartup = true
    return composite
  }
}
