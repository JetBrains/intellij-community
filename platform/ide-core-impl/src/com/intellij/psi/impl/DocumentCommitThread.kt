// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.codeInsight.multiverse.isEventSystemEnabled
import com.intellij.codeInsight.multiverse.isSharedSourceSupportEnabled
import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.diagnostic.PluginException
import com.intellij.lang.FileASTNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ReadAndWriteScope
import com.intellij.openapi.application.ReadResult
import com.intellij.openapi.application.TransactionGuard
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAndBackgroundWriteActionUndispatched
import com.intellij.openapi.application.readAndEdtWriteActionUndispatched
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.useBackgroundWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicatorProvider
import com.intellij.openapi.progress.util.StandardProgressIndicatorBase
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.ProperTextRange
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.AbstractFileViewProvider
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.text.BlockSupport
import com.intellij.util.SmartList
import com.intellij.util.TimeoutUtil
import com.intellij.util.concurrency.SequentialTaskExecutor
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import java.lang.ref.Reference
import java.lang.ref.WeakReference
import java.util.Objects
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@ApiStatus.Internal
class DocumentCommitThread : DocumentCommitProcessor, Disposable {
  private val isDisposed: Boolean
    get() = myExecutor.isShutdown
  private val myExecutor: ExecutorService = SequentialTaskExecutor.createSequentialApplicationPoolExecutor("Document Commit Pool")

  // it does not make sense to commit several documents in parallel, as they end in write action, so they'll invalidate each other
  private val commitDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1, "Document commit dispatcher")

  /**
   * Asynchronous document commit is a sequence of read actions where each of them is followed by a write action.
   *
   * Assume that we just limit parallelism for such execution. Since write action will unconditionally switch to its own dispatcher,
   * we basically allow concurrent execution of "read" parts of document commit.
   * But these "read" parts will be inevitably invalidated when "write" part of some previous commit starts, hence we just wasted CPU on useless reads.
   *
   * With an additional semaphore, we do not allow other reads to start until the previous write action is finished.
   * It has a side effect that at most one "read" part can run while the EDT holds a write-intent lock;
   * but that is arguably the desirable behavior, as we know that a pending write action will invalidate all other possible "read" parts
   */
  private val commitDispatcherSuspender: Semaphore = Semaphore(1)

  companion object {
    @JvmStatic
    fun getInstance(): DocumentCommitThread = service<DocumentCommitProcessor>() as DocumentCommitThread

    private fun canUseCoroutinesForDocumentCommit(): Boolean {
      return useBackgroundWriteAction && Registry.`is`("document.async.commit.with.coroutines")
    }
    private val LOG: Logger = logger<DocumentCommitThread>()
    private val CANCEL_PREVIOUS_JOB: CancellationException = java.util.concurrent.CancellationException("Previous job canceled")
  }

  override fun dispose() {
    myExecutor.shutdownNow()
  }

  override fun commitAsynchronously(
    project: Project,
    documentManager: PsiDocumentManagerEx,
    document: Document,
    reason: Any,
    modality: ModalityState,
  ) {
    assert(!isDisposed) { "already disposed" }
    if (!project.isInitialized()) {
      return
    }

    @Suppress("SuspiciousPackagePrivateAccess")
    require(documentManager.project === project) { "Wrong project: $project; expected: ${documentManager.project}" }

    TransactionGuard.getInstance().assertWriteSafeContext(modality)

    val task = CommitTask(project, document, reason, modality)

    if (canUseCoroutinesForDocumentCommit()) {
      commitDocumentWithCoroutines(document, task, documentManager)
    }
    else {
      ReadAction
        .nonBlocking(Callable { commitUnderProgress(task, commitTaskKind = DocumentCommitKind.Asynchronous, documentManager) })
        .expireWhen { isExpired(task, documentManager) }
        .coalesceBy(task)
        .finishOnUiThread(modality) { it() }
        .submit(myExecutor)
    }
  }

  /**
   * Document commit is a per-project activity, i.e., there can be two simultaneous commits for the same document but different projects
   * So we run all commits on service's scope. In addition, we can now cancel all commits relevant to a particular project
   * By using a project-bound storage for commit coroutines we also avoid project leaks.
   */
  @Service(Service.Level.PROJECT)
  class PerProjectDocumentCommitRegistry(val scope: CoroutineScope) {
    val publishedDocumentCommitRequests: ConcurrentMap<Document, Job> = ConcurrentCollectionFactory.createConcurrentWeakMap()
    val treeDepthMarkCheck: TreeDepthMarkCheck = TreeDepthMarkCheck(scope)
  }

  private fun commitDocumentWithCoroutines(document: Document, task: CommitTask, documentManager: PsiDocumentManagerEx) {
    val service = task.myProject.service<PerProjectDocumentCommitRegistry>()
    val job = service.scope.launch(commitDispatcher, start = CoroutineStart.LAZY) {
      commitDispatcherSuspender.acquire()
      try {
        // one needs to treat modalities carefully with background write action
        // to be safer, we perform commit in background write action only if this is a non-modal commit
        if (task.myCreationModality == ModalityState.nonModal()) {
          readAndBackgroundWriteActionUndispatched {
            doCommitInReadAndWriteScope(task, documentManager)
          }
        }
        else {
          withContext(task.myCreationModality.asContextElement()) {
            readAndEdtWriteActionUndispatched {
              doCommitInReadAndWriteScope(task, documentManager)
            }
          }
        }
      }
      finally {
        commitDispatcherSuspender.release()
      }
    }
    job.invokeOnCompletion {
      // since this attempt to commit is over, we unblock the possibility to submit more requests to commit here
      task.myDocumentRef.get()?.let { service.publishedDocumentCommitRequests.remove(it, job) }
    }
    val existingJob = service.publishedDocumentCommitRequests.put(document, job)
    // following the logic of NBRA, we retain only the latest request to commit
    existingJob?.cancel(CANCEL_PREVIOUS_JOB)
    job.start()
  }

  private fun ReadAndWriteScope.doCommitInReadAndWriteScope(task: CommitTask, documentManager: PsiDocumentManagerEx): ReadResult<Unit> {
    if (isExpired(task, documentManager)) {
      return value(Unit)
    }
    val writeThreadCallback = commitUnderProgress(task, commitTaskKind = DocumentCommitKind.Asynchronous, documentManager)
    if (isExpired(task, documentManager)) {
      return value(Unit)
    }
    return writeAction {
      writeThreadCallback()
    }
  }

  private fun isExpired(task: CommitTask, docManager: PsiDocumentManagerEx): Boolean {
    return isDisposed || task.isExpired(docManager)
  }

  override fun commitSynchronously(document: Document, project: Project, psiFile: PsiFile) {
    assert(!isDisposed)

    require(!(!project.isInitialized() && !project.isDefault)) {
      "Must not call sync commit with unopened project: $project; Disposed: ${project.isDisposed()}; Open: ${project.isOpen()}"
    }

    val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx
    val task = CommitTask(project, document, "Sync commit", ModalityState.defaultModalityState())

    commitUnderProgress(task, commitTaskKind = DocumentCommitKind.Synchronous, documentManager)()
  }

  override fun commitSynchronouslyLightweight(document: Document, project: Project) {
    val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx
    val lightweight = lightweightCommitKind(document, documentManager)
    val reason = if (lightweight == null) {
      error("Synchronous commit in place of a lightweight one")
    } else {
      "Lightweight commit"
    }
    val task = CommitTask(project, document, reason, ModalityState.nonModal())
    val writeCallback = commitUnderProgress(task, lightweight, documentManager)
    writeCallback()
  }

  /**
   * Returns the lightweight kind for [document], or `null` when this document cannot take a lightweight commit.
   *
   * A lightweight commit does not publish, so it carries the baseline of its own forked timeline. Only a [DocumentImpl]
   * of the write thread can give that baseline. Capture the baseline here, at the point where the commit starts to read
   * the document: a forked timeline holds no lock, so a value that comes later can describe a text that the forked PSI
   * never matched.
   */
  private fun lightweightCommitKind(document: Document, documentManager: PsiDocumentManagerEx): DocumentCommitKind.Lightweight? {
    if (document !is DocumentImpl || !document.isWriteThreadOnly) {
      return null
    }
    val watermark = documentManager.getUncommittedEventCount(document)
    return DocumentCommitKind.Lightweight(document.freeze(), watermark)
  }

  // requires read lock or forked version
  // returns finish commit Runnable (to be invoked later in EDT) or null on failure
  private fun commitUnderProgress(task: CommitTask, commitTaskKind: DocumentCommitKind, documentManager: PsiDocumentManagerEx): () -> Unit {
    if (commitTaskKind is DocumentCommitKind.Asynchronous) {
      ApplicationManager.getApplication().assertIsNonDispatchThread()
    }
    val document = task.myDocumentRef.get()
    when (commitTaskKind) {
      is DocumentCommitKind.Lightweight -> if (!InternalPsiVersioning.isInForkedTimeline()) {
        LOG.error("Lightweight commit is permitted only in forked timeline")
      }
      else -> ApplicationManager.getApplication().assertReadAccessAllowed()
    }
    if (document == null) return {}
    val project = task.myProject
    val finishProcessors = SmartList<BooleanRunnable>()
    val reparseInjectedProcessors = SmartList<BooleanRunnable>()

    LOG.trace { "commitUnderProgress: ${task.myReason}, $document, commitKind: $commitTaskKind " }

    val viewProviders = findViewProvidersForCommit(document, project)
    if (viewProviders.isEmpty()) {
      if (commitTaskKind !is DocumentCommitKind.Lightweight) {
        // handleCommitWithoutPsi fires events and performs reload of view providers
        // we don't need these things for just updating the PSI tree
        finishProcessors.add(handleCommitWithoutPsi(task, documentManager))
      }
      task.cachedViewProviders = emptyList()
    }
    else {
      // While we were messing around transferring things to background thread, the ViewProviders can become obsolete
      // when, e.g., a virtual file was renamed.
      // Store new providers to retain them from GC
      task.cachedViewProviders = viewProviders

      for (psiFile in viewProviders.flatMap { it.getAllFiles() }) {
        val oldFileNode = psiFile.getNode()
                          ?: throw AssertionError("No node for " + psiFile.javaClass + " in " + psiFile.getViewProvider().javaClass +
                                                  " of size " + StringUtil.formatFileSize(document.textLength.toLong()) +
                                                  " (is too large = " + SingleRootFileViewProvider
                                                    .isTooLargeForIntelligence(psiFile.viewProvider.getVirtualFile(), document.textLength.toLong()) + ")")
        val changedPsiRange = ChangedPsiRangeUtil.getChangedPsiRange(
          psiFile,
          document,
          task.myLastCommittedText,
          document.getImmutableCharSequence(),
        )
        if (changedPsiRange != null) {
          val finishProcessor = doCommit(task, commitTaskKind, document, psiFile, oldFileNode, changedPsiRange, reparseInjectedProcessors, documentManager)
          finishProcessors.add(finishProcessor)
        }
      }
    }

    return task@ {
      if (project.isDisposed()) {
        return@task
      }

      // this document was not referenced by anyone, hence we don't need to perform a write action
      val document = task.myDocumentRef.get() ?: return@task


      if (commitTaskKind is DocumentCommitKind.Asynchronous && newViewProvidersWereConcurrentlyAdded(document, task.cachedViewProviders, project)) {
        // add a document back to the queue
        commitAsynchronously(project, documentManager, document, "Re-added back because of new view providers", task.myCreationModality)
        return@task
      }

      val success = documentManager.finishCommit(document, finishProcessors, reparseInjectedProcessors, commitTaskKind,
                                                task.myReason)
      if (commitTaskKind is DocumentCommitKind.Synchronous) {
        assert(success)
      }
      if (commitTaskKind is DocumentCommitKind.Synchronous || (success && commitTaskKind !is DocumentCommitKind.Lightweight)) {
        assert(!documentManager.isInUncommittedSet(document))
      }
      if (!success && task.cachedViewProviders.isEventSystemEnabled()) {
        // add a document back to the queue
        commitAsynchronously(project, documentManager, document, "Re-added back", task.myCreationModality)
      }
    }
  }

  private fun findViewProvidersForCommit(document: Document, project: Project): List<FileViewProvider> {
    val psiManager = PsiManagerEx.getInstanceEx(project)
    val virtualFile = FileDocumentManager.getInstance().getFile(document) ?: return emptyList()

    if (isSharedSourceSupportEnabled(psiManager.project)) {
      val cached = psiManager.fileManagerEx.findCachedViewProviders(virtualFile)
      if (cached.isNotEmpty()) {
        return cached
      }
    }
    return listOfNotNull(psiManager.findViewProvider(virtualFile))
  }

  private fun newViewProvidersWereConcurrentlyAdded(
    document: Document,
    committedViewProviders: List<FileViewProvider>,
    project: Project,
  ): Boolean {
    val currentProviders = findViewProvidersForCommit(document, project)

    if (committedViewProviders.size != currentProviders.size) {
      LOG.trace { "Concurrent view provider modification detected. Was: ${committedViewProviders.size}, Now: ${currentProviders.size}. Adding document back to the queue. $document" }
      return true
    }

    if (committedViewProviders.size == 1) {
      if (committedViewProviders.first() == currentProviders.first()) {
        return false
      }
      else {
        LOG.trace { "Concurrent view provider modification detected: view provider was changed to another one. Adding document back to the queue. $document" }
        return true
      }
    }

    if (committedViewProviders.toSet().containsAll(currentProviders)) {
      return false
    }
    else {
      LOG.trace { "Concurrent view provider modification detected. Adding document back to the queue. $document" }
      return true
    }
  }

  override fun toString(): String = "Document commit thread; application: ${ApplicationManager.getApplication()}; isDisposed: $isDisposed"

  // NB: failures applying EDT tasks are not handled - i.e., failed documents are added back to the queue and the method returns
  @TestOnly
  @ApiStatus.Internal
  fun waitForAllCommits(timeout: Long, timeUnit: TimeUnit) {
    assert(ApplicationManager.getApplication().isUnitTestMode)
    val deadLine = System.nanoTime() + timeUnit.toNanos(timeout)
    val projectManager = ProjectManagerEx.getInstanceEx()
    val allProjects = projectManager.openProjects + if (projectManager.isDefaultProjectInitialized) arrayOf(projectManager.defaultProject) else arrayOf()
    allProjects.forEach { project ->
      while (true) {
        val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx
        val documents = runReadActionBlocking {
          documentManager.uncommittedDocuments.filter { documentManager.isEventSystemEnabled(it) }
        }
        if (documents.isEmpty()) {
          break
        }
        if (System.nanoTime() > deadLine) {
          throw TimeoutException("Uncommitted documents: " +
                                 StringUtil.join(documents, {d -> ""+d+": "+System.identityHashCode(d)}, ", ")+" in $project")
        }
        TimeoutUtil.sleep(10) // do not saturate edt completely
        if (EDT.isCurrentThreadEdt()) {
          EDT.dispatchAllInvocationEvents()
        }
      }
    }
  }

  private class CommitTask {
    val myProject: Project
    val myReason: @NonNls Any
    val myCreationModality: ModalityState
    val myDocumentRef: Reference<Document>
    val myLastCommittedText: CharSequence
    // store initial document modification sequence here to check if it changed later before commit in EDT
    private val myModificationSequence: Int

    /** initialized under read-action in commitUnderProgress */
    @Volatile lateinit var cachedViewProviders: List<FileViewProvider>

    constructor(
      project: Project,
      document: Document,
      reason: @NonNls Any,
      creationModality: ModalityState,
    ) {
      myProject = project
      myReason = reason.toString() // convert to string to avoid leaking document in case somebody passed a Document or DocumentEvent here
      myCreationModality = creationModality
      myDocumentRef = WeakReference(document)
      myLastCommittedText = PsiDocumentManager.getInstance(project).getLastCommittedText(document)
      myModificationSequence = (document as DocumentEx).modificationSequence
    }
    override fun toString(): @NonNls String {
      val document = stillValidDocument()
      val reasonInfo = " task reason: " + StringUtil.first(myReason.toString(), 180, true) +
                       document + "; changed: old seq=$myModificationSequence, new seq=${(document as? DocumentEx)?.modificationSequence}"
      val contextInfo = " modality: $myCreationModality"
      return System.identityHashCode(this).toString() + "; " + contextInfo + reasonInfo
    }

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is CommitTask) return false

      return myDocumentRef.get() == other.myDocumentRef.get() && myProject == other.myProject
    }

    override fun hashCode(): Int {
      return 31 * Objects.hashCode(myDocumentRef.get()) + myProject.hashCode()
    }

    // return null if the document is changed or gced
    fun stillValidDocument(): Document? {
      val document = myDocumentRef.get()
      return if (document is DocumentEx && document.modificationSequence == myModificationSequence) {
        document
      } else {
        null
      }
    }
    fun isExpired(documentManager: PsiDocumentManagerEx): Boolean {
      val document = stillValidDocument()
      val expired = myProject.isDisposed() ||
                    document == null ||
                    !documentManager.isInUncommittedSet(document) ||
                    FileDocumentManager.getInstance().getFile(document)?.isValid != true
      return expired
    }
  }

  // returns runnable to execute under the write action in AWT to finish the commit
  // requires read lock or forked version
  private fun doCommit(
    task: CommitTask,
    commitTaskKind: DocumentCommitKind,
    document: Document,
    psiFile: PsiFile,
    oldFileNode: FileASTNode,
    changedPsiRange: ProperTextRange,
    outReparseInjectedProcessors: MutableList<BooleanRunnable>,
    documentManager: PsiDocumentManagerEx,
  ): BooleanRunnable {
    if (commitTaskKind is DocumentCommitKind.Asynchronous) {
      ApplicationManager.getApplication().assertIsNonDispatchThread()
    }
    if (commitTaskKind !is DocumentCommitKind.Lightweight && !InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      ApplicationManager.getApplication().assertReadAccessAllowed()
    }
    val newDocumentText = document.getImmutableCharSequence()

    val data = document.getUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY)
    if (data != null) {
      document.putUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY, null)
      psiFile.putUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY, data)
    }

    val diffLog: DiffLog
    val indicator = ProgressIndicatorProvider.getGlobalProgressIndicator() ?: EmptyProgressIndicator()
    try {
      val result = BlockSupportImpl.reparse(psiFile, oldFileNode, changedPsiRange, newDocumentText, indicator, task.myLastCommittedText)
      diffLog = result.log

      val injectedRunnables = documentManager.reparseChangedInjectedFragments(
        document,
        psiFile,
        changedPsiRange,
        indicator,
        result.oldRoot,
        result.newRoot,
      )
      outReparseInjectedProcessors.addAll(injectedRunnables)
    }
    catch (e: ProcessCanceledException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.error(e)
      return BooleanRunnable {
        if (commitTaskKind !is DocumentCommitKind.Lightweight) {
          documentManager.forceReload(psiFile.getViewProvider().getVirtualFile(), listOf(psiFile.getViewProvider()))
        }
        true
      }
    }

    return BooleanRunnable {
      val document = task.myDocumentRef.get() ?: return@BooleanRunnable false
      val viewProvider = psiFile.getViewProvider()
      if (task.stillValidDocument() == null || viewProvider !in documentManager.getCachedViewProviders(document)) { // optimistic locking failed
        return@BooleanRunnable false
      }

      if (commitTaskKind !is DocumentCommitKind.Lightweight && !ApplicationManager.getApplication().isWriteAccessAllowed() && documentManager.isEventSystemEnabled(document)) {
        val vFile = viewProvider.getVirtualFile()
        LOG.error("Write action expected" + "; document=" + document + "; file=" + psiFile + " of " + psiFile.javaClass + "; file.valid=" + psiFile.isValid() + "; file.eventSystemEnabled=" + viewProvider.supportsSendingPsiEvents() + "; viewProvider=" + viewProvider + " of " + viewProvider.javaClass + "; language=" + psiFile.getLanguage() + "; vFile=" + vFile + " of " + vFile.javaClass + "; free-threaded=" + AbstractFileViewProvider.isFreeThreaded(viewProvider))
      }

      diffLog.doActualPsiChange(psiFile)
      if (commitTaskKind !is DocumentCommitKind.Lightweight && BlockSupport.isTooDeep(psiFile)) {
        task.myProject.service<PerProjectDocumentCommitRegistry>().treeDepthMarkCheck.register(psiFile)
      }

      assertAfterCommit(document, psiFile, oldFileNode) // just to make an impression the field is used
      Reference.reachabilityFence(task.cachedViewProviders)
      true
    }
  }

  private fun handleCommitWithoutPsi(
    task: CommitTask,
    documentManager: PsiDocumentManagerEx,
  ): BooleanRunnable {
    return BooleanRunnable {
      val document = task.myDocumentRef.get() ?: return@BooleanRunnable false
      if (task.stillValidDocument() != null && documentManager.getCachedViewProviders(document).isEmpty()) {
        documentManager.handleCommitWithoutPsi(document)
        true
      }
      else {
        false
      }
    }
  }

  private fun assertAfterCommit(document: Document, psiFile: PsiFile, oldFileNode: FileASTNode) {
    if (oldFileNode.getTextLength() == document.textLength) {
      return
    }

    val documentText = document.text
    val fileText = psiFile.getText()
    val sameText = fileText == documentText
    val errorMessage = "commitDocument() left PSI inconsistent: " + DebugUtil.diagnosePsiDocumentInconsistency(psiFile, document) +
                       "; node.length=" + oldFileNode.getTextLength() +
                       "; doc.text" + (if (sameText) "==" else "!=") + "file.text" +
                       "; file name:" + psiFile.getName() +
                       "; type:" + psiFile.getFileType() +
                       "; lang:" + psiFile.getLanguage()
    PluginException.logPluginError(LOG, errorMessage, null, psiFile.getLanguage().javaClass)

    psiFile.putUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY, true)
    try {
      val blockSupport = BlockSupport.getInstance(psiFile.getProject())
      val diffLog = blockSupport.reparseRange(
        psiFile,
        psiFile.getNode(),
        TextRange(0, documentText.length),
        documentText,
        StandardProgressIndicatorBase(),
        oldFileNode.getText(),
      )
      diffLog.doActualPsiChange(psiFile)

      if (oldFileNode.getTextLength() != document.textLength) {
        PluginException.logPluginError(LOG, "PSI is broken beyond repair in: $psiFile", null, psiFile.getLanguage().javaClass)
      }
    }
    finally {
      psiFile.putUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY, null)
    }
  }
}
