// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel

import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.path.EelPath
import com.intellij.testFramework.common.timeoutRunBlocking
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(EelDelicateApi::class)
@Suppress("checkedExceptions")
internal class FetchLoginShellEnvVariablesTest {
  private val originalExpirationTime = fetchLoginShellEnvVariablesCacheExpirationTime
  private val createdDescriptors = CopyOnWriteArrayList<EelDescriptor>()

  @AfterEach
  fun tearDown() {
    fetchLoginShellEnvVariablesCacheExpirationTime = originalExpirationTime
    for (descriptor in createdDescriptors) {
      cacheForObsoleteEnvVarExpireAt.remove(descriptor)
    }
  }

  @Test
  fun `first call refreshes with onlyActual true and starts TTL after completion`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    // We chose 250 ms at random so a 350 ms fetch exceeds the TTL if the timer starts too early. You can change both values together.
    val ttl = 250.milliseconds
    val slowFetchDelay = 350.milliseconds
    fetchLoginShellEnvVariablesCacheExpirationTime = ttl

    val recordedCalls = CopyOnWriteArrayList<Pair<EelExecApi.EnvironmentVariablesOptions.Mode, Boolean>>()
    val exec = FakePosixExecApi { opts ->
      recordedCalls += opts.mode to opts.onlyActual
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          if (opts.onlyActual) {
            delay(slowFetchDelay)
            mapOf("KEY" to "fresh")
          }
          else {
            mapOf("KEY" to "cached")
          }
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("KEY" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "fresh")
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "cached")

    recordedCalls shouldBe listOf(
      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE to true,
      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE to false,
    )
  }

  @Test
  fun `cached reads do not extend expiration deadline`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    // We chose 300 ms TTL and 100 ms read intervals so five reads span 400 ms and cross the fixed deadline. You can scale them together.
    fetchLoginShellEnvVariablesCacheExpirationTime = 300.milliseconds

    val actualFetches = AtomicInteger(0)
    val exec = FakePosixExecApi { opts ->
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          if (opts.onlyActual) {
            mapOf("VERSION" to "v${actualFetches.incrementAndGet()}")
          }
          else {
            mapOf("VERSION" to "v${actualFetches.get()}")
          }
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("VERSION" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    exec.fetchLoginShellEnvVariables() shouldBe mapOf("VERSION" to "v1")

    // Four 100 ms steps reach 400 ms > 300 ms even when each read happens 100 ms after the previous one.
    repeat(4) {
      delay(100.milliseconds)
      exec.fetchLoginShellEnvVariables()
    }

    actualFetches.get() shouldBe 2
  }

  @Test
  fun `failed initial fetch falls back to minimal and next call retries with onlyActual true`(): Unit = timeoutRunBlocking {
    // We chose 10 seconds at random so the retry clearly happens inside the normal cache window. You can change this value freely.
    fetchLoginShellEnvVariablesCacheExpirationTime = 10.seconds

    var shouldFail = true
    val interactiveOnlyActualArgs = CopyOnWriteArrayList<Boolean>()
    val exec = FakePosixExecApi { opts ->
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          interactiveOnlyActualArgs += opts.onlyActual
          if (shouldFail) {
            throw EelExecApi.EnvironmentVariablesException("broken profile")
          }
          mapOf("KEY" to "recovered")
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("KEY" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "minimal")

    shouldFail = false
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "recovered")
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "recovered")

    interactiveOnlyActualArgs shouldBe listOf(true, true, false)
  }

  @Test
  fun `failed cached read invalidates entry so next call refreshes with onlyActual true`(): Unit = timeoutRunBlocking {
    // We chose 10 seconds at random so all calls run before normal TTL expiration. You can change this value freely.
    fetchLoginShellEnvVariablesCacheExpirationTime = 10.seconds

    var failCachedRead = false
    val interactiveOnlyActualArgs = CopyOnWriteArrayList<Boolean>()
    val exec = FakePosixExecApi { opts ->
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          interactiveOnlyActualArgs += opts.onlyActual
          if (!opts.onlyActual && failCachedRead) {
            throw EelExecApi.EnvironmentVariablesException("cache lost")
          }
          mapOf("KEY" to if (opts.onlyActual) "actual" else "cached")
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("KEY" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "actual")

    failCachedRead = true
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "minimal")

    failCachedRead = false
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "actual")
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "cached")

    interactiveOnlyActualArgs shouldBe listOf(true, false, true, false)
  }

  @Test
  fun `unexpected exception is rethrown and invalidates cached state`(): Unit = timeoutRunBlocking {
    // We chose 10 seconds at random so the retry runs within the original TTL window. You can change this value freely.
    fetchLoginShellEnvVariablesCacheExpirationTime = 10.seconds

    var throwUnexpected = false
    val interactiveOnlyActualArgs = CopyOnWriteArrayList<Boolean>()
    val exec = FakePosixExecApi { opts ->
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          interactiveOnlyActualArgs += opts.onlyActual
          if (throwUnexpected) {
            throw EelUnavailableException.IntendedExit("session closed", null)
          }
          mapOf("KEY" to "ok")
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("KEY" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "ok")

    throwUnexpected = true
    shouldThrow<EelUnavailableException.IntendedExit> {
      exec.fetchLoginShellEnvVariables()
    }

    throwUnexpected = false
    exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "ok")

    interactiveOnlyActualArgs shouldBe listOf(true, false, true)
  }

  @Test
  fun `caller cancellation rethrows CancellationException without invalidating valid cache`(): Unit = timeoutRunBlocking {
    // We chose 10 seconds at random so the cache remains valid across the cancelled call. You can change this value freely.
    fetchLoginShellEnvVariablesCacheExpirationTime = 10.seconds

    val hangCachedRead = CompletableDeferred<Unit>()
    var blockNextCachedRead = false
    val interactiveOnlyActualArgs = CopyOnWriteArrayList<Boolean>()
    val exec = FakePosixExecApi { opts ->
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          interactiveOnlyActualArgs += opts.onlyActual
          if (!opts.onlyActual && blockNextCachedRead) {
            hangCachedRead.await()
          }
          mapOf("KEY" to "ok")
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("KEY" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    try {
      exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "ok")

      blockNextCachedRead = true
      shouldThrow<TimeoutCancellationException> {
        // We chose 30 ms at random to cancel the caller quickly while it awaits the blocked deferred. You can change it freely.
        withTimeout(30.milliseconds) {
          exec.fetchLoginShellEnvVariables()
        }
      }

      blockNextCachedRead = false
      exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "ok")

      interactiveOnlyActualArgs shouldBe listOf(true, false, false)
    }
    finally {
      hangCachedRead.complete(Unit)
      exec.close()
    }
  }

  @Test
  fun `stale concurrent failure does not overwrite newer successful refresh`(): Unit = timeoutRunBlocking {
    // We chose 10 seconds at random so the newer entry stays valid after both concurrent calls finish. You can change it freely.
    fetchLoginShellEnvVariablesCacheExpirationTime = 10.seconds

    val firstCallEntered = CompletableDeferred<Unit>()
    val releaseFirstCallFailure = CompletableDeferred<Unit>()
    val callIndex = AtomicInteger(0)
    val interactiveOnlyActualArgs = CopyOnWriteArrayList<Boolean>()

    val exec = FakePosixExecApi { opts ->
      when (opts.mode) {
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
          interactiveOnlyActualArgs += opts.onlyActual
          when (callIndex.incrementAndGet()) {
            1 -> {
              firstCallEntered.complete(Unit)
              releaseFirstCallFailure.await()
              throw EelExecApi.EnvironmentVariablesException("stale failure")
            }
            else -> mapOf("KEY" to "fresh")
          }
        }
        EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> mapOf("KEY" to "minimal")
        EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
        EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
          -> error("Unexpected mode: ${opts.mode}")
      }
    }

    try {
      val slowFailingCall = async(start = CoroutineStart.UNDISPATCHED) {
        exec.fetchLoginShellEnvVariables()
      }
      firstCallEntered.await()

      exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "fresh")

      releaseFirstCallFailure.complete(Unit)
      slowFailingCall.await() shouldBe mapOf("KEY" to "minimal")

      exec.fetchLoginShellEnvVariables() shouldBe mapOf("KEY" to "fresh")

      interactiveOnlyActualArgs shouldBe listOf(true, true, false)
    }
    finally {
      exec.close()
    }
  }

  private inner class FakePosixExecApi(
    private val handler: suspend (EelExecApi.EnvironmentVariablesOptions) -> Map<String, String>,
  ) : EelExecPosixApi {
    private val backingScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val descriptor: EelDescriptor = object : EelDescriptor {
      override val name: String = "test-posix-descriptor"
      override val osFamily: EelOsFamily = EelOsFamily.Posix
    }.also { createdDescriptors += it }

    override fun environmentVariables(opts: EelExecApi.EnvironmentVariablesOptions): EelExecApi.EnvironmentVariablesDeferred =
      EelExecApi.EnvironmentVariablesDeferred(
        SafeDeferred(backingScope.async { handler(opts) }),
      )

    override suspend fun spawnProcess(generatedBuilder: EelExecApi.ExecuteProcessOptions): EelPosixProcess =
      throw UnsupportedOperationException()

    override val processManagement: EelProcessManagementPosixApi
      get() = throw UnsupportedOperationException()

    override suspend fun getUserLoginShell(): EelPath =
      throw UnsupportedOperationException()

    override suspend fun findExeFilesInPath(binaryName: String): List<EelPath> =
      throw UnsupportedOperationException()

    override suspend fun createExternalCli(options: EelExecApi.ExternalCliOptions): EelExecApi.ExternalCliEntrypoint =
      throw UnsupportedOperationException()

    fun close() {
      backingScope.cancel(CancellationException("FakePosixExecApi closed"))
    }
  }
}
