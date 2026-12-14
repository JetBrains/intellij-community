// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.action.ImportProjectFromScriptAction
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleImportActionTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test fun `check action not visible if not build script`() {
    val virtualFile = importing.createProjectSubFile("some.txt")

    val action = ImportProjectFromScriptAction()
    val defaultContext = DataManager.getInstance().dataContext
    val actionEvent = AnActionEvent.createFromDataContext(
      "ProjectViewPopup", null, CustomizedDataContext.withSnapshot(defaultContext) { sink ->
      sink[CommonDataKeys.PROJECT] = importing.project
      sink[CommonDataKeys.VIRTUAL_FILE] = virtualFile
    })

    action.update(actionEvent)
    assertFalse(actionEvent.presentation.isVisible)
  }


  @Test
  fun `check action visibility for imported project`() {

    val config = importing.createProjectConfig(importing.injectRepo("apply plugin: 'java'"))

    val action = ImportProjectFromScriptAction()
    val defaultContext = DataManager.getInstance().dataContext
    val actionEvent = AnActionEvent.createFromDataContext(
      "ProjectViewPopup", null, CustomizedDataContext.withSnapshot(defaultContext) { sink ->
      sink[CommonDataKeys.PROJECT] = importing.project
      sink[CommonDataKeys.VIRTUAL_FILE] = config
    })

    action.update(actionEvent)
    assertTrue(actionEvent.presentation.isVisible, "Action should be visible if project is not imported")

    importing.importProject()

    action.update(actionEvent)
    assertFalse(actionEvent.presentation.isVisible, "Action should not be visible for imported project")
  }
}
