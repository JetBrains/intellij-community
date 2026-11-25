// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.impl.EditorHistoryManager
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.getPreferredFocusedComponent
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.content.Content
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon

private val LOG = logger<ToolWindowEditorTabManager>()

/**
 * Manages tool window content shown as editor tabs in a project.
 *
 * @see [ToolWindowEditorTabFile]
 * @see [ToolWindowEditorTabSession]
 * @see [ToolWindowEditorTabPresentation]
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class ToolWindowEditorTabManager(
  private val project: Project,
  private val coroutineScope: CoroutineScope,
) {
  /**
   * Sessions of tool window editor tabs currently attached to this project, keyed by their virtual files.
   *
   * A [ToolWindowEditorTabFile] may exist without a session, for example until the content of a restored tab is created
   * from its [pending state][pendingStateByFile].
   * A session is added once the corresponding tool window content is attached and removed when the tab is closed
   * or invalidated.
   */
  private val sessionByFile = ConcurrentHashMap<ToolWindowEditorTabFile, ToolWindowEditorTabSession>()

  /**
   * Persisted states of restored tabs whose tool window content is not created yet, keyed by their virtual files.
   *
   * [ToolWindowEditorTabFileEditor.setState] adds the state. The content is created from it when the editor is shown
   * for the first time, or earlier when another operation needs the content (see [getOrRestoreSession]).
   */
  private val pendingStateByFile = ConcurrentHashMap<ToolWindowEditorTabFile, ToolWindowEditorTabState>()

  /**
   * The split copies from [createSplitCopy] that have a session.
   *
   * [releaseClosedSplitCopy] uses this set to find a copy that the editor closed without a file editor.
   */
  private val splitCopies = ConcurrentHashMap.newKeySet<ToolWindowEditorTabFile>()

  /**
   * Returns the state of [file] while its tool window content is attached, or `null` if it is not.
   */
  fun getSession(file: ToolWindowEditorTabFile): ToolWindowEditorTabSession? = sessionByFile[file]

  /**
   * Returns the session of [file]. If the content of [file] is not restored yet, restores it from the pending state first.
   *
   * Returns `null` if [file] has neither a session nor a pending state, or if the content cannot be restored.
   * The pending state is removed in both cases, so a failed restore is not repeated.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun getOrRestoreSession(file: ToolWindowEditorTabFile): ToolWindowEditorTabSession? {
    sessionByFile[file]?.let { return it }
    // Remove the state first, so a nested call during the restore does not restore the content again.
    val state = pendingStateByFile.remove(file) ?: return null
    return if (restoreEditorTabFileContent(file, state)) sessionByFile[file] else null
  }

  /** Returns the stored state of [file] while its tool window content is not restored yet, or `null` if there is none. */
  @ApiStatus.Internal
  fun getPendingState(file: ToolWindowEditorTabFile): ToolWindowEditorTabState? = pendingStateByFile[file]

  /**
   * Keeps [state] to restore the content of [file] later. Does nothing if [file] already has a session or a pending state.
   */
  internal fun addPendingState(file: ToolWindowEditorTabFile, state: ToolWindowEditorTabState) {
    if (sessionByFile.containsKey(file)) return
    pendingStateByFile.putIfAbsent(file, state)
  }

  /**
   * Returns the current presentation of [file], or `null` if the file has no attached content yet.
   */
  fun getTabPresentation(file: ToolWindowEditorTabFile): ToolWindowEditorTabPresentation? = sessionByFile[file]?.presentation

  /**
   * Returns the title of [file].
   *
   * If a session presentation is available, its title is returned. Otherwise, a persistent tab
   * falls back to the last known title stored in its [PersistentToolWindowEditorTabPath]. This allows
   * restored tabs to display their title before their presentation is loaded.
   *
   * Returns an empty string if no title is available.
   */
  fun getTabTitle(file: ToolWindowEditorTabFile): @NlsContexts.TabTitle String {
    getTabPresentation(file)?.let { return it.title }

    return file.presentableName
  }

  /**
   * Returns the icon of [file].
   *
   * If a session presentation is available, its icon is returned. Otherwise, a persistent tab
   * falls back to the last known icon stored in its [PersistentToolWindowEditorTabPath]. This allows
   * restored tabs to display their icon before their presentation is loaded.
   *
   * Returns `null` if no icon is available.
   */
  fun getTabIcon(file: ToolWindowEditorTabFile): Icon? {
    getTabPresentation(file)?.let { return it.icon }

    return file.lastKnownIcon
  }

  /**
   * Returns `true` if [createSplitCopy] can create a copy of [file] now.
   *
   * A [ToolWindowEditorTabFile] cannot be shown in two editor groups, because its content holds one component.
   * A split opens a copy instead, if the [ToolWindowEditorTabSupport] of the tool window creates the content for it.
   * A restored tab without content cannot be split until its content is created.
   * No copy is available while editor tabs of tool windows are disabled, see [ToolWindowEditorTabSupportUtil.isEnabled].
   *
   * This method can be called on any thread.
   */
  fun canCreateSplitCopy(file: ToolWindowEditorTabFile): Boolean = findSplitSource(file) != null

  /**
   * Creates the file that a split action opens in the new editor group instead of [file].
   *
   * The content of the copy comes from [ToolWindowEditorTabSupport.createContentForSplit].
   * Returns `null` when [canCreateSplitCopy] is `false` or the support creates no content.
   *
   * The copy holds live content from this moment. The caller opens the copy in the editor
   * and calls [releaseUnopenedSplitCopy] when the editor may have failed to open it.
   */
  @RequiresEdt
  fun createSplitCopy(file: ToolWindowEditorTabFile): ToolWindowEditorTabFile? {
    val (content, support) = findSplitSource(file) ?: return null
    val newContent = support.createContentForSplit(project, content) ?: return null
    return createEditorTabFileForContent(file.toolWindowId, newContent).also { splitCopies.add(it) }
  }

  /**
   * Releases the copy from [createSplitCopy] if the editor did not open it. A copy that is open stays as it is.
   */
  @RequiresEdt
  fun releaseUnopenedSplitCopy(file: ToolWindowEditorTabFile) {
    if (FileEditorManager.getInstance(project).isFileOpen(file)) return
    releaseUnopenedFile(file)
  }

  /**
   * Releases [file] if it is a split copy that the editor closed and that still has its session.
   *
   * [ToolWindowEditorTabFileEditor.dispose] releases a file before the editor publishes [FileEditorManagerListener.fileClosed].
   * A copy still has its session after the close if no file editor was created for it.
   * This occurs when the editor provider fails or when the copy is closed before its file editor is created.
   * A file that is closed to open again keeps its session.
   */
  @RequiresEdt
  internal fun releaseClosedSplitCopy(file: ToolWindowEditorTabFile) {
    if (file !in splitCopies || file.getUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN) == true) return
    releaseUnopenedSplitCopy(file)
  }

  /**
   * Releases the content of [file], a file that the editor does not show, and invalidates the file.
   *
   * Unlike [closeEditorTabFile], this method does not touch the editor history and does not publish
   * [FileEditorManagerListener.fileClosed], because the editor did not open the file.
   */
  @RequiresEdt
  private fun releaseUnopenedFile(file: ToolWindowEditorTabFile) {
    removeSession(file, releaseContent = true)
    file.invalidate()
  }

  /**
   * Removes [file] from the registry and releases its pending state and its session.
   *
   * @param releaseContent whether the session's content should also be released
   */
  @RequiresEdt
  private fun removeSession(file: ToolWindowEditorTabFile, releaseContent: Boolean) {
    ToolWindowEditorTabFileRegistry.getInstance().removeFile(file)
    splitCopies.remove(file)
    val pendingState = pendingStateByFile.remove(file)
    sessionByFile.remove(file)?.close(releaseContent)
    if (pendingState != null) {
      ToolWindowEditorTabPersistenceProviderUtil.getProvider(file.toolWindowId)?.releasePendingState(project, pendingState.contentState)
    }
  }

  /**
   * Returns the content of [file] and the support that creates the content of its split copy, or `null` if no copy is available.
   *
   * This method can be called on any thread.
   */
  private fun findSplitSource(file: ToolWindowEditorTabFile): Pair<Content, ToolWindowEditorTabSupport>? {
    if (!ToolWindowEditorTabSupportUtil.isEnabled()) return null
    val content = getSession(file)?.content ?: return null
    val support = getSupport(file)?.takeIf { it.canCreateContentForSplit(content) } ?: return null
    return content to support
  }

  private fun getSupport(file: ToolWindowEditorTabFile): ToolWindowEditorTabSupport? =
    ToolWindowEditorTabSupportUtil.getSupport(file.toolWindowId)

  /**
   * Creates an editor-tab file for [content] when the content is moved from a tool window to the editor.
   *
   * If the corresponding tool window provides a [ToolWindowEditorTabPersistenceProvider] and [content]
   * can be serialized, a persistent file is created and registered using a newly generated
   * [PersistentToolWindowEditorTabPath]. Otherwise, a transient file is created.
   *
   * The content is attached to the resulting file before it is returned.
   *
   * @param toolWindowId the ID of the tool window that owns [content]
   * @param content the tool window content being moved to the editor
   * @return the file representing [content] in the editor
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun createEditorTabFileForContent(
    toolWindowId: String,
    content: Content,
  ): ToolWindowEditorTabFile {
    val provider = ToolWindowEditorTabPersistenceProviderUtil.getProvider(toolWindowId)

    val persistentFile = if (provider?.canSerialize(content) == true) {
      val path = PersistentToolWindowEditorTabPath(
        projectLocationHash = project.locationHash,
        toolWindowId = toolWindowId,
        persistenceId = UUID.randomUUID().toString(),
      )

      ToolWindowEditorTabFileRegistry.getInstance().getOrCreatePersistentFile(path)
    }
    else {
      null
    }

    val file = persistentFile ?: ToolWindowEditorTabFile(
      toolWindowId = toolWindowId,
      persistentPath = null,
    )

    attachContentToFile(file, content)
    return file
  }

  /**
   * Restores and attaches the tool window content represented by [file] from the persisted [state].
   *
   * The content is deserialized by the [ToolWindowEditorTabPersistenceProvider] registered for the
   * file's tool window. If deserialization succeeds, the restored content is attached to [file],
   * creating its runtime [ToolWindowEditorTabSession].
   *
   * Returns `false` if no persistence provider is registered for the tool window, the provider cannot
   * deserialize the persisted content state, or no session can be attached to the restored content.
   *
   * If content is created but restoration fails, the created content is released before returning `false`.
   *
   * @param file the editor-tab file whose content should be restored
   * @param state the persisted editor-tab state containing the serialized tool window content
   * @return `true` if the content was successfully restored and attached; `false` otherwise
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun restoreEditorTabFileContent(
    file: ToolWindowEditorTabFile,
    state: ToolWindowEditorTabState,
  ): Boolean {
    val provider = ToolWindowEditorTabPersistenceProviderUtil.getProvider(file.toolWindowId) ?: return false

    val content = provider.deserialize(project, state.contentState) ?: return false
    if (attachContentToFile(file, content)) {
      return true
    }

    content.release()
    return false
  }

  /**
   * Attaches [content] to [file] by creating a [ToolWindowEditorTabSession].
   *
   * If [file] already has an associated session, this method does nothing.
   *
   * A session is also not created when the tool window has no registered [ToolWindowEditorTabSupport].
   *
   * The newly created session is registered in [sessionByFile].
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun attachContentToFile(
    file: ToolWindowEditorTabFile,
    content: Content,
  ): Boolean {
    val support = ToolWindowEditorTabSupportUtil.getSupport(file.toolWindowId)
    if (support == null) {
      LOG.error("No ToolWindowEditorTabSupport found for tool window '${file.toolWindowId}'")
      return false
    }

    val presentationFlow = support.getTabPresentationFlow(project, content)
    return attachContentToFile(file, content, presentationFlow)
  }

  /**
   * Attaches [content] to [file] with its presentation driven by [presentationFlow].
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun attachContentToFile(
    file: ToolWindowEditorTabFile,
    content: Content,
    presentationFlow: Flow<ToolWindowEditorTabPresentation>,
  ): Boolean {
    if (sessionByFile.containsKey(file)) return false

    val component = content.component

    val session = ToolWindowEditorTabSession(
      project = project,
      file = file,
      content = content,
      component = component,
      preferredFocusedComponent =
        content.preferredFocusableComponent
        ?: component.getPreferredFocusedComponent()
        ?: component,
      presentationFlow = presentationFlow,
      coroutineScope = coroutineScope.childScope("ToolWindowEditorTabSession[${file.toolWindowId}]"),
    )

    sessionByFile[file] = session

    content.whenDisposed {
      FileEditorManager.getInstance(project).closeFile(file)
    }

    return true
  }

  /**
   * Creates a transient tab file with [content] attached and its presentation driven by [presentationFlow] instead of by
   * a [ToolWindowEditorTabSupport] registered on the extension point.
   *
   * The tests need both halves of that: a presentation they can drive themselves, and a tab that has a session even
   * while its tool window has no support registered.
   */
  @TestOnly
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun createTransientEditorTabFileForTest(
    toolWindowId: String,
    content: Content,
    presentationFlow: Flow<ToolWindowEditorTabPresentation>,
  ): ToolWindowEditorTabFile {
    val file = ToolWindowEditorTabFile(
      toolWindowId = toolWindowId,
      persistentPath = null,
    )

    attachContentToFile(file, content, presentationFlow)
    return file
  }

  /**
   * Closes the editor-tab session.
   *
   * @param releaseContent whether the session's content should also be released;
   * false when ownership of the content is transferred elsewhere
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun closeEditorTabFile(file: ToolWindowEditorTabFile, releaseContent: Boolean) {
    if (file.getUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN) == true) {
      return
    }

    removeSession(file, releaseContent)

    // remove file from recent files
    EditorHistoryManager.getInstance(project).removeFile(file)
    file.invalidate()

    // When the tab is moved from the editor to the tool window,
    // ToolWindowEditorTabFileEditor.dispose() is called. It closes the file via
    // FileEditorManager.closeFile(), which in turn publishes FileEditorManagerListener.fileClosed().
    //
    // RecentlySelectedEditorListener.fileClosed() calls applyFrontendChanges() only when
    // isAllowedInRecentFilesModel() returns false. That result depends on the file's validity
    // and on isIncludedInDocumentHistory().
    //
    // When we drag and drop, the file is still valid, and we don't have enough information to return
    // the correct value from isIncludedInDocumentHistory(). Therefore, publish fileClosed() once
    // more after the required state is available.
    project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
      .fileClosed(FileEditorManager.getInstance(project), file)
  }

  /**
   * Starts the synchronization of [file] with its backend mirror on the scope of this service.
   *
   * The synchronization sends an RPC request, so it must not run on the caller thread. The caller is
   * the frontend file-open listener, which runs on the EDT inside the file-open event.
   *
   * @param editorsWithProviders the editors of [file] and the providers that created them
   */
  @ApiStatus.Internal
  fun scheduleBackendMirrorSync(file: ToolWindowEditorTabFile, editorsWithProviders: List<FileEditorWithProvider>) {
    val editorWithProvider = editorsWithProviders.firstOrNull { it.fileEditor is ToolWindowEditorTabFileEditor } ?: return
    coroutineScope.launch {
      syncToolWindowEditorTabWithBackendMirror(project, file, editorWithProvider)
    }
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): ToolWindowEditorTabManager = project.service()
  }
}

/**
 * Releases a split copy that the editor closed without a file editor.
 *
 * @see ToolWindowEditorTabManager.releaseClosedSplitCopy
 */
internal class ToolWindowEditorTabSplitCopyCloseListener(private val project: Project) : FileEditorManagerListener {
  override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
    if (file is ToolWindowEditorTabFile) {
      ToolWindowEditorTabManager.getInstance(project).releaseClosedSplitCopy(file)
    }
  }
}
