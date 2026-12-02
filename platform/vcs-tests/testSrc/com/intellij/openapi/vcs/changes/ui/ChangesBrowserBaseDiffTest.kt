// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.LocalFilePath
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.CurrentContentRevision
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class ChangesBrowserBaseDiffTest {
  private val project: Project get() = projectFixture.get()

  @Test
  fun `a browser of a change can show its diff`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val change = Change(null, CurrentContentRevision(LocalFilePath("/ChangesBrowserBaseDiffTest/file.txt", false)))

    val browser = SimpleChangesBrowser(project, listOf(change))

    assertTrue(browser.canShowDiff())
  }

  private companion object {
    val projectFixture = projectFixture()
  }
}
