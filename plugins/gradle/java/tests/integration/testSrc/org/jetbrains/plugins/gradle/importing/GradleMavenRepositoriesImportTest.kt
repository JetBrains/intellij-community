// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.jarRepository.RemoteRepositoriesConfiguration
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleMavenRepositoriesImportTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test maven repositories imported`() {
    importing.currentExternalProjectSettings.isResolveExternalAnnotations = true
    try {
      importing.importProject("""
      |repositories {
      |  maven {
      |    name = "test"
      |    url = "https://example.org/repo"
      |  }
      |}
      |
    """.trimMargin())

      val repositoriesConfiguration = RemoteRepositoriesConfiguration.getInstance(importing.project)

      val expectedUrl = "https://example.org/repo"

      assertThat(repositoriesConfiguration.repositories).contains(RemoteRepositoryDescription("test", "test", expectedUrl))
    } finally {
      importing.currentExternalProjectSettings.isResolveExternalAnnotations = false
    }
  }

}
