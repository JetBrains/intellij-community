// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdkConfigurator.backend.impl.platformBridge

import com.intellij.ide.CommandLineInspectionProjectAsyncConfigurator
import com.intellij.ide.CommandLineInspectionProjectConfigurator
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.python.sdk.backend.PySdkBundle
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Makes `inspect.sh` wait for the automatic setup of the Python interpreters before the analysis. The setup runs after
 * the build of the Python project model, and both are tracked activities, so the wait for the configuration covers
 * them. Without it, the analysis ran with no interpreter, missed each problem that needs one, and the exit dropped the
 * new interpreter (PY-95065).
 *
 * It waits only for the Python setup and not for each tracked activity of the IDE, see [awaitInterpreterSetup]. The
 * platform waits for all of them only when `ide.inspect.activity.based.inspections.enabled` is on, and then it does not
 * run this configurator, see [shouldBeInvokedAlongsideActivityTracking].
 */
internal class PyInspectionInterpreterConfigurator : CommandLineInspectionProjectAsyncConfigurator {
  override fun getName(): String = "python-interpreter"

  override fun getDescription(): String = PySdkBundle.message("python.inspection.configurator.interpreter.description")

  override suspend fun configureProjectAsync(project: Project, context: CommandLineInspectionProjectConfigurator.ConfiguratorContext) {
    // A setup must not hold the analysis for good. Without an interpreter, the analysis runs as before this wait.
    withTimeoutOrNull(SETUP_TIMEOUT) { awaitInterpreterSetup(project) }
    ?: logger.warn("The automatic setup of the Python interpreters did not end in $SETUP_TIMEOUT, so the analysis starts without it")
  }
}

private val SETUP_TIMEOUT: Duration = 5.minutes

private val logger = fileLogger()
