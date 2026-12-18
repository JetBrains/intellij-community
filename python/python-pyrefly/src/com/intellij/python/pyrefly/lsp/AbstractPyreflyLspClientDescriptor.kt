// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyrefly.lsp

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.BaseProcessHandler
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.Lsp4jServer
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspCrashPolicy
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.python.lsp.core.PyLspServer
import com.intellij.python.lsp.core.PyLspServerCallbacks
import com.intellij.python.lsp.core.PyLspTool
import com.intellij.python.lsp.core.PyLspToolDescriptor
import com.intellij.python.lsp.core.isServedInterpreter
import com.intellij.python.pyrefly.PyreflyUsageCollector
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.name
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.InitializeResult
import java.util.concurrent.atomic.AtomicInteger

abstract class AbstractPyreflyLspClientDescriptor(
  pyProject: PyProject,
  pyTool: PyLspTool<*>,
  servedProjects: List<PyProject>,
  presentableName: @NlsSafe String = pyTool.lspServerName,
) : PyLspToolDescriptor(pyProject, pyTool, servedProjects, presentableName) {
  override val lsp4jServerClass: Class<out Lsp4jServer> = PyLspServer::class.java

  override fun createLsp4jClient(handler: LspServerNotificationsHandler): Lsp4jClient = PyLspServerCallbacks(handler, project)

  override val lspServerListener: PyLspToolDescriptorLspServerListener = object : PyLspToolDescriptorLspServerListener() {
    private var initialized = false

    override fun serverInitialized(params: InitializeResult) {
      super.serverInitialized(params)
      startsSinceInitialization.set(0)
      initialized = true
      PyreflyUsageCollector.logServerStartup(success = true, interpreter = startedInterpreterOf(pyProject))
    }

    override fun serverStopped(shutdownNormally: Boolean) {
      super.serverStopped(shutdownNormally)
      // The platform can report the stop after the project is gone.
      if (project.isDisposed) return
      if (!shutdownNormally && !initialized) {
        PyreflyUsageCollector.logServerStartup(success = false, interpreter = startedInterpreterOf(pyProject))
      }
      initialized = false
    }
  }

  override val usesSourceRoots: Boolean = true

  override val usesExcludedRoots: Boolean = true

  /**
   * Whether the server needs the interpreter of [pyProject] to start.
   *
   * A server that runs the `pyrefly` of the environment needs it. A server with a binary of its own starts without
   * it. That server gets no `pythonPath`, and Pyrefly then finds an interpreter by its own rules.
   */
  open val requiresInterpreter: Boolean get() = true

  // The bundled server must reach command resolution so that the LSP client can report a missing binary.
  override fun hasExecutable(): Boolean = !requiresInterpreter || super.hasExecutable()

  private val startsSinceInitialization = AtomicInteger()

  @Volatile
  private var commandLineReady = false

  override val crashPolicy: LspCrashPolicy
    get() {
      if (requiresInterpreter || !commandLineReady) return LspCrashPolicy.NEVER
      // Slow initialization attempts can outlast the time window of the crash policy.
      val policy = LspCrashPolicy.DEFAULT
      return if (startsSinceInitialization.get() <= policy.maxRestarts) policy else LspCrashPolicy.NEVER
    }

  override fun createCommandLine(): GeneralCommandLine {
    if (requiresInterpreter) return super.createCommandLine()
    commandLineReady = false
    val commandLine = super.createCommandLine()
    startsSinceInitialization.incrementAndGet()
    commandLineReady = true
    return commandLine
  }

  override fun createInitializationOptions(): Map<String, Any>? {
    val pythonPath = startedPythonPathOf(pyProject)
    if (pythonPath == null && requiresInterpreter) return null
    // The platform builds these options on its connect pool thread, which holds no lock, so the
    // excludes are read here. The `workspace/configuration` replies only reuse them, because they
    // run on the LSP listener thread, see [projectExcludes].
    runReadActionBlocking {
      refreshProjectExcludes()
      refreshModuleRoots()
    }
    return buildMap {
      pythonPath?.let { put("pythonPath", it) }
      put("pyrefly", buildPyreflyClientSettings())
      put("analysis", buildPyreflyAnalysisSettings())
    }
  }

  /**
   * Pyrefly's `apply_client_configuration` overwrites every known field on every call,
   * resetting any value missing from the payload to `None`. The IDE replies to both the
   * `initialize.initializationOptions` channel and the `workspace/configuration` request
   * for `"python"`, so any setting we want Pyrefly to keep has to appear in **both**
   * responses — otherwise the second response silently undoes the first.
   *
   * See [`apply_client_configuration`](https://github.com/facebook/pyrefly/blob/main/pyrefly/lib/lsp/non_wasm/workspace.rs)
   * and the upstream `remove_*_clears_and_flags_modified` tests for the exact contract.
   */
  private fun buildPyreflyClientSettings(): Map<String, Any> = buildMap {
    put("typeCheckingMode", typeCheckingMode)
    // Pyrefly keeps `extraPaths` as `search_path_from_args` and consults it before its own heuristics,
    // which is the priority "Sources Root" has in the IDE. Content roots are deliberately left out:
    // Pyrefly already derives them from the workspace folders, and repeating them here would lift
    // them above typeshed in import resolution.
    put("extraPaths", sourceRoots())
    // The directories the user excluded, plus the modules nested in a folder of this server that it
    // does not serve. Pyrefly would otherwise analyse such a module with the interpreter of the outer
    // folder. Pyrefly reads this key from 1.3.0-dev.1, and an older one ignores it. See
    // [excludedRoots] and [projectExcludes].
    put("extraProjectExcludes", (excludedRoots() + projectExcludes()).distinct())
  }

  private fun buildPyreflyAnalysisSettings(): Map<String, Any> = mapOf(
    "completeFunctionParens" to true,
  )

  protected abstract val typeCheckingMode: String

  /**
   * Pyrefly keeps one workspace for each folder, and each workspace holds its own interpreter. It
   * asks for the configuration of one folder at a time, so the reply holds the interpreter of that
   * folder's module and every module gets its own. An item with no scope configures
   * pyrefly's default workspace, which the primary module answers for.
   *
   * The reply carries `pythonPath` in every project, whether the server holds one module or all of
   * them. Pyrefly resets a field the reply leaves out, see [buildPyreflyClientSettings], so a reply
   * without it would drop the interpreter that [createInitializationOptions] sent.
   */
  override fun getWorkspaceConfiguration(item: ConfigurationItem): Map<String, Any> = buildMap {
    val scopeProject = servedProjectForScope(item) ?: pyProject.takeUnless { it.residesOnModule.isDisposed }
    scopeProject?.let(::startedPythonPathOf)?.let { put("pythonPath", it) }
    put("pyrefly", buildPyreflyClientSettings())
    put("analysis", buildPyreflyAnalysisSettings())
  }

  /**
   * Computes the [projectExcludes] and the [sourceRoots] again, and tells pyrefly only when they
   * changed. Pyrefly then asks for `workspace/configuration` again for each folder, and the replies
   * carry the new values. It does not read the payload of the notification.
   */
  override suspend fun projectChangedAround(client: LspClient) {
    // `or`, not `||`: both have to run, whichever one reports a change.
    if (!readAction { refreshProjectExcludes() or refreshModuleRoots() }) return
    if (client.state != LspServerState.Running) return
    client.sendNotification { it.workspaceService.didChangeConfiguration(DidChangeConfigurationParams(emptyMap<String, Any>())) }
    // Everything the server already answered came from the old search path and stays cached until the
    // file changes, so ask for all of it again now that the push is on its way.
    client.invalidateServerResults()
  }

  override fun startServerProcess(): BaseProcessHandler<*> {
    if (requiresInterpreter) {
      // The Pyrefly of the environment always runs against the module interpreter (discovery mode is no longer selectable).
      val interpreter = currentInterpreterOf(pyProject) ?: error("Cannot find the Python interpreter of module " + pyProject.name)
      // The Pyrefly tool runs against any native, non-read-only interpreter, including in multi-module projects (PY-89705).
      if (!isServedInterpreter(interpreter)) {
        error("Pyrefly is available only for native, non read-only interpreters. Current: $interpreter")
      }
    }
    else {
      project.service<PyreflyFailureNotifications>()
    }

    val handler = super.startServerProcess()
    try {
      PyreflyServerHeartbeat.getInstance(project).track(handler)
    }
    catch (e: Exception) {
      // The server already runs. A failure here must not leave it without an owner.
      if (e is ControlFlowException) {
        handler.destroyProcess()
        throw e
      }
      LOG.warn("The Pyrefly server runs without the resource heartbeat", e)
    }
    return handler
  }

  /** The Python binary of the interpreter that [pyProject] had when the server started, as pyrefly's `pythonPath`. */
  private fun startedPythonPathOf(pyProject: PyProject): String? = startedInterpreterOf(pyProject)?.pythonBinary?.toString()
}
