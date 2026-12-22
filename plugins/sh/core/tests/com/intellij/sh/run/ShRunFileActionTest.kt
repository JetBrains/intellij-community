// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/shell-file-run-configuration-association.spec.md
// @spec plugins/sh/spec/shebang-file-run-configuration-association.spec.md
// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.ide.TrustedFilesService
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.platform.productMode.ProductMode
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.sh.ShFileType
import com.intellij.sh.psi.ShFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.concurrent.ConcurrentLinkedQueue

@TestApplication
internal class ShRunFileActionTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val scriptFixture = sourceRootFixture.psiFileFixture("action.sh", "echo test")
    private val shebangFixture = sourceRootFixture.psiFileFixture("tool.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val emptyShebangFixture = sourceRootFixture.psiFileFixture("empty-shebang.txt", "#!\n")
    private val untrustedShebangFixture = sourceRootFixture.psiFileFixture("untrusted.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val claimedShebangFixture = sourceRootFixture.psiFileFixture("claimed.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val batchFixture = sourceRootFixture.psiFileFixture("action.bat", "@echo off\r\necho test\r\n")
  }

  @TestDisposable
  lateinit var disposable: Disposable

  private val runner = FakeRunner()

  @Test
  fun `the file runs through the run configuration`(): Unit = timeoutRunBlocking {
    val starter = installStarter(fits = true)

    perform()
    starter.job.await().join()

    assertThat(starter.files).containsExactly(scriptFixture.get())
    assertThat(runner.titles).isEmpty()
  }

  @Test
  fun `in JetBrains Focus, the file runs through the run configuration`(): Unit = timeoutRunBlocking {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)
    val starter = installStarter(fits = true)

    perform()
    starter.job.await().join()

    assertThat(starter.files).containsExactly(scriptFixture.get())
    assertThat(runner.titles).isEmpty()
  }

  @Test
  fun `a file without a run configuration runs directly`(): Unit = timeoutRunBlocking {
    val starter = installStarter(fits = false)

    perform()
    runner.ran.await()

    assertThat(starter.files).containsExactly(scriptFixture.get())
    assertThat(runner.titles).containsExactly("action.sh")
    assertThat(runner.processes).isEmpty()
  }

  @Test
  fun `the terminal runs a file of another language with a shebang directly when the starter supplies no configuration`(): Unit = timeoutRunBlocking {
    val file = shebangFixture.get()
    val starter = installStarter(fits = false)
    val path = readAction {
      assertThat(file).isNotInstanceOf(ShFile::class.java)
      file.virtualFile.toNioPath()
    }.asEelPath()

    perform(file)

    val (command, workingDirectory) = runner.ran.await()
    assertThat(starter.files).containsExactly(file)
    assertThat(command).isEqualTo(ShTerminalCommandBuilder.quotePath(path.toString(), path.descriptor.osFamily))
    assertThat(workingDirectory).isEqualTo(path.parent.toString())
    assertThat(runner.titles).containsExactly("tool.py")
    assertThat(runner.processes).isEmpty()
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a Windows batch file runs through the run configuration`(): Unit = timeoutRunBlocking {
    val starter = installStarter(fits = true)
    val file = batchFixture.get()

    perform(file)
    starter.job.await().join()

    assertThat(starter.files).containsExactly(file)
    assertThat(runner.titles).isEmpty()
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on the backend of remote development, the gutter actions of a Windows batch file are available`(): Unit = timeoutRunBlocking {
    setProductMode(ProductMode.BACKEND, disposable)
    installStarter(fits = true)
    val context = dataContext(batchFixture.get())

    assertThat(isEnabledAndVisible(ShRunFileAction(), context)).isTrue()
    assertThat(isEnabledAndVisible(ShModifyRunConfigurationAction(), context)).isTrue()
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  @OptIn(EelDelicateApi::class)
  @Suppress("VisibleToClassesUsage")
  fun `in a project with a Linux environment, Run and Modify are hidden for a batch file and stay for a shell file`(): Unit = timeoutRunBlocking {
    installStarter(fits = true)
    val project = projectFixture.get()
    project.setEelDescriptor(LINUX)
    try {
      val batch = dataContext(batchFixture.get())
      val shell = dataContext(scriptFixture.get())

      assertThat(isEnabledAndVisible(ShRunFileAction(), batch)).isFalse()
      assertThat(isEnabledAndVisible(ShModifyRunConfigurationAction(), batch)).isFalse()
      assertThat(isEnabledAndVisible(ShRunFileAction(), shell)).isTrue()
      assertThat(isEnabledAndVisible(ShModifyRunConfigurationAction(), shell)).isTrue()
    }
    finally {
      project.setEelDescriptor(LocalEelDescriptor)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a Windows batch file without a run configuration runs as a cmd process`(): Unit = timeoutRunBlocking {
    val starter = installStarter(fits = false)
    val file = batchFixture.get()

    perform(file)
    val process = runner.startedProcess.await()

    assertThat(starter.files).containsExactly(file)
    assertThat(runner.titles).isEmpty()
    assertThat(process.executable).isEqualTo(cmdInterpreter())
    assertThat(process.arguments).containsExactly(CMD_OPTIONS, "call", file.virtualFile.toNioPath().toString())
    assertThat(process.environment).isEmpty()
    assertThat(process.workingDirectory).isEqualTo(file.virtualFile.toNioPath().parent.toString())
    assertThat(process.title).isEqualTo("action.bat")
  }

  /**
   * A batch file on a network share keeps Run and Modify Run Configuration, so the user can choose a working directory on a drive.
   * Without a run configuration, the working directory is the UNC directory of the file. cmd does not support it, so no process starts.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a batch file on a network share keeps Run and Modify, and without a run configuration starts no process`(): Unit =
    timeoutRunBlocking {
      val uncFile = withContext(Dispatchers.IO) { localhostUncFile(batchFixture.get().virtualFile, disposable) }
      val file = readAction { PsiManager.getInstance(projectFixture.get()).findFile(uncFile)!! }
      installStarter(fits = true)
      assertThat(isEnabledAndVisible(ShRunFileAction(), dataContext(file))).isTrue()
      assertThat(isEnabledAndVisible(ShModifyRunConfigurationAction(), dataContext(file))).isTrue()

      val starter = installStarter(fits = false)
      perform(file)
      starter.job.await().join()

      assertThat(starter.files).containsExactly(file)
      assertThat(runner.processes).isEmpty()
      assertThat(runner.titles).isEmpty()
    }

  @Test
  fun `a shell file without a shebang and without a run configuration runs by the default shell`(): Unit = timeoutRunBlocking {
    installStarter(fits = false)
    projectFixture.get().registerOrReplaceServiceInstance(ShDefaultShellPathProvider::class.java, FakeDefaultShellPathProvider(), disposable)

    perform()

    val (command, _) = runner.ran.await()
    val shell = ShTerminalCommandBuilder.quotePath(FAKE_DEFAULT_SHELL, LocalEelDescriptor.osFamily)
    assertThat(command).startsWith("$shell ")
  }

  @Test
  fun `the Run item of the gutter popup shows the name of the file`(): Unit = timeoutRunBlocking {
    installStarter(fits = true)
    val action = ActionManager.getInstance().getAction(ShRunFileAction.ID)
    val event = AnActionEvent.createEvent(action, dataContext(), null, ActionPlaces.EDITOR_GUTTER_POPUP, ActionUiKind.POPUP, null)

    readAction { action.update(event) }

    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    assertThat(event.presentation.text).isEqualTo("Run 'action.sh'")
    assertThat(event.presentation.textWithMnemonic).isEqualTo("Run 'action.sh'")
    // The Run item of the Java gutter popup takes its icon from the Run executor.
    val executor = DefaultRunExecutor.getRunExecutorInstance()
    assertThat(event.presentation.icon).isSameAs(executor.icon)
  }

  @Test
  fun `Modify Run Configuration opens the run configuration of the file`(): Unit = timeoutRunBlocking {
    val starter = installStarter(fits = true)
    val action = ShModifyRunConfigurationAction()
    val event = TestActionEvent.createTestEvent(action, dataContext())

    readAction { action.update(event) }
    assertThat(event.presentation.isEnabledAndVisible).isTrue()
    withContext(Dispatchers.EDT) {
      action.actionPerformed(event)
    }
    starter.job.await().join()

    assertThat(starter.editedFiles).containsExactly(scriptFixture.get())
    assertThat(starter.files).isEmpty()
    assertThat(runner.titles).isEmpty()
  }

  @Test
  fun `Modify Run Configuration is hidden when the file has no applicable configuration`(): Unit = timeoutRunBlocking {
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, runner, disposable)
    val modifyAction = ShModifyRunConfigurationAction()

    val context = dataContext(emptyShebangFixture.get())
    assertThat(isEnabledAndVisible(ShRunFileAction(), context)).isTrue()
    assertThat(isEnabledAndVisible(modifyAction, context)).isFalse()

    assertThat(isEnabledAndVisible(modifyAction, dataContext())).isTrue()
  }

  @Test
  fun `a file in memory gets no gutter icon, no gutter actions, and no configuration`(): Unit = timeoutRunBlocking {
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, runner, disposable)
    val project = projectFixture.get()
    val starter = project.service<ShRunConfigurationStarter>()
    val memoryFiles = buildList {
      add(LightVirtualFile("memory.sh", ShFileType.INSTANCE, "echo test"))
      add(LightVirtualFile("memory.txt", "#!/usr/bin/env python3\n"))
      if (OS.WINDOWS.isCurrentOs) add(LightVirtualFile("memory.bat", "@echo off\r\necho test\r\n"))
    }

    // The same file on disk has the gutter icon and Run, so the file in memory is the only cause below.
    val fileOnDisk = scriptFixture.get()
    assertThat(readAction { ShRunLineMarkerContributor().getInfo(fileOnDisk.findElementAt(0)!!) }).isNotNull()
    assertThat(isEnabledAndVisible(ShRunFileAction(), dataContext(fileOnDisk))).isTrue()

    for (virtualFile in memoryFiles) {
      val file = readAction { requireNotNull(PsiManager.getInstance(project).findFile(virtualFile)) }
      val context = dataContext(file)
      assertThat(readAction { ShRunLineMarkerContributor().getInfo(file.findElementAt(0)!!) }).describedAs(virtualFile.name).isNull()
      assertThat(isEnabledAndVisible(ShRunFileAction(), context)).describedAs(virtualFile.name).isFalse()
      assertThat(isEnabledAndVisible(ShModifyRunConfigurationAction(), context)).describedAs(virtualFile.name).isFalse()
      assertThat(starter.start(file)).describedAs(virtualFile.name).isFalse()
    }

    assertThat(RunManager.getInstanceAsync(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
  }

  @Test
  fun `the gutter actions are hidden for an untrusted file of another language`(): Unit = timeoutRunBlocking {
    installStarter(fits = true)
    val file = untrustedShebangFixture.get()
    val context = dataContext(file)
    val runAction = ShRunFileAction()
    val modifyAction = ShModifyRunConfigurationAction()
    assertThat(isEnabledAndVisible(runAction, context)).isTrue()
    assertThat(isEnabledAndVisible(modifyAction, context)).isTrue()

    val virtualFile = file.virtualFile!!
    val application = ApplicationManager.getApplication()
    val trustService = application.service<TrustedFilesService>()
    application.registerOrReplaceServiceInstance(TrustedFilesService::class.java, object : TrustedFilesService by trustService {
      override fun isTrusted(file: VirtualFile, project: Project): Boolean =
        file != virtualFile && trustService.isTrusted(file, project)
    }, disposable)

    assertThat(isEnabledAndVisible(runAction, context)).isFalse()
    assertThat(isEnabledAndVisible(modifyAction, context)).isFalse()
  }

  /** A language plugin, such as Python, claims its files through [ShRunnerAdditionalCondition]. */
  @Test
  fun `the gutter actions are hidden for a file of another language that a language plugin claims`(): Unit = timeoutRunBlocking {
    installStarter(fits = true)
    val file = claimedShebangFixture.get()
    val context = dataContext(file)
    val runAction = ShRunFileAction()
    val modifyAction = ShModifyRunConfigurationAction()
    assertThat(isEnabledAndVisible(runAction, context)).isTrue()
    assertThat(isEnabledAndVisible(modifyAction, context)).isTrue()
    assertThat(readAction { ShRunLineMarkerContributor().getInfo(file.findElementAt(0)!!) }).isNotNull()

    ShRunnerAdditionalCondition.EP.point.registerExtension(object : ShRunnerAdditionalCondition {
      override fun isRunningProhibitedForElement(element: PsiElement): Boolean = element.containingFile == file
      override fun isRunningProhibitedForFile(file: PsiFile): Boolean = file == claimedShebangFixture.get()
    }, disposable)

    assertThat(isEnabledAndVisible(runAction, context)).isFalse()
    assertThat(isEnabledAndVisible(modifyAction, context)).isFalse()
    assertThat(readAction { ShRunLineMarkerContributor().getInfo(file.findElementAt(0)!!) }).isNull()
  }

  private suspend fun isEnabledAndVisible(action: AnAction, context: DataContext): Boolean {
    val event = TestActionEvent.createTestEvent(action, context)
    readAction { action.update(event) }
    return event.presentation.isEnabledAndVisible
  }

  private fun installStarter(fits: Boolean): FakeStarter {
    val starter = FakeStarter(fits)
    projectFixture.get().registerOrReplaceServiceInstance(ShRunConfigurationStarter::class.java, starter, disposable)
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, runner, disposable)
    return starter
  }

  private fun dataContext(file: PsiFile = scriptFixture.get()): DataContext {
    val project = projectFixture.get()
    return DataContext { dataId ->
      when (dataId) {
        CommonDataKeys.PROJECT.name -> project
        CommonDataKeys.PSI_FILE.name -> file
        else -> null
      }
    }
  }

  private suspend fun perform(file: PsiFile = scriptFixture.get()) {
    val action = ShRunFileAction()
    val dataContext = dataContext(file)
    withContext(Dispatchers.EDT) {
      action.actionPerformed(TestActionEvent.createTestEvent(action, dataContext))
    }
  }
}

private class FakeStarter(private val fits: Boolean) : ShRunConfigurationStarter {
  val files = ConcurrentLinkedQueue<PsiFile>()
  val editedFiles = ConcurrentLinkedQueue<PsiFile>()

  /** The coroutine of the action. It ends after the action gets the answer of [start] or [edit]. */
  val job = CompletableDeferred<Job>()

  override fun canConfigure(file: PsiFile): Boolean = fits

  override suspend fun start(file: PsiFile): Boolean {
    files.add(file)
    job.complete(currentCoroutineContext().job)
    return fits
  }

  override suspend fun edit(file: PsiFile): Boolean {
    editedFiles.add(file)
    job.complete(currentCoroutineContext().job)
    return fits
  }

  override suspend fun addCommand(command: String, workingDirectory: String, name: String, shell: String?, matchesName: Boolean) {
    throw UnsupportedOperationException()
  }

  override suspend fun editCommand(command: String, workingDirectory: String, name: String, shell: String?) {
    throw UnsupportedOperationException()
  }
}

private class StartedProcess(
  val executable: String,
  val arguments: List<String>,
  val environment: Map<String, String>,
  val workingDirectory: String,
  val title: String,
)

private class FakeRunner : ShRunner {
  val titles = ConcurrentLinkedQueue<String>()
  val ran = CompletableDeferred<Pair<String, String>>()
  val processes = ConcurrentLinkedQueue<StartedProcess>()
  val startedProcess = CompletableDeferred<StartedProcess>()

  override fun run(project: Project, command: String, workingDirectory: String, title: String, activateToolWindow: Boolean) {
    titles.add(title)
    ran.complete(command to workingDirectory)
  }

  override fun runProcess(
    project: Project,
    executable: String,
    arguments: List<String>,
    environment: Map<String, String>,
    workingDirectory: String,
    title: String,
    activateToolWindow: Boolean,
  ): Boolean {
    val process = StartedProcess(executable, arguments, environment, workingDirectory, title)
    processes.add(process)
    startedProcess.complete(process)
    return true
  }

  override fun isAvailable(project: Project): Boolean = true
}

/** A fake Linux environment, such as the environment of a WSL project. */
private val LINUX = object : EelDescriptor {
  override val name: String = "linux"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}
