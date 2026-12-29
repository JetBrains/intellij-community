package com.intellij.driver.sdk.ui.components.common

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.IdeFrame
import com.intellij.driver.sdk.ManualWaitForIndicators
import com.intellij.driver.sdk.getOpenProjects
import com.intellij.driver.sdk.Project
import com.intellij.driver.sdk.Registry
import com.intellij.driver.sdk.isProjectOpened
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.step
import com.intellij.driver.sdk.waitFor
import com.intellij.driver.sdk.waitNotNull
import com.intellij.driver.sdk.ui.DEFAULT_FIND_TIMEOUT
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.clickForFocus
import com.intellij.driver.sdk.ui.ensureWindowFocused
import com.intellij.driver.sdk.ui.hasNativeTitle
import com.intellij.driver.sdk.ui.ideHasInputFocus
import com.intellij.driver.sdk.ui.isOwnerlessOrTitled
import com.intellij.driver.sdk.ui.isFocusOwnerIn
import com.intellij.driver.sdk.ui.movePointer
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UIComponentsList
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.UiComponent.Companion.waitFound
import com.intellij.driver.sdk.ui.components.common.editor.EditorTabsManager
import com.intellij.driver.sdk.ui.components.common.dialogs.ideStatusBar
import com.intellij.driver.sdk.ui.components.common.toolwindows.ToolWindowLeftToolbarUi
import com.intellij.driver.sdk.ui.components.common.toolwindows.ToolWindowRightToolbarUi
import com.intellij.driver.sdk.ui.components.elements.WindowUiComponent
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.driver.sdk.ui.remote.Window
import com.intellij.driver.sdk.ui.settings.getCurrentUiSettings
import com.intellij.driver.sdk.ui.titlePoint
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.driver.sdk.withoutPauseOnIndicators
import com.intellij.openapi.diagnostic.logger
import com.intellij.tools.ide.util.common.logOutput
import org.jetbrains.annotations.ApiStatus
import java.awt.Frame
import java.awt.Point
import javax.swing.JFrame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private const val DISTRACTION_FREE_MODE_KEY = "editor.distraction.free.mode"

fun Finder.ideFrame(): IdeaFrameUI = x(IdeaFrameUI::class.java) { byJavaClass("com.intellij.openapi.wm.impl.IdeFrameImpl") }

/** The active project frame, by the same order as [ensureIdeFocused] states. Fails when the IDE shows no project frame. */
fun Finder.currentIdeFrame(): IdeaFrameUI = driver.activeFrame(ideFrames().list()) ?: throw IllegalStateException("No IDE frames found")

fun Finder.ideFrames(): UIComponentsList<IdeaFrameUI> = xx(IdeaFrameUI::class.java) { byJavaClass("com.intellij.openapi.wm.impl.IdeFrameImpl") }

/** Waits until the frame is found and ready, and then runs [action] on it. */
fun Finder.ideFrame(action: IdeaFrameUI.() -> Unit) {
  ideFrame().waitFound().action()
}

/** Returns the frame without a search. A check such as `ideFrame().present()` can then find no frame. */
fun Driver.ideFrame(): IdeaFrameUI = ui.ideFrame()

/** Waits until the frame is found and ready, and then runs [action] on it. */
fun Driver.ideFrame(action: IdeaFrameUI.() -> Unit = {}): IdeaFrameUI = ui.ideFrame().waitFound().apply(action)

fun Driver.ideFrame(index: Int, action: IdeaFrameUI.() -> Unit = {}): IdeaFrameUI = ui.ideFrames().list()[index].apply(action)

/**
 * Gives the focus to the IDE if the IDE does not have the input focus yet, and waits until it has it.
 * The Driver calls it after the IDE start and after a reused IDE reopens the project. Call it in a test after another
 * application, as a browser, took the focus. To give the focus to one window of the IDE, call [WindowUiComponent.ensureFocused].
 *
 * With an open project, the target is the active project frame, and the call is [IdeaFrameUI.ensureFocused]. With several
 * frames, the active frame is the focused frame, else the last focused frame, else the frame of the project with the
 * latest activation. A focus owner in a window that the frame owns, as a popup or a dialog, counts as the focus of the frame.
 * The call does nothing when another window of the IDE, as a diff window, has the focus and the IDE has the input focus.
 * Without a project, the target is the last created focusable window without an owner or with a native title.
 * Such a window is a dialog or the Welcome screen, and never a popup.
 *
 * The call restores a minimized project frame. It fails when the IDE shows no window that can get the focus, or when the
 * IDE does not get the input focus. It does not wait for a window or for the indicators, and it writes what it did to the build log.
 */
fun Driver.ensureIdeFocused() {
  check(focusIde(restoreMinimized = true)) { "The IDE shows no window that can get the focus" }
}

/**
 * Gives the focus to the IDE as [ensureIdeFocused] does, for the Driver after the IDE start.
 * Returns false and changes nothing when the target is not shown yet or the project frame is minimized.
 */
@ApiStatus.Internal
fun Driver.tryEnsureIdeFocused(): Boolean = focusIde(restoreMinimized = false)

/**
 * Moves the mouse pointer to an empty place of the active project frame, for the Driver before a test starts.
 * The previous test can leave the pointer at a place where a component of this test shows a tooltip.
 * Such a tooltip takes the Escape press.
 * The pointer stays where it is when the frame has no empty place.
 */
@ApiStatus.Internal
fun Driver.movePointerToEmptyPlace(): Unit = withoutPauseOnIndicators { ui.currentIdeFrame().movePointerToEmptyPlace() }

private fun Driver.focusIde(restoreMinimized: Boolean): Boolean = withoutPauseOnIndicators {
  if (getOpenProjects().isNotEmpty()) {
    val frame = activeFrame(ui.ideFrames().list()) ?: return@withoutPauseOnIndicators false
    if (!restoreMinimized && frame.isMinimized()) return@withoutPauseOnIndicators false
    if (ideHasInputFocus(ui.robot)) {
      logOutput("A window of the IDE has the focus and the IDE has the input focus")
      return@withoutPauseOnIndicators true
    }
    if (frame.isMinimized()) frame.unminimize()
    frame.ensureFocused()
    logOutput("The IDE frame of the project ${frame.project?.getName()} or its window has the focus and the IDE has the input focus")
    return@withoutPauseOnIndicators true
  }
  val window = utility(Window::class).getWindows()
                 .lastOrNull { it.isShowing() && it.isFocusableWindow() && isOwnerlessOrTitled(it) }
               ?: return@withoutPauseOnIndicators false
  ensureWindowFocused(window, ui.robot)
  logOutput("No project is open, and a window of the IDE has the focus and the IDE has the input focus")
  true
}

/** The frame that the IDE shows as active, by the same order as [ensureIdeFocused] states. */
private fun Driver.activeFrame(frames: List<IdeaFrameUI>): IdeaFrameUI? {
  if (frames.size <= 1) return frames.firstOrNull()
  frames.firstOrNull { isFocusOwnerIn(it.component) }?.let { return it }
  val lastFocusedPath = utility(IdeFocusManagerRef::class).getGlobalInstance().getLastFocusedFrame()?.getProject()?.getBasePath()
  val paths = frames.associateWith { it.project?.getBasePath() }
  if (lastFocusedPath != null) {
    frames.firstOrNull { paths[it] == lastFocusedPath }?.let { return it }
  }
  val recentProjects = utility(RecentProjectsManagerRef::class).getInstanceEx()
  return frames.maxBy { frame -> paths[frame]?.let { recentProjects.getActivationTimestamp(it) } ?: 0L }
}

/**
 * Waits until the IDE shows a window that a test can use.
 *
 * The IDE shows either project frames or the Welcome screen. This method waits for one of the two.
 * It then waits until each project frame is ready. See [IdeaFrameUI.waitReady].
 * The Welcome screen has no project, so the method does no readiness check on it.
 */
fun Driver.waitForIdeFrameReady(timeout: Duration = DEFAULT_FIND_TIMEOUT) {
  waitNotNull(
    message = "A project frame or the Welcome screen is available",
    timeout = maxOf(timeout, 1.minutes),
    getter = { ui.ideFrames().list().takeIf { it.isNotEmpty() || ui.welcomeScreen().present() } },
  ).forEach { it.waitReady(timeout) }
}

fun Finder.projectIdeFrame(projectName: String, action: IdeaFrameUI.() -> Unit) {
  x(IdeaFrameUI::class.java) { and(byJavaClass("com.intellij.openapi.wm.impl.IdeFrameImpl"), contains(byAccessibleName(projectName))) }.action()
}

fun Driver.projectIdeFrame(projectName: String, action: IdeaFrameUI.() -> Unit) {
  this.ui.projectIdeFrame(projectName, action)
}

open class IdeaFrameUI(data: ComponentData) : WindowUiComponent(data) {
  private val ideaFrameComponent by lazy { driver.cast(component, IdeFrameImpl::class) }

  val project: Project?
    get() = driver.utility(ProjectFrameHelper::class).getFrameHelper(component).getProject()

  val editorTabsManager: EditorTabsManager get() = EditorTabsManager(this)

  val isFullScreen: Boolean
    get() = ideaFrameComponent.isInFullScreen()

  val isMaximized: Boolean
    get() = ideaFrameComponent.getExtendedState().and(JFrame.MAXIMIZED_BOTH) != 0

  val leftToolWindowToolbar: ToolWindowLeftToolbarUi =
    x(ToolWindowLeftToolbarUi::class.java) { byJavaClass("com.intellij.toolWindow.ToolWindowLeftToolbar") }

  val rightToolWindowToolbar: ToolWindowRightToolbarUi =
    x(ToolWindowRightToolbarUi::class.java) { byJavaClass("com.intellij.toolWindow.ToolWindowRightToolbar") }

  override fun waitReady(timeout: Duration) {
    val readinessTimeout = maxOf(timeout, 1.minutes)
    // The checks below search inside this frame. The caller caches the frame component before this call,
    // so these searches reuse the cached component and do not re-enter waitReady.
    super.waitReady(readinessTimeout)
    if (welcomeScreen().present()) {
      // In split mode the Welcome screen is a panel inside the frame. Such a frame has no project.
      logger<Driver>().info("The IDE frame shows the Welcome screen, skipping the project readiness checks")
      return
    }
    val currentProject = waitForOpenProject(readinessTimeout)
    if (driver.isWelcomeProject(currentProject)) {
      logger<Driver>().info("The IDE frame shows the welcome-screen project, skipping the project frame checks")
      return
    }
    val (toolbarShown, statusBarShown) = shownFrameParts()
    fun List<List<UiComponent>>.describe(): String = joinToString { group -> group.joinToString(" or ") }
    waitFor(
      message = "IDE frame elements are rendered",
      timeout = readinessTimeout,
      errorMessage = { notRendered: List<List<UiComponent>> -> "IDE frame elements were not rendered: ${notRendered.describe()}" },
      getter = {
        requiredFrameParts(currentProject, toolbarShown, statusBarShown).filterNot { group ->
          group.any { component -> runCatching { component.present() }.getOrDefault(false) }
        }.also { notRendered ->
          if (notRendered.isNotEmpty()) {
            logger<Driver>().info("Waiting for IDE frame elements to render: ${notRendered.describe()}")
          }
        }
      },
      checker = { it.isEmpty() },
    )
  }

  private fun waitForOpenProject(timeout: Duration): Project {
    val currentProject = waitNotNull(
      message = "The project of the IDE frame is available",
      timeout = timeout,
      getter = { runCatching { project }.getOrNull() },
    )
    waitFor("Project is opened", timeout) {
      driver.isProjectOpened(currentProject)
    }
    return currentProject
  }

  /** Distraction-free mode and Zen mode hide the toolbar. The status bar follows its UI setting. */
  private fun shownFrameParts(): Pair<Boolean, Boolean> {
    val toolbarShown = !readOrDefault("The distraction-free mode state", false) {
      driver.utility(Registry::class).`is`(DISTRACTION_FREE_MODE_KEY)
    }
    val statusBarShown = readOrDefault("The status bar setting", true) {
      driver.getCurrentUiSettings().showStatusBar
    }
    val skipped = listOfNotNull(
      "toolbar (distraction-free mode)".takeUnless { toolbarShown },
      "status bar (UI settings)".takeUnless { statusBarShown },
    )
    if (skipped.isNotEmpty()) {
      logger<Driver>().info("Skipping the frame parts: ${skipped.joinToString()}")
    }
    return Pair(toolbarShown, statusBarShown)
  }

  private fun requiredFrameParts(project: Project, toolbarShown: Boolean, statusBarShown: Boolean): List<List<UiComponent>> {
    return buildList {
      if (toolbarShown) {
        add(listOf(mainToolbar, toolbarHeader))
        add(listOf(abstractToolbarCombo {
          and(byType("com.intellij.openapi.wm.impl.AbstractToolbarCombo"), contains(byAccessibleName(project.getName())))
        }))
      }
      if (statusBarShown) {
        add(listOf(ideStatusBar()))
      }
    }
  }

  @ManualWaitForIndicators
  @Deprecated("Call Driver.waitForIndicators(timeout), preferably waitSmartLongEnough = false.",
              ReplaceWith("driver.waitForIndicators(timeout)", "com.intellij.driver.sdk.waitForIndicators"))
  fun waitForIndicators(timeout: Duration = 5.minutes) {
    driver.waitForIndicators({ project?.takeUnless { driver.isWelcomeProject(it) } }, timeout)
  }

  fun closeProject() {
    step("Close project window and wait for it to disappear") {
      driver.invokeAction("CloseProject")
    }
  }

  fun saveAll() {
    step(name = "Save All files") {
      driver.invokeAction("SaveAll")
    }
  }

  fun maximize() {
    driver.withContext(OnDispatcher.EDT) {
      ideaFrameComponent.setExtendedState(ideaFrameComponent.getExtendedState().or(JFrame.MAXIMIZED_BOTH))
    }
  }

  fun unmaximize() {
    driver.withContext(OnDispatcher.EDT) {
      ideaFrameComponent.setExtendedState(ideaFrameComponent.getExtendedState() and JFrame.MAXIMIZED_BOTH.inv())
    }
  }

  fun resize(width: Int, height: Int) {
    driver.withContext(OnDispatcher.EDT) {
      ideaFrameComponent.setSize(width, height)
    }
  }

  /** Opens the settings of the project of this frame. The context is the frame, so the call does not depend on the focus. */
  fun openSettingsDialog() {
    step("Open settings dialog via IDE action") {
      driver.invokeAction("ShowSettings", now = false, component = component)
    }
  }

  /** Clicks the frame for the focus at an empty place of the main toolbar, else as each window does. */
  override fun clickForFocus() {
    val (target, point) = emptyToolbarPlaceOrNull() ?: titlePlace()
    driver.clickForFocus(target, point, robot)
  }

  internal fun movePointerToEmptyPlace() {
    val place = emptyToolbarPlaceOrNull() ?: if (driver.hasNativeTitle(component)) titlePlace() else null
    if (place == null) {
      logOutput("The mouse pointer does not move: the frame has no main toolbar with an empty place and no native title")
      return
    }
    val (target, point) = place
    movePointer(target, point, robot)
  }

  private fun emptyToolbarPlaceOrNull(): Pair<Component, Point>? {
    val toolbar = mainToolbar
    val freePoint = if (toolbar.present()) toolbar.emptyAreaPointOrNull() else null
    return freePoint?.let { toolbar.component to it }
  }

  private fun titlePlace(): Pair<Component, Point> = component to driver.titlePoint(component)

  fun isMinimized(): Boolean = ideaFrameComponent.getState() == Frame.ICONIFIED

  fun unminimize() {
    driver.withContext(OnDispatcher.EDT) { ideaFrameComponent.setState(Frame.NORMAL) }
  }
}

/** Returns true when [project] is the welcome-screen project. */
internal fun Driver.isWelcomeProject(project: Project): Boolean =
  readOrDefault("The welcome-screen project check", false) {
    utility(WelcomeUtils::class).isWelcomeProject(project)
  }

private fun readOrDefault(what: String, default: Boolean, read: () -> Boolean): Boolean =
  runCatching(read)
    .onFailure { logger<Driver>().info("$what is not available: ${it.message}") }
    .getOrDefault(default)

@Remote("com.intellij.ide.welcomeScreen.WelcomeUtils")
interface WelcomeUtils {
  fun isWelcomeProject(project: Project): Boolean
}

@Remote("com.intellij.openapi.wm.IdeFocusManager")
private interface IdeFocusManagerRef {
  fun getGlobalInstance(): IdeFocusManagerRef
  fun getLastFocusedFrame(): IdeFrame?
}

@Remote("com.intellij.ide.RecentProjectsManagerBase", rdTarget = RdTarget.BACKEND)
private interface RecentProjectsManagerRef {
  fun getInstanceEx(): RecentProjectsManagerRef
  fun getActivationTimestamp(path: String): Long?
}

@Remote("com.intellij.openapi.wm.impl.ProjectFrameHelper")
interface ProjectFrameHelper {
  fun getFrameHelper(window: Component): ProjectFrameHelper
  fun getProject(): Project?
}

@Remote("com.intellij.openapi.wm.impl.IdeFrameImpl")
interface IdeFrameImpl : Window {
  fun isInFullScreen(): Boolean
  fun getExtendedState(): Int
  fun setExtendedState(state: Int)
  fun setSize(width: Int, height: Int)
  fun getState(): Int
  fun setState(state: Int)
}
