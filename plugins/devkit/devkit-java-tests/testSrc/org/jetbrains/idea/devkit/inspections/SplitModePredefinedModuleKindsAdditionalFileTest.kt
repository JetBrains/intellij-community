// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val PREDEFINED_MODULE_KINDS_PROJECT_RELATIVE_PATH =
  "community/plugins/devkit/devkit-core/resources/remotedevInspectionData/PredefinedModuleKinds.json5"

@TestApplication
internal class SplitModePredefinedModuleKindsSourceModeTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val project get() = myFixture.project

  @Test
  fun testProjectPredefinedModuleKindsOverrideBundledListWhenProjectModeEnabled() {
    withPredefinedModuleKindsSourceMode(
      "project",
      """
        [
          // JSON5 project overrides are accepted.
          {kind: 'moduleId', id: 'custom.split.mode.frontend', moduleKind: 'frontend'},
        ]
      """.trimIndent(),
    ) { service ->
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getPredefinedDependencyKind("custom.split.mode.frontend"),
      )
      assertNull(service.getPredefinedDependencyKind("intellij.platform.frontend"))
    }
  }

  @Test
  fun testProjectOrBundledModeFallsBackToBundledListWhenProjectFileIsMissing() {
    withPredefinedModuleKindsSourceMode("project-or-bundled", null) { service ->
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getPredefinedDependencyKind("intellij.platform.frontend"),
      )
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.SHARED,
        service.getPredefinedDependencyKind("intellij.rd.client.baseline"),
      )
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.SHARED,
        service.getPredefinedDependencyKind("intellij.rd.client"),
      )
    }
  }

  @Test
  fun testProjectPredefinedModuleKindsReloadAfterProjectFileChange() {
    withPredefinedModuleKindsSourceMode(
      "project",
      """
        [
          {kind: 'moduleId', id: 'custom.split.mode.frontend', moduleKind: 'frontend'},
        ]
      """.trimIndent(),
    ) { service ->
      assertTrue(service.ensureLoadedBlocking())
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.FRONTEND,
        service.getPredefinedDependencyKind("custom.split.mode.frontend"),
      )
      assertNull(service.getPredefinedDependencyKind("custom.split.mode.backend"))

      createProjectResourceFile(
        project,
        PREDEFINED_MODULE_KINDS_PROJECT_RELATIVE_PATH,
        """
          [
            {kind: 'moduleId', id: 'custom.split.mode.backend', moduleKind: 'backend'},
          ]
        """.trimIndent(),
      )

      assertTrue(service.ensureLoadedBlocking())
      assertNull(service.getPredefinedDependencyKind("custom.split.mode.frontend"))
      assertEquals(
        SplitModeApiRestrictionsService.ModuleKind.BACKEND,
        service.getPredefinedDependencyKind("custom.split.mode.backend"),
      )
    }
  }

  private fun withPredefinedModuleKindsSourceMode(
    sourceMode: String,
    projectFileContent: String?,
    action: (SplitModeApiRestrictionsService) -> Unit,
  ) {
    val projectFile = projectFileContent?.let { createProjectResourceFile(project, PREDEFINED_MODULE_KINDS_PROJECT_RELATIVE_PATH, it) }
    val registryValue = RegistryManager.getInstance().get("devkit.split.mode.analysis.predefined.module.kinds.source")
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
