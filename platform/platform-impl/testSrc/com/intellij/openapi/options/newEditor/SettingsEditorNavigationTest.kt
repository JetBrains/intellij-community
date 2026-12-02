// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.options.newEditor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.seconds

/**
 * Reproducer for IJPL-260665, scenario 6: a navigation that follows the creation of the Settings editor
 * races with the first selection of the editor.
 */
@TestApplication
internal class SettingsEditorNavigationTest {
  private val project by projectFixture()

  @Test
  fun `a navigation in the next event after the editor creation wins over the first selection`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val first = NavigationPage("first.page")
      val target = NavigationPage("target.page")
      val editor = SettingsToolWindowManager.getInstance(project).createEditor(listOf(group(first, target)), configurable = first, filter = null)

      // a call that waited for the tree build navigates the window from a new EDT event
      withContext(Dispatchers.Default) {}
      editor.selectWithFilter(target, null)

      assertTargetIsShown(editor, target)
    }

  private suspend fun assertTargetIsShown(editor: SettingsEditor, target: NavigationPage) {
    val targetSelected = withTimeoutOrNull(5.seconds) {
      target.shown.await()
      while (editor.treeView.selectedConfigurable !== target) {
        delay(10)
      }
    }
    assertThat(targetSelected).isNotNull()
    assertThat(editor.treeView.selectedConfigurable).isSameAs(target)
  }

  private fun group(vararg pages: Configurable): ConfigurableGroup = object : ConfigurableGroup {
    override fun getDisplayName(): String = "Group"

    override fun getConfigurables(): Array<Configurable> = arrayOf(*pages)
  }
}

private class NavigationPage(private val id: String) : SearchableConfigurable {
  val shown = CompletableDeferred<Unit>()

  override fun getId(): String = id

  override fun getDisplayName(): String = id

  override fun createComponent(): JComponent = JPanel()

  override fun isModified(): Boolean = false

  override fun apply() {
  }

  override fun reset() {
    shown.complete(Unit)
  }
}
