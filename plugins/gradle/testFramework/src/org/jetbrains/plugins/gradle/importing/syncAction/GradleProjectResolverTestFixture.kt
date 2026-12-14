// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleProjectResolverFixtures")

package org.jetbrains.plugins.gradle.importing.syncAction

import com.intellij.gradle.testFramework.importing.GradleImportFailureHandler
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.testFramework.projectInfo.GradleProjectInfo
import com.intellij.gradle.testFramework.projectInfo.GradleProjectInfoAssertions.assertProjectStructure
import com.intellij.gradle.testFramework.projectInfo.initProject
import com.intellij.gradle.testFramework.projectInfo.multiModuleProjectInfo
import com.intellij.gradle.toolingExtension.modelAction.GradleModelFetchPhase
import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.jetbrains.plugins.gradle.util.GradleConstants.SYSTEM_ID

/**
 * Adds the helpers of the JUnit 4 `GradleProjectResolverTestCase`, `GradlePartialSyncTestCase` and `GradlePhasedSyncTestCase`.
 * These bases had no setup of their own.
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleProjectResolverFixture(): TestFixture<GradleProjectResolverTestFixture> =
  testFixture("gradleProjectResolverFixture") {
    val importing = this@gradleProjectResolverFixture.init()
    initialized(GradleProjectResolverTestFixture(importing)) { }
  }

/**
 * Replaces the members of `GradleProjectResolverTestCase`, `GradlePartialSyncTestCase` and `GradlePhasedSyncTestCase`.
 */
class GradleProjectResolverTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  /**
   * Gradle project resolver recreates all extensions for sync.
   * Therefore, this function doesn't allow providing an instance of extension.
   * @see org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil.createProjectResolvers
   */
  fun addProjectResolverExtension(
    projectResolverExtensionClass: Class<out AbstractTestProjectResolverExtension>,
    parentDisposable: Disposable,
    configure: AbstractTestProjectResolverService.() -> Unit,
  ): Unit = importing.project.registerProjectResolverExtension(projectResolverExtensionClass, parentDisposable, configure)

  @JvmOverloads
  fun multiModuleProjectInfo(
    useBuildSrc: Boolean = importing.isGradleAtLeast("8.0"),
    includeProjectsWithDuplicatedNames: Boolean = false,
  ): GradleProjectInfo =
    multiModuleProjectInfo(
      importing.currentGradleVersion,
      relativePath = ".",
      useBuildSrc = useBuildSrc,
      includeProjectsWithDuplicatedNames = includeProjectsWithDuplicatedNames,
    )

  fun initProject(projectInfo: GradleProjectInfo): Unit = runBlocking {
    projectInfo.initProject(importing.projectNioPath)
  }

  fun assertProjectStructure(projectInfo: GradleProjectInfo): Unit =
    assertProjectStructure(importing.project, projectInfo)

  // GradlePartialSyncTestCase

  /** Replaces `GradlePartialSyncTestCase.importProject(importSpec)`. It does not apply the import hooks of the importing fixture. */
  fun importProject(importSpec: ImportSpecBuilder.() -> Unit) {
    val importSpecBuilder = ImportSpecBuilder(importing.project, SYSTEM_ID)
    importSpecBuilder.importSpec()
    importSpecBuilder.use(ProgressExecutionMode.MODAL_SYNC)
    ExternalSystemUtil.refreshProject(importing.projectPath, importSpecBuilder)
  }

  fun getProjectDataStructure(): DataNode<ProjectData> {
    return ExternalSystemApiUtil.findProjectNode(importing.project, SYSTEM_ID, importing.projectPath)!!
  }

  // GradlePhasedSyncTestCase

  /**
   * Replaces `GradlePhasedSyncTestCase.importProject(errorHandler)`.
   * [errorHandler] handles the import failures of this import only.
   */
  fun importProject(errorHandler: (String, String?) -> Unit) {
    val previousHandler = importing.importFailureHandler
    importing.importFailureHandler = GradleImportFailureHandler { _, errorMessage, errorDetails -> errorHandler(errorMessage, errorDetails) }
    try {
      importing.importProject()
    }
    finally {
      importing.importFailureHandler = previousHandler
    }
  }

  companion object {
    @JvmField
    val DEFAULT_MODEL_FETCH_PHASES: List<GradleModelFetchPhase> = listOf(
      GradleModelFetchPhase.PROJECT_MODEL_PHASE,
      GradleModelFetchPhase.PROJECT_SOURCE_SET_PHASE,
      GradleModelFetchPhase.PROJECT_SOURCE_SET_DEPENDENCY_PHASE,
      GradleModelFetchPhase.SCRIPT_MODEL_PHASE,
      GradleModelFetchPhase.ADDITIONAL_MODEL_PHASE,
    )

    @JvmField
    val DEFAULT_PROJECT_LOADED_MODEL_FETCH_PHASES: List<GradleModelFetchPhase> =
      DEFAULT_MODEL_FETCH_PHASES.filterIsInstance<GradleModelFetchPhase.ProjectLoaded>()

    @JvmField
    val DEFAULT_BUILD_FINISHED_MODEL_FETCH_PHASES: List<GradleModelFetchPhase> =
      DEFAULT_MODEL_FETCH_PHASES.filterIsInstance<GradleModelFetchPhase.BuildFinished>()

    @JvmField
    val DEFAULT_SYNC_PHASES: List<GradleSyncPhase> = listOf(
      GradleSyncPhase.INITIAL_PHASE,
      GradleSyncPhase.PROJECT_MODEL_PHASE,
      GradleSyncPhase.SOURCE_SET_MODEL_PHASE,
      GradleSyncPhase.ADDITIONAL_MODEL_PHASE
    )

    @JvmField
    val DEFAULT_STATIC_SYNC_PHASES: List<GradleSyncPhase> =
      DEFAULT_SYNC_PHASES.filterIsInstance<GradleSyncPhase.Static>()

    @JvmField
    val DEFAULT_DYNAMIC_SYNC_PHASES: List<GradleSyncPhase> =
      DEFAULT_SYNC_PHASES.filterIsInstance<GradleSyncPhase.Dynamic>()
  }
}
