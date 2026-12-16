// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.fileEditor.workspace.impl.tabTitleQualifiers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class EditorTabTitleQualifierTest {
  @Test
  fun `unique titles get no qualifier`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Util.kt", "lib"))

    assertThat(qualifiers(tabs)).containsExactly(null, null)
  }

  @Test
  fun `one title of two projects gives the project names`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "lib"))

    assertThat(qualifiers(tabs)).containsExactly("app", "lib")
  }

  @Test
  fun `a tab with no project name gets no qualifier when another project shares its title`() {
    val tabs = listOf(Tab("Main.kt", "files", projectName = null), Tab("Main.kt", "app"))

    assertThat(qualifiers(tabs)).containsExactly(null, "app")
  }

  @Test
  fun `one title of one project gets no qualifier`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "app"))

    assertThat(qualifiers(tabs)).containsExactly(null, null)
  }

  @Test
  fun `two tabs of one project and one of another project are all qualified`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "app"), Tab("Main.kt", "lib"))

    assertThat(qualifiers(tabs)).containsExactly("app", "app", "lib")
  }

  @Test
  fun `the tabs lose the qualifier after the tab of the other project leaves`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Main.kt", "app"), Tab("Main.kt", "lib"))
    assertThat(qualifiers(tabs)).containsExactly("app", "app", "lib")

    assertThat(qualifiers(tabs.filter { it.project != "lib" })).containsExactly(null, null)
  }

  @Test
  fun `only the tabs of the shared title are qualified`() {
    val tabs = listOf(Tab("Main.kt", "app"), Tab("Util.kt", "app"), Tab("Main.kt", "lib"))

    assertThat(qualifiers(tabs)).containsExactly("app", null, "lib")
  }

  private fun qualifiers(tabs: List<Tab>): List<String?> {
    val qualifiers = tabTitleQualifiers(tabs, baseTitle = { it.title }, projectKey = { it.project }, projectName = { it.projectName })
    return tabs.map { qualifiers.getValue(it) }
  }

  /** A tab with no identity of a value, so two tabs with one title and one project stay two keys of the map. */
  private class Tab(val title: String, val project: String, val projectName: String? = project)
}
