// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider.SdkInfo
import com.intellij.openapi.roots.ui.configuration.SdkLookupProviderImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * The JUnit 6 replacement of [ExternalSystemJdkNonblockingUtilTestCase].
 *
 * [resolveJdkInfo] replaces the `nonblockingResolveJdkInfo` override of a subclass.
 * By default, it resolves the JDK reference with the project SDK, as the JUnit 3 base did.
 * Each test gets a new [SdkLookupProvider].
 */
@TestOnly
fun externalSystemJdkNonblockingFixture(
  jdkFixture: TestFixture<ExternalSystemJdkFixture>,
  resolveJdkInfo: suspend (project: Project, sdkLookupProvider: SdkLookupProvider, jdkReference: String?) -> SdkInfo = { project, sdkLookupProvider, jdkReference ->
    val projectSdk = ProjectRootManager.getInstance(project).projectSdk
    sdkLookupProvider.resolveJdkInfo(project, projectSdk, jdkReference)
  },
): TestFixture<ExternalSystemJdkNonblockingFixture> = testFixture {
  val jdk = jdkFixture.init()
  initialized(ExternalSystemJdkNonblockingFixture(jdk.project, SdkLookupProviderImpl(), resolveJdkInfo)) {}
}

/**
 * The non-blocking JDK resolution checks. Get it from [externalSystemJdkNonblockingFixture].
 */
@TestOnly
class ExternalSystemJdkNonblockingFixture internal constructor(
  private val project: Project,
  val sdkLookupProvider: SdkLookupProvider,
  private val resolveJdkInfo: suspend (Project, SdkLookupProvider, String?) -> SdkInfo,
) {
  fun nonblockingResolveJdkInfo(jdkReference: String?): SdkInfo {
    return timeoutRunBlocking {
      resolveJdkInfo(project, sdkLookupProvider, jdkReference)
    }
  }

  fun assertSdkInfo(versionString: String, homePath: String, actualJdkReference: String?) {
    val actualSdkInfo = nonblockingResolveJdkInfo(actualJdkReference)
    require(actualSdkInfo is SdkInfo.Resolved)
    assertEquals(homePath, actualSdkInfo.homePath)
    assertEquals(versionString, actualSdkInfo.versionString)
  }

  fun assertSdkInfo(expected: Sdk, actualJdkReference: String?) {
    val actualSdkInfo = nonblockingResolveJdkInfo(actualJdkReference)
    require(actualSdkInfo is SdkInfo.Resolved) { actualSdkInfo }
    assertEquals(createSdkInfo(expected), actualSdkInfo)
  }

  fun assertSdkInfo(expected: SdkInfo, actualJdkReference: String?) {
    val actualSdkInfo = nonblockingResolveJdkInfo(actualJdkReference)
    assertEquals(expected, actualSdkInfo)
  }

  fun createResolvingSdkInfo(sdk: Sdk): SdkInfo.Resolving = SdkInfo.Resolving(sdk.name, sdk.versionString, sdk.homePath)
}
