// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.service.project.data

import com.intellij.externalSystem.MavenRepositoryData
import com.intellij.jarRepository.RemoteRepositoriesConfiguration
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.application.EDT
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class MavenRepositoriesDataServiceTest {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project: Project by projectFixture

  private lateinit var myModelsProvider: IdeModifiableModelsProvider

  @BeforeEach
  fun setUp() {
    myModelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
  }

  @AfterEach
  fun tearDown() {
    val repositoriesConfiguration = RemoteRepositoriesConfiguration.getInstance(project)
    repositoriesConfiguration.resetToDefault()
    timeoutRunBlocking { withContext(Dispatchers.EDT) { myModelsProvider.dispose() } }
  }

  @Test
  fun testMavenRepositoriesDataApplied() {
    val service = MavenRepositoriesDataService()
    val imported = mutableSetOf(DataNode(MavenRepositoryData.KEY,
                                         MavenRepositoryData(GradleConstants.SYSTEM_ID, "repoName", "repoUrl"),
                                         null))

    service.onSuccessImport(imported, null, project, myModelsProvider)

    val repositories = RemoteRepositoriesConfiguration.getInstance(project).repositories

    assertThat(repositories).contains(RemoteRepositoryDescription("repoName", "repoName", "repoUrl"))
  }

  @Test
  fun testMavenRepositoriesDataDeduplicatedByUrl() {
    val service = MavenRepositoriesDataService()
    val instance = RemoteRepositoriesConfiguration.getInstance(project)
    instance.repositories = listOf(RemoteRepositoryDescription("repoId_original", "repoName_original", "repoUrl"))

    val imported = mutableSetOf(DataNode(MavenRepositoryData.KEY,
                                         MavenRepositoryData(GradleConstants.SYSTEM_ID, "repoName", "repoUrl"),
                                         null))

    service.onSuccessImport(imported, null, project, myModelsProvider)

    val repositories = instance.repositories

    assertThat(repositories).hasSize(1)
    assertThat(repositories).contains(RemoteRepositoryDescription("repoId_original", "repoName_original", "repoUrl"))
  }
}