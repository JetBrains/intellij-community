// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeQodanaInspectionScopeLimiter
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val QODANA_ANALYSIS_SCOPE_PROJECT_RELATIVE_PATH =
  "community/plugins/devkit/devkit-core/resources/remotedevInspectionData/SplitModeQodanaAnalysisScope.json"

@TestApplication
internal class SplitModeInspectionScopeLimiterTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val project get() = myFixture.project

  @Test
  fun testDisabledLimiterAllowsFileOutsideConfiguredModules() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")

    withQodanaAnalysisScopeLimiter(false, "project", """{ "moduleNames": ["other.module"] }""") {
      runReadActionBlocking {
        assertTrue(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterAllowsConfiguredModule() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")
    val moduleName = getModuleName(file)

    withQodanaAnalysisScopeLimiter(true, "project", """{ "moduleNames": ["$moduleName"] }""") {
      runReadActionBlocking {
        assertTrue(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterRejectsFileOutsideConfiguredModules() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")

    withQodanaAnalysisScopeLimiter(true, "project", """{ "moduleNames": ["other.module"] }""") {
      runReadActionBlocking {
        assertFalse(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterRejectsIgnoredModule() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")
    val moduleName = getModuleName(file)

    withQodanaAnalysisScopeLimiter(true, "project", """{ "ignoredModules": ["$moduleName"] }""") {
      runReadActionBlocking {
        assertFalse(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterAllowsModuleOutsideIgnoredModules() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")

    withQodanaAnalysisScopeLimiter(true, "project", """{ "ignoredModules": ["other.module"] }""") {
      runReadActionBlocking {
        assertTrue(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterAllowsAllModulesWhenScopeFileContainsBothAllowedAndIgnoredModules() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")
    val moduleName = getModuleName(file)

    withQodanaAnalysisScopeLimiter(true, "project", """{ "moduleNames": ["other.module"], "ignoredModules": ["$moduleName"] }""") {
      runReadActionBlocking {
        assertTrue(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterUsesProjectScopeFileInProjectOrBundledMode() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")
    val moduleName = getModuleName(file)

    withQodanaAnalysisScopeLimiter(true, "project-or-bundled", """{ "moduleNames": ["$moduleName"] }""") {
      runReadActionBlocking {
        assertTrue(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  @Test
  fun testEnabledLimiterAllowsAllModulesWhenScopeIsEmpty() {
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "text")

    withQodanaAnalysisScopeLimiter(true, "project", null) {
      runReadActionBlocking {
        assertTrue(SplitModeQodanaInspectionScopeLimiter.getInstance(project).shouldInspectFileInQodanaMode(file))
      }
    }
  }

  private fun withQodanaAnalysisScopeLimiter(
    enabled: Boolean,
    sourceMode: String,
    @Language("JSON") projectScopeJson: String?,
    action: () -> Unit,
  ) {
    val projectScopeFile = projectScopeJson?.let { createProjectResourceFile(project, QODANA_ANALYSIS_SCOPE_PROJECT_RELATIVE_PATH, it) }
    val enabledRegistryValue = Registry.get("devkit.split.mode.qodana.analysis.scope.limiter.enabled")
    val sourceModeRegistryValue = RegistryManager.getInstance().get("devkit.split.mode.qodana.analysis.scope.source")
    val previousSourceMode = sourceModeRegistryValue.asString()
    try {
      enabledRegistryValue.setValue(enabled)
      sourceModeRegistryValue.setValue(sourceMode)
      SplitModeQodanaInspectionScopeLimiter.getInstance(project).reloadScopeForTest()
      action()
    }
    finally {
      enabledRegistryValue.setValue(false)
      sourceModeRegistryValue.setValue(previousSourceMode)
      if (projectScopeFile != null) {
        deleteProjectResourceFile(project, projectScopeFile)
      }
      SplitModeQodanaInspectionScopeLimiter.getInstance(project).reloadScopeForTest()
    }
  }

  private fun getModuleName(file: PsiFile): String {
    return runReadActionBlocking {
      ModuleUtilCore.findModuleForPsiElement(file)!!.name
    }
  }
}
