// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.extensions

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionPopupMenu
import com.intellij.openapi.actionSystem.ex.ActionManagerEx
import com.intellij.openapi.actionSystem.ex.ActionPopupMenuListener
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCommandWorkingDirectoryPaths
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownRunnerContext
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Point
import javax.swing.JPanel

@TestApplication
class MarkdownCommandWorkingDirectoryTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @TestDisposable
  lateinit var disposable: Disposable

  private val project get() = projectFixture.get()
  private val popups = mutableListOf<ActionPopupMenu>()

  @BeforeEach
  fun setUp() {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = null
    ActionManagerEx.getInstanceEx().addActionPopupMenuListener(object : ActionPopupMenuListener {
      override fun actionPopupMenuCreated(menu: ActionPopupMenu) {
        popups += menu
      }
    }, disposable)
  }

  @AfterEach
  fun tearDown() {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = null
  }

  @Test
  fun `the common project and file directory is the working directory without a menu`(): Unit = timeoutRunBlocking {
    val directories = mutableListOf<String>()

    withContext(Dispatchers.EDT) {
      context(projectDirectory = "/project", fileDirectory = "/project").withWorkingDirectory(project) { directories += it }
    }

    assertEquals(listOf("/project"), directories)
    assertEquals(emptyList<ActionPopupMenu>(), popups)
    assertNull(MarkdownSettings.getInstance().useFileDirectoryForCommands)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `different directories without a saved choice show a menu that saves the choice`(useFileDirectory: Boolean): Unit = timeoutRunBlocking {
    val directories = mutableListOf<String>()

    withContext(Dispatchers.EDT) {
      context(projectDirectory = "/project", fileDirectory = "/project/docs").withWorkingDirectory(project) { directories += it }
      val menu = popups.single()
      try {
        val choices = menu.actionGroup.getChildren(null)
        assertEquals(
          listOf("Run from Project Root Directory", "Run from Parent Directory of Current File (/docs)"),
          choices.map { it.templatePresentation.text },
        )
        assertEquals(emptyList<String>(), directories, "The run waits for the choice of the user")
        assertNull(MarkdownSettings.getInstance().useFileDirectoryForCommands)

        val choice = choices[if (useFileDirectory) 1 else 0]
        choice.actionPerformed(TestActionEvent.createTestEvent(choice))
      }
      finally {
        menu.component.isVisible = false
      }
    }

    assertEquals(listOf(if (useFileDirectory) "/project/docs" else "/project"), directories)
    assertEquals(useFileDirectory, MarkdownSettings.getInstance().useFileDirectoryForCommands)
  }

  private fun context(projectDirectory: String, fileDirectory: String): MarkdownRunnerContext = MarkdownRunnerContext(
    sourceFileUrl = "file://$fileDirectory/README.md",
    showTargetChooser = false,
    component = PopupAnchor(),
    x = 0,
    y = 0,
    workingDirectoryPaths = MarkdownCommandWorkingDirectoryPaths(projectDirectory, fileDirectory, "/docs"),
    fenceLanguage = "bash",
  )

  /** The menu opens only on a component on the screen. */
  private class PopupAnchor : JPanel() {
    override fun isShowing(): Boolean = true

    override fun getLocationOnScreen(): Point = Point()
  }
}