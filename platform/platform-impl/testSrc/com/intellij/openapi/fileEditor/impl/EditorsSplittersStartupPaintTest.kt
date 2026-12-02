// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.milliseconds

/**
 * The editor area reports its first paint after the startup restore once the selected editor is shown, whatever kind of editor it is.
 */
@TestApplication
internal class EditorsSplittersStartupPaintTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val customFile = LightVirtualFile("startup-paint.custom")

  // close the files before the test disposable unregisters the provider
  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = managerFixture.get()
    manager.mainSplitters.setStartupPaintShownCheckForTests(null)
    manager.mainSplitters.setStartupPaintReportTimeoutForTests(null)
    manager.closeAllFiles()
  }

  @Test
  fun `a non-text editor ends the report once it is shown`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(CustomProvider()), disposable)
    val splitters = openAndFinishRestore(customFile)
    val fileEditor = requireNotNull(splitters.currentWindow?.selectedComposite?.selectedEditor)
    assertThat(fileEditor).isNotInstanceOf(TextEditor::class.java)
    fileEditor.component.setSize(100, 100)

    paint(splitters)

    assertThat(splitters.isStartupPaintReportPending()).isFalse()
  }

  @Test
  fun `a text editor ends the report once its editor component is shown`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val splitters = openAndFinishRestore(LightVirtualFile("startup-paint.txt", "content"), isShown = false)
    val textEditor = splitters.currentWindow?.selectedComposite?.selectedEditor as TextEditor
    val editorComponent = textEditor.editor.contentComponent
    editorComponent.setSize(100, 100)

    paint(splitters)
    assertThat(splitters.isStartupPaintReportPending()).isTrue()

    // only the editor component counts, not the component of the text editor around it
    splitters.setStartupPaintShownCheckForTests { it === editorComponent }
    paint(splitters)
    assertThat(splitters.isStartupPaintReportPending()).isFalse()
  }

  @Test
  fun `a hidden editor does not keep the report forever`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(CustomProvider()), disposable)
    val splitters = managerFixture.get().mainSplitters
    splitters.setStartupPaintReportTimeoutForTests(10.milliseconds)
    openAndFinishRestore(customFile, isShown = false)

    paint(splitters)
    assertThat(splitters.isStartupPaintReportPending()).isTrue()

    waitUntil("The startup paint report must end after its timeout") { !splitters.isStartupPaintReportPending() }
  }

  private suspend fun openAndFinishRestore(file: VirtualFile, isShown: Boolean = true): EditorsSplitters {
    val manager = managerFixture.get()
    manager.openFile(file, false)
    requireNotNull(manager.getComposite(file)).waitForAvailable()
    val splitters = manager.mainSplitters
    // a headless test shows no window, so `isShowing` is false for every component
    splitters.setStartupPaintShownCheckForTests { isShown }
    splitters.finishStartupEditorRestore()
    assertThat(splitters.isStartupPaintReportPending()).isTrue()
    return splitters
  }

  private fun paint(splitters: EditorsSplitters) {
    splitters.setSize(200, 200)
    val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      splitters.paint(g)
    }
    finally {
      g.dispose()
    }
  }

  private inner class CustomProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file === customFile

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = CustomEditor(file)

    override fun getEditorTypeId(): String = "startup-paint-custom"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
  }

  private class CustomEditor(private val file: VirtualFile) : UserDataHolderBase(), FileEditor {
    private val component = JPanel()

    override fun getComponent(): JComponent = component

    override fun getPreferredFocusedComponent(): JComponent = component

    override fun getName(): String = "custom"

    override fun getFile(): VirtualFile = file

    override fun getState(level: FileEditorStateLevel): FileEditorState = FileEditorState.INSTANCE

    override fun setState(state: FileEditorState) {
    }

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = true

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {
    }

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {
    }

    override fun dispose() {
    }
  }
}
