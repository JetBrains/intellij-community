// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.ColorHexUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

@TestApplication
class ProjectWindowCustomizerServiceTest {
  private val pathFixture = tempPathFixture()
  private val projectFixture = projectFixture(pathFixture, openAfterCreation = true)

  private val project get() = projectFixture.get()
  private val service get() = ProjectWindowCustomizerService.getInstance()

  @Test
  fun `the first setup sets the main color of the custom icon as the project color`(): Unit = timeoutRunBlocking {
    addRedCustomIcon()

    withContext(Dispatchers.UI) {
      service.setupWorkspaceStorage(project)
    }
    service.awaitIconColorUpdate(project)

    val state = ProjectColorInfoManager.getInstance(project).state
    val color = ColorHexUtil.fromHex(checkNotNull(state.customColor))
    assertThat(listOf(color.red, color.green, color.blue)).containsExactly(255, 0, 0)
    assertThat(state.fromUser).isFalse()
  }

  @Test
  fun `the custom icon color does not replace a user color from the time of the icon check`(): Unit = timeoutRunBlocking {
    addRedCustomIcon()

    withContext(Dispatchers.UI) {
      service.setupWorkspaceStorage(project)
      service.setAssociatedColorsIndex(project, 5)
    }
    service.awaitIconColorUpdate(project)

    assertThat(ProjectColorInfoManager.getInstance(project).state)
      .isEqualTo(ProjectColorInfo(customColor = null, associatedIndex = 5, fromUser = true))
  }

  @Test
  fun `the setup without a custom icon keeps the generated color index`(): Unit = timeoutRunBlocking {
    val state = withContext(Dispatchers.UI) {
      service.setupWorkspaceStorage(project)
      ProjectColorInfoManager.getInstance(project).state
    }
    service.awaitIconColorUpdate(project)

    assertThat(ProjectColorInfoManager.getInstance(project).state).isSameAs(state)
    assertThat(state.customColor).isNull()
    assertThat(state.associatedIndex).isNotNull()
    assertThat(state.fromUser).isFalse()
  }

  private fun addRedCustomIcon() {
    pathFixture.get().resolve(".idea").createDirectories().resolve("icon.svg").writeText(
      """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16"><rect width="16" height="16" fill="#FF0000"/></svg>"""
    )
  }
}
