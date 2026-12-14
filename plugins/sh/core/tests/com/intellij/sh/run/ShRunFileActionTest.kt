// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.platform.productMode.ProductMode
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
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
import java.util.concurrent.ConcurrentLinkedQueue

@TestApplication
internal class ShRunFileActionTest {
  companion object {
    private val projectFixture = projectFixture()
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val scriptFixture = sourceRootFixture.psiFileFixture("action.sh", "echo test")
    private val emptyShebangFixture = sourceRootFixture.psiFileFixture("empty-shebang.txt", "#!\n")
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
  fun `in JetBrains Light, the file runs through the run configuration`(): Unit = timeoutRunBlocking {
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
    val memoryFile = readAction {
      requireNotNull(PsiManager.getInstance(projectFixture.get()).findFile(LightVirtualFile("memory.txt", "#!/usr/bin/env python3\n")))
    }
    val runAction = ShRunFileAction()
    val modifyAction = ShModifyRunConfigurationAction()

    for (file in listOf(emptyShebangFixture.get(), memoryFile)) {
      val context = dataContext(file)
      val runEvent = TestActionEvent.createTestEvent(runAction, context)
      val modifyEvent = TestActionEvent.createTestEvent(modifyAction, context)
      readAction {
        runAction.update(runEvent)
        modifyAction.update(modifyEvent)
      }
      assertThat(runEvent.presentation.isEnabledAndVisible).isTrue()
      assertThat(modifyEvent.presentation.isEnabledAndVisible).isFalse()
    }

    val modifyEvent = TestActionEvent.createTestEvent(modifyAction, dataContext())
    readAction { modifyAction.update(modifyEvent) }
    assertThat(modifyEvent.presentation.isEnabledAndVisible).isTrue()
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

  private suspend fun perform() {
    val action = ShRunFileAction()
    val dataContext = dataContext()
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

  override suspend fun addCommand(command: String, workingDirectory: String, name: String, shell: String?) {
    throw UnsupportedOperationException()
  }

  override suspend fun editCommand(command: String, workingDirectory: String, name: String, shell: String?) {
    throw UnsupportedOperationException()
  }
}

private class FakeRunner : ShRunner {
  val titles = ConcurrentLinkedQueue<String>()
  val ran = CompletableDeferred<Unit>()

  override fun run(project: Project, command: String, workingDirectory: String, title: String, activateToolWindow: Boolean) {
    titles.add(title)
    ran.complete(Unit)
  }

  override fun isAvailable(project: Project): Boolean = true
}
