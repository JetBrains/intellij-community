// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starter.driver.reused

import com.intellij.driver.client.Driver
import com.intellij.driver.client.service
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.ProjectRootManager
import com.intellij.driver.sdk.getOpenProjects
import com.intellij.ide.starter.runner.Starter
import com.intellij.ide.starter.sdk.JdkDownloaderFacade
import com.intellij.ide.starter.testContextCache.CachedProjectConfiguration
import com.intellij.ide.starter.testContextCache.newTestContextFromCache
import com.intellij.tools.ide.performanceTesting.commands.CommandChain
import com.intellij.tools.ide.performanceTesting.commands.exitApp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Verifies that a reused IDE keeps the SDK of the test case when its first start rewinds the project files.
 *
 * A test with its own IDE runs first on the same cache entry. Its `%setupSDK` changes `misc.xml`, so the reused session rewinds the file.
 */
class ReusedModeSetupSdkTest {
  @Test
  fun `the rewind before the first start keeps the SDK of the test case`() {
    val ownContext = Starter.newTestContextFromCache(projectWithOtherSdk)
    ownContext.runIDE(commands = CommandChain().exitApp(), launchName = "own-ide")
    val miscXml = ownContext.resolvedProjectHome.resolve(".idea/misc.xml")
    assertFalse(miscXml.readText().contains(OTHER_SDK_NAME), "The first IDE did not change misc.xml, so there is nothing to rewind")

    val summary = executeReusedIdeRecoveryScenario(SetupSdkScenario::class.java)

    summary.failures.forEach { throw it.exception }
    assertEquals(1, summary.testsSucceededCount)
  }
}

@ReusedRun
@Disabled("Executed only through ReusedModeSetupSdkTest")
class SetupSdkScenario {
  companion object {
    @ReusedProject
    private val project: CachedProjectConfiguration = projectWithOtherSdk
  }

  @Test
  fun `the project has the SDK of the test case`(driver: Driver) {
    val project = driver.getOpenProjects(RdTarget.BACKEND).single()
    assertEquals(testCaseSdk.sdkName, driver.service<ProjectRootManager>(project).getProjectSdk()?.getName())
  }
}

private const val OTHER_SDK_NAME = "other"

private val testCaseSdk by lazy { JdkDownloaderFacade.jdk21.toSdk() }

/** The prepared `misc.xml` names an SDK that the IDE does not have. */
private val projectWithOtherSdk: CachedProjectConfiguration by lazy {
  val projectDir = Files.createTempDirectory("reused-setup-sdk-project")
  projectDir.resolve(".idea").createDirectories().resolve("misc.xml").writeText("""
    <?xml version="1.0" encoding="UTF-8"?>
    <project version="4">
      <component name="ProjectRootManager" version="2" project-jdk-name="$OTHER_SDK_NAME" project-jdk-type="JavaSDK" />
    </project>
  """.trimIndent())
  cachedProjectConfiguration(projectDir).let { CachedProjectConfiguration(it.testCase.copy(sdk = testCaseSdk), it.setup) }
}
