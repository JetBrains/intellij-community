// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.structureView

import com.intellij.ide.impl.StructureViewWrapperImpl
import com.intellij.ide.structureView.impl.StructureViewFactoryImpl
import com.intellij.ide.util.treeView.smartTree.Filter
import com.intellij.ide.util.treeView.smartTree.Grouper
import com.intellij.ide.util.treeView.smartTree.Sorter
import com.intellij.mock.Mock
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.seconds

@TestApplication
class StructureViewFactoryTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun testRefreshReevaluatesSelectedEditorsStructureViewBuilder() {
    val toolWindowManager = TestToolWindowManager(project)
    project.replaceService(ToolWindowManager::class.java, toolWindowManager, testRootDisposable)

    val file = LightVirtualFile("dynamic.structure")
    val editor = DynamicStructureFileEditor(file)
    project.replaceService(FileEditorManager::class.java, TestFileEditorManager(file, editor), testRootDisposable)

    val factory = StructureViewFactoryImpl(project, (project as ComponentManagerEx).getCoroutineScope())
    factory.initToolWindow(toolWindowManager.structureToolWindow)
    val wrapper = factory.structureViewWrapper as StructureViewWrapperImpl

    factory.refreshStructureView()
    assertTrue(editor.builderQueried.await(10, TimeUnit.SECONDS), "The initial structure view builder was not queried")
    assertNull(wrapper.getStructureView())

    editor.isStructureAvailable = true
    factory.refreshStructureView()
    assertTrue(editor.structureView.installed.await(10, TimeUnit.SECONDS), "The dynamically available structure view was not installed")
    assertSame(editor.structureView, wrapper.getStructureView())
  }

  @Test
  fun testHideReleasesGearActionsOfView(): Unit = timeoutRunBlocking {
    val toolWindowManager = TestToolWindowManager(project)
    project.replaceService(ToolWindowManager::class.java, toolWindowManager, testRootDisposable)
    val file = LightVirtualFile("dynamic.structure")
    val editor = DynamicStructureFileEditor(file).also { it.isStructureAvailable = true }
    project.replaceService(FileEditorManager::class.java, TestFileEditorManager(file, editor), testRootDisposable)
    val factory = StructureViewFactoryImpl(project, (project as ComponentManagerEx).getCoroutineScope())
    val toolWindow = toolWindowManager.structureToolWindow
    withContext(Dispatchers.EDT) { factory.initToolWindow(toolWindow) }
    factory.refreshStructureView()
    assertTrue(editor.structureView.installed.await(10, TimeUnit.SECONDS), "The structure view was not installed")
    // in the new UI, the selection of the content of a view gives the tool window the gear actions of the view
    toolWindow.setAdditionalGearActions(DefaultActionGroup())

    toolWindowManager.isStructureVisible = false
    withContext(Dispatchers.EDT) {
      project.messageBus.syncPublisher(ToolWindowManagerListener.TOPIC)
        .stateChanged(toolWindowManager, toolWindow, ToolWindowManagerListener.ToolWindowManagerEventType.HideToolWindow)
    }
    withTimeout(10.seconds) {
      while (!Disposer.isDisposed(editor.structureView)) delay(10)
    }

    assertNull(toolWindowManager.structureGearActions, "The gear actions of the disposed view stay in the tool window")
  }
}

internal class TestToolWindowManager(project: Project) : ToolWindowHeadlessManagerImpl(project) {
  /** The visible state of [structureToolWindow]. */
  @Volatile
  var isStructureVisible: Boolean = true

  /** The last gear actions that [structureToolWindow] got. */
  @Volatile
  var structureGearActions: ActionGroup? = null

  val structureToolWindow: ToolWindow = object : MockToolWindow(project) {
    override fun getId(): String = ToolWindowId.STRUCTURE_VIEW

    override fun isVisible(): Boolean = isStructureVisible

    override fun setAdditionalGearActions(additionalGearActions: ActionGroup?) {
      structureGearActions = additionalGearActions
    }
  }

  override fun getToolWindow(id: String?): ToolWindow? {
    return if (id == ToolWindowId.STRUCTURE_VIEW) structureToolWindow else super.getToolWindow(id)
  }
}

internal class TestFileEditorManager(
  private val file: VirtualFile,
  private val editor: FileEditor,
) : Mock.MyFileEditorManager() {
  private val provider = object : Mock.MyFileEditorProvider() {
    override fun getEditorTypeId(): String = "dynamic-structure-test"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.NONE
  }

  override val selectedFiles: Array<VirtualFile>
    get() = arrayOf(file)

  override val selectedEditors: Array<FileEditor>
    get() = arrayOf(editor)

  override fun getSelectedEditorWithProvider(file: VirtualFile): FileEditorWithProvider? {
    return FileEditorWithProvider(editor, provider).takeIf { file == this.file }
  }
}

internal class DynamicStructureFileEditor(private val file: VirtualFile) : Mock.MyFileEditor() {
  val builderQueried = CountDownLatch(1)
  val structureView = TestStructureView()

  @Volatile
  var isStructureAvailable: Boolean = false

  private val builder = object : StructureViewBuilder {
    override fun createStructureView(fileEditor: FileEditor?, project: Project): StructureView {
      return structureView
    }
  }

  override fun getComponent(): JComponent = JPanel()

  override fun getName(): String = "Dynamic Structure"

  override fun getFile(): VirtualFile = file

  override fun getStructureViewBuilder(): StructureViewBuilder? {
    builderQueried.countDown()
    return builder.takeIf { isStructureAvailable }
  }
}

internal class TestStructureView : StructureView {
  val installed = CountDownLatch(1)
  private val model = TestStructureViewModel()

  override fun navigateToSelectedElement(requestFocus: Boolean): Boolean = false

  override fun getComponent(): JComponent = JPanel()

  override fun centerSelectedRow() {
  }

  override fun restoreState() {
    installed.countDown()
  }

  override fun storeState() {
  }

  override fun getTreeModel(): StructureViewModel = model

  override fun dispose() {
    Disposer.dispose(model)
  }
}

private class TestStructureViewModel : StructureViewModel {
  private val root = object : StructureViewTreeElement {
    override fun getValue(): Any = "root"

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
      override fun getPresentableText(): String = "root"

      override fun getIcon(unused: Boolean): Icon? = null
    }

    override fun getChildren(): Array<StructureViewTreeElement> = StructureViewTreeElement.EMPTY_ARRAY

    override fun navigate(requestFocus: Boolean) {
    }

    override fun canNavigate(): Boolean = false

    override fun canNavigateToSource(): Boolean = false
  }

  override fun getRoot(): StructureViewTreeElement = root

  override fun getGroupers(): Array<Grouper> = Grouper.EMPTY_ARRAY

  override fun getSorters(): Array<Sorter> = Sorter.EMPTY_ARRAY

  override fun getFilters(): Array<Filter> = Filter.EMPTY_ARRAY

  override fun getCurrentEditorElement(): Any? = null

  override fun addEditorPositionListener(listener: FileEditorPositionListener) {
  }

  override fun removeEditorPositionListener(listener: FileEditorPositionListener) {
  }

  override fun addModelListener(modelListener: ModelListener) {
  }

  override fun removeModelListener(modelListener: ModelListener) {
  }

  override fun shouldEnterElement(element: Any?): Boolean = false

  override fun dispose() {
  }
}
