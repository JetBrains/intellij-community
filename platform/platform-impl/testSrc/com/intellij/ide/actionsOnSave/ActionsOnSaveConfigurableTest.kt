// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actionsOnSave

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class ActionsOnSaveConfigurableTest {
  private companion object {
    val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `prepareInBackground preloads the stored state of the providers`(@TestDisposable disposable: Disposable) {
    val provider = RecordingProvider()
    ExtensionTestUtil.maskExtensions(ActionOnSaveInfoProvider.EP_NAME, listOf(provider), disposable)

    ActionsOnSaveConfigurable(project).prepareInBackground()

    assertEquals(listOf(project), provider.preloadedProjects)
  }

  private class RecordingProvider : ActionOnSaveInfoProvider() {
    val preloadedProjects = mutableListOf<Project>()

    override fun getActionOnSaveInfos(context: ActionOnSaveContext): Collection<ActionOnSaveInfo> = emptyList()

    override fun preloadStoredState(project: Project) {
      preloadedProjects += project
    }
  }
}
