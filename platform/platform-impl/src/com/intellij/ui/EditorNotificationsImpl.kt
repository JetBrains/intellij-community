// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")
@file:OptIn(FlowPreview::class)

package com.intellij.ui

import com.intellij.codeInsight.intention.IntentionActionProvider
import com.intellij.codeInsight.intention.IntentionActionWithOptions
import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.diagnostic.PluginException
import com.intellij.ide.impl.runUnderModalProgressIfIsEdt
import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.idea.AppMode
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.TechnologyAwareProjectExtensionPointName
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader.Companion.isEditorLoaded
import com.intellij.openapi.fileEditor.impl.text.TextEditorImpl
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.AdditionalLibraryRootsListener
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.listeners.RefactoringElementAdapter
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.listeners.RefactoringElementListenerProvider
import com.intellij.ui.EditorNotifications.getInstance
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.Optional
import java.util.concurrent.CancellationException
import java.util.function.BiFunction
import javax.swing.JComponent
import kotlin.time.Duration.Companion.milliseconds

private val EDITOR_NOTIFICATION_PROVIDER: Key<MutableMap<Class<EditorNotificationProvider>, JComponent>> =
  Key.create("editor.notification.provider")

private val PENDING_UPDATE: Key<Boolean> = Key.create("pending.notification.update")
private val FILE_LEVEL_INTENTIONS: Key<List<IntentionActionWithOptions>> = Key.create("file.level.intentions")

/** The notification providers applicable to a project: the ones whose techs the project has enabled. */
private val TECH_AWARE_PROVIDERS = TechnologyAwareProjectExtensionPointName(EditorNotificationProvider.EP_NAME)

@ApiStatus.Internal
class EditorNotificationsImpl(private val project: Project, coroutineScope: CoroutineScope) : EditorNotifications(), Disposable {
  /**
   * The scope passed in constructor can be a project scope,
   * for example, in [com.intellij.httpClient.http.request.utils.prepareEditorNotifications].
   * Since it's canceled in [dispose], we have to create a child.
   */
  private val coroutineScope = coroutineScope.childScope("EditorNotificationsImpl")
  private val updateAllRequests = MutableSharedFlow<Unit>(replay=1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  private val fileToUpdateNotificationJob = ConcurrentCollectionFactory.createConcurrentWeakMap<VirtualFile, Job>()

  private val updateAllRequestFlowJob: Job

  init {
    val connection = project.messageBus.connect(coroutineScope)
    connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        val file = event.newFile ?: return
        val editor = event.newEditor ?: return
        if (editor.getUserData(PENDING_UPDATE) == true) {
          editor.putUserData(PENDING_UPDATE, null)
          updateEditors(file, listOf(editor))
        }
      }
    })
    connection.subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
      override fun enteredDumbMode() {
        updateAllNotifications()
      }

      override fun exitDumbMode() {
        updateAllNotifications()
      }
    })
    connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        updateAllNotifications()
      }
    })
    connection.subscribe(AdditionalLibraryRootsListener.TOPIC, AdditionalLibraryRootsListener { _, _, _, _ -> updateAllNotifications() })
    connection.subscribe(DynamicPluginListener.TOPIC, object : DynamicPluginListener {
      override fun pluginLoaded(pluginDescriptor: IdeaPluginDescriptor) {
        updateAllNotifications()
      }

      override fun pluginUnloaded(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
        updateAllNotifications()
      }
    })
    // the applicable providers follow the techs of the project and the loaded plugins alike: the providers of a tech the project
    // enabled are asked, the notifications of a disabled one are removed
    TECH_AWARE_PROVIDERS.addChangeListener(project, this.coroutineScope) { updateAllNotifications() }

    updateAllRequestFlowJob = coroutineScope.launch {
      updateAllRequests
        .debounce(100.milliseconds)
        .collectLatest {
          val fileEditorManager = project.serviceAsync<FileEditorManager>()
          withContext(Dispatchers.EDT) {
            doUpdateAllNotifications(fileEditorManager)
          }
        }
    }
  }

  override fun dispose() {
    // todo fix HttpRequestBaseFixtureTestCase and then remove `dispose`.
    coroutineScope.cancel()
    // help GC
    fileToUpdateNotificationJob.clear()
  }

  @TestOnly
  fun getNotificationPanels(fileEditor: FileEditor): Map<Class<EditorNotificationProvider>, JComponent> {
    return fileEditor.getUserData(EDITOR_NOTIFICATION_PROVIDER) ?: emptyMap()
  }

  /**
   * Waits for the update jobs of the open files.
   * It also waits for the update-all job that [updateAllNotifications] starts from a background thread in unit-test mode.
   * A job needs the EDT, so call it from a background thread or from a coroutine that can suspend.
   */
  @TestOnly
  suspend fun awaitUpdateJobs() {
    val parentJob = coroutineScope.coroutineContext[Job]!!
    while (true) {
      val jobs = parentJob.children.filter { it != updateAllRequestFlowJob }.toList()
      if (jobs.isEmpty()) {
        return
      }
      jobs.joinAll()
    }
  }

  /**
   * Cancels the update jobs of the open files, and waits until they end.
   * Call it only when the notifications of the open files are no longer needed, for example before the project closes.
   */
  @TestOnly
  suspend fun cancelUpdateJobs() {
    val parentJob = coroutineScope.coroutineContext[Job]!!
    while (true) {
      val jobs = parentJob.children.filter { it != updateAllRequestFlowJob }.toList()
      if (jobs.isEmpty()) {
        return
      }
      jobs.forEach { it.cancel() }
      jobs.joinAll()
    }
  }

  @TestOnly
  fun completeAsyncTasks() {
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    @Suppress("DEPRECATION")
    runUnderModalProgressIfIsEdt(project) {
      val parentJob = coroutineScope.coroutineContext[Job]!!
      while (true) {
        // process all events in EDT
        withContext(Dispatchers.EDT) {
          yield()
        }

        val jobs = parentJob.children.filter { it != updateAllRequestFlowJob }.toList()
        if (jobs.isEmpty()) {
          break
        }

        jobs.joinAll()

        // process all events in EDT
        withContext(Dispatchers.EDT) {
          yield()
        }
      }
    }
    check(fileToUpdateNotificationJob.isEmpty())
  }

  @Deprecated("Deprecated in Java")
  override fun updateNotifications(provider: EditorNotificationProvider) {
    // TODO: run [updateEditors] instead to check for the new notifications
    val fileEditorManager = FileEditorManager.getInstance(project)
    for (file in fileEditorManager.openFilesWithRemotes) {
      for (editor in getEditors(file, fileEditorManager).toList()) {
        updateNotification(fileEditor = editor, provider = provider, component = null)
      }
    }
  }

  override fun updateNotifications(file: VirtualFile) {
    coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      if (readAction { file.isValid }) {
        val fileEditorManager = project.serviceAsync<FileEditorManager>()
        doUpdateNotifications(file, fileEditorManager)
      }
    }
  }

  override fun scheduleUpdateNotifications(editor: TextEditor) {
    ((editor as? TextEditorImpl)?.asyncLoader?.coroutineScope ?: coroutineScope).launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      if (editor.isValid) {
        // The async loader notifies us about the inner text editor, but when it is wrapped in a split
        // editor (e.g. TextEditorWithPreview), the FileEditor registered in the composite - the one
        // returned by getAllEditorList and the one top components attach to - is the wrapper, not the
        // inner editor. Target the wrapper so the notification lands on (and PENDING_UPDATE is read
        // from) the visible editor.
        val fileEditor: FileEditor = TextEditorWithPreview.getParentSplitEditor(editor) ?: editor
        if (ApplicationManager.getApplication().isHeadlessEnvironment || AppMode.isRemoteDevHost() || UIUtil.isShowing(fileEditor.component)) {
          updateEditors(file = editor.file, fileEditors = listOf(fileEditor))
        }
        else {
          fileEditor.putUserData(PENDING_UPDATE, true)
        }
      }
    }
  }

  @RequiresEdt
  private fun doUpdateNotifications(file: VirtualFile, fileEditorManager: FileEditorManager) {
    var editors = getEditors(file, fileEditorManager)
    if (!ApplicationManager.getApplication().isHeadlessEnvironment) {
      editors = editors.filter { fileEditor ->
        val visible = UIUtil.isShowing(fileEditor.component)
        if (!visible) {
          fileEditor.putUserData(PENDING_UPDATE, true)
        }
        visible
      }
    }
    if (editors.any()) {
      updateEditors(file = file, fileEditors = editors.toList())
    }
  }

  private fun getEditors(file: VirtualFile, fileEditorManager: FileEditorManager): Sequence<FileEditor> {
    return fileEditorManager.getAllEditorList(file).asSequence().filter { it !is TextEditor || isEditorLoaded(it.editor) }
  }

  private fun updateEditors(file: VirtualFile, fileEditors: List<FileEditor>) {
    if (fileEditors.isEmpty()) {
      return
    }

    // we use ugly `project.isDisposed` because a light project is not disposed in tests
    val job = coroutineScope.launch(start = CoroutineStart.LAZY) {
      // delay for debouncing
      delay(100.milliseconds)

      // light project is not disposed in tests
      if (project.isDisposed) {
        return@launch
      }

      // Please don't remove this readAction {} here, it's necessary for checking of validity of injected files,
      // and many unpleasant exceptions appear in case if the validity check is not wrapped.
      if (!readAction { file.isValid }) {
        return@launch
      }

      coroutineContext.ensureActive()
      val point = EditorNotificationProvider.EP_NAME.getPoint(project) as ExtensionPointImpl<EditorNotificationProvider>
      for (adapter in point.sortedAdapters.toTypedArray()) {
        coroutineContext.ensureActive()
        if (project.isDisposed) {
          return@launch
        }

        if (!TechnologyFilter.getInstance().isApplicable(adapter.pluginDescriptor, project) && !adapter.isInstanceCreated) {
          continue
        }

        try {
          val provider = try {
            adapter.createInstance<EditorNotificationProvider>(project) ?: continue
          }
          catch (e: Exception) {
            // some EditorNotificationProviders assume the project is active and register things on its disposables
            // that could throw IncorrectOperationException/PluginException/etc when they are already disposed
            if (project.isDisposed) {
              return@launch
            }
            else {
              throw e
            }
          }
          coroutineContext.ensureActive()

          if (!TechnologyFilter.getInstance().isApplicable(adapter.pluginDescriptor, project)) {
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
              if (!file.isValid || project.isDisposed) {
                return@withContext
              }
              for (fileEditor in fileEditors) {
                updateNotification(fileEditor = fileEditor, provider = provider, component = null)
              }
            }
            continue
          }

          val result = readAction {
            if (file.isValid && !project.isDisposed &&
                DumbService.getInstance(project).isUsableInCurrentContext(provider)) {
              Optional.ofNullable(provider.collectNotificationData(project, file))
            }
            else {
              null
            }
          } ?: continue

          val componentProvider = result.orElse(null)
          withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            if (!file.isValid || project.isDisposed) {
              return@withContext
            }
            for (fileEditor in fileEditors) {
              updateNotification(fileEditor = fileEditor, provider = provider, component = componentProvider?.apply(fileEditor))
            }
          }
        }
        catch (_: IndexNotReadyException) {
        }
        catch (e: CancellationException) {
          if (coroutineContext.isActive) {
            // light project where scope is not canceled for a temporarily disposed project
            @Suppress("IncorrectCancellationExceptionHandling")
            logger<EditorNotificationsImpl>().debug("Ignore cancellation exception (error=${e}, project=$project)")
            break
          }
          else {
            throw e
          }
        }
        catch (e: Exception) {
          val pluginException = e as? PluginException ?: PluginException(e, adapter.pluginDescriptor.pluginId)
          logger<EditorNotificationsImpl>().error(pluginException)
        }
      }
    }
    job.invokeOnCompletion { fileToUpdateNotificationJob.remove(file, job) }

    fileToUpdateNotificationJob.merge(file, job, BiFunction { old, new ->
      old.cancel()
      new
    })
    job.start()
  }

  @RequiresEdt
  private fun updateNotification(fileEditor: FileEditor, provider: EditorNotificationProvider, component: JComponent?) {
    val panels = fileEditor.getUserData(EDITOR_NOTIFICATION_PROVIDER)
    val providerClass = provider.javaClass
    panels?.get(providerClass)?.let { old ->
      FileEditorManager.getInstance(project).removeTopComponent(fileEditor, old)
    }
    if (component == null) {
      panels?.remove(providerClass)
    }
    else {
      if (component is EditorNotificationPanel) {
        component.setClassConsumer {
          logHandlerInvoked(project, provider, it)
        }
      }
      logNotificationShown(project, provider)
      FileEditorManager.getInstance(project).addTopComponent(fileEditor, component)

      if (panels != null) {
        panels.put(providerClass, component)
      }
      else {
        fileEditor.putUserData(EDITOR_NOTIFICATION_PROVIDER, mutableMapOf(providerClass to component))
      }
    }
    collectIntentionActions(fileEditor, project)
  }

  private fun collectIntentionActions(fileEditor: FileEditor, project: Project) {
    val fileEditorManager = FileEditorManager.getInstance(project) as? FileEditorManagerImpl ?: return
    val components = fileEditorManager.getTopComponents(fileEditor)
    val intentions = components.asSequence().filterIsInstance<IntentionActionProvider>().mapNotNull { it.intentionAction }.toList()
    fileEditor.putUserData(FILE_LEVEL_INTENTIONS, intentions)
  }

  override fun getStoredFileLevelIntentions(fileEditor: FileEditor) : List<IntentionActionWithOptions> {
    return fileEditor.getUserData(FILE_LEVEL_INTENTIONS) ?: emptyList()
  }

  /**
   * In unit-test mode, a call on the EDT starts the update jobs of the open files at once.
   * A call from another thread starts a job on the EDT.
   * [awaitUpdateJobs] and [completeAsyncTasks] wait for this job.
   */
  override fun updateAllNotifications() {
    if (project.isDefault) {
      throw UnsupportedOperationException("Editor notifications aren't supported for default project")
    }

    val application = ApplicationManager.getApplication()
    if (application.isUnitTestMode) {
      val fileEditorManager = FileEditorManager.getInstance(project) ?: throw IllegalStateException("No FileEditorManager for $project")
      if (application.isDispatchThread) {
        doUpdateAllNotifications(fileEditorManager)
      }
      else {
        coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          if (!project.isDisposed) {
            doUpdateAllNotifications(fileEditorManager)
          }
        }
      }
    }
    else {
      check(updateAllRequests.tryEmit(Unit))
    }
  }

  @RequiresEdt
  private fun doUpdateAllNotifications(fileEditorManager: FileEditorManager) {
    for (file in fileEditorManager.openFilesWithRemotes) {
      doUpdateNotifications(file, fileEditorManager)
    }
  }
}

internal class RefactoringListenerProvider : RefactoringElementListenerProvider {
  override fun getListener(element: PsiElement): RefactoringElementListener? {
    if (element !is PsiFile) {
      return null
    }

    return object : RefactoringElementAdapter() {
      override fun elementRenamedOrMoved(newElement: PsiElement) {
        if (newElement is PsiFile) {
          val vFile = newElement.getContainingFile().virtualFile ?: return
          getInstance(element.getProject()).updateNotifications(vFile)
        }
      }

      override fun undoElementMovedOrRenamed(newElement: PsiElement, oldQualifiedName: String) {
        elementRenamedOrMoved(newElement)
      }
    }
  }
}
