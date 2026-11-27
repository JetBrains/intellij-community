// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionWrapper
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.MouseShortcut
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.navigation.NavigationRequest
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.RequestedEditor
import com.intellij.platform.ide.navigation.requestNavigate
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.concurrent.CompletableFuture
import javax.swing.JComponent
import javax.swing.SwingUtilities

@Internal
class OpenInRightSplitAction : AnAction(), DumbAware, ActionRemoteBehaviorSpecification.Frontend {
  override fun actionPerformed(e: AnActionEvent) {
    if (e.getData(OpenInRightSplitActionProvider.DATA_KEY)?.openInRightSplit(e) == true) {
      return
    }
    val project = getEventProject(e) ?: return
    val file = getVirtualFile(e) ?: return

    val element = e.getData(CommonDataKeys.PSI_ELEMENT) as? Navigatable
    if (element != null && element !is PsiFile) {
      requestNavigate(project,element, rightSplitOptions(), e.dataContext,
                      coroutineScope = e.coroutineScope)
      return
    }

    val selection = if (element == null) e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY).orEmpty() else VirtualFile.EMPTY_ARRAY
    // the context file comes first, because that is the one the new split is created for
    val files = setOfNotNull(file, *selection)
    requestNavigate(project, rightSplitOptions(true), e.dataContext, coroutineScope = e.coroutineScope) {
      readAction {
        files.mapNotNull { NavigationRequest.sourceNavigationRequest(project, file = it, offset = -1) }
      }
    }
  }

  override fun update(e: AnActionEvent) {
    if (e.getData(OpenInRightSplitActionProvider.DATA_KEY)?.canOpenInRightSplit(e) == true) {
      e.presentation.isEnabledAndVisible = true
      return
    }
    val project = e.getData(CommonDataKeys.PROJECT)
    val editor = e.getData(CommonDataKeys.EDITOR)
    val fileEditor = e.getData(PlatformCoreDataKeys.FILE_EDITOR)

    val place = e.place
    if (project == null ||
        fileEditor != null ||
        editor != null ||
        place == ActionPlaces.EDITOR_TAB_POPUP ||
        place == ActionPlaces.EDITOR_POPUP) {
      e.presentation.isEnabledAndVisible = false
      return
    }

    val contextFile = getVirtualFile(e)
    e.presentation.isEnabledAndVisible = contextFile != null && !contextFile.isDirectory &&
                                         canOpenInRightSplit(project, contextFile)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  companion object {
    private fun getVirtualFile(e: AnActionEvent): VirtualFile? = e.getData(CommonDataKeys.VIRTUAL_FILE)

    /**
     * Returns `true` if the right split can show [file] or its split copy.
     * @see FileEditorManagerImpl.canOpenInSplit
     */
    @Internal
    fun canOpenInRightSplit(project: Project, file: VirtualFile): Boolean {
      return FileEditorManagerImpl.canOpenInSplit(FileEditorManagerEx.getInstanceEx(project), file, allowSplitCopy = true)
    }

    /**
     * Submits [files] opening into a single new right split, the first of them being the one the split is created for.
     */
    @JvmStatic
    @JvmOverloads
    fun openInRightSplit(project: Project, files: List<VirtualFile>, requestFocus: Boolean = true): CompletableFuture<Boolean> {
      return requestNavigate(project, rightSplitOptions(requestFocus)) {
        readAction {
          files.mapNotNull { NavigationRequest.sourceNavigationRequest(project, file = it, offset = -1) }
        }
      }
    }

    @Deprecated(
      "Resolves the file type on the calling thread; use the overload which submits a navigation instead",
      ReplaceWith("openInRightSplit(project, listOf(file), requestFocus)"),
    )
    @JvmOverloads
    fun openInRightSplit(project: Project, file: VirtualFile, element: Navigatable? = null, requestFocus: Boolean = true): EditorWindow? {
      val fileEditorManager = FileEditorManagerEx.getInstanceEx(project)
      if (!fileEditorManager.canOpenFile(file)) {
        element?.navigate(requestFocus)
        return null
      }

      val workspaceManager = WorkspaceFileEditorManager.getInstance(project)
      // the right split needs a current window, and an open file with a forbidden split stays in its window
      val editorWindow = if (workspaceManager.currentWindow != null && canOpenInRightSplit(project, file)) {
        val activation = rightSplitActivation(project, requestFocus)
        (fileEditorManager.openBlocking(EditorOpenRequest(file, activation, EditorTabPlace.RightSplit, waitForAvailability = false)) as? EditorComposite)
          ?.let { workspaceManager.windowOf(it) }
      }
      else {
        null
      }
      if (editorWindow == null) {
        element?.navigate(requestFocus) ?: fileEditorManager.openBlocking(EditorOpenRequest(
          file = file,
          activation = if (requestFocus) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
          place = inputEventTabPlace(),
          waitForAvailability = false,
        ))
        return null
      }

      if (element != null && element !is PsiFile) {
        ApplicationManager.getApplication().invokeLater({ element.navigate(requestFocus) }, project.disposed)
      }
      return editorWindow
    }

    fun overrideDoubleClickWithOneClick(component: JComponent) {
      val action = ActionManager.getInstance().getAction(IdeActions.ACTION_OPEN_IN_RIGHT_SPLIT) ?: return
      val set = action.shortcutSet
      for (shortcut in set.shortcuts) {
        if (shortcut is MouseShortcut) {
          //convert double click -> one click
          if (shortcut.clickCount == 2) {
            val customSet = CustomShortcutSet(MouseShortcut(shortcut.button, shortcut.modifiers, 1))
            AnActionWrapper(action).registerCustomShortcutSet(customSet, component)
          }
        }
      }
    }
  }
}

/**
 * The activation of a tab that opens in the right split. With no focus request, a right window of the current window
 * selects the new tab, and a new split window gets the tab in the background.
 */
@RequiresEdt
internal fun rightSplitActivation(project: Project, requestFocus: Boolean): EditorTabActivation {
  return when {
    requestFocus -> EditorTabActivation.FOCUS
    hasRightWindow(WorkspaceFileEditorManager.getInstance(project).currentWindow) -> EditorTabActivation.SELECT
    else -> EditorTabActivation.BACKGROUND
  }
}

/** `true`: [window] is the first part of its splitter, and the second part is a window. */
private fun hasRightWindow(window: EditorWindow?): Boolean {
  val splitter = window?.component?.parent as? Splitter ?: return false
  val second = splitter.secondComponent
  return second !== window.component && window.owner.windows().any { SwingUtilities.isDescendingFrom(second, it.component) }
}

private fun rightSplitOptions(requestFocus: Boolean = true) = NavigationOptions
  .defaultOptions()
  .requestFocus(requestFocus)
  .openInRightSplit(true)
  .requestedEditor(RequestedEditor.None)

@Internal
interface OpenInRightSplitActionProvider {
  companion object {
    val DATA_KEY: DataKey<OpenInRightSplitActionProvider> = DataKey.create("OpenInRightSplitActionProvider")
  }
  fun canOpenInRightSplit(e: AnActionEvent): Boolean
  fun openInRightSplit(e: AnActionEvent): Boolean
}
