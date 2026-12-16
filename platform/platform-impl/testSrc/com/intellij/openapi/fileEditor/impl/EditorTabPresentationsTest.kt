// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.lang.LangBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorTabQualifierPresentation
import com.intellij.openapi.fileEditor.workspace.impl.applyTabPresentation
import com.intellij.openapi.fileEditor.workspace.impl.baseTabTitle
import com.intellij.openapi.fileEditor.workspace.impl.setBaseTabTitle
import com.intellij.openapi.fileEditor.workspace.impl.setTabTextAttributes
import com.intellij.openapi.fileEditor.workspace.impl.showTabTitle
import com.intellij.openapi.fileEditor.workspace.impl.tabTitleQualifier
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.tabs.TabInfo
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color

@TestApplication
internal class EditorTabPresentationsTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  @Test
  fun `a base title sets the text of the tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val tab = tabOf(openTab(LightVirtualFile("based.txt")))

    setBaseTabTitle(tab, "Main.kt")

    assertThat(tab.text).isEqualTo("Main.kt")
    assertThat(baseTabTitle(tab)).isEqualTo("Main.kt")
  }

  @Test
  fun `a presentation sets the text and the base title of the tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val composite = openTab(LightVirtualFile("presented.txt"))
    val window = requireNotNull(manager.currentWindow)
    val value = manager.computeTabPresentation(composite).copy(title = "Main.kt")
    val tab = tabOf(composite)

    applyTabPresentation(listOf(window), composite, value)

    assertThat(tab.text).isEqualTo("Main.kt")
    assertThat(baseTabTitle(tab)).isEqualTo("Main.kt")
  }

  @Test
  fun `a close of a tab gives the other tab of its title the base title`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val kept = openTab(LightVirtualFile("kept.txt"))
    val closed = openTab(LightVirtualFile("closed.txt"))
    val window = requireNotNull(manager.currentWindow)
    val keptTab = tabOf(kept)
    setBaseTabTitle(keptTab, "Main.kt")
    setBaseTabTitle(tabOf(closed), "Main.kt")
    // The qualifier of a tab before the other project of the group left.
    showTabTitle(keptTab, "app")

    window.closeTabs(listOf(closed), EditorClosePurpose.PROGRAM)

    assertThat(keptTab.text).isEqualTo("Main.kt")
    assertThat(tabTitleQualifier(keptTab)).isNull()
  }

  @Test
  fun `with no presentation a qualified tab reads the qualifier and the title`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val tab = tabOf(openTab(LightVirtualFile("qualified.txt")))
      setBaseTabTitle(tab, "Main.kt")

      showTabTitle(tab, "app")

      assertThat(tab.text).isEqualTo(LangBundle.message("editor.tab.title.qualified", "app", "Main.kt"))
      assertThat(tab.text).isEqualTo("app: Main.kt")
      assertThat(tabTitleQualifier(tab)).isEqualTo("app")
    }

  @Test
  fun `a presentation sets the text of a qualified tab`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerGrayQualifier(disposable)
      val tab = tabOf(openTab(LightVirtualFile("presented.txt")))
      setBaseTabTitle(tab, "Main.kt")

      showTabTitle(tab, "app")

      assertThat(tab.coloredText.texts).containsExactly("Main.kt", " app")
      showTabTitle(tab, null)
      assertThat(tab.coloredText.texts).containsExactly("Main.kt")
    }

  @Test
  fun `new attributes of a qualified tab go to its title and keep the qualifier`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerGrayQualifier(disposable)
      val tab = tabOf(openTab(LightVirtualFile("colored.txt")))
      setBaseTabTitle(tab, "Main.kt")
      showTabTitle(tab, "app")

      setTabTextAttributes(tab, foregroundColor = Color.RED, attributes = null)

      assertThat(tab.coloredText.texts).containsExactly("Main.kt", " app")
      assertThat(tab.coloredText.attributes[0].fgColor).isEqualTo(Color.RED)
      assertThat(tab.coloredText.attributes[1]).isEqualTo(SimpleTextAttributes.GRAYED_ATTRIBUTES)
    }

  /** A presentation that shows the qualifier in gray after the title, as a product can do. */
  private fun registerGrayQualifier(disposable: Disposable) {
    val presentation = object : EditorTabQualifierPresentation {
      override fun showTitle(tab: TabInfo, title: String, qualifier: String) {
        tab.setText(title)
        tab.append(" $qualifier", SimpleTextAttributes.GRAYED_ATTRIBUTES)
      }
    }
    EditorTabQualifierPresentation.EP_NAME.point.registerExtension(presentation, disposable)
  }

  private fun openTab(file: VirtualFile): EditorComposite {
    manager.openFile(file, true)
    return requireNotNull(manager.currentWindow?.getComposite(file))
  }

  private fun tabOf(composite: EditorComposite): TabInfo {
    return requireNotNull(requireNotNull(manager.currentWindow).findTabByComposite(composite))
  }
}
