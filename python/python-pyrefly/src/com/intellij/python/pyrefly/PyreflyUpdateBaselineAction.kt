// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyrefly

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.getClients
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ConcurrentProcessWeight
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.execute
import com.intellij.python.lsp.core.PyLspService
import com.intellij.python.lsp.core.isActiveOn
import com.intellij.python.lsp.core.servedInterpreterOf
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.intellij.python.pyproject.model.evolution.getInterpreter
import com.intellij.python.pyrefly.lsp.PyreflyLspIntegrationProvider
import com.intellij.python.pyrefly.lsp.pyreflyBundle
import com.intellij.python.pytools.backend.runtime.toolExecutableWithBaseArgs
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.findPyProjectForFile
import com.jetbrains.python.project.pyProjects
import com.jetbrains.python.sdk.asModuleOrProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

private const val NOTIFICATION_GROUP_ID: String = "Python LSP Tools"

/**
 * Records the errors that Pyrefly reports now in the baseline file of the project, with `pyrefly check --update-baseline`.
 *
 * Pyrefly's language server reads the baseline, but it offers no command that writes one. So the action runs the CLI
 * the way a terminal or CI would, see [updatePyreflyBaseline].
 */
@ApiStatus.Internal
class PyreflyUpdateBaselineAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    val visible = project != null && TrustedProjects.isProjectTrusted(project) && PyreflyPyTool.getInstance().isActiveOn(project)
    e.presentation.isVisible = visible
    e.presentation.isEnabled = visible && pyreflyBaselineProject(project, e.getData(PyProjectDataKeys.PY_PROJECT),
                                                                 e.getData(CommonDataKeys.VIRTUAL_FILE)) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val contextProject = e.getData(PyProjectDataKeys.PY_PROJECT)
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
    project.service<PyLspService>().cs.launch {
      val pyProject = readAction { pyreflyBaselineProject(project, contextProject, file) } ?: return@launch
      val result = withBackgroundProgress(project, pyreflyBundle.getMessage("pyrefly.update.baseline.progress")) {
        updatePyreflyBaseline(pyProject)
      }
      val group = NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP_ID)
      val notification = when (result) {
        is Result.Success<Path?> -> {
          // The path matters: the baseline can belong to a directory above the Python project.
          val baseline = htmlLines(result.result?.pathForUser().orEmpty())
          group.createNotification(pyreflyBundle.getMessage("pyrefly.update.baseline.done"), baseline, NotificationType.INFORMATION)
        }
        is Result.Failure<PyError> -> group.createNotification(pyreflyBundle.getMessage("pyrefly.update.baseline.failed"),
                                                               htmlLines(result.error.message), NotificationType.ERROR)
      }
      notification.notify(project)
    }
  }
}

/** [text] as the HTML content of a notification. The output of Pyrefly can hold `<` and has several lines. */
@ApiStatus.Internal
fun htmlLines(text: @NlsSafe String): @NlsSafe String =
  HtmlBuilder().appendWithSeparators(HtmlChunk.br(), text.lines().map { HtmlChunk.text(it) }).toString()

/**
 * The Python project to update the baseline for: [contextProject], else the project of [file], else the only one of
 * [project]. `null` when several projects are left and nothing chooses one of them.
 */
@ApiStatus.Internal
@RequiresReadLock
fun pyreflyBaselineProject(project: Project, contextProject: PyProject?, file: VirtualFile?): PyProject? =
  contextProject ?: file?.let(project::findPyProjectForFile) ?: project.pyProjects.singleOrNull()

/**
 * Runs `pyrefly check --update-baseline` for [pyProject], and then makes the running Pyrefly servers of the project
 * publish their diagnostics again against the new baseline. Returns the baseline file.
 *
 * A baseline belongs to a configuration, and Pyrefly always checks everything that the configuration covers. So for a
 * nested Python project that shares the configuration of a directory above it, the run starts in that directory and
 * takes the interpreter from [pyreflyBaselineRunner], not simply from [pyProject].
 *
 * The run passes no interpreter when the configuration chooses one, because the flag would win over it. When neither
 * the configuration nor a Python project gives one, there is no run: Pyrefly would take any `python3` and write a
 * baseline without the packages of the environment. Unlike the
 * language server, the run also leaves out the roots of the IDE. CI compares against the baseline with a plain
 * `pyrefly check`, so the baseline has to hold what that run reports.
 */
@ApiStatus.Internal
suspend fun updatePyreflyBaseline(pyProject: PyProject): PyResult<Path?> {
  // Pyrefly reads the files from the disk.
  withContext(Dispatchers.EDT) { FileDocumentManager.getInstance().saveAllDocuments() }

  val config = findPyreflyConfig(pyProject.baseDir)
  val runner = pyreflyBaselineRunner(pyProject, config).getOr { return it }
  val (binary, baseArgs) = runner.pyProject.asModuleOrProject
    .toolExecutableWithBaseArgs(PyreflyPyTool.getInstance(), workingDir = config?.directory ?: pyProject.baseDir)
    .getOr { return it }
  val args = Args(*baseArgs.toTypedArray(), *pyreflyBaselineArguments(runner.interpreter).toTypedArray())
  // A check of the whole project can take long, and it is all the action waits for.
  val options = ExecOptions(timeout = 30.minutes, weight = ConcurrentProcessWeight.HEAVY)
  ExecService().execute(binary, args, options) { output ->
    pyreflyBaselineOutcome(output.exitCode, output.stdoutString, output.stderrString)
  }.getOr { return it }
  baselineWritten(pyProject.project, config?.baseline)
  return PyResult.success(config?.baseline)
}

/**
 * How to run Pyrefly for a baseline.
 *
 * @property pyProject the Python project whose environment gives the Pyrefly executable
 * @property interpreter the Python binary to pass to Pyrefly, or `null` when the configuration chooses the interpreter
 */
@ApiStatus.Internal
class PyreflyBaselineRunner(val pyProject: PyProject, val interpreter: Path?)

/**
 * The [PyreflyBaselineRunner] for the baseline of [config], the configuration of [pyProject].
 *
 * The Python project in the directory of [config] provides the interpreter. Without such a project, the Python projects
 * that share [config] provide it. They must then agree on one, because Pyrefly checks all of them in one run. Only an
 * interpreter that the language server serves counts, see [servedInterpreterOf].
 */
@ApiStatus.Internal
suspend fun pyreflyBaselineRunner(pyProject: PyProject, config: PyreflyConfigFile?): PyResult<PyreflyBaselineRunner> {
  val ownBinary = pyProject.pythonBinary()
  if (config == null) {
    return if (ownBinary == null) noInterpreter(pyProject) else PyResult.success(PyreflyBaselineRunner(pyProject, ownBinary))
  }
  val owner = pyProject.project.pyProjects.firstOrNull { it.baseDir == config.directory }
  val ownerBinary = owner?.pythonBinary()
  if (owner != null && ownerBinary != null) {
    return PyResult.success(PyreflyBaselineRunner(owner, ownerBinary.takeUnless { config.choosesInterpreter }))
  }
  if (config.choosesInterpreter) return PyResult.success(PyreflyBaselineRunner(pyProject, interpreter = null))
  val sharing = pyProject.project.pyProjects
    .filter { it.baseDir.startsWith(config.directory) && findPyreflyConfig(it.baseDir)?.path == config.path }
    .mapNotNull { sharing -> sharing.pythonBinary()?.let { PyreflyBaselineRunner(sharing, it) } }
  if (sharing.distinctBy { it.interpreter }.size == 1) {
    return PyResult.success(sharing.firstOrNull { it.pyProject == pyProject } ?: sharing.first())
  }
  // A file that does not parse can still name an interpreter, so it is the first thing to fix.
  if (config.parseError != null) {
    return PyResult.localizedError(pyreflyBundle.getMessage("pyrefly.update.baseline.broken.configuration", config.path.pathForUser(),
                                                            config.parseError))
  }
  if (sharing.isEmpty()) return noInterpreter(pyProject)
  return PyResult.localizedError(pyreflyBundle.getMessage("pyrefly.update.baseline.different.interpreters", config.path.pathForUser()))
}

/** The path as the machine of the project writes it, for example `/home/...` and not `\\wsl.localhost\...` for WSL. */
private fun Path.pathForUser(): @NlsSafe String = asEelPath().toString()

private fun noInterpreter(pyProject: PyProject): PyResult<Nothing> =
  PyResult.localizedError(pyreflyBundle.getMessage("pyrefly.update.baseline.no.interpreter", pyProject.name))

private suspend fun PyProject.pythonBinary(): Path? = getInterpreter()?.let(::servedInterpreterOf)?.pythonBinary

/**
 * The arguments of `pyrefly check` that rewrite the baseline, for the interpreter at [interpreter].
 *
 * The output format is explicit, because [pyreflyBaselineOutcome] needs the errors on stdout, and the configuration can
 * turn them off with `output-format = "omit-errors"`.
 */
@ApiStatus.Internal
fun pyreflyBaselineArguments(interpreter: Path?): List<String> = buildList {
  add("check")
  add("--update-baseline")
  add("--output-format")
  add("min-text")
  if (interpreter != null) {
    add("--python-interpreter-path")
    // Pyrefly runs on the machine of the interpreter, which can be WSL or a container.
    add(interpreter.asEelPath().toString())
  }
}

/**
 * Whether a `pyrefly check --update-baseline` run wrote the baseline, from its exit code and its output.
 *
 * Pyrefly exits with 1 both when it reports errors and when it cannot run at all, for example when no baseline is
 * configured. It writes the baseline before it prints the errors on stdout. So a run that exits with 1 and printed
 * errors wrote the baseline. A run that printed none failed before that, and stderr says why, after the log lines of
 * Pyrefly, which the failure leaves out.
 */
@ApiStatus.Internal
fun pyreflyBaselineOutcome(exitCode: Int, stdout: String, stderr: String): Result<Unit, @NlsSafe String> = when {
  exitCode == 0 -> Result.success(Unit)
  exitCode == 1 && stdout.isNotBlank() -> Result.success(Unit)
  else -> {
    val reason = stderr.lineSequence().filterNot { PYREFLY_LOG_LINE.matches(it) }.joinToString("\n").trim()
    Result.failure(reason.ifEmpty { stderr.trim().ifEmpty { stdout.trim() } })
  }
}

/** A line of the log of Pyrefly on stderr, such as ` INFO Checking project configured at ...`. */
private val PYREFLY_LOG_LINE = Regex("""^\s*(TRACE|DEBUG|INFO|WARN)\s.*""")

/**
 * Tells the IDE and the running Pyrefly servers that [baseline] changed.
 *
 * Pyrefly reads the baseline again each time it publishes diagnostics, but it does not watch the file. A configuration
 * change makes it check the open files again and publish their diagnostics.
 */
private suspend fun baselineWritten(project: Project, baseline: Path?) {
  if (baseline != null) LocalFileSystem.getInstance().refreshNioFiles(listOf(baseline), true, false, null)
  for (client in LspClientManager.getInstance(project).getClients<PyreflyLspIntegrationProvider>()) {
    if (client.state != LspServerState.Running) continue
    client.sendNotification { it.workspaceService.didChangeConfiguration(DidChangeConfigurationParams(emptyMap<String, Any>())) }
  }
}
