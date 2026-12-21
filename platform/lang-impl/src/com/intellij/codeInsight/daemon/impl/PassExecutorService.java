// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.codeInsight.daemon.impl;

import com.intellij.codeHighlighting.EditorBoundHighlightingPass;
import com.intellij.codeHighlighting.HighlightingPass;
import com.intellij.codeHighlighting.TextEditorHighlightingPass;
import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar;
import com.intellij.codeInsight.multiverse.CodeInsightContext;
import com.intellij.codeWithMe.ClientId;
import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.concurrency.Job;
import com.intellij.concurrency.JobLauncher;
import com.intellij.concurrency.JobLauncherImpl;
import com.intellij.diagnostic.Activity;
import com.intellij.diagnostic.StartUpMeasurer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.application.ex.ApplicationUtil;
import com.intellij.openapi.application.impl.ApplicationImpl;
import com.intellij.openapi.diagnostic.ControlFlowExceptionKt;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.impl.DocumentMarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileEditor.ClientFileEditorManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.diagnostic.telemetry.helpers.TraceKt;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.util.Functions;
import com.intellij.util.ObjectUtils;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashingStrategy;
import com.intellij.util.ui.UIUtil;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@ApiStatus.Internal
public final class PassExecutorService implements Disposable {
  @VisibleForTesting
  public static final Logger LOG = Logger.getInstance(PassExecutorService.class);
  static final Key<Boolean> SKIPPED_EDITOR_BOUND_PASS = Key.create("daemon.skipped.editor.bound.pass");
  private static final boolean CHECK_CONSISTENCY = ApplicationManager.getApplication() != null && ApplicationManager.getApplication().isUnitTestMode();

  private final AtomicReference<@NotNull Map<ScheduledPass, Job>> mySubmittedPasses = new AtomicReference<>(ConcurrentCollectionFactory.createConcurrentIdentityMap());
  private final Project myProject;
  private final DaemonCodeAnalyzerImpl myDaemonCodeAnalyzer;
  private volatile boolean isDisposed;
  private static final ThreadLocal<AtomicInteger> PASS_RUNNING = ThreadLocal.withInitial(() -> new AtomicInteger());

  PassExecutorService(@NotNull Project project, @NotNull DaemonCodeAnalyzerImpl daemonCodeAnalyzer) {
    myProject = project;
    myDaemonCodeAnalyzer = daemonCodeAnalyzer;
  }

  private int getNextAvailablePassId() {
    return ((TextEditorHighlightingPassRegistrarImpl)TextEditorHighlightingPassRegistrar.getInstance(myProject)).getNextAvailableId();
  }

  @Override
  public void dispose() {
    // some workers could, although idle, still retain some thread references for some time causing leak hunter to frown
    // call it from BGT to avoid "calling daemon from EDT" assertion
    Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
      ForkJoinPool.commonPool().awaitQuiescence(1, TimeUnit.SECONDS);
      cancelAll(true, "PassExecutorService.dispose");
    });
    try {
      future.get();
    }
    catch (InterruptedException | ExecutionException e) {
      throw new RuntimeException(e);
    }
    isDisposed = true;
  }

  void cancelAll(boolean waitForTermination, @NotNull String reason) {
    if (waitForTermination) {
      // must not wait in EDT because waitFor() might inadvertently steal some work from FJP and try to run it and fail with "must not execute in EDT"
      ThreadingAssertions.assertBackgroundThread();
    }
    // there's a bug in CHM which leads to very slow .clear() after many puts (see e.g. IJPL-163472 Freeze in DaemonListeners$MyApplicationListener.writeActionFinished). So we toss the old CHM and replace with the new
    Map<ScheduledPass, Job> submittedPasses = mySubmittedPasses.getAndSet(ConcurrentCollectionFactory.createConcurrentIdentityMap());
    try {
      for (Map.Entry<? extends ScheduledPass, ? extends Job> entry : submittedPasses.entrySet()) {
        Job job = entry.getValue();
        ScheduledPass pass = entry.getKey();
        pass.myUpdateProgress.cancel(reason);
        job.cancel();
      }
      if (waitForTermination) {
        while (!waitFor(50, submittedPasses)) {
          int i = 0;
        }
      }
    }
    catch (CancellationException ignored) {
    }
    catch (Error | RuntimeException e) {
      throw e;
    }
    catch (Throwable throwable) {
      LOG.error(throwable);
    }
  }

  // Do not acquire the read lock while the pass graph uses the registrar monitor.
  @RequiresBackgroundThread
  @RequiresReadLockAbsence
  void submitPasses(@NotNull CodeInsightContext context,
                    @NotNull PsiFile psiFile,
                    @NotNull FileEditor fileEditor,
                    HighlightingPass @NotNull [] passes,
                    @NotNull DaemonProgressIndicator updateProgress) {
    ThreadingAssertions.assertBackgroundThread();
    ThreadingAssertions.assertNoReadAccess();
    if (isDisposed()) {
      myDaemonCodeAnalyzer.stopAndRestartMyProcess(updateProgress, null, "PES is disposed");
      return;
    }

    List<TextEditorHighlightingPass> documentBoundPasses = new ArrayList<>();
    List<EditorBoundHighlightingPass> editorBoundPasses = new ArrayList<>();
    Int2ObjectMap<TextEditorHighlightingPass> id2Pass = new Int2ObjectOpenHashMap<>(30);

    List<ScheduledPass> freePasses = new ArrayList<>(); // passes free to start, with no "after" dependencies
    AtomicInteger threadsToStartCountdown = new AtomicInteger(0);

    List<ScheduledPass> dependentPasses = new ArrayList<>();
    // passId -> created pass
    Int2ObjectMap<ScheduledPass> toBeSubmitted = new Int2ObjectOpenHashMap<>();
    synchronized (TextEditorHighlightingPassRegistrar.getInstance(myProject)) {
      for (HighlightingPass pass : passes) {
        if (pass instanceof EditorBoundHighlightingPass editorPass) {
          // have to make ids unique for this document
          assignUniqueId(editorPass, id2Pass);
          editorBoundPasses.add(editorPass);
        }
        else if (pass instanceof TextEditorHighlightingPass tePass) {
          assignUniqueId(tePass, id2Pass);
          documentBoundPasses.add(tePass);
        }
        else {
          // generic HighlightingPass, run all of them concurrently
          freePasses.add(new ScheduledPass(this, fileEditor, pass, updateProgress, threadsToStartCountdown, null));
        }
      }

      sortById(documentBoundPasses);
      List<TextEditorHighlightingPass> textPasses = ContainerUtil.concat(documentBoundPasses, editorBoundPasses);
      ScheduledPass intentionsPass = null;
      if (fileEditor instanceof TextEditor text && ContainerUtil.exists(textPasses, pass -> pass.isRunIntentionPassAfter())) {
        ShowIntentionsPass ip = new ShowIntentionsPass(psiFile, text.getEditor(), false);
        ip.setContext(context);
        assignUniqueId(ip, id2Pass);
        intentionsPass = new ScheduledPass(this, text, ip, updateProgress, threadsToStartCountdown, null);
      }
      for (TextEditorHighlightingPass pass : textPasses) {
        createScheduledPass(fileEditor, pass, toBeSubmitted, id2Pass, freePasses, dependentPasses, updateProgress, threadsToStartCountdown, intentionsPass);
      }
    }

    if (CHECK_CONSISTENCY && !ApplicationManagerEx.isInStressTest()) {
      assertConsistency(freePasses, toBeSubmitted, threadsToStartCountdown);
    }

    if (LOG.isDebugEnabled()) {
      log(updateProgress, null, "submitPasses: "+fileEditor + " ----- starting " + threadsToStartCountdown.get() + " passes. Free:"+freePasses+"; editorBound:"+editorBoundPasses+"; documentBound:"+documentBoundPasses);
    }

    for (ScheduledPass dependentPass : dependentPasses) {
      mySubmittedPasses.get().put(dependentPass, Job.nullJob());
    }
    for (ScheduledPass freePass : freePasses) {
      freePass.myUpdateProgress.checkCanceled();
      submit(freePass);
    }
  }

  private void assignUniqueId(@NotNull TextEditorHighlightingPass pass, @NotNull Int2ObjectMap<TextEditorHighlightingPass> id2Pass) {
    int oldId = pass.getId();
    int id;
    if (oldId == -1 || oldId == 0) {
      id = getNextAvailablePassId();
      pass.setId(id);
    }
    else {
      id = oldId;
    }
    TextEditorHighlightingPass prevPass = id2Pass.put(id, pass);
    if (prevPass != null) {
      LOG.error("Duplicate pass id found: "+id+". Both passes returned the same getId(): "+prevPass+" ("+prevPass.getClass() +") and "+pass+" ("+pass.getClass()+"). oldId="+oldId);
    }
  }

  private static void assertConsistency(@NotNull List<ScheduledPass> freePasses,
                                        @NotNull Int2ObjectMap<ScheduledPass> toBeSubmitted,
                                        @NotNull AtomicInteger threadsToStartCountdown) {
    assert threadsToStartCountdown.get() == toBeSubmitted.size();
    Map<ScheduledPass, Pair<ScheduledPass, Integer>> id2Visits = CollectionFactory.createCustomHashingStrategyMap(new HashingStrategy<>() {
      @Override
      public int hashCode(@Nullable PassExecutorService.ScheduledPass sp) {
        if (sp == null) {
          return 0;
        }
        return ((TextEditorHighlightingPass)sp.myPass).getId() * 31 + sp.myFileEditor.hashCode();
      }

      @Override
      public boolean equals(@Nullable PassExecutorService.ScheduledPass sp1, @Nullable PassExecutorService.ScheduledPass sp2) {
        if (sp1 == null || sp2 == null) {
          return sp1 == sp2;
        }
        int id1 = ((TextEditorHighlightingPass)sp1.myPass).getId();
        int id2 = ((TextEditorHighlightingPass)sp2.myPass).getId();
        return id1 == id2 && sp1.myFileEditor == sp2.myFileEditor;
      }
    });
    for (ScheduledPass freePass : freePasses) {
      HighlightingPass pass = freePass.myPass;
      if (pass instanceof TextEditorHighlightingPass) {
        id2Visits.put(freePass, Pair.create(freePass, 0));
        checkConsistency(freePass, id2Visits);
      }
    }
    for (Map.Entry<ScheduledPass, Pair<ScheduledPass, Integer>> entry : id2Visits.entrySet()) {
      int count = entry.getValue().second;
      assert count == 0 : entry.getKey();
    }
    assert id2Visits.size() == threadsToStartCountdown.get() : "Expected "+threadsToStartCountdown+" but got "+id2Visits.size()+": "+id2Visits;
  }

  private static void checkConsistency(@NotNull ScheduledPass pass, @NotNull Map<ScheduledPass, Pair<ScheduledPass, Integer>> id2Visits) {
    for (ScheduledPass successor : ContainerUtil.concat(pass.mySuccessorsOnCompletion, pass.mySuccessorsOnSubmit)) {
      Pair<ScheduledPass, Integer> pair = id2Visits.get(successor);
      if (pair == null) {
        pair = Pair.create(successor, successor.myRunningPredecessorsCount.get());
        id2Visits.put(successor, pair);
      }
      int newPred = pair.second - 1;
      id2Visits.put(successor, Pair.create(successor, newPred));
      assert newPred >= 0;
      if (newPred == 0) {
        checkConsistency(successor, id2Visits);
      }
    }
  }

  private @NotNull ScheduledPass createScheduledPass(@NotNull FileEditor fileEditor,
                                                     @NotNull TextEditorHighlightingPass pass,
                                                     @NotNull Int2ObjectMap<ScheduledPass> toBeSubmitted,
                                                     @NotNull Int2ObjectMap<TextEditorHighlightingPass> id2Pass,
                                                     @NotNull List<? super ScheduledPass> freePasses,
                                                     @NotNull List<? super ScheduledPass> dependentPasses,
                                                     @NotNull DaemonProgressIndicator updateProgress,
                                                     @NotNull AtomicInteger threadsToStartCountdown,
                                                     @Nullable ScheduledPass intentionsPass) {
    ProgressManager.checkCanceled();
    int passId = pass.getId();
    ScheduledPass scheduledPass = toBeSubmitted.get(passId);
    if (scheduledPass != null) {
      return scheduledPass;
    }
    scheduledPass = new ScheduledPass(this, fileEditor, pass, updateProgress, threadsToStartCountdown,
                                      pass.isRunIntentionPassAfter() ? intentionsPass : null);
    threadsToStartCountdown.incrementAndGet();
    toBeSubmitted.put(passId, scheduledPass);
    for (int predecessorId : pass.getCompletionPredecessorIds()) {
      TextEditorHighlightingPass predecessor = id2Pass.get(predecessorId);
      if (predecessor != null) {
        createScheduledPass(fileEditor, predecessor, toBeSubmitted, id2Pass, freePasses, dependentPasses,
                            updateProgress, threadsToStartCountdown, intentionsPass).addSuccessorOnCompletion(scheduledPass);
      }
    }
    for (int predecessorId : pass.getStartingPredecessorIds()) {
      TextEditorHighlightingPass predecessor = id2Pass.get(predecessorId);
      if (predecessor != null) {
        createScheduledPass(fileEditor, predecessor, toBeSubmitted, id2Pass, freePasses, dependentPasses,
                            updateProgress, threadsToStartCountdown, intentionsPass).addSuccessorOnSubmit(scheduledPass);
      }
    }
    if (scheduledPass.myRunningPredecessorsCount.get() == 0) {
      freePasses.add(scheduledPass);
    }
    else {
      dependentPasses.add(scheduledPass);
    }

    return scheduledPass;
  }

  private void submit(@NotNull ScheduledPass pass) {
    if (!pass.myUpdateProgress.isCanceled()) {
      assert !Thread.holdsLock(TextEditorHighlightingPassRegistrar.getInstance(myProject));
      Job job = ((JobLauncherImpl)JobLauncher.getInstance()).submitToJobThread(pass, future -> {
        try {
          if (!future.isCancelled()) { // for canceled task .get() generates CancellationException which is expensive
            future.get();
          }
        }
        catch (CancellationException | InterruptedException ignored) {
        }
        catch (ExecutionException e) {
          Throwable cause = e.getCause();
          if (!ControlFlowExceptionKt.isControlFlowException(cause)) {
            LOG.error(cause);
          }
        }
      });
      mySubmittedPasses.get().put(pass, job);
    }
  }

  private record ScheduledPass(@NotNull PassExecutorService myExecutor,
                               @NotNull FileEditor myFileEditor,
                               @NotNull HighlightingPass myPass,
                               @NotNull DaemonProgressIndicator myUpdateProgress,
                               @NotNull AtomicInteger myThreadsToStartCountdown,
                               @Nullable ScheduledPass myShowIntentionsPass,
                               @NotNull AtomicInteger myRunningPredecessorsCount,
                               @NotNull List<ScheduledPass> mySuccessorsOnCompletion,
                               @NotNull List<ScheduledPass> mySuccessorsOnSubmit,
                               @NotNull Context myOpenTelemetryContext) implements Runnable {
    private ScheduledPass(@NotNull PassExecutorService executor,
                          @NotNull FileEditor fileEditor,
                          @NotNull HighlightingPass pass,
                          @NotNull DaemonProgressIndicator progressIndicator,
                          @NotNull AtomicInteger threadsToStartCountdown,
                          @Nullable ScheduledPass showIntentionsPass) {
      this(executor, fileEditor, pass, progressIndicator, threadsToStartCountdown, showIntentionsPass,
           new AtomicInteger(), new ArrayList<>(), new ArrayList<>(), Context.current());
    }

    @Override
    public void run() {
      ((ApplicationImpl)ApplicationManager.getApplication()).executeByImpatientReader(() -> {
        PASS_RUNNING.get().incrementAndGet();
        try {
          ((FileTypeManagerImpl)FileTypeManager.getInstance()).cacheFileTypesInside(() -> doRun());
        }
        catch (ApplicationUtil.CannotRunReadActionException e) {
          myUpdateProgress.cancel(e, "CannotRunReadActionException");
        }
        catch (RuntimeException | Error e) {
          myUpdateProgress.cancel(e, "exception thrown");
          throw e;
        }
        finally {
          PASS_RUNNING.get().decrementAndGet();
        }
      });
    }

    @RequiresBackgroundThread
    private void doRun() {
      ThreadingAssertions.assertBackgroundThread();

      if (myUpdateProgress.isCanceled()) {
        return;
      }

      log(myUpdateProgress, myPass, "Started.");

      for (ScheduledPass successor : mySuccessorsOnSubmit) {
        int predecessorsToRun = successor.myRunningPredecessorsCount.decrementAndGet();
        if (predecessorsToRun == 0) {
          myExecutor.submit(successor);
        }
      }

      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        boolean success = ApplicationManagerEx.getApplicationEx().tryRunReadAction(() -> {
          try {
            Project project = myExecutor.myProject;
            if (!DumbService.getInstance(project).isUsableInCurrentContext(myPass)) {
              return;
            }

            if (!myUpdateProgress.isCanceled() && !project.isDisposed()) {
              String fileName = myFileEditor.getFile().getName();
              String passClassName = myPass.getClass().getSimpleName();
              try (Scope _ = myOpenTelemetryContext.makeCurrent()) {
                TraceKt.use(HighlightingPassTracer.HIGHLIGHTING_PASS_TRACER.spanBuilder(passClassName), span -> {
                  Activity startupActivity = StartUpMeasurer.startActivity(passClassName);
                  boolean cancelled = false;
                  try (AccessToken ignored = ClientId.withClientId(ClientFileEditorManager.getClientId(myFileEditor))) {
                    myPass.collectInformation(myUpdateProgress);
                  }
                  catch (IndexNotReadyException e) {
                    cancelled = true;
                  }
                  catch (CancellationException e) {
                    cancelled = true;
                    throw e;
                  }
                  finally {
                    startupActivity.end();
                    span.setAttribute(HighlightingPassTracer.FILE_ATTR_SPAN_KEY, fileName);
                    span.setAttribute(HighlightingPassTracer.CANCELLED_ATTR_SPAN_KEY, Boolean.toString(cancelled));
                  }
                  return null;
                });
              }
            }
          }
          catch (CancellationException e) {
            log(myUpdateProgress, myPass, "Canceled ");
            if (!myUpdateProgress.isCanceled()) {
              //in case some smart asses throw PCE just for fun
              myExecutor.myDaemonCodeAnalyzer.stopAndRestartMyProcess(myUpdateProgress, ObjectUtils.notNull(e.getCause(), e),
                                                                      "PCE was thrown by pass");
              if (LOG.isDebugEnabled()) {
                LOG.debug("PCE was thrown by " + myPass.getClass(), new RuntimeException(e));
              }
            }
          }
          catch (RuntimeException | Error e) {
            myUpdateProgress.cancel(e, "Error occurred");
            LOG.error(e);
            throw e;
          }
        });

        if (!success) {
          myUpdateProgress.cancel("tryReadAction() returned false");
        }
      }, myUpdateProgress);

      log(myUpdateProgress, myPass, "Finished. ");

      if (!myUpdateProgress.isCanceled()) {
        myExecutor.applyInformationToEditorsLater(myFileEditor, myPass, myUpdateProgress, myThreadsToStartCountdown, this::onApplied);
      }
    }

    @RequiresEdt
    private void submitScheduledPass() {
      if (myPass instanceof ShowIntentionsPass pass && pass.trySchedule()) {
        myThreadsToStartCountdown.incrementAndGet();
        myExecutor.submit(this);
      }
    }

    @RequiresEdt
    private void onApplied() {
      if (myPass instanceof ShowIntentionsPass pass && pass.finishAndCheckForRerun()) {
        submitScheduledPass();
      }
      else if (myShowIntentionsPass != null) {
        myShowIntentionsPass.submitScheduledPass();
      }
      for (ScheduledPass successor : mySuccessorsOnCompletion) {
        if (successor.myRunningPredecessorsCount.decrementAndGet() == 0) {
          myExecutor.submit(successor);
        }
      }
    }

    @Override
    public @NonNls @NotNull String toString() {
      return "SP: " + myPass;
    }

    private void addSuccessorOnCompletion(@NotNull ScheduledPass successor) {
      mySuccessorsOnCompletion.add(successor);
      successor.myRunningPredecessorsCount.incrementAndGet();
    }

    private void addSuccessorOnSubmit(@NotNull ScheduledPass successor) {
      mySuccessorsOnSubmit.add(successor);
      successor.myRunningPredecessorsCount.incrementAndGet();
    }
  }

  @RequiresBackgroundThread
  private void applyInformationToEditorsLater(@NotNull FileEditor fileEditor,
                                              @NotNull HighlightingPass pass,
                                              @NotNull DaemonProgressIndicator updateProgress,
                                              @NotNull AtomicInteger threadsToStartCountdown,
                                              @NotNull Runnable callbackOnApplied) {
    ThreadingAssertions.assertBackgroundThread();
    try {
      ApplicationManager.getApplication().invokeLater(() -> {
        if (pass.getExpiredCondition().test(null)) {
          log(updateProgress, pass, " is canceled because it is expired");
          return;
        }
        if (isDisposed() || !fileEditor.isValid()) {
          updateProgress.cancel("isDisposed()="+isDisposed()+"; fileEditor.isValid()="+fileEditor.isValid());
        }
        if (updateProgress.isCanceled()) {
          log(updateProgress, pass, " is canceled during apply, sorry");
          return;
        }
        try (AccessToken ignored = ClientId.withClientId(ClientFileEditorManager.getClientId(fileEditor))) {
          var shouldApply = pass instanceof ProgressableTextEditorHighlightingPass progressable
                            ? progressable.isOwnedBy(updateProgress)
                            : UIUtil.isShowing(fileEditor.getComponent());
          if (shouldApply) {
            pass.applyInformationToEditor();
            repaintErrorStripeAndIcon(fileEditor);
            if (pass instanceof TextEditorHighlightingPass text) {
              text.markUpToDateIfStillValid(updateProgress);
            }
            log(updateProgress, pass, " Applied");
          }
          else if (pass instanceof EditorBoundHighlightingPass) {
            updateProgress.putUserData(SKIPPED_EDITOR_BOUND_PASS, true);
          }
        }
        catch (ProcessCanceledException e) {
          log(updateProgress, pass, "Error " + e);
          throw e;
        }
        catch (RuntimeException e) {
          VirtualFile virtualFile = fileEditor.getFile();
          FileType fileType = virtualFile == null ? null : virtualFile.getFileType();
          String message;

          log(updateProgress, pass, (message = "Exception while applying information to " + fileEditor + "(" + fileType + ")") + e);
          throw new RuntimeException(message, e);
        }
        callbackOnApplied.run();
        if (threadsToStartCountdown.decrementAndGet() == 0) {
          HighlightingSessionImpl.waitForAllSessionsHighlightInfosApplied(updateProgress);
          if (LOG.isTraceEnabled()) {
            VirtualFile virtualFile = fileEditor.getFile();
            Document document = FileDocumentManager.getInstance().getDocument(virtualFile);
            RangeHighlighter[] highlighters = document == null ? RangeHighlighter.EMPTY_ARRAY : DocumentMarkupModel.forDocument(document, myProject, true).getAllHighlighters();
            List<RangeHighlighter> sorted = ContainerUtil.filter(ContainerUtil.sorted(Arrays.asList(highlighters), Segment.BY_START_OFFSET_THEN_END_OFFSET), h->h.isValid());
            log(updateProgress, pass, "result markup=" + StringUtil.join(sorted, h -> h.toString(), "\n   "));
          }
          log(updateProgress, pass, "Stopping. ");
          updateProgress.stop();
          clearStaleEntries();
        }
        else {
          log(updateProgress, pass, "Finished but there are passes in the queue: " + threadsToStartCountdown.get());
        }
      }, updateProgress.getModalityState());
    }
    catch (ProcessCanceledException ignored) {
      // pass.getExpiredCondition() computation could throw PCE
    }
  }

  private void clearStaleEntries() {
    mySubmittedPasses.get().keySet().removeIf(pass -> pass.myUpdateProgress.isCanceled());
  }

  private void repaintErrorStripeAndIcon(@NotNull FileEditor fileEditor) {
    if (fileEditor instanceof TextEditor textEditor) {
      Editor editor = textEditor.getEditor();
      DaemonCodeAnalyzerImpl.repaintErrorStripeAndIcon(editor, myProject,
                                                       PsiDocumentManager.getInstance(myProject).getCachedPsiFile(editor.getDocument()));
    }
  }

  private boolean isDisposed() {
    return isDisposed || myProject.isDisposed();
  }

  @NotNull
  @Unmodifiable
  List<HighlightingPass> getAllSubmittedPasses() {
    return ContainerUtil.mapNotNull(mySubmittedPasses.get().keySet(),
                                    scheduledPass -> scheduledPass.myUpdateProgress.isCanceled() ? null : scheduledPass.myPass);
  }

  private static void sortById(@NotNull List<? extends TextEditorHighlightingPass> result) {
    ContainerUtil.quickSort(result, Comparator.comparingInt(pass -> pass.getId()));
  }

  static void log(@Nullable ProgressIndicator progressIndicator, @Nullable HighlightingPass pass, @NonNls Object @NotNull ... info) {
    if (LOG.isDebugEnabled()) {
      Document document = pass instanceof TextEditorHighlightingPass text ? text.getDocument() : null;
      CharSequence docText = document == null ? "" : ": '" + StringUtil.first(document.getCharsSequence(), 10, true)+ "'";
      String message = "[" + Thread.currentThread().getName() + "] "
                       + (pass == null ? "" : pass + " ")
                       + StringUtil.join(info, Functions.TO_STRING(), "")
                       + "; progress=" + progressIndicator
                       + docText;
      LOG.debug(message);
    }
  }

  // return true if terminated
  @RequiresBackgroundThread
  boolean waitFor(long millis) {
    return waitFor(millis, mySubmittedPasses.get());
  }
  @RequiresBackgroundThread
  private static boolean waitFor(long millis, @NotNull Map<? extends ScheduledPass, ? extends Job> map) {
    long deadline = System.currentTimeMillis() + millis;
    try {
      for (Job job : map.values()) {
        if (!job.waitForCompletion((int)(System.currentTimeMillis() - deadline))) {
          return false;
        }
      }
      return true;
    }
    catch (InterruptedException e) {
      return true;
    }
  }

  @ApiStatus.Internal
  static boolean assertHighlightingPassNotRunning() {
    return PASS_RUNNING.get().get() == 0;
  }
}
