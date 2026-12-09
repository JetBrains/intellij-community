// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * Returns the sentence that tells the cause of this failure of the CLI of the engine [engineName], for example `Docker`.
 * The sentence is the title of the failed engine in the UI.
 */
@ApiStatus.Internal
fun EngineResult.Failure.headline(engineName: String): @Nls String =
  when (kind) {
    EngineResult.Failure.Kind.NOT_STARTED -> ContainerEngineBundle.message("engine.cli.not.started", engineName)
    EngineResult.Failure.Kind.LOST -> ContainerEngineBundle.message("engine.cli.lost", engineName)
    EngineResult.Failure.Kind.EXIT_CODE -> ContainerEngineBundle.message("engine.cli.exit.code", engineName, exitCode.toString())
    EngineResult.Failure.Kind.UNREADABLE_OUTPUT -> ContainerEngineBundle.message("engine.cli.unreadable.output", engineName)
  }

/** Returns the short cause of this failure without a final period, for example "CLI failed". */
@ApiStatus.Internal
fun EngineResult.Failure.summary(): @Nls String =
  when (kind) {
    EngineResult.Failure.Kind.NOT_STARTED -> ContainerEngineBundle.message("engine.summary.not.started")
    EngineResult.Failure.Kind.LOST -> ContainerEngineBundle.message("engine.summary.lost")
    EngineResult.Failure.Kind.EXIT_CODE -> ContainerEngineBundle.message("engine.summary.cli.failed")
    EngineResult.Failure.Kind.UNREADABLE_OUTPUT -> ContainerEngineBundle.message("engine.summary.unreadable.output")
  }
