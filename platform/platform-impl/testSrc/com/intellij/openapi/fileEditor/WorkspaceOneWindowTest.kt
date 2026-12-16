// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.actions.CloseAllEditorsAction
import com.intellij.ide.actions.CloseEditorAction
import com.intellij.lang.LangBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataMap
import com.intellij.openapi.actionSystem.DataProvider
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TwoProjectWorkspace
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The tabs of two member projects in the one tree of the workspace. */
@TestApplication
internal class WorkspaceOneWindowTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  fun tabsOfTwoProjectsShareOneWindow(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)

    val window = setup.workspaceManager.windows.single()
    assertThat(window.composites().toList()).containsExactly(a, b)
    assertThat(window.composites().map { it.project }.toList()).containsExactly(setup.hostProject, setup.memberProject)
  }

  @Test
  fun projectCloseOfTheMemberClosesItsTabsInEachWindow(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val mainTab = setup.memberManager.open(EditorOpenRequest(setup.createFile(setup.memberProject, "b1.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val fileInDetachedWindow = setup.createFile(setup.memberProject, "b2.txt")
    val detachedTab = setup.memberManager.open(EditorOpenRequest(fileInDetachedWindow, EditorTabActivation.SELECT, EditorTabPlace.NewWindow(false))) as EditorComposite
    val detachedWindow = setup.workspaceManager.windowOf(detachedTab)!!
    try {
      assertThat(detachedWindow.owner.isFloating).isTrue()
      assertThat(setup.workspaceManager.windowOf(mainTab)).isNotSameAs(detachedWindow)

      setup.memberManager.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.PROJECT_CLOSED))

      assertThat(setup.workspaceManager.windows.flatMap { it.composites().toList() }).isEmpty()
      assertThat(detachedWindow.composites().toList()).isEmpty()
      assertThat(setup.memberManager.openFiles).isEmpty()
    }
    finally {
      // a text editor is released on the EDT, so the tabs close before the fixture ends
      detachedWindow.closeTabs(detachedWindow.composites().toList(), EditorClosePurpose.PROGRAM)
    }
  }

  @Test
  fun memberCloseRemovesOnlyTheTabsOfItsProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)

    (setup.workspaceManager as WorkspaceFileEditorManagerImpl).memberClosing(setup.memberProject)

    assertThat(setup.workspaceManager.windows.flatMap { it.composites().toList() }).containsExactly(a)
    assertThat(b.isDisposeStarted).isTrue()
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun trimToSizeClosesThePreviewTabOfTheMemberAndKeepsThePinnedTabOfTheHost(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val a = setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, pin = true)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, preview = EditorTabPreview.FORCED_PREVIEW)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)
    assertThat(a.isPinned).isTrue()
    assertThat(b.isPreview).isTrue()

    window.trimToSize(fileToIgnore = null, transferFocus = false)

    assertThat(window.composites().toList()).containsExactly(a)
    assertThat(setup.hostManager.openFiles).containsExactly(file)
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun projectManagerAnswersForTheWorkspaceTree(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    openOneTabInEachProject(setup)

    val windows = setup.workspaceManager.windows
    assertThat(windows).isNotEmpty()
    assertThat(FileEditorManagerEx.getInstanceEx(setup.hostProject).windows).containsExactly(*windows)
    assertThat(FileEditorManagerEx.getInstanceEx(setup.memberProject).windows).containsExactly(*windows)
  }

  @Test
  @Suppress("DEPRECATION")
  fun closeFileOfTheMemberClosesItsTabAfterTheTabOfTheHost(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val a = setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)

    setup.memberManager.closeFile(file)

    assertThat(window.composites().toList()).containsExactly(a)
    assertThat(setup.hostManager.openFiles).containsExactly(file)
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun closeCallsTheListenerOfTheProjectOfTheTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (_, b) = openOneTabInEachProject(setup)
    val disposable = Disposer.newDisposable()
    try {
      val hostClosed = closedFilesOf(setup.hostProject, disposable)
      val memberClosed = closedFilesOf(setup.memberProject, disposable)

      setup.workspaceManager.windowOf(b)!!.closeTabs(listOf(b), EditorClosePurpose.PROGRAM)

      assertThat(memberClosed).containsExactly(b.file)
      assertThat(hostClosed).isEmpty()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun selectionMakesTheProjectActive(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceManager.windowOf(b)!!
    window.setSelectedComposite(a, focusEditor = false)
    awaitActiveProject(setup, setup.hostProject)

    window.setSelectedComposite(b, focusEditor = false)

    awaitActiveProject(setup, setup.memberProject)
  }

  @Test
  fun openWithFocusMakesTheProjectActive(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    awaitActiveProject(setup, setup.memberProject)

    setup.hostManager.open(EditorOpenRequest(a.file, EditorTabActivation.FOCUS))

    assertThat(setup.workspaceManager.windowOf(a)).isNotNull().isSameAs(setup.workspaceManager.windowOf(b))
    awaitActiveProject(setup, setup.hostProject)
  }

  @Test
  fun closeAllClosesTheTabsOfBothProjects(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, setup.hostProject)
      .add(EditorWindow.DATA_KEY, window)
      .build()

    CloseAllEditorsAction().actionPerformed(TestActionEvent.createTestEvent(context))

    assertThat(setup.workspaceManager.windows.flatMap { it.composites().toList() }).isEmpty()
    assertThat(setup.hostManager.openFiles).isEmpty()
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun oneFileInTwoProjectsGivesTwoTabs(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")

    val a = setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite

    assertThat(b).isNotSameAs(a)
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)
    assertThat(window.composites().map { it.project }.toList()).containsExactly(setup.hostProject, setup.memberProject)
    assertThat(setup.hostManager.openFiles).containsExactly(file)
    assertThat(setup.memberManager.openFiles).containsExactly(file)
  }

  @Test
  @Suppress("DEPRECATION")
  fun selectionAcrossProjectsGivesTheNullRuleEvents(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val events = ArrayList<String>()
    for (project in listOf(setup.hostProject, setup.memberProject)) {
      project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
        override fun selectionChanged(event: FileEditorManagerEvent) {
          events.add("${project.name}: ${event.oldFile?.name} -> ${event.newFile?.name}")
        }
      })
    }
    setup.workspace.messageBus.connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        events.add("workspace of ${event.manager.project.name}: ${event.oldFile?.name} -> ${event.newFile?.name}")
      }
    })
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceManager.windowOf(b)!!
    window.setSelectedComposite(a, focusEditor = false)
    waitUntil({ "The events are $events" }) { "workspace of app: b.txt -> a.txt" in events }
    events.clear()

    window.setSelectedComposite(b, focusEditor = false)

    val expected = listOf("app: a.txt -> null", "lib: null -> b.txt", "workspace of lib: a.txt -> b.txt")
    waitUntil({ "The events are $events, not $expected" }) { events.containsAll(expected) }
    assertThat(events).containsExactly(*expected.toTypedArray())
    assertThat(setup.hostManager.selectedEditor).isNull()
    assertThat(setup.memberManager.selectedEditor?.file).isEqualTo(b.file)
  }

  @Test
  fun closeEditorActionClosesTheTabOfTheProjectOfTheContext(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val a = setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, setup.memberProject)
      .add(CommonDataKeys.VIRTUAL_FILE, file)
      .add(EditorWindow.DATA_KEY, window)
      .build()

    CloseEditorAction().actionPerformed(TestActionEvent.createTestEvent(context))

    assertThat(window.composites().toList()).containsExactly(a)
    assertThat(setup.hostManager.openFiles).containsExactly(file)
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun sameFileNameQualifiesOnlyTheMemberProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a = setup.hostManager.open(EditorOpenRequest(setup.createFile(setup.hostProject, "Main.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val other = setup.hostManager.open(EditorOpenRequest(setup.createFile(setup.hostProject, "Other.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(setup.createFile(setup.memberProject, "Main.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, other, b)

    val expectedA = "Main.txt"
    val expectedB = LangBundle.message("editor.tab.title.qualified", setup.memberProject.name, "Main.txt")
    waitUntil({ "The tab texts are ${tabTexts(window)}, not $expectedA and $expectedB" }) {
      tabText(window, a) == expectedA && tabText(window, b) == expectedB
    }
    assertThat(tabText(window, other)).isEqualTo("Other.txt")
  }

  @Test
  fun tooltipNamesOnlyMemberProjects(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (hostTab, memberTab) = openOneTabInEachProject(setup)

    val hostTooltip = setup.hostManager.getFileTooltipHtml(hostTab.file, hostTab).toString()
    assertThat(hostTooltip).startsWith("<html>").endsWith("</html>")
    assertThat(hostTooltip).doesNotContain("Project: ${setup.hostProject.name}")

    val memberTooltip = setup.memberManager.getFileTooltipHtml(memberTab.file, memberTab).toString()
    assertThat(memberTooltip).startsWith("<html>").endsWith("</html>")
    assertThat(memberTooltip)
      .contains("<div>Project: ${setup.memberProject.name}</div>")
      .doesNotContain("<br>")
    assertThat(memberTooltip.indexOf("<html>")).isEqualTo(memberTooltip.lastIndexOf("<html>"))
    assertThat(memberTooltip.indexOf("</html>")).isEqualTo(memberTooltip.lastIndexOf("</html>"))
  }

  @Test
  fun tooltipDoesNotRepeatProjectNamedByProvider(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val (_, memberTab) = openOneTabInEachProject(setup)
      val provider = object : EditorTabTitleProvider {
        override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = null

        override fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): HtmlChunk? =
          if (virtualFile === memberTab.file) HtmlChunk.text("Source project: source") else null

        override fun hasProjectNameInEditorTabTooltip(project: Project, virtualFile: VirtualFile): Boolean =
          virtualFile === memberTab.file
      }
      EditorTabTitleProvider.EP_NAME.point.registerExtension(provider, LoadingOrder.FIRST, disposable)

      val tooltip = setup.memberManager.getFileTooltipHtml(memberTab.file, memberTab).toString()
      assertThat(tooltip)
        .contains("Source project: source")
        .doesNotContain("Project: ${setup.memberProject.name}")
    }

  @Test
  fun tabRowProjectIsTheProjectOfTheSelectedTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceManager.windowOf(a)!!

    window.setSelectedComposite(b, focusEditor = false)
    assertThat(projectOfTabRow(window)).isSameAs(setup.memberProject)

    window.setSelectedComposite(a, focusEditor = false)
    assertThat(projectOfTabRow(window)).isSameAs(setup.hostProject)

    assertThat(window.closeTabs(listOf(a, b), EditorClosePurpose.PROGRAM, keepEmptyWindow = true)).isTrue()
    assertThat(window.tabCount).isZero()
    assertThat(projectOfTabRow(window)).isNull()
  }

  @Test
  fun backSelectsTheTabOfTheOtherProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceManager.windowOf(b)!!
    window.setSelectedComposite(a, focusEditor = false)
    awaitActiveProject(setup, setup.hostProject)
    // the tab row changes the selection in a command, so the command records the place of a as a back place
    window.setSelectedComposite(b, focusEditor = false)
    awaitActiveProject(setup, setup.memberProject)
    val history = IdeDocumentHistory.getInstance(setup.memberProject)
    assertThat(history.backPlaces.lastOrNull()?.file).isEqualTo(a.file)

    history.back()

    waitUntil({ "The selected tab is ${window.selectedComposite?.file}, not ${a.file}" }) { window.selectedComposite === a }
    assertThat(window.composites().toList()).containsExactly(a, b)
  }

  @Test
  fun detachedWindowTakesTabsOfBothProjects(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val fileA = setup.createFile(setup.hostProject, "a.txt")
    val fileB = setup.createFile(setup.memberProject, "b.txt")
    val a = setup.hostManager.openFile(fileA, FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.NEW_WINDOW)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    try {
      assertThat(window.owner.isFloating).isTrue()

      val b = setup.memberManager.open(EditorOpenRequest(fileB, EditorTabActivation.SELECT, window.tabPlace())) as EditorComposite

      assertThat(setup.workspaceManager.windowOf(b)).isSameAs(window)
      assertThat(window.composites().toList()).containsExactly(a, b)
      assertThat(window.composites().map { it.project }.toList()).containsExactly(setup.hostProject, setup.memberProject)
    }
    finally {
      // a text editor is released on the EDT, so the tabs close before the fixture ends
      window.closeTabs(window.composites().toList(), EditorClosePurpose.PROGRAM)
    }
  }

  private fun tabText(window: EditorWindow, composite: EditorComposite): String? = window.findTabByComposite(composite)?.text

  private fun tabTexts(window: EditorWindow): List<String> = window.tabbedPane.tabs.tabs.map { it.text }

  /** The `PROJECT` value that the tab row of [window] gives to the data context. */
  private fun projectOfTabRow(window: EditorWindow): Project? {
    var result: Project? = null
    window.tabbedPane.editorTabs.uiDataSnapshot(object : DataSink {
      override fun <T : Any> set(key: DataKey<T>, data: T?) {
        if (key.name == CommonDataKeys.PROJECT.name) {
          result = data as Project?
        }
      }

      override fun <T : Any> setNull(key: DataKey<T>) {
      }

      override fun <T : Any> lazyValue(key: DataKey<T>, data: (DataMap) -> T?) {
      }

      override fun <T : Any> lazyNull(key: DataKey<T>) {
      }

      override fun uiDataSnapshot(provider: UiDataProvider) {
        provider.uiDataSnapshot(this)
      }

      override fun dataSnapshot(provider: DataSnapshotProvider) {
        provider.dataSnapshot(this)
      }

      override fun uiDataSnapshot(provider: DataProvider) {
      }
    })
    return result
  }

  private fun activeProjectOf(setup: TwoProjectWorkspace): Project = WindowManagerEx.getInstanceEx().getActiveProject(setup.hostProject)

  /** Waits until [expected] is the active project. The selection reaches the active project later, on a thread of the scope of the tree. */
  private suspend fun awaitActiveProject(setup: TwoProjectWorkspace, expected: Project) {
    waitUntil({ "The active project is ${activeProjectOf(setup)}, not $expected" }) { activeProjectOf(setup) === expected }
  }

  private suspend fun openOneTabInEachProject(setup: TwoProjectWorkspace): kotlin.Pair<EditorComposite, EditorComposite> {
    val a = setup.hostManager.open(EditorOpenRequest(setup.createFile(setup.hostProject, "a.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(setup.createFile(setup.memberProject, "b.txt"), EditorTabActivation.SELECT)) as EditorComposite
    return a to b
  }

  /** The files that `fileClosed` of the bus of [project] gives, until [disposable] ends. */
  private fun closedFilesOf(project: Project, disposable: Disposable): List<VirtualFile> {
    val result = ArrayList<VirtualFile>()
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        result.add(file)
      }
    })
    return result
  }
}
