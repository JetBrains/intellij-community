// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.JAVA_HOME
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertNewlyRegisteredSdks
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertUnexpectedSdksRegistration
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.withRegisteredSdks
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleProjectSdkResolverTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion, GradleProjectSdkResolverTestFixture.IMPORTING_OPTIONS)
  private val sdkResolver by importingFixture.gradleProjectSdkResolverFixture()

  @Test
  @Disabled("IDEA-369675")
  fun `test setup of project sdk for newly opened project`(): Unit = runBlocking {
    val jdk = sdkResolver.resolveRealTestSdk()
    sdkResolver.createGradleSubProject()

    sdkResolver.environment.withVariables(JAVA_HOME to jdk.homePath) {
      withRegisteredSdks(jdk) {
        assertUnexpectedSdksRegistration {
          sdkResolver.loadProject()
          sdkResolver.assertSdks(jdk, "project", "project.main", "project.test")
        }
      }
    }
  }

  @Test
  @Disabled("IDEA-369675")
  fun `test setup of project sdk for newly opened project in clean IDEA`(): Unit = runBlocking {
    val jdk = sdkResolver.resolveRealTestSdk()
    sdkResolver.createGradleSubProject()

    sdkResolver.environment.withVariables(JAVA_HOME to jdk.homePath) {
      assertUnexpectedSdksRegistration {
        assertNewlyRegisteredSdks({ jdk }, isAssertSdkName = false) {
          sdkResolver.loadProject()
          sdkResolver.assertSdks(jdk, "project", "project.main", "project.test", isAssertSdkName = false)
        }
      }
    }
  }

  @Test
  @Disabled("IDEA-369675")
  fun `test project-module sdk replacing`(): Unit = runBlocking {
    val jdk = sdkResolver.resolveRealTestSdk()
    val sdk = TestSdkGenerator.createNextSdk()
    sdkResolver.createGradleSubProject()

    sdkResolver.environment.withVariables(JAVA_HOME to jdk.homePath) {
      withRegisteredSdks(jdk, sdk) {
        assertUnexpectedSdksRegistration {
          sdkResolver.loadProject()
          sdkResolver.assertSdks(jdk, "project", "project.main", "project.test")

          sdkResolver.withProjectSdk(sdk) {
            sdkResolver.assertSdks(sdk, "project", "project.main", "project.test")

            sdkResolver.reloadProject()
            sdkResolver.assertProjectSdk(sdk) // Bug IDEA-258496 should be Gradle JVM (jdk)
            sdkResolver.assertModuleSdks(jdk, "project", "project.main", "project.test")
          }
        }
      }
    }
  }

  @Test
  @TargetVersions("8.8+")
  @Disabled("IDEA-369675")
  fun `test project using Daemon Jvm criteria`(): Unit = runBlocking {
    val jdk = sdkResolver.resolveRealTestSdk()
    val sdk = TestSdkGenerator.createNextSdk()
    sdkResolver.createGradleSubProject()
    sdkResolver.createDaemonJvmPropertiesFile(jdk)

    sdkResolver.environment.withVariables(JAVA_HOME to sdk.homePath) {
      withRegisteredSdks(jdk, sdk) {
        assertUnexpectedSdksRegistration {
          sdkResolver.loadProject()
          sdkResolver.assertSdks(jdk, "project", "project.main", "project.test")
        }
      }
    }
  }
}