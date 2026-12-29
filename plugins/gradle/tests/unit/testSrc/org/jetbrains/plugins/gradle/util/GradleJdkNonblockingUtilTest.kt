// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.openapi.externalSystem.service.execution.externalSystemJdkFixture
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider.SdkInfo
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import org.junit.jupiter.api.Test

@TestApplication
class GradleJdkNonblockingUtilTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val externalProjectPathFixture = gradleExternalProjectPathFixture()
  private val externalProjectPath by externalProjectPathFixture
  private val nonblocking by gradleJdkNonblockingFixture(externalSystemJdkFixture(projectFixture), externalProjectPathFixture)

  @Test
  fun `test nonblocking jdk resolution (gradle properties)`() {
    val sdk = TestSdkGenerator.createNextSdk()
    nonblocking.assertSdkInfo(SdkInfo.Undefined, USE_GRADLE_JAVA_HOME)
    GradleJdkResolutionFixture.withGradleProperties(externalProjectPath, sdk) {
      nonblocking.assertSdkInfo(sdk.versionString!!, sdk.homePath!!, USE_GRADLE_JAVA_HOME)
    }
  }

  @Test
  fun `test nonblocking jdk resolution (gradle properties, untrusted project)`() {
    val sdk = TestSdkGenerator.createNextSdk()
    GradleJdkResolutionFixture.withGradleProperties(externalProjectPath, sdk) {
      withUntrustedProject(projectFixture.get()) {
        nonblocking.assertSdkInfo(SdkInfo.Undefined, USE_GRADLE_JAVA_HOME)
      }
    }
  }

  @Test
  fun `test nonblocking jdk resolution (gradle local properties)`() {
    val sdk = TestSdkGenerator.createNextSdk()
    nonblocking.assertSdkInfo(SdkInfo.Undefined, USE_GRADLE_LOCAL_JAVA_HOME)
    GradleJdkResolutionFixture.withGradleLocalProperties(externalProjectPath, sdk) {
      nonblocking.assertSdkInfo(sdk.versionString!!, sdk.homePath!!, USE_GRADLE_LOCAL_JAVA_HOME)
    }
  }

  @Test
  fun `test nonblocking jdk resolution (gradle local properties, untrusted project)`() {
    val sdk = TestSdkGenerator.createNextSdk()
    GradleJdkResolutionFixture.withGradleLocalProperties(externalProjectPath, sdk) {
      withUntrustedProject(projectFixture.get()) {
        nonblocking.assertSdkInfo(SdkInfo.Undefined, USE_GRADLE_LOCAL_JAVA_HOME)
      }
    }
  }
}