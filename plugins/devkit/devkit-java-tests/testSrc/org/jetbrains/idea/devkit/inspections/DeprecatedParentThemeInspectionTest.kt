// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.idea.devkit.themes.DeprecatedParentThemeInspection
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
class DeprecatedParentThemeInspectionTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture()
  }

  private val myFixture by lightJavaCodeInsightFixture(projectFixture)

  @BeforeEach
  fun enableInspection() {
    myFixture.enableInspections(DeprecatedParentThemeInspection::class.java)
  }

  @Test
  fun `the fix sets Islands Dark for a dark theme`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "dark": true,
        "parentTheme": <error descr="${message("ExperimentalDark", "Islands Dark")}">"Experimental<caret>Dark"</error>
      }
    """.trimIndent())
    myFixture.checkHighlighting()

    applyFix("Inherit from 'Islands Dark'", """
      {
        "name": "Test Theme",
        "dark": true,
        "parentTheme": "Islands Dark"
      }
    """.trimIndent())
  }

  @Test
  fun `the fix sets Islands Light for a light theme`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "dark": false,
        "parentTheme": <error descr="${message("ExperimentalLightWithLightHeader", "Islands Light")}">"ExperimentalLight<caret>WithLightHeader"</error>
      }
    """.trimIndent())
    myFixture.checkHighlighting()

    applyFix("Inherit from 'Islands Light'", """
      {
        "name": "Test Theme",
        "dark": false,
        "parentTheme": "Islands Light"
      }
    """.trimIndent())
  }

  @Test
  fun `the fix sets Islands Darcula for a dark theme that inherits from Darcula`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "dark": true,
        "parentTheme": <error descr="${message("Darcula", "Islands Darcula")}">"Dar<caret>cula"</error>
      }
    """.trimIndent())
    myFixture.checkHighlighting()

    applyFix("Inherit from 'Islands Darcula'", """
      {
        "name": "Test Theme",
        "dark": true,
        "parentTheme": "Islands Darcula"
      }
    """.trimIndent())
  }

  @Test
  fun `a theme without the dark key is a light theme`() {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "parentTheme": <error descr="${message("IntelliJ", "Islands Light")}">"IntelliJ"</error>
      }
    """.trimIndent())
    myFixture.checkHighlighting()
  }

  @ParameterizedTest
  @CsvSource(
    "ExperimentalDark, true, Islands Dark",
    "ExperimentalLight, true, Islands Dark",
    "ExperimentalLight, false, Islands Light",
    "ExperimentalLightWithLightHeader, false, Islands Light",
    "IntelliJ, false, Islands Light",
    "JetBrainsLightTheme, false, Islands Light",
    "Darcula, true, Islands Darcula",
    "Darcula, false, Islands Light",
  )
  fun `a bundled non-Islands parent theme is deprecated`(parentThemeId: String, isDark: Boolean, islandsThemeId: String) {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "dark": $isDark,
        "parentTheme": <error descr="${message(parentThemeId, islandsThemeId)}">"$parentThemeId"</error>
      }
    """.trimIndent())
    myFixture.checkHighlighting()
  }

  @ParameterizedTest
  @ValueSource(strings = ["Islands Dark", "Islands Light", "Islands Darcula", "JetBrainsHighContrastTheme", "My Base Theme"])
  fun `an Islands or custom parent theme is valid`(parentThemeId: String) {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "dark": true,
        "parentTheme": "$parentThemeId"
      }
    """.trimIndent())
    myFixture.checkHighlighting()
  }

  @Test
  fun `a nested parentTheme key is not checked`() {
    myFixture.configureByText("test.theme.json", """
      {
        "name": "Test Theme",
        "parentTheme": "Islands Light",
        "ui": {
          "parentTheme": "ExperimentalLight"
        }
      }
    """.trimIndent())
    myFixture.checkHighlighting()
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "resources/"])
  fun `a theme of the classic UI is not checked`(resourceRoot: String) {
    myFixture.addFileToProject("META-INF/plugin.xml", """
      <idea-plugin>
        <id>test.plugin</id>

        <extensionPoints>
          <extensionPoint qualifiedName="com.intellij.themeProvider" interface="com.intellij.ide.ui.LafManagerListener"/>
        </extensionPoints>

        <extensions defaultExtensionNs="com.intellij">
          <themeProvider id="ClassicTheme" path="/themes/classic.theme.json" targetUi="classic"/>
          <themeProvider id="NewTheme" path="/themes/new.theme.json" targetUi="new"/>
        </extensions>
      </idea-plugin>
    """.trimIndent())
    val classicTheme = myFixture.addFileToProject("${resourceRoot}themes/classic.theme.json", """
      {
        "name": "Classic Theme",
        "dark": true,
        "parentTheme": "Darcula"
      }
    """.trimIndent())
    val newTheme = myFixture.addFileToProject("${resourceRoot}themes/new.theme.json", """
      {
        "name": "New Theme",
        "dark": true,
        "parentTheme": <error descr="${message("Darcula", "Islands Darcula")}">"Darcula"</error>
      }
    """.trimIndent())

    if (resourceRoot.isNotEmpty()) {
      PsiTestUtil.addSourceRoot(myFixture.module, classicTheme.virtualFile.parent.parent, JavaResourceRootType.RESOURCE)
    }
    myFixture.configureFromExistingVirtualFile(classicTheme.virtualFile)
    myFixture.checkHighlighting()
    myFixture.configureFromExistingVirtualFile(newTheme.virtualFile)
    myFixture.checkHighlighting()
  }

  @Test
  fun `a theme of the IntelliJ project is not checked`() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.project, true)
    try {
      myFixture.configureByText("test.theme.json", """
        {
          "name": "Test Theme",
          "dark": true,
          "parentTheme": "ExperimentalDark"
        }
      """.trimIndent())
      myFixture.checkHighlighting()
    }
    finally {
      IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.project, false)
    }
  }

  private suspend fun applyFix(fixName: String, expectedText: String) {
    val intention = myFixture.getAvailableIntention(fixName)
    assertNotNull(intention, fixName)
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(intention!!)
      myFixture.checkResult(expectedText)
    }
  }

  private fun message(parentThemeId: String, islandsThemeId: String): String =
    "'$parentThemeId' is deprecated. Inherit from '$islandsThemeId' instead. Refer to the Plugin SDK guidelines for supporting Islands themes."
}
