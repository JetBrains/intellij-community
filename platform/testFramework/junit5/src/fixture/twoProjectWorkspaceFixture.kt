// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.startup.impl.StartupManagerImpl
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.impl.WorkspaceFactory
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.common.checkEditorsReleased
import com.intellij.util.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

/**
 * Opens two projects of one workspace in one frame record, each with a real [FileEditorManagerImpl]. The
 * [WorkspaceFileEditorManager] of the workspace answers from these managers.
 */
@TestOnly
fun twoProjectWorkspaceFixture(hostName: String = "app", memberName: String = "lib"): TestFixture<TwoProjectWorkspace> {
  val hostPathFixture = workspaceHostPathFixture(hostName)
  val hostProjectFixture = projectFixture(pathFixture = hostPathFixture, openProjectTask = allowedTask(hostName), openAfterCreation = true)
  val startedHostFixture = hostProjectFixture.startedFixture()
  val memberProjectFixture = startedHostFixture.workspaceMemberFixture(memberName)
  val hostManagerFixture = startedHostFixture.fileEditorManagerFixture()
  val memberManagerFixture = memberProjectFixture.fileEditorManagerFixture()
  return testFixture {
    val hostProject = startedHostFixture.init()
    val memberProject = memberProjectFixture.init()
    val hostManager = hostManagerFixture.init()
    val memberManager = memberManagerFixture.init()
    val workspace = hostProject.workspace
    check(memberProject.workspace === workspace && workspace is TwoProjectTestWorkspace) {
      "The member did not join the workspace of the host"
    }
    val workspaceManager = WorkspaceFileEditorManager.getInstance(workspace)
    val result = TwoProjectWorkspace(workspace, hostProject, memberProject, hostManager, memberManager, workspaceManager)
    result.activate(hostProject)
    // the unit-test mode does not start the close listener of a manager, see `FileEditorManagerImpl.postInit`
    val closeConnection = application.messageBus.connect()
    closeConnection.subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosing(project: Project) {
        listOf(hostManager, memberManager).firstOrNull { it.project === project }
          ?.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.PROJECT_CLOSED))
      }
    })
    initialized(result) {
      closeConnection.disconnect()
      withContext(Dispatchers.UiWithModelAccess) {
        edtWriteAction {
          for (manager in listOf(memberManager, hostManager)) {
            if (!manager.project.isDisposed) {
              manager.closeAllFiles()
            }
          }
        }
      }
    }
  }
}

/** A temporary directory of the host, and the workspace factory for the projects under it. */
private fun workspaceHostPathFixture(name: String): TestFixture<Path> {
  val pathFixture = tempPathFixture(subdirName = name)
  return testFixture {
    val path = pathFixture.init()
    val disposable = Disposer.newDisposable()
    // the name is private in `ProjectWorkspaceManagerImpl`
    ExtensionPointName<WorkspaceFactory>("com.intellij.workspaceFactory").point
      .registerExtension(TwoProjectTestWorkspaceFactory(path), LoadingOrder.FIRST, disposable)
    initialized(path) {
      Disposer.dispose(disposable)
    }
  }
}

private fun allowedTask(name: String): OpenProjectTask {
  return OpenProjectTask {
    projectName = name
    beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
  }
}

/** Gives the project. When the test ends, it waits for the startup activities of a project that is not disposed. */
private fun TestFixture<Project>.startedFixture(): TestFixture<Project> = testFixture {
  val project = this@startedFixture.init()
  initialized(project) {
    if (!project.isDisposed) {
      project.awaitStartupActivities()
    }
  }
}

/**
 * Opens a project as a frame guest of this project, so that it joins the workspace of this project.
 * Publishes the [WorkspaceMembersListener] events of the join and of the leave, as a real workspace does.
 */
private fun TestFixture<Project>.workspaceMemberFixture(name: String): TestFixture<Project> {
  val pathFixture = tempPathFixture(subdirName = name)
  return testFixture {
    val host = this@workspaceMemberFixture.init()
    val path = pathFixture.init()
    val task = OpenProjectTask {
      projectName = name
      isNewProject = true
      implOptions = OpenProjectImplOptions(frameOwner = host)
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    }.prepareForTests(asNewProject = true)
    val member = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, task)) { "No member project opened at $path" }
    val workspace = host.workspace
    workspace.messageBus.syncPublisher(WorkspaceMembersListener.TOPIC).memberAdded(member)
    initialized(member) {
      if (!workspace.isDisposed) {
        workspace.messageBus.syncPublisher(WorkspaceMembersListener.TOPIC).memberRemoved(member)
      }
      if (!member.isDisposed) {
        member.awaitStartupActivities()
        ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(member, save = false)
        application.checkEditorsReleased(member)
      }
    }
  }
}

/** Waits until the startup activities of this project end, also the activities that the unit-test mode does not join. */
private suspend fun Project.awaitStartupActivities() {
  val startupManager = StartupManager.getInstance(this) as StartupManagerImpl
  startupManager.allActivitiesPassedFuture.join()
  startupManager.getRunningProjectActivities().values.joinAll()
}
