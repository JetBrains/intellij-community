// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions.runAnything.activity

import com.intellij.ide.ReopenProjectAction
import com.intellij.ide.actions.runAnything.items.RunAnythingItemBase
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The item of a recent project in Run Anything shows the path of the project, unless the project has no path to display. */
@TestApplication
internal class RunAnythingRecentProjectProviderTest {
  @Test
  fun `the item of a recent project shows its path`() {
    val item = itemOf(ReopenProjectAction(PROJECT_PATH, "name", "Shown Name"))

    assertThat(item.description).isEqualTo(FileUtil.toSystemDependentName(PROJECT_PATH))
  }

  @Test
  fun `the item of a recent project with no path to display shows no path`() {
    val action = object : ReopenProjectAction(PROJECT_PATH, "name", "Shown Name") {
      override val projectPathToDisplay: String?
        get() = null
    }

    assertThat(itemOf(action).description).isNull()
    assertThat(action.projectPath).isEqualTo(PROJECT_PATH)
  }

  private fun itemOf(action: ReopenProjectAction): RunAnythingItemBase =
    RunAnythingRecentProjectProvider().getMainListItem(DataContext.EMPTY_CONTEXT, action) as RunAnythingItemBase
}

private const val PROJECT_PATH = "/no/such/place/secret-directory"
