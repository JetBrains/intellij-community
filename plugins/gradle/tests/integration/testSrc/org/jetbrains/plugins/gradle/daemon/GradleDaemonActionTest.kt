// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.daemon

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.internal.daemon.DaemonState
import org.jetbrains.plugins.gradle.internal.daemon.getDaemonsStatus
import org.jetbrains.plugins.gradle.internal.daemon.gracefulStopDaemons
import org.jetbrains.plugins.gradle.internal.daemon.stopDaemons
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleDaemonActionTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  private lateinit var gradleUserHomesToCheck: Set<String>

  @BeforeEach
  fun setUp() {
    // all daemon-related tests should use a custom Gradle User Home to prevent side effects on CI
    importing.overrideGradleUserHome("daemon-test-user-home")
    gradleUserHomesToCheck = setOf(importing.gradleUserHome.toCanonicalPath())
  }

  @Test
  @Disabled("IDEA-366578 - temporary Gradle User Home cannot be cleaned up reliably")
  fun `test get daemon status`() {
    runDaemon()
  }

  @Test
  @Disabled("IDEA-366578 - temporary Gradle User Home cannot be cleaned up reliably")
  fun `test stop gradle daemon`() {
    runDaemon()
    stopDaemons(gradleUserHomesToCheck)
    // Gradle prior 8.12 uses blocking API for shutdown.
    // As a result, no daemon should be available after stop being executed.
    // Since 8.12, Gradle uses message bus to propagate the stop command.
    if (GradleVersionUtil.isCurrentGradleOlderThan("8.12")) {
      assertNoDaemonRunning()
    }
    else {
      awaitDaemonTermination(30.seconds)
    }
  }

  @Test
  @Disabled("IDEA-366578 - temporary Gradle User Home cannot be cleaned up reliably")
  fun `test stop gradle daemon when idle`() {
    runDaemon()
    gracefulStopDaemons(gradleUserHomesToCheck)
    assertNoDaemonRunning()
  }

  private fun runDaemon() {
    assertNoDaemonRunning()
    importing.importProject {
      withJavaPlugin()
    }
    assertDaemonRunning()
  }

  private fun awaitDaemonTermination(duration: Duration) {
    val deadline = System.currentTimeMillis() + duration.inWholeMilliseconds
    while (System.currentTimeMillis() < deadline) {
      if (findDaemon() == null) {
        return
      }
      Thread.sleep(1.seconds.inWholeMilliseconds)
    }
    throw IllegalStateException("Gradle daemon is still running after ${duration.inWholeMilliseconds}ms of waiting for shutdown")
  }

  private fun assertNoDaemonRunning() {
    val activeDaemon = findDaemon()
    assertNull(activeDaemon)
  }

  private fun assertDaemonRunning() {
    val activeDaemon = findDaemon()
    assertNotNull(activeDaemon)
  }

  private fun findDaemon(): DaemonState? {
    val daemons = getDaemonsStatus(gradleUserHomesToCheck)
    if (daemons.isEmpty()) {
      LOG.warn("No running daemons were found in the required user home!")
      return null
    }
    return daemons.find {
      if (importing.gradleVersion != it.version) {
        LOG.info("Found a Gradle Daemon for Gradle Version: ${it.version}")
        return@find false
      }
      val daemonUserHome = it.registryDir?.toPath() ?: throw IllegalStateException("Gradle daemon user home should not be null")
      if (daemonUserHome != importing.gradleUserHome.resolve("daemon")) {
        throw IllegalArgumentException("The Gradle Daemon user home should be in $gradleUserHomesToCheck")
      }
      val daemonJdkHome = it.javaHome?.canonicalPath ?: throw IllegalStateException("Gradle JDK should never be null")
      if (importing.gradleJdkHome != daemonJdkHome) {
        LOG.info("Found a Gradle Daemon with a different JDK home. Expected: ${importing.gradleJdkHome}; Actual: ${daemonJdkHome}")
        return@find false
      }
      return@find true
    }
  }

  companion object {
    private val LOG = logger<GradleDaemonActionTest>()
  }
}