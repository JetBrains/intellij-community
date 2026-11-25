// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.ide.actions.OpenInRightSplitAction
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.AsyncFileEditorProvider
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions
import com.intellij.openapi.fileEditor.impl.FileEditorSplitCopy
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.impl.content.tabActions.ContentTabActionProvider
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.assertErrorLogged
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.registryKeyFixture
import com.intellij.ui.content.Content
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.future.await
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests the split copy of a tool window editor tab.
 * [ToolWindowEditorTabManager.createSplitCopy] asks [ToolWindowEditorTabSupport.createContentForSplit] for new content.
 * [ToolWindowEditorTabManager.releaseUnopenedSplitCopy] releases a copy that the editor did not open.
 * [ToolWindowEditorTabServiceImpl] gives the copy to the platform.
 * The platform "Split Right" action and the right split of [FileEditorManagerImpl] open the copy in the new editor group.
 * "Open in Right Split" and "Open in Opposite Group" accept a tab with a split copy.
 * A right split batch opens the copy of its first tab next to the other files of the batch.
 * A tab stays in its window, and no second editor group shows it, when no copy is created or when the batch already has its split.
 */
@TestApplication
class ToolWindowEditorTabSplitTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val fileEditorManagerFixture = projectFixture.fileEditorManagerFixture(initDockableContentFactory = true)
  private val registryFixture = registryKeyFixture(ToolWindowEditorTabSupportUtil.REGISTRY_KEY) { setValue(true) }

  private val project: Project get() = projectFixture.get()
  private val manager: FileEditorManagerImpl get() = fileEditorManagerFixture.get()

  private val toolWindowId = "TestToolWindow"
  /** The platform "Split Right" action. */
  private val action: AnAction get() = requireNotNull(ActionManager.getInstance().getAction("SplitVertically"))

  /**
   * The tab files of this test. A file that the editor never showed keeps its content, and the content keeps the project,
   * so the test releases every file itself.
   */
  private val tabFiles = mutableListOf<ToolWindowEditorTabFile>()

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registryFixture.get()
    manager.closeAllFiles()
    ExtensionTestUtil.maskExtensions(ContentTabActionProvider.EP_NAME, emptyList(), disposable)
    // The action base resolves the tool window of the tab by its id.
    ToolWindowManager.getInstance(project).registerToolWindow(RegisterToolWindowTask(id = toolWindowId))
  }

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    tabFiles += manager.openTabFiles()
    manager.closeAllFiles()
    val tabManager = ToolWindowEditorTabManager.getInstance(project)
    for (file in tabFiles.distinct()) {
      tabManager.closeEditorTabFile(file, releaseContent = true)
    }
    tabFiles.clear()
  }

  private fun registerSupport(
    canCreateContentForSplit: ((Content) -> Boolean)? = null,
    createContentForSplit: ((Content) -> Content?)? = null,
  ): FakeToolWindowEditorTabSupport {
    val support = FakeToolWindowEditorTabSupport(
      presentationFlow = flowOf(ToolWindowEditorTabPresentation("Tab")),
      createContentForSplitAction = createContentForSplit,
      canCreateContentForSplitAction = canCreateContentForSplit,
    )
    registerFakeToolWindowEditorTabSupport(toolWindowId, support, disposable)
    return support
  }

  /**
   * Opens a tab with [content] in the editor and returns the file with the window that shows it.
   */
  private fun openTab(content: Content = createTabContent()): Pair<ToolWindowEditorTabFile, EditorWindow> {
    val file = createTabFile(project, toolWindowId, content).also { tabFiles += it }
    // Wait for the composite, so the editor of the tab is available to the action event.
    manager.openFile(file, window = null, options = FileEditorOpenOptions(requestFocus = true, waitForCompositeOpen = true))
    val window = requireNotNull(manager.currentWindow)
    assertThat(manager.getSelectedEditor(file)).isInstanceOf(ToolWindowEditorTabFileEditor::class.java)
    assertThat(window.fileList).containsExactly(file)
    assertThat(ToolWindowManager.getInstance(project).getToolWindow(toolWindowId)).isNotNull()
    return file to window
  }

  /**
   * Creates the event of the editor tab context menu: the editor window and the editor of the tab.
   */
  private fun createEvent(file: ToolWindowEditorTabFile, window: EditorWindow): AnActionEvent =
    createEvent(window, manager.getSelectedEditor(file))

  private fun createEvent(window: EditorWindow, editor: FileEditor?): AnActionEvent {
    val dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(EditorWindow.DATA_KEY, window)
      .add(PlatformDataKeys.FILE_EDITOR, editor)
      .build()
    return TestActionEvent.createTestEvent(action, dataContext)
  }

  @Test
  fun `the manager creates no split copy for a tab of a support without split content`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport()
      val file = createTabFile(project, toolWindowId).also { tabFiles += it }
      val tabManager = ToolWindowEditorTabManager.getInstance(project)

      assertThat(tabManager.canCreateSplitCopy(file)).isFalse()
      assertThat(tabManager.createSplitCopy(file)).isNull()
    }

  @Test
  fun `the split copy wraps the content from the support into a new tab file`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContent = createTabContent(displayName = "copy")
      val support = registerSupport { copyContent }
      val content = createTabContent(displayName = "original")
      val file = createTabFile(project, toolWindowId, content).also { tabFiles += it }
      val tabManager = ToolWindowEditorTabManager.getInstance(project)

      assertThat(tabManager.canCreateSplitCopy(file)).isTrue()
      val copy = requireNotNull(tabManager.createSplitCopy(file)).also { tabFiles += it }

      assertThat(copy).isNotSameAs(file)
      assertThat(copy.toolWindowId).isEqualTo(toolWindowId)
      assertThat(copy.attachedContent(project)).isSameAs(copyContent)
      assertThat(file.attachedContent(project)).isSameAs(content)
      assertThat(support.splitRequests).containsExactly(content)
    }

  @Test
  fun `the action is hidden for a tab of a support without split content`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport()
      val (file, window) = openTab()
      val event = createEvent(file, window)

      action.update(event)

      assertThat(event.presentation.isEnabledAndVisible).isFalse()
    }

  @Test
  fun `the action is hidden without an editor window`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport { createTabContent(displayName = "copy") }
      val (file, _) = openTab()
      val dataContext = SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, project)
        .add(PlatformDataKeys.FILE_EDITOR, manager.getSelectedEditor(file))
        .build()
      val event = TestActionEvent.createTestEvent(action, dataContext)

      action.update(event)

      assertThat(event.presentation.isEnabledAndVisible).isFalse()
    }

  @Test
  fun `the action opens the split content in a new editor group and keeps the original tab`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContent = createTabContent(displayName = "copy")
      val support = registerSupport { copyContent }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val event = createEvent(file, window)

      action.update(event)
      assertThat(event.presentation.isEnabledAndVisible).isTrue()
      action.actionPerformed(event)

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(manager.windows).hasSize(2)
      val newWindow = manager.windows.single { it !== window }
      assertThat(window.fileList).containsExactly(file)
      val copy = newWindow.fileList.single()
      assertThat(copy).isInstanceOf(ToolWindowEditorTabFile::class.java).isNotSameAs(file)
      copy as ToolWindowEditorTabFile
      assertThat(copy.toolWindowId).isEqualTo(toolWindowId)
      assertThat(copy.attachedContent(project)).isSameAs(copyContent)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `the action opens no editor group when the support creates no split content`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { null }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val event = createEvent(file, window)

      action.update(event)
      assertThat(event.presentation.isEnabledAndVisible).isTrue()
      action.actionPerformed(event)

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(manager.windows).containsExactly(window)
      assertThat(window.fileList).containsExactly(file)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `no split copy is available while editor tabs of tool windows are disabled`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport { createTabContent(displayName = "copy") }
      val (file, window) = openTab()
      val tabManager = ToolWindowEditorTabManager.getInstance(project)
      Registry.get(ToolWindowEditorTabSupportUtil.REGISTRY_KEY).setValue(false)
      val event = createEvent(file, window)

      action.update(event)

      assertThat(tabManager.canCreateSplitCopy(file)).isFalse()
      assertThat(tabManager.createSplitCopy(file)).isNull()
      assertThat(event.presentation.isEnabledAndVisible).isFalse()
    }

  @Test
  @Suppress("DEPRECATION") // Disposer.isDisposed is the clearest check that the content was released.
  fun `an unopened split copy is released, and an open copy stays`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContents = mutableListOf<Content>()
      registerSupport { createTabContent(displayName = "copy").also { copyContents += it } }
      val (file, window) = openTab()
      val tabManager = ToolWindowEditorTabManager.getInstance(project)

      val unopenedCopy = requireNotNull(tabManager.createSplitCopy(file))
      tabManager.releaseUnopenedSplitCopy(unopenedCopy)

      assertThat(unopenedCopy.isValid).isFalse()
      assertThat(unopenedCopy.attachedContent(project)).isNull()
      assertThat(Disposer.isDisposed(copyContents.single())).isTrue()

      action.actionPerformed(createEvent(file, window))
      val openCopy = manager.windows.single { it !== window }.fileList.single() as ToolWindowEditorTabFile
      tabManager.releaseUnopenedSplitCopy(openCopy)

      assertThat(openCopy.isValid).isTrue()
      assertThat(manager.isFileOpen(openCopy)).isTrue()
      assertThat(openCopy.attachedContent(project)).isSameAs(copyContents.last())
      assertThat(Disposer.isDisposed(copyContents.last())).isFalse()
    }

  @Test
  fun `the action is for the context tab of the editor window, not for the selected editor`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { createTabContent(displayName = "copy") }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val plainFile = LightVirtualFile("plain.txt")
      manager.openFile(plainFile, window = window, options = FileEditorOpenOptions(requestFocus = true, waitForCompositeOpen = true))
      manager.openFile(file, window = window, options = FileEditorOpenOptions(requestFocus = true, waitForCompositeOpen = true))
      // No context menu is open, so the context tab of the window is its selected tab.
      assertThat(window.getContextFile()).isEqualTo(file)

      // The window is on the tab, so the event is for the tab, whatever editor the context names.
      val event = createEvent(window, manager.getSelectedEditor(plainFile))
      action.update(event)
      assertThat(event.presentation.isEnabledAndVisible).isTrue()
      action.actionPerformed(event)

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(manager.windows.single { it !== window }.fileList.single()).isInstanceOf(ToolWindowEditorTabFile::class.java)
    }

  @Test
  fun `the action splits a plain file itself, without a split copy`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { createTabContent(displayName = "copy") }
      val (file, window) = openTab()
      val plainFile = LightVirtualFile("plain.txt")
      manager.openFile(plainFile, window = window, options = FileEditorOpenOptions(requestFocus = true, waitForCompositeOpen = true))
      assertThat(window.getContextFile()).isEqualTo(plainFile)

      val event = createEvent(window, manager.getSelectedEditor(file))
      action.update(event)
      assertThat(event.presentation.isEnabledAndVisible).isTrue()
      action.actionPerformed(event)

      assertThat(support.splitRequests).isEmpty()
      assertThat(manager.windows.single { it !== window }.fileList).containsExactly(plainFile)
    }

  @Test
  fun `plain files can be split directly and supported tool window tabs can be copied`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      var splitContent = false
      registerSupport { if (splitContent) createTabContent(displayName = "copy") else null }
      val file = createTabFile(project, toolWindowId).also { tabFiles += it }
      val plainFile = LightVirtualFile("plain.txt")

      assertThat(FileEditorManagerImpl.canOpenInSplit(manager, plainFile, allowSplitCopy = false)).isTrue()
      assertThat(FileEditorManagerImpl.canOpenInSplit(manager, plainFile, allowSplitCopy = true)).isTrue()
      assertThat(FileEditorSplitCopy.canCreate(project, plainFile)).isFalse()
      assertThat(FileEditorSplitCopy.canCreate(project, file)).isTrue()
      assertThat(FileEditorSplitCopy.open(project, plainFile) { it }).isNull()
      assertThat(FileEditorSplitCopy.open(project, file) { it }).isNull()

      splitContent = true
      val copy = requireNotNull(FileEditorSplitCopy.open(project, file) { it })
      assertThat(copy).isInstanceOf(ToolWindowEditorTabFile::class.java).isNotSameAs(file)
      // No editor showed the copy, so the open released it.
      assertThat(copy.isValid).isFalse()
    }

  @Test
  fun `a support that throws gives no split copy, and the platform logs the exception`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      var checkThrows = true
      val support = registerSupport(canCreateContentForSplit = { if (checkThrows) error("check") else true }) { error("create") }
      val file = createTabFile(project, toolWindowId).also { tabFiles += it }

      val checkError = assertErrorLogged<IllegalStateException> {
        assertThat(FileEditorSplitCopy.canCreate(project, file)).isFalse()
      }
      assertThat(checkError).hasMessage("check")
      val openCheckError = assertErrorLogged<IllegalStateException> {
        assertThat(FileEditorSplitCopy.open(project, file) { it }).isNull()
      }
      assertThat(openCheckError).hasMessage("check")
      assertThat(support.splitRequests).isEmpty()

      checkThrows = false
      val createError = assertErrorLogged<IllegalStateException> {
        assertThat(FileEditorSplitCopy.open(project, file) { it }).isNull()
      }
      assertThat(createError).hasMessage("create")
    }

  @Test
  fun `the right split of an open tab opens a split copy and keeps the original tab`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContent = createTabContent(displayName = "copy")
      val support = registerSupport { copyContent }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)

      val composite = manager.openFile(file, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(manager.windows).hasSize(2)
      assertThat(window.fileList).containsExactly(file)
      val copy = manager.windows.single { it !== window }.fileList.single()
      assertThat(copy).isInstanceOf(ToolWindowEditorTabFile::class.java).isNotSameAs(file)
      copy as ToolWindowEditorTabFile
      assertThat(composite.allEditors.single().file).isSameAs(copy)
      assertThat(copy.attachedContent(project)).isSameAs(copyContent)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `the right split selects an open tab in its window when the support creates no split content`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { null }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)

      val composite = manager.openFile(file, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(manager.windows).containsExactly(window)
      assertThat(window.fileList).containsExactly(file)
      assertThat(composite).isSameAs(window.getComposite(file))
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `the right split selects a tab that the right split group already shows`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { createTabContent(displayName = "copy") }
      val plainFile = LightVirtualFile("plain.txt")
      manager.openFile(plainFile, window = null, options = FileEditorOpenOptions(requestFocus = true, waitForCompositeOpen = true))
      val leftWindow = requireNotNull(manager.currentWindow)
      val content = createTabContent(displayName = "original")
      val file = createTabFile(project, toolWindowId, content).also { tabFiles += it }
      manager.openFile(file, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))
      val rightWindow = manager.windows.single { it !== leftWindow }
      assertThat(rightWindow.fileList).containsExactly(file)
      manager.currentWindow = leftWindow

      val composite = manager.openFile(file, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))

      assertThat(support.splitRequests).isEmpty()
      assertThat(manager.windows).containsExactlyInAnyOrder(leftWindow, rightWindow)
      assertThat(rightWindow.fileList).containsExactly(file)
      assertThat(composite).isSameAs(rightWindow.getComposite(file))
    }

  @Test
  fun `the right split from the right group selects a tab that the left group shows, as for a plain file`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { createTabContent(displayName = "copy") }
      val content = createTabContent(displayName = "original")
      val (file, leftWindow) = openTab(content)
      val plainFile = LightVirtualFile("plain.txt")
      manager.openFile(plainFile, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))
      val rightWindow = manager.windows.single { it !== leftWindow }
      assertThat(rightWindow.fileList).containsExactly(plainFile)
      manager.currentWindow = rightWindow

      val composite = manager.openFile(file, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))

      assertThat(support.splitRequests).isEmpty()
      assertThat(manager.windows).containsExactlyInAnyOrder(leftWindow, rightWindow)
      assertThat(leftWindow.fileList).containsExactly(file)
      assertThat(composite).isSameAs(leftWindow.getComposite(file))
    }

  /**
   * Creates the event of a list that names [file], for example Search Everywhere: no editor and no editor window.
   */
  private fun createFileEvent(action: AnAction, file: VirtualFile): AnActionEvent {
    val dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(CommonDataKeys.VIRTUAL_FILE, file)
      .build()
    return TestActionEvent.createTestEvent(action, dataContext)
  }

  /**
   * Creates the event of an editor tab action that takes the file and the editor window from the context.
   */
  private fun createWindowFileEvent(action: AnAction, file: VirtualFile, window: EditorWindow): AnActionEvent {
    val dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(CommonDataKeys.VIRTUAL_FILE, file)
      .add(EditorWindow.DATA_KEY, window)
      .build()
    return TestActionEvent.createTestEvent(action, dataContext)
  }

  @Test
  fun `Open in Right Split is available for an open tab with a split copy`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport { createTabContent(displayName = "copy") }
      val (file, _) = openTab()
      val openInRightSplit = requireNotNull(ActionManager.getInstance().getAction(IdeActions.ACTION_OPEN_IN_RIGHT_SPLIT))
      val event = createFileEvent(openInRightSplit, file)

      openInRightSplit.update(event)

      assertThat(event.presentation.isEnabledAndVisible).isTrue()
    }

  @Test
  fun `Open in Right Split is hidden for an open tab without a split copy`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport()
      val (file, _) = openTab()
      val openInRightSplit = requireNotNull(ActionManager.getInstance().getAction(IdeActions.ACTION_OPEN_IN_RIGHT_SPLIT))
      val event = createFileEvent(openInRightSplit, file)

      openInRightSplit.update(event)

      assertThat(event.presentation.isEnabledAndVisible).isFalse()
    }

  @Test
  fun `Open in Opposite Group opens a split copy in the opposite group and keeps the original tab`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContent = createTabContent(displayName = "copy")
      val support = registerSupport { copyContent }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val plainFile = LightVirtualFile("plain.txt")
      manager.openFile(plainFile, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))
      val oppositeWindow = manager.windows.single { it !== window }
      val openInOppositeGroup = requireNotNull(ActionManager.getInstance().getAction("OpenEditorInOppositeTabGroup"))
      val event = createWindowFileEvent(openInOppositeGroup, file, window)

      openInOppositeGroup.update(event)
      assertThat(event.presentation.isEnabled).isTrue()
      openInOppositeGroup.actionPerformed(event)

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(window.fileList).containsExactly(file)
      val copy = oppositeWindow.fileList.single { it !== plainFile }
      assertThat(copy).isInstanceOf(ToolWindowEditorTabFile::class.java).isNotSameAs(file)
      assertThat((copy as ToolWindowEditorTabFile).attachedContent(project)).isSameAs(copyContent)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `Open in Opposite Group opens nothing when the support creates no split content`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { null }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val plainFile = LightVirtualFile("plain.txt")
      manager.openFile(plainFile, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = true,
      ))
      val oppositeWindow = manager.windows.single { it !== window }
      val openInOppositeGroup = requireNotNull(ActionManager.getInstance().getAction("OpenEditorInOppositeTabGroup"))
      val event = createWindowFileEvent(openInOppositeGroup, file, window)

      openInOppositeGroup.update(event)
      assertThat(event.presentation.isEnabled).isTrue()
      openInOppositeGroup.actionPerformed(event)

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(window.fileList).containsExactly(file)
      assertThat(oppositeWindow.fileList).containsExactly(plainFile)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `the release of an unopened tab publishes no editor event`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      registerSupport { createTabContent(displayName = "copy") }
      val (file, _) = openTab()
      val tabManager = ToolWindowEditorTabManager.getInstance(project)
      val closedFiles = mutableListOf<VirtualFile>()
      project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
        override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
          closedFiles += file
        }
      })

      val releasedCopy = requireNotNull(tabManager.createSplitCopy(file))
      tabManager.releaseUnopenedSplitCopy(releasedCopy)

      assertThat(releasedCopy.isValid).isFalse()
      assertThat(closedFiles).isEmpty()
    }

  @Test
  @Suppress("DEPRECATION") // Disposer.isDisposed is the clearest check that the content was released.
  fun `a split copy that is closed before its file editor is created is released`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContent = createTabContent(displayName = "copy")
      registerSupport { copyContent }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      // The provider of the copy never returns a file editor, so the composite of the copy stays without one.
      val provider = PendingFileEditorProvider { it is ToolWindowEditorTabFile && it !== file }
      FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(provider), disposable)

      manager.openFile(file, FileEditorOpenOptions(
        requestFocus = true,
        openMode = FileEditorManagerImpl.OpenMode.RIGHT_SPLIT,
        waitForCompositeOpen = false,
      ))
      val copyWindow = manager.windows.single { it !== window }
      val copy = (copyWindow.fileList.single() as ToolWindowEditorTabFile).also { tabFiles += it }
      // The composite of the copy is open, so the open of the split copy did not release the copy.
      assertThat(copy.attachedContent(project)).isSameAs(copyContent)

      manager.closeFile(copy, copyWindow)

      assertThat(copy.isValid).isFalse()
      assertThat(copy.attachedContent(project)).isNull()
      assertThat(Disposer.isDisposed(copyContent)).isTrue()
      assertThat(manager.windows).containsExactly(window)
      assertThat(window.fileList).containsExactly(file)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `a right split batch opens the split copy of an open tab next to a plain file`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val copyContent = createTabContent(displayName = "copy")
      val support = registerSupport { copyContent }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val plainFile = LightVirtualFile("plain.txt")

      assertThat(OpenInRightSplitAction.openInRightSplit(project, listOf(file, plainFile)).await()).isTrue()

      assertThat(support.splitRequests).containsExactly(content)
      assertThat(window.fileList).containsExactly(file)
      val rightWindow = manager.windows.single { it !== window }
      assertThat(rightWindow.fileList).hasSize(2).contains(plainFile)
      val copy = rightWindow.fileList.single { it !== plainFile } as ToolWindowEditorTabFile
      assertThat(copy.attachedContent(project)).isSameAs(copyContent)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }

  @Test
  fun `a right split batch keeps an open tab in its window after a plain file opens the split`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val support = registerSupport { createTabContent(displayName = "copy") }
      val content = createTabContent(displayName = "original")
      val (file, window) = openTab(content)
      val plainFile = LightVirtualFile("plain.txt")

      assertThat(OpenInRightSplitAction.openInRightSplit(project, listOf(plainFile, file)).await()).isTrue()

      assertThat(support.splitRequests).isEmpty()
      assertThat(window.fileList).containsExactly(file)
      assertThat(manager.windows.single { it !== window }.fileList).containsExactly(plainFile)
      assertThat(file.attachedContent(project)).isSameAs(content)
    }
}

/**
 * A provider that hides the other providers of an accepted file and never returns its file editor.
 */
private class PendingFileEditorProvider(private val accepts: (VirtualFile) -> Boolean) : AsyncFileEditorProvider {
  override fun accept(project: Project, file: VirtualFile): Boolean = accepts(file)

  override fun acceptRequiresReadAction(): Boolean = false

  override suspend fun createFileEditor(
    project: Project,
    file: VirtualFile,
    document: Document?,
    editorCoroutineScope: CoroutineScope,
  ): FileEditor = awaitCancellation()

  override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

  override fun getEditorTypeId(): String = "PendingFileEditorProvider"

  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_OTHER_EDITORS
}
