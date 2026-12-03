// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.idea.IJIgnore
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_INTERNAL_JAVA
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_PROJECT_JDK
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider.SdkInfo
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertNewlyRegisteredSdks
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertUnexpectedSdksRegistration
import com.intellij.platform.externalSystem.testFramework.service.execution.ExternalSystemTestUnknownSdkResolver
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestSdkType
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

@TestApplication
class ExternalSystemJdkNonblockingUtilTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val jdkFixture = externalSystemJdkFixture(projectFixture)
  private val jdk by jdkFixture
  private val nonblocking by externalSystemJdkNonblockingFixture(jdkFixture)

  @Test
  fun `test nonblocking jdk resolution (project jdk)`() {
    nonblocking.assertSdkInfo(SdkInfo.Undefined, USE_PROJECT_JDK)
    val sdk = jdk.createAndRegisterSdk(isProjectSdk = true)
    nonblocking.assertSdkInfo(sdk, USE_PROJECT_JDK)
  }

  @Test
  @IJIgnore(issue = "IDEA-369675")
  fun `test nonblocking jdk resolution (java home)`() {
    val sdk = TestSdkGenerator.createNextSdk()
    jdk.environment.withVariables(JAVA_HOME to null) { nonblocking.assertSdkInfo(SdkInfo.Undefined, USE_JAVA_HOME) }
    jdk.environment.withVariables(JAVA_HOME to sdk.homePath) { nonblocking.assertSdkInfo(sdk.versionString!!, sdk.homePath!!, USE_JAVA_HOME) }
  }

  @Test
  fun `test nonblocking jdk resolution (internal jdk)`() {
    nonblocking.assertSdkInfo(jdk.jdkProvider.internalJdk, USE_INTERNAL_JAVA)
  }

  @Test
  fun `test nonblocking jdk resolution (sdk name)`() {
    val sdk = jdk.createAndRegisterSdk()
    nonblocking.assertSdkInfo(sdk, sdk.name)
  }

  @Test
  fun `test nonblocking jdk resolution (resolving)`() {
    val sdk = jdk.createAndRegisterSdk()

    nonblocking.assertSdkInfo(SdkInfo.Undefined, null)

    nonblocking.sdkLookupProvider.newLookupBuilder()
      .testSuggestedSdkFirst { sdk }
      .onSdkNameResolved { nonblocking.assertSdkInfo(nonblocking.createResolvingSdkInfo(it!!), null) }
      .onSdkResolved { nonblocking.assertSdkInfo(it!!, null) }
      .executeLookup()
    nonblocking.sdkLookupProvider.waitForLookup()
    nonblocking.assertSdkInfo(sdk, null)

    assertUnexpectedSdksRegistration {
      ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_LOCAL_FIX
      nonblocking.sdkLookupProvider.newLookupBuilder()
        .withSdkType(TestSdkType)
        .onSdkNameResolved { nonblocking.assertSdkInfo(nonblocking.createResolvingSdkInfo(it!!), null) }
        .onSdkResolved { nonblocking.assertSdkInfo(it!!, null) }
        .executeLookup()
      nonblocking.sdkLookupProvider.waitForLookup()
      nonblocking.assertSdkInfo(sdk, null)
    }

    assertNewlyRegisteredSdks({ TestSdkGenerator.getCurrentSdk() }) {
      ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_DOWNLOADABLE_FIX
      nonblocking.sdkLookupProvider.newLookupBuilder()
        .withSdkType(TestSdkType)
        .onSdkNameResolved { nonblocking.assertSdkInfo(nonblocking.createResolvingSdkInfo(it!!), null) }
        .onSdkResolved { nonblocking.assertSdkInfo(it!!, null) }
        .executeLookup()
      nonblocking.sdkLookupProvider.waitForLookup()
      nonblocking.assertSdkInfo(TestSdkGenerator.getCurrentSdk(), null)
      assertNotSame(sdk, TestSdkGenerator.getCurrentSdk())
    }
  }
}