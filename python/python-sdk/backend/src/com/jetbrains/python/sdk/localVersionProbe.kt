// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.asBinToExec
import com.intellij.python.community.execService.execute
import com.intellij.python.community.execService.isRefusedAsUntrusted
import com.intellij.python.community.execService.python.ZeroCodeVersionStringTransformer
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.PYTHON_VERSION_ARG
import org.jetbrains.annotations.ApiStatus
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * The version string of the local Python at [homePath], such as `Python 3.12.4`, from its `--version`, or `null` when it
 * does not run within 10 seconds.
 */
@ApiStatus.Internal
@RequiresBackgroundThread(generateAssertion = false)
fun localVersionStringBlocking(homePath: String): String? {
  val binary = try {
    Path.of(homePath)
  }
  catch (_: InvalidPathException) {
    return null
  }
  return runBlockingMaybeCancellable {
    ExecService().execute(binary.asBinToExec(), Args(PYTHON_VERSION_ARG), ExecOptions(timeout = 10.seconds),
                          processOutputTransformer = ZeroCodeVersionStringTransformer)
  }.getOr {
    fileLogger().info("Cannot read the version of $homePath: ${it.error.message}")
    return null
  }
}

/**
 * Whether the exec service refuses to run the local Python at [homePath], because it is in an open project that the
 * user has not trusted. An update of its SDK then fails without a fault of the SDK.
 */
@ApiStatus.Internal
@RequiresBackgroundThread(generateAssertion = false)
fun isRefusedAsUntrustedBlocking(homePath: String): Boolean {
  val binary = try {
    Path.of(homePath)
  }
  catch (_: InvalidPathException) {
    return false
  }
  return runBlockingMaybeCancellable { binary.isRefusedAsUntrusted() }
}
