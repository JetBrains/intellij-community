package com.intellij.ide.starter.driver.driver.remoteDev

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.hasVisibleWindow
import com.intellij.driver.sdk.waitFor
import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.models.IDEStartResult
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.runner.IDERunContext
import kotlinx.coroutines.Deferred
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

open class RemoteDevBackgroundRun(
  val backendRun: BackgroundRun,
  frontendProcess: IDEHandle,
  frontendDriver: Driver,
  frontendStartResult: Deferred<IDEStartResult>,
  frontendRunContext: IDERunContext,
) : BackgroundRun(startResult = frontendStartResult,
                  driverWithoutAwaitedConnection = frontendDriver,
                  process = frontendProcess,
                  runContext = frontendRunContext) {
  override val ownedProcesses: List<IDEHandle> get() = backendRun.ownedProcesses + process

  override fun awaitReady() {
    waitFor("Backend Driver is connected", 3.minutes) { backendRun.driver.isConnected }
    if (!runContext.testContext.ide.vmOptions.hasHeadlessMode()) {
      waitFor("Frontend has a visible IDE frame", timeout = 100.seconds) { driver.hasVisibleWindow() }
      awaitFrontendReadyForTest()
    }
    backendRun.awaitReady()
  }

  protected open fun awaitFrontendReadyForTest() {
    driver.awaitLuxInitialized()
  }

  @Remote("com.jetbrains.thinclient.lux.LuxClientService", plugin = "com.jetbrains.performancePlugin/intellij.performanceTesting.frontend.split")
  interface LuxClientService {
    fun getMaybeInstance(): LuxClientService?
  }

  fun Driver.awaitLuxInitialized() {
    val luxClientServiceUtility = utility(LuxClientService::class)
    waitFor("Lux is initialized", timeout = 30.seconds) { luxClientServiceUtility.getMaybeInstance() != null }
  }

  override fun closeIdeAndAwaitResult(closeIdeTimeout: Duration, takeScreenshot: Boolean): IDEStartResult {
    val frontendResult = runCatching { driver.closeIdeAndWait(closeIdeTimeout) }
    val backendResult = runCatching { backendRun.closeIdeAndAwaitResult(closeIdeTimeout + 30.seconds, takeScreenshot = false) }
    frontendResult.onFailure { frontendError ->
      backendResult.exceptionOrNull()?.let(frontendError::addSuppressed)
      throw frontendError
    }
    return backendResult.getOrThrow().also { it.frontendStartResult = frontendResult.getOrThrow() }
  }

  override fun forceKill() {
    backendRun.forceKill()
    super.forceKill()
  }
}
