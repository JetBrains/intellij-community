// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataMap
import com.intellij.openapi.actionSystem.DataProvider
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Tests the `PROJECT` value that the tab row of an editor window gives to the data context.
 */
@TestApplication
internal class EditorTabsDataContextTest {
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
  fun `a selected tab gives the project of its composite`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("selected.txt")
    manager.openFile(file, true)
    val window = requireNotNull(manager.currentWindow)
    val composite = requireNotNull(window.getComposite(file))

    val sink = RecordingSink()
    window.tabbedPane.editorTabs.uiDataSnapshot(sink)

    assertThat(sink.values[CommonDataKeys.PROJECT.name]).isSameAs(composite.project)
  }

  @Test
  fun `a window with no tab gives no project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("closed.txt")
    manager.openFile(file, true)
    val window = requireNotNull(manager.currentWindow)
    val composite = requireNotNull(window.getComposite(file))
    assertThat(window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM, keepEmptyWindow = true)).isTrue()
    assertThat(window.tabCount).isZero()

    val sink = RecordingSink()
    window.tabbedPane.editorTabs.uiDataSnapshot(sink)

    assertThat(sink.values).doesNotContainKey(CommonDataKeys.PROJECT.name)
    assertThat(sink.nullKeys).doesNotContain(CommonDataKeys.PROJECT.name)
  }

  /**
   * Records each value and each explicit `null` that a provider writes.
   */
  private class RecordingSink : DataSink {
    val values: MutableMap<String, Any> = HashMap()
    val nullKeys: MutableSet<String> = HashSet()

    override fun <T : Any> set(key: DataKey<T>, data: T?) {
      if (data != null) {
        values[key.name] = data
      }
    }

    override fun <T : Any> setNull(key: DataKey<T>) {
      nullKeys.add(key.name)
    }

    override fun <T : Any> lazyValue(key: DataKey<T>, data: (DataMap) -> T?) {
    }

    override fun <T : Any> lazyNull(key: DataKey<T>) {
      nullKeys.add(key.name)
    }

    override fun uiDataSnapshot(provider: UiDataProvider) {
      provider.uiDataSnapshot(this)
    }

    override fun dataSnapshot(provider: DataSnapshotProvider) {
      provider.dataSnapshot(this)
    }

    override fun uiDataSnapshot(provider: DataProvider) {
    }
  }
}
