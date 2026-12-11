// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl;

import com.intellij.codeHighlighting.BackgroundEditorHighlighter;
import com.intellij.codeHighlighting.HighlightingPass;
import com.intellij.codeHighlighting.Pass;
import com.intellij.codeHighlighting.TextEditorHighlightingPass;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzerSettings;
import com.intellij.codeInsight.daemon.ReferenceImporter;
import com.intellij.codeInsight.hint.HintManager;
import com.intellij.codeInsight.intention.impl.FileLevelIntentionComponent;
import com.intellij.codeInsight.intention.impl.IntentionHintComponent;
import com.intellij.codeInsight.multiverse.CodeInsightContext;
import com.intellij.codeInsight.multiverse.CodeInsightContextHighlightingUtil;
import com.intellij.codeInsight.multiverse.CodeInsightContextUtil;
import com.intellij.codeInsight.multiverse.CodeInsightContexts;
import com.intellij.codeInsight.multiverse.EditorContextManager;
import com.intellij.codeInsight.quickfix.LazyQuickFixUpdater;
import com.intellij.codeInspection.ex.GlobalInspectionContextBase;
import com.intellij.codeWithMe.ClientId;
import com.intellij.concurrency.JobLauncher;
import com.intellij.concurrency.JobLauncherImpl;
import com.intellij.concurrency.ThreadContext;
import com.intellij.ide.PowerSaveMode;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.notebook.editor.BackedVirtualFile;
import com.intellij.notebook.editor.BackedVirtualFileProvider;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.impl.DocumentMarkupModel;
import com.intellij.openapi.editor.impl.EditorMarkupModelImpl;
import com.intellij.openapi.editor.markup.MarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileEditor.ClientFileEditorManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorWithTextEditors;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.DumbServiceImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.ProperTextRange;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider;
import com.intellij.packageDependencies.DependencyValidationManager;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiEditorUtil;
import com.intellij.psi.util.PsiUtilBase;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.Processor;
import com.intellij.util.Processors;
import com.intellij.util.SmartList;
import com.intellij.util.concurrency.EdtExecutorService;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.storage.HeavyProcessLatch;
import io.opentelemetry.context.Context;
import kotlinx.coroutines.CoroutineScope;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.SwingUtilities;
import java.awt.Window;
import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static com.intellij.codeInsight.daemon.impl.FileLevelComponentUtil.doAddFileLevelInfoComponent;
import static com.intellij.codeInsight.daemon.impl.FileLevelComponentUtil.doRemoveFileLevelInfoComponent;

@State(name = "DaemonCodeAnalyzer", storages = @Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE))
@ApiStatus.Internal
public final class DaemonCodeAnalyzerImpl extends DaemonCodeAnalyzerEx
  implements PersistentStateComponent<Element>, Disposable, DaemonCodeAnalysisStatus, Runnable {

  static final Logger LOG = Logger.getInstance(DaemonCodeAnalyzerImpl.class);

  private static final Key<List<HighlightInfo>> FILE_LEVEL_HIGHLIGHTS = Key.create("FILE_LEVEL_HIGHLIGHTS");
  private static final @NotNull Key<Boolean> COMPLETE_ESSENTIAL_HIGHLIGHTING_KEY = Key.create("COMPLETE_ESSENTIAL_HIGHLIGHTING");
  @NotNull private final Project myProject;
  private final DaemonCodeAnalyzerSettings mySettings;
  final DaemonListeners myListeners;
  private PsiDocumentManager psiDocumentManager;
  private FileEditorManager fileEditorManager;
  private final Map<FileEditor, DaemonProgressIndicator> myUpdateProgress = new HashMap<>(); // guarded by `this` lock
  private final Map<MainDocumentPassKey, ProgressableTextEditorHighlightingPass> myActiveDocumentPasses = new HashMap<>();

  private final UpdateRunnable myUpdateRunnable = new UpdateRunnable(this);
  private volatile @NotNull Future<?> myUpdateRunnableFuture = CompletableFuture.completedFuture(null);
  private volatile boolean myUpdateByTimerEnabled = true; // guarded by this
  private final Collection<VirtualFile> myDisabledHintsFiles = new HashSet<>();
  private final Collection<VirtualFile> myDisabledHighlightingFiles = new HashSet<>();

  private final FileStatusMap myFileStatusMap;

  volatile boolean myDisposed;     // the only possible transition: false -> true

  private static final @NonNls String DISABLE_HINTS_TAG = "disable_hints";
  private static final @NonNls String FILE_TAG = "file";
  private static final @NonNls String URL_ATT = "url";
  final PassExecutorService myPassExecutorService;
  /**
   * Timestamp of {@link #myUpdateRunnable} which it's necessary to start (in System.nanoTime() sense)
   * May be later than the actual ScheduledFuture sitting in the {@link EdtExecutorService} queue.
   * When it happens that the future has started sooner than this stamp, it will re-schedule itself for later.
   */
  private long myScheduledUpdateTimestamp; // guarded by this
  /**
   * The only possible transition: false -> true.
   * The first pass of the project runs without the autoreparse delay, because it has nothing to debounce.
   * A pass that finished for an open file enables the delay. A stop that canceled a running pass of an open file enables it too,
   * because otherwise a held key reruns the unfinished pass on every key repeat.
   * A pass of an embedded editor never enables the delay. See {@link #isPassOfOpenFile}.
   */
  private volatile boolean myAutoReparseDelayEnabled;
  private volatile boolean completeEssentialHighlightingRequested;
  private final AtomicInteger daemonCancelEventCount = new AtomicInteger();
  private final DaemonListener myDaemonListenerPublisher;

  private final DaemonCodeAnalyzerRepaintIconHelper repaintIconHelper;
  volatile CompletableFuture<Void> renewInBackgroundAndRestart = CompletableFuture.completedFuture(null); // accessed in EDT only

  public DaemonCodeAnalyzerImpl(@NotNull Project project, @NotNull CoroutineScope coroutineScope) {
    // DependencyValidationManagerImpl adds scope listener, so we need to force service creation
    DependencyValidationManager.getInstance(project);

    myProject = project;
    mySettings = DaemonCodeAnalyzerSettings.getInstance();

    myFileStatusMap = new FileStatusMap(project);
    myPassExecutorService = new PassExecutorService(project);
    boolean constructed = false;
    try {
      Disposer.register(this, myPassExecutorService);
      Disposer.register(this, myFileStatusMap);
      //noinspection TestOnlyProblems
      DaemonProgressIndicator.setDebug(LOG.isDebugEnabled());

      myFileStatusMap.markAllFilesDirty("DaemonCodeAnalyzer init");
      Disposer.register(this, () -> {
        assert !myDisposed : "Double dispose";
        myUpdateRunnable.clearFieldsOnDispose();

        stopProcess(false, "Dispose "+project);

        myDisposed = true;
      });
      myDaemonListenerPublisher = project.getMessageBus().syncPublisher(DAEMON_EVENT_TOPIC);
      myListeners = new DaemonListeners(project, this, coroutineScope);
      repaintIconHelper = new DaemonCodeAnalyzerRepaintIconHelper(coroutineScope);
      constructed = true;
    }
    finally {
      if (!constructed) {
        // the container gets no instance from a failed constructor, so only this call disposes the children registered above
        Disposer.dispose(this);
      }
    }
  }

  private @NotNull FileEditorManager getFileEditorManager() {
    FileEditorManager result = fileEditorManager;
    if (result == null) {
      result = FileEditorManager.getInstance(myProject);
      fileEditorManager = result;
    }
    return result;
  }

  private @NotNull PsiDocumentManager getPsiDocumentManager() {
    PsiDocumentManager result = psiDocumentManager;
    if (result == null) {
      result = PsiDocumentManager.getInstance(myProject);
      psiDocumentManager = result;
    }
    return result;
  }

  @Override
  public void dispose() {
    clearReferences();
  }

  synchronized void clearReferences() {
    processIndicators(indicator -> {indicator.cancel("DCA.clearReferences"); return true;});
    // avoid leak of highlight session via user data
    myUpdateProgress.clear();
    myUpdateRunnableFuture.cancel(true);
    updateRequests.set(0);
  }

  private boolean processIndicators(@NotNull Processor<? super DaemonProgressIndicator> action) {
    for (DaemonProgressIndicator indicator : new ArrayList<>(myUpdateProgress.values())) {
      if (!action.process(indicator)) {
        return false;
      }
    }
    return true;
  }

  synchronized void clearProgressIndicator() {
    processIndicators(indicator -> {HighlightingSessionImpl.clearAllHighlightingSessions(indicator); return true;});
  }

  @TestOnly
  @RequiresReadLock
  public static @NotNull List<HighlightInfo> getHighlights(@NotNull Document document,
                                                           @Nullable HighlightSeverity minSeverity,
                                                           @NotNull Project project) {
    List<HighlightInfo> infos = new ArrayList<>();
    processHighlights(document, project, minSeverity, 0, document.getTextLength(),
                      Processors.cancelableCollectProcessor(infos));
    return infos;
  }

  @TestOnly
  public @NotNull List<HighlightInfo> getFileLevelHighlights(@NotNull Project project, @NotNull PsiFile psiFile) {
    assert ApplicationManager.getApplication().isUnitTestMode();
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    assertFileFromMyProject(project, psiFile);
    VirtualFile vFile = psiFile.getViewProvider().getVirtualFile();
    List<HighlightInfo> list = new ArrayList<>();
    for (FileEditor fileEditor : getFileEditorManager().getAllEditorList(vFile)) {
      list.addAll(getFileLevelHighlights(fileEditor));
    }
    return list;
  }

  void assertFileFromMyProject(@NotNull Project project, @NotNull PsiFile psiFile) {
    if (project != myProject) {
      throw new IllegalStateException("my project is " + myProject + " but I was called with " + project);
    }
    if (psiFile.getProject() != myProject) {
      throw new IllegalStateException("my project is " + myProject + " but I was called with file " + psiFile + " from " + psiFile.getProject());
    }
  }

  @Override
  public void cleanFileLevelHighlights(int group, @NotNull PsiFile psiFile) {
    ThreadingAssertions.assertEventDispatchThread();
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile vFile = BackedVirtualFile.getOriginFileIfBacked(psiFile.getViewProvider().getVirtualFile());
    for (FileEditor fileEditor : getFileEditorManager().getAllEditorList(vFile)) {
      cleanFileLevelHighlights(fileEditor, group);
    }
  }

  @RequiresReadLock
  @Override
  public boolean hasFileLevelHighlights(int group, @NotNull PsiFile psiFile) {
    ThreadingAssertions.assertReadAccess();
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile vFile = BackedVirtualFile.getOriginFileIfBacked(psiFile.getViewProvider().getVirtualFile());
    for (FileEditor fileEditor : getFileEditorManager().getAllEditorList(vFile)) {
      for (HighlightInfo info : getFileLevelHighlights(fileEditor)) {
        if (info.getGroup() == group || group == ANY_GROUP) {
          return true;
        }
      }
    }
    return false;
  }

  void cleanAllFileLevelHighlights() {
    ThreadingAssertions.assertEventDispatchThread();
    for (FileEditor fileEditor : getFileEditorManager().getAllEditors()) {
      cleanFileLevelHighlights(fileEditor, ANY_GROUP);
    }
  }

  private void cleanFileLevelHighlights(@NotNull FileEditor fileEditor, int group) {
    ThreadingAssertions.assertEventDispatchThread();
    List<HighlightInfo> infos = getFileLevelHighlights(fileEditor);
    if (infos.isEmpty()) {
      return;
    }

    List<HighlightInfo> infosToRemove = new ArrayList<>(infos.size());
    for (HighlightInfo info : infos) {
      if (info.getGroup() == group || group == ANY_GROUP) {
        disposeFileLevelInfo(fileEditor, info);
        infosToRemove.add(info);
      }
    }
    infos.removeAll(infosToRemove);
    if (LOG.isDebugEnabled()) {
      LOG.debug("cleanFileLevelHighlights group:" +group+ "; infosToRemove:" + infosToRemove);
    }
  }

  @Override
  @ApiStatus.Internal
  public void removeFileLevelHighlight(@NotNull PsiFile psiFile, @NotNull HighlightInfo info) {
    ThreadingAssertions.assertEventDispatchThread();
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile vFile = BackedVirtualFile.getOriginFileIfBacked(psiFile.getViewProvider().getVirtualFile());
    for (FileEditor fileEditor : getFileEditorManager().getAllEditorList(vFile)) {
      List<HighlightInfo> infos = getFileLevelHighlights(fileEditor);
      if (infos.isEmpty()) {
        continue;
      }
      infos.removeIf(fileLevelInfo -> {
        if (info != fileLevelInfo) {
          return false;
        }
        disposeFileLevelInfo(fileEditor, fileLevelInfo);
        return true;
      });
      if (LOG.isDebugEnabled()) {
        LOG.debug("removeFileLevelHighlight [" + info + "]: fileLevelInfos:" + infos);
      }
    }
  }

  private void disposeFileLevelInfo(@NotNull FileEditor fileEditor, @NotNull HighlightInfo info) {
    ThreadingAssertions.assertEventDispatchThread();
    doRemoveFileLevelInfoComponent(info, fileEditor, getFileEditorManager());
    disposeFileLevelHighlighter(info, null);
  }

  private void disposeFileLevelHighlighter(@NotNull HighlightInfo info, @Nullable RangeHighlighter toReuse) {
    synchronized (HighlightInfoUpdater.getInstance(myProject)) {
      RangeHighlighterEx highlighter = info.getHighlighter();
      if (highlighter != null && highlighter != toReuse && HighlightInfo.fromRangeHighlighter(highlighter) == info) {
        highlighter.dispose();
      }
    }
  }

  @Override
  public void addFileLevelHighlight(int group,
                                    @NotNull HighlightInfo info,
                                    @NotNull PsiFile psiFile,
                                    @Nullable RangeHighlighter toReuse,
                                    @Nullable CodeInsightContext context) {
    ThreadingAssertions.assertEventDispatchThread();
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile vFile = BackedVirtualFile.getOriginFileIfBacked(psiFile.getViewProvider().getVirtualFile());
    for (FileEditor fileEditor : getFileEditorManager().getAllEditorList(vFile)) {
      if (fileEditor instanceof TextEditor textEditor) {
        List<HighlightInfo> fileLevelInfos = getOrCreateFileLevelHighlights(fileEditor);
        if (!ContainerUtil.exists(fileLevelInfos, existing -> existing.equalsByActualOffset(info))) {
          Document document = textEditor.getEditor().getDocument();
          MarkupModelEx markupModel = (MarkupModelEx)DocumentMarkupModel.forDocument(document, myProject, true);
          // todo do we need to create a new highlighter if toReuse is not-null?
          ((HighlightInfoUpdaterImpl)HighlightInfoUpdater.getInstance(myProject)).createOrReuseFakeFileLevelHighlighter(group, info, (RangeHighlighterEx)toReuse, markupModel, myProject, context);
          fileLevelInfos.add(info);
          addFileLevelInfoComponentToEditor(info, psiFile, textEditor);
          if (LOG.isDebugEnabled()) {
            LOG.debug("addFileLevelHighlight [" + info + "]: fileLevelInfos:" + fileLevelInfos);
          }
        }
      }
    }
  }

  /** replace one file-level info with the other, possibly reusing the fake highlighter */
  @Override
  public void replaceFileLevelHighlight(@NotNull HighlightInfo oldInfo,
                                        @NotNull HighlightInfo newInfo,
                                        @NotNull PsiFile psiFile,
                                        @Nullable RangeHighlighter toReuse,
                                        @Nullable CodeInsightContext context) {
    ThreadingAssertions.assertEventDispatchThread();
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile vFile = BackedVirtualFile.getOriginFileIfBacked(psiFile.getViewProvider().getVirtualFile());
    for (FileEditor fileEditor : getFileEditorManager().getAllEditorList(vFile)) {
      if (fileEditor instanceof TextEditor textEditor) {
        List<HighlightInfo> fileLevelInfos = getOrCreateFileLevelHighlights(fileEditor);
        // do not dispose of highlighter if it needs to be reused
        fileLevelInfos.removeIf(oldFileLevelInfo -> {
          if (!oldInfo.attributesEqual(oldFileLevelInfo)) {
            return false;
          }
          doRemoveFileLevelInfoComponent(oldFileLevelInfo, fileEditor, getFileEditorManager());
          disposeFileLevelHighlighter(oldFileLevelInfo, toReuse);
          return true;
        });
        Document document = textEditor.getEditor().getDocument();
        MarkupModelEx markupModel = (MarkupModelEx)DocumentMarkupModel.forDocument(document, myProject, true);
        if (toReuse == null) {
          ((HighlightInfoUpdaterImpl)HighlightInfoUpdater.getInstance(myProject)).createOrReuseFakeFileLevelHighlighter(newInfo.getGroup(), newInfo, null, markupModel, myProject, context);
        }
        fileLevelInfos.add(newInfo);
        addFileLevelInfoComponentToEditor(newInfo, psiFile, textEditor);
        if (LOG.isDebugEnabled()) {
          LOG.debug("replaceFileLevelHighlight [" + newInfo + "]: fileLevelInfos:" + fileLevelInfos);
        }
      }
    }
  }

  private void addFileLevelInfoComponentToEditor(@NotNull HighlightInfo info,
                                                 @NotNull PsiFile psiFile,
                                                 @NotNull TextEditor textEditor) {
    Editor editor = textEditor.getEditor();
    boolean isHighlighterAvailableInEditor =
      !(editor instanceof EditorEx) || ((EditorEx)editor).getFilteredDocumentMarkupModel().containsHighlighter(info.getHighlighter());

    FileLevelIntentionComponent component = doAddFileLevelInfoComponent(info, psiFile, textEditor, getFileEditorManager());
    component.setVisible(isHighlighterAvailableInEditor);
  }

  private static @NotNull List<HighlightInfo> getOrCreateFileLevelHighlights(@NotNull FileEditor fileEditor) {
    List<HighlightInfo> fileLevelInfos = fileEditor.getUserData(FILE_LEVEL_HIGHLIGHTS);
    if (fileLevelInfos == null) {
      fileLevelInfos = ContainerUtil.createConcurrentList(); // must be able to iterate in hasFileLevelHighlights() and concurrently modify in addFileLevelHighlight()
      fileEditor.putUserData(FILE_LEVEL_HIGHLIGHTS, fileLevelInfos);
    }
    return fileLevelInfos;
  }

  @Override
  public boolean cutOperationJustHappened() {
    return myListeners.cutOperationJustHappened;
  }

  @Override
  public boolean isEscapeJustPressed() {
    return myListeners.isEscapeJustPressed();
  }

  @Override
  protected void progressIsAdvanced(@NotNull HighlightingSession session, Editor editor, double progress) {
    assertFileFromMyProject(session.getProject(),session.getPsiFile());
    if (editor != null) {
      repaintIconHelper.repaintTrafficIcon(session.getPsiFile(), editor, progress);
    }
  }

  static void repaintErrorStripeAndIcon(@NotNull Editor editor, @NotNull Project project, @Nullable PsiFile psiFile) {
    MarkupModel markup = editor.getMarkupModel();
    if (markup instanceof EditorMarkupModelImpl editorMarkup) {
      editorMarkup.repaintTrafficLightIcon();
      ErrorStripeUpdateManager.getInstance(project).launchRepaintErrorStripePanel(editor, psiFile);
    }
  }

  @Override
  @RequiresBackgroundThread
  public @NotNull List<HighlightInfo> runMainPasses(@NotNull PsiFile psiFile, @NotNull Document document, @NotNull ProgressIndicator progress) throws CancellationException {
    ThreadingAssertions.assertBackgroundThread();
    assertFileFromMyProject(psiFile.getProject(), psiFile);

    GlobalInspectionContextBase.assertUnderDaemonProgress();
    // clear status maps to run passes from scratch so that refCountHolder won't conflict and try to restart itself on partially filled maps
    myFileStatusMap.markAllFilesDirty("prepare to run main passes");
    stopProcess(false, "disable background daemon");
    myPassExecutorService.cancelAll(true, "DaemonCodeAnalyzerImpl.runMainPasses");

    List<HighlightInfo> result;
    try {
      result = new ArrayList<>();
      VirtualFile virtualFile = psiFile.getVirtualFile();
      if (virtualFile != null && !virtualFile.getFileType().isBinary()) {
        List<TextEditorHighlightingPass> passes = DumbService.getInstance(myProject).runReadActionInSmartMode(() -> {
          List<TextEditorHighlightingPass> mainPasses = TextEditorHighlightingPassRegistrarEx.getInstanceEx(myProject)
            .instantiateMainPasses(psiFile, document, HighlightInfoProcessor.getEmpty());

          JobLauncher.getInstance()
            .invokeConcurrentlyUnderContextProgress(mainPasses, pass -> {
              pass.doCollectInformation(progress);
              return true;
            });

          return mainPasses;
        });

        try {
          for (TextEditorHighlightingPass pass : passes) {
            result.addAll(pass.getInfos());
          }
        }
        catch (ProcessCanceledException e) {
          if (LOG.isDebugEnabled()) {
            LOG.debug("Canceled: " + progress);
          }
          throw e;
        }
      }
    }
    finally {
      stopProcess(true, "re-enable background daemon after main passes run");
    }

    return result;
  }

  @Override
  public void settingsChanged() {
    restart("DCAI.settingsChanged");
  }

  @Override
  public synchronized void setUpdateByTimerEnabled(boolean value) {
    myUpdateByTimerEnabled = value;
    if (LOG.isTraceEnabled()) {
      LOG.debug("setUpdateByTimerEnabled(" + value + ")", new Error());
    }
    stopProcess(value, "Update by timer change");
  }

  private final AtomicInteger myDisableCount = new AtomicInteger();

  @Override
  public void disableUpdateByTimer(@NotNull Disposable parentDisposable) {
    setUpdateByTimerEnabled(false);
    myDisableCount.incrementAndGet();
    ThreadingAssertions.assertEventDispatchThread();

    Disposer.register(parentDisposable, () -> {
      if (myDisableCount.decrementAndGet() == 0) {
        setUpdateByTimerEnabled(true);
      }
    });
  }

  @ApiStatus.Internal
  public boolean isUpdateByTimerEnabled() {
    return myUpdateByTimerEnabled && myDisableCount.get() == 0;
  }

  @Override
  public void setImportHintsEnabled(@NotNull PsiFile psiFile, boolean value) {
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile vFile = psiFile.getVirtualFile();
    if (value) {
      myDisabledHintsFiles.remove(vFile);
      stopProcess(true, "Import hints change");
    }
    else {
      myDisabledHintsFiles.add(vFile);
      HintManager.getInstance().hideAllHints();
    }
  }

  @Override
  public void resetImportHintsEnabledForProject() {
    myDisabledHintsFiles.clear();
  }

  @Override
  public void setHighlightingEnabled(@NotNull PsiFile psiFile, boolean value) {
    assertFileFromMyProject(psiFile.getProject(), psiFile);

    VirtualFile virtualFile = PsiUtilCore.getVirtualFile(psiFile);
    if (value) {
      myDisabledHighlightingFiles.remove(virtualFile);
    }
    else {
      myDisabledHighlightingFiles.add(virtualFile);
    }
  }

  @Override
  public boolean isHighlightingAvailable(@NotNull PsiFile psiFile) {
    if (!psiFile.isPhysical()) {
      return false;
    }
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    VirtualFile virtualFile = psiFile.getOriginalFile().getVirtualFile();
    if (virtualFile != null && myDisabledHighlightingFiles.contains(virtualFile)) {
      return false;
    }

    if (psiFile instanceof PsiCompiledElement) {
      return false;
    }
    FileType fileType = psiFile.getFileType();

    // To enable T.O.D.O. highlighting
    return !fileType.isBinary();
  }

  @Override
  public boolean isImportHintsEnabled(@NotNull PsiFile psiFile) {
    return isAutohintsAvailable(psiFile) && !myDisabledHintsFiles.contains(psiFile.getVirtualFile());
  }

  @Override
  public boolean isAutohintsAvailable(@NotNull PsiFile psiFile) {
    return isHighlightingAvailable(psiFile)
           && !(psiFile instanceof PsiCompiledElement)
           && !AutoHintsSuppressor.Companion.areAutoHintsSuppressedFor(psiFile);
  }

  @NotNull
  private static List<HighlightInfo> getFileLevelHighlights(@NotNull FileEditor textEditor) {
    List<HighlightInfo> highlights = textEditor.getUserData(FILE_LEVEL_HIGHLIGHTS);
    return highlights == null ? Collections.emptyList() : highlights;
  }

  @Override
  public void restart(@NotNull @NonNls Object reason) {
    myFileStatusMap.markAllFilesDirty(reason);
    stopProcess(true, reason.toString());
  }

  @Override
  public void restart(@NotNull PsiFile psiFile, @NotNull Object reason) {
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    Document document = psiFile.getViewProvider().getDocument();
    if (document != null) {
      String r = "Psi file restart: " + psiFile.getName() + ": " + reason;
      myFileStatusMap.markWholeFileScopeDirty(document, r);
      stopProcess(true, r);
    }
  }

  public @NotNull List<ProgressableTextEditorHighlightingPass> getPassesToShowProgressFor(@NotNull Document document) {
    List<HighlightingPass> allPasses = myPassExecutorService.getAllSubmittedPasses();
    List<ProgressableTextEditorHighlightingPass> list = new ArrayList<>(allPasses.size());
    for (HighlightingPass allPass : allPasses) {
      ProgressableTextEditorHighlightingPass pass = allPass instanceof ProgressableTextEditorHighlightingPass pPass ? pPass : null;
      if (pass != null && pass.getDocument() == document) {
        list.add(pass);
      }
    }
    list.sort(Comparator.comparingInt(p -> p.getId()));
    return list;
  }

  /**
   * Used in tests, don't remove VisibleForTesting
   */
  @Override
  @ApiStatus.Internal
  @VisibleForTesting
  @RequiresReadLock
  public boolean isAllAnalysisFinished(@NotNull PsiFile psiFile) {
    if (myDisposed) {
      return false;
    }
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    Document document = psiFile.getViewProvider().getDocument();
    return document != null &&
           PsiDocumentManager.getInstance(myProject).isCommitted(document) &&
           document.getModificationStamp() == psiFile.getViewProvider().getModificationStamp() &&
           myFileStatusMap.allDirtyScopesAreNullFor(document, CodeInsightContextUtil.getCachedCodeInsightContext(psiFile));
  }

  @ApiStatus.Internal
  @VisibleForTesting
  @RequiresEdt
  public boolean isAllAnalysisFinished() {
    ThreadingAssertions.assertEventDispatchThread();
    if (myDisposed) {
      return false;
    }
    if (!isUpdateRunnableDone()) {
      return false;
    }
    if (PsiDocumentManager.getInstance(myProject).hasUncommitedDocuments()) {
      return false;
    }
    return ContainerUtil.all(getSelectedEditors(), fileEditor -> isAnalysisFinishedFor(fileEditor));
  }

  private synchronized boolean isUpdateRunnableDone() {
    return myUpdateRunnableFuture.isDone();
  }

  /**
   * @return true if nothing is left to highlight in {@code fileEditor}, in the context this editor is shown in
   */
  private boolean isAnalysisFinishedFor(@NotNull FileEditor fileEditor) {
    Editor editor = fileEditor instanceof TextEditor textEditor ? textEditor.getEditor() : null;
    Document document = getCachedDocument(editor, getVirtualFile(fileEditor));
    if (document == null) {
      return true;
    }
    // a non-text editor has no editor context, so the daemon highlights it in any context, as in queuePassesCreation
    CodeInsightContext context = editor == null
                                 ? CodeInsightContexts.anyContext()
                                 : EditorContextManager.getCachedEditorContext(editor, myProject);
    return context != null && myFileStatusMap.allDirtyScopesAreNullFor(document, context);
  }

  /**
   * @return the document the daemon would highlight: the one shown in {@code editor}, or, for a non-text editor, the already loaded
   * document of {@code virtualFile} (never loading it from disk, since that must not happen in EDT)
   */
  private static @Nullable Document getCachedDocument(@Nullable Editor editor, @Nullable VirtualFile virtualFile) {
    if (editor != null) {
      return editor.getDocument();
    }
    return virtualFile == null ? null : FileDocumentManager.getInstance().getCachedDocument(virtualFile);
  }

  @Override
  public boolean isErrorAnalyzingFinished(@NotNull PsiFile psiFile) {
    if (myDisposed) {
      return false;
    }
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    CodeInsightContext context = CodeInsightContextUtil.getCodeInsightContext(psiFile);
    Document document = psiFile.getViewProvider().getDocument();
    return document != null &&
           document.getModificationStamp() == psiFile.getViewProvider().getModificationStamp() &&
           myFileStatusMap.getFileDirtyScope(document, context, psiFile, Pass.UPDATE_ALL) == null;
  }

  @Override
  public @NotNull FileStatusMap getFileStatusMap() {
    return myFileStatusMap;
  }

  @Override
  public synchronized boolean isRunning() {
    return !processIndicators(indicator -> indicator.isCanceled());
  }

  @Override
  @RequiresEdt
  public boolean isRunningOrPending() {
    ThreadingAssertions.assertEventDispatchThread();
    return isRunning() || !myUpdateRunnableFuture.isDone() || GeneralHighlightingPass.isRestartPending();
  }

  synchronized void stopProcess(boolean toRestart, @NotNull @NonNls String reason) {
    if (cancelAllUpdateProgresses(toRestart, reason)) {
      myAutoReparseDelayEnabled = true;
    }
    boolean restart = toRestart && !myDisposed;
    if (LOG.isDebugEnabled()) {
      Map<FileEditor, DaemonProgressIndicator> progresses = Map.copyOf(myUpdateProgress);
      LOG.debug("Stopping process: toRestart:"+toRestart+(myDisposed? "; disposed" : "")+"; reason: '"+ reason +"'"+(progresses.isEmpty()?"":"; progresses:"+progresses), new Throwable());
    }
    if (restart) {
      scheduleIfNotRunning();
    }
    else {
      myUpdateRunnableFuture.cancel(false);
    }
  }

  /**
   * Stops the daemon after a change of the active editors.
   * In the IDE startup, the editor that gains focus is the first editor itself, while its first pass still runs.
   * The stop keeps the passes iff the first pass runs with the zero autoreparse delay and every running pass belongs to an editor that stays active.
   * A cancel of the unfinished first pass would enable the autoreparse delay and postpone the first highlighting (IJPL-258446).
   */
  synchronized void stopProcessOnActiveEditorsChange(@NotNull List<? extends Editor> activeEditors) {
    boolean keepUnfinishedFirstPass = !myAutoReparseDelayEnabled && !myDisposed && !myUpdateProgress.isEmpty() &&
      ContainerUtil.and(myUpdateProgress.keySet(), fileEditor -> fileEditor instanceof TextEditor textEditor && activeEditors.contains(textEditor.getEditor()));
    if (!keepUnfinishedFirstPass) {
      stopProcess(true, "Active editor change");
      return;
    }
    if (LOG.isDebugEnabled()) {
      LOG.debug("stopProcessOnActiveEditorsChange: keeping the unfinished first pass of the still-active editors");
    }
    scheduleIfNotRunning();
  }

  synchronized void stopAndRestartMyProcess(@NotNull DaemonProgressIndicator indicator,
                                            @Nullable Throwable cause,
                                            @NotNull @NonNls String reason) {
    cancelIndicator(indicator, true, cause, reason);
    if (LOG.isDebugEnabled()) {
      LOG.debug("Stopping my process: "+indicator+". reason: '", reason, "'; myDisposed:", myDisposed);
    }
    if (!myDisposed) {
      scheduleIfNotRunning();
    }
  }

  private final AtomicLong updateRequests = new AtomicLong(); // LSB: number of queued requests to run update; MSB: number of executed updates
  // number of queued requests (calls to scheduleIfNotRunning)
  private static long queuedRequests(long u) {
    return u & 0x0000_0000_ffff_ffffL;
  }
  // number of executed requests (runUpdate() executions)
  private static long executedRequests(long u) {
    return (u >> 32) & 0x0000_0000_ffff_ffffL;
  }
  // return true if queued requests became greater than executed requests, and we need to schedule another update
  private boolean incrementQueuedRequests() {
    long u = updateRequests.getAndUpdate(l -> (executedRequests(l) << 32) | ((queuedRequests(l) + 1) & 0x0000_0000_ffff_ffffL));
    return queuedRequests(u) == executedRequests(u);
  }
  // increase executed requests by delta and return new delta between written queued requests and executed requests (always >= 0)
  private long incrementExecutedRequests(long delta) {
    assert delta >= 0 : delta;
    long u = updateRequests.updateAndGet(l -> (((executedRequests(l) + delta) & 0x0000_0000_ffff_ffffL) << 32)  | queuedRequests(l));
    long newDelta = queuedRequests(u) - executedRequests(u);
    assert newDelta >= 0: Long.toHexString(u);
    return newDelta;
  }

  // number of queued requests not yet executed
  private long getDelta() {
    long u = updateRequests.get();
    long diff = (queuedRequests(u) - executedRequests(u) + 0x1_0000_0000L/*Assume not more than one wraparound*/) & 0x0000_0000_ffff_ffffL;
    //noinspection ConstantValue
    assert diff >= 0 : diff + ":" + Long.toHexString(u);
    return diff;
  }

  /**
   * reset {@link #myScheduledUpdateTimestamp} always, but re-schedule {@link #myUpdateRunnable} only rarely because of thread scheduling overhead
   */
  private synchronized void scheduleIfNotRunning() {
    long delayMs = myAutoReparseDelayEnabled ? mySettings.getEffectiveAutoReparseDelay() : 0;
    long previousTimestamp = myScheduledUpdateTimestamp;
    myScheduledUpdateTimestamp = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs);
    // optimization: this check is to avoid too many re-schedules in case of thousands of event spikes
    boolean isDone = myUpdateRunnableFuture.isDone();
    if (LOG.isDebugEnabled()) {
      LOG.debug("Rescheduling highlighting: isDone: ", isDone+"; delta="+Long.toHexString(getDelta())+"; delayMs="+delayMs);
    }
    if (incrementQueuedRequests() || isDone || myScheduledUpdateTimestamp - previousTimestamp < 0) {
      scheduleUpdateRunnable();
    }
  }

  private synchronized void scheduleUpdateRunnable() {
    Future<?> oldFuture = myUpdateRunnableFuture;
    Application application = ApplicationManager.getApplication();
    if (application == null || application.isDisposed()) {
      return;
    }
    if (oldFuture.isDone()) {
      // schedule `manifest` into a separate call to avoid breaking the current stack with an exception from the previous execution
      ApplicationManager.getApplication().invokeLater(() -> ConcurrencyUtil.manifestExceptionsIn(oldFuture));
    }
    else {
      oldFuture.cancel(false); // do not have too many requests sit in the EdtExecutorService queue
    }
    if (myListeners == null) {
      run();
    }
    else {
      myListeners.runAfterUpdateFileStatusQueue(this);
    }
  }

  /**
  * do not use: it's technical private override,
   * to make the runnable we pass to `myListeners.runAfterUpdateFileStatusQueue(this);` (in {@link #scheduleUpdateRunnable}) stable,
   * to allow for its canceling via {@link com.intellij.util.Alarm#cancelRequest},
   * see {@link PsiChangeHandler#runAfterUpdateFileStatusQueue}
  */
  @ApiStatus.Internal
  @Override
  public synchronized void run() {
    long delayNanos = myScheduledUpdateTimestamp - System.nanoTime();
    if (LOG.isTraceEnabled()) {
      LOG.trace("scheduleUpdateRunnable(" + TimeUnit.NANOSECONDS.toMillis(delayNanos) + "ms); oldFuture=" + myUpdateRunnableFuture + "; isDone=" + myUpdateRunnableFuture.isDone());
    }
    myUpdateRunnableFuture = EdtExecutorService.getScheduledExecutorInstance().schedule(myUpdateRunnable, delayNanos, TimeUnit.NANOSECONDS);
  }

  // return true if at least one running progress of an open file was canceled, see isPassOfOpenFile
  synchronized boolean cancelAllUpdateProgresses(boolean toRestart, @NotNull @NonNls String reason) {
    if (myDisposed || myProject.isDefault() || myProject.isDisposed() || myProject.getMessageBus().isDisposed()) {
      return false;
    }
    boolean canceled = false;
    for (var entry : new ArrayList<>(myUpdateProgress.entrySet())) {
      boolean wasCancelledNow = cancelIndicator(entry.getValue(), toRestart, null, reason);
      if (!canceled && wasCancelledNow && isPassOfOpenFile(entry.getKey())) {
        canceled = true;
      }
    }
    myUpdateProgress.clear();
    myPassExecutorService.cancelAll(false, reason);
    daemonCancelEventCount.incrementAndGet();
    return canceled;
  }

  // return true if the indicator was running and is canceled now
  private static boolean cancelIndicator(@NotNull DaemonProgressIndicator indicator,
                                         boolean toRestart,
                                         @Nullable Throwable cause,
                                         @NonNls @NotNull String reason) {
    if (indicator.isCanceled()) {
      return false;
    }
    PassExecutorService.log(indicator, null, "Cancel (reason: '", reason, "'), restart:", toRestart);
    if (cause == null) {
      indicator.cancel(reason);
    }
    else {
      indicator.cancel(cause, reason);
    }
    return true;
  }

  private synchronized void removeIndicatorFromMap(@NotNull FileEditor fileEditor, @NotNull DaemonProgressIndicator indicator) {
    myUpdateProgress.remove(fileEditor, indicator);
    synchronized (myActiveDocumentPasses) {
      myActiveDocumentPasses.values().removeIf(pass -> pass.isOwnedBy(indicator));
    }
  }

  /**
   * Do not perform any meaningful work inside the processor because iteration is performed under MarkupModel lock
   */
  static boolean processHighlightsNearOffset(@NotNull Document document,
                                             @NotNull Project project,
                                             @NotNull HighlightSeverity minSeverity,
                                             int offset,
                                             boolean includeFixRange,
                                             @NotNull Processor<? super HighlightInfo> processor) {
    return processHighlights(document, project, null, 0, document.getTextLength(), info -> {
      if (!info.containsOffset(offset, includeFixRange)) {
        return true;
      }

      int compare = info.getSeverity().compareTo(minSeverity);
      return compare < 0 || processor.process(info);
    });
  }

  public @Nullable HighlightInfo findHighlightByOffset(@NotNull Document document,
                                                       int offset,
                                                       boolean includeFixRange,
                                                       @NotNull CodeInsightContext context) {
    return findHighlightByOffset(document, offset, includeFixRange, HighlightSeverity.INFORMATION, context);
  }

  @Nullable
  HighlightInfo findHighlightByOffset(@NotNull Document document,
                                      int offset,
                                      boolean includeFixRange,
                                      @NotNull HighlightSeverity minSeverity,
                                      @NotNull CodeInsightContext context) {
    return findHighlightsByOffset(document, offset, includeFixRange, true, minSeverity, true, context);
  }


  /*
  *  todo IJPL-339 deprecate findHighlightByOffset when multiverse gets more mature
  *  @deprecated This method is deprecated because it does not support contexts.
  *             Use {@link #findHighlightByOffset(Document, int, boolean, CodeInsightContext)} instead.
  */

  /**
   * Collects HighlightInfo intersecting with a certain offset.
   */
  public @Nullable HighlightInfo findHighlightByOffset(@NotNull Document document,
                                                       int offset,
                                                       boolean includeFixRange) {
    return findHighlightByOffset(document, offset, includeFixRange, HighlightSeverity.INFORMATION, CodeInsightContexts.anyContext());
  }

  /**
   * Collects HighlightInfos intersecting with a certain offset.
   * If there are several HighlightInfos, they're combined into HighlightInfoComposite and returned as a single object.
   * Several options are available to adjust the collecting strategy
   *
   * @param document document in which the collecting is performed
   * @param offset offset which the info should intersect with to be collected
   * @param includeFixRange states whether the range of a fix associated with the info should be taken into account during the range checking
   * @param highestPriorityOnly states whether to include all infos or only the ones with the highest HighlightSeverity
   * @param minSeverity the minimum HighlightSeverity starting from which infos are considered
   */
  public @Nullable HighlightInfo findHighlightsByOffset(@NotNull Document document,
                                                        int offset,
                                                        boolean includeFixRange,
                                                        boolean highestPriorityOnly,
                                                        @NotNull HighlightSeverity minSeverity) {
    return findHighlightsByOffset(document, offset, includeFixRange, highestPriorityOnly, minSeverity, true,
                                  CodeInsightContexts.anyContext());
  }

  @ApiStatus.Internal
  public @Nullable HighlightInfo findHighlightsByOffset(@NotNull Document document,
                                                        int offset,
                                                        boolean includeFixRange,
                                                        boolean highestPriorityOnly,
                                                        @NotNull HighlightSeverity minSeverity,
                                                        boolean includeFileLevel,
                                                        @NotNull CodeInsightContext context) {
    HighlightByOffsetProcessor processor = new HighlightByOffsetProcessor(highestPriorityOnly, includeFileLevel, context, myProject);
    processHighlightsNearOffset(document, myProject, minSeverity, offset, includeFixRange, processor);
    return processor.getResult();
  }

  @ApiStatus.Internal
  @ApiStatus.Experimental
  @RequiresBackgroundThread
  public static void waitForLazyQuickFixesUnderCaret(@NotNull Project project, @NotNull Editor editor) {
    ThreadingAssertions.assertBackgroundThread();
    ThreadingAssertions.assertNoOwnReadAccess();
    Document document = editor.getDocument();
    List<HighlightInfo> relevantInfos = ReadAction.computeBlocking(() -> collectLazyQuickFixInfosUnderCaret(project, editor));
    for (HighlightInfo info : relevantInfos) {
      LazyQuickFixUpdater.getInstance(project).waitQuickFixesSynchronously(info, project, document);
    }
  }

  /**
   * Returns the highlights with lazy quick fixes at the caret offset or on the caret line,
   * for which {@link LazyQuickFixUpdater#waitQuickFixesSynchronously} must be called before the quick fixes are shown.
   */
  @ApiStatus.Internal
  @RequiresReadLock
  public static @NotNull List<HighlightInfo> collectLazyQuickFixInfosUnderCaret(@NotNull Project project, @NotNull Editor editor) {
    List<HighlightInfo> relevantInfos = new ArrayList<>();
    Document document = editor.getDocument();
    PsiUtilBase.assertEditorAndProjectConsistent(project, editor);
    CaretModel caretModel = editor.getCaretModel();
    int offset = caretModel.getOffset();
    int logicalLine = caretModel.getLogicalPosition().line;
    processHighlights(document, project, null, 0, document.getTextLength(), info -> {
      if (!info.hasLazyQuickFixes()) {
        return true;
      }
      if (info.containsOffset(offset, true)) {
        relevantInfos.add(info);
        return true;
      }
      // since we don't know fix ranges of potentially not-yet-added quick fixes, consider all HighlightInfos at the same line
      boolean atTheSameLine = editor.offsetToLogicalPosition(info.getActualStartOffset()).line <= logicalLine && logicalLine <= editor.offsetToLogicalPosition(info.getActualEndOffset()).line;
      if (atTheSameLine) {
        relevantInfos.add(info);
      }
      return true;
    });
    return relevantInfos;
  }

  @ApiStatus.Internal
  public static boolean assertHighlightingPassNotRunning() {
    return PassExecutorService.assertHighlightingPassNotRunning();
  }

  static final class HighlightByOffsetProcessor implements Processor<HighlightInfo> {
    private final List<HighlightInfo> foundInfoList = new SmartList<>();
    private final boolean highestPriorityOnly;
    private final boolean myIncludeFileLevel;
    private final @NotNull CodeInsightContext highlightingContext;
    @NotNull private final Project myProject;

    HighlightByOffsetProcessor(boolean highestPriorityOnly, boolean includeFileLevel, @NotNull CodeInsightContext context, @NotNull Project project) {
      this.highestPriorityOnly = highestPriorityOnly;
      myIncludeFileLevel = includeFileLevel;
      highlightingContext = context;
      myProject = project;
    }

    @Override
    public boolean process(@NotNull HighlightInfo info) {
      if (info.getSeverity() == HighlightInfoType.ELEMENT_UNDER_CARET_SEVERITY
          || info.type == HighlightInfoType.TODO
          || !myIncludeFileLevel && info.isFileLevelAnnotation()
      ) {
        return true;
      }

      if (!foundInfoList.isEmpty() && highestPriorityOnly) {
        HighlightInfo foundInfo = foundInfoList.getFirst();
        int compare = foundInfo.getSeverity().compareTo(info.getSeverity());
        if (compare < 0) {
          foundInfoList.clear();
        }
        else if (compare > 0) {
          return true;
        }
      }
      RangeHighlighterEx highlighter = info.getHighlighter();
      if (highlighter == null || CodeInsightContextHighlightingUtil.acceptRangeHighlighter(highlightingContext, highlighter)) {
        foundInfoList.add(info);
      }
      return true;
    }

    @Nullable
    HighlightInfo getResult() {
      if (foundInfoList.isEmpty()) {
        return null;
      }
      if (foundInfoList.size() == 1) {
        return foundInfoList.getFirst();
      }
      foundInfoList.sort(Comparator.comparing(HighlightInfo::getSeverity).reversed());
      return HighlightInfo.createComposite(foundInfoList, myProject);
    }
  }

  @VisibleForTesting
  public @Nullable IntentionHintComponent getLastIntentionHint() {
    return ((IntentionsUIImpl)IntentionsUI.getInstance(myProject)).getLastIntentionHint();
  }

  @Override
  public boolean hasVisibleLightBulbOrPopup() {
    IntentionHintComponent hint = getLastIntentionHint();
    return hint != null && hint.hasVisibleLightBulbOrPopup();
  }

  @Override
  public @NotNull Element getState() {
    Element state = new Element("state");
    if (myDisabledHintsFiles.isEmpty()) {
      return state;
    }

    List<String> array = new ArrayList<>(myDisabledHintsFiles.size());
    for (VirtualFile file : myDisabledHintsFiles) {
      if (file.isValid()) {
        array.add(file.getUrl());
      }
    }

    if (!array.isEmpty()) {
      Collections.sort(array);

      Element disableHintsElement = new Element(DISABLE_HINTS_TAG);
      state.addContent(disableHintsElement);
      for (String url : array) {
        disableHintsElement.addContent(new Element(FILE_TAG).setAttribute(URL_ATT, url));
      }
    }
    return state;
  }

  @Override
  public void loadState(@NotNull Element state) {
    myDisabledHintsFiles.clear();

    Element element = state.getChild(DISABLE_HINTS_TAG);
    if (element != null) {
      for (Element e : element.getChildren(FILE_TAG)) {
        String url = e.getAttributeValue(URL_ATT);
        if (url != null) {
          VirtualFile file = VirtualFileManager.getInstance().findFileByUrl(url);
          if (file != null) {
            myDisabledHintsFiles.add(file);
          }
        }
      }
    }
  }

  // made this class static and fields clearable to avoid leaks when this object stuck in the invokeLater queue
  private static final class UpdateRunnable implements Runnable {
    private volatile DaemonCodeAnalyzerImpl myAnalyzer;
    private UpdateRunnable(@NotNull DaemonCodeAnalyzerImpl analyzer) {
      myAnalyzer = analyzer;
    }
    private void clearFieldsOnDispose() {
      myAnalyzer = null;
    }
    @Override
    public void run() {
      ThreadingAssertions.assertEventDispatchThread();
      LOG.trace("UpdateRunnable.run()");

      DaemonCodeAnalyzerImpl analyzer = myAnalyzer;
      if (analyzer == null) {
        return; // disposed
      }
      Project project = analyzer.myProject;
      // take a number of queued requests to update and pretend we execute them all (they are all the same, so one is enough)
      long requestDelta = analyzer.getDelta();
      try {
        if (!project.isDefault() && project.isInitialized() &&
            (!(project instanceof LightEditCompatible) || WelcomeScreenProjectProvider.isWelcomeScreenProject(project))) {
          String result = analyzer.runUpdate();
          if (LOG.isDebugEnabled()) {
            LOG.debug("runUpdate result: " + result+"; requestDelta:"+requestDelta);
          }
        }
      }
      finally {
        long newDelta = analyzer.incrementExecutedRequests(requestDelta);
        if (newDelta != 0) {
          if (LOG.isDebugEnabled()) {
            LOG.debug("runUpdate newDelta="+newDelta);
          }
          synchronized (analyzer) {
            analyzer.myScheduledUpdateTimestamp = System.nanoTime();
            analyzer.scheduleUpdateRunnable();
          }
        }
      }
    }
  }

  // return update outcome for debug
  @RequiresEdt
  private @NotNull @NonNls String runUpdate() {
    ThreadingAssertions.assertEventDispatchThread();
    int updateCancelEventCount = daemonCancelEventCount.get();
    synchronized (this) {
      long actualDelay = myScheduledUpdateTimestamp - System.nanoTime();
      if (actualDelay > 0) {
        // started too soon (there must've been some typings after we'd scheduled this; need to re-schedule)
        scheduleUpdateRunnable();
        return "wasn't run because called too soon: rescheduled in "+TimeUnit.NANOSECONDS.toMillis(actualDelay)+"ms";
      }
    }

    if (myDisposed) {
      return "wasn't run because i'm disposed";
    }
    if (PowerSaveMode.isEnabled()) {
      // to show the correct "power save" traffic light icon
      myListeners.repaintTrafficLightIconForAllEditors();
      return "wasn't run because power save mode was on";
    }

    Collection<? extends FileEditor> activeEditors = getSelectedEditors();
    boolean updateByTimerEnabled = isUpdateByTimerEnabled();
    if (!updateByTimerEnabled || activeEditors.isEmpty()) {
      return "wasn't run because updateByTimerEnabled="+updateByTimerEnabled+"; activeEditors: ("+activeEditors.size()+"): "+activeEditors;
    }

    if (ApplicationManager.getApplication().isWriteAccessAllowed()) {
      // makes no sense to start from within write action - will cancel anyway
      // we'll restart when the write action finishes
      return "wasn't run because inside write action";
    }
    PsiDocumentManager documentManager = getPsiDocumentManager();
    if (documentManager.hasEventSystemEnabledUncommittedDocuments()) {
      // restart when everything committed
      documentManager.performLaterWhenAllCommitted(() -> {
        if (LOG.isDebugEnabled()) {
          LOG.debug("Rescheduled after commit");
        }
        scheduleIfNotRunning();
      });
      return "wasn't run because uncommitted docs found: "+Arrays.toString(documentManager.getUncommittedDocuments())+"; delayed until commit";
    }

    boolean submitted = false;
    boolean attemptedSessionCreation = false;
    boolean shouldRestart = true;
    ProcessCanceledException pce = null;
    // have to store created indicators because myUpdateProgress removes the canceled indicator immediately
    List<ProgressIndicator> createdIndicators = new ArrayList<>();
    List<String> result = new SmartList<>();
    Map<MainDocumentPassKey, ProgressableTextEditorHighlightingPass> updateDocumentPasses = new HashMap<>();
    //noinspection IncorrectCancellationExceptionHandling
    try {
      if (LOG.isDebugEnabled()) {
        LOG.debug("runUpdate activeEditors: ("+activeEditors.size()+"): "+ContainerUtil.map(activeEditors, e->e+"("+e.getClass()+") for file "+e.getFile()));
      }
      for (FileEditor fileEditor : activeEditors) {
        DaemonProgressIndicator existingProgress;
        synchronized (this) {
          existingProgress = myUpdateProgress.get(fileEditor);
          if (existingProgress != null && !existingProgress.isCanceled()) {
            if (PassExecutorService.LOG.isDebugEnabled()) {
              PassExecutorService.log(existingProgress, null, "found already running progress, will continue running it ", fileEditor);
            }
            submitted = true; // there's existing running progress already; since nobody's canceled it, it can continue. Let's pretend we submitted stuff successfully
            continue;
          }
        }
        if (fileEditor instanceof TextEditor textEditor && !textEditor.isEditorLoaded()) {
          // make sure the highlighting is restarted when the editor is finally loaded, because otherwise some crazy things happen,
          // for instance, `FileEditor.getBackgroundHighlighter()` returning null, essentially stopping highlighting silently
          if (PassExecutorService.LOG.isDebugEnabled()) {
            PassExecutorService.log(null, null, "runUpdate for ", fileEditor, " rescheduled because the editor was not loaded yet");
          }
          result.add("didn't submit " + fileEditor + " because it's not loaded");
          // do not restart immediately, because it will be futile; AsyncEditorLoader will restart when the editor is loaded
          shouldRestart = false;
        }
        else {
          VirtualFile virtualFile = getVirtualFile(fileEditor);
          ProgressIndicator progressIndicator;
          if (virtualFile == null || !virtualFile.isValid()) {
            progressIndicator = null;
          }
          else {
            checkPassesCreationAllowed();
            BackgroundEditorHighlighter backgroundHighlighter = getBackgroundHighlighter(fileEditor);
            if (backgroundHighlighter == null) {
              progressIndicator = null;
            }
            else {
              attemptedSessionCreation = true;
              progressIndicator = queuePassesCreation(fileEditor, virtualFile, ArrayUtil.EMPTY_INT_ARRAY, updateDocumentPasses,
                                                       backgroundHighlighter, updateCancelEventCount);
            }
          }
          submitted |= progressIndicator != null;
          if (progressIndicator != null) {
            createdIndicators.add(progressIndicator);
          }
          result.add("submit fileEditor: "+fileEditor+" submitted="+submitted+(progressIndicator==null? "" : " under "+progressIndicator));
        }
      }
      if (LOG.isDebugEnabled()) {
        LOG.debug("runUpdate submitted activeEditors: ("+activeEditors.size()+"): "+ContainerUtil.map(activeEditors, e->e+"("+e.getClass()+") for file "+e.getFile())+"; indicators: "+createdIndicators);
      }
    }
    catch (ProcessCanceledException e) {
      pce = e;
      return "wasn't run because PCE was thrown:"+ExceptionUtil.getThrowableText(e);
    }
    finally {
      boolean wasCanceledDuringSubmit = ContainerUtil.exists(createdIndicators, p -> p.isCanceled());
      // A cache miss leaves the retry to the background check, which can confirm that PSI exists.
      if (shouldRestart && (wasCanceledDuringSubmit || (pce != null && !submitted && attemptedSessionCreation))) {
        // Wait until UpdateRunnable completes before checking for a pending update.
        String reason = "Couldn't create session for " + activeEditors
                        + (pce == null ? "" : "; PCE was thrown: " + pce)
                        + (wasCanceledDuringSubmit ? "; was canceled during queuePassesCreation(): "+createdIndicators : "");
        ApplicationManager.getApplication().invokeLater(() -> {
          if (!isRunningOrPending()) {
            stopProcess(true, reason);
          }
        }, _->myDisposed);
      }
    }
    return StringUtil.join(result, "; ");
  }

  private static VirtualFile getVirtualFile(@NotNull FileEditor fileEditor) {
    VirtualFile virtualFile = fileEditor.getFile();
    VirtualFile replacedVirtualFile = BackedVirtualFileProvider.EP_NAME.computeSafeIfAny(provider -> provider.getReplacedVirtualFile(virtualFile));
    return replacedVirtualFile == null ? virtualFile : replacedVirtualFile;
  }

  private void checkPassesCreationAllowed() {
    ThreadingAssertions.assertEventDispatchThread();

    // since we are running on EDT under write-intent lock, write action can be either absent or pending (if it was invoked on a background thread)
    // in this case, the progress indicator needs to be canceled.
    if (ApplicationManagerEx.getApplicationEx().isWriteActionPending()) {
      stopProcess(false, "Background write action is pending");
      throw new ProcessCanceledException();
    }
  }

  private static @Nullable BackgroundEditorHighlighter getBackgroundHighlighter(@NotNull FileEditor fileEditor) {
    try (AccessToken ignored = ClientId.withExplicitClientId(ClientFileEditorManager.getClientId(fileEditor))) {
      return fileEditor.getBackgroundHighlighter();
    }
  }

  @TestOnly
  @RequiresEdt
  @Nullable ProgressIndicator queuePassesCreation(@NotNull FileEditor fileEditor,
                                                  @NotNull VirtualFile virtualFile,
                                                  int @NotNull [] passesToIgnore,
                                                  @Nullable BackgroundEditorHighlighter backgroundHighlighter) {
    return queuePassesCreation(fileEditor, virtualFile, passesToIgnore, new HashMap<>(), backgroundHighlighter, daemonCancelEventCount.get());
  }

  /**
   * Queues highlighting passes if the document and PSI are available.
   * Schedules a background check if either is missing from the cache.
   *
   * @return the progress indicator, or {@code null} if no passes were queued
   * @throws ProcessCanceledException if the daemon cancels the update or if a write action is pending
   */
  @RequiresEdt
  private @Nullable ProgressIndicator queuePassesCreation(
    @NotNull FileEditor fileEditor,
    @NotNull VirtualFile virtualFile,
    int @NotNull [] passesToIgnore,
    @NotNull Map<MainDocumentPassKey, ProgressableTextEditorHighlightingPass> updateDocumentPasses,
    @Nullable BackgroundEditorHighlighter backgroundHighlighter,
    int updateCancelEventCount
  ) {
    checkPassesCreationAllowed();
    TextEditor textEditor = fileEditor instanceof TextEditor t ? t : null;
    Editor editor = textEditor == null ? null : textEditor.getEditor();
    if (backgroundHighlighter == null) {
      if (PassExecutorService.LOG.isDebugEnabled()) {
        PassExecutorService.log(null, null, "couldn't highlight " + virtualFile + " because getBackgroundHighlighter() returned null. fileEditor="+
          fileEditor+"("+ fileEditor.getClass()+")"+ (textEditor == null ? "editor is null" : "editor loaded:" + textEditor.isEditorLoaded())
        );
      }
      return null;
    }
    if (editor != null && editor.getDocument().isInBulkUpdate()) {
      // avoid restarts until the bulk mode is finished and daemon restarted in DaemonListeners
      if (PassExecutorService.LOG.isDebugEnabled()) {
        PassExecutorService.log(null, null, editor.getDocument() +" is in bulk state");
      }
      return null;
    }
    DaemonProgressIndicator progress;
    HighlightingSessionImpl session;
    try (AccessToken ignored = ClientId.withExplicitClientId(ClientFileEditorManager.getClientId(fileEditor))) {
      Document document = getCachedDocument(editor, virtualFile);
      EditorColorsScheme scheme = editor == null ? null : editor.getColorsScheme();
      CodeInsightContext cachedContext = editor != null ? EditorContextManager.getCachedEditorContext(editor, myProject) : null;
      CodeInsightContext context = cachedContext != null ? cachedContext : CodeInsightContexts.anyContext();
      PsiFile psiFileToSubmit = ReadAction.computeBlocking(()->TextEditorBackgroundHighlighter.getCachedFileToHighlight(myProject, virtualFile, context));
      if (psiFileToSubmit == null || document == null) {
        if (PassExecutorService.LOG.isDebugEnabled()) {
          String reason = document == null
                          ? "queuePassesCreation: couldn't submit " + virtualFile + " because document is null: fileEditor="
                            + fileEditor + " (" + fileEditor.getClass() + ")"
                          : "queuePassesCreation: psiFile is null for " + virtualFile + "; context:" + context
                            + "; cachedContext:" + cachedContext;
          PassExecutorService.log(null, null, reason);
        }
        CompletableFuture<Void> renewal = CompletableFuture.runAsync(() -> {
          ApplicationManagerEx.getApplicationEx().tryRunReadAction(() -> {
            if (!myProject.isDisposed()) {
              // refresh the current file and cache it (in background) so that FileDocumentManager.getCachedDocument above could retrieve it later
              Document renewedDocument = editor == null ? FileDocumentManager.getInstance().getDocument(virtualFile) : editor.getDocument();
              if (renewedDocument != null) {
                CodeInsightContext renewedContext = editor == null ? CodeInsightContexts.anyContext() : EditorContextManager.getEditorContext(editor, myProject);
                PsiFile psiFile = TextEditorBackgroundHighlighter.renewFile(myProject, renewedDocument, renewedContext);
                if (psiFile != null) {
                  // Queue an update and let the passes for other editors finish.
                  synchronized (this) {
                    if (!myDisposed) {
                      scheduleIfNotRunning();
                    }
                  }
                }
              }
            }
          });
        }, JobLauncher.getInstance());
        // One update can start checks for several editors. The future completes when all pending checks finish.
        CompletableFuture<Void> pendingRenewals = renewInBackgroundAndRestart;
        renewInBackgroundAndRestart = pendingRenewals.isDone() ? renewal : CompletableFuture.allOf(pendingRenewals, renewal);
        return null;
      }
      progress = createUpdateProgress(fileEditor, updateCancelEventCount);
      // pre-create HighlightingSession in EDT to make visible range available in a background thread
      session = HighlightingSessionImpl.createHighlightingSession(psiFileToSubmit, editor, scheme, progress, daemonCancelEventCount);
      Runnable runnable = ThreadContext.captureThreadContext(Context.current().wrap(() ->
        submitInBackground(fileEditor, document, virtualFile, psiFileToSubmit, backgroundHighlighter, passesToIgnore,
                           progress, session, updateDocumentPasses)));
      ((JobLauncherImpl)JobLauncher.getInstance()).submitToJobThread(runnable,
                                                                    // manifest exceptions in EDT to avoid storing them in the Future and abandoning
        task -> ApplicationManager.getApplication().invokeLater(() -> ConcurrencyUtil.manifestExceptionsIn(task)));
    }
    if (PassExecutorService.LOG.isDebugEnabled()) {
      PassExecutorService.log(progress, null, "queuePassesCreation completed. session=", session, "; fileStatusMap:",  (editor == null ? null : myFileStatusMap.toString(editor.getDocument())));
    }
    return progress;
  }

  @RequiresBackgroundThread
  private void submitInBackground(@NotNull FileEditor fileEditor,
                                  @NotNull Document document,
                                  @NotNull VirtualFile virtualFile,
                                  @NotNull PsiFile psiFile,
                                  @NotNull BackgroundEditorHighlighter backgroundEditorHighlighter,
                                  int @NotNull [] passesToIgnore,
                                  @NotNull DaemonProgressIndicator progress,
                                   @NotNull HighlightingSessionImpl initialSession,
                                   @NotNull Map<MainDocumentPassKey, ProgressableTextEditorHighlightingPass> updateDocumentPasses) {
    ThreadingAssertions.assertBackgroundThread();
    if (LOG.isTraceEnabled()) {
      LOG.trace("submitInBackground: " + virtualFile + "; viewProvider.hashCode()={"+psiFile.getViewProvider().hashCode()+"}");
    }
    try {
      CodeInsightContext[] context = new CodeInsightContext[1];
      ProgressManager.getInstance().executeProcessUnderProgress(Context.current().wrap(() -> {
        HighlightingPass[] passes = ReadAction.computeBlocking(() -> {
          context[0] = CodeInsightContextUtil.getCodeInsightContext(psiFile);
          PsiFile renewedPsiFile = TextEditorBackgroundHighlighter.renewFile(myProject, document, context[0]);
          if (renewedPsiFile == null) {
            return HighlightingPass.EMPTY_ARRAY;
          }
          HighlightingSessionImpl resultSession = renewedPsiFile == psiFile ? initialSession : initialSession.recreateWithRenewedPsiFile(renewedPsiFile, progress);
          if (progress.isCanceled() ||
              myProject.isDisposed() ||
              getPsiDocumentManager().hasEventSystemEnabledUncommittedDocuments() ||
              !fileEditor.isValid() ||
              !psiFile.isValid()) {
            Throwable cancelTrace = progress.getCancellationTrace();
            String reason =
              (progress.isCanceled() ? "indicator canceled during submitInBackground(): "+progress +"; "+(cancelTrace == null ? progress.getTraceableDisposableStackTrace() : ExceptionUtil.getThrowableText(cancelTrace)) : "")
              + (myProject.isDisposed() ? "project isDisposed" : "")
              + (getPsiDocumentManager().hasEventSystemEnabledUncommittedDocuments() ? " hasUncommitted documents: " + Arrays.toString(getPsiDocumentManager().getUncommittedDocuments()) : "")
              + (fileEditor.isValid() ? "" : " file editor "+fileEditor+" is invalid")
              + (psiFile.isValid() ? "" : " psiFile "+psiFile+" is invalid")
              ;
            stopAndRestartMyProcess(progress, null, reason);
            return HighlightingPass.EMPTY_ARRAY;
          }
          if (resultSession.isCanceled()) {
            // editor or something was changed between commit document notification in EDT and this point in the FJP thread
            stopAndRestartMyProcess(progress, null, resultSession + " is canceled");
            throw new ProcessCanceledException();
          }
          myListeners.flushUpdateFileStatusQueue(); // finish updating FileStatusMap on PSI changes
          resultSession.additionalSetupFromBackground(psiFile);
          try (AccessToken ignored = ClientId.withExplicitClientId(ClientFileEditorManager.getClientId(fileEditor))) {
            HighlightingPass[] r = backgroundEditorHighlighter.createPassesForEditor();
            if (passesToIgnore.length != 0) {
              r = ContainerUtil.findAllAsArray(r, pass->!(pass instanceof TextEditorHighlightingPass te) || ArrayUtil.indexOf(passesToIgnore, te.getId()) == -1);
            }
            // wait for heavy processing to stop, re-schedule daemon but not too soon
            if (heavyProcessIsRunning()) {
              boolean checkAwareness = Registry.is("ide.dumb.mode.check.awareness");
              r = ContainerUtil.findAllAsArray(r, o -> checkAwareness ? DumbService.isDumbAware(o) : o.isDumbAware() || o instanceof DumbAware);
              if (LOG.isDebugEnabled()) {
                LOG.debug("submitInBackground: heavyProcessIsRunning=true, so only these passes are created: " + Arrays.toString(r));
              }
            }
            reuseDocumentPasses(document, context[0], progress, r, updateDocumentPasses);
            return r;
          }
        });
        boolean hasPasses = passes.length != 0;
        if (!hasPasses) {
          // will be re-scheduled by HeavyLatch or some other listener in DaemonListeners
          stopAndRestartMyProcess(progress, null, " no passes created");
          return;
        }
        myPassExecutorService.submitPasses(document, context[0], virtualFile, psiFile, fileEditor, passes, progress);
        //clearObsoleteRangeHighlightersManagedToSneakInAllTheSame(document, myProject);
        ProgressManager.checkCanceled();
      }), progress);
    }
    catch (ProcessCanceledException e) {
      String reason = LOG.isDebugEnabled() ? ExceptionUtil.getThrowableText(e) : "PCE";
      stopAndRestartMyProcess(progress, e.getCause(), reason);
    }
    catch (Throwable e) {
      // make it manifestable in tests
      String reason = LOG.isDebugEnabled() ? ExceptionUtil.getThrowableText(e) : "PCE";
      stopAndRestartMyProcess(progress, e, reason);
      throw e;
    }
    // do not let gc to collect PsiFile causing TextEditorBackgroundHighlighter.renewFile to return new instance,
    // and thus HighlightingSessionImpl.getFromCurrentIndicator(psiFile) returning null
    Reference.reachabilityFence(psiFile);
  }

  private void reuseDocumentPasses(@NotNull Document document,
                                   @NotNull CodeInsightContext context,
                                   @NotNull DaemonProgressIndicator progress,
                                   HighlightingPass @NotNull [] passes,
                                   @NotNull Map<MainDocumentPassKey, ProgressableTextEditorHighlightingPass> updateDocumentPasses) {
    synchronized (myActiveDocumentPasses) {
      if (progress.isCanceled()) {
        throw new ProcessCanceledException();
      }
      for (int i = 0; i < passes.length; i++) {
        if (!(passes[i] instanceof ProgressableTextEditorHighlightingPass pass)) {
          continue;
        }
        MainDocumentPassKey key = new MainDocumentPassKey(document, context, pass.getClass());
        ProgressableTextEditorHighlightingPass sharedPass = updateDocumentPasses.get(key);
        if (sharedPass == null) {
          sharedPass = myActiveDocumentPasses.get(key);
          if (sharedPass == null || sharedPass.getHighlightingSession().getProgressIndicator().isCanceled()) {
            sharedPass = pass;
            myActiveDocumentPasses.put(key, sharedPass);
          }
          updateDocumentPasses.put(key, sharedPass);
        }
        passes[i] = sharedPass;
      }
    }
  }

  @RequiresBackgroundThread
  private static void clearObsoleteRangeHighlightersManagedToSneakInAllTheSame(@NotNull Document document, @NotNull Project project) {
    // this (rather expensive) processing can be done in BGT at leisure pace because RangeHighlighter has a fixed state transition: null HInfo -> valid HInfo -> invalid HInfo(?)
    // after HighlightInfo.fromRangeHighlighter(h) returned invalid info (WTF though? it should not ever), it will stay the same forever because recyclers ignore these RangeHighlighters (see check in ManagedHighlighterRecycler.recycleHighlighter)
    MarkupModel markupModel = DocumentMarkupModel.forDocument(document, project, true);
    List<RangeHighlighter> invalid = ContainerUtil.filter(markupModel.getAllHighlighters(), h -> {
      HighlightInfo info = HighlightInfo.fromRangeHighlighter(h);
      if (info == null || !h.isValid()) {
        return false;
      }
      RangeHighlighterEx fromInfo = info.getHighlighter();
      // found strange highlighter that have attached HighlightInfo but it's the wrong one
      return fromInfo != null && fromInfo != h;
    });

    for (RangeHighlighter highlighter : invalid) {
      if (LOG.isTraceEnabled()) {
        LOG.trace("clearObsoleteRangeHighlightersManagedToSneakInAllTheSame(" + document + "): " + highlighter);
      }
      highlighter.dispose();
    }
  }

  // return true if a heavy operation is running
  static boolean heavyProcessIsRunning() {
    if (DumbServiceImpl.ALWAYS_SMART) {
      return false;
    }
    // VFS refresh is OK
    return HeavyProcessLatch.INSTANCE.isRunningAnythingBut(HeavyProcessLatch.Type.Syncing);
  }

  private synchronized @NotNull DaemonProgressIndicator createUpdateProgress(@NotNull FileEditor fileEditor, int updateCancelEventCount) {
    if (daemonCancelEventCount.get() != updateCancelEventCount) {
      throw new ProcessCanceledException();
    }
    myUpdateProgress.entrySet().removeIf(entry -> !entry.getKey().isValid());
    DaemonProgressIndicator progress = new MyDaemonProgressIndicator(fileEditor);
    progress.setModalityProgress(null);
    progress.start();
    if (isRestartToCompleteEssentialHighlightingRequested()) {
      progress.putUserData(COMPLETE_ESSENTIAL_HIGHLIGHTING_KEY, true);
    }
    DaemonProgressIndicator oldProgress = myUpdateProgress.put(fileEditor, progress);
    if (oldProgress != null && !oldProgress.isCanceled()) {
      cancelIndicator(oldProgress, true, new Throwable(), "daemon restarted for existing indicator: " + fileEditor);
    }
    if (PassExecutorService.LOG.isDebugEnabled()) {
      PassExecutorService.log(progress, null, "createUpdateProgress(", fileEditor, "); oldProgress=" + oldProgress);
    }
    myDaemonListenerPublisher.daemonStarting(List.of(fileEditor));
    return progress;
  }

  /**
   * Returns true when the pass belongs to a file that is open in the {@link FileEditorManager}, also by a remote client.
   * A pass of an embedded editor, such as an {@code EditorTextField}, returns false.
   * Only a pass of an open file enables {@link #myAutoReparseDelayEnabled}.
   */
  private boolean isPassOfOpenFile(@NotNull FileEditor fileEditor) {
    VirtualFile file = fileEditor.getFile();
    return file != null && getFileEditorManager().isFileOpenWithRemotes(file);
  }

  private final class MyDaemonProgressIndicator extends DaemonProgressIndicator {
    private final FileEditor myFileEditor;

    MyDaemonProgressIndicator(@NotNull FileEditor fileEditor) {
      myFileEditor = fileEditor;
    }

    @Override
    public void onCancelled(@NotNull String reason) {
      removeIndicatorFromMap(myFileEditor, this);
      myDaemonListenerPublisher.daemonCanceled(reason, List.of(myFileEditor));
    }

    @Override
    public void onStop() {
      if (isPassOfOpenFile(myFileEditor)) {
        myAutoReparseDelayEnabled = true;
      }
      removeIndicatorFromMap(myFileEditor, this);
      myDaemonListenerPublisher.daemonFinished(List.of(myFileEditor));
      HighlightingSessionImpl.clearAllHighlightingSessions(this);
      completeEssentialHighlightingRequested = false;
    }
  }

  @Override
  public void autoImportReferenceAtCursor(@NotNull Editor editor, @NotNull PsiFile psiFile) {
    assertFileFromMyProject(psiFile.getProject(), psiFile);
    for (ReferenceImporter importer : ReferenceImporter.EP_NAME.getExtensionList()) {
      if (importer.isAddUnambiguousImportsOnTheFlyEnabled(psiFile) && importer.autoImportReferenceAtCursor(editor, psiFile)) break;
    }
  }

  @TestOnly
  public synchronized @Unmodifiable @NotNull Map<FileEditor, DaemonProgressIndicator> getUpdateProgress() {
    assert ApplicationManager.getApplication().isUnitTestMode();
    return Map.copyOf(myUpdateProgress);
  }

  /**
   * @return the file editors that the daemon highlights
   */
  @ApiStatus.Internal
  @VisibleForTesting
  @RequiresEdt
  public @NotNull Collection<? extends FileEditor> getSelectedEditors() {
    ThreadingAssertions.assertEventDispatchThread();
    // editors in modal context
    List<? extends Editor> editors = EditorTracker.Companion.getInstance(myProject).getActiveEditors();
    Collection<FileEditor> activeTextEditors = new LinkedHashSet<>(editors.size());
    Set<FileInContext> scheduledPassesWithKnownContext = new HashSet<>(editors.size());
    TextEditorProvider textEditorProvider = TextEditorProvider.getInstance();
    for (Editor editor : editors) {
      if (editor.isDisposed()) continue;
      TextEditor textEditor = textEditorProvider.getTextEditor(editor);
      if (isValidEditor(textEditor)) {
        activeTextEditors.add(textEditor);
        scheduledPassesWithKnownContext.add(FileInContext.of(textEditor, myProject));
      }
    }

    if (ModalityState.current() != ModalityState.nonModal()) {
      return activeTextEditors;
    }

    // tests usually care about just one explicitly configured editor
    if (ApplicationManager.getApplication().isUnitTestMode() && !activeTextEditors.isEmpty()) {
      return activeTextEditors;
    }
    Collection<FileEditor> selectedEditors = getFileEditorManager().getSelectedEditorWithRemotes();
    for (FileEditor tabEditor : selectedEditors) {
      if (!isValidEditor(tabEditor)) continue;

      List<? extends Editor> textEditors = switch (tabEditor) {
        case FileEditorWithTextEditors delegate -> delegate.getEmbeddedEditors();
        case TextEditor textEditor -> List.of(textEditor.getEditor());
        default -> null;
      };
      if (textEditors == null) {
        if (FileInContext.of(tabEditor, myProject).addIfNew(scheduledPassesWithKnownContext)) {
          activeTextEditors.add(tabEditor);
        }
        continue;
      }
      // Use the same TextEditor as for focused editors, so myUpdateProgress finds and reuses the running session.
      // Otherwise, a preview wrapper and its inner text editor can start separate sessions when focus changes (IJPL-260606).
      for (Editor editor : textEditors) {
        TextEditor textEditor = textEditorProvider.getTextEditor(editor);
        if (isValidEditor(textEditor) && FileInContext.of(textEditor, myProject).addIfNew(scheduledPassesWithKnownContext)) {
          activeTextEditors.add(textEditor);
        }
      }
    }

    return activeTextEditors;
  }

  private boolean isValidEditor(@NotNull FileEditor editor) {
    VirtualFile virtualFile = editor.getFile();
    return virtualFile != null && virtualFile.isValid() && editor.isValid() && isInActiveProject(editor) && isFromMyProject(editor);
  }

  private boolean isFromMyProject(@NotNull FileEditor fileEditor) {
    Project project = fileEditor instanceof TextEditor te ? te.getEditor().getProject() : null;
    return project == null || project == myProject;
  }

  private static boolean isInActiveProject(@NotNull FileEditor editor) {
    ThreadingAssertions.assertEventDispatchThread();
    if (ProjectManager.getInstance().getOpenProjects().length <= 1 || ApplicationManager.getApplication().isUnitTestMode()) {
      return true;
    }
    if (!ClientId.isLocal(ClientFileEditorManager.getClientId(editor))) {
      return true;
    }
    // optimization: in the case of two or more projects, ignore projects which are not active at the moment, e.g., inside minimized windows
    // see IDEA-314543 Don't run LineMarkersPass on non-active(opened) projects
    // Can't just check the editor's window, though, because the active window might be something else, e.g., a detached Project View,
    // see IDEA-343992.
    Window editorWindow = SwingUtilities.getWindowAncestor(editor.getComponent());
    var editorProject = ProjectUtil.getProjectForComponent(editorWindow);
    for (Window window : Window.getWindows()) {
      if (!window.isActive()) {
        continue;
      }
      if (window == editorWindow || ProjectUtil.getProjectForComponent(window) == editorProject) {
        return true;
      }
    }
    // Project should be active in a headless case (see FL-25764)
    return editorWindow == null;
  }

  // tell the next restarted highlighting that it should start in the "full mode" and run all inspections/external annotators/etc
  void requestRestartToCompleteEssentialHighlighting() {
    restart("restartToCompleteEssentialHighlighting");
    completeEssentialHighlightingRequested = true;
  }
  public boolean isRestartToCompleteEssentialHighlightingRequested() {
    return completeEssentialHighlightingRequested;
  }

  @Override
  @RequiresBackgroundThread
  protected void rescheduleShowIntentionsPass(@NotNull PsiFile psiFile, @NotNull TextRange visibleRange) {
    if (ApplicationManager.getApplication().isHeadlessEnvironment()) {
      return;
    }
    Editor editor = PsiEditorUtil.getInstance().findEditorByPsiElement(psiFile);
    if (editor != null) {
      ShowAutoImportPass showAutoImportPass = new ShowAutoImportPass(psiFile, editor, ProperTextRange.create(visibleRange.isProperRange() ? visibleRange : psiFile.getTextRange()), false);
      // have to restart ShowAutoImportPass manually because the highlighting session might very well be over by now
      ApplicationManager.getApplication().invokeLater(() -> {
        DaemonProgressIndicator sessionIndicator = new DaemonProgressIndicator();
        ProgressManager.getInstance().executeProcessUnderProgress(() -> showAutoImportPass.doApplyInformationToEditor(), sessionIndicator);
      }, _ -> editor.isDisposed() || psiFile.getProject().isDisposed());
    }
  }

  @Override
  public @NotNull HighlightingSession getHighlightSessionFromCurrentIndicator(@NotNull PsiFile psiFile) {
    return HighlightingSessionImpl.getFromCurrentIndicator(psiFile);
  }

  @Override
  public void runInsideAdditionalHighlightingSession(@NotNull PsiFile psiFile,
                                                     @Nullable EditorColorsScheme editorColorsScheme,
                                                     @NotNull ProperTextRange visibleRange,
                                                     boolean canChangeFileSilently,
                                                     @NotNull Consumer<? super @NotNull HighlightingSession> runnable) {
    HighlightingSessionImpl.runInsideAdditionalHighlightingSession(psiFile, editorColorsScheme, visibleRange, canChangeFileSilently, runnable);
  }

  @Override
  @RequiresBackgroundThread
  public void waitForExternalAnnotators(long timeout, @NotNull TimeUnit unit)
      throws ExecutionException, InterruptedException, TimeoutException {
    ExternalAnnotatorManager.getInstance().waitForAllExecuted(timeout, unit);
  }

  /**
   * Identifies a {@link ProgressableTextEditorHighlightingPass} that all file editors of the same document and context share.
   */
  private record MainDocumentPassKey(
    @NotNull Document document,
    @NotNull CodeInsightContext context,
    @NotNull Class<? extends ProgressableTextEditorHighlightingPass> passClass) {
  }

  private record FileInContext(
    @Nullable VirtualFile file,
    @NotNull CodeInsightContext context
  ) {
    /**
     * The context of a text editor whose context is not cached yet.
     * It never merges with another key, because the editor can resolve to a context that no other editor covers.
     */
    private static final CodeInsightContext UNKNOWN_EDITOR_CONTEXT = new CodeInsightContext() {
      @Override
      public String toString() {
        return "UnknownEditorContext";
      }
    };

    /**
     * Two split editors can show one file in different contexts, and the daemon must highlight both.
     * A non-text editor has no editor context, so its key uses the default context.
     * Without multiverse, every text editor has the default context too, so the dedup is by file only.
     */
    static @NotNull FileInContext of(@NotNull FileEditor fileEditor, @NotNull Project project) {
      if (!(fileEditor instanceof TextEditor textEditor)) {
        return new FileInContext(fileEditor.getFile(), CodeInsightContexts.defaultContext());
      }
      CodeInsightContext context = EditorContextManager.getCachedEditorContext(textEditor.getEditor(), project);
      return new FileInContext(fileEditor.getFile(), context != null ? context : UNKNOWN_EDITOR_CONTEXT);
    }

    /**
     * @return true if no editor with this key is in {@code files} yet; always true for a key with an unknown context
     */
    boolean addIfNew(@NotNull Set<? super FileInContext> files) {
      return context == UNKNOWN_EDITOR_CONTEXT || files.add(this);
    }
  }

}
