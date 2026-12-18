// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.actions

import com.intellij.ide.analysisignore.ANALYSIS_IGNORE_FILE_NAME
import com.intellij.ide.ui.VirtualFileAppearanceListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.workspaceModel.ide.OptionalExclusionContributor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class MarkExcludeRootActionTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @TestDisposable
  lateinit var testDisposable: Disposable

  private lateinit var module: Module
  private lateinit var contentRoot: VirtualFile

  @BeforeEach
  fun setUp() {
    module = projectFixture.get().createModule()
    contentRoot = projectDirFixture.get().newVirtualDirectory("module/content")
    ModuleRootModificationUtil.addContentRoot(module, contentRoot)
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
  }

  @Test
  fun `mark exclude is enabled for a file inside a content root`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/note.txt")
    assertEnabled(MarkExcludeRootAction(), file)
  }

  @Test
  fun `mark exclude is enabled for a mixed file plus directory selection`() {
    val dir = projectDirFixture.get().newVirtualDirectory("module/content/sub")
    val file = projectDirFixture.get().newVirtualFile("module/content/note.txt")
    assertEnabled(MarkExcludeRootAction(), dir, file)
  }

  @Test
  fun `mark exclude is disabled for a file inside an already-excluded directory`() {
    val excluded = projectDirFixture.get().newVirtualDirectory("module/content/excluded")
    val file = projectDirFixture.get().newVirtualFile("module/content/excluded/inside.txt")
    excludeFolderOnContentRoot(excluded)
    assertDisabled(MarkExcludeRootAction(), file)
  }

  @Test
  fun `excluding a file marks it as excluded`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/generated.bin")
    val fileIndex = ProjectFileIndex.getInstance(projectFixture.get())
    assertThat(runReadActionBlocking { fileIndex.isExcluded(file) }).isFalse()

    invoke(MarkExcludeRootAction(), file)

    assertThat(runReadActionBlocking { fileIndex.isExcluded(file) }).isTrue()
  }

  @Test
  fun `unmark selects the line that excluded the file and keeps the file as it is`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/generated.bin")
    val fileIndex = ProjectFileIndex.getInstance(projectFixture.get())

    // The .analysisignore contributor takes the exclusion, and the file of the content root gets the line.
    invoke(MarkExcludeRootAction(), file)
    assertThat(runReadActionBlocking { fileIndex.isExcluded(file) }).isTrue()
    val ignoreFile = requireNotNull(contentRoot.findChild(ANALYSIS_IGNORE_FILE_NAME)) {
      "No $ANALYSIS_IGNORE_FILE_NAME in the content root"
    }
    assertThat(VfsUtilCore.loadText(ignoreFile)).isEqualTo("/generated.bin\n")

    // Cancel Exclusion leaves the line to the user: it opens the file with the line selected.
    assertEnabled(UnmarkRootAction(), file)
    invoke(UnmarkRootAction(), file)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(runReadActionBlocking { fileIndex.isExcluded(file) }).isTrue()
    assertThat(VfsUtilCore.loadText(ignoreFile)).isEqualTo("/generated.bin\n")
    val editorManager = FileEditorManager.getInstance(projectFixture.get())
    ApplicationManager.getApplication().invokeAndWait {
      val editor = (editorManager.getSelectedEditor(ignoreFile) as? TextEditor)?.editor
      assertThat(editor?.selectionModel?.selectedText).isEqualTo("/generated.bin")
      editorManager.closeFile(ignoreFile)
    }
  }

  @Test
  fun `excluding a file fires a virtual-file-appearance event for it`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/generated.bin")
    val changed = mutableListOf<VirtualFile>()
    ApplicationManager.getApplication().messageBus.connect(testDisposable)
      .subscribe(VirtualFileAppearanceListener.TOPIC, VirtualFileAppearanceListener { changed.add(it) })

    invoke(MarkExcludeRootAction(), file)

    assertThat(changed).contains(file)
  }

  @Test
  fun `unmarking a file fires a virtual-file-appearance event for it`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/generated.bin")
    invoke(MarkExcludeRootAction(), file)

    val changed = mutableListOf<VirtualFile>()
    ApplicationManager.getApplication().messageBus.connect(testDisposable)
      .subscribe(VirtualFileAppearanceListener.TOPIC, VirtualFileAppearanceListener { changed.add(it) })

    invoke(UnmarkRootAction(), file)

    assertThat(changed).contains(file)
  }

  @Test
  fun `actions that do not accept files stay disabled when a file is in the selection`() {
    val dir = projectDirFixture.get().newVirtualDirectory("module/content/sub")
    val file = projectDirFixture.get().newVirtualFile("module/content/note.txt")

    val directoryOnlyAction = object : MarkRootActionBase() {
      override fun modifyRoots(file: VirtualFile, entry: ContentEntry) {}
      override fun isEnabled(selection: RootsSelection, module: Module): Boolean = true
    }

    assertEnabled(directoryOnlyAction, dir)
    assertDisabled(directoryOnlyAction, file)
    assertDisabled(directoryOnlyAction, dir, file)
  }

  @Test
  fun `unmark is enabled for a file that an exclusion contributor can cancel`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/contributed.txt")
    maskExclusionContributors(canCancel = true)
    assertEnabled(UnmarkRootAction(), file)
  }

  @Test
  fun `unmark is disabled for a file that no exclusion contributor can cancel`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/contributed.txt")
    maskExclusionContributors(canCancel = false)
    assertDisabled(UnmarkRootAction(), file)
  }

  private fun maskExclusionContributors(canCancel: Boolean) {
    ExtensionTestUtil.maskExtensions(
      ExtensionPointName<OptionalExclusionContributor>("com.intellij.workspaceModel.optionalExclusionContributor"),
      listOf(FakeExclusionContributor(canCancel)),
      testDisposable,
    )
  }

  @Test
  fun `MarkRootGroup switches to Mark File As when selection contains only files`() {
    val file = projectDirFixture.get().newVirtualFile("module/content/note.txt")
    assertThat(isFilesOnlySelection(arrayOf(file))).isTrue()
  }

  @Test
  fun `MarkRootGroup treats a selection containing a directory as not files-only`() {
    val dir = projectDirFixture.get().newVirtualDirectory("module/content/sub")
    val file = projectDirFixture.get().newVirtualFile("module/content/note.txt")
    assertThat(isFilesOnlySelection(arrayOf(dir))).isFalse()
    assertThat(isFilesOnlySelection(arrayOf(dir, file))).isFalse()
  }

  private fun isFilesOnlySelection(files: Array<VirtualFile>): Boolean {
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, projectFixture.get())
      .add(PlatformCoreDataKeys.MODULE, module)
      .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, files)
      .build()
    val event = AnActionEvent.createEvent(MarkRootGroup(), context, Presentation(), "", ActionUiKind.NONE, null)
    return MarkRootGroup.isFilesOnlySelection(event)
  }

  private fun excludeFolderOnContentRoot(file: VirtualFile) {
    ModuleRootModificationUtil.updateModel(module) { model ->
      val entry = model.contentEntries.first { contentEntry ->
        val root = contentEntry.file
        root != null && VfsUtilCore.isAncestor(root, file, false)
      }
      entry.addExcludeFolder(file)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
  }

  private fun invoke(action: AnAction, vararg files: VirtualFile) {
    ApplicationManager.getApplication().invokeAndWait {
      action.actionPerformed(buildEvent(action, files))
    }
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
  }

  private fun assertEnabled(action: AnAction, vararg files: VirtualFile) {
    assertThat(updatePresentation(action, files).isEnabled)
      .withFailMessage { "Expected ${action::class.simpleName} to be enabled for ${files.map { it.name }}" }
      .isTrue()
  }

  private fun assertDisabled(action: AnAction, vararg files: VirtualFile) {
    assertThat(updatePresentation(action, files).isEnabled)
      .withFailMessage { "Expected ${action::class.simpleName} to be disabled for ${files.map { it.name }}" }
      .isFalse()
  }

  private fun updatePresentation(action: AnAction, files: Array<out VirtualFile>): Presentation {
    val event = buildEvent(action, files)
    runReadActionBlocking { action.update(event) }
    return event.presentation
  }

  private fun buildEvent(action: AnAction, files: Array<out VirtualFile>): AnActionEvent {
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, projectFixture.get())
      .add(PlatformCoreDataKeys.MODULE, module)
      .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, files)
      .build()
    return AnActionEvent.createEvent(action, context, Presentation(), "", ActionUiKind.NONE, null)
  }

  private class FakeExclusionContributor(private val canCancel: Boolean) : OptionalExclusionContributor {
    override fun requestExclusion(project: Project, fileOrDir: VirtualFile): Boolean = false
    override fun canCancelExclusion(project: Project, excludedFileOrDir: VirtualFile): Boolean = canCancel
    override fun requestExclusionCancellation(project: Project, excludedFileOrDir: VirtualFile): Boolean = true
  }
}
