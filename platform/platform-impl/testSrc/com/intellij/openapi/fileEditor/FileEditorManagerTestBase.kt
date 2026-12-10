// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.IdeBundle
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsState
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.ExpandMacroToPathMap
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.impl.EditorOpenTracker
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorTabPreCloseCheck
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.FileEditorProviderManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.FileIdAdapter
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.platform.ide.progress.BackgroundTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.TaskSupport
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.suspender.TaskSuspender
import com.intellij.platform.util.progress.createProgressPipe
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.future.await
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jetbrains.jps.model.serialization.PathMacroUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The fixtures, the hooks and the shared helpers of the [FileEditorManagerImpl] tests.
 */
@Suppress("DEPRECATION")
abstract class FileEditorManagerTestBase {
  @TestDisposable
  protected lateinit var disposable: Disposable
  private val providerDisposables = mutableListOf<Disposable>()

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val fileEditorManagerFixture = projectFixture.fileEditorManagerFixture()

  protected val project: Project
    get() = projectFixture.get()

  protected val manager: FileEditorManagerImpl
    get() = fileEditorManagerFixture.get()

  @BeforeEach
  fun clearEditorStateBeforeTest(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.closeAllFiles()
    EditorHistoryManager.getInstance(project).removeAllFiles()
    (FileEditorProviderManager.getInstance() as FileEditorProviderManagerImpl).clearSelectedProviders()
  }

  @AfterEach
  fun resetUiSettings(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.closeAllFiles()
    EditorOpenTracker.getInstance(project).pendingEditorOpen().join()
    manager.unsplitAllWindow()
    EditorHistoryManager.getInstance(project).removeAllFiles()
    providerDisposables.forEach { Disposer.dispose(it) }
    providerDisposables.clear()
    (FileEditorProviderManager.getInstance() as FileEditorProviderManagerImpl).clearSelectedProviders()
    val template = UISettingsState()
    val uiSettings = UISettings.getInstance().state
    uiSettings.editorTabLimit = template.editorTabLimit
    uiSettings.reuseNotModifiedTabs = template.reuseNotModifiedTabs
    uiSettings.editorTabPlacement = template.editorTabPlacement
  }

  protected fun createRestoreState(vararg files: VirtualFile): EditorSplitterState {
    val adapter = FileIdAdapter.getInstance()
    ApplicationManager.getApplication().replaceService(FileIdAdapter::class.java, object : FileIdAdapter by adapter {
      override fun getFile(fileEntry: FileEntry, virtualFileManager: VirtualFileManager, project: Project): VirtualFile? {
        return files.firstOrNull { it.url == fileEntry.url } ?: adapter.getFile(fileEntry, virtualFileManager, project)
      }
    }, disposable)
    val entries = files.mapIndexed { index, file ->
      """<file current-in-tab="${index == 0}"><entry file="${file.url}" /></file>"""
    }.joinToString("")
    return EditorSplitterState(JDOMUtil.load("<component><leaf>$entries</leaf></component>"))
  }

  protected class PreparationProgress {
    val started = CompletableDeferred<Job>()
    val updates = CopyOnWriteArrayList<String?>()
  }

  protected fun captureFilePreparation(
    file: VirtualFile,
    expectedVisibleInStatusBar: Boolean = true,
    holdProgress: Deferred<Unit>? = null,
  ): PreparationProgress {
    val progress = PreparationProgress()
    val application = ApplicationManager.getApplication()
    val delegate = application.service<TaskSupport>()
    application.replaceService(TaskSupport::class.java, object : TaskSupport by delegate {
      override suspend fun <T> withBackgroundProgressInternal(
        owner: BackgroundTaskOwner,
        title: @NlsContexts.ProgressTitle String,
        cancellation: TaskCancellation,
        suspender: TaskSuspender?,
        visibleInStatusBar: Boolean,
        action: suspend CoroutineScope.() -> T,
      ): T {
        if (title != IdeBundle.message("progress.title.preparing.file", file.name)) {
          return delegate.withBackgroundProgressInternal(owner, title, cancellation, suspender, visibleInStatusBar, action)
        }
        assertThat(cancellation).isInstanceOf(TaskCancellation.Cancellable::class.java)
        assertThat(visibleInStatusBar).isEqualTo(expectedVisibleInStatusBar)
        return coroutineScope {
          val pipe = (this + Dispatchers.Unconfined).createProgressPipe()
          val collector = launch(Dispatchers.Unconfined) {
            pipe.progressUpdates().collect { progress.updates.add(it.text) }
          }
          progress.started.complete(currentCoroutineContext().job)
          try {
            holdProgress?.await()
            pipe.collectProgressUpdates(action)
          }
          finally {
            collector.cancel()
          }
        }
      }
    }, disposable)
    return progress
  }

  /** Registers [provider] as an extension; [module] is the module that declares it, see [com.intellij.openapi.extensions.TechnologyFilter.isApplicable]. */
  protected fun registerProvider(provider: FileEditorProvider, module: PluginDescriptor? = null) {
    val providerDisposable = Disposer.newDisposable()
    Disposer.register(disposable, providerDisposable)
    providerDisposables.add(providerDisposable)
    val bean = FileEditorProviderBean(provider)
    if (module != null) {
      bean.pluginDescriptor = module
    }
    FileEditorProviderBean.EP_NAME.point.registerExtension(bean, providerDisposable)
  }

  protected fun registerPreCloseCheck(check: VirtualFilePreCloseCheck) {
    VirtualFilePreCloseCheck.EP_NAME.point.registerExtension(check, disposable)
  }

  protected fun registerTabPreCloseCheck(check: EditorTabPreCloseCheck) {
    EditorTabPreCloseCheck.EP_NAME.point.registerExtension(check, disposable)
  }

  protected fun getSourceFile(name: String): VirtualFile = getFile("/src/$name")

  protected fun openSourceFile(name: String, focusEditor: Boolean = true): VirtualFile {
    val file = getSourceFile(name)
    manager.openFile(file, focusEditor)
    return file
  }

  protected fun openSourceFiles(vararg names: String) {
    names.forEach { openSourceFile(it) }
  }

  protected fun currentWindow(fileEditorManager: FileEditorManagerEx = manager): EditorWindow {
    return assertThatNotNull(fileEditorManager.currentWindow)
  }

  protected fun getFile(path: String): VirtualFile {
    val fullPath = testDataPath + path
    return assertThatNotNull(StandardFileSystems.local().refreshAndFindFileByPath(fullPath), "Can't find $fullPath")
  }

  protected fun openFiles(femSerialisedText: String) {
    val rootElement = JDOMUtil.load(femSerialisedText)
    val map = ExpandMacroToPathMap()
    map.addMacroExpand(PathMacroUtil.PROJECT_DIR_MACRO_NAME, testDataPath)
    map.substitute(rootElement, true, true)
    runWithModalProgressBlocking(project, "") {
      manager.mainSplitters.restoreEditors(EditorSplitterState(rootElement))
      manager.mainSplitters.windows().flatMap { it.composites() }.forEach {
        it.waitForAvailable()
      }
    }
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
  }

  protected fun assertOpenFiles(vararg fileNames: String) {
    val names = manager.splitters.getAllComposites().map { it.file.name }
    assertThat(names).containsExactly(*fileNames)
  }

  protected fun <T : Any> assertThatNotNull(actual: T?, description: String? = null): T {
    val assertion = assertThat(actual)
    description?.let { assertion.describedAs(it) }
    assertion.isNotNull()
    return actual!!
  }

  companion object {
    @JvmStatic
    protected val projectDirMacro: String = '$' + PathMacroUtil.PROJECT_DIR_MACRO_NAME + '$'

    private val testDataPath: String
      get() = PlatformTestUtil.getPlatformTestDataPath() + "fileEditorManager"

    @JvmStatic
    @Language("XML")
    protected fun getXMLText(fooPinned: Boolean = true): String = """
      <component name="FileEditorManager">
          <leaf>
            <file pinned="false" current="false" current-in-tab="false">
              <entry file="file://$projectDirMacro/src/1.txt">
                <provider selected="true" editor-type-id="text-editor">
                  <state line="0" column="0" selection-start="0" selection-end="0" vertical-scroll-proportion="0.0">
                  </state>
                </provider>
              </entry>
            </file>
            <file pinned="$fooPinned" current="false" current-in-tab="false">
              <entry file="file://$projectDirMacro/src/foo.xml">
                <provider selected="true" editor-type-id="text-editor">
                  <state line="0" column="0" selection-start="0" selection-end="0" vertical-scroll-proportion="0.0">
                  </state>
                </provider>
              </entry>
            </file>
            <file pinned="false" current="true" current-in-tab="true">
              <entry file="file://$projectDirMacro/src/2.txt">
                <provider selected="true" editor-type-id="text-editor">
                  <state line="0" column="0" selection-start="0" selection-end="0" vertical-scroll-proportion="0.0">
                  </state>
                </provider>
              </entry>
            </file>
            <file pinned="false" current="false" current-in-tab="false">
              <entry file="file://$projectDirMacro/src/3.txt">
                <provider selected="true" editor-type-id="text-editor">
                  <state line="0" column="0" selection-start="0" selection-end="0" vertical-scroll-proportion="0.0">
                  </state>
                </provider>
              </entry>
            </file>
          </leaf>
        </component>
      """
  }
}
