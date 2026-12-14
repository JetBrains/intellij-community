// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.ide.projectView.impl

import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.codeWithMe.ClientId
import com.intellij.ide.DataManager
import com.intellij.ide.FileEditorProvider
import com.intellij.ide.FileSelectInContext
import com.intellij.ide.SelectInContext
import com.intellij.ide.SelectInTarget
import com.intellij.ide.SmartSelectInContext
import com.intellij.ide.impl.getSelectInPrefetchers
import com.intellij.ide.impl.prefetchForSelectIn
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.scopeView.ScopeViewPane
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.sync.OverflowSemaphore
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.PsiUtilCore
import com.intellij.util.SlowOperations
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

@VisibleForTesting
fun isSelectInProjectViewServiceBusy(project: Project):Boolean = project.serviceOrNull<SelectInProjectViewImpl>()?.isBusy == true

@ApiStatus.Internal
open class SelectInProjectViewImpl(
  private val project: Project,
  private val coroutineScope: CoroutineScope,
) {

  private val semaphore = OverflowSemaphore(permits = 1, overflow = BufferOverflow.DROP_OLDEST)
  private var tasks = AtomicInteger()
  internal val isBusy: Boolean get() = tasks.get() > 0

  // Overload instead of a default value to allow for the last-lambda-outside syntax.
  private fun invokeWithSemaphore(taskName: String, task: suspend () -> Unit) {
    invokeWithSemaphore(taskName, task, null)
  }

  private fun invokeWithSemaphore(taskName: String, task: suspend () -> Unit, onDone: (() -> Unit)?) {
    if (LOG.isDebugEnabled) {
      LOG.debug("Attempting to start $taskName")
    }
    coroutineScope.launch(
      CoroutineName(taskName) + ClientId.coroutineContext(),
      start = CoroutineStart.UNDISPATCHED
    ) {
      try {
        tasks.incrementAndGet()
        semaphore.withPermit {
          yield() // Ensure the coroutine is redispatched, even if withPermit() didn't suspend, to free the EDT.
          if (LOG.isDebugEnabled) {
            LOG.debug("Started $taskName")
          }
          task()
        }
      }
      finally {
        try {
          onDone?.invoke()
        }
        finally {
          tasks.decrementAndGet()
          if (LOG.isDebugEnabled) {
            LOG.debug("Finished $taskName")
          }
        }
      }
    }
  }

  fun selectInCurrentTarget(fileEditor: FileEditor?, invokedManually: Boolean) {
    invokeWithSemaphore("SelectInProjectViewImpl.selectInCurrentTarget") {
      doSelectInCurrentTarget(fileEditor, invokedManually)
    }
  }

  /**
   * Selects the file of the selected editor of [composite]. The project of [composite] gives the file. A `null` [composite]
   * or a composite with no selected editor stands for the selected editors of the frame.
   */
  fun selectInCurrentTarget(composite: EditorComposite?, invokedManually: Boolean) {
    invokeWithSemaphore("SelectInProjectViewImpl.selectInCurrentTarget") {
      if (LOG.isDebugEnabled) {
        LOG.debug("selectInCurrentTarget: composite=$composite, invokedManually=$invokedManually")
      }
      val editorsToCheck = composite?.let { c -> c.selectedEditor?.let { listOf(c.project to it) } } ?: allEditors()
      selectInCurrentTarget(invokedManually, editorsToCheck)
    }
  }

  private suspend fun doSelectInCurrentTarget(fileEditor: FileEditor?, invokedManually: Boolean) {
      if (LOG.isDebugEnabled) {
        LOG.debug("doSelectInCurrentTarget: fileEditor=$fileEditor, invokedManually=$invokedManually")
      }
      // A given editor comes from a change of the selected tab of this project, see ProjectViewImpl.MyAutoScrollFromSourceHandler.
      val editorsToCheck = if (fileEditor == null) allEditors() else listOf(project to fileEditor)
      selectInCurrentTarget(invokedManually, editorsToCheck)
  }

  /** Each entry of [editorsToCheck] is a file editor and the project whose file editor manager holds it. */
  private suspend fun selectInCurrentTarget(invokedManually: Boolean, editorsToCheck: List<Pair<Project, FileEditor>>) {
    for ((editorProject, fileEditor) in editorsToCheck) {
      if (
        !invokedManually &&
        AdvancedSettings.getBoolean("project.view.do.not.autoscroll.to.libraries") &&
        readAction { fileEditor.file?.let { file -> ProjectFileIndex.getInstance(editorProject).isInLibrary(file) } == true }
      ) {
        if (LOG.isDebugEnabled) {
          LOG.debug("Skipping $fileEditor because the file is in a library and autoscroll to libraries is off")
        }
        continue
      }
      val psiFilePointer = getPsiFilePointer(editorProject, fileEditor)
      if (psiFilePointer != null) {
        if (LOG.isDebugEnabled) {
          LOG.debug("Trying to select using $fileEditor with psiFilePointer=$psiFilePointer")
        }
        withContext(Dispatchers.EDT) {
          val selectInContext = createSelectInContext(editorProject, psiFilePointer, fileEditor)
          if (LOG.isDebugEnabled) {
            LOG.debug("Created select-in context and delegating to it: $selectInContext")
          }
          selectInContext.selectInCurrentTarget(project, requestFocus = invokedManually)
        }
        break
      }
    }
  }

  /**
   * The selected editors of the frame and their projects: the selected tab first, then the selected tab of each window.
   *
   * The tabs of a frame can belong to several projects, see [WorkspaceFileEditorManager], and the file editor manager of
   * one project answers only for its own tabs. So the workspace manager gives the selection, and each composite gives
   * its project.
   *
   * A remote client has tabs of its own, outside of the tree, see [com.intellij.openapi.fileEditor.ClientFileEditorManager].
   * Its selection comes from the file editor manager of the project.
   */
  private suspend fun allEditors(): List<Pair<Project, FileEditor>> = withContext(Dispatchers.EDT) {
    if (!ClientId.isCurrentlyUnderLocalId) {
      val fileEditorManager = project.serviceAsync<FileEditorManager>()
      return@withContext (listOfNotNull(fileEditorManager.selectedEditor) + fileEditorManager.selectedEditors).distinct().map { project to it }
    }
    val workspaceManager = WorkspaceFileEditorManager.getInstanceAsync(project)
    val composites = listOfNotNull(workspaceManager.selectedComposite) + workspaceManager.selectedComposites
    composites.mapNotNull { composite -> composite.selectedEditor?.let { composite.project to it } }.distinct()
  }

  private suspend fun getPsiFilePointer(project: Project, fileEditor: FileEditor): SmartPsiElementPointer<PsiFile>? =
    withContext(Dispatchers.EDT) {
      if (fileEditor is TextEditor) {
        fileEditor.nullIfInvalid()?.editor?.nullIfDisposed()?.let { editor ->
          readAction {
            if (project.serviceOrNull<PsiDocumentManager>() == null) return@readAction null
            EditorContextManager.getPsiFileForEditor(editor, project)?.let { psiFile ->
              project.serviceOrNull<SmartPointerManager>()?.createSmartPsiElementPointer(psiFile)
            }
          }
        }
      }
      else {
        fileEditor.nullIfInvalid()?.file?.let { virtualFile ->
          readAction {
            virtualFile.nullIfInvalid()?.let { validVirtualFile ->
              project.serviceOrNull<PsiManager>()?.findFile(validVirtualFile)?.let { psiFile ->
                project.serviceOrNull<SmartPointerManager>()?.createSmartPsiElementPointer(psiFile)
              }
            }
          }
        }
      }
    }

  private fun createSelectInContext(project: Project, psiFilePointer: SmartPsiElementPointer<PsiFile>, fileEditor: FileEditor): SelectInContext {
    val dataContext = DataManager.getInstance().getDataContext(fileEditor.component)
    val providedSelectInContext = dataContext.getData(SelectInContext.DATA_KEY)
    return when {
      providedSelectInContext != null -> {
        providedSelectInContext
      }
      fileEditor is TextEditor -> {
        EditorSelectInContext(project, psiFilePointer, fileEditor)
      }
      else -> {
        SimpleSelectInContext(project, psiFilePointer, fileEditor)
      }
    }
  }

  fun ensureSelected(
    paneId: String,
    virtualFile: VirtualFile?,
    elementSupplier: Supplier<Any?>,
    requestFocus: Boolean,
    allowSubIdChange: Boolean,
    result: ActionCallback?,
  ) {
    invokeWithSemaphore(
      "SelectInProjectViewImpl.ensureSelected",
      task = {
        doEnsureSelected(paneId, virtualFile, elementSupplier, requestFocus, allowSubIdChange, result)
      },
      onDone = {
        if (result?.isProcessed == false) { // exception, or coroutine cancelled
          result.setRejected()
        }
      },
    )
  }

  private suspend fun doEnsureSelected(
    paneId: String,
    virtualFile: VirtualFile?,
    elementSupplier: Supplier<Any?>,
    requestFocus: Boolean,
    allowSubIdChange: Boolean,
    result: ActionCallback?,
  ) {
      if (LOG.isDebugEnabled) {
        LOG.debug("doEnsureSelected: " +
                  "paneId=$paneId, " +
                  "virtualFile=$virtualFile, " +
                  "elementSupplier=$elementSupplier, " +
                  "requestFocus=$requestFocus, " +
                  "allowSubIdChange=$allowSubIdChange, " +
                  "result=$result"
        )
      }
      val projectView = project.serviceOrNull<ProjectView>() as ProjectViewImpl?
      if (projectView == null) {
        LOG.debug("Not selecting anything because there is no project view")
        result?.setRejected()
        return
      }
      val pane = if (requestFocus) null else projectView.getProjectViewPaneById(paneId)
      val target = if (pane == null) null else projectView.getProjectViewSelectInTarget(pane)
      if (!allowSubIdChange) {
        if (LOG.isDebugEnabled) {
          LOG.debug("SubId change not allowed, checking: " +
                    "pane=$pane, " +
                    "target=$target, " +
                    "virtualFile=$virtualFile, " +
                    "and isSubIdSelectable"
          )
        }
        val isSelectableInCurrentSubId =
          if (pane == null || target == null || virtualFile == null) {
            if (LOG.isDebugEnabled) {
              LOG.debug("File $virtualFile is NOT selectable because there's not enough non-null parameters to go on, not selecting anything")
            }
            false
          }
          else {
            val isSubIdSelectable = readAction {
              target.isSubIdSelectable(pane.subId, FileSelectInContext(project, virtualFile, null))
            }
            if (LOG.isDebugEnabled && !isSubIdSelectable) {
              LOG.debug("File $virtualFile is NOT selectable in $pane with target $target and changing subId is not allowed, not selecting anything")
            }
            isSubIdSelectable
          }
        if (!isSelectableInCurrentSubId) {
          return
        }
      }
      val visibleAndSelectedUserObject = withContext(Dispatchers.EDT) {
        pane?.visibleAndSelectedUserObject
      }
      if (LOG.isDebugEnabled && !requestFocus) { // if requestFocus, pane is always null
        LOG.debug("Currently visible and selected node is $visibleAndSelectedUserObject")
      }

      data class SelectionContext(
        val isAlreadyVisibleAndSelected: Boolean,
        val virtualFile: VirtualFile?,
      )

      val context = readAction {
        val suppliedElement = elementSupplier.get()
        val elementToSelect = suppliedElement ?: virtualFile ?: return@readAction null
        if (LOG.isDebugEnabled) {
          LOG.debug("Element to select is $elementToSelect (from ${if (suppliedElement == null) "virtual file" else "supplier"})")
        }
        val isAlreadyVisibleAndSelected = visibleAndSelectedUserObject != null && visibleAndSelectedUserObject.canRepresent(elementToSelect)
        if (LOG.isDebugEnabled && isAlreadyVisibleAndSelected) {
          LOG.debug("This element is already visible and selected")
        }
        SelectionContext(
          isAlreadyVisibleAndSelected,
          virtualFile ?: (elementToSelect as? PsiElement)?.virtualFile
        )
      }
      if (LOG.isDebugEnabled) {
        LOG.debug("The selection context is $context")
      }
      if (context == null || context.isAlreadyVisibleAndSelected || context.virtualFile == null) {
        LOG.debug("Nothing to do")
        result?.setDone()
        return
      }
      withContext(Dispatchers.EDT) {
        LOG.debug("Delegating back to the project view")
        projectView.select(elementSupplier, context.virtualFile, requestFocus, result)
      }
  }

  fun selectInAnyTarget(context: SelectInContext, targets: Collection<SelectInTarget>, requestFocus: Boolean) {
    invokeWithSemaphore("SelectInProjectViewImpl.selectInAnyTarget") {
      doSelectInAnyTarget(context, targets, requestFocus)
    }
  }

  private suspend fun doSelectInAnyTarget(context: SelectInContext, targets: Collection<SelectInTarget>, requestFocus: Boolean) {
    LOG.debug { "doSelectInAnyTarget: context=$context, targets=$targets, requestFocus=$requestFocus" }
    prefetchForSelectIn(context, getSelectInPrefetchers(context))
    for (target in targets) {
      val canSelect = readAction { target.canSelect(context) }
      LOG.debug { "${if (canSelect) "Can" else "Can NOT"} select $context in $target" }
      if (canSelect) {
        withContext(Dispatchers.EDT) {
          LOG.debug { "Selecting $context in $target" }
          target.selectIn(context, requestFocus)
        }
        return
      }
    }
  }

  fun selectInScopeViewPane(pane: ScopeViewPane, pointer: SmartPsiElementPointer<PsiElement>?, file: VirtualFile, requestFocus: Boolean) {
    invokeWithSemaphore("SelectInProjectViewImpl.selectInScopeViewPane(element=$pointer, file=$file, requestFocus=$requestFocus)") {
      doSelectInScopeViewPane(pane, pointer, file, requestFocus)
    }
  }

  private suspend fun doSelectInScopeViewPane(
    pane: ScopeViewPane,
    pointer: SmartPsiElementPointer<PsiElement>?,
    file: VirtualFile,
    requestFocus: Boolean,
  ) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("doSelectInScopeViewPane: pane=$pane, pointer=$pointer, file=$file, requestFocus=$requestFocus")
    }
    val currentFilter = pane.getCurrentFilter()
    val allFilters = pane.filters.toMutableList()
    if (currentFilter != null) { // might be null if the pane isn't initialized yet, then we'll just pick the first one
      allFilters.remove(currentFilter)
      allFilters.add(0, currentFilter) // Start with the current filter and then fall back to others.
    }
    for (filter in allFilters) {
      if (readAction { filter.accept(file) }) {
        if (LOG.isDebugEnabled()) {
          LOG.debug("The file $file has been accepted by the filter $filter, delegating to the pane")
        }
        withContext(Dispatchers.EDT) {
          pane.select(pointer, file, requestFocus, filter)
        }
        break
      }
    }
  }

  open fun selectCB(pane: AbstractProjectViewPane, element: Any?, file: VirtualFile?, requestFocus: Boolean): ActionCallback {
    return pane.selectWithCallback(element, file, requestFocus)
  }
}

private suspend fun SelectInContext.selectInCurrentTarget(project: Project, requestFocus: Boolean) {
  if (this is SimpleSelectInContext) {
    selectInCurrentTarget(project, requestFocus) // simple, but overridable
  }
  else {
    simpleSelectInCurrentTarget(project, requestFocus)
  }
}

private fun SelectInContext.simpleSelectInCurrentTarget(project: Project, requestFocus: Boolean) {
  val currentTarget = (project.serviceOrNull<ProjectView>() as ProjectViewImpl?)?.currentSelectInTarget
  if (LOG.isDebugEnabled) {
    LOG.debug("The current target is $currentTarget")
  }
  if (currentTarget == null) return
  currentTarget.selectIn(this, requestFocus)
}

private open class SimpleSelectInContext(
  private val project: Project,
  psiFilePointer: SmartPsiElementPointer<PsiFile>,
  fileEditor: FileEditor,
) : SmartSelectInContext(project, fileEditor.file, psiFilePointer) {

  override fun getFileEditorProvider() = FileEditorProvider {
    project.serviceOrNull<FileEditorManager>()?.openFile (virtualFile, false)?.firstOrNull()
  }

  /** Selects in the current target of the project view of [viewProject]. A frame guest has no project view, and its frame owner shows its files. */
  open suspend fun selectInCurrentTarget(viewProject: Project, requestFocus: Boolean) {
    simpleSelectInCurrentTarget(viewProject, requestFocus)
  }

  override fun toString(): String {
    return "SimpleSelectInContext(project=$project) ${super.toString()}"
  }

}

private class EditorSelectInContext(
  project: Project,
  psiFilePointer: SmartPsiElementPointer<PsiFile>,
  fileEditor: TextEditor,
) : SimpleSelectInContext(project, psiFilePointer, fileEditor) {

  private val editor: Editor = fileEditor.editor

  override suspend fun selectInCurrentTarget(viewProject: Project, requestFocus: Boolean) {
    withContext(Dispatchers.EDT) {
      while (true) {
        if (editor.isDisposed) {
          LOG.debug("Not selecting anything because the editor is disposed")
          break
        }
        val offset = writeIntentReadAction { editor.caretModel.offset }
        if (LOG.isDebugEnabled) {
          LOG.debug("Looking for the element at offset $offset")
        }
        val element = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) {
          psiFile?.findElementAt(offset)
        }
        // No, the fact that the element is only used for logging isn't a bug:
        // the whole point of the read action above is to ensure the document is committed
        // and parsed before selecting the current element, otherwise it may be outdated.
        if (LOG.isDebugEnabled) {
          LOG.debug("The element is $element")
        }
        val newOffset = writeIntentReadAction { editor.caretModel.offset }
        if (newOffset == offset && PsiDocumentManager.getInstance(project).isCommitted(editor.document)) {
          super.selectInCurrentTarget(viewProject, requestFocus)
          break
        }
      }
    }
  }

  override fun getSelectorInFile(): Any? {
    val file = SlowOperations.knownIssue("IDEA-347342, EA-841926").use { psiFile ?: return null }
    val offset: Int = editor.caretModel.offset
    val manager = PsiDocumentManager.getInstance(project)
    LOG.assertTrue(manager.isCommitted(editor.document))
    val element = file.findElementAt(offset)
    return element ?: file
  }

  override fun toString(): String {
    return "EditorSelectInContext(editor=$editor) ${super.toString()}"
  }
}

private fun <T : FileEditor> T.nullIfInvalid(): T? = if (isValid) this else null
private fun <T : Editor> T.nullIfDisposed(): T? = if (isDisposed) null else this
private fun <T : VirtualFile> T.nullIfInvalid(): T? = if (isValid) this else null
private val PsiElement.virtualFile: VirtualFile? get() = PsiUtilCore.getVirtualFile(this)

private val LOG = logger<SelectInProjectViewImpl>()

internal fun selectInProjectViewLog(): Logger = LOG
