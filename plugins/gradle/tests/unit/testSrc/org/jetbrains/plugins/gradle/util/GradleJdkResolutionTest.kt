// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_PROJECT_JDK
import com.intellij.openapi.externalSystem.service.execution.externalSystemJdkFixture
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertUnexpectedSdksRegistration
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.withRegisteredSdks
import com.intellij.platform.externalSystem.testFramework.service.execution.ExternalSystemTestUnknownSdkResolver
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver
import org.jetbrains.plugins.gradle.util.GradleConstants.GRADLE_USER_HOME_ENV_KEY
import org.jetbrains.plugins.gradle.util.GradleJdkResolutionFixture.Companion.withGradleLocalProperties
import org.jetbrains.plugins.gradle.util.GradleJdkResolutionFixture.Companion.withGradleProperties
import org.junit.jupiter.api.Test

@TestApplication
class GradleJdkResolutionTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val jdkFixture = externalSystemJdkFixture(projectFixture)
  private val jdk by jdkFixture
  private val gradle by gradleJdkResolutionFixture(jdkFixture)

  @Test
  fun `test simple gradle jvm resolution`() {
    withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
      gradle.assertGradleJvmSuggestion(expected = USE_GRADLE_JAVA_HOME)
    }
    withGradleLocalProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
      gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
    }
    withRegisteredSdks(gradle.earliestSdk, gradle.latestSdk, gradle.unsupportedSdk) {
      assertUnexpectedSdksRegistration {
        gradle.withGradleLinkedProject(java = gradle.earliestSdk) {
          gradle.assertGradleJvmSuggestion(expected = gradle.earliestSdk)
        }
      }
    }
    withRegisteredSdks(gradle.latestSdk) {
      jdk.withProjectSdk(gradle.latestSdk) {
        gradle.assertGradleJvmSuggestion(expected = USE_PROJECT_JDK)
      }
    }
    jdk.environment.withVariables(JAVA_HOME to gradle.latestSdk.homePath) {
      gradle.assertGradleJvmSuggestion(expected = USE_JAVA_HOME)
    }
    withRegisteredSdks(gradle.earliestSdk, gradle.latestSdk, gradle.unsupportedSdk) {
      assertUnexpectedSdksRegistration {
        gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk)
      }
    }
    gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
  }

  @Test
  fun `test gradle jvm resolution (heuristic suggestion)`() {
    ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_LOCAL_FIX
    gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
    ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_DOWNLOADABLE_FIX
    gradle.assertGradleJvmSuggestion(expected = { TestSdkGenerator.getCurrentSdk() }, expectsSdkRegistration = true)
  }

  @Test
  fun `test gradle jvm resolution (linked project)`() {
    withRegisteredSdks(gradle.earliestSdk, gradle.latestSdk, gradle.unsupportedSdk) {
      gradle.withGradleLinkedProject(java = gradle.earliestSdk) {
        gradle.assertGradleJvmSuggestion(expected = gradle.earliestSdk)
      }
      gradle.withGradleLinkedProject(java = gradle.latestSdk) {
        gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk)
      }
      gradle.withGradleLinkedProject(java = gradle.unsupportedSdk) {
        gradle.assertGradleJvmSuggestion(expected = gradle.unsupportedSdk)
      }
    }
  }

  @Test
  fun `test gradle jvm resolution (project sdk)`() {
    withRegisteredSdks(gradle.earliestSdk) {
      jdk.withProjectSdk(gradle.earliestSdk) {
        gradle.assertGradleJvmSuggestion(expected = USE_PROJECT_JDK)
      }
    }
    withRegisteredSdks(gradle.latestSdk) {
      jdk.withProjectSdk(gradle.latestSdk) {
        gradle.assertGradleJvmSuggestion(expected = USE_PROJECT_JDK)
      }
    }
    withRegisteredSdks(gradle.unsupportedSdk) {
      jdk.withProjectSdk(gradle.unsupportedSdk) {
        gradle.assertGradleJvmSuggestion(expected = USE_PROJECT_JDK)
      }
    }
  }

  @Test
  fun `test gradle jvm resolution (java home)`() {
    jdk.environment.variables(JAVA_HOME to gradle.earliestSdk.homePath)
    gradle.assertGradleJvmSuggestion(expected = USE_JAVA_HOME)
    jdk.environment.variables(JAVA_HOME to gradle.latestSdk.homePath)
    gradle.assertGradleJvmSuggestion(expected = USE_JAVA_HOME)
    jdk.environment.variables(JAVA_HOME to gradle.unsupportedSdk.homePath)
    gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
  }

  @Test
  fun `test gradle jvm resolution (gradle properties)`() {
    withGradleProperties(gradle.externalProjectPath, java = gradle.earliestSdk) {
      gradle.assertGradleJvmSuggestion(expected = USE_GRADLE_JAVA_HOME)
    }
    withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
      gradle.assertGradleJvmSuggestion(expected = USE_GRADLE_JAVA_HOME)
    }
    withGradleProperties(gradle.externalProjectPath, java = gradle.unsupportedSdk) {
      gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
    }
  }

  @Test
  fun `test gradle jvm resolution (gradle properties, untrusted project)`() {
    val project = projectFixture.get()
    jdk.environment.withVariables(JAVA_HOME to gradle.latestSdk.homePath) {
      withGradleProperties(gradle.externalProjectPath, java = gradle.earliestSdk) {
        gradle.assertGradleJvmSuggestion(expected = USE_GRADLE_JAVA_HOME)
        TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
          TrustedProjects.setProjectTrusted(project, false)
          try {
            gradle.assertGradleJvmSuggestion(expected = USE_JAVA_HOME)
          }
          finally {
            TrustedProjects.setProjectTrusted(project, true)
          }
        }
      }
    }
  }

  @Test
  fun `test gradle jvm resolution (gradle local properties)`() {
    withGradleLocalProperties(gradle.externalProjectPath, java = gradle.earliestSdk) {
      gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
    }
    withGradleLocalProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
      gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
    }
    withGradleLocalProperties(gradle.externalProjectPath, java = gradle.unsupportedSdk) {
      gradle.assertGradleJvmSuggestion(expected = gradle.latestSdk, expectsSdkRegistration = true)
    }
  }

  @Test
  fun `test gradle local properties resolution (project properties)`() {
    gradle.assertGradleLocalProperties(java = null)
    withGradleLocalProperties(gradle.externalProjectPath, java = gradle.earliestSdk) {
      gradle.assertGradleLocalProperties(java = gradle.earliestSdk)
    }
    withGradleLocalProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
      gradle.assertGradleLocalProperties(java = gradle.latestSdk)
    }
    withGradleLocalProperties(gradle.externalProjectPath, java = null) {
      gradle.assertGradleLocalProperties(java = null)
    }
  }

  @Test
  fun `test gradle properties resolution (project properties)`() {
    gradle.assertGradleProperties(java = null)
    withGradleProperties(gradle.externalProjectPath, java = gradle.earliestSdk) {
      gradle.assertGradleProperties(java = gradle.earliestSdk)
    }
    withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
      gradle.assertGradleProperties(java = gradle.latestSdk)
    }
    withGradleProperties(gradle.externalProjectPath, java = null) {
      gradle.assertGradleProperties(java = null)
    }
  }

  @Test
  fun `test gradle properties resolution (user_home properties)`() {
    withGradleProperties(gradle.userCache, java = gradle.earliestSdk) {
      gradle.assertGradleProperties(java = gradle.earliestSdk)
      withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = gradle.earliestSdk)
      }
    }
    withGradleProperties(gradle.userCache, java = gradle.latestSdk) {
      gradle.assertGradleProperties(java = gradle.latestSdk)
      withGradleProperties(gradle.externalProjectPath, java = null) {
        gradle.assertGradleProperties(java = gradle.latestSdk)
      }
    }
    withGradleProperties(gradle.userCache, java = null) {
      gradle.assertGradleProperties(java = null)
      withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = gradle.latestSdk)
      }
    }
  }

  @Test
  fun `test gradle properties resolution (GRADLE_USER_HOME properties)`() {
    jdk.environment.variables(GRADLE_USER_HOME_ENV_KEY to gradle.gradleUserHome)
    withGradleProperties(gradle.gradleUserHome, java = gradle.earliestSdk) {
      gradle.assertGradleProperties(java = gradle.earliestSdk)
      withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = gradle.earliestSdk)
      }
    }
    withGradleProperties(gradle.gradleUserHome, java = gradle.latestSdk) {
      gradle.assertGradleProperties(java = gradle.latestSdk)
      withGradleProperties(gradle.externalProjectPath, java = null) {
        gradle.assertGradleProperties(java = gradle.latestSdk)
      }
    }
    withGradleProperties(gradle.gradleUserHome, java = null) {
      gradle.assertGradleProperties(java = null)
      withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = gradle.latestSdk)
      }
    }
  }

  @Test
  fun `test gradle properties resolution (Idea gradle user home properties)`() {
    gradle.withServiceGradleUserHome {
      withGradleProperties(gradle.gradleUserHome, java = gradle.earliestSdk) {
        gradle.assertGradleProperties(java = gradle.earliestSdk)
        withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
          gradle.assertGradleProperties(java = gradle.earliestSdk)
        }
      }
      withGradleProperties(gradle.gradleUserHome, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = gradle.latestSdk)
        withGradleProperties(gradle.externalProjectPath, java = null) {
          gradle.assertGradleProperties(java = gradle.latestSdk)
        }
      }
      withGradleProperties(gradle.gradleUserHome, java = null) {
        gradle.assertGradleProperties(java = null)
        withGradleProperties(gradle.externalProjectPath, java = gradle.latestSdk) {
          gradle.assertGradleProperties(java = gradle.latestSdk)
        }
      }
    }
  }

  @Test
  fun `test gradle properties resolution (GRADLE_USER_HOME overrides user_home)`() {
    jdk.environment.variables(GRADLE_USER_HOME_ENV_KEY to gradle.gradleUserHome)
    withGradleProperties(gradle.gradleUserHome, java = gradle.earliestSdk) {
      withGradleProperties(gradle.userCache, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = gradle.earliestSdk)
      }
    }
    withGradleProperties(gradle.gradleUserHome, java = null) {
      withGradleProperties(gradle.userCache, java = gradle.latestSdk) {
        gradle.assertGradleProperties(java = null)
      }
    }
  }
}