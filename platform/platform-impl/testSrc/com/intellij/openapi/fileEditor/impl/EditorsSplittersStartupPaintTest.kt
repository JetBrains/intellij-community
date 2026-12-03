// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.diagnostic.StartUpPerformanceService
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.StartupContent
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
import com.intellij.testFramework.replaceService
import it.unimi.dsi.fastutil.objects.Object2IntMap
import it.unimi.dsi.fastutil.objects.Object2LongMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.beans.PropertyChangeListener
import java.nio.ByteBuffer
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.milliseconds

/**
 * The editor area reports its startup content after the startup restore once the selected editor is shown, whatever kind of editor it
 * is, see [StartupContent].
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
  private var customStartupContent: StartupContent? = null

  private val performanceService = CountingStartUpPerformanceService()

  // the test framework disables the recording before the first test
  private var wasMeasuring = false

  @BeforeEach
  fun setUp() {
    wasMeasuring = StartUpMeasurer.isEnabled()
    StartUpMeasurer.processAndClear(true) { }
    ApplicationManager.getApplication().replaceService(StartUpPerformanceService::class.java, performanceService, disposable)
  }

  // close the files before the test disposable unregisters the provider
  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    StartUpMeasurer.processAndClear(wasMeasuring) { }
    val manager = managerFixture.get()
    manager.mainSplitters.setStartupPaintShownCheckForTests(null)
    manager.mainSplitters.setStartupPaintReportTimeoutForTests(null)
    manager.closeAllFiles()
  }

  @Test
  fun `a non-text editor without a marker reports its own activity once it is shown`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    registerCustomProvider()
    val splitters = openAndFinishRestore(customFile)
    val fileEditor = requireNotNull(splitters.currentWindow?.selectedComposite?.selectedEditor)
    assertThat(fileEditor).isNotInstanceOf(TextEditor::class.java)
    fileEditor.component.setSize(100, 100)

    paint(splitters)

    assertThat(splitters.isStartupPaintReportPending()).isFalse()
    assertThat(drainActivityNames())
      .contains(NON_TEXT_EDITOR_RESTORING_TILL_PAINT)
      .doesNotContain(StartUpMeasurer.Activities.EDITOR_RESTORING_TILL_PAINT)
    assertThat(performanceService.startupContentReadyCount).isEqualTo(1)
  }

  @Test
  fun `a marked non-text editor reports its activity at the first paint after its content is ready`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val ready = Job()
    customStartupContent = StartupContent("test content shown", ready)
    registerCustomProvider()
    val splitters = openAndFinishRestore(customFile)
    requireNotNull(splitters.currentWindow?.selectedComposite?.selectedEditor).component.setSize(100, 100)

    paint(splitters)
    assertThat(splitters.isStartupPaintReportPending()).describedAs("the content is not ready yet").isTrue()
    assertThat(drainActivityNames()).doesNotContain("test content shown")
    assertThat(performanceService.startupContentReadyCount).isZero()

    ready.complete()
    paint(splitters)

    assertThat(splitters.isStartupPaintReportPending()).isFalse()
    assertThat(drainActivityNames()).contains("test content shown").doesNotContain(NON_TEXT_EDITOR_RESTORING_TILL_PAINT)
    assertThat(performanceService.startupContentReadyCount).isEqualTo(1)
  }

  @Test
  fun `a cancelled ready of a marked editor counts as its shown content`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val ready = Job()
    customStartupContent = StartupContent("test content shown", ready)
    registerCustomProvider()
    val splitters = openAndFinishRestore(customFile)
    requireNotNull(splitters.currentWindow?.selectedComposite?.selectedEditor).component.setSize(100, 100)

    ready.cancel()
    paint(splitters)

    assertThat(splitters.isStartupPaintReportPending()).isFalse()
    assertThat(drainActivityNames()).contains("test content shown")
    assertThat(performanceService.startupContentReadyCount).isEqualTo(1)
  }

  @Test
  fun `a marked editor whose content is never ready ends the report without its activity after the timeout`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    customStartupContent = StartupContent("test content shown", Job())
    registerCustomProvider()
    val splitters = managerFixture.get().mainSplitters
    splitters.setStartupPaintReportTimeoutForTests(10.milliseconds)
    openAndFinishRestore(customFile)
    requireNotNull(splitters.currentWindow?.selectedComposite?.selectedEditor).component.setSize(100, 100)

    paint(splitters)

    waitUntil("The startup paint report must end after its timeout") { !splitters.isStartupPaintReportPending() }
    assertThat(drainActivityNames()).doesNotContain("test content shown")
    assertThat(performanceService.startupContentReadyCount).isEqualTo(1)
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
    // the daemon tells the start-up report that a text editor is ready, after the highlighting
    assertThat(performanceService.startupContentReadyCount).isZero()
  }

  @Test
  fun `the paint of a console does not end the activity of a text editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val project = projectFixture.get()
    val factory = EditorFactory.getInstance()
    val console = factory.createViewer(factory.createDocument("console"), project, EditorKind.CONSOLE)
    val mainEditor = factory.createEditor(factory.createDocument("main"), project, EditorKind.MAIN_EDITOR)
    try {
      startOpenFilesActivity(project)

      paint(console.contentComponent)
      assertThat(drainActivityNames()).doesNotContain(StartUpMeasurer.Activities.EDITOR_RESTORING_TILL_PAINT)

      paint(mainEditor.contentComponent)
      assertThat(drainActivityNames()).contains(StartUpMeasurer.Activities.EDITOR_RESTORING_TILL_PAINT)
    }
    finally {
      factory.releaseEditor(console)
      factory.releaseEditor(mainEditor)
    }
  }

  @Test
  fun `an area that restores no editor of its own reports no startup content`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    registerCustomProvider()
    val project = projectFixture.get()
    val splitters = managerFixture.get().mainSplitters
    project.putUserData(FileEditorManagerKeys.DO_NOT_REOPEN_FILES, true)
    try {
      openAndFinishRestore(customFile)
      requireNotNull(splitters.currentWindow?.selectedComposite?.selectedEditor).component.setSize(100, 100)
      assertThat(splitters.reportsStartupContent()).isFalse()

      paint(splitters)

      assertThat(splitters.isStartupPaintReportPending()).isFalse()
      assertThat(drainActivityNames()).doesNotContain(NON_TEXT_EDITOR_RESTORING_TILL_PAINT)
      assertThat(performanceService.startupContentReadyCount).describedAs("the caller of the restore owns the signal").isZero()
    }
    finally {
      project.putUserData(FileEditorManagerKeys.DO_NOT_REOPEN_FILES, null)
    }
  }

  @Test
  fun `a hidden editor does not keep the report forever`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    registerCustomProvider()
    val splitters = managerFixture.get().mainSplitters
    splitters.setStartupPaintReportTimeoutForTests(10.milliseconds)
    openAndFinishRestore(customFile, isShown = false)

    paint(splitters)
    assertThat(splitters.isStartupPaintReportPending()).isTrue()

    waitUntil("The startup paint report must end after its timeout") { !splitters.isStartupPaintReportPending() }
    assertThat(performanceService.startupContentReadyCount).describedAs("the timeout opens the gate of the start-up report").isEqualTo(1)
  }

  private fun registerCustomProvider() {
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(CustomProvider()), disposable)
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

  private fun paint(component: JComponent) {
    if (component.width <= 0 || component.height <= 0) {
      component.setSize(200, 200)
    }
    val image = BufferedImage(component.width, component.height, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      component.paint(g)
    }
    finally {
      g.dispose()
    }
  }

  private fun drainActivityNames(): List<String> {
    val names = ArrayList<String>()
    StartUpMeasurer.processAndClear(true) { names.add(it.name) }
    return names
  }

  private inner class CustomProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file === customFile

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = CustomEditor(file, customStartupContent)

    override fun getEditorTypeId(): String = "startup-paint-custom"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
  }

  private class CustomEditor(private val file: VirtualFile, startupContent: StartupContent?) : UserDataHolderBase(), FileEditor {
    private val component = JPanel()

    init {
      component.putClientProperty(FileEditorManagerKeys.STARTUP_CONTENT, startupContent)
    }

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

  private class CountingStartUpPerformanceService : StartUpPerformanceService {
    var startupContentReadyCount = 0
      private set

    override fun startupContentReady() {
      startupContentReadyCount++
    }

    override fun reportStatistics(project: Project) {
    }

    override fun getPluginCostMap(): Map<String, Object2LongMap<String>> = emptyMap()

    override fun getMetrics(): Flow<Object2IntMap<String>> = emptyFlow()

    override fun getLastReport(): ByteBuffer? = null
  }
}
