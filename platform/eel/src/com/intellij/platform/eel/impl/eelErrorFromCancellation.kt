// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl

import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.util.annotations.VisibleToClasses
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.annotations.ApiStatus
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs [body] and throws the [EelUnavailableException] from the cause chain of a [CancellationException], if there is one.
 *
 * This function does not check whether the caller itself is cancelled. See [rethrowEelErrorFromForeignCancellation].
 */
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.ijent.community.impl.DelegateHolder",
  "com.intellij.platform.ijent.impl.base.GrpcIjentChildProcessDelegate",
  "com.intellij.platform.ijent.impl.base.GrpcIjentExecApiDelegate",
  "com.intellij.platform.ijent.impl.base.GrpcIjentFileSystemApiDelegate",
  "com.intellij.platform.ijent.impl.base.GrpcIjentFileSystemApiDelegateKt",
  "com.intellij.platform.ijent.impl.base.GrpcIjentFileSystemWindowsApi",
  "com.intellij.platform.ijent.impl.base.GrpcIjentSessionProvider",
  "com.intellij.platform.ijent.impl.base.GrpcIjentTunnelsApi",
  "com.intellij.platform.ijent.impl.base.GrpcIjentUtilKt",
  "com.intellij.platform.ijent.testFramework.functional.fixture.IjentFixtureTestFactoryKt",
)
inline fun <T> unwrapFromCancellationExceptions(body: () -> T): T =
  try {
    body()
  }
  catch (initialError: Throwable) {
    throw unwrapFromCancellationExceptions(initialError) ?: initialError
  }

/**
 * Returns the first [EelUnavailableException] in the cause chain of [initialError].
 * The search goes only through [CancellationException]s, and the result is `null` if there is no such error.
 */
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.eel.impl.RethrowEelErrorFromForeignCancellationTest",
  "com.intellij.platform.ide.impl.wsl.ProductionWslIjentManager",
  "com.intellij.platform.ijent.community.impl.DelegateHolder",
  "com.intellij.platform.ijent.spi.IjentDeployingOverShellProcessStrategyKt",
  "com.intellij.platform.ijent.spi.ShellProcessWrapper",
  "com.intellij.platform.ijent.ssh.impl.AbstractIjentSshManager",
  "com.intellij.ssh.impl.eel.EelSshConnection",
)
fun unwrapFromCancellationExceptions(initialError: Throwable): EelUnavailableException? {
  var err: Throwable? = initialError
  while (true) {
    when (err) {
      is CancellationException -> err = err.cause

      is EelUnavailableException -> return err

      else -> break
    }
  }
  return null
}

/**
 * Runs [body] and converts a foreign cancellation into the [EelUnavailableException] from its cause.
 *
 * Eel cancels its own jobs with an [EelUnavailableException] as the cause. A caller that waits for such a job gets a
 * [CancellationException], although the caller itself is not cancelled. This function keeps the contract of the Eel API:
 * - If the caller itself is cancelled, the [CancellationException] stays.
 * - Otherwise, if the cause chain has an [EelUnavailableException], the function throws a copy of it for the caller.
 * - Otherwise, the original [CancellationException] stays.
 */
@Throws(EelUnavailableException::class)
@VisibleToClasses(
  "com.intellij.platform.eel.impl.RethrowEelErrorFromForeignCancellationTest",
  "com.intellij.platform.eel.provider.EelMachineProviderUtil",
)
internal suspend inline fun <T> rethrowEelErrorFromForeignCancellation(body: () -> T): T =
  try {
    body()
  }
  catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    throw unwrapFromCancellationExceptions(e)?.copyForCaller() ?: e
  }
