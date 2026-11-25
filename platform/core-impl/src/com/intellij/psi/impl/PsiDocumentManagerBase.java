// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl;

import com.intellij.codeInsight.multiverse.CodeInsightContext;
import com.intellij.codeInsight.multiverse.CodeInsightContextUtil;
import com.intellij.codeInsight.multiverse.CodeInsightContexts;
import com.intellij.codeWithMe.ClientId;
import com.intellij.concurrency.ThreadContext;
import com.intellij.core.CoreBundle;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.lang.ASTNode;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.AppUIExecutor;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.application.TransactionGuardImpl;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.ControlFlowExceptionKt;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.editor.impl.EditorDocumentPriorities;
import com.intellij.openapi.editor.impl.FrozenDocument;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileEditor.impl.FileDocumentManagerBase;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.FileIndexFacade;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.InvalidVirtualFileAccessException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.limits.FileSizeLimit;
import com.intellij.pom.core.impl.PomModelImpl;
import com.intellij.psi.AbstractFileViewProvider;
import com.intellij.psi.ExternalChangeActionUtil;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiDocumentListener;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import com.intellij.psi.impl.file.impl.FileManagerEx;
import com.intellij.psi.impl.smartPointers.SmartPointerManagerEx;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.text.BlockSupport;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.ArrayUtil;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.SlowOperations;
import com.intellij.util.SystemProperties;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

public abstract class PsiDocumentManagerBase extends PsiDocumentManagerEx implements DocumentListener, Disposable {
  private static final Logger LOG = Logger.getInstance(PsiDocumentManagerBase.class);
  private static final Key<Document> HARD_REF_TO_DOCUMENT = Key.create("HARD_REFERENCE_TO_DOCUMENT");
  private static final Key<String> LAST_COMMIT_REASON = Key.create("LAST_COMMIT_REASON");

  private boolean isInsideCommitHandler; //accessed from EDT only

  private final Map<Document, List<Consumer<? super Document>>> documentCommitActions = CollectionFactory.createConcurrentWeakMap();
  private final Map<Object, Runnable> identifiedAllDocumentCommitActions = new LinkedHashMap<>(); //accessed from EDT only
  private final List<Runnable> allDocumentCommitActions = new ArrayList<>(); //accessed from EDT only

  @ApiStatus.Internal
  protected final Project myProject;
  private final PsiManager myPsiManager;
  private final DocumentCommitProcessor myDocumentCommitProcessor;

  /**
   * The main timeline queue of the documents that wait for a commit. A forked timeline never reads it and never changes it.
   * Use {@link #isInUncommittedSet} for a per-timeline answer.
   */
  private final Set<Document> myUncommittedDocuments = Collections.newSetFromMap(CollectionFactory.createConcurrentWeakMap());
  private final Map<Document, Throwable> myUncommittedDocumentTraces = CollectionFactory.createConcurrentWeakMap();
  /**
   * The uncommitted state of every document, per timeline. It lives outside versioned storage on purpose: the main
   * version counter advances in each write action, while this state must span every write action until the document is
   * published. See {@link DocumentUncommittedStateManager}.
   */
  private final DocumentUncommittedStateManager myUncommittedState;

  private boolean myPerformBackgroundCommit = true;

  @SuppressWarnings("ThreadLocalNotStaticFinal")
  private final ThreadLocal<Integer> myIsCommitInProgress = new ThreadLocal<>();
  private static final ThreadLocal<Boolean> ourIsFullReparseInProgress = new ThreadLocal<>();
  private final PsiToDocumentSynchronizer mySynchronizer;

  private final List<Listener> myListeners = ContainerUtil.createLockFreeCopyOnWriteList();
  @ApiStatus.Internal
  protected volatile boolean myUnitTestMode = ApplicationManager.getApplication().isUnitTestMode();

  protected PsiDocumentManagerBase(@NotNull Project project) {
    myProject = project;
    myUncommittedState = new DocumentUncommittedStateManager(project);
    myPsiManager = PsiManager.getInstance(project);
    myDocumentCommitProcessor = ApplicationManager.getApplication().getService(DocumentCommitProcessor.class);
    mySynchronizer = new PsiToDocumentSynchronizer(this, project.getMessageBus());
    project.getMessageBus().connect(this).subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void fileContentLoaded(final @NotNull VirtualFile virtualFile, @NotNull Document document) {
        PsiFile psiFile;
        if (virtualFile instanceof LightVirtualFile) {
          psiFile = getCachedPsiFileForLoadedContent(virtualFile);
        }
        else {
          psiFile = ReadAction.computeBlocking(() -> getCachedPsiFileForLoadedContent(virtualFile));
        }
        fireDocumentCreated(document, psiFile);
      }
    });
  }

  private @Nullable PsiFile getCachedPsiFileForLoadedContent(@NotNull VirtualFile virtualFile) {
    // todo IJPL-339 figure out which psi file to pass here or get rid of psi file at all
    return myProject.isDisposed() || !virtualFile.isValid() ? null : getCachedPsiFile(virtualFile, CodeInsightContexts.anyContext());
  }

  // dodo IJPL-339: deprecate this method?
  @Override
  public @Nullable PsiFile getPsiFile(@NotNull Document document) {
    return getPsiFile(document, CodeInsightContexts.anyContext());
  }

  @ApiStatus.Experimental
  @Override
  public @Nullable PsiFile getPsiFile(@NotNull Document document, @NotNull CodeInsightContext context) {
    if (document instanceof DocumentWindow && !((DocumentWindow)document).isValid()) {
      return null;
    }

    PsiFile psiFile = getCachedPsiFile(document, context);
    if (psiFile != null) {
      return ensureValidFile(psiFile, "Cached PSI");
    }

    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    if (virtualFile == null || !virtualFile.isValid()) return null;

    psiFile = getFileManager().findFile(virtualFile, context);
    if (psiFile == null) return null;

    return psiFile;
  }

  private static @NotNull PsiFile ensureValidFile(@NotNull PsiFile psiFile, @NotNull @NonNls String debugInfo) {
    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      return psiFile;
    }
    if (!psiFile.isValid()) throw new PsiInvalidElementAccessException(psiFile, debugInfo);
    return psiFile;
  }

  @Override
  @ApiStatus.Internal
  public @NotNull Project getProject() {
    return myProject;
  }

  @Override
  @ApiStatus.Internal
  public void associatePsi(@NotNull Document document, @NotNull PsiFile file) {
    if (file.getProject() != myProject) {
      throw new IllegalArgumentException("Method associatePsi() called with file from the wrong project. Expected: "+myProject+" but got: "+file.getProject());
    }
    VirtualFile vFile = file.getViewProvider().getVirtualFile();
    Document cachedDocument = FileDocumentManager.getInstance().getCachedDocument(vFile);
    if (cachedDocument != null && cachedDocument != document) {
      throw new IllegalStateException("Can't replace existing document");
    }

    FileDocumentManagerBase.registerDocument(document, vFile);
  }

  @Override
  public final @Nullable PsiFile getCachedPsiFile(@NotNull Document document) {
    return getCachedPsiFile(document, CodeInsightContexts.anyContext());
  }

  @ApiStatus.Internal
  @Override
  public final PsiFile getCachedPsiFile(@NotNull Document document, @NotNull CodeInsightContext context) {
    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    return virtualFile == null || !virtualFile.isValid() ? null : getCachedPsiFile(virtualFile, context);
  }

  /**
   * @return associated psi file, it's it cached in {@link FileManagerEx}.
   * It's guaranteed to not perform any expensive ops like creating files/reparse/resurrecting PsiFile from temp comatose state.
   */
  @ApiStatus.Internal
  @Override
  public final @Nullable PsiFile getRawCachedFile(@NotNull VirtualFile virtualFile, @NotNull CodeInsightContext context) {
    return getFileManager().getFastCachedPsiFile(virtualFile, context);
  }

  @ApiStatus.Internal
  @Override
  public final @NotNull @Unmodifiable List<FileViewProvider> getCachedViewProviders(@NotNull Document document) {
    VirtualFile virtualFile = getVirtualFile(document);
    if (virtualFile == null) return Collections.emptyList();
    return getFileManager().findCachedViewProviders(virtualFile);
  }

  private static @Nullable VirtualFile getVirtualFile(@NotNull Document document) {
    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    if (virtualFile == null || !virtualFile.isValid()) return null;
    return virtualFile;
  }

  private @Nullable PsiFile getCachedPsiFile(@NotNull VirtualFile virtualFile, @NotNull CodeInsightContext context) {
    try {
      return getFileManager().getCachedPsiFile(virtualFile, context);
    }
    catch (InvalidVirtualFileAccessException ignored) {
      return null;
    }
  }

  private @NotNull FileManagerEx getFileManager() {
    return ((PsiManagerEx)myPsiManager).getFileManagerEx();
  }

  @Override
  public Document getDocument(@NotNull PsiFile psiFile) {
    return getDocument(psiFile, false);
  }

  @Override
  public Document getDocumentForNonPhysicalLightFile(@NotNull PsiFile psiFile) {
    FileViewProvider viewProvider = psiFile.getViewProvider();
    VirtualFile virtualFile = viewProvider.getVirtualFile();
    if (viewProvider.correspondsToRealFile() || !(virtualFile instanceof LightVirtualFile)) {
      throw new IllegalArgumentException("Expected non-physical light PSI file, got " + psiFile +
                                         "; virtualFile=" + virtualFile +
                                         "; physical=" + viewProvider.correspondsToRealFile());
    }
    return getDocument(psiFile, true);
  }

  private Document getDocument(@NotNull PsiFile psiFile, boolean forNonPhysicalLightFile) {
    Document document = getCachedDocument(psiFile);
    if (document != null) {
      if (!psiFile.getViewProvider().correspondsToRealFile()) {
        PsiUtilCore.ensureValid(psiFile);
        associatePsi(document, psiFile);
      }
      return document;
    }

    FileViewProvider viewProvider = psiFile.getViewProvider();
    if (!viewProvider.supportsSendingPsiEvents()) {
      return null;
    }

    VirtualFile virtualFile = viewProvider.getVirtualFile();
    FileDocumentManager fileDocumentManager = FileDocumentManager.getInstance();
    if (forNonPhysicalLightFile) {
      document = ((FileDocumentManagerBase)fileDocumentManager).getDocumentForLightVirtualFile((LightVirtualFile)virtualFile);
    }
    else {
      document = fileDocumentManager.getDocument(virtualFile, myProject);
    }
    if (document != null) {
      if (document.getTextLength() != psiFile.getTextLength()) {
        // We have internal state inconsistency, it might be a good idea to contact the core team if you are able to reproduce this error.
        String message = "Document/PSI mismatch: " + psiFile + " of " + psiFile.getClass() +
                         "; viewProvider=" + viewProvider +
                         "; uncommitted=" + Arrays.toString(getUncommittedDocuments());
        String documentText = document.getText();
        String fileText;
        try {
          fileText = psiFile.getText();
        }
        catch (AssertionError e) {
          fileText = "file.getText() failed with an error: " + e;
        }
        throw new RuntimeExceptionWithAttachments(message,
                                                  new Attachment("document.txt", documentText),
                                                  new Attachment("psi.txt", fileText));
      }

      if (!viewProvider.correspondsToRealFile()) {
        PsiUtilCore.ensureValid(psiFile);
        associatePsi(document, psiFile);
        psiFile.putUserData(HARD_REF_TO_DOCUMENT, document);
      }
    }

    return document;
  }

  @Override
  public Document getCachedDocument(@NotNull PsiFile psiFile) {
    if (!psiFile.isPhysical()) return null;
    VirtualFile vFile = psiFile.getViewProvider().getVirtualFile();
    return FileDocumentManager.getInstance().getCachedDocument(vFile);
  }

  @Override
  public void commitAllDocuments() {
    if (InternalPsiVersioning.isInForkedTimeline()) {
      throw new IllegalStateException("It is allowed to only commit one document inside isolated timeline. Please use `PsiDocumentManager#commitDocument`");
    }
    ThreadingAssertions.assertEventDispatchThread();
    WriteIntentReadAction.run(() -> {
      ((TransactionGuardImpl)TransactionGuard.getInstance()).assertWriteSafeEnvironment();

      if (myUncommittedDocuments.isEmpty()) return;

      Document[] documents = getUncommittedDocuments();
      for (Document document : documents) {
        if (isCommitted(document)) {
          if (!isEventSystemEnabled(document)) {
            // another thread has just committed it, everything's fine
            continue;
          }
          LOG.error("Committed document in uncommitted set: " + document);
        }
        if (!doCommit(document) && isEventSystemEnabled(document)) {
          LOG.error("Couldn't commit " + document);
        }
      }
      LOG.assertTrue(!hasEventSystemEnabledUncommittedDocuments(), myUncommittedDocuments);
    });
  }

  @Override
  public boolean commitAllDocumentsUnderProgress() {
    Application application = ApplicationManager.getApplication();
    if (application.isDispatchThread()) {
      if (application.isWriteAccessAllowed()) {
        commitAllDocuments();
        //there are lot of existing actions/processors/tests which execute it under write lock
        //do not show this message in unit test mode
        if (!application.isUnitTestMode()) {
          LOG.error("Do not call commitAllDocumentsUnderProgress inside write-action");
        }
        return true;
      }
      else if (application.isUnitTestMode()) {
        WriteAction.run(() -> commitAllDocuments());
        return true;
      }
    }
    final int semaphoreTimeoutInMs = 50;
    Runnable commitAllDocumentsRunnable = () -> {
      Semaphore semaphore = new Semaphore(1);
      AppUIExecutor.onWriteThread().later().submit(() -> {
        getInstance(myProject).performWhenAllCommitted(new Runnable() {
          @Override
          public void run() {
            semaphore.up();
          }

          @Override
          public String toString() {
            return "commitAllDocumentsUnderProgress()";
          }
        });
      });
      while (!semaphore.waitFor(semaphoreTimeoutInMs)) {
        ProgressManager.checkCanceled();
      }
    };
    return ProgressManager.getInstance().runProcessWithProgressSynchronously(commitAllDocumentsRunnable,
                                                                             CoreBundle.message("progress.title.processing.documents"),
                                                                             true, myProject);
  }

  @Override
  public void performForCommittedDocument(@NotNull Document doc, @NotNull Runnable action) {
    if (!ApplicationManager.getApplication().isReadAccessAllowed() && !InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      ApplicationManager.getApplication().invokeLater(action);
      return;
    }
    Document document = getTopLevelDocument(doc);
    if (isCommitted(document)) {
      action.run();
    }
    else {
      addRunOnCommit(document, __ -> action.run());
    }
  }

  /**
   * Cancel previously registered action and schedules (new) action to be executed when all documents are committed.
   *
   * @param key    the (unique) id of the action.
   * @param action The action to be executed after automatic commit.
   *               This action will overwrite any action which was registered under this key earlier.
   *               The action will be executed in EDT.
   * @return true if action has been run immediately, or false if action was scheduled for execution later.
   */
  @Override
  @ApiStatus.Internal
  public boolean cancelAndRunWhenAllCommitted(@NonNls @NotNull Object key, @NotNull Runnable action) {
    ThreadingAssertions.assertEventDispatchThread();
    if (myProject.isDisposed()) {
      action.run();
      return true;
    }
    if (!hasEventSystemEnabledUncommittedDocuments()) {
      if (!isCommitInProgress()) {
        // in case of fireWriteActionFinished() we didn't execute 'actionsWhenAllDocumentsAreCommitted' yet
        assert identifiedAllDocumentCommitActions.isEmpty() && allDocumentCommitActions.isEmpty() :
          identifiedAllDocumentCommitActions + "; " + allDocumentCommitActions + "; " +
          "uncommitted docs: " + StringUtil.join(
            myUncommittedDocuments,
            document -> document +
                        ":isEventSystemEnabled=" + isEventSystemEnabled(document) +
                        ":virtualFile=" + getVirtualFile(document),
            ","
          );
      }
      action.run();
      return true;
    }

    assertWeAreOutsideAfterCommitHandler();

    identifiedAllDocumentCommitActions.put(key, ClientId.decorateRunnable(action));
    return false;
  }

  /**
   * Adds {@code action} to the list of actions to be called when the document is committed.
   * <br>NB. Do not leak the document instance from the {@code action} code,
   * to prevent excessive memory consumption when the {@link Document} is going to be garbage-collected.
   * For example, this code is wrong:
   * {@code addRunOnCommit(document, d->document.getText())}
   * because the lambda {@code d->document.getText()} leaks the document instance.
   * Use the document passed to the {@link Consumer} instead, e.g.:
   * {@code addRunOnCommit(document, d->d.getText())}
   */
  @ApiStatus.Internal
  @Override
  public void addRunOnCommit(@NotNull Document document, @NotNull Consumer<? super @NotNull Document> action) {
    List<Consumer<? super Document>> actions = documentCommitActions.computeIfAbsent(document, __ -> ContainerUtil.createConcurrentList());
    actions.add(ThreadContext.captureThreadContext(action));
  }

  /**
   * @deprecated for binary compatibility only, use {@link #addRunOnCommit(Document, Consumer)} instead
   */
  @Deprecated
  @ApiStatus.Internal
  public void addRunOnCommit(@NotNull Document document, @NotNull Runnable action) {
    throw new AbstractMethodError();
  }

  private @NotNull @Unmodifiable List<Consumer<? super Document>> getAndClearDocumentCommitActions(@NotNull Document document) {
    List<Consumer<? super Document>> list = documentCommitActions.remove(document);
    return list == null ? Collections.emptyList() : list;
  }

  @RequiresEdt
  private @NotNull @Unmodifiable List<Runnable> getAndClearAllDocumentCommitActions() {
    ThreadingAssertions.assertEventDispatchThread();

    List<Runnable> actions = new ArrayList<>();
    actions.addAll(identifiedAllDocumentCommitActions.values());
    actions.addAll(allDocumentCommitActions);
    identifiedAllDocumentCommitActions.clear();
    allDocumentCommitActions.clear();
    return actions;
  }

  @Override
  public void commitDocument(@NotNull Document doc) {
    Document document = getTopLevelDocument(doc);

    if (!InternalPsiVersioning.isInForkedTimeline() && isEventSystemEnabled(document)) {
      ((TransactionGuardImpl)TransactionGuard.getInstance()).assertWriteSafeEnvironment();
    }

    if (!isCommitted(document)) {
      if (InternalPsiVersioning.isInForkedTimeline()) {
        doCommitLightweight(document);
      } else {
        doCommit(document);
      }
    }
  }

  @ApiStatus.Internal
  @Override
  public boolean isEventSystemEnabled(@NotNull Document document) {
    // read action here is needed because `getCachedViewProviders` attempts to reanimate.
    // Hopefully with eager revalidation we can remove the branching logic
    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      return isEventSystemEnabled0(document);
    }
    else {
      return ReadAction.computeBlocking(() -> isEventSystemEnabled0(document));
    }
  }

  private boolean isEventSystemEnabled0(@NotNull Document document) {
    List<FileViewProvider> viewProviders = getCachedViewProviders(document);
    return CodeInsightContextUtil.isEventSystemEnabled(viewProviders);
  }

  @ApiStatus.Internal
  @Override
  public boolean finishCommit(@NotNull Document document,
                              @NotNull @Unmodifiable List<? extends BooleanRunnable> finishProcessors,
                              @NotNull @Unmodifiable List<? extends BooleanRunnable> reparseInjectedProcessors,
                              @NotNull DocumentCommitKind commitKind,
                              @NotNull Object reason) {
    assert !myProject.isDisposed() : "Already disposed";
    if (!commitKind.isLightweight() && isEventSystemEnabled(document)) {
      ((TransactionGuardImpl)TransactionGuard.getInstance()).assertWriteSafeEnvironment();
    }
    boolean[] ok = {true};
    if (!commitKind.isAsynchronous()) {
      ok[0] = finishCommitWithPublishing(document, finishProcessors, reparseInjectedProcessors, commitKind);
    }
    else {
      ApplicationManager.getApplication().runWriteAction(() -> {
        ok[0] = finishCommitWithPublishing(document, finishProcessors, reparseInjectedProcessors, commitKind);
      });
    }

    if (ok[0] && !commitKind.isLightweight()) {
      // run after commit actions outside write action
      runAfterCommitActions(document);
      if (DebugUtil.DO_EXPENSIVE_CHECKS && !ApplicationManagerEx.isInStressTest()) {
        checkAllElementsValid(document, reason);
      }
    }
    return ok[0];
  }

  /**
   * The final stage of document commit, which publishes the reparsed tree.
   * If {@code commitKind} is not {@link DocumentCommitKind.Lightweight},
   * then this method runs publishing of PSI events
   */
  @ApiStatus.Internal
  protected boolean finishCommitWithPublishing(@NotNull Document document,
                                               @NotNull @Unmodifiable List<? extends BooleanRunnable> finishProcessors,
                                               @NotNull @Unmodifiable List<? extends BooleanRunnable> reparseInjectedProcessors,
                                               @NotNull DocumentCommitKind commitKind) {
    if (!commitKind.isLightweight() && isEventSystemEnabled(document)) {
      ((TransactionGuardImpl)TransactionGuard.getInstance()).assertWriteSafeEnvironment();
    }
    if (myProject.isDisposed()) return false;
    assert !(document instanceof DocumentWindow);

    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);

    // Capture the providers before fastenBelts(), because fastenBelts() can create a provider,
    // and the commit does not reparse a provider that it did not see at the start.
    List<FileViewProvider> viewProviders = getCachedViewProviders(document);

    if (virtualFile != null && !commitKind.isLightweight()) {
      SmartPointerManagerEx.getInstanceEx(myProject).fastenBelts(virtualFile);
    }

    AtomicBoolean success = new AtomicBoolean(true);
    executeInsideCommit(() -> {
      try {
        success.set(ProgressManager.getInstance().computeInNonCancelableSection(() -> {
          if (viewProviders.isEmpty()) {
            if (!commitKind.isLightweight()) {
              handleCommitWithoutPsi(document);
            }
            return true;
          }
          return commitToExistingPsi(document, finishProcessors, reparseInjectedProcessors, commitKind, virtualFile, viewProviders);
        }));
      }
      catch (Throwable e) {
        try {
          if (!commitKind.isLightweight()) {
            forceReload(virtualFile, viewProviders);
          }
        }
        finally {
          LOG.error("Exception while committing " + viewProviders + (InternalPsiVersioning.isInForkedTimeline() ? "" : ", eventSystemEnabled=" + isEventSystemEnabled(document)), e);
        }
      }
      finally {
        if (success.get()) {
          if (commitKind.isLightweight()) {
            // The commit records the state of this timeline itself, with the baseline that it carries.
            LOG.debug("lightweight finishCommitInWriteAction: " + document + " became committed");
          }
          else {
            myUncommittedDocuments.remove(document);
            if (LOG.isTraceEnabled()) {
              LOG.trace("finishCommitInWriteAction: " + document + " became committed");
            }
            myUncommittedDocumentTraces.remove(document);
          }
        }
      }
    });
    return success.get();
  }

  /**
   * Runs the finish processors, publishes the commit, and synchronizes every cached view provider.
   *
   * @param committedViewProviders the view providers whose PSI the finish processors reparse
   */
  private boolean commitToExistingPsi(@NotNull Document document,
                                      @NotNull @Unmodifiable List<? extends BooleanRunnable> finishProcessors,
                                      @NotNull @Unmodifiable List<? extends BooleanRunnable> reparseInjectedProcessors,
                                      @NotNull DocumentCommitKind commitKind,
                                      @Nullable VirtualFile virtualFile,
                                      @NotNull @Unmodifiable List<? extends FileViewProvider> committedViewProviders) {
    boolean synchronously = !commitKind.isAsynchronous();
    for (BooleanRunnable finishRunnable : finishProcessors) {
      boolean success = finishRunnable.run();
      if (synchronously) {
        assert success : finishRunnable + " in " + finishProcessors;
      }
      if (!success) {
        return false;
      }
    }
    if (commitKind instanceof DocumentCommitKind.Lightweight) {
      // A lightweight commit does not publish, so it must not end the pending state of the main timeline.
      // It records its own baseline instead, and it must do that before `contentsSynchronized` below,
      // because the content of a view provider is the last committed text of the current timeline.
      DocumentCommitKind.Lightweight lightweight = (DocumentCommitKind.Lightweight)commitKind;
      DocumentUncommittedStateManager.Baseline previous = myUncommittedState.getCurrentBaseline(document);
      myUncommittedState.recordForkedCommit(document, lightweight.getFrozen(), lightweight.getEventWatermark());
      updatePointersInLightweightCommit(document, previous, lightweight);
    }
    else {
      publishCommit(document, "reparse");
    }
    if (virtualFile != null) {
      SmartPointerManagerEx.getInstanceEx(myProject).updatePointerTargetsAfterReparse(virtualFile);
    }
    // The current providers can differ from committedViewProviders only by a provider that appeared during the commit.
    // For example, findFile() in fastenBelts() or in a PSI listener can create one.
    // Such a provider holds the PSI of the previous committed text, and no finish processor reparses it.
    List<FileViewProvider> viewProviders = getCachedViewProviders(document);
    for (FileViewProvider viewProvider : viewProviders) {
      if (committedViewProviders.contains(viewProvider) || !(viewProvider instanceof AbstractFileViewProvider)) {
        viewProvider.contentsSynchronized();
      }
      else {
        // reload the provider from the committed text, in the same way as handleCommitWithoutPsi()
        ExternalChangeActionUtil.externalChangeAction(((AbstractFileViewProvider)viewProvider)::onContentReload).run();
      }
    }
    for (BooleanRunnable runnable : reparseInjectedProcessors) {
      if (!runnable.run()) return false;
    }
    return true;
  }

  private void updatePointersInLightweightCommit(@NotNull Document document,
                                                 @Nullable DocumentUncommittedStateManager.Baseline previous,
                                                 DocumentCommitKind.Lightweight lightweight) {
    if (previous != null) {
      // The committed ranges of the smart pointers are versioned, so this moves them only in the current timeline.
      // The forked PSI does not include the events after the watermark.
      List<DocumentEvent> events = previous.getEventsUntil(lightweight.getEventWatermark());
      if (!events.isEmpty()) {
        SmartPointerManagerEx.getInstanceEx(myProject).updatePointers(document, previous.getFrozen(), events);
      }
    }
  }

  @ApiStatus.Internal
  @Override
  public void forceReload(@Nullable VirtualFile virtualFile, @NotNull @Unmodifiable List<? extends FileViewProvider> viewProviders) {
    if (!viewProviders.isEmpty()) {
      DebugUtil.performPsiModification("psi.forceReload", () -> {
        for (FileViewProvider viewProvider : viewProviders) {
          ((AbstractFileViewProvider)viewProvider).markInvalidated();
        }
      });
    }
    if (virtualFile != null) {
      getFileManager().forceReload(virtualFile);
    }
  }

  private void checkAllElementsValid(@NotNull Document document, @NotNull Object reason) {
    PsiFile psiFile = getCachedPsiFile(document);
    if (psiFile != null) {
      psiFile.accept(new PsiRecursiveElementWalkingVisitor() {
        @Override
        public void visitElement(@NotNull PsiElement element) {
          if (!element.isValid()) {
            throw new AssertionError("Commit to '" + psiFile.getVirtualFile() + "' has led to invalid element: " + element + "; Reason: '" + reason + "'");
          }
        }
      });
    }
  }

  private boolean doCommit(@NotNull Document document) {
    assert !isCommitInProgress() : "Do not call commitDocument() from inside PSI change listener";

    // otherwise there are many clients calling commitAllDocs() on PSI childrenChanged()
    if (getSynchronizer().isDocumentAffectedByTransactions(document)) {
      return false;
    }

    PsiFile psiFile = getPsiFile(document);
    if (psiFile == null) {
      document.putUserData(LAST_COMMIT_REASON, "no PSI file");
      myUncommittedDocuments.remove(document);
      if (LOG.isTraceEnabled()) {
        LOG.trace("doCommit: " + document + " became committed since psiFile==null");
      }
      myUncommittedDocumentTraces.remove(document);
      runAfterCommitActions(document);
      return true; // the project must be closing or file deleted
    }

    if (ApplicationManager.getApplication().isDispatchThread()) {
      ApplicationManager.getApplication().runWriteAction(() -> doCommit(document, psiFile));
    }
    else {
      doCommit(document, psiFile);
    }

    return true;
  }

  private void doCommitLightweight(@NotNull Document document) {
    if (!InternalPsiVersioning.isInForkedTimeline()) {
      throw new IllegalStateException("Lightweight commit is allowed only in forked timeline");
    }
    executeInsideCommit(() -> myDocumentCommitProcessor.commitSynchronouslyLightweight(document, myProject));
  }

  private void doCommit(@NotNull Document document, @NotNull PsiFile psiFile) {
    assert !isCommitInProgress() : "Do not call commitDocument() from inside PSI change listener";
    executeInsideCommit(() -> myDocumentCommitProcessor.commitSynchronously(document, myProject, psiFile));
    assert !isInUncommittedSet(document) : "Document :" + document;
    runAfterCommitActions(document);
  }

  // true if the PSI is being modified and events being sent
  @Override
  public boolean isCommitInProgress() {
    return myIsCommitInProgress.get() != null || isFullReparseInProgress();
  }

  // inside this method isCommitInProgress() == true
  private void executeInsideCommit(@NotNull Runnable runnable) {
    Integer counter = myIsCommitInProgress.get();
    myIsCommitInProgress.set(counter == null ? 1 : counter + 1);
    try {
      runnable.run();
    }
    finally {
      myIsCommitInProgress.set(counter);
    }
  }

  @ApiStatus.Internal
  public static boolean isFullReparseInProgress() {
    return ourIsFullReparseInProgress.get() == Boolean.TRUE;
  }

  @Override
  public <T> T commitAndRunReadAction(@NotNull Computable<T> computation) {
    Ref<T> ref = Ref.create(null);
    commitAndRunReadAction(() -> ref.set(computation.compute()));
    return ref.get();
  }

  @Override
  public void reparseFiles(@NotNull Collection<? extends VirtualFile> files, boolean includeOpenFiles) {
    FileContentUtilCore.reparseFiles(files);
  }

  @Override
  public void commitAndRunReadAction(@NotNull Runnable runnable) {
    Application application = ApplicationManager.getApplication();
    if (application.isDispatchThread()) {
      commitAllDocuments();
      runnable.run();
      return;
    }

    if (application.holdsReadLock()) {
      LOG.error("Don't call commitAndRunReadAction inside ReadAction, it will cause a deadlock. " + Thread.currentThread());
    }

    while (true) {
      boolean executed = ReadAction.nonBlocking(() -> {
        if (!hasEventSystemEnabledUncommittedDocuments()) {
          runnable.run();
          return true;
        }
        return false;
      }).executeSynchronously();
      if (executed) break;

      ModalityState modality = ModalityState.defaultModalityState();
      Semaphore semaphore = new Semaphore(1);
      AppUIExecutor.onWriteThread(ModalityState.any()).submit(() -> {
        if (myProject.isDisposed()) {
          // committedness doesn't matter anymore; give clients a chance to do checkCanceled
          semaphore.up();
          return;
        }

        performWhenAllCommitted(modality, () -> semaphore.up());
      });

      while (!semaphore.waitFor(10)) {
        ProgressManager.checkCanceled();
      }
    }
  }

  /**
   * Schedules action to be executed when all documents are committed.
   *
   * @return true if action has been run immediately, or false if action was scheduled for execution later.
   */
  @Override
  public boolean performWhenAllCommitted(@NotNull Runnable action) {
    return performWhenAllCommitted(ModalityState.defaultModalityState(), action);
  }

  // return true when action is run, false when it's queued to run later
  @RequiresEdt
  private boolean performWhenAllCommitted(@NotNull ModalityState modality, @NotNull Runnable action) {
    assertWeAreOutsideVersionedEnvironment("performWhenAllCommitted()");
    ThreadingAssertions.assertEventDispatchThread();
    assertWeAreOutsideAfterCommitHandler();

    assert !myProject.isDisposed() : "Already disposed: " + myProject;
    if (!hasEventSystemEnabledUncommittedDocuments()) {
      action.run();
      return true;
    }

    allDocumentCommitActions.add(ThreadContext.captureThreadContext(action));

    if (modality != ModalityState.nonModal() && TransactionGuard.getInstance().isWriteSafeModality(modality)) {
      // this client obviously expects all documents to be committed ASAP even inside modal dialog
      for (Document document : myUncommittedDocuments) {
        try (AccessToken ignore = SlowOperations.knownIssue("IJPL-162971")) {
          commitAsync(document, "re-added because performWhenAllCommitted(" + modality + ") was called", modality);
        }
      }
    }
    return false;
  }

  @Override
  public void performLaterWhenAllCommitted(@NotNull Runnable runnable) {
    performLaterWhenAllCommitted(ModalityState.defaultModalityState(), runnable);
  }

  @Override
  public void performLaterWhenAllCommitted(@NotNull ModalityState modalityState, @NotNull Runnable runnable) {
    assertWeAreOutsideVersionedEnvironment("performLaterWhenAllCommitted()");
    Runnable whenAllCommitted = new Runnable() {
      @Override
      public void run() {
        ApplicationManager.getApplication().invokeLater(() -> {
          if (PsiDocumentManagerBase.this.hasEventSystemEnabledUncommittedDocuments()) {
            // no luck, will try later
            PsiDocumentManagerBase.this.performLaterWhenAllCommitted(runnable);
          }
          else {
            runnable.run();
          }
        }, modalityState, myProject.getDisposed());
      }

      @Override
      public String toString() {
        return "performLaterWhenAllCommitted(" + runnable + ")";
      }
    };
    if (ApplicationManager.getApplication().isDispatchThread() && isInsideCommitHandler()) {
      whenAllCommitted.run();
    }
    else {
      ApplicationManager.getApplication().invokeLater(() -> {
        if (!myProject.isDisposed()) {
          performWhenAllCommitted(whenAllCommitted);
        }
      });
    }
  }

  private void runAfterCommitActions(@NotNull Document document) {
    Application app = ApplicationManager.getApplication();
    if (!app.isDispatchThread() && isEventSystemEnabled(document)) {
      // have to run in EDT to guarantee data structure safe access and "execute in EDT" callbacks contract
      app.invokeLater(() -> {
        if (!myProject.isDisposed() && isCommitted(document)) {
          runAfterCommitActions(document);
        }
      });
      return;
    }
    runActions(document, getAndClearDocumentCommitActions(document));

    if (app.isDispatchThread()) {
      runActionsWhenAllCommitted();
    }
    else if (isEventSystemEnabled(document)) {
      app.invokeLater(() -> runActionsWhenAllCommitted(), myProject.getDisposed());
    }
  }

  @RequiresEdt
  private void runActionsWhenAllCommitted() {
    ThreadingAssertions.assertEventDispatchThread();
    if (!mayRunActionsWhenAllCommitted()) return;

    // block adding listeners
    isInsideCommitHandler = true;

    try {
      runActions(getAndClearAllDocumentCommitActions());
    }
    finally {
      // unblock adding listeners
      isInsideCommitHandler = false;
    }
  }

  private static void runActions(@NotNull @Unmodifiable List<? extends Runnable> actions) {
    List<Pair<Runnable, Throwable>> exceptions = new ArrayList<>();
    for (Runnable action : actions) {
      try {
        ThreadContext.resetThreadContext(() -> {
          action.run();
          return null;
        });
      }
      catch (Throwable e) {
        if (!ControlFlowExceptionKt.isControlFlowException(e)) {
          // some actions are crazy enough to use PCE for their own control flow.
          // swallow and ignore to not disrupt completely unrelated control flow.
          exceptions.add(Pair.create(action, e));
        }
      }
    }
    for (Pair<Runnable, Throwable> pair : exceptions) {
      Runnable action = pair.getFirst();
      Throwable e = pair.getSecond();
      LOG.error("During running " + action, e);
    }
  }

  private static void runActions(@NotNull Document document, @NotNull @Unmodifiable List<? extends Consumer<? super Document>> actions) {
    List<Pair<Consumer<? super Document>, Throwable>> exceptions = new ArrayList<>();
    for (Consumer<? super Document> action : actions) {
      try {
        ThreadContext.resetThreadContext(() -> {
          action.accept(document);
          return null;
        });
      }
      catch (Throwable e) {
        if (!ControlFlowExceptionKt.isControlFlowException(e)) {
          // some actions are crazy enough to use PCE for their own control flow.
          // swallow and ignore to not disrupt completely unrelated control flow.
          exceptions.add(Pair.create(action, e));
        }
      }
    }
    for (Pair<Consumer<? super Document>, Throwable> pair : exceptions) {
      Consumer<? super Document> action = pair.getFirst();
      Throwable e = pair.getSecond();
      LOG.error("During running " + action, e);
    }
  }

  @RequiresEdt
  private boolean mayRunActionsWhenAllCommitted() {
    ThreadingAssertions.assertEventDispatchThread();
    return !isCommitInProgress() &&
           !(identifiedAllDocumentCommitActions.isEmpty() && allDocumentCommitActions.isEmpty()) &&
           !hasEventSystemEnabledUncommittedDocuments();
  }

  @Override
  public boolean hasEventSystemEnabledUncommittedDocuments() {
    try (AccessToken ignore = SlowOperations.knownIssue("IDEA-319884, EA-831652, IDEA-301732, EA-659436, IDEA-307614, EA-773260")) {
      return ContainerUtil.exists(myUncommittedDocuments, document -> isEventSystemEnabled(document));
    }
  }

  /**
   * Both {@code performWhenAllCommitted} methods need the main timeline queue of uncommitted documents, and they schedule a
   * commit that publishes to the main timeline. A versioned computation must not use either, so this method rejects the call.
   */
  private static void assertWeAreOutsideVersionedEnvironment(@NotNull String methodName) {
    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      throw new IncorrectOperationException("You must not call " + methodName + " in a versioned environment");
    }
  }

  private void assertWeAreOutsideAfterCommitHandler() {
    if (isInsideCommitHandler()) {
      throw new IncorrectOperationException("You must not call performWhenAllCommitted()/cancelAndRunWhenCommitted() from within after-commit handler");
    }
  }

  @RequiresEdt
  private boolean isInsideCommitHandler() {
    ThreadingAssertions.assertEventDispatchThread();
    return isInsideCommitHandler;
  }

  @Override
  public boolean isDocumentBlockedByPsi(@NotNull Document document) {
    return false;
  }

  @Override
  public void doPostponedOperationsAndUnblockDocument(@NotNull Document document) {
  }

  private void fireDocumentCreated(@NotNull Document document, PsiFile file) {
    myProject.getMessageBus().syncPublisher(PsiDocumentListener.TOPIC).documentCreated(document, file, myProject);
    for (Listener listener : myListeners) {
      listener.documentCreated(document, file);
    }
  }

  @Override
  public @NotNull CharSequence getLastCommittedText(@NotNull Document document) {
    return getLastCommittedDocument(document).getImmutableCharSequence();
  }

  @Override
  public long getLastCommittedStamp(@NotNull Document document) {
    return getLastCommittedDocument(getTopLevelDocument(document)).getModificationStamp();
  }

  @Override
  public @Nullable Document getLastCommittedDocument(@NotNull PsiFile psiFile) {
    Document document = getDocument(psiFile);
    return document == null ? null : getLastCommittedDocument(document);
  }

  @Override
  @ApiStatus.Internal
  public @NotNull DocumentEx getLastCommittedDocument(@NotNull Document document) {
    if (document instanceof FrozenDocument) return (DocumentEx)document;

    if (document instanceof DocumentWindow) {
      DocumentWindow window = (DocumentWindow)document;
      Document delegate = window.getDelegate();
      if (delegate instanceof FrozenDocument) return (DocumentEx)window;

      if (!window.isValid()) {
        throw new AssertionError("host committed: " + isCommitted(delegate) + ", window=" + window);
      }

      return (DocumentEx)myUncommittedState.getFrozenWindow(delegate, window, () -> freezeWindow(window));
    }

    assert document instanceof DocumentImpl;
    FrozenDocument frozen = myUncommittedState.getLastCommittedText(document);
    return frozen != null ? frozen : ((DocumentImpl)document).freeze();
  }

  protected @NotNull DocumentWindow freezeWindow(@NotNull DocumentWindow document) {
    throw new UnsupportedOperationException();
  }

  @Override
  @ApiStatus.Internal
  public @NotNull @Unmodifiable List<DocumentEvent> getEventsSinceCommit(@NotNull Document document) {
    assert document instanceof DocumentImpl : document;
    return myUncommittedState.getEventsSinceCommit(document);
  }

  @Override
  public @NotNull Document @NotNull [] getUncommittedDocuments() {
    ThreadingAssertions.assertReadAccess();
    if (myUncommittedDocuments.isEmpty()) {
      // myUncommittedDocuments is ConcurrentRefHashMap, so default toArray iterates it twice, even if collection is empty
      // (which is a common case during batch code analysis)
      return Document.EMPTY_ARRAY;
    }
    Document[] documents = myUncommittedDocuments.toArray(Document.EMPTY_ARRAY);
    return ArrayUtil.stripTrailingNulls(documents);
  }

  @ApiStatus.Internal
  @Override
  public @NotNull Map<Document, Throwable> getUncommitedDocumentsWithTraces() {
    return Collections.unmodifiableMap(myUncommittedDocumentTraces);
  }

  @ApiStatus.Internal
  @Override
  public boolean isInUncommittedSet(@NotNull Document document) {
    Document topLevelDocument = getTopLevelDocument(document);
    if (InternalPsiVersioning.isInForkedTimeline()) {
      // `myUncommittedDocuments` belongs to the main timeline, so a forked timeline must not read it. The holder answers
      // per timeline: the document waits for a commit while events exist after the baseline of this timeline.
      return myUncommittedState.hasPendingEvents(topLevelDocument);
    }
    return myUncommittedDocuments.contains(topLevelDocument);
  }

  @Override
  public boolean isCommitted(@NotNull Document document) {
    document = getTopLevelDocument(document);
    if (getSynchronizer().isInSynchronization(document)) return true;
    return (!(document instanceof DocumentEx) || !((DocumentEx)document).isInEventsHandling())
           && !isInUncommittedSet(document);
  }

  public static @NotNull Document getTopLevelDocument(@NotNull Document document) {
    return document instanceof DocumentWindow ? ((DocumentWindow)document).getDelegate() : document;
  }

  @Override
  public boolean hasUncommitedDocuments() {
    return !isCommitInProgress() && !myUncommittedDocuments.isEmpty();
  }

  @Override
  public void beforeDocumentChange(@NotNull DocumentEvent event) {
    if (myProject.isDisposed()) {
      return;
    }

    Document document = event.getDocument();

    if (document instanceof DocumentImpl) {
      myUncommittedState.startBaselineIfAbsent((DocumentImpl)document);
    }

    notifyViewProvidersAboutIncomingChanges(document);
  }

  private void notifyViewProvidersAboutIncomingChanges(@NotNull Document document) {
    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    boolean isRelevant = virtualFile != null && isRelevant(virtualFile);
    if (!isRelevant) {
      return;
    }

    List<FileViewProvider> viewProviders = getCachedViewProviders(document);
    for (FileViewProvider viewProvider : viewProviders) {
      boolean inMyProject = viewProvider.getManager() == myPsiManager;
      if (!inMyProject) {
        return;
      }

      if (!isAnyPsiFileInAtomicChange(viewProvider)) {
        beforeDocumentChangeOnUnlockedDocument(viewProvider);
      }
    }
  }

  private static boolean isAnyPsiFileInAtomicChange(@NotNull FileViewProvider viewProvider) {
    List<PsiFile> files = viewProvider.getAllFiles();
    for (PsiFile file : files) {
      if (file == null) {
        throw new AssertionError("View provider " + viewProvider +
                                 " (" + viewProvider.getClass() + ") returned null in its files array: " +
                                 files + " for file " +
                                 viewProvider.getVirtualFile());
      }

      if (PsiToDocumentSynchronizer.isInsideAtomicChange(file)) {
        return true;
      }
    }
    return false;
  }

  protected void beforeDocumentChangeOnUnlockedDocument(@NotNull FileViewProvider viewProvider) {
  }

  @Override
  public void documentChanged(@NotNull DocumentEvent event) {
    if (myProject.isDisposed()) {
      return;
    }

    Document document = event.getDocument();

    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    boolean isRelevant = virtualFile != null && isRelevant(virtualFile);

    List<FileViewProvider> viewProviders = getCachedViewProviders(document);
    if (viewProviders.isEmpty()) {
      commitChangeWithoutPsi(document);
      return;
    }

    if (!isRelevant) {
      publishCommit(document, "irrelevant file");
      return;
    }


    List<PsiFile> files = ContainerUtil.flatMap(viewProviders, p -> p.getAllFiles());
    if (files.isEmpty()) {
      commitChangeWithoutPsi(document);
      return;
    }

    boolean insideAtomicChange = ContainerUtil.exists(files, psiFile -> PsiToDocumentSynchronizer.isInsideAtomicChange(psiFile));
    boolean allPsiFileImpl = ContainerUtil.all(files, psiFile -> psiFile instanceof PsiFileImpl);
    boolean commitNecessary = !insideAtomicChange && allPsiFileImpl;

    // Consider that it's worth to perform complete re-parse instead of merge if the whole document text is replaced and
    // current document lines number is roughly above 5000. This makes sense in situations when external change is performed
    // for the huge file (that causes the whole document to be reloaded and 'merge' way takes a while to complete).
    if (event.isWholeTextReplaced() && document.getTextLength() > 100000) {
      document.putUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY, Boolean.TRUE);
    }

    if (commitNecessary) {
      scheduleOrPerformCommit(document, event);
    }
    else {
      publishCommit(document, insideAtomicChange ? "atomic PSI change" : "not PsiFileImpl");
    }

    // optimisation: avoid documents piling up during batch processing
    if (myUnitTestMode && isUncommited(document) && areTooManyDocumentsInTheQueue(myUncommittedDocuments)) {
      tryCommitDocumentsRightHereIfTooMany(document);
    }
  }

  private void scheduleOrPerformCommit(Document document, @NotNull DocumentEvent event) {
    assert document instanceof DocumentImpl : document;
    myUncommittedDocuments.add(document);
    if (LOG.isTraceEnabled()) {
      LOG.trace("documentChanged: " + event + " -> " + document + " became uncommitted");
    }
    if (Registry.is("ide.activity.tracking.enable.debug")) {
      myUncommittedDocumentTraces.put(document, new Throwable());
    }
    Application application = ApplicationManager.getApplication();
    boolean forceCommit = ExternalChangeActionUtil.isExternalChangeInProgress() &&
                          (SystemProperties.getBooleanProperty("idea.force.commit.on.external.change", false) ||
                           application.isHeadlessEnvironment() && !application.isUnitTestMode());
    if (forceCommit) {
      commitDocument(document);
    }
    else if (!document.isInBulkUpdate() && myPerformBackgroundCommit) {
      commitAsync(document, event, ModalityState.defaultModalityState());
    }
  }

  private void tryCommitDocumentsRightHereIfTooMany(Document document) {
    try {
      Logger.getInstance(getClass()).error(
        "Too many uncommitted documents (" + myUncommittedDocuments.size() + "):\n"
        + StringUtil.join(myUncommittedDocuments, "\n") + myProject);
      // must not commit during document save
      if (PomModelImpl.isAllowPsiModification()
          // it can happen that document(forUseInNonAWTThread=true) outside write action caused this
          && ApplicationManager.getApplication().isWriteAccessAllowed()) {
        // commit one document to avoid OOME
        for (Document uncommitted : myUncommittedDocuments) {
          if (uncommitted != document) {
            commitDocument(uncommitted);
            break;
          }
        }
      }
    }
    finally {
      //noinspection TestOnlyProblems
      clearUncommittedDocuments();
    }
  }

  @Override
  public void bulkUpdateStarting(@NotNull Document document) {
    document.putUserData(BlockSupport.DO_NOT_REPARSE_INCREMENTALLY, Boolean.TRUE);
  }

  @Override
  public void bulkUpdateFinished(@NotNull Document document) {
    commitAsync(document, "Bulk update finished", ModalityState.defaultModalityState());
  }

  private void commitAsync(@NotNull Document document,
                           @NotNull Object reason,
                           @NotNull ModalityState modality) {
    if (InternalPsiVersioning.isInForkedTimeline()) {
      // The commit task must capture the last committed text of the main timeline, so we start it after the forked timeline ends.
      // The forked timeline does not propagate into an unstructured child, and the child checks the timeline again.
      ApplicationManager.getApplication().invokeLater(() -> commitAsync(document, reason, modality), modality, myProject.getDisposed());
      return;
    }
    List<FileViewProvider> viewProviders = getCachedViewProviders(document);
    if (CodeInsightContextUtil.isEventSystemEnabled(viewProviders)) {
      ThreadingAssertions.assertEventDispatchThread();
      // make cached provider non-gcable temporarily (until commit end) to avoid surprising getCachedProvider()==null
      myDocumentCommitProcessor.commitAsynchronously(myProject, this, document, reason, modality);
    }
  }

  @ApiStatus.Internal
  public static boolean areTooManyDocumentsInTheQueue(@NotNull Collection<? extends Document> documents) {
    if (documents.size() > 100) return true;
    int totalSize = 0;
    for (Document document : documents) {
      totalSize += document.getTextLength();
      if (totalSize > FileSizeLimit.getDefaultContentLoadLimit()) {
        return true;
      }
    }
    return false;
  }

  @ApiStatus.Internal
  public class PriorityEventCollector implements PrioritizedDocumentListener {
    @Override
    public int getPriority() {
      return EditorDocumentPriorities.RANGE_MARKER;
    }

    @Override
    public void documentChanged(@NotNull DocumentEvent event) {
      myUncommittedState.appendEvent(event);
    }
  }

  private void commitChangeWithoutPsi(@NotNull Document document) {
    if (document instanceof DocumentImpl && ((DocumentImpl)document).isWriteThreadOnly()) {
      handleCommitWithoutPsi(document);
      return;
    }
    if (InternalPsiVersioning.isInForkedTimeline()) {
      return;
    }
    if (publishCommit(document, "no psi")) {
      myUncommittedDocuments.remove(document);
      myUncommittedDocumentTraces.remove(document);
      if (LOG.isTraceEnabled()) {
        LOG.trace("commitChangeWithoutPsi: " + document + " became committed");
      }
    }
  }

  @ApiStatus.Internal
  @Override
  public void handleCommitWithoutPsi(@NotNull Document document) {
    if (!publishCommit(document, "no view providers")) {
      return;
    }

    myUncommittedDocuments.remove(document);
    if (LOG.isTraceEnabled()) {
      LOG.trace("handleCommitWithoutPsi: " + document + " became committed");
    }

    myUncommittedDocumentTraces.remove(document);

    if (!myProject.isInitialized() || myProject.isDisposed() || myProject.isDefault()) {
      return;
    }

    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
    if (virtualFile != null) {
      FileManagerEx fileManager = getFileManager();
      List<FileViewProvider> viewProviders = fileManager.findCachedViewProviders(virtualFile);
      boolean isWriteAccess = ApplicationManager.getApplication().isWriteAccessAllowed();
      if (!viewProviders.isEmpty()) {
        // we can end up outside write action here if the document has forUseInNonAWTThread=true
        ApplicationManager.getApplication().runWriteAction(ExternalChangeActionUtil.externalChangeAction(() -> {
          List<FileViewProvider> effectiveViewProviders =
            isWriteAccess ? viewProviders
                          : fileManager.findCachedViewProviders(virtualFile); // new view providers could appear concurrently

          for (FileViewProvider viewProvider : effectiveViewProviders) {
            ((AbstractFileViewProvider)viewProvider).onContentReload();
          }
        }));
      }
      else if (FileIndexFacade.getInstance(myProject).isInContent(virtualFile)) {
        ApplicationManager.getApplication().runWriteAction(ExternalChangeActionUtil.externalChangeAction(() -> {
          fileManager.firePropertyChangedForUnloadedPsi();
        }));
      }
    }

    runAfterCommitActions(document);
  }

  /**
   * Ends the pending state of {@code document}, because the commit is now published, and moves the smart pointers of the
   * main timeline onto the new text.
   *
   * @param reason the way the document became committed, for {@link #getLastCommitReason}
   * @return whether the document had a pending state
   */
  private boolean publishCommit(@NotNull Document document, @NotNull @NonNls String reason) {
    if (InternalPsiVersioning.isInForkedTimeline()) {
      LOG.error("A forked timeline must not publish a commit: " + document);
      return false;
    }
    DocumentUncommittedStateManager.Baseline baseline = myUncommittedState.publishCommit(document);
    if (baseline == null) {
      return false;
    }
    document.putUserData(LAST_COMMIT_REASON, reason);
    List<DocumentEvent> events = baseline.getEventsSince();
    if (!events.isEmpty()) {
      SmartPointerManagerEx.getInstanceEx(myProject).updatePointers(document, baseline.getFrozen(), events);
    }
    return true;
  }

  /**
   * Returns the way the document last became committed in the main timeline, for diagnostics only.
   * Returns {@code null} when the document did not get a commit yet.
   */
  @ApiStatus.Internal
  public static @Nullable @NonNls String getLastCommitReason(@NotNull Document document) {
    return getTopLevelDocument(document).getUserData(LAST_COMMIT_REASON);
  }

  @ApiStatus.Internal
  @Override
  public int getUncommittedEventCount(@NotNull Document document) {
    return myUncommittedState.currentEventCount(document);
  }

  private boolean isRelevant(@NotNull VirtualFile virtualFile) {
    return !myProject.isDisposed() && !virtualFile.getFileType().isBinary();
  }

  public static boolean checkConsistency(@NotNull PsiFile psiFile, @NotNull Document document) {
    //todo hack
    if (psiFile.getVirtualFile() == null) return true;

    CharSequence editorText = document.getCharsSequence();
    int documentLength = document.getTextLength();
    if (psiFile.textMatches(editorText)) {
      LOG.assertTrue(psiFile.getTextLength() == documentLength);
      return true;
    }

    char[] fileText = psiFile.textToCharArray();
    @SuppressWarnings("NonConstantStringShouldBeStringBuffer")
    @NonNls String error = "File '" + psiFile.getName() + "' text mismatch after reparse. " +
                           "File length=" + fileText.length + "; Doc length=" + documentLength + "\n";
    int i = 0;
    for (; i < documentLength; i++) {
      if (i >= fileText.length) {
        error += "editorText.length > psiText.length i=" + i + "\n";
        break;
      }
      if (i >= editorText.length()) {
        error += "editorText.length > psiText.length i=" + i + "\n";
        break;
      }
      if (editorText.charAt(i) != fileText[i]) {
        error += "first unequal char i=" + i + "\n";
        break;
      }
    }
    //error += "*********************************************" + "\n";
    //if (i <= 500){
    //  error += "Equal part:" + editorText.subSequence(0, i) + "\n";
    //}
    //else{
    //  error += "Equal part start:\n" + editorText.subSequence(0, 200) + "\n";
    //  error += "................................................" + "\n";
    //  error += "................................................" + "\n";
    //  error += "................................................" + "\n";
    //  error += "Equal part end:\n" + editorText.subSequence(i - 200, i) + "\n";
    //}
    error += "*********************************************" + "\n";
    error += "Editor Text tail:(" + (documentLength - i) + ")\n";// + editorText.subSequence(i, Math.min(i + 300, documentLength)) + "\n";
    error += "*********************************************" + "\n";
    error += "Psi Text tail:(" + (fileText.length - i) + ")\n";
    error += "*********************************************" + "\n";

    if (document instanceof DocumentWindow) {
      error += "doc: '" + document.getText() + "'\n";
      error += "psi: '" + psiFile.getText() + "'\n";
      error += "ast: '" + psiFile.getNode().getText() + "'\n";
      error += psiFile.getLanguage() + "\n";
      PsiElement context = InjectedLanguageManager.getInstance(psiFile.getProject()).getInjectionHost(psiFile);
      if (context != null) {
        error += "context: " + context + "; text: '" + context.getText() + "'\n";
        error += "context file: " + context.getContainingFile() + "\n";
      }
      error += "document window ranges: " + Arrays.asList(((DocumentWindow)document).getHostRanges()) + "\n";
    }
    LOG.error(error);
    //document.replaceString(0, documentLength, psiFile.getText());
    return false;
  }

  @TestOnly
  @ApiStatus.Internal
  @Override
  public void clearUncommittedDocuments() {
    myUncommittedDocuments.clear();
    myUncommittedState.forgetEverything();
    myUncommittedDocumentTraces.clear();
    mySynchronizer.cleanupForNextTest();
  }

  @TestOnly
  @Override
  @ApiStatus.Internal
  public void disableBackgroundCommit(@NotNull Disposable parentDisposable) {
    assert myPerformBackgroundCommit;
    myPerformBackgroundCommit = false;
    Disposer.register(parentDisposable, () -> myPerformBackgroundCommit = true);
  }

  @Override
  public void dispose() { }

  @Override
  public @NotNull PsiToDocumentSynchronizer getSynchronizer() {
    return mySynchronizer;
  }

  @Override
  @ApiStatus.Internal
  public void reparseFileFromText(@NotNull PsiFileImpl file) {
    if (isCommitInProgress()) {
      throw new IllegalStateException("Re-entrant commit is not allowed");
    }

    FileElement node = file.calcTreeElement();
    CharSequence text = node.getChars();
    ourIsFullReparseInProgress.set(Boolean.TRUE);
    try {
      ProgressIndicator indicator = EmptyProgressIndicator.notNullize(ProgressIndicatorProvider.getGlobalProgressIndicator());
      DiffLog log = BlockSupportImpl.makeFullParse(file, node, text, indicator, text).log;
      log.doActualPsiChange(file);
      file.getViewProvider().contentsSynchronized();
    }
    finally {
      ourIsFullReparseInProgress.remove();
    }
  }

  @ApiStatus.Internal
  @Override
  public @NotNull @Unmodifiable List<BooleanRunnable> reparseChangedInjectedFragments(@NotNull Document hostDocument,
                                                                                      @NotNull PsiFile hostPsiFile,
                                                                                      @NotNull TextRange range,
                                                                                      @NotNull ProgressIndicator indicator,
                                                                                      @NotNull ASTNode oldRoot,
                                                                                      @NotNull ASTNode newRoot) {
    return Collections.emptyList();
  }

  @TestOnly
  @Override
  @ApiStatus.Internal
  public boolean isDefaultProject() {
    return myProject.isDefault();
  }

  @Override
  public @NonNls String someDocumentDebugInfo(@NotNull Document document) {
    @NotNull List<FileViewProvider> viewProviders = getCachedViewProviders(document);
    return "cachedProvider: " + viewProviders +
           "; isEventSystemEnabled: " + isEventSystemEnabled(document) +
           "; isCommitted:" + isCommitted(document) +
           "; myIsCommitInProgress:" + isCommitInProgress() +
           "; isInUncommittedSet:" + isInUncommittedSet(document);
  }

  /**
   * Try to find the project the {@code virtualFile} belongs to (from the directory structure the file located in) and make sure it's the same as {@link #myProject}
   */
  @ApiStatus.Internal
  @Override
  public void assertFileIsFromCorrectProject(@NotNull VirtualFile virtualFile) { }

  @TestOnly
  @ApiStatus.Internal
  public <T extends Throwable> void executeTestInProductionMode(@NotNull ThrowableRunnable<T> runnable) throws T {
    boolean old = myUnitTestMode;
    myUnitTestMode = false;
    try {
      runnable.run();
    }
    finally {
      myUnitTestMode = old;
    }
  }

  @ApiStatus.Experimental
  @Override
  public <T> T allowIsolatedCommits(@NotNull Document document, @NotNull Supplier<? extends T> action) {
    return myUncommittedState.allowIsolatedCommits(document, action);
  }
}
