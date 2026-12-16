// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.markdown

import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.project.projectId
import com.intellij.sh.run.ShRunConfigurationStarterApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.InvalidPathException
import java.nio.file.Path

private val LOG = logger<ShMarkdownRunConfigurations>()

/**
 * Gives a run of a Markdown code block its run configuration on the backend through [ShRunConfigurationStarterApi],
 * and opens that configuration in the editor dialog.
 * The runner of a code block does not suspend, so the service makes the calls in its own scope.
 * It makes them one by one in the order of the runs, so the Run widget selects the configuration of the last run.
 * A failed call goes to the log, and the code block still runs.
 */
@Service(Service.Level.PROJECT)
internal class ShMarkdownRunConfigurations(private val project: Project, coroutineScope: CoroutineScope) {
  private val requests = Channel<Request>(Channel.UNLIMITED)

  init {
    coroutineScope.launch {
      for (request in requests) {
        try {
          withContext(request.clientId.asContextElement()) {
            val api = ShRunConfigurationStarterApi.getInstance()
            val workingDirectory = toProjectEnvironmentPath(request.workingDirectory)
            if (request.edit) {
              api.editCommand(project.projectId(), request.command, workingDirectory, request.name, request.shell)
            }
            else {
              api.addCommand(project.projectId(), request.command, workingDirectory, request.name, request.shell, matchesName = true)
            }
          }
        }
        catch (e: Exception) {
          currentCoroutineContext().ensureActive()
          LOG.warn("Cannot add or edit the run configuration of a Markdown code block", e)
        }
      }
    }
  }

  /**
   * Queues the call of [ShRunConfigurationStarterApi.addCommand] and returns at once. The configuration appears later.
   * The [workingDirectory] is a path of the frontend, as the terminal of the code block uses it.
   */
  fun add(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?) {
    requests.trySend(Request(command, workingDirectory, name, shell, ClientId.current, edit = false))
  }

  /**
   * Queues the call of [ShRunConfigurationStarterApi.editCommand] with the arguments of [add] and returns at once.
   * The queue keeps the order, so the dialog shows the configuration of an earlier run of the code block.
   */
  fun edit(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?) {
    requests.trySend(Request(command, workingDirectory, name, shell, ClientId.current, edit = true))
  }

  /**
   * A directory of the environment of the project travels in the spelling of that environment, because the backend has another path for it.
   * In JetBrains Client, `/$tcp.ij/rd-<id>-posix/home/user/proj` becomes `/home/user/proj`. Another directory keeps its path.
   */
  private fun toProjectEnvironmentPath(workingDirectory: String): String {
    return try {
      val path = Path.of(workingDirectory).asEelPath()
      if (path.descriptor.equalsMayBeUsingMachine(project.getEelDescriptor())) path.toString() else workingDirectory
    }
    catch (e: InvalidPathException) {
      workingDirectory
    }
    catch (e: EelPathException) {
      workingDirectory
    }
    catch (e: NoSuchElementException) {
      workingDirectory
    }
  }

  private class Request(
    val command: String,
    val workingDirectory: String,
    val name: @NlsSafe String,
    val shell: String?,
    val clientId: ClientId,
    val edit: Boolean,
  )
}
