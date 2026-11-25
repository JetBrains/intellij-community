// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.messages.MessageBusConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class WorkspaceFileEditorEventForwarderTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val project: Project
    get() = projectFixture.get()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  @Test
  fun `open and close reach the workspace bus`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("forwarded.txt")
    val records = CopyOnWriteArrayList<String>()
    val connection = subscribeRecorder(project.workspace.messageBus.connect(), records)
    try {
      manager.openFile(file, true)
      waitFor { records.contains(record("fileOpened", project, file)) }
      manager.closeFile(file)
      waitFor { records.contains(record("fileClosed", project, file)) }

      assertThat(records.filter { !it.startsWith("selectionChanged") }).containsExactly(
        record("fileOpened", project, file),
        record("fileClosed", project, file),
      )
    }
    finally {
      connection.disconnect()
    }
  }

  @Test
  fun `the forwarder does not forward the selection and the pin of the project bus`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val opened = LightVirtualFile("opened.txt")
    // no tab shows this file, so a workspace event with it can come only from the forwarder
    val published = LightVirtualFile("published.txt")
    val records = CopyOnWriteArrayList<String>()
    val connection = subscribeRecorder(project.workspace.messageBus.connect(), records)
    try {
      manager.openFile(opened, true)
      waitFor { records.contains(record("fileOpened", project, opened)) }
      val projectPublisher = project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
      @Suppress("DEPRECATION")
      projectPublisher.selectionChanged(FileEditorManagerEvent(manager, null, null, null, published, null, null))
      projectPublisher.filePinStateChanged(manager, published)

      assertThat(records).noneMatch { it.endsWith(published.name) }
    }
    finally {
      connection.disconnect()
    }
  }

  @Test
  fun `the application bus gets each project event one time`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("application.txt")
    val projectRecords = CopyOnWriteArrayList<String>()
    val workspaceRecords = CopyOnWriteArrayList<String>()
    val connection = ApplicationManager.getApplication().messageBus.connect()
    connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        projectRecords.add(record("fileOpened", source.project, file))
      }
    })
    subscribeRecorder(connection, workspaceRecords)
    try {
      manager.openFile(file, true)
      waitFor { projectRecords.contains(record("fileOpened", project, file)) }

      assertThat(projectRecords.filter { it.endsWith(":${file.name}") }).containsExactly(record("fileOpened", project, file))
      assertThat(workspaceRecords).isEmpty()
    }
    finally {
      connection.disconnect()
    }
  }

  private fun subscribeRecorder(connection: MessageBusConnection, records: MutableList<String>): MessageBusConnection {
    connection.subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        records.add(record("fileOpened", source.project, file))
      }

      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        records.add(record("fileClosed", source.project, file))
      }

      override fun filePinStateChanged(source: FileEditorManager, file: VirtualFile) {
        records.add(record("filePinStateChanged", source.project, file))
      }

      override fun selectionChanged(event: FileEditorManagerEvent) {
        records.add("selectionChanged:${event.newFile?.name}")
      }
    })
    return connection
  }

  private fun record(event: String, project: Project, file: VirtualFile): String = "$event:${project.locationHash}:${file.name}"

  private suspend fun waitFor(condition: () -> Boolean) {
    withTimeout(10.seconds) {
      while (!condition()) {
        delay(10)
      }
    }
  }
}
