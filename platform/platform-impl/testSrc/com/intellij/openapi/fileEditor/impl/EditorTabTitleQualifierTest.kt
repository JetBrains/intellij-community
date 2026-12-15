// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.lang.LangBundle
import com.intellij.openapi.fileEditor.workspace.impl.qualifyTabTitles
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class EditorTabTitleQualifierTest {
  @Test
  fun `unique titles stay`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Util.kt", "lib"))

    assertThat(qualify(tabs)).containsExactly("Main.kt", "Util.kt")
  }

  @Test
  fun `one title of two projects gives the project names`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "lib"))

    assertThat(qualify(tabs)).containsExactly(qualified("app"), qualified("lib"))
  }

  @Test
  fun `a tab with no project name keeps its title when another project shares it`() {
    val tabs = listOf(Tab("Main.kt", "files", projectName = null), Tab("Main.kt", "app"))

    assertThat(qualify(tabs)).containsExactly("Main.kt", qualified("app"))
  }

  @Test
  fun `one title of one project stays`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "app"))

    assertThat(qualify(tabs)).containsExactly("Main.kt", "Main.kt")
  }

  @Test
  fun `two tabs of one project and one of another project are all qualified`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "app"), Tab("Main.kt", "lib"))

    assertThat(qualify(tabs)).containsExactly(qualified("app"), qualified("app"), qualified("lib"))
  }

  @Test
  fun `the tabs keep the base title after the tab of the other project leaves`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "app"), Tab("Main.kt", "lib"))
    assertThat(qualify(tabs)).containsExactly(qualified("app"), qualified("app"), qualified("lib"))

    assertThat(qualify(tabs.filter { it.project != "lib" })).containsExactly("Main.kt", "Main.kt")
  }

  @Test
  fun `the qualified text is the text of the bundle`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "lib"))

    assertThat(qualify(tabs).first()).isEqualTo(LangBundle.message("editor.tab.title.qualified", "app", "Main.kt"))
    assertThat(qualify(tabs).first()).isEqualTo("app: Main.kt")
  }

  private fun qualified(project: String): String = LangBundle.message("editor.tab.title.qualified", project, "Main.kt")

  private fun qualify(tabs: List<Tab>): List<String> {
    val texts = qualifyTabTitles(tabs, baseTitle = { it.title }, projectKey = { it.project }, projectName = { it.projectName })
    return tabs.map { texts.getValue(it) }
  }

  /** A tab with no identity of a value, so two tabs with one title and one project stay two keys of the map. */
  private class Tab(val title: String, val project: String, val projectName: String? = project)
}
