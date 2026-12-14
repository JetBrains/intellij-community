// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.productMode.ProductMode
import com.intellij.psi.PsiFile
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

  private fun installStarter(fits: Boolean): FakeStarter {
    val starter = FakeStarter(fits)
    projectFixture.get().registerOrReplaceServiceInstance(ShRunConfigurationStarter::class.java, starter, disposable)
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, runner, disposable)
    return starter
  }

  private suspend fun perform() {
    val project = projectFixture.get()
    val file = scriptFixture.get()
    val dataContext = DataContext { dataId ->
      when (dataId) {
        CommonDataKeys.PROJECT.name -> project
        CommonDataKeys.PSI_FILE.name -> file
        else -> null
      }
    }
    val action = ShRunFileAction()
    withContext(Dispatchers.EDT) {
      action.actionPerformed(TestActionEvent.createTestEvent(action, dataContext))
    }
  }
}

private class FakeStarter(private val fits: Boolean) : ShRunConfigurationStarter {
  val files = ConcurrentLinkedQueue<PsiFile>()

  /** The coroutine of the action. It ends after the action gets the answer of [start]. */
  val job = CompletableDeferred<Job>()

  override fun canConfigure(file: PsiFile): Boolean = fits

  override suspend fun start(file: PsiFile): Boolean {
    files.add(file)
    job.complete(currentCoroutineContext().job)
    return fits
  }

  override suspend fun edit(file: PsiFile): Boolean {
    throw UnsupportedOperationException()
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
