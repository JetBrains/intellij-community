package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.service
import com.intellij.driver.sdk.remoteDev.isLightSession
import com.intellij.driver.sdk.ui.components.common.isWelcomeProject
import com.intellij.openapi.diagnostic.logger
import java.time.Instant
import kotlin.collections.emptyList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@RequiresOptIn(
  level = RequiresOptIn.Level.WARNING,
  message = "Prefer the pauseOnIndicators parameter of runIdeWithDriver. " +
            "Use waitForIndicators only when pauseOnIndicators does not work for the test. " +
            "Add @OptIn(ManualWaitForIndicators::class) after you check this requirement."
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class ManualWaitForIndicators

fun Driver.getProgressIndicators(project: Project): List<Pair<TaskInfo?, ProgressModel?>> {
  return withContext {
    val ideFrame = service<WindowManager>().getIdeFrame(project)
    val statusBar = ideFrame?.getStatusBar() ?: return@withContext emptyList()
    statusBar.getBackgroundProcessModels()
  }
}

private fun Driver.logProgressIndicators(project: Project) {
  return withContext {
    val ideFrame = service<WindowManager>().getIdeFrame(project)
    val statusBar = ideFrame?.getStatusBar() ?: return@withContext
    logger<Driver>().info("Running indicators were detected:\n" +
                          "${statusBar.getBackgroundProcessModels().map { it.first?.getTitle() ?: "Task with no title" }}")
  }
}

fun Driver.indicatorsRunning(project: Project): Boolean {
  return getProgressIndicators(project).isNotEmpty()
}

fun Driver.indicatorsRunningOrDumbMode(project: Project): Boolean {
  return indicatorsRunning(project) || service<DumbService>(project).isDumb()
}

/**
 * !!! ATTENTION !!!
 *
 * The only guarantee you have after this method is that reference to Project won't be null.
 * The UI, Project View, services and everything else might not be yet initialized.
 * Use [waitForIndicators] instead if you're not 100% sure otherwise you might get flaky test.
 * Also, you can avoid calling this method before [waitForIndicators] since it also waits for an open project.
 *
 * The project of the non-modal Welcome screen does not count as open.
 * To wait for it, pass [welcomeProject] to [waitForIndicators].
 */
fun Driver.waitForProjectOpen(timeout: Duration = 1.minutes) {
  withoutPauseOnIndicators {
    waitFor(
      message = "Project is opened",
      timeout = timeout,
      errorMessage = { project ->
        if (project != null && isWelcomeProject(project)) {
          "Project is opened: only the project of the Welcome screen is open. " +
          "To wait on the Welcome screen, call waitForIndicators(::welcomeProject, timeout)"
        }
        else {
          "Project is opened: the project of the test is $project"
        }
      },
      getter = { singleProjectOrNull() },
      checker = { project -> project != null && !isWelcomeProject(project) && isProjectOpened(project) },
    )
  }
}

/**
 * Method waits till a project is opened and there are no indicators for 10 seconds.
 *
 * [ignoreDumbMode] treats a project in dumb mode as idle. A product that holds a project in dumb mode on purpose,
 * such as JetBrains Focus, never leaves it, so a wait for smart mode there never ends.
 */
@ManualWaitForIndicators
fun Driver.waitForIndicators(project: Project, timeout: Duration, waitSmartLongEnough: Boolean = true, ignoreDumbMode: Boolean = false) {
  pollIndicators({ project }, timeout, waitSmartLongEnough = waitSmartLongEnough, ignoreDumbMode = ignoreDumbMode)
}

/**
 * Method waits till a project is opened and there are no indicators for 10 seconds.
 *
 * [ignoreDumbMode] treats a project in dumb mode as idle. A product that holds a project in dumb mode on purpose,
 * such as JetBrains Focus, never leaves it, so a wait for smart mode there never ends.
 *
 * This wait ignores the project of the non-modal Welcome screen. To wait there, call `waitForIndicators(::welcomeProject, timeout)`.
 */
@ManualWaitForIndicators
fun Driver.waitForIndicators(timeout: Duration, waitSmartLongEnough: Boolean = true, ignoreDumbMode: Boolean = false) {
  waitForProjectOpen(timeout)
  pollIndicators(::singleProject, timeout, waitSmartLongEnough = waitSmartLongEnough, ignoreDumbMode = ignoreDumbMode)
}

/**
 * Method waits till the project of [projectGet] is opened and there are no indicators for 10 seconds.
 *
 * Each poll calls [projectGet], so the project can open during the wait. An exception of [projectGet] means that it is not open yet.
 * For example, `waitForIndicators(::welcomeProject, 5.minutes)` waits on the non-modal Welcome screen.
 */
@ManualWaitForIndicators
fun Driver.waitForIndicators(
  projectGet: () -> Project?,
  timeout: Duration,
  waitSmartLongEnough: Boolean = true,
  ignoreDumbMode: Boolean = false,
) {
  pollIndicators(projectGet, timeout, waitSmartLongEnough = waitSmartLongEnough, ignoreDumbMode = ignoreDumbMode)
}

/**
 * Method waits till a project is opened and there are no indicators for 10 seconds.
 *
 * The wait runs without the pause on the indicators. Its own driver calls must not start a nested wait.
 *
 * [stopWaitingInModalContext] stops the wait without a failure when the indicators or dumb mode are visible in a modal context.
 * The wait also ends without a failure when the project is disposed, because a disposed project never opens again.
 */
internal fun Driver.pollIndicators(
  projectGet: () -> Project?,
  timeout: Duration,
  waitSmartLongEnough: Boolean = true,
  ignoreDumbMode: Boolean = false,
  stopWaitingInModalContext: Boolean = false,
): Unit = withoutPauseOnIndicators {
  var smartLongEnoughStart: Instant? = null

  waitFor("Indicators with waitSmartLongEnough=$waitSmartLongEnough, ignoreDumbMode=$ignoreDumbMode", timeout) {
    val project = runCatching { projectGet.invoke() }.getOrNull()
    val projectReady = (project != null && isProjectOpened(project))
    val indicatorsVisible = projectReady && if (ignoreDumbMode || isLightSession()) {
      indicatorsRunning(project)
    }
    else {
      indicatorsRunningOrDumbMode(project)
    }
    if (!projectReady) {
      if (project != null && runCatching { project.isDisposed() }.getOrDefault(true)) {
        logger<Driver>().info("The project is disposed. The wait for the indicators and dumb mode ends.")
        return@waitFor true
      }
      logger<Driver>().info("The project is not opened.")
    }
    if (indicatorsVisible) {
      logProgressIndicators(project)
      if (stopWaitingInModalContext && isInModalContext()) {
        logger<Driver>().info("The IDE is in a modal context. The wait for the indicators and dumb mode ends.")
        return@waitFor true
      }
    }
    if (!projectReady || indicatorsVisible) {
      smartLongEnoughStart = null
      return@waitFor false
    }

    if (waitSmartLongEnough) {
      val start = smartLongEnoughStart
      if (start == null) {
        smartLongEnoughStart = Instant.now()
      }
      else {
        val now = Instant.now()
        if (start.plusSeconds(10).isBefore(now)) {
          return@waitFor true // we are smart long enough
        }
      }
      false
    }
    else {
      true
    }
  }
}
