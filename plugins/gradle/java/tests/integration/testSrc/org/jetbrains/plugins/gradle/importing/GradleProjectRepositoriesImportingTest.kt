// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.project.repository.FileRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.ProjectRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.UrlRepositoryData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.net.URI

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleProjectRepositoriesImportingTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  private companion object {
    const val MAVEN_REPO_NAME = "mavenRepositoryWithoutAuthentication"
    const val IVY_REPO_NAME = "ivyRepository"
    const val MAVEN_CENTRAL_REPO_NAME = "MavenRepo"
    const val FLAT_FILE_REPO_NAME = "flatFileRepository"
    const val IVY_REPO_WITHOUT_URL_NAME = "ivyRepositoryWithoutUrl"

    const val MAVEN_REPO_DECLARATION = """
      maven { 
        name = '$MAVEN_REPO_NAME'
        url = file('$MAVEN_REPO_NAME') 
      }
      """
    const val IVY_REPO_DECLARATION = """
      ivy { 
        name = '$IVY_REPO_NAME'
        url = file('$IVY_REPO_NAME') 
      } 
      """
    const val FLAT_FILE_REPO_DECLARATION = """
      flatDir {       
        name = '$FLAT_FILE_REPO_NAME'
        dirs '$FLAT_FILE_REPO_NAME'
      }
      """
    const val IVY_REPO_WITHOUT_URL_NAME_DECLARATION = """
      ivy {
        name = "$IVY_REPO_WITHOUT_URL_NAME"
        artifactPattern '[organisation]/[artifact]-[revision](-[classifier]).[ext]'
        ivyPattern '[organisation]/[module]-[revision].xml'
        content {
          includeGroup 'org.example'
        }
      }
      """
    const val MAVEN_CENTRAL_REPO_DECLARATION = "mavenCentral()"
  }

  @Test
  fun testUrlProjectRepositoriesWithoutUrlAreRecognised() {
    importing.createBuildFile {
      withJavaPlugin()
      addRepository(IVY_REPO_WITHOUT_URL_NAME_DECLARATION)
    }

    importing.importProject()

    val repositories = ExternalSystemApiUtil.getChildren(
      ExternalSystemApiUtil.findProjectNode(importing.project, GradleConstants.SYSTEM_ID, importing.projectPath)!!,
      ProjectRepositoryData.KEY
    )
      .map { it.data }
      .associateBy { it.name }
    assertEquals(1, repositories.size)

    repositories.getUrlRepository(IVY_REPO_WITHOUT_URL_NAME).run {
      assertEquals(UrlRepositoryData.Type.IVY, type)
      assertNull(url)
    }
  }

  @Test
  fun testAllProjectRepositoriesAreRecognised() {
    importing.createBuildFile {
      withJavaPlugin()
      addRepository(MAVEN_REPO_DECLARATION)
      addRepository(IVY_REPO_DECLARATION)
      addRepository(FLAT_FILE_REPO_DECLARATION)
      addRepository(MAVEN_CENTRAL_REPO_DECLARATION)
    }

    importing.importProject()

    val repositories = ExternalSystemApiUtil.getChildren(
      ExternalSystemApiUtil.findProjectNode(importing.project, GradleConstants.SYSTEM_ID, importing.projectPath)!!,
      ProjectRepositoryData.KEY
    )
      .map { it.data }
      .associateBy { it.name }
    assertEquals(4, repositories.size)

    repositories.getUrlRepository(MAVEN_REPO_NAME).run {
      assertEquals(UrlRepositoryData.Type.MAVEN, type)
      assertRepositoryPath()
    }

    repositories.getUrlRepository(IVY_REPO_NAME).run {
      assertEquals(UrlRepositoryData.Type.IVY, type)
      assertRepositoryPath()
    }

    repositories.getUrlRepository(MAVEN_CENTRAL_REPO_NAME).run {
      assertEquals(UrlRepositoryData.Type.MAVEN, type)
    }

    repositories.getFileRepository(FLAT_FILE_REPO_NAME).run {
      assertEquals(1, files.size)
      assertTrue(files.contains(importing.projectRoot.toNioPath().resolve(FLAT_FILE_REPO_NAME).toString()))
    }
  }

  private fun UrlRepositoryData.assertRepositoryPath() {
    val expectedRepoLocation = importing.projectRoot.toNioPath().resolve(name)
    // Gradle generates a non-standard URL with "null" authority section resulting in single slash in front of a path on Windows
    val expected = URI("file", null, expectedRepoLocation.toUri().path, null).toString()
    assertEquals(expected, url)
  }

  private fun Map<String, ProjectRepositoryData>.getUrlRepository(name: String): UrlRepositoryData {
    val repository = get(name)
    assertInstanceOf(UrlRepositoryData::class.java, repository)
    return repository as UrlRepositoryData
  }

  private fun Map<String, ProjectRepositoryData>.getFileRepository(name: String): FileRepositoryData {
    val repository = get(name)
    assertInstanceOf(FileRepositoryData::class.java, repository)
    return repository as FileRepositoryData
  }
}