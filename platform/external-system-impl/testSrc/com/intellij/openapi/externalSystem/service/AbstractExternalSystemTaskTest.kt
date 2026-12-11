// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service

import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskState
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.internal.AbstractExternalSystemTask
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.externalSystem.service.remote.ExternalSystemProgressNotificationManagerImpl
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.platform.testFramework.assertion.listenerAssertion.ListenerAssertion
import com.intellij.testFramework.RunAll.Companion.runAll
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

@TestApplication
class AbstractExternalSystemTaskTest {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myProject: Project get() = projectFixture.get()

  @TestDisposable
  lateinit var testDisposable: Disposable

  @AfterEach
  fun tearDown() {
    runAll(
      { ExternalSystemProgressNotificationManagerImpl.assertListenersReleased() },
      { ExternalSystemProgressNotificationManagerImpl.cleanupListeners() }
    )
  }

  @Test
  fun `test execute success`() {
    val task = createExternalSystemTask(
      doExecute = {}
    )

    val listenerAssertion = ListenerAssertion()
    whenExternalSystemTaskEnded { id ->
      listenerAssertion.trace {
        checkExternalSystemTaskState(id, ExternalSystemTaskState.FINISHED)
      }
    }

    task.execute()

    listenerAssertion.assertListenerState(1) {
      "The ExternalSystemTaskNotificationListener#onEnd should be called after any execution."
    }
    listenerAssertion.assertListenerFailures()
  }

  @Test
  fun `test execute cancel`() {
    val task = createExternalSystemTask(
      doExecute = { throw ProcessCanceledException() }
    )

    val listenerAssertion = ListenerAssertion()
    whenExternalSystemTaskEnded { id ->
      listenerAssertion.trace {
        checkExternalSystemTaskState(id, ExternalSystemTaskState.CANCELED)
      }
    }

    task.execute()

    listenerAssertion.assertListenerState(1) {
      "The ExternalSystemTaskNotificationListener#onEnd should be called after any execution."
    }
    listenerAssertion.assertListenerFailures()
  }

  @Test
  fun `test execute failure`() {
    val task = createExternalSystemTask(
      doExecute = { throw Exception() }
    )

    val listenerAssertion = ListenerAssertion()
    whenExternalSystemTaskEnded { id ->
      listenerAssertion.trace {
        checkExternalSystemTaskState(id, ExternalSystemTaskState.FAILED)
      }
    }

    task.execute()

    listenerAssertion.assertListenerState(1) {
      "The ExternalSystemTaskNotificationListener#onEnd should be called after any execution."
    }
    listenerAssertion.assertListenerFailures()
  }

  @Test
  fun `test cancel success`() {
    val task = createExternalSystemTask(
      doExecute = { cancel() },
      doCancel = { true }
    )

    val listenerAssertion = ListenerAssertion()
    whenExternalSystemTaskCancelled { id ->
      listenerAssertion.trace {
        checkExternalSystemTaskState(id, ExternalSystemTaskState.CANCELED)
      }
    }

    task.execute()

    listenerAssertion.assertListenerState(1) {
      "The ExternalSystemTaskNotificationListener#onCancel should be called after cancelled execution."
    }
    listenerAssertion.assertListenerFailures()
  }

  @Test
  fun `test cancel failure`() {
    val task = createExternalSystemTask(
      doExecute = { cancel() },
      doCancel = { throw Exception() }
    )

    val listenerAssertion = ListenerAssertion()
    whenExternalSystemTaskCancelled { id ->
      listenerAssertion.trace {
        checkExternalSystemTaskState(id, ExternalSystemTaskState.CANCELLATION_FAILED)
      }
    }

    task.execute()

    listenerAssertion.assertListenerState(1) {
      "The ExternalSystemTaskNotificationListener#onCancel should be called after cancelled execution."
    }
    listenerAssertion.assertListenerFailures()
  }

  private fun checkExternalSystemTaskState(id: ExternalSystemTaskId, expectedState: ExternalSystemTaskState) {
    val processingManager = ExternalSystemProcessingManager.getInstance()
    val task = processingManager.findTask(id)
    Assertions.assertNotNull(task) {
      "Cannot find executing task for id: $id"
    }
    val actualState = task!!.state
    Assertions.assertEquals(expectedState, actualState) {
      "The state should be $expectedState, but was $actualState"
    }
  }

  private fun createExternalSystemTask(
    doExecute: AbstractExternalSystemTask.() -> Unit,
    doCancel: AbstractExternalSystemTask.() -> Boolean = { throw UnsupportedOperationException() },
  ): AbstractExternalSystemTask {
    val systemId = ProjectSystemId.IDE
    val taskType = ExternalSystemTaskType.EXECUTE_TASK
    val projectPath = myProject.basePath!!
    return object : AbstractExternalSystemTask(systemId, taskType, myProject, projectPath) {
      override fun doExecute() = doExecute(this)
      override fun doCancel(): Boolean = doCancel(this)
    }
  }

  private fun whenExternalSystemTaskEnded(action: (ExternalSystemTaskId) -> Unit) {
    addNotificationListener(object : ExternalSystemTaskNotificationListener {
      override fun onEnd(projectPath: String, id: ExternalSystemTaskId) {
        action(id)
      }
    })
  }

  private fun whenExternalSystemTaskCancelled(action: (ExternalSystemTaskId) -> Unit) {
    addNotificationListener(object : ExternalSystemTaskNotificationListener {
      override fun onCancel(projectPath: String, id: ExternalSystemTaskId) {
        action(id)
      }
    })
  }

  private fun addNotificationListener(listener: ExternalSystemTaskNotificationListener) {
    ExternalSystemTaskNotificationListener.EP_NAME.point.registerExtension(listener, testDisposable)
  }
}
