// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal const val API_RESTRICTIONS_PROJECT_RELATIVE_PATH =
  "community/plugins/devkit/devkit-core/resources/remotedevInspectionData/ApiRestrictions.json5"

@TestApplication
internal class SplitModeApiRestrictionsSourceModeTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val project get() = myFixture.project

  @Test
  fun testProjectApiRestrictionsOverrideBundledListWhenProjectModeEnabled() {
    withApiRestrictionsSourceMode(
      "project",
      """
        [
          {"apiName": "custom.split.mode.api", "targetModules": ["frontend"]}
        ]
      """.trimIndent(),
    ) { service ->
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getCodeApiKind("custom.split.mode.api", null),
      )
      assertNull(service.getCodeApiKind("com.intellij.openapi.wm.ToolWindowFactory", null))
    }
  }

  @Test
  fun testProjectOrBundledModeFallsBackToBundledApiRestrictionsWhenProjectFileIsMissing() {
    withApiRestrictionsSourceMode("project-or-bundled", null) { service ->
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getCodeApiKind("com.intellij.openapi.wm.ToolWindowFactory", null),
      )
    }
  }

  @Test
  fun testProjectApiRestrictionKindCanBeRead() {
    withApiRestrictionsSourceMode(
      "project",
      """
        // Project-mode restrictions may use JSON5 comments.
        [
          {apiName: 'custom.split.mode.ui.api', targetModules: ['frontend'], restrictionKind: 'ui'},
          /* Generic platform APIs may be explicitly marked as non-UI restrictions. */
          {apiName: 'custom.split.mode.generic.api', targetModules: ['frontend'], restrictionKind: 'genericPlatformApi'},
        ]
      """.trimIndent(),
    ) { service ->
      assertEquals(
        SplitModeApiRestrictionsService.ApiRestrictionKind.UI,
        service.getCodeApiRestriction("custom.split.mode.ui.api", null)?.restrictionKind,
      )
      assertEquals(
        SplitModeApiRestrictionsService.ApiRestrictionKind.GENERIC_PLATFORM_API,
        service.getCodeApiRestriction("custom.split.mode.generic.api", null)?.restrictionKind,
      )
    }
  }

  @Test
  fun testProjectApiRestrictionsReloadAfterProjectFileChange() {
    withApiRestrictionsSourceMode(
      "project",
      """
        [
          {"apiName": "custom.split.mode.api.one", "targetModules": ["frontend"]}
        ]
      """.trimIndent(),
    ) { service ->
      assertTrue(service.ensureLoadedBlocking())
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getCodeApiKind("custom.split.mode.api.one", null),
      )
      assertNull(service.getCodeApiKind("custom.split.mode.api.two", null))

      createProjectResourceFile(
        project,
        API_RESTRICTIONS_PROJECT_RELATIVE_PATH,
        """
          [
            {"apiName": "custom.split.mode.api.two", "targetModules": ["backend"]}
          ]
        """.trimIndent(),
      )

      assertTrue(service.ensureLoadedBlocking())
      assertNull(service.getCodeApiKind("custom.split.mode.api.one", null))
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.BACKEND,
        service.getCodeApiKind("custom.split.mode.api.two", null),
      )
    }
  }

  @Test
  fun testBackendBaselineTargetAcceptsBackendBackendBaselineAndMonolithLight() {
    withApiRestrictionsSourceMode(
      "project",
      """
        [
          {"apiName": "custom.split.mode.api", "targetModules": ["backendBaseline"]}
        ]
      """.trimIndent(),
    ) { service ->
      val targetKind = service.getCodeApiKind("custom.split.mode.api", null)!!
      assertEquals(SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE, targetKind)
      assertTrue(targetKind.accepts(SplitModeApiRestrictionsService.ModuleKind.BACKEND))
      assertTrue(targetKind.accepts(SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE))
      assertTrue(targetKind.accepts(SplitModeApiRestrictionsService.ModuleKind.MONOLITH_LIGHT))
      assertFalse(targetKind.accepts(SplitModeApiRestrictionsService.ModuleKind.FRONTEND))
    }
  }

  @Test
  fun testBackendTargetRejectsBackendBaselineAndMonolithLight() {
    val targetKind = SplitModeApiRestrictionsService.ModuleKind.BACKEND
    assertFalse(targetKind.accepts(SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE))
    assertFalse(targetKind.accepts(SplitModeApiRestrictionsService.ModuleKind.MONOLITH_LIGHT))
    assertTrue(SplitModeApiRestrictionsService.ModuleKind.FRONTEND.accepts(SplitModeApiRestrictionsService.ModuleKind.MONOLITH_LIGHT))
    assertTrue(SplitModeApiRestrictionsService.ModuleKind.SHARED.accepts(SplitModeApiRestrictionsService.ModuleKind.MONOLITH_LIGHT))
  }

  @Test
  fun testUnknownTargetIdIsDroppedFromTargetModules() {
    withApiRestrictionsSourceMode(
      "project",
      """
        [
          {"apiName": "custom.split.mode.api", "targetModules": ["backend", "nextKind"]}
        ]
      """.trimIndent(),
    ) { service ->
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.BACKEND,
        service.getCodeApiKind("custom.split.mode.api", null),
      )
    }
  }

  @Test
  fun testEntryWithOnlyUnknownTargetIdsIsSkipped() {
    withApiRestrictionsSourceMode(
      "project",
      """
        [
          {"apiName": "custom.split.mode.api.unknown", "targetModules": ["nextKind"]},
          {"apiName": "custom.split.mode.api.known", "targetModules": ["frontend"]}
        ]
      """.trimIndent(),
    ) { service ->
      assertTrue(service.ensureLoadedBlocking())
      assertNull(service.getCodeApiKind("custom.split.mode.api.unknown", null))
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getCodeApiKind("custom.split.mode.api.known", null),
      )
    }
  }

  private fun withApiRestrictionsSourceMode(
    sourceMode: String,
    projectFileContent: String?,
    action: (SplitModeApiRestrictionsService) -> Unit,
  ) {
    val projectFile = projectFileContent?.let { createProjectResourceFile(project, API_RESTRICTIONS_PROJECT_RELATIVE_PATH, it) }
    val registryValue = RegistryManager.getInstance().get("devkit.split.mode.analysis.api.restrictions.source")
    val previousValue = registryValue.asString()
    try {
      registryValue.setValue(sourceMode)
      val service = SplitModeApiRestrictionsService.getInstance(project)
      service.reloadRestrictionsForTest()
      action(service)
    }
    finally {
      registryValue.setValue(previousValue)
      if (projectFile != null) {
        deleteProjectResourceFile(project, projectFile)
      }
    }
  }
}
