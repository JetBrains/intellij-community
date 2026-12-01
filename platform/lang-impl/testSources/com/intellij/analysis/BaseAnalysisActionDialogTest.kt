// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.analysis

import com.intellij.find.FindUsagesSettings
import com.intellij.find.findUsages.FindUsagesOptions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Disposer
import com.intellij.psi.search.ProjectScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class BaseAnalysisActionDialogTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun `the whole project is saved as the project scope of Find Usages`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val settings = FindUsagesSettings.getInstance()
    val nameBefore = settings.defaultScopeName
    try {
      val wholeProject = AnalysisScope(project)
      withContext(Dispatchers.EDT) {
        val items = BaseAnalysisActionDialog.standardItems(project, wholeProject, null, null)
        val dialog = BaseAnalysisActionDialog("Inspect Code", "Scope", project, items, AnalysisUIOptions(), true)
        try {
          assertThat(dialog.getScope(wholeProject).scopeType).isEqualTo(AnalysisScope.PROJECT)
        }
        finally {
          Disposer.dispose(dialog.disposable)
        }
      }

      val savedName = settings.defaultScopeName
      assertThat(savedName).isEqualTo(ProjectScope.getProjectFilesScopeName())
      // The display name of the analysis scope is the name of no search scope, so a lookup by it gives a fallback only.
      assertThat(savedName).isNotEqualTo(wholeProject.displayName)
      val scope = readAction { FindUsagesOptions.findScopeByName(project, null, savedName) }
      assertThat(scope).isEqualTo(ProjectScope.getProjectScope(project))
    }
    finally {
      settings.defaultScopeName = nameBefore
    }
  }
}
