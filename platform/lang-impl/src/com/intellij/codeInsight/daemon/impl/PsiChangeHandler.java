// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl;

import com.intellij.codeInsight.daemon.ChangeLocalityDetector;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.codeInsight.multiverse.CodeInsightContexts;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.ProjectDisposeAwareDocumentListener;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.EditorMarkupModel;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiTreeChangeAdapter;
import com.intellij.psi.PsiTreeChangeEvent;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiTreeChangeEventImpl;
import com.intellij.util.Alarm;
import com.intellij.util.SlowOperations;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.ui.EDT;
import kotlinx.coroutines.CoroutineScope;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

final class PsiChangeHandler extends PsiTreeChangeAdapter implements Runnable {
  private static final ExtensionPointName<ChangeLocalityDetector> EP_NAME = new ExtensionPointName<>("com.intellij.daemon.changeLocalityDetector");

  private final Project myProject;
  private final Map<Document, List<Change>> changedElements = new WeakHashMap<>(); // guarded by changedElements
  private final FileStatusMap myFileStatusMap;
  @NotNull private final Predicate<? super Document> myIsDocumentWorthBothering;
  private final Alarm myUpdateFileStatusAlarm;

  private record Change(@NotNull PsiElement psiElement, boolean whiteSpaceOptimizationAllowed) {}

  PsiChangeHandler(@NotNull Project project,
                   @NotNull FileStatusMap fileStatusMap,
                   @NotNull Disposable parentDisposable,
                   @NotNull CoroutineScope coroutineScope,
                   @NotNull Predicate<? super Document> isDocumentWorthBothering) {
    myProject = project;
    myFileStatusMap = fileStatusMap;
    myIsDocumentWorthBothering = isDocumentWorthBothering;
    myUpdateFileStatusAlarm = new Alarm(coroutineScope, Alarm.ThreadToUse.POOLED_THREAD);
    DocumentAfterCommitListener.listen(project, parentDisposable, coroutineScope, document -> updateChangesForDocumentOnCommit(document));
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(ProjectDisposeAwareDocumentListener.create(project, new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        myFileStatusMap.addDocumentCompositeDirtyRange(event);
      }
    }), parentDisposable);
    PsiManager.getInstance(project).addPsiTreeChangeListenerBackgroundable(this, parentDisposable);
  }

  private void updateChangesForDocumentOnCommit(@NotNull Document document) {
    if (myProject.isDisposed()) {
      return;
    }
    // don't create PSI for files in other projects
    PsiFile psiFile = getRawCachedPsiFile(document);
    if (psiFile != null) {
      synchronized (changedElements) {
        // The document has been changed, but psi hasn't
        // We may still need to rehighlight the file if there were changes inside highlighted ranges.
        if (!UpdateHighlightersUtil.isWhitespaceOptimizationAllowed(document) && !changedElements.containsKey(document)) {
          storeChangedElement(psiFile, document, true);
        }
      }
    }
    Editor selectedEditor = FileEditorManager.getInstance(myProject).getSelectedTextEditor();
    PsiFile selectedPsiFile;
    if (selectedEditor == null) {
      selectedPsiFile = null;
    }
    else {
      selectedPsiFile = getRawCachedPsiFile(selectedEditor.getDocument());
    }
    Application application = ApplicationManager.getApplication();
    if (selectedPsiFile != null && !application.isUnitTestMode()) {
      application.invokeLater(() -> {
        if (!selectedEditor.isDisposed() &&
            selectedEditor.getMarkupModel() instanceof EditorMarkupModel markupModel) {
          ErrorStripeUpdateManager.getInstance(myProject).setOrRefreshErrorStripeRenderer(markupModel, selectedPsiFile);
        }
      }, ModalityState.stateForComponent(selectedEditor.getComponent()), myProject.getDisposed());
    }
    queueUpdateFileStatusQueue();
  }

  private PsiFile getRawCachedPsiFile(@NotNull Document document) {
    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    return virtualFile == null || !virtualFile.isValid() ? null : TextEditorBackgroundHighlighter.getCachedFileToHighlight(myProject, virtualFile, CodeInsightContexts.anyContext());
  }

  @Override
  public void beforeChildrenChange(@NotNull PsiTreeChangeEvent event) {
    // this event sent always before every PSI change, even not significant one (like after quick typing/backspacing char)
    // mark file dirty just in case
    PsiFile psiFile = event.getFile();
    if (psiFile != null) {
      Document document = PsiDocumentManager.getInstance(myProject).getCachedDocument(psiFile);
      if (document != null && myIsDocumentWorthBothering.test(document)) {
        myFileStatusMap.markFileScopeDirtyDefensively(document, event);
      }
    }
  }

  @Override
  public void childAdded(@NotNull PsiTreeChangeEvent event) {
    queueElement(event.getParent(), true, event.getFile());
  }

  @Override
  public void childRemoved(@NotNull PsiTreeChangeEvent event) {
    queueElement(event.getParent(), true, event.getFile());
  }

  @Override
  public void childReplaced(@NotNull PsiTreeChangeEvent event) {
    queueElement(event.getNewChild(), typesEqual(event.getNewChild(), event.getOldChild()), event.getFile());
  }

  private static boolean typesEqual(PsiElement newChild, PsiElement oldChild) {
    return newChild != null && oldChild != null && newChild.getClass() == oldChild.getClass();
  }

  @Override
  public void childrenChanged(@NotNull PsiTreeChangeEvent event) {
    if (((PsiTreeChangeEventImpl)event).isGenericChange()) {
      return;
    }
    queueElement(event.getParent(), true, event.getFile());
  }

  @Override
  public void beforeChildMovement(@NotNull PsiTreeChangeEvent event) {
    queueElement(event.getOldParent(), true, event.getFile());
    queueElement(event.getNewParent(), true, event.getFile());
  }

  @Override
  public void propertyChanged(@NotNull PsiTreeChangeEvent event) {
    String propertyName = event.getPropertyName();
    if (!propertyName.equals(PsiTreeChangeEvent.PROP_WRITABLE)) {
      Object oldValue = event.getOldValue();
      // ignore workspace.xml
      if (!(oldValue instanceof VirtualFile vf) || shouldHandle(vf)) {
        DaemonCodeAnalyzer.getInstance(myProject).restart(event);
      }
    }
  }

  private void queueElement(@NotNull PsiElement child, boolean whitespaceOptimizationAllowed, @Nullable PsiFile psiFile) {
    if (psiFile == null) {
      psiFile = child.getContainingFile();
    }
    if (psiFile == null) {
      DaemonCodeAnalyzer.getInstance(myProject).restart(child);
      return;
    }

    if (!child.isValid()) {
      return;
    }

    PsiDocumentManagerEx pdm = (PsiDocumentManagerEx)PsiDocumentManager.getInstance(myProject);
    Document document = pdm.getCachedDocument(psiFile);
    if (document != null && myIsDocumentWorthBothering.test(document)) {
      VirtualFile virtualFile = psiFile.getVirtualFile();
      if (virtualFile != null && ProjectFileIndex.getInstance(myProject).isExcluded(virtualFile)) {
        // ignore changes in excluded files
        return;
      }
      if (pdm.getSynchronizer().getTransaction(document) == null) {
        // content reload, language level change or some other big change
        DaemonCodeAnalyzer.getInstance(myProject).restart(child);
        return;
      }

      storeChangedElement(child, document, whitespaceOptimizationAllowed);
    }
  }

  private void storeChangedElement(@NotNull PsiElement child, @NotNull Document document, boolean whitespaceOptimizationAllowed) {
    synchronized (changedElements) {
      List<Change> toUpdate = changedElements.computeIfAbsent(document, _->new ArrayList<>());
      toUpdate.add(new Change(child, whitespaceOptimizationAllowed));
    }
  }

  // handle queued elements
  @Override
  public void run() {
    ThreadingAssertions.assertBackgroundThread();

    ReadAction.runBlocking(() -> {
      // assume changedElement won't change under read action
      boolean needRestart = handleChangedElements();
      boolean hasUncommittedDocuments = PsiDocumentManager.getInstance(myProject).hasEventSystemEnabledUncommittedDocuments();
      if (DaemonCodeAnalyzerImpl.LOG.isDebugEnabled()) {
        DaemonCodeAnalyzerImpl.LOG.debug("flushUpdateFileStatusQueue: needRestart="+needRestart+"; hasUncommittedDocuments="+hasUncommittedDocuments+"; myFileStatusMap="+myFileStatusMap);
      }

      // when hasUncommittedDocuments=true, daemon will restart again on commit anyway
      if (needRestart && !hasUncommittedDocuments) {
        DaemonCodeAnalyzerImpl codeAnalyzer = (DaemonCodeAnalyzerImpl)DaemonCodeAnalyzer.getInstance(myProject);
        codeAnalyzer.stopProcess(true, "flushUpdateFileStatusQueue");
      }
    });
  }

  @RequiresBackgroundThread
  @RequiresReadLock
  void flushUpdateFileStatusQueue() {
    handleChangedElements();
  }

  // return true if myFileStatusMap has changed and we need restart
  @RequiresBackgroundThread
  @RequiresReadLock
  private boolean handleChangedElements() {
    ThreadingAssertions.assertReadAccess(); // only inside read/write action we can modify changedUpdate
    ThreadingAssertions.assertBackgroundThread();
    List<Map.Entry<Document, List<Change>>> entries;
    synchronized (changedElements) {
      entries = new ArrayList<>(changedElements.entrySet());
      changedElements.clear();
    }
    boolean changed = false;
    for (Map.Entry<Document, List<Change>> entry : entries) {
      Document document = entry.getKey();
      List<Change> changes = entry.getValue();
      for (Change change : changes) {
        changed |= doUpdateChild(document, change.psiElement(), change.whiteSpaceOptimizationAllowed());
      }
    }
    return changed;
  }

  // return true if myFileStatusMap has changed and we need restart
  @RequiresBackgroundThread
  @RequiresReadLock
  private boolean doUpdateChild(@NotNull Document document, @NotNull PsiElement child, boolean whitespaceOptimizationAllowed) {
    ThreadingAssertions.assertBackgroundThread();
    ThreadingAssertions.assertReadAccess();
    if (myProject.isDisposed()) {
      return false;
    }
    PsiFile psiFile;
    try {
      psiFile = child.getContainingFile();
    }
    catch (PsiInvalidElementAccessException e) {
      return true;
    }
    // CCE can be thrown from incorrectly implemented PSI, e.g.
    // in GoStubbedElementImpl: public GoFile getContainingFile() { return (GoFile)super.getContainingFile(); }
    catch (ClassCastException e) {
      return myFileStatusMap.markAllFilesDirty(e);
    }
    if (psiFile == null || psiFile instanceof PsiCompiledElement) {
      return myFileStatusMap.markAllFilesDirty(child);
    }
    VirtualFile virtualFile = psiFile.getVirtualFile();
    if (virtualFile != null && !shouldHandle(virtualFile)) {
      // ignore workspace.xml
      return false;
    }

    if (!psiFile.getViewProvider().correspondsToRealFile()) {
      return myFileStatusMap.markWholeFileScopeDirty(document, "Non-physical file update: " + psiFile);
    }

    TextRange existingDirtyScope = myFileStatusMap.getFileDirtyScopeForAllPassesCombined(document);
    PsiElement element = child instanceof PsiFile || whitespaceOptimizationAllowed &&
                                                     UpdateHighlightersUtil.isWhitespaceOptimizationAllowed(document)
                         ? child : child.getParent();
    boolean changed = false;
    while (true) {
      if (element == null || element instanceof PsiFile || element instanceof PsiDirectory) {
        changed |= myFileStatusMap.markAllFilesDirty("Top element: " + element+"; changed child: "+child);
        break;
      }

      PsiElement scope = getChangeHighlightingScope(element);
      if (scope != null) {
        TextRange scopeRange = scope.getTextRange();
        // if some unrelated scope already marked dirty, we shouldn't just add another scope and return,
        // because between these two dirty whitespaces might easily be some other non-whitespace PSI,
        // and this PSI element is not expected to be highlighted alone, which could lead to unexpected highlighter disappearances
        // see DaemonRespondToChangesTest.testPutArgumentsOnSeparateLinesIntentionMustNotRemoveErrorHighlighting
        if (existingDirtyScope == null || scopeRange.contains(existingDirtyScope)) {
          changed |= myFileStatusMap.markScopeDirty(document, scopeRange, scope);
          break;
        }
        existingDirtyScope = existingDirtyScope.union(scopeRange);
      }

      element = element.getParent();
    }
    return changed;
  }

  private boolean shouldHandle(@NotNull VirtualFile virtualFile) {
    try (AccessToken ignore = SlowOperations.knownIssue("IDEA-307614, EA-698479")) {
      return !ProjectUtil.isProjectOrWorkspaceFile(virtualFile) &&
             !ProjectRootManager.getInstance(myProject).getFileIndex().isExcluded(virtualFile);
    }
  }

  @RequiresReadLock
  @RequiresBackgroundThread
  private static @Nullable PsiElement getChangeHighlightingScope(@NotNull PsiElement element) {
    DefaultChangeLocalityDetector defaultDetector = null;
    for (ChangeLocalityDetector detector : EP_NAME.getExtensionList()) {
      if (detector instanceof DefaultChangeLocalityDetector def) {
        // run default detector last
        assert defaultDetector == null : defaultDetector;
        defaultDetector = def;
        continue;
      }
      PsiElement scope = detector.getChangeHighlightingDirtyScopeFor(element);
      if (scope != null) {
        return scope;
      }
    }
    assert defaultDetector != null : "com.intellij.codeInsight.daemon.impl.DefaultChangeLocalityDetector is unregistered";
    return defaultDetector.getChangeHighlightingDirtyScopeFor(element);
  }

  @TestOnly
  void waitForUpdateFileStatusQueue() {
    assert ApplicationManager.getApplication().isUnitTestMode();
    if (myUpdateFileStatusAlarm.isEmpty()) {
      return;
    }
    var done = new CompletableFuture<Void>();
    myUpdateFileStatusAlarm.addRequest(() -> done.complete(null), 0);
    if (EDT.isCurrentThreadEdt()) {
      // A background edtWriteAction can hold the write lock and wait for the EDT, while a queued request waits for that lock.
      TestDaemonCodeAnalyzerImpl.waitWhilePumping(done);
    }
    else {
      done.join();
    }
  }

  void runAfterUpdateFileStatusQueue(@NotNull Runnable runnable) {
    // synchronized to avoid data race when myUpdateFileStatusAlarm.cancel() in updateChangesForDocument called, then (from interleaved thread) waitForUpdateFileStatusQueue() called, then myUpdateFileStatusAlarm.addRequest() called, resulting in immediate return from waitForUpdateFileStatusQueue method because alarm is temporarily empty
    synchronized (myUpdateFileStatusAlarm) {
      assert runnable != this;
      myUpdateFileStatusAlarm.cancelRequest(runnable);
      myUpdateFileStatusAlarm.addRequest(runnable, 0);
    }
  }
  private void queueUpdateFileStatusQueue() {
    // synchronized to avoid data race when myUpdateFileStatusAlarm.cancel() in updateChangesForDocument called, then (from interleaved thread) waitForUpdateFileStatusQueue() called, then myUpdateFileStatusAlarm.addRequest() called, resulting in immediate return from waitForUpdateFileStatusQueue method because alarm is temporarily empty
    synchronized (myUpdateFileStatusAlarm) {
      myUpdateFileStatusAlarm.cancelRequest(this);
      myUpdateFileStatusAlarm.addRequest(this, 0);
    }
  }
}
