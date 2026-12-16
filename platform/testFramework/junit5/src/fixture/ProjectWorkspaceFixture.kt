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
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.workspace.Workspace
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
import kotlin.io.path.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/**
 * The workspace of [projectWorkspaceFixture]: its host, its members, their file editor managers and the workspace file
 * editor manager. The host is the active project at the start.
 */
@TestOnly
class ProjectWorkspaceFixture internal constructor(
  val workspace: Workspace,
  /** The frame owner and the host of [workspace]. `Workspace.projects` does not list it. */
  val hostProject: Project,
  /** The file editor manager of [hostProject]. */
  val hostFileEditorManager: FileEditorManagerImpl,
  /** The frame guests of [hostProject], in the order of the member names. A closed member stays in this list. */
  val members: List<Project>,
  /** The file editor managers of [members], in the same order. */
  val memberFileEditorManagers: List<FileEditorManagerImpl>,
  val workspaceFileEditorManager: WorkspaceFileEditorManager,
) {
  /** Gives the file editor manager of [project]. The project must be [hostProject] or one of [members]. */
  fun fileEditorManagerOf(project: Project): FileEditorManagerImpl {
    if (project === hostProject) return hostFileEditorManager
    val index = members.indexOfFirst { it === project }
    require(index >= 0) { "The project is not of this workspace: $project" }
    return memberFileEditorManagers[index]
  }

  /** Makes [project] the active project of the frame. */
  fun activate(project: Project) {
    WindowManagerEx.getInstanceEx().setActiveProject(project)
  }

  /**
   * Closes [member], which removes it from the projects of [workspace]. First it waits for the startup activities of the
   * host and of each member, as the teardown does. A close during a startup activity can hang: the index waits on the EDT
   * for a read action, and that read action waits for a write action that needs the EDT.
   */
  suspend fun closeMember(member: Project) {
    require(members.any { it === member }) { "The project is not a member of this workspace: $member" }
    for (project in listOf(hostProject) + members) {
      if (!project.isDisposed) {
        project.awaitStartupActivities()
      }
    }
    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(member, save = false)
  }

  /** Writes a file under the base path of [project], with its parent directories, and gives its virtual file. */
  suspend fun createFile(project: Project, relativePath: String, text: String = "content of $relativePath"): VirtualFile {
    val path = Path(checkNotNull(project.basePath) { "The project has no base path: $project" }).resolve(relativePath)
    val file = withContext(Dispatchers.IO) {
      path.createParentDirectories()
      path.writeText(text)
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
    }
    return checkNotNull(file) { "Can't find $path" }
  }
}

/**
 * Opens a workspace in one frame record: a host project that owns the frame, and one member project for each of
 * [memberNames]. Each project has a real [FileEditorManagerImpl], and the [WorkspaceFileEditorManager] of the workspace
 * answers from these managers. The host is the active project at the start.
 *
 * As in a JetBrains Light workspace, `Workspace.projects` lists the open members in the order of [memberNames], and it
 * does not list the host. With no member name, the workspace has no project. A test that closes a member removes it
 * from the projects of the workspace.
 */
@TestOnly
fun projectWorkspaceFixture(vararg memberNames: String, hostName: String = "host"): TestFixture<ProjectWorkspaceFixture> {
  val hostPathFixture = workspaceHostPathFixture(hostName)
  val hostProjectFixture = projectFixture(pathFixture = hostPathFixture, openProjectTask = allowedTask(hostName), openAfterCreation = true)
  val startedHostFixture = hostProjectFixture.startedFixture()
  val hostManagerFixture = startedHostFixture.fileEditorManagerFixture()
  val memberFixtures = memberNames.map { startedHostFixture.workspaceMemberFixture(it) }
  val memberManagerFixtures = memberFixtures.map { it.fileEditorManagerFixture() }
  return testFixture {
    val hostProject = startedHostFixture.init()
    val members = memberFixtures.map { it.init() }
    val hostManager = hostManagerFixture.init()
    val memberManagers = memberManagerFixtures.map { it.init() }
    val workspace = hostProject.workspace
    check(workspace is TestWorkspace && members.all { it.workspace === workspace }) {
      "A member did not join the workspace of the host"
    }
    val workspaceManager = WorkspaceFileEditorManager.getInstance(workspace)
    val result = ProjectWorkspaceFixture(workspace, hostProject, hostManager, members, memberManagers, workspaceManager)
    result.activate(hostProject)
    val managers = memberManagers + hostManager
    // the unit-test mode does not start the close listener of a manager, see `FileEditorManagerImpl.postInit`
    val closeConnection = application.messageBus.connect()
    closeConnection.subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosing(project: Project) {
        managers.firstOrNull { it.project === project }?.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.PROJECT_CLOSED))
      }
    })
    initialized(result) {
      closeConnection.disconnect()
      withContext(Dispatchers.UiWithModelAccess) {
        edtWriteAction {
          for (manager in managers) {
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
      .registerExtension(TestWorkspaceFactory(path), LoadingOrder.FIRST, disposable)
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
