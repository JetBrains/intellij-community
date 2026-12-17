// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.openapi.module.Module
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.impl.pipenv.PipEnvPyTool
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.hatch.HatchPyTool
import com.intellij.python.sdk.backend.evolution.ListedEnvironments
import com.intellij.python.sdk.backend.resolvePythonHome
import com.intellij.python.sdk.common.PyEnvRef
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** How long a pick waits for a listing that still runs. A tool whose listing is not there by then lists nothing. */
private val LISTING_WAIT = 1.minutes

/**
 * The environments that the tools of this dialog list for the project of [module], as the pages of the tools have them.
 * The dialog asks the tools when it opens, so this asks no tool again. It waits for a listing that still runs only while
 * the dialog is open, and at most [LISTING_WAIT]. The dialog closes before OK builds the interpreter, which cancels the
 * listings that still run, so a pick then takes only the finished ones. A tool that lists nothing leaves the pick to pip.
 */
internal suspend fun <P : PathHolder> PythonAddInterpreterModel<P>.listedEnvironments(module: Module?): ListedEnvironments = coroutineScope {
  val projectPath = getBasePath(module)
  val wait = if (dialogScope?.isActive == true) LISTING_WAIT else Duration.ZERO
  val conda = async { condaViewModel.condaEnvironmentsResult.finishedOrNull(wait)?.successOrNull.orEmpty() }
  val hatch = async { hatchViewModel.availableEnvironments.finishedOrNull(wait)?.successOrNull.orEmpty() }
  val poetry = async { poetryViewModel.environments.of(projectPath).finishedOrNull(wait).orEmpty() }
  val pipenv = async { pipenvViewModel.environmentRoot.of(projectPath).finishedOrNull(wait) }
  ListedEnvironments(mapOf(
    CondaPyTool.getInstance().fusId to conda.await().mapNotNull { env ->
      condaHomeOf(env)?.let { home -> home to PyEnvRef(env.envIdentity.userReadableName) }
    }.toMap(),
    HatchPyTool.getInstance().fusId to hatch.await().mapNotNull { env ->
      env.pythonVirtualEnvironment?.pythonHomePath?.eelPath()?.let { home -> home to PyEnvRef(env.hatchEnvironment.name) }
    }.toMap(),
    // Poetry and pipenv name an environment from its binary, so the provider of the tool names these.
    PoetryPyTool.getInstance().fusId to poetry.await().mapNotNull { binary -> binary.eelPath()?.resolvePythonHome() }.associateWith { null },
    PipEnvPyTool.getInstance().fusId to listOfNotNull(pipenv.await()?.eelPath()).associateWith { null },
  ))
}

/** The value of this listing, waiting at most [wait] while it is `null`, or `null` when it is not there by then. */
private suspend fun <T : Any> StateFlow<T?>.finishedOrNull(wait: Duration): T? =
  value ?: withTimeoutOrNull(wait) { filterNotNull().first() }

/** The result of this listing, waiting at most [wait], or `null` when it is not there by then or the dialog cancelled it. */
private suspend fun <T> Deferred<T>.finishedOrNull(wait: Duration): T? {
  withTimeoutOrNull(wait) { join() }
  return if (isCompleted && !isCancelled) await() else null
}

private fun <P : PathHolder> PythonAddInterpreterModel<P>.condaHomeOf(env: PyCondaEnv): Path? {
  val envPath = when (val identity = env.envIdentity) {
    is PyCondaEnvIdentity.NamedEnv -> identity.envPath
    is PyCondaEnvIdentity.UnnamedEnv -> identity.envPath
  } ?: return null
  return fileSystem.parsePath(envPath).successOrNull?.eelPath()
}

/** Select existing asks the tools only for an environment on an Eel machine. */
private fun PathHolder.eelPath(): Path? = (this as? PathHolder.Eel)?.path
