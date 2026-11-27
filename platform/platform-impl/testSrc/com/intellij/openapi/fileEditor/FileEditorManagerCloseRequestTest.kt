// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.codeWithMe.ClientId
import com.intellij.ide.actions.CloseAllEditorsAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.client.ClientProjectSession
import com.intellij.openapi.client.ClientProjectSessionImpl
import com.intellij.openapi.client.ClientSessionsManager
import com.intellij.openapi.client.ClientType
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.registerServiceInstance
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingConstants

/** The close requests of the host, of each guest and of the Close All action. */
@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerCloseRequestTest : FileEditorManagerTestBase() {
  @Test
  fun `an ordinary host close leaves the copies of each guest`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val first = registerGuest("first", file)
    val second = registerGuest("second", file)

    manager.closeFile(file)

    assertOpenFiles()
    assertThat(first.closes).isEmpty()
    assertThat(second.closes).isEmpty()
  }

  @Test
  fun `a vetoed host close keeps the copies of each guest`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val first = registerGuest("first", file)
    val second = registerGuest("second", file)
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean = false
    })

    assertThat(manager.closeBlocking(EditorCloseRequest.File(file, EditorClosePurpose.USER, moveFocus = true))).isFalse()

    assertOpenFiles("1.txt")
    assertThat(first.closes).isEmpty()
    assertThat(second.closes).isEmpty()
  }

  @Test
  fun `the close of all copies reaches the host and each guest`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val first = registerGuest("first", file)
    val second = registerGuest("second", file)

    manager.closeFile(file, moveFocus = false, closeAllCopies = true)

    assertOpenFiles()
    assertThat(first.closes).containsExactly(file to true)
    assertThat(second.closes).containsExactly(file to true)
  }

  @Test
  fun `a guest close of all tabs closes only the tabs of that guest`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val other = getSourceFile("2.txt")
    val first = registerGuest("first", file, other)
    val second = registerGuest("second", file)

    ClientId.withExplicitClientId(first.clientId).use {
      assertThat(manager.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.USER))).isTrue()
    }

    assertOpenFiles("1.txt")
    assertThat(first.closes).containsExactly(file to false, other to false)
    assertThat(second.closes).isEmpty()
  }

  @Test
  fun `close all closes the tabs of the main window and of a dock window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFile("1.txt")
    openInDockWindow(getSourceFile("2.txt"))

    assertThat(manager.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.PROGRAM))).isTrue()

    assertThat(manager.windows.flatMap { it.allComposites }).isEmpty()
  }

  @Test
  fun `a user close all keeps a vetoed tab of a dock window and reports the refusal`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val closable = openSourceFile("1.txt")
      val vetoed = getSourceFile("2.txt")
      openInDockWindow(vetoed)
      registerPreCloseCheck(object : VirtualFilePreCloseCheck {
        override fun canCloseFile(file: VirtualFile): Boolean = file != vetoed

        override fun filterFilesToClose(files: Collection<VirtualFile>): Collection<VirtualFile> = files.filter(::canCloseFile)
      })
      try {
        assertThat(manager.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.USER))).isFalse()

        val openFiles = manager.windows.flatMap { it.allComposites }.map { it.file }
        assertThat(openFiles).containsExactly(vetoed)
        assertThat(openFiles).doesNotContain(closable)
      }
      finally {
        manager.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.PROGRAM))
      }
    }

  @Test
  fun `close all editors checks each file of two windows once and keeps each copy of a vetoed file`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val first = openSourceFile("1.txt")
      val vetoed = openSourceFile("2.txt")
      val main = currentWindow()
      manager.createSplitter(SwingConstants.VERTICAL, main)
      val split = assertThatNotNull(manager.getNextWindow(main))
      manager.openBlocking(EditorOpenRequest(first, EditorTabActivation.SELECT, split.tabPlace()))
      manager.currentWindow = split
      assertThat(split.fileList).containsExactlyInAnyOrder(first, vetoed)
      val checks = CopyOnWriteArrayList<Set<VirtualFile>>()
      registerPreCloseCheck(object : VirtualFilePreCloseCheck {
        override fun canCloseFile(file: VirtualFile): Boolean = file != vetoed

        override fun filterFilesToClose(files: Collection<VirtualFile>): Collection<VirtualFile> {
          checks.add(files.toSet())
          return files.filter(::canCloseFile)
        }
      })

      val action = CloseAllEditorsAction()
      action.actionPerformed(TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project)))

      assertThat(checks).containsExactly(setOf(first, vetoed))
      assertThat(main.fileList).containsExactly(vetoed)
      assertThat(split.fileList).containsExactly(vetoed)
    }

  private fun openInDockWindow(file: VirtualFile) {
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, EditorTabPlace.NewWindow(singleEditor = false)))
    assertThat(manager.windows.filter { it.owner !== manager.mainSplitters }.single().fileList).containsExactly(file)
  }

  /** A guest whose client manager shows [files] and records each `closeFile` call as (file, closeAllCopies). */
  private fun registerGuest(name: String, vararg files: VirtualFile): RecordingGuest {
    val guest = RecordingGuest(ClientId("close-request-test-$name"), files.toMutableList())
    val session = ClientProjectSessionImpl(guest.clientId, ClientType.GUEST, project as ProjectImpl)
    session.registerServiceInstance(ClientFileEditorManager::class.java, guest.manager())
    val sessionDisposable = Disposer.newDisposable(disposable)
    project.service<ClientSessionsManager<ClientProjectSession>>().registerSession(sessionDisposable, session)
    return guest
  }

  private class RecordingGuest(val clientId: ClientId, private val files: MutableList<VirtualFile>) {
    val closes: MutableList<Pair<VirtualFile, Boolean>> = CopyOnWriteArrayList()

    /** Each call other than `closeFile` and `getAllFiles` gets `false`, an empty list or `null`. */
    fun manager(): ClientFileEditorManager {
      return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ClientFileEditorManager::class.java)) { proxy, method, args ->
        when (method.name) {
          "closeFile" -> {
            val file = args[0] as VirtualFile
            closes.add(file to args[1] as Boolean)
            files.remove(file)
            null
          }
          "getAllFiles" -> files.toList()
          "equals" -> proxy === args[0]
          "hashCode" -> System.identityHashCode(proxy)
          "toString" -> "RecordingGuestFileEditorManager($clientId)"
          else -> when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            List::class.java -> emptyList<Any>()
            else -> null
          }
        }
      } as ClientFileEditorManager
    }
  }
}
