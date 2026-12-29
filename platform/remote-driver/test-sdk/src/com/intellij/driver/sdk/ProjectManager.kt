package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.client.utility
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.jdk.RemotePath
import com.intellij.driver.sdk.jdk.remotePath
import com.intellij.driver.sdk.ui.components.common.isWelcomeProject

@Remote("com.intellij.openapi.project.ProjectManager")
interface ProjectManager {
  fun getOpenProjects(): Array<Project>
  fun getDefaultProject(): Project
}

/**
 * Beware when adding bindings here: `TrustedProjects` has THREE one-argument `isProjectTrusted` overloads
 * (`Project`, `Path`, `LocatedProject` — `platform-impl` `TrustedProjects.kt:17,28,50`). All three pass the invoker's
 * arity filter, only `Invoker.areTypesCompatible` (`Invoker.java:469`) tells them apart, and when no argument type is
 * compatible the invoker falls back to reflection order (`Invoker.java:452`) — that is, to an arbitrary overload. Every
 * argument must therefore be a proxy of the exact declared type. See AT-5090.
 */
@Remote("com.intellij.ide.trustedProjects.TrustedProjects")
interface TrustedProjects {
  fun isProjectTrusted(project: Project): Boolean
  fun isProjectTrusted(path: RemotePath): Boolean
}

fun Driver.getOpenProjects(rdTarget: RdTarget = RdTarget.DEFAULT): List<Project> {
  return service<ProjectManager>(rdTarget).getOpenProjects().toList()
}

fun Driver.getDefaultProject(): Project {
  return service<ProjectManager>().getDefaultProject()
}

/**
 * The project of the test, see [singleProjectOrNull].
 *
 * @throws IllegalStateException when no project fits. The message names the open projects.
 */
fun Driver.singleProject(rdTarget: RdTarget = RdTarget.DEFAULT): Project {
  return singleProjectOrNull(rdTarget) ?: throw IllegalStateException(noSingleProjectMessage(rdTarget))
}

/**
 * The project of the non-modal Welcome screen.
 *
 * To wait until it is open and idle, call `waitForIndicators(::welcomeProject, timeout)`.
 * DataGrip has no such project: it starts with a usual project.
 *
 * @throws IllegalStateException when the Welcome screen project is not open. The message names the open projects.
 */
fun Driver.welcomeProject(): Project {
  val openProjects = getOpenProjects()
  return openProjects.firstOrNull { isWelcomeProject(it) }
         ?: throw IllegalStateException("The Welcome screen project is not opened. The open projects: ${openProjects.map { it.getName() }}")
}

/**
 * The project of the test: the project of [singleOpenProjectOrNull], else the LightEdit project, else `null`.
 */
internal fun Driver.singleProjectOrNull(rdTarget: RdTarget = RdTarget.DEFAULT): Project? {
  return singleOpenProjectOrNull(rdTarget) ?: service<LightEditService>().getProject()
}

/**
 * The only open project, else the frame guest of two open projects, else `null`.
 *
 * A workspace of JetBrains Focus with one folder opens two projects: the host owns the frame, and the folder is its frame guest.
 * The folder holds the files of the test, so the guest is the project of the test.
 */
internal fun Driver.singleOpenProjectOrNull(rdTarget: RdTarget): Project? {
  val openProjects = getOpenProjects(rdTarget)
  return openProjects.singleOrNull() ?: singleFrameGuest(openProjects, rdTarget)
}

/**
 * The frame guest of two open projects, else `null`. The other project is then the owner of the frame of the guest.
 * Two open projects cannot both be frame guests, because the owner of a frame guest stays open.
 */
private fun Driver.singleFrameGuest(openProjects: List<Project>, rdTarget: RdTarget): Project? {
  if (openProjects.size != 2) return null
  val frameGuests = utility<IdeFrameGuests>(rdTarget)
  return openProjects.firstOrNull { frameGuests.isFrameGuest(it) }
}

/**
 * The message for a failed search of the project of the test. It names each open project with its path and tells which of them
 * are frame guests.
 */
internal fun Driver.noSingleProjectMessage(rdTarget: RdTarget): String {
  val openProjects = getOpenProjects(rdTarget)
  if (openProjects.isEmpty()) return "No projects are opened"
  val frameGuests = utility<IdeFrameGuests>(rdTarget)
  return openProjects.joinToString(prefix = "Cannot select the project of the test among ${openProjects.size} open projects: ") {
    val frameGuest = if (frameGuests.isFrameGuest(it)) ", frame guest" else ""
    "${it.getName()} (${it.getBasePath()}$frameGuest)"
  }
}

@Remote("com.intellij.openapi.wm.impl.IdeFrameGuests")
private interface IdeFrameGuests {
  fun isFrameGuest(project: Project): Boolean
}

fun Driver.isProjectOpened(project: Project? = null): Boolean {
  val projectToCheck = project ?: singleProjectOrNull()
  if (projectToCheck?.isInitialized() == true) {
    val ideFrame = getIdeFrame(projectToCheck)
    return ideFrame?.getComponent()?.isShowing() == true
  }
  return false
}

fun Driver.isProjectTrusted(project: Project = singleProject()): Boolean {
  return utility(TrustedProjects::class).isProjectTrusted(project)
}

/**
 * Reads the platform trust verdict for a workspace *path*, open or not.
 *
 * [isProjectTrusted] takes an open `Project`, so it cannot answer for a path that never opened one. This asks the same
 * production authority the trust gate itself reads after its dialog, so the answer here is exactly the value the
 * platform acted on, not a parallel reimplementation of the trust store.
 */
fun Driver.isPathTrusted(path: String): Boolean {
  return utility(TrustedProjects::class).isProjectTrusted(remotePath(path))
}