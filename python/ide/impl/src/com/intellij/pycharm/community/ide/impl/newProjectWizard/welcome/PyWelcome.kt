// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome

import com.intellij.execution.RunManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.ide.IdeBundle
import com.intellij.ide.impl.ProjectViewSelectInTarget
import com.intellij.ide.projectView.impl.ProjectViewPane
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.AppUIExecutor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readAndEdtWriteAction
import com.intellij.openapi.client.ClientSystemInfo
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.FileElement
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.keymap.KeymapUtil.getShortcutText
import com.intellij.openapi.keymap.MacKeymapUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbAwareRunnable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCoreUtil
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.writeText
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.platform.DirectoryProjectConfigurator
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.pycharm.community.ide.impl.PyCharmCommunityCustomizationBundle
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcomeCollector.ProjectType
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcomeCollector.ProjectViewPoint
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcomeCollector.ProjectViewResult
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcomeCollector.RunConfigurationResult
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcomeCollector.ScriptResult
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcomeCollector.logWelcomeRunConfiguration
import com.intellij.python.community.common.welcomeScreen.PyWelcomeBundle
import com.intellij.python.pyproject.model.evolution.findMainPythonInterpreter
import com.intellij.python.pyproject.model.evolution.getInterpreter
import com.intellij.python.sdk.backend.detectedHomePath
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.xdebugger.XDebuggerUtil
import com.jetbrains.python.PythonPluginDisposable
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.onFailure
import com.jetbrains.python.onSuccess
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.run.PythonRunConfigurationProducer
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.asModuleOrProject
import com.jetbrains.python.sdk.findPyProject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.CalledInAny
import org.jetbrains.annotations.CheckReturnValue
import java.io.IOException

internal class PyWelcomeConfigurator : DirectoryProjectConfigurator {
  override val isEdtRequired: Boolean
    get() = false

  override fun configureProject(project: Project, baseDir: VirtualFile, moduleRef: Ref<Module>, isProjectCreatedWithWizard: Boolean) {
    if (isProjectCreatedWithWizard || isInsideTempDirectory(baseDir) || WelcomeScreenProjectProvider.isWelcomeScreenProject(project)) {
      return
    }

    val moduleOrProject = moduleRef.get()?.asModuleOrProject ?: project.asModuleOrProject
    StartupManager.getInstance(project).runAfterOpened(DumbAwareRunnable {
      PyWelcomeCollector.logWelcomeProject(project, ProjectType.OPENED)
      project.service<PyWelcomeScope>().scope.launch {
        PyWelcome.makeWelcomeScriptForOpenedDir(project, baseDir, findInterpreterHome(moduleOrProject))
      }
    })
  }

  private fun isInsideTempDirectory(baseDir: VirtualFile): Boolean {
    val tempDir = StandardFileSystems.local().findFileByPath(FileUtil.getTempDirectory()) ?: return false
    return VfsUtil.isAncestor(tempDir, baseDir, true)
  }
}

/** Creates the welcome script `main.py` for a new project and for an empty directory that the user opens. */
internal object PyWelcome {
  private const val SCRIPT_NAME = "main.py"
  private val LOG = logger<PyWelcome>()

  /**
   * The outcome of an attempt to create the script.
   *
   * @param pyResult the script, `null` if the directory must not get one, or an error for the user
   * @param fusResult the same outcome for the usage statistics
   */
  data class ScriptCreationResult<T : PsiFile?>(val pyResult: Result<T, MessageError>, val fusResult: ScriptResult)

  /**
   * Decides in the write action of [makeWelcomeScript] if the directory gets the script.
   *
   * @param T `PsiFile` if the directory always gets the script, `PsiFile?` if it can stay without one
   */
  fun interface ScriptDecision<T : PsiFile?> {
    /**
     * Runs under the write lock, so it must be short and must not wait for the EDT.
     *
     * @param validDir the valid entry of the project directory. Use it and not the directory that you gave to [makeWelcomeScript],
     * because that one can be invalid.
     * @param createScriptFile creates the script in [validDir]. If the script file exists already, returns it unchanged. Do not call
     * it if the directory must stay unchanged.
     * @return the result of [createScriptFile], or a result with no script
     */
    @RequiresWriteLock
    @RequiresBackgroundThread
    fun decide(
      validDir: VirtualFile,
      createScriptFile: () -> ScriptCreationResult<PsiFile>,
    ): ScriptCreationResult<T>
  }

  /**
   * Finds the valid entry of [baseDir] and calls [decision] with it, all in one background write action. Nothing can change
   * the directory between a check in [decision] and the creation of the script.
   *
   * Then opens the script in the editor and waits for it. The write action is over at that time, so the script can be gone already.
   *
   * @return the script or the error from [decision], or an error for the user if the directory no longer exists
   */
  @CheckReturnValue
  internal suspend fun <T : PsiFile?> makeWelcomeScript(
    project: Project,
    baseDir: VirtualFile,
    decision: ScriptDecision<T>,
  ): Result<T, MessageError> {
    (val pyResult, val fusResult) = backgroundWriteAction {
      val vfs = VirtualFileManager.getInstance()
      // VFS can replace the entry of a directory that still exists on the disk, and the old entry stays invalid (PY-95245).
      val validDir = if (baseDir.isValid) baseDir
      else vfs.refreshAndFindFileByUrl(baseDir.url)

      return@backgroundWriteAction if (validDir == null) {
        val err = PyCharmCommunityCustomizationBundle.message("welcome.script.error.no.dir")
        ScriptCreationResult(Result.localizedError(PyCharmCommunityCustomizationBundle.message("welcome.script.error", err)),
                             ScriptResult.VFS_DIR_IS_GONE)
      }
      else {
        fun createScriptFile(): ScriptCreationResult<PsiFile> {
          // `createChildData` does not fail if the file exists. Refresh, because VFS may not know a file that a tool has just created.
          val currentFile = vfs.refreshAndFindFileByUrl("${validDir.url}/$SCRIPT_NAME")
          return if (currentFile != null) {
            ScriptCreationResult(Result.success(findPsiFile(project, currentFile)), ScriptResult.FILE_ALREADY_EXISTS)
          }
          else {
            try {
              val file = validDir.createChildData(this, SCRIPT_NAME)
              val script = generateScript(findPsiFile(project, file))
              file.writeText(script.text)
              XDebuggerUtil.getInstance().toggleLineBreakpoint(project, file, script.breakpointLine)
              ScriptCreationResult(Result.success(findPsiFile(project, file)), ScriptResult.CREATED)
            }
            catch (e: IOException) {
              ScriptCreationResult(Result.localizedError(PyCharmCommunityCustomizationBundle.message("welcome.script.error",
                                                                                                     e.toString())),
                                   ScriptResult.FAILED_TO_CREATE)
            }
          }
        }
        decision.decide(validDir) {
          createScriptFile()
        }
      }
    }
    pyResult.onSuccess { psiFile ->
      if (psiFile != null) {
        FileEditorManager.getInstanceAsync(project).openFile(psiFile.virtualFile, FileEditorOpenRequest.withFocus(true))
      }
    }
    PyWelcomeCollector.logWelcomeScript(project, fusResult)
    return pyResult
  }

  /**
   * Creates the welcome script in [baseDir] if the directory has no user files and [PyWelcomeSettings] allows it. Then schedules
   * a run configuration for the script. Expands the project tree also when there is no script. An error goes only to the log.
   *
   * @param interpreterHome the environment root of the interpreter of the project. If it is inside [baseDir], it is not a user file.
   */
  suspend fun makeWelcomeScriptForOpenedDir(project: Project, baseDir: VirtualFile, interpreterHome: VirtualFile?) {
    // The user only opened a directory and did not ask for a script, so do not show the error.
    makeWelcomeScript(project, baseDir) { baseDir, createScriptFile ->
      val result = if (isEmptyProject(baseDir, interpreterHome)) {
        if (PyWelcomeSettings.instance.createWelcomeScriptForEmptyProject) {
          createScriptFile()
        }
        else {
          ScriptCreationResult(Result.Success(null), ScriptResult.DISABLED)
        }
      }
      else {
        ScriptCreationResult(Result.Success(null), ScriptResult.DIR_NOT_EMPTY)
      }

      val script = when (val r = result.pyResult) {
        is Result.Failure -> null
        is Result.Success -> r.result
      }
      if (script != null) {
        project.service<PyWelcomeScope>().scope.launch {
          createRunConfiguration(script)
        }
      }
      expandProjectTree(project, baseDir, interpreterHome, script?.virtualFile)
      result
    }.also {
      it.onFailure { err ->
        LOG.warn("No welcome script: ${err}")
      }
    }
  }

  private fun isEmptyProject(baseDir: VirtualFile, interpreterHome: VirtualFile?): Boolean {
    return firstUserFile(baseDir, interpreterHome) == null
  }

  private fun firstUserFile(baseDir: VirtualFile, interpreterHome: VirtualFile?): VirtualFile? {
    val innerInterpreter = interpreterHome != null && VfsUtil.isAncestor(baseDir, interpreterHome, false)

    return baseDir.children.filterNot {
      ProjectCoreUtil.isProjectOrWorkspaceFile(it) || innerInterpreter && it.isDirectory && VfsUtil.isAncestor(it,
                                                                                                               interpreterHome,
                                                                                                               false) || FileElement.isFileHidden(
        it)
    }.firstOrNull()
  }

  private suspend fun createRunConfiguration(file: PsiFile) {
    val settings = readAction {
      if (!file.isValid) {
        null
      }
      else {
        RunConfigurationProducer.getInstance(PythonRunConfigurationProducer::class.java)
          .createConfigurationFromContext(ConfigurationContext(file))?.configurationSettings
      }
    }
    val project = file.project
    logWelcomeRunConfiguration(project, if (settings == null) RunConfigurationResult.NULL else RunConfigurationResult.CREATED)
    if (settings == null) return

    val runManager = RunManager.getInstanceAsync(project)
    withContext(Dispatchers.EDT) {
      runManager.addConfiguration(settings)
      runManager.selectedConfiguration = settings
    }
  }

  @CalledInAny
  private fun expandProjectTree(project: Project, baseDir: VirtualFile, interpreterHome: VirtualFile?, file: VirtualFile?) {
    expandProjectTree(project, ToolWindowManager.getInstance(project), baseDir, interpreterHome, file, ProjectViewPoint.IMMEDIATELY)
  }

  @CalledInAny
  private fun expandProjectTree(
    project: Project,
    toolWindowManager: ToolWindowManager,
    baseDir: VirtualFile,
    interpreterHome: VirtualFile?,
    file: VirtualFile?,
    point: ProjectViewPoint,
  ) {
    // the approach was taken from com.intellij.platform.PlatformProjectViewOpener

    val toolWindow = toolWindowManager.getToolWindow(ToolWindowId.PROJECT_VIEW)
    if (toolWindow == null) {
      val listener = ProjectViewListener(project, baseDir, interpreterHome, file)
      Disposer.register(PythonPluginDisposable.getInstance(project), listener)
      // collected listener will release the connection
      project.messageBus.connect(listener).subscribe(ToolWindowManagerListener.TOPIC, listener)
    }
    else {
      StartupManager.getInstance(project).runAfterOpened(DumbAwareRunnable {
        AppUIExecutor.onUiThread(ModalityState.nonModal()).expireWith(PythonPluginDisposable.getInstance(project)).submit {
          val fileToChoose = (file ?: firstUserFile(baseDir, interpreterHome)) ?: return@submit

          ProjectViewSelectInTarget.select(project, fileToChoose, ProjectViewPane.ID, null, fileToChoose, false)
            .doWhenDone { PyWelcomeCollector.logWelcomeProjectView(project, point, ProjectViewResult.EXPANDED) }
            .doWhenRejected(Runnable { PyWelcomeCollector.logWelcomeProjectView(project, point, ProjectViewResult.REJECTED) })
        }
      })
    }
  }

  /**
   * Replaces the text of [psiFile] with the welcome script.
   *
   * @throws IOException if the file cannot be written
   */
  @Throws(IOException::class)
  internal suspend fun writeText(psiFile: PsiFile) {
    val project = psiFile.project
    val file = psiFile.virtualFile
    // If the file is open in an editor, VFS reloads its document in the same write action, and a document can change only on the EDT.
    readAndEdtWriteAction {
      val script = generateScript(findPsiFile(project, file))
      writeAction { file.writeText(script.text) }
    }
  }

  /** The PSI of [file], which must be valid. */
  @RequiresBackgroundThread
  @RequiresReadLock
  private fun findPsiFile(project: Project, file: VirtualFile): PsiFile =
    PsiManager.getInstance(project).findFile(file) ?: error("No PSI for $file")

  /** The text of the welcome script for the language level of [psiFile]. */
  @RequiresReadLock
  private fun generateScript(psiFile: PsiFile): WelcomeScript {
    val languageLevel = LanguageLevel.forElement(psiFile)

    val greeting = if (languageLevel.isAtLeast(LanguageLevel.PYTHON36)) "f'Hi, {name}'" else "\"Hi, {0}\".format(name)"

    val breakpointLine = if (languageLevel.isPython2) 9 else 8
    val toggleBreakpointTip =
      PyWelcomeBundle.message("py.welcome.script.toggle.breakpoint", getShortcutText(IdeActions.ACTION_TOGGLE_LINE_BREAKPOINT))

    // search everywhere is not initialized until its first usage happens
    val searchEverywhereShortcut =
      IdeBundle.message("double.ctrl.or.shift.shortcut", if (ClientSystemInfo.isMac()) MacKeymapUtil.SHIFT else "Shift")

    val text = (if (languageLevel.isPython2) "# coding=utf-8\n" else "") + """
        # ${PyWelcomeBundle.message("py.welcome.script.header")}
        
        # ${PyWelcomeBundle.message("py.welcome.script.run.or.type", getShortcutText(IdeActions.ACTION_DEFAULT_RUNNER))}
        # ${PyWelcomeBundle.message("py.welcome.script.search.everywhere", searchEverywhereShortcut)}


        def print_hi(name):
            # ${PyWelcomeBundle.message("py.welcome.script.use.breakpoint")}
            print($greeting)  # $toggleBreakpointTip


        # ${PyWelcomeBundle.message("py.welcome.script.run")}
        if __name__ == '__main__':
            print_hi('PyCharm')

        # ${PyWelcomeBundle.message("py.welcome.script.help")}
        
      """.trimIndent()

    return WelcomeScript(text, breakpointLine)
  }

  /** The [text] of the script, and the zero-based [breakpointLine] that gets a breakpoint. */
  private class WelcomeScript(val text: String, val breakpointLine: Int)

  private class ProjectViewListener(
    private val project: Project,
    private val baseDir: VirtualFile,
    private val interpreterHome: VirtualFile?,
    private val file: VirtualFile?,
  ) : ToolWindowManagerListener, Disposable {

    private var toolWindowRegistered = false

    override fun toolWindowsRegistered(ids: List<String>, toolWindowManager: ToolWindowManager) {
      if (ToolWindowId.PROJECT_VIEW in ids) {
        toolWindowRegistered = true
        Disposer.dispose(this) // to release message bus connection
        expandProjectTree(project, toolWindowManager, baseDir, interpreterHome, file, ProjectViewPoint.FROM_LISTENER)
      }
    }

    override fun dispose() {
      if (!toolWindowRegistered) {
        PyWelcomeCollector.logWelcomeProjectView(project, ProjectViewPoint.FROM_LISTENER, ProjectViewResult.NO_TOOLWINDOW)
      }
    }
  }
}

/**
 * The environment root of the interpreter of [moduleOrProject], or of the main Python project if it has no interpreter.
 * Waits for the project structure, since the welcome flow runs at startup.
 */
private suspend fun findInterpreterHome(moduleOrProject: ModuleOrProject): VirtualFile? {
  val interpreter = moduleOrProject.findPyProject()?.getInterpreter() ?: moduleOrProject.project.findMainPythonInterpreter() ?: return null
  val home = interpreter.detectedHomePath ?: return null
  return withContext(Dispatchers.IO) { VirtualFileManager.getInstance().refreshAndFindFileByNioPath(home) }
}

@Service(Service.Level.PROJECT)
private class PyWelcomeScope(val scope: CoroutineScope)
