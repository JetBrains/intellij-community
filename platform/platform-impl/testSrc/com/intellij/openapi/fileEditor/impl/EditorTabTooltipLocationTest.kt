// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.HelpTooltipManager
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ClientProperty
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Point

/** The place of the tooltip of an editor tab, see [EditorTabTitleProvider.isEditorTabTooltipBelowTab]. */
@TestApplication
internal class EditorTabTooltipLocationTest {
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
  fun `the tooltip of a tab shows at the mouse pointer by default`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val label = openTabLabel(LightVirtualFile("default.txt"))

    assertThat(tooltipLocation(label)).isNull()
  }

  @Test
  fun `a provider puts the tooltip below the shape of the tab`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val file = LightVirtualFile("below.txt")
      val label = openTabLabel(file)
      val otherLabel = openTabLabel(LightVirtualFile("other.txt"))
      val provider = object : EditorTabTitleProvider {
        override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = null

        override fun isEditorTabTooltipBelowTab(project: Project, virtualFile: VirtualFile): Boolean = virtualFile == file
      }
      EditorTabTitleProvider.EP_NAME.point.registerExtension(provider, disposable)

      val shape = requireNotNull(manager.currentWindow).tabbedPane.editorTabs.tabShapeBounds(label)
      val location = requireNotNull(tooltipLocation(label))

      assertThat(location.x).isEqualTo(shape.x)
      assertThat(location.y).isEqualTo(maxOf(shape.y + shape.height + JBUI.scale(4), label.height))
      assertThat(tooltipLocation(otherLabel)).isNull()
    }

  private fun tooltipLocation(label: TabLabel): Point? {
    return requireNotNull(ClientProperty.get(label, HelpTooltipManager.LOCATION_PROPERTY)).get()
  }

  /** Opens [file] and gives the label of its tab with a size and a layout. */
  private fun openTabLabel(file: VirtualFile): TabLabel {
    manager.openFile(file, true)
    val window = requireNotNull(manager.currentWindow)
    val tab = requireNotNull(window.findTabByComposite(requireNotNull(window.getComposite(file))))
    val label = requireNotNull(tab.tabLabel)
    label.setBounds(0, 0, JBUI.scale(120), JBUI.scale(40))
    label.doLayout()
    return label
  }
}
