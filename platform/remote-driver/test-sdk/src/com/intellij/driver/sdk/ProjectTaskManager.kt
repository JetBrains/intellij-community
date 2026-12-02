package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.model.RdTarget
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@Remote("com.intellij.task.ProjectTaskManager", plugin = "com.intellij/intellij.platform.execution", rdTarget = RdTarget.BACKEND)
interface ProjectTaskManager {
  fun buildAllModules(): ProjectTaskPromise
  fun rebuildAllModules(): ProjectTaskPromise
  fun compile(files: Array<VirtualFile>): ProjectTaskPromise
}

@Remote("org.jetbrains.concurrency.Promise")
interface ProjectTaskPromise {
  fun blockingGet(timeout: Int): ProjectTaskResult?
}

@Suppress("InjectedReferences")
@Remote("com.intellij.task.ProjectTaskManager\$Result")
interface ProjectTaskResult {
  fun isAborted(): Boolean
  fun hasErrors(): Boolean
}

/**
 * @return the project service that runs the build tasks of [project]
 *
 * The IDE keeps only a weak reference to every object that a Driver call returns, so a task promise and its result
 * expire while the build runs. Call this function inside a [Driver.withContext] block, which keeps a hard reference
 * to them, and use [rebuildAllModules] and [compileFiles] for a build that the test waits for.
 */
fun Driver.projectTaskManager(project: Project = singleProject(RdTarget.BACKEND)): ProjectTaskManager =
  service(project, RdTarget.BACKEND)

/**
 * Rebuilds every module of [project] from scratch and waits for the build to finish.
 */
fun Driver.rebuildAllModules(project: Project = singleProject(RdTarget.BACKEND), timeout: Duration = 10.minutes) {
  step("Rebuild all modules") {
    withContext {
      projectTaskManager(project).rebuildAllModules().awaitSuccess("The rebuild of all modules", timeout)
    }
  }
}

/**
 * Compiles the files at [relativePaths], resolved against the content roots of [project], and waits for the build
 * to finish. A directory means every file under it.
 *
 * The documents are saved first, because the build reads the files from the disk. The function takes the paths and
 * not the files, so that it looks the files up on the backend in the same [Driver.withContext] block that runs the
 * build: a file of the frontend, the one that an editor of the UI returns, is unknown to the backend that builds the
 * project, and a file looked up outside the block expires while the build runs.
 */
fun Driver.compileFiles(vararg relativePaths: String, project: Project = singleProject(RdTarget.BACKEND), timeout: Duration = 10.minutes) {
  val paths = relativePaths.joinToString { "'$it'" }
  step("Compile files $paths") {
    saveAllDocuments()
    withContext {
      val files = relativePaths.map { findBackendFile(it, project) }.toTypedArray()
      projectTaskManager(project).compile(files).awaitSuccess("The compilation of $paths", timeout)
    }
  }
}

/**
 * @return the file at [relativePath] as the backend sees it, so that it can be passed to a backend service
 *
 * [findFile] returns a file of the frontend in split mode, and the backend cannot resolve such a reference.
 */
private fun Driver.findBackendFile(relativePath: String, project: Project): VirtualFile =
  withReadAction {
    service<ProjectRootManager>(project, RdTarget.BACKEND).getContentRoots()
      .firstNotNullOfOrNull { it.findFileByRelativePath(relativePath) }
  } ?: error("No file '$relativePath' under the content roots of the project")

private fun ProjectTaskPromise.awaitSuccess(taskDescription: String, timeout: Duration) {
  val result = blockingGet(timeout.inWholeMilliseconds.toInt()) ?: error("$taskDescription returned no result in $timeout")
  check(!result.isAborted()) { "$taskDescription was aborted" }
  check(!result.hasErrors()) { "$taskDescription finished with errors" }
}
