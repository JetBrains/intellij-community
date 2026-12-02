// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.structureView

import com.intellij.ide.FileEditorProvider
import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.SelectInContext
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.StructureViewSelectInTarget
import com.intellij.ide.impl.StructureViewWrapperImpl
import com.intellij.ide.structureView.impl.StructureViewFactoryImpl
import com.intellij.mock.Mock
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectLocator
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.pom.Navigatable
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.seconds

/** The Structure tool window of the frame owner shows the file of the project that [StructureViewWrapperImpl.fileProjectOf] gives. */
@TestApplication
@Timeout(120)
internal class StructureViewFrameGuestTest {
  private val directoryFixture = tempPathFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  private val projects = ArrayList<Project>()
  private val editors = ArrayList<Editor>()

  @AfterEach
  fun closeProjects(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) { editors.forEach(EditorFactory.getInstance()::releaseEditor) }
    // the guests first, as the frame owner closes them itself
    for (project in projects.sortedByDescending(IdeFrameGuests::isFrameGuest)) {
      if (!project.isDisposed) PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun `a text editor gives its project`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val file = LightVirtualFile("guest.txt")

    assertThat(wrapperOf(owner).fileProjectOf(contextOf(owner, textEditorOf(guest, file)), file)).isSameAs(guest)
  }

  @Test
  fun `another editor gives the project of its context`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val file = LightVirtualFile("guest.bin")

    assertThat(wrapperOf(owner).fileProjectOf(contextOf(guest, DynamicStructureFileEditor(file)), file)).isSameAs(guest)
  }

  @Test
  fun `without an editor the project locator gives the project`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val file = LightVirtualFile("guest.txt")
    val wrapper = wrapperOf(owner)

    val fileProject = ProjectLocator.withPreferredProject(file, guest).use { wrapper.fileProjectOf(contextOf(owner, null), file) }

    assertThat(fileProject).isSameAs(guest)
  }

  @Test
  fun `the context of the frame owner gives the frame owner`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    open("guest", frameOwner = owner)
    val file = LightVirtualFile("owner.txt")
    val wrapper = wrapperOf(owner)

    assertThat(wrapper.fileProjectOf(contextOf(owner, textEditorOf(owner, file)), file)).isSameAs(owner)
    assertThat(wrapper.fileProjectOf(contextOf(owner, null), null)).isSameAs(owner)
  }

  @Test
  fun `a frame without guests shows only the files of its project`(): Unit = timeoutRunBlocking {
    val project = open("project", frameOwner = null)
    val other = open("other", frameOwner = null)
    val file = LightVirtualFile("other.txt")
    val wrapper = wrapperOf(project)

    assertThat(wrapper.fileProjectOf(contextOf(project, textEditorOf(other, file)), file)).isSameAs(project)
    assertThat(wrapper.fileProjectOf(contextOf(other, DynamicStructureFileEditor(file)), file)).isSameAs(project)
  }

  @Test
  fun `the close of the shown guest disposes its view`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val wrapper = wrapperOf(owner)
    val file = LightVirtualFile("guest.txt")
    val editor = DynamicStructureFileEditor(file).also { it.isStructureAvailable = true }
    val guestEditorManager = Disposer.newDisposable(disposable)
    guest.replaceService(FileEditorManager::class.java, TestFileEditorManager(file, editor), guestEditorManager)

    withContext(Dispatchers.EDT) {
      ProjectLocator.withPreferredProject(file, guest).use { wrapper.selectCurrentElement(editor, file, false) }
    }
    assertThat(editor.structureView.installed.await(10, TimeUnit.SECONDS)).describedAs("the view of the guest is installed").isTrue()
    withContext(Dispatchers.EDT) { Disposer.dispose(guestEditorManager) }
    PlatformTestUtil.forceCloseProjectWithoutSaving(guest)

    withTimeout(10.seconds) {
      while (!Disposer.isDisposed(editor.structureView)) delay(10)
    }
    withContext(Dispatchers.EDT) { assertThat(wrapper.getStructureView()).isNotSameAs(editor.structureView) }
  }

  @Test
  fun `Select In of a guest shows its file in the tool window of the frame owner`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val ownerFactory = StructureViewFactory.getInstance(owner) as StructureViewFactoryImpl
    initToolWindow(ownerFactory, owner)
    val file = LightVirtualFile("guest.txt")
    val editor = DynamicStructureFileEditor(file).also { it.isStructureAvailable = true }
    guest.replaceService(FileEditorManager::class.java, TestFileEditorManager(file, editor), disposable)

    withContext(Dispatchers.EDT) {
      ProjectLocator.withPreferredProject(file, guest).use { StructureViewSelectInTarget(guest).selectIn(selectInContext(guest, file, editor), false) }
    }

    assertThat(editor.structureView.installed.await(10, TimeUnit.SECONDS)).describedAs("the view of the guest is installed").isTrue()
    withContext(Dispatchers.EDT) {
      assertThat((ownerFactory.structureViewWrapper as StructureViewWrapperImpl).getStructureView()).isSameAs(editor.structureView)
      assertThat(StructureViewFactoryEx.getInstanceEx(guest).structureViewWrapper).isSameAs(ownerFactory.structureViewWrapper)
    }
  }

  /** A wrapper with a visible Structure tool window of [project], which shows a file without structure. */
  private suspend fun wrapperOf(project: Project): StructureViewWrapperImpl {
    val factory = StructureViewFactoryImpl(project, (project as ComponentManagerEx).getCoroutineScope())
    initToolWindow(factory, project)
    return factory.structureViewWrapper as StructureViewWrapperImpl
  }

  private suspend fun initToolWindow(factory: StructureViewFactoryImpl, project: Project) {
    val toolWindowManager = TestToolWindowManager(project)
    project.replaceService(ToolWindowManager::class.java, toolWindowManager, disposable)
    val file = LightVirtualFile("${project.name}.txt")
    project.replaceService(FileEditorManager::class.java, TestFileEditorManager(file, DynamicStructureFileEditor(file)), disposable)
    withContext(Dispatchers.EDT) { factory.initToolWindow(toolWindowManager.structureToolWindow) }
  }

  private fun contextOf(project: Project, editor: FileEditor?): DataContext {
    return SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PlatformCoreDataKeys.FILE_EDITOR, editor).build()
  }

  private suspend fun textEditorOf(project: Project, file: VirtualFile): TextEditor {
    val editor = withContext(Dispatchers.EDT) {
      EditorFactory.getInstance().run { createEditor(createDocument(""), project) }
    }
    editors.add(editor)
    return TestTextEditor(file, editor)
  }

  private fun selectInContext(project: Project, file: VirtualFile, editor: FileEditor): SelectInContext = object : SelectInContext {
    override fun getProject(): Project = project

    override fun getVirtualFile(): VirtualFile = file

    override fun getSelectorInFile(): Any? = null

    override fun getFileEditorProvider(): FileEditorProvider = FileEditorProvider { editor }
  }

  private suspend fun open(name: String, frameOwner: Project?): Project {
    val path = withContext(Dispatchers.IO) { directoryFixture.get().resolve(name).createDirectories() }
    val options = OpenProjectTask(createTestOpenProjectOptions()) {
      isNewProject = true
      if (frameOwner != null) implOptions = OpenProjectImplOptions(frameOwner = frameOwner)
    }
    return checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
      .also { projects.add(it) }
  }
}

private class TestTextEditor(private val file: VirtualFile, private val editor: Editor) : Mock.MyFileEditor(), TextEditor {
  override fun getEditor(): Editor = editor

  override fun getFile(): VirtualFile = file

  override fun canNavigateTo(navigatable: Navigatable): Boolean = false

  override fun navigateTo(navigatable: Navigatable) {
  }
}
