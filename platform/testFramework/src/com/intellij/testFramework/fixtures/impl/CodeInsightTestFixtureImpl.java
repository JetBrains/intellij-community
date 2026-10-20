// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.fixtures.impl;

import com.intellij.analysis.AnalysisScope;
import com.intellij.application.options.CodeStyle;
import com.intellij.codeHighlighting.RainbowHighlighter;
import com.intellij.codeInsight.AutoPopupController;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzerSettings;
import com.intellij.codeInsight.daemon.GutterMark;
import com.intellij.codeInsight.daemon.ProblemHighlightFilter;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.HighlightInfoType;
import com.intellij.codeInsight.daemon.impl.IdentifierHighlighterPassFactory;
import com.intellij.codeInsight.daemon.impl.LineMarkersPass;
import com.intellij.codeInsight.daemon.impl.TestDaemonCodeAnalyzerImpl;
import com.intellij.codeInsight.highlighting.actions.HighlightUsagesAction;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.codeInsight.intention.IntentionSource;
import com.intellij.codeInsight.intention.impl.CachedIntentions;
import com.intellij.codeInsight.intention.impl.IntentionActionWithTextCaching;
import com.intellij.codeInsight.intention.impl.IntentionListStep;
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler;
import com.intellij.codeInsight.intention.impl.preview.IntentionPreviewDiffResult;
import com.intellij.codeInsight.intention.impl.preview.IntentionPreviewPopupUpdateProcessor;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.InspectionToolProvider;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.actions.CleanupInspectionIntention;
import com.intellij.codeInspection.ex.InspectionToolWrapper;
import com.intellij.facet.Facet;
import com.intellij.facet.FacetManager;
import com.intellij.facet.FacetRootsProvider;
import com.intellij.find.FindManager;
import com.intellij.find.actions.SearchTarget2UsageTarget;
import com.intellij.find.findUsages.FindUsagesHandler;
import com.intellij.find.findUsages.FindUsagesManager;
import com.intellij.find.findUsages.FindUsagesOptions;
import com.intellij.find.impl.FindManagerBase;
import com.intellij.find.usages.api.SearchTarget;
import com.intellij.find.usages.api.UsageOptions;
import com.intellij.find.usages.impl.AllSearchOptions;
import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.actions.searcheverywhere.ClassSearchEverywhereContributor;
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereContributor;
import com.intellij.ide.actions.searcheverywhere.SymbolSearchEverywhereContributor;
import com.intellij.ide.structureView.StructureViewBuilder;
import com.intellij.ide.structureView.newStructureView.StructureViewComponent;
import com.intellij.ide.util.scopeChooser.ScopeDescriptor;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.injected.editor.EditorWindow;
import com.intellij.injected.editor.VirtualFileWindow;
import com.intellij.lang.LanguageStructureViewBuilder;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.mock.MockProgressIndicator;
import com.intellij.model.psi.PsiSymbolReference;
import com.intellij.model.psi.impl.ReferencesKt;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CustomizedDataContext;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.EmptyAction;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.editor.impl.DocumentMarkupModel;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.ExtensionsArea;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.roots.impl.ProjectRootManagerComponent;
import com.intellij.openapi.roots.impl.ProjectRootManagerImpl;
import com.intellij.openapi.roots.impl.libraries.LibraryTableTracker;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.readOnlyHandler.ReadonlyStatusHandlerImpl;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileFilter;
import com.intellij.openapi.vfs.VirtualFileUtil;
import com.intellij.openapi.vfs.impl.VirtualFilePointerTracker;
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.openapi.vfs.transformer.TextPresentationTransformers;
import com.intellij.platform.testFramework.core.FileComparisonFailedError;
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiReference;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.stubs.StubTextInconsistencyException;
import com.intellij.psi.util.PsiUtilBase;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor;
import com.intellij.refactoring.rename.PsiElementRenameHandler;
import com.intellij.refactoring.rename.RenameHandler;
import com.intellij.refactoring.rename.RenameHandlerRegistry;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import com.intellij.refactoring.rename.api.RenameTarget;
import com.intellij.refactoring.rename.impl.RenameKt;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ExpectedHighlightingData;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.HighlightTestInfo;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.InspectionTestUtil;
import com.intellij.testFramework.InspectionsKt;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.TestDataFile;
import com.intellij.testFramework.TreeNodeTester;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.common.BazelTestUtil;
import com.intellij.testFramework.common.EditorCaretTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.EditorHintFixture;
import com.intellij.testFramework.fixtures.EditorTestFixture;
import com.intellij.testFramework.fixtures.HeavyIdeaTestFixture;
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture;
import com.intellij.testFramework.fixtures.IdeaTestExecutionPolicy;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
import com.intellij.testFramework.utils.inlays.CaretAndInlaysInfo;
import com.intellij.testFramework.utils.inlays.InlayHintsChecker;
import com.intellij.ui.components.breadcrumbs.Crumb;
import com.intellij.ui.content.Content;
import com.intellij.usageView.UsageInfo;
import com.intellij.usageView.UsageViewContentManager;
import com.intellij.usages.Usage;
import com.intellij.usages.UsageInfo2UsageAdapter;
import com.intellij.usages.UsageTarget;
import com.intellij.usages.UsageView;
import com.intellij.usages.UsageViewManager;
import com.intellij.usages.UsageViewPresentation;
import com.intellij.usages.impl.UsageViewImpl;
import com.intellij.util.ArrayUtil;
import com.intellij.util.CommonProcessors;
import com.intellij.util.Consumer;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.Function;
import com.intellij.util.ObjectUtils;
import com.intellij.util.PathUtil;
import com.intellij.util.PlatformUtils;
import com.intellij.util.Processor;
import com.intellij.util.Processors;
import com.intellij.util.SmartList;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexExtension;
import com.intellij.util.indexing.FindSymbolParameters;
import com.intellij.util.io.ReadOnlyAttributeUtil;
import com.intellij.util.ui.EDT;
import com.intellij.util.ui.UIUtil;
import kotlin.UninitializedPropertyAccessException;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.Reference;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.find.usages.impl.ImplKt.buildUsageViewQuery;
import static com.intellij.testFramework.UsefulTestCase.assertOneElement;
import static com.intellij.util.ObjectUtils.coalesce;
import static java.util.Objects.requireNonNull;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * @author Dmitry Avdeev
 */
@TestOnly
public class CodeInsightTestFixtureImpl extends BaseFixture implements CodeInsightTestFixture {
  private static final Logger LOG = Logger.getInstance(CodeInsightTestFixtureImpl.class);
  private static final Function<IntentionAction, String> INTENTION_NAME_FUN = intentionAction -> '"' + intentionAction.getText() + '"';

  private static final String RAINBOW = "rainbow";
  private static final String FOLD = "fold";

  private final IdeaProjectTestFixture myProjectFixture;
  private final TempDirTestFixture myTempDirFixture;
  private PsiManagerEx myPsiManager;
  private VirtualFile myVirtualFile;

  // Strong references to PSI files configured by the test (to avoid tree access assertions after PSI has been GC'ed)
  @SuppressWarnings("unused") private PsiFile myPsiFile;
  private PsiFile[] myAllPsiFiles;

  private Editor editor;
  private EditorTestFixture myEditorTestFixture;
  private String myTestDataPath;
  private VirtualFileFilter myVirtualFileFilter = VirtualFileFilter.NONE;
  private boolean myAllowDirt;
  private boolean caresAboutInjection = true;
  private boolean myReadEditorMarkupModel;
  private VirtualFilePointerTracker myVirtualFilePointerTracker;
  private LibraryTableTracker myLibraryTableTracker;
  private SelectionAndCaretMarkupApplyPolicy mySelectionAndCaretMarkupApplyPolicy =
    SelectionAndCaretMarkupApplyPolicy.UPDATE_FILE_AND_KEEP_DOCUMENT_CLEAN;
  private static volatile boolean mustWaitForSmartMode = true;

  public CodeInsightTestFixtureImpl(@NotNull IdeaProjectTestFixture projectFixture, @NotNull TempDirTestFixture tempDirTestFixture) {
    myProjectFixture = projectFixture;
    myTempDirFixture = tempDirTestFixture;
  }

  private void createAndSetEditor(@NotNull VirtualFile virtualFile) {
    myVirtualFile = virtualFile; // set file first for isMyFile() to work correctly
    Editor editor = createEditor(virtualFile);
    setFileAndEditor(virtualFile, editor);
  }

  private void setFileAndEditor(@NotNull VirtualFile file, @NotNull Editor editor) {
    myVirtualFile = file;
    this.editor = editor;
    myEditorTestFixture = new EditorTestFixture(getProject(), editor, file);
    myPsiFile = ReadAction.compute(() -> PsiManager.getInstance(getProject()).findFile(myVirtualFile));
  }

  private EditorTestFixture getEditorTestFixture() {
    reacquireInvalidInjectedEditor();
    return myEditorTestFixture;
  }

  /**
   * A commit replaces the injection when its shreds change, and the replaced injected editor becomes invalid.
   * Pick the injected editor at the caret again, as the IDE does for every action.
   * Injections are looked up only in a committed host, so an uncommitted host waits for the next commit.
   */
  private void reacquireInvalidInjectedEditor() {
    if (!(editor instanceof EditorWindow editorWindow)) return;
    ReadAction.run(() -> {
      if (editorWindow.isValid()) return;
      Editor hostEditor = editorWindow.getDelegate();
      if (PsiDocumentManager.getInstance(getProject()).isUncommited(hostEditor.getDocument())) return;
      VirtualFile hostFile = FileDocumentManager.getInstance().getFile(hostEditor.getDocument());
      if (hostFile == null) return;
      setFileAndEditor(hostFile, hostEditor);
      setupEditorForInjectedLanguage();
    });
  }

  private void clearFileAndEditor() {
    myVirtualFile = null;
    editor = null;
    myEditorTestFixture = null;
    myPsiFile = null;
    myAllPsiFiles = null;
  }

  private static void addGutterIconRenderer(GutterMark renderer, int offset, @NotNull Map<? super Integer, List<GutterMark>> result) {
    if (renderer == null) return;

    List<GutterMark> renderers = result.computeIfAbsent(offset, _ -> new SmartList<>());
    renderers.add(renderer);
  }

  private static @Unmodifiable @NotNull List<HighlightInfo> removeDuplicatedRangesForInjected(@NotNull List<HighlightInfo> infos) {
    infos = new ArrayList<>(infos);
    infos.sort((o1, o2) -> {
      int i = o1.startOffset - o2.startOffset;
      return i != 0 ? i : o1.getSeverity().myVal - o2.getSeverity().myVal;
    });
    HighlightInfo prevInfo = null;
    for (Iterator<? extends HighlightInfo> it = infos.iterator(); it.hasNext(); ) {
      HighlightInfo info = it.next();
      if (prevInfo != null &&
          info.getSeverity() == HighlightInfoType.SYMBOL_TYPE_SEVERITY &&
          info.getDescription() == null &&
          info.startOffset == prevInfo.startOffset &&
          info.endOffset == prevInfo.endOffset) {
        it.remove();
      }
      prevInfo = info.type == HighlightInfoType.INJECTED_LANGUAGE_FRAGMENT ? info : null;
    }
    return infos;
  }

  @TestOnly
  public static @NotNull @Unmodifiable List<HighlightInfo> instantiateAndRun(@NotNull PsiFile file,
                                                                             @NotNull Editor editor,
                                                                             int @NotNull [] toIgnore,
                                                                             boolean canChangeDocument) {
    return instantiateAndRun(file, editor, toIgnore, canChangeDocument, false);
  }

  private static final AtomicInteger disableInstantiateAndRun = new AtomicInteger();

  /**
   * Prohibits running {@link #instantiateAndRun}.
   * Needed for avoiding accidentally ruining daemon state in production-only daemon tests, e.g. {@link com.intellij.codeInsight.daemon.ProductionDaemonAnalyzerTestCase}
   */
  public static <E extends Throwable> void disableInstantiateAndRunIn(@NotNull ThrowableRunnable<E> runnable) throws E {
    disableInstantiateAndRun.incrementAndGet();
    try {
      runnable.run();
    }
    finally {
      disableInstantiateAndRun.decrementAndGet();
    }
  }

  @TestOnly
  public static @NotNull @Unmodifiable List<HighlightInfo> instantiateAndRun(@NotNull PsiFile psiFile,
                                                                             @NotNull Editor editor,
                                                                             int @NotNull [] toIgnore,
                                                                             boolean canChangeDocument,
                                                                             boolean readEditorMarkupModel) {
    if (disableInstantiateAndRun.get() != 0) {
      throw new IllegalStateException(
        "This test prohibited direct daemon call, because it checks the production daemon behaviour. use TestDaemonCodeAnalyzerImpl.wait* methods instead");
    }
    SmartPsiElementPointer<PsiFile> filePointer = ReadAction.compute(() -> SmartPointerManager.createPointer(psiFile));
    Project project = psiFile.getProject();
    ensureIndexesUpToDate(project);
    VirtualFile virtualFile = filePointer.getVirtualFile();
    if (!ReadAction.compute(() -> ProblemHighlightFilter.shouldHighlightFile(requireNonNull(filePointer.getElement())))) {
      boolean inSource = ReadAction.compute(() -> ProjectRootManager.getInstance(project).getFileIndex().isInSource(virtualFile));
      throw new IllegalStateException(
        "ProblemHighlightFilter.shouldHighlightFile('" + filePointer.getElement() + "') == false, so can't highlight it." +
        (inSource ? "" : " Maybe it's because " + virtualFile + " is outside source folders? (source folders: " +
                         ReadAction.compute(() -> Arrays.toString(ProjectRootManager.getInstance(project).getContentSourceRoots())) + ")"));
    }

    TestDaemonCodeAnalyzerImpl testDaemonCodeAnalyzer = new TestDaemonCodeAnalyzerImpl(project);
    TextEditor textEditor = TextEditorProvider.getInstance().getTextEditor(editor);
    DaemonCodeAnalyzerSettings.getInstance();
    ProjectInspectionProfileManager.getInstance(project); // avoid "severities changed, restart" event

    Throwable exception = null;
    int retries = 1000;
    for (int i = 0; i < retries; i++) {
      try {
        List<HighlightInfo> infos = new ArrayList<>();
        EdtTestUtil.runInEdtAndWait(() -> {
          PsiFile file = filePointer.getElement();
          assertNotNull(file);
          Document document = editor.getDocument();
          ThreadingAssertions.assertEventDispatchThread();
          TestDaemonCodeAnalyzerImpl.runWithReparseDelay(0, () ->
            testDaemonCodeAnalyzer.runPasses(file, document, textEditor, toIgnore, canChangeDocument, mustWaitForSmartMode, null));
          IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
          if (policy != null) {
            policy.waitForHighlighting(project, editor);
          }
          IdentifierHighlighterPassFactory.waitForIdentifierHighlighting(editor);
          waitForLazyQuickFixesUnderCaret(project, editor);
          NonBlockingReadActionImpl.waitForAsyncTaskCompletion();//auto-imports use non-blocking read actions to compute imports
          NonBlockingReadActionImpl.waitForAsyncTaskCompletion();

          UIUtil.dispatchAllInvocationEvents();
          Segment focusModeRange = (editor instanceof EditorImpl) ? ((EditorImpl)editor).getFocusModeRange() : null;
          int startOffset = focusModeRange != null ? focusModeRange.getStartOffset() : 0;
          int endOffset = focusModeRange != null ? focusModeRange.getEndOffset() : editor.getDocument().getTextLength();

          if (readEditorMarkupModel) {
            MarkupModelEx filteredDocumentMarkupModel = ((EditorEx)editor).getFilteredDocumentMarkupModel();
            DaemonCodeAnalyzerEx.processHighlights(filteredDocumentMarkupModel, project, null, startOffset, endOffset,
                                                   Processors.cancelableCollectProcessor(infos));
            MarkupModelEx markupModel = (MarkupModelEx)editor.getMarkupModel();
            DaemonCodeAnalyzerEx.processHighlights(markupModel, project, null, startOffset, endOffset,
                                                   Processors.cancelableCollectProcessor(infos));
          }
          else {
            DaemonCodeAnalyzerEx.processHighlights(editor.getDocument(), project, null, startOffset, endOffset,
                                                   Processors.cancelableCollectProcessor(infos));
          }
        });
        return infos;
      }
      catch (ProcessCanceledException e) {
        Throwable cause = e.getCause();
        if (cause != null && cause != e && cause.getClass() != Throwable.class) {
          // canceled because of an exception, no need to repeat the same
          exception = cause;
          break;
        }
        exception = e;
        EdtTestUtil.runInEdtAndWait(() -> {
          PsiDocumentManager.getInstance(project).commitAllDocuments();
          UIUtil.dispatchAllInvocationEvents();
        });
      }
      catch (Exception e) {
        exception = e;
      }
    }
    ExceptionUtil.rethrow(exception);
    throw new AssertionError("Unable to highlight after " + retries + " retries", exception);
  }

  public static void ensureIndexesUpToDate(@NotNull Project project) {
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    if (!DumbService.isDumb(project)) {
      ReadAction.run(() -> {
        for (FileBasedIndexExtension<?, ?> extension : FileBasedIndexExtension.EXTENSION_POINT_NAME.getExtensionList()) {
          FileBasedIndex.getInstance().ensureUpToDate(extension.getName(), project, null);
        }
      });
    }
  }

  @TestOnly
  public static @NotNull @Unmodifiable List<IntentionAction> getAvailableIntentions(@NotNull Editor editor, @NotNull PsiFile psiFile) {
    IdeaTestExecutionPolicy current = IdeaTestExecutionPolicy.current();
    Project project = psiFile.getProject();
    if (current != null) {
      current.waitForHighlighting(project, editor);
    }
    waitForLazyQuickFixesUnderCaret(project, editor);
    List<IntentionAction> result = new ArrayList<>();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      IntentionListStep intentionListStep = getIntentionListStep(editor, psiFile);
      for (Map.Entry<IntentionAction, List<IntentionAction>> entry : intentionListStep.getActionsWithSubActions().entrySet()) {
        result.add(entry.getKey());
        result.addAll(entry.getValue());
      }
    });
    return result;
  }

  @RequiresEdt
  private static @NotNull IntentionListStep getIntentionListStep(@NotNull Editor editor, @NotNull PsiFile psiFile) {
    CachedIntentions cachedIntentions = ShowIntentionActionsHandler.calcCachedIntentions(psiFile.getProject(), editor, psiFile);
    return new IntentionListStep(null, editor, psiFile, psiFile.getProject(), cachedIntentions);
  }

  public static void waitForLazyQuickFixesUnderCaret(@NotNull Project project, @NotNull Editor editor) {
    if (ApplicationManager.getApplication().isDispatchThread()) {
      assert !ApplicationManager.getApplication().isWriteAccessAllowed() : "must not call under write action";

      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        if (!ReadAction.compute(() -> project.isDisposed() || editor.isDisposed())) {
          DaemonCodeAnalyzerImpl.waitForLazyQuickFixesUnderCaret(project, editor);
        }
      });
      try {
        PlatformTestUtil.waitForFuture(future);
        future.get();
      }
      catch (InterruptedException | ExecutionException e) {
        throw new RuntimeException(e);
      }
    }
    else {
      DaemonCodeAnalyzerImpl.waitForLazyQuickFixesUnderCaret(project, editor);
    }
  }

  @Override
  public @NotNull String getTempDirPath() {
    return myTempDirFixture.getTempDirPath();
  }

  @Override
  public @NotNull TempDirTestFixture getTempDirFixture() {
    return myTempDirFixture;
  }

  @Override
  public @NotNull VirtualFile copyFileToProject(@NotNull String sourcePath) {
    return copyFileToProject(sourcePath, sourcePath);
  }

  @Override
  public @NotNull VirtualFile copyFileToProject(@NotNull String sourcePath, @NotNull String targetPath) {
    String testDataPath = getTestDataPath();
    File sourceFile = new File(testDataPath, FileUtil.toSystemDependentName(sourcePath));
    if (!sourceFile.exists()) {
      File candidate = new File(sourcePath);
      if (candidate.isAbsolute()) {
        sourceFile = candidate;
        if (FileUtil.pathsEqual(targetPath, sourcePath)) {
          Path testDataPathObj = Paths.get(testDataPath);
          Path targetPathObj = Paths.get(targetPath);
          if (targetPathObj.startsWith(testDataPathObj) && !targetPathObj.equals(testDataPathObj)) {
            targetPath = testDataPathObj.relativize(targetPathObj).toString();
          }
          else {
            throw new IllegalArgumentException("Cannot guess target path for '" + sourcePath + "'; please specify explicitly");
          }
        }
      }
    }

    targetPath = FileUtil.toSystemIndependentName(targetPath);

    VirtualFile targetFile = myTempDirFixture.getFile(targetPath);

    if (!sourceFile.exists() && targetFile != null && targetPath.equals(sourcePath)) {
      return targetFile;
    }

    assertFileEndsWithCaseSensitivePath(sourceFile);

    assertTrue("Cannot find source file: " + sourceFile + "; test data path: " + testDataPath + "; sourcePath: " + sourcePath,
               sourceFile.exists());
    assertTrue("Not a file: " + sourceFile, sourceFile.isFile());

    if (targetFile == null) {
      targetFile = myTempDirFixture.createFile(targetPath);
      VfsTestUtil.assertFilePathEndsWithCaseSensitivePath(targetFile, sourcePath);
      targetFile.putUserData(VfsTestUtil.TEST_DATA_FILE_PATH, sourceFile.getAbsolutePath());
    }

    copyContent(sourceFile, targetFile);
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());

    return targetFile;
  }

  private static void assertFileEndsWithCaseSensitivePath(@NotNull File sourceFile) {
    try {
      String sourceName = sourceFile.getPath();
      File realFile = sourceFile.getCanonicalFile();
      String realFileName = realFile.getPath();
      if (!sourceName.equals(realFileName) && sourceName.equalsIgnoreCase(realFileName)) {
        fail("Please correct case-sensitivity of path to prevent test failure on case-sensitive file systems:\n" +
             "     path " + sourceFile.getPath() + "\n" +
             "real path " + realFile.getPath());
      }
    }
    catch (IOException e) {
      throw new UncheckedIOException("sourceFile=" + sourceFile, e);
    }
  }

  private static void copyContent(@NotNull File sourceFile, @NotNull VirtualFile targetFile) {
    try {
      WriteAction.runAndWait(() -> {
        FileDocumentManager manager = FileDocumentManager.getInstance();
        Document document = manager.getCachedDocument(targetFile);
        if (document != null) {
          // save changes to prevent possible memory-disk conflicts with re-configure
          manager.saveDocument(document);
        }
        targetFile.setBinaryContent(FileUtil.loadFileBytes(sourceFile));
        // update the document now, otherwise MemoryDiskConflictResolver will do it later at unexpected moment of time
        manager.reloadFiles(targetFile);
      });
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Override
  public @NotNull VirtualFile copyDirectoryToProject(@NotNull String sourcePath, @NotNull String targetPath) {
    String testDataPath = getTestDataPath();

    File fromFile = new File(testDataPath + "/" + sourcePath);
    if (myTempDirFixture instanceof LightTempDirTestFixtureImpl) {
      VirtualFile file = myTempDirFixture.copyAll(fromFile.getPath(), targetPath);
      IndexingTestUtil.waitUntilIndexesAreReady(getProject());
      return file;
    }

    File targetFile = new File(getTempDirPath() + "/" + targetPath);
    try {
      FileUtil.copyDir(fromFile, targetFile);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }

    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(targetFile.getAbsolutePath());
    assertNotNull(file);
    file.refresh(false, true);
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());

    IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
    if (policy != null) {
      PsiDirectory directory = ReadAction.compute(() -> PsiManager.getInstance(getProject()).findDirectory(file));
      assertNotNull(directory);
      policy.testDirectoryConfigured(directory);
    }

    return file;
  }

  @Override
  public void enableInspections(InspectionProfileEntry @NotNull ... inspections) {
    assertInitialized();
    InspectionsKt.enableInspectionTools(getProject(), myProjectFixture.getTestRootDisposable(), inspections);
  }

  @SafeVarargs
  @Override
  public final void enableInspections(Class<? extends LocalInspectionTool> @NotNull ... inspections) {
    enableInspections(Arrays.asList(inspections));
  }

  @Override
  public void enableInspections(@NotNull Collection<Class<? extends LocalInspectionTool>> inspections) {
    List<InspectionProfileEntry> tools = InspectionTestUtil.instantiateTools(inspections);
    enableInspections(tools.toArray(new InspectionProfileEntry[0]));
  }

  @Override
  public void disableInspections(InspectionProfileEntry @NotNull ... inspections) {
    InspectionsKt.disableInspections(getProject(), inspections);
  }

  @Override
  public void enableInspections(InspectionToolProvider @NotNull ... providers) {
    List<Class<? extends LocalInspectionTool>> classes = Stream.of(providers)
      .flatMap(p -> Stream.of(p.getInspectionClasses()))
      .filter(LocalInspectionTool.class::isAssignableFrom)
      .collect(Collectors.toList());
    enableInspections(classes);
  }

  @Override
  public long testHighlighting(boolean checkWarnings, boolean checkInfos, boolean checkWeakWarnings, String @NotNull ... filePaths) {
    if (filePaths.length > 0) {
      configureByFilesInner(filePaths);
    }
    return collectAndCheckHighlighting(checkWarnings, checkInfos, checkWeakWarnings, false);
  }

  @Override
  public long testHighlightingAllFiles(boolean checkWarnings, boolean checkInfos, boolean checkWeakWarnings, String @NotNull ... paths) {
    return collectAndCheckHighlighting(checkWarnings, checkInfos, checkWeakWarnings, Stream.of(paths).map(this::copyFileToProject));
  }

  @Override
  public long testHighlightingAllFiles(boolean checkWarnings,
                                       boolean checkInfos,
                                       boolean checkWeakWarnings,
                                       VirtualFile @NotNull ... files) {
    return collectAndCheckHighlighting(checkWarnings, checkInfos, checkWeakWarnings, Stream.of(files));
  }

  private long collectAndCheckHighlighting(boolean checkWarnings,
                                           boolean checkInfos,
                                           boolean checkWeakWarnings,
                                           @NotNull Stream<? extends VirtualFile> files) {
    record FileHighlighting(PsiFile psiFile, ExpectedHighlightingData data) {
    }
    List<FileHighlighting> data = files.map(file -> {
      PsiFile psiFile = myPsiManager.findFile(file);
      assertNotNull(psiFile);
      Document document = PsiDocumentManager.getInstance(getProject()).getDocument(psiFile);
      assertNotNull(document);
      ExpectedHighlightingData datum =
        new ExpectedHighlightingData(document, checkWarnings, checkWeakWarnings, checkInfos, false);
      datum.init();
      return new FileHighlighting(psiFile, datum);
    }).toList();
    long elapsed = 0;
    for (FileHighlighting highlighting : data) {
      createAndSetEditor(highlighting.psiFile().getVirtualFile());
      elapsed += collectAndCheckHighlighting(highlighting.data());
    }
    return elapsed;
  }

  @Override
  public long checkHighlighting(boolean checkWarnings, boolean checkInfos, boolean checkWeakWarnings) {
    return checkHighlighting(checkWarnings, checkInfos, checkWeakWarnings, false);
  }

  @Override
  public long checkHighlighting(boolean checkWarnings, boolean checkInfos, boolean checkWeakWarnings, boolean ignoreExtraHighlighting) {
    return collectAndCheckHighlighting(checkWarnings, checkInfos, checkWeakWarnings, ignoreExtraHighlighting);
  }

  @Override
  public long checkHighlighting() {
    return checkHighlighting(true, false, true);
  }

  @Override
  public long testHighlighting(String @NotNull ... filePaths) {
    return testHighlighting(true, false, true, filePaths);
  }

  @Override
  public long testHighlighting(boolean checkWarnings, boolean checkInfos, boolean checkWeakWarnings, @NotNull VirtualFile file) {
    openFileInEditor(file);
    return collectAndCheckHighlighting(checkWarnings, checkInfos, checkWeakWarnings, false);
  }

  @Override
  public @NotNull HighlightTestInfo testFile(String @NotNull ... filePath) {
    return new HighlightTestInfo(myProjectFixture.getTestRootDisposable(), filePath) {
      @Override
      public HighlightTestInfo doTest() {
        configureByFiles(filePaths);
        ExpectedHighlightingData data =
          new ExpectedHighlightingData(editor.getDocument(), checkWarnings, checkWeakWarnings, checkInfos, false);
        if (checkSymbolNames) data.checkSymbolNames();
        data.init();
        collectAndCheckHighlighting(data);
        return this;
      }
    };
  }

  @Override
  public void openFileInEditor(@NotNull VirtualFile file) {
    createAndSetEditor(file);
  }

  @Override
  public void testInspection(@NotNull String testDir, @NotNull InspectionToolWrapper<?, ?> toolWrapper) {
    VirtualFile sourceDir = copyDirectoryToProject(new File(testDir, "src").getPath(), "");
    testInspection(testDir, toolWrapper, sourceDir);
  }

  @Override
  public void testInspection(@NotNull String testDir, @NotNull InspectionToolWrapper<?, ?> toolWrapper, @NotNull VirtualFile sourceDir) {
    PsiDirectory psiDirectory = getPsiManager().findDirectory(sourceDir);
    assertNotNull(psiDirectory);

    AnalysisScope scope = new AnalysisScope(psiDirectory);
    scope.invalidate();

    GlobalInspectionContextForTests globalContext =
      InspectionsKt.createGlobalContextForTool(scope, getProject(), Collections.<InspectionToolWrapper<?, ?>>singletonList(toolWrapper));

    InspectionTestUtil.runTool(toolWrapper, scope, globalContext);
    InspectionTestUtil.compareToolResults(globalContext, toolWrapper, false, new File(getTestDataPath(), testDir).getPath());
  }

  @Override
  public @NotNull PsiSymbolReference findSingleReferenceAtCaret() {
    PsiFile file = getFile();
    assertNotNull(file);
    return assertOneElement(ReadAction.compute(() -> ReferencesKt.referencesAt(file, getCaretOffset())));
  }

  @Override
  public @Nullable PsiReference getReferenceAtCaretPosition(String @NotNull ... filePaths) {
    if (filePaths.length > 0) {
      configureByFilesInner(filePaths);
    }
    return ReadAction.compute(() -> getFile().findReferenceAt(editor.getCaretModel().getOffset()));
  }

  @Override
  public @NotNull PsiReference getReferenceAtCaretPositionWithAssertion(String @NotNull ... filePaths) {
    PsiReference reference = getReferenceAtCaretPosition(filePaths);
    assertNotNull("no reference found in " + getFile() +
                  " at " + editor.getCaretModel().getLogicalPosition() +
                  ", there's just " + ReadAction.compute(() -> getFile().findElementAt(editor.getCaretModel().getOffset())), reference);
    return reference;
  }

  @Override
  public @NotNull @Unmodifiable List<IntentionAction> getAvailableIntentions(String @NotNull ... filePaths) {
    if (filePaths.length > 0) {
      configureByFilesInner(filePaths);
    }
    return getAvailableIntentions();
  }

  @Override
  public @NotNull List<IntentionAction> getAllQuickFixes(String @NotNull ... filePaths) {
    if (filePaths.length != 0) {
      configureByFilesInner(filePaths);
    }
    return getEditorTestFixture().getAllQuickFixes();
  }

  @Override
  public @NotNull @Unmodifiable List<IntentionAction> getAvailableQuickFixes(String @NotNull ... filePaths) {
    List<IntentionAction> fixes = getAllQuickFixes(filePaths);
    return ContainerUtil.filter(fixes, action -> action.isAvailable(getProject(), editor, getFile()));
  }

  @Override
  @NotNull
  @Unmodifiable
  public List<IntentionAction> getAvailableIntentions() {
    doHighlighting();
    return getAvailableIntentions(ReadAction.compute(() -> getHostEditor()), ReadAction.compute(() -> getHostFileAtCaret()));
  }

  private @NotNull Editor getHostEditor() {
    return InjectedLanguageEditorUtil.getTopLevelEditor(getEditor());
  }

  private @NotNull PsiFile getHostFileAtCaret() {
    return requireNonNull(PsiUtilBase.getPsiFileInEditor(getHostEditor(), getProject()));
  }

  @Override
  public @NotNull @Unmodifiable List<IntentionAction> filterAvailableIntentions(@NotNull String hint) {
    return ContainerUtil.filter(getAvailableIntentions(), action -> action.getText().startsWith(hint));
  }

  @Override
  public @NotNull IntentionAction findSingleIntention(@NotNull String hint) {
    List<IntentionAction> list = filterAvailableIntentions(hint);
    if (list.isEmpty()) {
      fail("\"" + hint + "\" not in [" + StringUtil.join(getAvailableIntentions(), INTENTION_NAME_FUN, ", ") + "]");
    }
    else if (list.size() > 1) {
      fail("Too many intentions found for \"" + hint + "\": [" + StringUtil.join(list, INTENTION_NAME_FUN, ", ") + "]");
    }
    return assertOneElement(list);
  }

  @Override
  public IntentionAction getAvailableIntention(@NotNull String intentionName, String @NotNull ... filePaths) {
    List<IntentionAction> intentions = getAvailableIntentions(filePaths);
    IntentionAction action = CodeInsightTestUtil.findIntentionByText(intentions, intentionName);
    if (action == null) {
      LOG.debug(intentionName + " not found among " + StringUtil.join(intentions, IntentionAction::getText, ","));
    }
    return action;
  }

  @Override
  public void checkPreviewAndLaunchAction(@NotNull IntentionAction action) {
    if (skipPreview(action)) {
      launchAction(action);
    }
    else {
      String text = getIntentionPreviewText(action);
      assertNotNull(action.getText(), text);
      launchAction(action);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      assertEquals(action.getText(), InjectedLanguageManager.getInstance(getProject()).getTopLevelFile(getFile()).getText(), text);
    }
  }

  private static boolean skipPreview(@NotNull IntentionAction action) {
    return IntentionActionDelegate.unwrap(action) instanceof CleanupInspectionIntention;
  }

  @Override
  public @Nullable String getIntentionPreviewText(@NotNull IntentionAction action) {
    // Run in background thread to catch accidental write-actions during preview generation
    try {
      return PlatformTestUtil.waitForFuture(
        ReadAction.nonBlocking(() -> IntentionPreviewPopupUpdateProcessor.getPreviewText(getProject(), action, getFile(), getEditor()))
          .submit(AppExecutorUtil.getAppExecutorService()));
    }
    catch (AssertionError e) {
      throw new RuntimeException(e.getCause());
    }
  }

  @Override
  public @Nullable String getIntentionPreviewText(@NotNull String hint) {
    IntentionActionWithTextCaching action = findCachingAction(hint);
    if (action == null) return null;
    IntentionPreviewInfo info =
      IntentionPreviewPopupUpdateProcessor.getPreviewInfo(getProject(), action.getAction(), getFile(), getEditor(), action.getFixOffset());
    return info == IntentionPreviewInfo.EMPTY ? null : ((IntentionPreviewDiffResult)info).getNewText();
  }

  @Override
  public void launchAction(@NotNull String hint) {
    IntentionActionWithTextCaching action = findCachingAction(hint);
    if (action == null) throw new IllegalArgumentException();

    ShowIntentionActionsHandler.chooseActionAndInvoke(getHostFile(), getHostEditor(), action.getAction(), action.getText(),
                                                      action.getFixOffset(), IntentionSource.CONTEXT_ACTIONS);
  }

  private @Nullable IntentionActionWithTextCaching findCachingAction(@NotNull String hint) {
    doHighlighting();
    List<IntentionActionWithTextCaching> list = getIntentionListStep(getEditor(), getFile()).getValues();
    return ContainerUtil.find(list, caching -> caching.getAction().getText().startsWith(hint));
  }

  @Override
  public void checkIntentionPreviewHtml(@NotNull IntentionAction action, @NotNull @Language("HTML") String expected) {
    // Run in background thread to catch accidental write-actions during preview generation
    IntentionPreviewInfo info = PlatformTestUtil.waitForFuture(
      ReadAction.nonBlocking(() -> IntentionPreviewPopupUpdateProcessor.getPreviewInfo(getProject(), action, getFile(), getEditor()))
        .submit(AppExecutorUtil.getAppExecutorService()));
    assertTrue(action.getText(), info instanceof IntentionPreviewInfo.Html);
    assertEquals(action.getText(), expected, ((IntentionPreviewInfo.Html)info).content().toString());
  }

  @Override
  public void launchAction(@NotNull IntentionAction action) {
    EdtTestUtil.runInEdtAndWait(() -> invokeIntention(action, getHostFileAtCaret(), getHostEditor()));
  }

  @Override
  public void testCompletion(String @NotNull [] filesBefore, @NotNull @TestDataFile String fileAfter) {
    testCompletionTyping(filesBefore, "", fileAfter);
  }

  @Override
  public void testCompletionTyping(String @NotNull [] filesBefore, @NotNull String toType, @NotNull String fileAfter) {
    assertInitialized();
    configureByFiles(filesBefore);
    complete(CompletionType.BASIC);
    type(toType);
    try {
      checkResultByFile(fileAfter);
    }
    catch (RuntimeException e) {
      //noinspection UseOfSystemOutOrSystemErr
      System.out.println("LookupElementStrings = " + getLookupElementStrings());
      throw e;
    }
  }

  protected void assertInitialized() {
    assertNotNull("setUp() hasn't been called", myPsiManager);
  }

  @Override
  public void testCompletion(@NotNull String fileBefore,
                             @NotNull String fileAfter,
                             @TestDataFile String @NotNull ... additionalFiles) {
    testCompletionTyping(fileBefore, "", fileAfter, additionalFiles);
  }

  @Override
  public void testCompletionTyping(@NotNull @TestDataFile String fileBefore,
                                   @NotNull String toType,
                                   @NotNull @TestDataFile String fileAfter,
                                   @TestDataFile String @NotNull ... additionalFiles) {
    testCompletionTyping(ArrayUtil.reverseArray(ArrayUtil.append(additionalFiles, fileBefore)), toType, fileAfter);
  }

  @Override
  public void testCompletionVariants(@NotNull String fileBefore, String @NotNull ... expectedItems) {
    assertInitialized();
    List<String> result = getCompletionVariants(fileBefore);
    assertNotNull(result);
    UsefulTestCase.assertSameElements(result, expectedItems);
  }

  @Override
  public @Unmodifiable List<String> getCompletionVariants(String @NotNull ... filesBefore) {
    assertInitialized();
    configureByFiles(filesBefore);
    LookupElement[] items = complete(CompletionType.BASIC);
    assertNotNull("No lookup was shown, probably there was only one lookup element that was inserted automatically", items);
    return getLookupElementStrings();
  }

  @Override
  public @Nullable @Unmodifiable List<String> getLookupElementStrings() {
    assertInitialized();
    return getEditorTestFixture().getLookupElementStrings();
  }

  @Override
  public void finishLookup(char completionChar) {
    getEditorTestFixture().finishLookup(completionChar);
  }

  @Override
  public void testRename(@NotNull String fileBefore,
                         @NotNull String fileAfter,
                         @NotNull String newName,
                         @TestDataFile String @NotNull ... additionalFiles) {
    assertInitialized();
    configureByFiles(ArrayUtil.reverseArray(ArrayUtil.append(additionalFiles, fileBefore)));
    testRename(fileAfter, newName);
  }

  @Override
  public void testRenameUsingHandler(@NotNull String fileBefore,
                                     @NotNull String fileAfter,
                                     @NotNull String newName,
                                     String @NotNull ... additionalFiles) {
    assertInitialized();
    configureByFiles(ArrayUtil.reverseArray(ArrayUtil.append(additionalFiles, fileBefore)));
    testRenameUsingHandler(fileAfter, newName);
  }

  @Override
  public void testRenameUsingHandler(@NotNull String fileAfter, @NotNull String newName) {
    renameElementAtCaretUsingHandler(newName);
    checkResultByFile(fileAfter);
  }

  @Override
  public void testRename(@NotNull String fileAfter, @NotNull String newName) {
    renameElementAtCaret(newName);
    checkResultByFile(fileAfter);
  }

  @Override
  public @NotNull PsiElement getElementAtCaret() {
    assertInitialized();
    return getEditorTestFixture().getElementAtCaret();
  }

  @Override
  public void renameElementAtCaret(@NotNull String newName) {
    renameElement(getElementAtCaret(), newName);
  }

  @Override
  public void renameElementAtCaretUsingHandler(@NotNull String newName) {
    DataContext editorContext = EditorUtil.getEditorDataContext(editor);
    DataContext context = CustomizedDataContext.withSnapshot(editorContext, sink -> {
      sink.set(PsiElementRenameHandler.DEFAULT_NAME, newName);
    });
    RenameHandler renameHandler = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
      return ReadAction.compute(() -> RenameHandlerRegistry.getInstance().getRenameHandler(context));
    }, "", true, getProject());
    assertNotNull("No handler for this context", renameHandler);

    renameHandler.invoke(getProject(), editor, getFile(), context);
  }

  @Override
  public void renameElement(@NotNull PsiElement element, @NotNull String newName) {
    final boolean searchInComments = false;
    final boolean searchTextOccurrences = false;
    renameElement(element, newName, searchInComments, searchTextOccurrences);
  }

  @Override
  public void renameElement(@NotNull PsiElement element,
                            @NotNull String newName,
                            boolean searchInComments,
                            boolean searchTextOccurrences) {
    RenamePsiElementProcessor renameProcessor = RenamePsiElementProcessor.forElement(element);
    PsiElement substitution = renameProcessor.substituteElementToRename(element, editor);
    if (substitution == null) return;
    new RenameProcessor(getProject(), substitution, newName, searchInComments, searchTextOccurrences).run();
  }

  @Override
  public void renameTarget(@NotNull RenameTarget renameTarget, @NotNull String newName) {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      RenameKt.renameAndWait(getProject(), renameTarget, newName);
    });
  }

  @Override
  public <T extends PsiElement> T findElementByText(@NotNull String text, @NotNull Class<T> elementClass) {
    return getEditorTestFixture().findElementByText(text, elementClass);
  }

  @Override
  public void type(char c) {
    assertInitialized();
    getEditorTestFixture().type(c);
  }

  @Override
  public void type(@NotNull String s) {
    // a commit after any char can replace the injection, so the injected editor is checked before each one
    for (int i = 0; i < s.length(); i++) {
      getEditorTestFixture().type(s.charAt(i));
    }
  }

  @Override
  public void performEditorAction(@NotNull String actionId, @Nullable AnActionEvent actionEvent) {
    assertInitialized();
    EdtTestUtil.runInEdtAndWait(() -> getEditorTestFixture().performEditorAction(actionId, actionEvent));
  }

  @Override
  public @NotNull Presentation testAction(@NotNull AnAction action) {
    AnActionEvent e = TestActionEvent.createTestEvent(action);
    ActionUtil.updateAction(action, e);
    if (e.getPresentation().isEnabled()) {
      ActionUtil.performAction(action, e);
      EditorOpenTestUtil.awaitPendingNavigationAndEditorOpenIfEnabled(getProject());
    }
    return e.getPresentation();
  }

  @Override
  public @NotNull @Unmodifiable Collection<UsageInfo> testFindUsages(String @NotNull ... fileNames) {
    assertInitialized();
    if (fileNames.length > 0) {
      configureByFiles(fileNames);
    }
    int flags = TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED;
    PsiElement targetElement = TargetElementUtil.findTargetElement(getEditor(), flags);
    assertNotNull("Cannot find referenced element", targetElement);
    return findUsages(targetElement);
  }

  @Override
  public @NotNull @Unmodifiable Collection<Usage> testFindUsagesUsingAction(String @NotNull ... fileNames) {
    assertInitialized();
    if (fileNames.length > 0) { // don't change configured files if already configured
      configureByFiles(fileNames);
    }
    EdtTestUtil.runInEdtAndWait(() -> {
      getEditorTestFixture().performEditorAction(IdeActions.ACTION_FIND_USAGES);
      FindUsagesManager.waitForAsyncTaskCompletion(getProject());
    });
    Disposer.register(getTestRootDisposable(), () -> {
      UsageViewContentManager usageViewManager = UsageViewContentManager.getInstance(getProject());
      Content selectedContent;
      while ((selectedContent = usageViewManager.getSelectedContent()) != null) {
        usageViewManager.closeContent(selectedContent);
      }
    });
    return EdtTestUtil.runInEdtAndGet(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      long startMillis = System.currentTimeMillis();
      UsageView view;
      boolean viewWasInitialized = false;
      while ((view = UsageViewManager.getInstance(getProject()).getSelectedUsageView()) == null || view.isSearchInProgress()) {
        IdeEventQueue.getInstance().flushQueue();
        viewWasInitialized |= view != null;
        if (!viewWasInitialized && System.currentTimeMillis() - startMillis > TimeUnit.SECONDS.toMillis(10)) {
          fail("UsageView wasn't shown");
          return Collections.emptyList();
        }
      }
      return view.getUsages();
    });
  }

  @Override
  public @NotNull @Unmodifiable Collection<UsageInfo> findUsages(@NotNull PsiElement targetElement) {
    return findUsages(targetElement, null);
  }

  @Override
  public @NotNull String getUsageViewTreeTextRepresentation(@NotNull Collection<? extends UsageInfo> usages) {
    UsageViewImpl usageView = (UsageViewImpl)UsageViewManager
      .getInstance(getProject()).createUsageView(UsageTarget.EMPTY_ARRAY,
                                                 ContainerUtil.map(usages, usage -> new UsageInfo2UsageAdapter(usage))
                                                   .toArray(Usage.EMPTY_ARRAY),
                                                 new UsageViewPresentation(),
                                                 null);
    return getUsageViewTreeTextRepresentation(usageView);
  }

  @Override
  public @NotNull String getUsageViewTreeTextRepresentation(@NotNull @Unmodifiable List<? extends UsageTarget> usageTargets,
                                                            @NotNull Collection<? extends Usage> usages) {
    UsageViewImpl usageView = (UsageViewImpl)UsageViewManager.getInstance(getProject())
      .createUsageView(usageTargets.toArray(UsageTarget.EMPTY_ARRAY), usages.toArray(Usage.EMPTY_ARRAY), new UsageViewPresentation(), null);

    return getUsageViewTreeTextRepresentation(usageView);
  }

  @Override
  public @NotNull String getUsageViewTreeTextRepresentation(@NotNull PsiElement targetElement) {
    FindUsagesManager usagesManager = ((FindManagerBase)FindManager.getInstance(getProject())).getFindUsagesManager();
    FindUsagesHandler handler = usagesManager.getFindUsagesHandler(targetElement, false);
    assertNotNull("Cannot find handler for: " + targetElement, handler);
    UsageViewImpl usageView = (UsageViewImpl)usagesManager.doFindUsages(handler.getPrimaryElements(),
                                                                        handler.getSecondaryElements(),
                                                                        handler,
                                                                        handler.getFindUsagesOptions(),
                                                                        false);
    return getUsageViewTreeTextRepresentation(usageView);
  }

  @Override
  public @NotNull String getUsageViewTreeTextRepresentation(@NotNull SearchTarget target) {
    Project project = getProject();

    List<UsageTarget> usageTargets = new ArrayList<>();
    Collection<Usage> usages = new ArrayList<>();

    ReadAction.run(() -> {
      SearchScope searchScope = coalesce(target.getMaximalSearchScope(), GlobalSearchScope.allScope(project));
      AllSearchOptions allOptions = new AllSearchOptions(UsageOptions.createOptions(searchScope), true);
      usageTargets.add(new SearchTarget2UsageTarget(project, target, allOptions));
      usages.addAll(buildUsageViewQuery(getProject(), target, allOptions).findAll());
    });

    return getUsageViewTreeTextRepresentation(usageTargets, usages);
  }

  public @NotNull @Unmodifiable Collection<UsageInfo> findUsages(@NotNull PsiElement targetElement, @Nullable SearchScope scope) {
    Project project = getProject();
    FindUsagesHandler handler =
      ((FindManagerBase)FindManager.getInstance(project)).getFindUsagesManager().getFindUsagesHandler(targetElement, false);

    CommonProcessors.CollectProcessor<UsageInfo> processor =
      new CommonProcessors.CollectProcessor<>(Collections.synchronizedList(new ArrayList<>()));
    assertNotNull("Cannot find handler for: " + targetElement, handler);
    PsiElement[] psiElements = ArrayUtil.mergeArrays(handler.getPrimaryElements(), handler.getSecondaryElements());
    FindUsagesOptions options = handler.getFindUsagesOptions(null);
    if (scope != null) options.searchScope = scope;
    for (PsiElement psiElement : psiElements) {
      handler.processElementUsages(psiElement, processor, options);
    }
    return processor.getResults();
  }

  @Override
  public RangeHighlighter @NotNull [] testHighlightUsages(String @NotNull ... files) {
    configureByFiles(files);
    testAction(new HighlightUsagesAction());
    Editor editor = getEditor();
    return editor.getMarkupModel().getAllHighlighters();
  }

  @Override
  public void moveFile(@NotNull String filePath, @NotNull String to, @TestDataFile String @NotNull ... additionalFiles) {
    assertInitialized();
    Project project = getProject();
    configureByFiles(ArrayUtil.reverseArray(ArrayUtil.append(additionalFiles, filePath)));
    VirtualFile file = findFileInTempDir(to);
    assertNotNull("Directory " + to + " not found", file);
    assertTrue(to + " is not a directory", file.isDirectory());
    PsiDirectory directory = myPsiManager.findDirectory(file);
    new MoveFilesOrDirectoriesProcessor(project, new PsiElement[]{getFile()}, directory, false, false, null, null).run();
  }

  @Override
  public @Nullable GutterMark findGutter(@NotNull String filePath) {
    configureByFilesInner(filePath);
    ExpectedHighlightingData data = new ExpectedHighlightingData(editor.getDocument(), false, false, false, true);
    data.init();

    CommonProcessors.FindFirstProcessor<GutterMark> processor = new CommonProcessors.FindFirstProcessor<>();
    doHighlighting();
    processGuttersAtCaret(editor, getProject(), processor);
    return processor.getFoundValue();
  }

  @Override
  public @NotNull List<GutterMark> findGuttersAtCaret() {
    CommonProcessors.CollectProcessor<GutterMark> processor = new CommonProcessors.CollectProcessor<>();
    doHighlighting();
    processGuttersAtCaret(editor, getProject(), processor);
    return new ArrayList<>(processor.getResults());
  }

  public @NotNull List<GutterMark> findGuttersAtCaret(@NotNull String filePath) {
    configureByFilesInner(filePath);
    return findGuttersAtCaret();
  }

  public static boolean processGuttersAtCaret(Editor editor, Project project, @NotNull Processor<? super GutterMark> processor) {
    int offset = editor.getCaretModel().getOffset();

    RangeHighlighter[] highlighters = DocumentMarkupModel.forDocument(editor.getDocument(), project, true).getAllHighlighters();
    for (RangeHighlighter highlighter : highlighters) {
      GutterMark renderer = highlighter.getGutterIconRenderer();
      if (highlighter.isValid() &&
          renderer != null &&
          editor.getDocument().getLineNumber(offset) == editor.getDocument().getLineNumber(highlighter.getStartOffset()) &&
          !processor.process(renderer)) {
        return false;
      }
    }
    return true;
  }

  @Override
  public @NotNull @Unmodifiable List<GutterMark> findAllGutters(@NotNull String filePath) {
    configureByFilesInner(filePath);
    return findAllGutters();
  }

  @Override
  public @NotNull @Unmodifiable List<GutterMark> findAllGutters() {
    Project project = getProject();
    SortedMap<Integer, List<GutterMark>> result = new TreeMap<>();

    List<HighlightInfo> infos = doHighlighting();
    for (HighlightInfo info : infos) {
      addGutterIconRenderer(info.getGutterIconRenderer(), info.startOffset, result);
    }

    RangeHighlighter[] highlighters = DocumentMarkupModel.forDocument(editor.getDocument(), project, true).getAllHighlighters();
    for (RangeHighlighter highlighter : highlighters) {
      if (highlighter.isValid()) {
        addGutterIconRenderer(highlighter.getGutterIconRenderer(), highlighter.getStartOffset(), result);
      }
    }
    return ContainerUtil.concat(result.values());
  }

  @Override
  public PsiFile addFileToProject(@NotNull String relativePath, @NotNull String fileText) {
    assertInitialized();
    return addFileToProject(getTempDirPath(), relativePath, fileText);
  }

  protected PsiFile addFileToProject(@NotNull String rootPath, @NotNull String relativePath, @NotNull String fileText) {
    try {
      VirtualFile file = WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<VirtualFile, IOException>)() -> {
        try {
          VirtualFile f;
          if (myTempDirFixture instanceof LightTempDirTestFixtureImpl) {
            f = myTempDirFixture.createFile(relativePath, fileText);
          }
          else if (myProjectFixture instanceof HeavyIdeaTestFixture) {
            f = ((HeavyIdeaTestFixture)myProjectFixture).addFileToProject(rootPath, relativePath, fileText).getViewProvider()
              .getVirtualFile();
          }
          else {
            f = myTempDirFixture.createFile(relativePath, fileText);
          }

          prepareVirtualFile(f);

          return f;
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }
        finally {
          PsiManager.getInstance(getProject()).dropPsiCaches();
          IndexingTestUtil.waitUntilIndexesAreReady(getProject());
        }
      });
      return ReadAction.compute(() -> PsiManager.getInstance(getProject()).findFile(file));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public <T> void registerExtension(@NotNull ExtensionsArea area, @NotNull ExtensionPointName<T> epName, @NotNull T extension) {
    assertInitialized();
    area.getExtensionPoint(epName).registerExtension(extension, myProjectFixture.getTestRootDisposable());
  }

  @Override
  public @NotNull PsiManager getPsiManager() {
    return myPsiManager;
  }

  @Override
  public final @Nullable PsiManager getPsiManagerOrNull() {
    return myPsiManager;
  }

  @Override
  public LookupElement[] complete(@NotNull CompletionType type) {
    return getEditorTestFixture().complete(type);
  }

  @Override
  public LookupElement[] complete(@NotNull CompletionType type, int invocationCount) {
    assertInitialized();
    return getEditorTestFixture().complete(type, invocationCount);
  }

  @Override
  public LookupElement @Nullable [] completeBasic() {
    return getEditorTestFixture().completeBasic();
  }

  @Override
  public final @NotNull List<LookupElement> completeBasicAllCarets(@Nullable Character charToTypeIfOnlyOneOrNoCompletion,
                                                                   @Nullable Character charToTypeIfMultipleCompletions) {
    return getEditorTestFixture().completeBasicAllCarets(charToTypeIfOnlyOneOrNoCompletion, charToTypeIfMultipleCompletions);
  }

  @Override
  public final @NotNull List<LookupElement> completeBasicAllCarets(@Nullable Character charToTypeAfterCompletion) {
    return completeBasicAllCarets(charToTypeAfterCompletion, charToTypeAfterCompletion);
  }

  @Override
  public void saveText(@NotNull VirtualFile file, @NotNull String text) {
    try {
      WriteAction.runAndWait(() -> VfsUtil.saveText(file, text));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Override
  public LookupElement @Nullable [] getLookupElements() {
    return getEditorTestFixture().getLookupElements();
  }

  @Override
  public void checkResult(@NotNull String expectedText) {
    checkResult(expectedText, false);
  }

  @Override
  public void checkResult(@NotNull String expectedText, boolean stripTrailingSpaces) {
    IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
    if (policy != null) {
      policy.beforeCheckResult(getFile());
    }
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      EditorUtil.fillVirtualSpaceUntilCaret(getHostEditor());
      checkResult("TEXT", stripTrailingSpaces, SelectionAndCaretMarkupLoader.fromText(expectedText), getHostFile().getText());
    });
  }

  @Override
  public void checkResult(@NotNull String filePath, @NotNull String expectedText, boolean stripTrailingSpaces) {
    IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
    if (policy != null) {
      policy.beforeCheckResult(getFile());
    }
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      PsiFile psiFile = getFileToCheck(filePath);
      checkResult("TEXT", stripTrailingSpaces, SelectionAndCaretMarkupLoader.fromText(expectedText), psiFile.getText());
    });
  }

  @Override
  public void checkResultByFile(@NotNull String expectedFile) {
    checkResultByFile(expectedFile, false);
  }

  @Override
  public void checkResultByFile(@NotNull String expectedFile, boolean ignoreTrailingWhitespaces) {
    assertInitialized();
    ApplicationManager.getApplication().invokeAndWait(() -> checkResultByFile(expectedFile, getHostFile(), ignoreTrailingWhitespaces));
  }

  @Override
  public void checkResultByFile(@NotNull String filePath, @NotNull String expectedFile, boolean ignoreTrailingWhitespaces) {
    assertInitialized();
    ApplicationManager.getApplication()
      .invokeAndWait(() -> checkResultByFile(expectedFile, getFileToCheck(filePath), ignoreTrailingWhitespaces));
  }

  private PsiFile getFileToCheck(String filePath) {
    String path = filePath.replace(File.separatorChar, '/');
    VirtualFile copy = findFileInTempDir(path);
    assertNotNull("could not find results file " + path, copy);
    PsiFile psiFile = myPsiManager.findFile(copy);
    assertNotNull(copy.getPath(), psiFile);
    return psiFile;
  }

  @Override
  public void setUp() throws Exception {
    super.setUp();

    EdtTestUtil.runInEdtAndWait(() -> {
      myProjectFixture.setUp();
      myTempDirFixture.setUp();

      VirtualFile tempDir = myTempDirFixture.getFile("");
      assertNotNull(tempDir);
      HeavyPlatformTestCase.synchronizeTempDirVfs(tempDir);

      myPsiManager = PsiManagerEx.getInstanceEx(getProject());
      InspectionsKt.configureInspections(LocalInspectionTool.EMPTY_ARRAY, getProject(), myProjectFixture.getTestRootDisposable());

      new TestDaemonCodeAnalyzerImpl(getProject()).prepareForTest();

      DaemonCodeAnalyzerSettings.getInstance().setImportHintEnabled(false);
      ensureIndexesUpToDate(getProject());
      CodeStyle.setTemporarySettings(getProject(), CodeStyle.createTestSettings());

      IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
      if (policy != null) {
        policy.setUp(getProject(), getTestRootDisposable(), getTestDataPath());
      }
      AnActionEvent event = AnActionEvent.createFromDataContext("", null, DataContext.EMPTY_CONTEXT);
      ActionUtil.performAction(new EmptyAction(true), event);
    });

    for (Module module : ModuleManager.getInstance(getProject()).getModules()) {
      ModuleRootManager.getInstance(module).orderEntries().getAllLibrariesAndSdkClassesRoots(); // instantiate all VFPs
      // Facets may create virtual file pointers lazily on first root access (e.g. WebRoot/ConfigFile pointers).
      // Materialize them now so they belong to the tracker baseline instead of being reported as leaks: facets of
      // a reused light project are not disposed per-test (see LightPlatformTestCase project reuse).
      for (Facet<?> facet : FacetManager.getInstance(module).getAllFacets()) {
        if (facet instanceof FacetRootsProvider) {
          ((FacetRootsProvider)facet).getFacetRoots();
        }
      }
    }
    if (shouldTrackVirtualFilePointers()) {
      myVirtualFilePointerTracker = new VirtualFilePointerTracker();
    }
    myLibraryTableTracker = new LibraryTableTracker();

    IndexingTestUtil.waitUntilIndexesAreReady((getProject()));
  }

  protected boolean shouldTrackVirtualFilePointers() {
    return true;
  }

  @Override
  public void tearDown() throws Exception {
    // don't use method references here to make stack trace reading easier
    //noinspection Convert2MethodRef
    AtomicReference<ProjectRootManagerComponent> projectRootManagerComponentRef = new AtomicReference<>();
    RunAll.runAll(
      () -> EdtTestUtil.runInEdtAndWait(() -> {
        if (ApplicationManager.getApplication() == null) {
          return;
        }

        Project project;
        try {
          project = myProjectFixture.getProject();
        }
        catch (AssertionError | UninitializedPropertyAccessException ignore) {
          project = null;
        }

        if (project != null) {
          CodeStyle.dropTemporarySettings(project);
          // clear "show param info" delayed requests leaking project
          AutoPopupController autoPopupController = project.getServiceIfCreated(AutoPopupController.class);
          if (autoPopupController != null) {
            autoPopupController.cancelAllRequests();
          }
        }

        // return default value to avoid unnecessary save
        DaemonCodeAnalyzerSettings daemonCodeAnalyzerSettings =
          ApplicationManager.getApplication().getServiceIfCreated(DaemonCodeAnalyzerSettings.class);
        if (daemonCodeAnalyzerSettings != null) {
          daemonCodeAnalyzerSettings.setImportHintEnabled(true);
        }

        if (project != null) {
          closeOpenFiles();
          new TestDaemonCodeAnalyzerImpl(getProject()).cleanupAfterTest();
          // needed for myVirtualFilePointerTracker check below
          ((ProjectRootManagerImpl)ProjectRootManager.getInstance(project)).clearScopesCachesForModules();
          projectRootManagerComponentRef.set(
            ObjectUtils.tryCast(ProjectRootManager.getInstance(project), ProjectRootManagerComponent.class));
        }
      }),
      () -> {
        clearFileAndEditor();
        myPsiManager = null;
      },
      () -> disposeRootDisposable(),
      () -> EdtTestUtil.runInEdtAndWait(() -> myProjectFixture.tearDown()),
      () -> EdtTestUtil.runInEdtAndWait(() -> myTempDirFixture.tearDown()),
      () -> super.tearDown(),
      () -> {
        // Even ProjectRootManagerComponent is a project service implementing Disposable, it might be not disposed in test light projects.
        // Virtual file pointers could be created too late - during `myProjectFixture.tearDown()` - on
        // `fixture.getTestRootDisposable()` disposing or on project files cleanup.
        // Need to dispose virtual file pointers after that moment.
        // It wouldn't be needed if `ProjectRootManagerComponent.dispose()` would get called in tests, like in production.
        ProjectRootManagerComponent projectRootManagerComponent = projectRootManagerComponentRef.getAndSet(null);
        if (projectRootManagerComponent != null) {
          projectRootManagerComponent.disposeVirtualFilePointersAfterTest();
        }
        if (myVirtualFilePointerTracker != null) {
          myVirtualFilePointerTracker.assertPointersAreDisposed();
        }
      },
      () -> {
        if (myLibraryTableTracker != null) {
          myLibraryTableTracker.assertDisposed();
        }
      }
    );
  }

  private void closeOpenFiles() {
    Project project = getProject();
    if (project == null) {
      return;
    }

    LookupManager.hideActiveLookup(project);
    EditorTestUtil.closeAllFilesAndClearEditorHistory(project);
  }

  private PsiFile @NotNull [] configureByFilesInner(String @NotNull ... filePaths) {
    assertInitialized();
    clearFileAndEditor();
    myAllPsiFiles = new PsiFile[filePaths.length];
    for (int i = filePaths.length - 1; i >= 0; i--) {
      myAllPsiFiles[i] = configureByFileInner(filePaths[i]);
      if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteAccessAllowed()) {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      }
    }
    return myAllPsiFiles;
  }

  @Override
  public PsiFile configureByFile(@NotNull String file) {
    configureByFilesInner(file);
    return getFile();
  }

  @Override
  public PsiFile @NotNull [] configureByFiles(String @NotNull ... files) {
    return configureByFilesInner(files);
  }

  @Override
  public PsiFile configureByText(@NotNull FileType fileType, @NotNull String text) {
    assertInitialized();
    String extension = fileType.getDefaultExtension();
    associateExtensionTemporarily(fileType, extension, getTestRootDisposable());
    String fileName = "aaa." + extension;
    return configureByText(fileName, text);
  }

  public static void associateExtensionTemporarily(@NotNull FileType fileType,
                                                   @NotNull String extension,
                                                   @NotNull Disposable parentDisposable) {
    FileTypeManager fileTypeManager = FileTypeManager.getInstance();
    var defaultFileType = fileTypeManager.getFileTypeByExtension(extension);
    if (!fileType.equals(defaultFileType)) {
      WriteAction.runAndWait(() -> {
        fileTypeManager.associateExtension(fileType, extension);
        IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects();
      });
      Disposer.register(parentDisposable, () -> {
        WriteAction.runAndWait(() -> {
          fileTypeManager.removeAssociatedExtension(fileType, extension);
          if (defaultFileType != UnknownFileType.INSTANCE) {
            fileTypeManager.associateExtension(defaultFileType, extension);
          }
          IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects();
        });
      });
    }
  }

  @Override
  public PsiFile configureByText(@NotNull String fileName, @NotNull String text) {
    assertInitialized();
    VirtualFile vFile = createFile(fileName, text);
    return configureInner(vFile, SelectionAndCaretMarkupLoader.fromFile(vFile));
  }

  @Override
  public VirtualFile createFile(@NotNull String fileName, @NotNull String text) {
    assertInitialized();
    try {
      VirtualFile createdFile = WriteCommandAction.writeCommandAction(getProject()).compute(() -> {
        VirtualFile file;
        if (myTempDirFixture instanceof LightTempDirTestFixtureImpl) {
          VirtualFile root = LightPlatformTestCase.getSourceRoot();
          root.refresh(false, false);
          file = root.findOrCreateChildData(this, fileName);
          assertNotNull(fileName + " not found in " + root.getPath(), file);
        }
        else if (myTempDirFixture instanceof TempDirTestFixtureImpl) {
          Path tempFile = ((TempDirTestFixtureImpl)myTempDirFixture).createTempFile(fileName);
          file = StandardFileSystems.local().refreshAndFindFileByPath(FileUtil.toSystemIndependentName(tempFile.toString()));
          assertNotNull(tempFile + " not found", file);
        }
        else {
          file = StandardFileSystems.local().refreshAndFindFileByPath(new File(getTempDirPath(), fileName).getAbsolutePath());
          assertNotNull(fileName + " not found in " + getTempDirPath(), file);
        }

        prepareVirtualFile(file);

        Document document = FileDocumentManager.getInstance().getCachedDocument(file);
        if (document != null) {
          PsiDocumentManager.getInstance(getProject()).doPostponedOperationsAndUnblockDocument(document);
          FileDocumentManager.getInstance().saveDocument(document);
        }

        VfsUtil.saveText(file, text);
        return file;
      });

      IndexingTestUtil.waitUntilIndexesAreReady(getProject());
      return createdFile;
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Override
  public Document getDocument(@NotNull PsiFile file) {
    assertInitialized();
    return PsiDocumentManager.getInstance(getProject()).getDocument(file);
  }

  private PsiFile configureByFileInner(@NotNull String filePath) {
    assertInitialized();
    VirtualFile file = copyFileToProject(filePath);
    return configureByFileInner(file);
  }

  @Override
  public PsiFile configureFromTempProjectFile(@NotNull String filePath) {
    VirtualFile fileInTempDir = findFileInTempDir(filePath);
    if (fileInTempDir == null) {
      throw new IllegalArgumentException("Could not find file in temp dir: " + filePath);
    }
    return configureByFileInner(fileInTempDir);
  }

  @Override
  public void configureFromExistingVirtualFile(@NotNull VirtualFile virtualFile) {
    configureByFileInner(virtualFile);
  }

  private PsiFile configureByFileInner(@NotNull VirtualFile copy) {
    return configureInner(copy, SelectionAndCaretMarkupLoader.fromFile(copy));
  }

  private PsiFile configureInner(@NotNull VirtualFile copy, @NotNull SelectionAndCaretMarkupLoader loader) {
    assertInitialized();

    ApplicationManager.getApplication().invokeAndWait(() -> {
      if (!copy.getFileType().isBinary()) {
        switch (mySelectionAndCaretMarkupApplyPolicy) {
          case UPDATE_FILE_AND_KEEP_DOCUMENT_CLEAN -> {
            try {
              ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, IOException>)() -> {
                byte[] newBytes = loader.newFileText.getBytes(copy.getCharset());
                if (copy.getFileSystem() instanceof ArchiveFileSystem) {
                  assertArrayEquals("Cannot modify file on read-only archive file system: " + copy.getPath(), copy.contentsToByteArray(),
                                    newBytes);
                }
                else {
                  copy.setBinaryContent(newBytes);
                }
                return null;
              });
            }
            catch (IOException e) {
              throw new RuntimeException(e);
            }
          }
          case UPDATE_DOCUMENT_AND_LEAVE_IT_DIRTY -> {
            Document document = FileDocumentManager.getInstance().getDocument(copy);
            if (document == null) {
              throw new IllegalStateException("Document not found: " + copy);
            }
            WriteAction.runAndWait(() -> {
              String newText = loader.newDocumentText;
              if (copy.getFileSystem() instanceof ArchiveFileSystem) {
                assertEquals("Cannot modify file on read-only archive file system: " + copy.getPath(), document.getText(), newText);
              }
              else {
                document.setText(newText);
              }
            });
          }
          default -> throw new IllegalArgumentException(String.valueOf(mySelectionAndCaretMarkupApplyPolicy));
        }
      }

      createAndSetEditor(copy);
      if (editor == null) {
        fail("editor couldn't be created for: " + copy.getPath() + ", use copyFileToProject() instead of configureByFile()");
      }

      EditorTestUtil.setCaretsAndSelection(editor, loader.caretState);

      Module module = getModule();
      if (module != null) {
        FacetManager facetManager = FacetManager.getInstance(module);
        for (Facet<?> facet : facetManager.getAllFacets()) {
          facetManager.facetConfigurationChanged(facet);
        }
      }
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();

      IndexingTestUtil.waitUntilIndexesAreReady(getProject());
      if (caresAboutInjection) {
        setupEditorForInjectedLanguage();
      }

      IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
      if (policy != null) {
        policy.testFileConfigured(getFile());
      }
    });

    return getFile();
  }

  protected void prepareVirtualFile(@NotNull VirtualFile file) {
  }

  private void setupEditorForInjectedLanguage() {
    Editor editor = InjectedLanguageUtil.getEditorForInjectedLanguageNoCommit(this.editor, getFile());
    if (editor instanceof EditorWindow) {
      setFileAndEditor(((EditorWindow)editor).getInjectedFile().getViewProvider().getVirtualFile(), editor);
    }
  }

  @Override
  public VirtualFile findFileInTempDir(@NotNull String filePath) {
    if (myTempDirFixture instanceof LightTempDirTestFixtureImpl) {
      return myTempDirFixture.getFile(filePath);
    }
    String fullPath = getTempDirPath() + "/" + filePath;

    VirtualFile copy = StandardFileSystems.local().refreshAndFindFileByPath(fullPath.replace(File.separatorChar, '/'));
    assertNotNull("file " + fullPath + " not found", copy);
    VfsTestUtil.assertFilePathEndsWithCaseSensitivePath(copy, filePath);
    return copy;
  }

  protected @NotNull Editor createEditor(@NotNull VirtualFile file) {
    Project project = getProject();
    FileEditorManager fileEditorManager = FileEditorManager.getInstance(project);
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();

    Editor editor = fileEditorManager.openTextEditor(new OpenFileDescriptor(project, file), false);
    // to make UIUtil.hasFocus return true to make ShowAutoImportPass.showImports work
    UIUtil.markAsFocused(editor.getContentComponent(), true);
    DaemonCodeAnalyzerEx.getInstanceEx(project).restart("CodeInsightTestFixtureImpl.createEditor");
    return editor;
  }

  private long collectAndCheckHighlighting(boolean checkWarnings,
                                           boolean checkInfos,
                                           boolean checkWeakWarnings,
                                           boolean ignoreExtraHighlighting) {
    if (editor == null) {
      throw new IllegalStateException("Fixture is not configured. Call something like configureByFile() or configureByText()");
    }
    ExpectedHighlightingData data = ReadAction.computeBlocking(() -> new ExpectedHighlightingData(
      editor.getDocument(), checkWarnings, checkWeakWarnings, checkInfos, ignoreExtraHighlighting));
    data.init();
    return collectAndCheckHighlighting(data);
  }

  private PsiFile getHostFile() {
    VirtualFile hostVFile = myVirtualFile instanceof VirtualFileWindow ? ((VirtualFileWindow)myVirtualFile).getDelegate() : myVirtualFile;
    return ReadAction.compute(() -> PsiManager.getInstance(getProject()).findFile(hostVFile));
  }

  public long collectAndCheckHighlighting(@NotNull ExpectedHighlightingData data) {
    Project project = getProject();
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(project).commitAllDocuments());
    PsiFileImpl file = (PsiFileImpl)getHostFile();
    FileElement hardRefToFileElement = ReadAction.computeBlocking(() -> file.calcTreeElement());//to load text

    // to load AST for changed files before it's prohibited by "fileTreeAccessFilter"
    ensureIndexesUpToDate(project);

    long start = System.currentTimeMillis();
    VirtualFileFilter fileTreeAccessFilter = myVirtualFileFilter;
    Disposable disposable = Disposer.newDisposable();
    if (fileTreeAccessFilter != null) {
      PsiManagerEx.getInstanceEx(project).setAssertOnFileLoadingFilter(fileTreeAccessFilter, disposable);
    }

    //    ProfilingUtil.startCPUProfiling();
    List<HighlightInfo> infos;
    try {
      infos = doHighlighting();
      infos = removeDuplicatedRangesForInjected(infos);
    }
    finally {
      Disposer.dispose(disposable);
    }
    //    ProfilingUtil.captureCPUSnapshot("testing");
    long elapsed = System.currentTimeMillis() - start;

    data.checkResult(file, infos, file.getText());
    if (data.hasLineMarkers()) {
      Document document = getDocument(getFile());
      data.checkLineMarkers(file, LineMarkersPass.getDisplayedLineMarkers(document, getProject()), document.getText());
    }
    Reference.reachabilityFence(hardRefToFileElement);
    return elapsed;
  }

  /**
   * Sets filter to check for which files AST loading is forbidden in {@link #collectAndCheckHighlighting(ExpectedHighlightingData)} method.
   * <p>
   * Other testing methods are not affected,
   * consider using {@link PsiManagerEx#setAssertOnFileLoadingFilter(VirtualFileFilter, Disposable)}.
   * <p>
   * Files loaded with <b>configure*</b> methods (which are called, e.g., from {@link #testHighlighting(String...)}) won't be checked
   * because their AST will be loaded before setting filter. Use {@link #copyFileToProject(String)} and similar methods.
   * <p>
   * Use {@link #allowTreeAccessForAllFiles()} to restore default behaviour.
   * </p>
   */
  public void setVirtualFileFilter(@Nullable VirtualFileFilter filter) {
    myVirtualFileFilter = filter;
  }

  @Override
  public @NotNull @Unmodifiable List<HighlightInfo> doHighlighting() {
    return getEditorTestFixture().doHighlighting(myAllowDirt, myReadEditorMarkupModel);
  }

  @Override
  public @NotNull @Unmodifiable List<HighlightInfo> doHighlighting(@NotNull HighlightSeverity minimalSeverity) {
    return ContainerUtil.filter(doHighlighting(), info -> info.getSeverity().compareTo(minimalSeverity) >= 0);
  }

  @Override
  public @NotNull String getTestDataPath() {
    return myTestDataPath;
  }

  @Override
  public void setTestDataPath(@NotNull String dataPath) {
    myTestDataPath = dataPath;
    if (BazelTestUtil.isUnderBazelTest() && !dataPath.isEmpty()) {
      VfsRootAccess.allowRootAccess(getTestRootDisposable(), Paths.get(dataPath).toAbsolutePath().toString());
    }
  }

  @Override
  public final Project getProject() {
    return myProjectFixture.getProject();
  }

  @Override
  public Module getModule() {
    return myProjectFixture.getModule();
  }

  @Override
  public Editor getEditor() {
    reacquireInvalidInjectedEditor();
    return editor;
  }

  @Override
  public int getCaretOffset() {
    return editor.getCaretModel().getOffset();
  }

  @Override
  public PsiFile getFile() {
    reacquireInvalidInjectedEditor();
    return myVirtualFile != null ? ReadAction.compute(() -> PsiManager.getInstance(getProject()).findFile(myVirtualFile)) : null;
  }

  @Override
  public void allowTreeAccessForAllFiles() {
    myVirtualFileFilter = VirtualFileFilter.NONE;
  }

  private void checkResultByFile(@NotNull String expectedFile, @NotNull PsiFile originalFile, boolean stripTrailingSpaces) {
    IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
    if (policy != null) {
      policy.beforeCheckResult(getFile());
    }
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    if (!stripTrailingSpaces) {
      EditorUtil.fillVirtualSpaceUntilCaret(getHostEditor());
    }

    String psiFileText = originalFile.getText();
    String path = getTestDataPath() + "/" + expectedFile;
    VirtualFile virtualFile = VirtualFileUtil.refreshAndFindVirtualFile(Paths.get(path));
    assert virtualFile != null : "File not found: " + path;
    checkResult(expectedFile, stripTrailingSpaces, SelectionAndCaretMarkupLoader.fromFile(virtualFile), psiFileText);
  }

  private void checkResult(@NotNull String expectedFile,
                           boolean stripTrailingSpaces,
                           @NotNull SelectionAndCaretMarkupLoader loader,
                           @NotNull String actualDocumentText) {
    assertInitialized();
    Project project = getProject();
    Editor editor = getEditor();
    if (editor != null) {
      editor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
    }

    UsefulTestCase.doPostponedFormatting(getProject());
    if (stripTrailingSpaces) {
      actualDocumentText = stripTrailingSpaces(actualDocumentText);
    }

    PsiDocumentManager.getInstance(project).commitAllDocuments();

    String expectedText = loader.newDocumentText;
    if (stripTrailingSpaces) {
      expectedText = stripTrailingSpaces(expectedText);
    }

    actualDocumentText = StringUtil.convertLineSeparators(actualDocumentText);

    if (!Objects.equals(expectedText, actualDocumentText)) {
      if (loader.filePath == null) {
        throw new FileComparisonFailedError(expectedFile, expectedText, actualDocumentText, null);
      }

      if (loader.caretState.hasExplicitCaret()) {
        int offset = editor.getCaretModel().getOffset();
        if (offset > -1) {
          if (offset > actualDocumentText.length()) actualDocumentText += StringUtil.repeat(" ", offset - actualDocumentText.length());
          actualDocumentText = new StringBuilder(actualDocumentText).insert(offset, "<caret>").toString();
        }
        expectedText = loader.newDocumentText;
        if (stripTrailingSpaces) {
          expectedText = stripTrailingSpaces(expectedText);
        }
      }
      throw new FileComparisonFailedError(expectedFile, expectedText, actualDocumentText, loader.filePath);
    }

    EditorTestUtil.verifyCaretAndSelectionState(editor, loader.caretState, expectedFile, loader.filePath);
  }

  private @NotNull String stripTrailingSpaces(@NotNull String actualText) {
    Document document = EditorFactory.getInstance().createDocument(actualText);
    ((DocumentImpl)document).stripTrailingSpaces(getProject());
    actualText = document.getText();
    return actualText;
  }

  public void canChangeDocumentDuringHighlighting(boolean canI) {
    myAllowDirt = canI;
  }

  public @NotNull String getFoldingDescription(boolean withCollapseStatus, boolean withCaretLocation) {
    return getFoldingDescription(withCollapseStatus, withCaretLocation, null);
  }

  /**
   * @param timeout timeout for building foldings, or {@code null} to use the default timeout
   */
  public @NotNull String getFoldingDescription(boolean withCollapseStatus, boolean withCaretLocation, @Nullable Duration timeout) {
    Editor topEditor = getHostEditor();
    return EdtTestUtil.runInEdtAndGet(() -> {
      IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
      if (policy != null) {
        policy.waitForHighlighting(getProject(), topEditor);
      }
      EditorTestUtil.buildInitialFoldingsInBackground(topEditor, timeout);
      return getFoldingData(topEditor, withCollapseStatus, withCaretLocation);
    });
  }

  public static @NotNull String getFoldingData(@NotNull Editor topEditor, boolean withCollapseStatus, boolean withCaretLocation) {
    int caretOffset = withCaretLocation ? topEditor.getCaretModel().getOffset() : -1;
    return getTagsFromSegments(topEditor.getDocument().getText(),
                               Arrays.asList(topEditor.getFoldingModel().getAllFoldRegions()),
                               FOLD,
                               caretOffset,
                               foldRegion -> "text='" + foldRegion.getPlaceholderText() + "'"
                                             + (withCollapseStatus ? " expand='" + foldRegion.isExpanded() + "'" : ""));
  }

  public static @NotNull <T extends Segment> String getTagsFromSegments(@NotNull String text,
                                                                        @NotNull Collection<? extends T> segments,
                                                                        @NotNull String tagName,
                                                                        @Nullable Function<? super T, String> attrCalculator) {
    return getTagsFromSegments(text, segments, tagName, -1, attrCalculator);
  }

  public static @NotNull <T extends Segment> String getTagsFromSegments(@NotNull String text,
                                                                        @NotNull Collection<? extends T> segments,
                                                                        @NotNull String tagName,
                                                                        int caretLocationOffset,
                                                                        @Nullable Function<? super T, String> attrCalculator) {
    List<Border> segs =
      segments.stream()
        .flatMap(region -> Stream.of(
          new Border(true, region.getStartOffset(), attrCalculator == null ? null : attrCalculator.fun(region), tagName),
          new Border(false, region.getEndOffset(), "", tagName)))
        .toList();
    List<Border> caret = caretLocationOffset == -1 ? List.of() : List.of(new Border(true, caretLocationOffset, null, "caret"));
    Collection<Border> borders = ContainerUtil.sorted(ContainerUtil.concat(segs, caret), Comparator.comparingInt(Border::offset)
      .thenComparing(b -> ObjectUtils.notNull(b.text(), "")).reversed());
    StringBuilder result = new StringBuilder(text);
    for (Border border : borders) {
      StringBuilder info = new StringBuilder();
      info.append('<');
      if (border.isLeftBorder) {
        info.append(border.tagName);
        if (border.text != null) {
          info.append(' ').append(border.text);
        }
      }
      else {
        info.append('/').append(border.tagName);
      }
      info.append('>');
      result.insert(border.offset, info);
    }
    return result.toString();
  }

  private record Border(boolean isLeftBorder, int offset, @Nullable String text, @NotNull String tagName) {
  }

  private void testFoldingRegions(@NotNull String verificationFileName,
                                  @Nullable String destinationFileName,
                                  boolean doCheckCollapseStatus) {
    testFoldingRegions(verificationFileName, destinationFileName, doCheckCollapseStatus, null);
  }

  private void testFoldingRegions(@NotNull String verificationFileName,
                                  @Nullable String destinationFileName,
                                  boolean doCheckCollapseStatus,
                                  @Nullable Duration timeout) {
    String expectedContent;
    File verificationFile;
    try {
      verificationFile = new File(verificationFileName);
      expectedContent = FileUtil.loadFile(verificationFile);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
    assertNotNull(expectedContent);

    expectedContent = StringUtil.replace(expectedContent, "\r", "");
    String cleanContent = removeFoldingMarkers(expectedContent);
    if (destinationFileName == null) {
      String fileName = PathUtil.getFileName(verificationFileName);
      configureByText(fileName, cleanContent);
    }
    else {
      try {
        @SuppressWarnings("ConstantConditions") String tempDirPrefix = myTempDirFixture.getFile("").getUrl();

        // if destination (as a URL) points to a file inside the temp dir, then create it there
        if (destinationFileName.startsWith(tempDirPrefix)) {
          VirtualFile file = myTempDirFixture.createFile(destinationFileName.substring(tempDirPrefix.length()), cleanContent);
          assertNotNull(file);
          configureFromExistingVirtualFile(file);
        }
        else {
          FileUtil.writeToFile(new File(destinationFileName), cleanContent);
          VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(destinationFileName);
          assertNotNull(file);
          configureFromExistingVirtualFile(file);
        }
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    }
    boolean wasCaretTagFoundInTestFile = ReadAction.compute(() -> editor.getCaretModel().getOffset() != 0);
    final String actual = getFoldingDescription(doCheckCollapseStatus, wasCaretTagFoundInTestFile, timeout);
    if (!expectedContent.equals(actual)) {
      throw new FileComparisonFailedError(verificationFile.getName(), expectedContent, actual, verificationFile.getPath());
    }
  }

  public static @NotNull String removeFoldingMarkers(String expectedContent) {
    return expectedContent.replaceAll("<" + FOLD + "\\stext='[^']*'(\\sexpand='[^']*')*>", "")
      .replace("</" + FOLD + ">", "");
  }

  @Override
  public void testFoldingWithCollapseStatus(@NotNull String verificationFileName) {
    testFoldingRegions(verificationFileName, null, true);
  }

  @Override
  public void testFoldingWithCollapseStatus(@NotNull String verificationFileName, @Nullable String destinationFileName) {
    testFoldingRegions(verificationFileName, destinationFileName, true);
  }

  /**
   * @param timeout timeout for building foldings, or {@code null} to use the default timeout
   */
  public void testFoldingWithCollapseStatus(@NotNull String verificationFileName, @Nullable String destinationFileName, @NotNull Duration timeout) {
    testFoldingRegions(verificationFileName, destinationFileName, true, timeout);
  }

  @Override
  public void testFolding(@NotNull String verificationFileName) {
    testFoldingRegions(verificationFileName, null, false);
  }

  public static void runWithRainbowEnabled(boolean isRainbowOn, @NotNull Runnable runnable) {
    EditorColorsScheme globalScheme = EditorColorsManager.getInstance().getGlobalScheme();
    boolean isRainbowOnInScheme = RainbowHighlighter.isRainbowEnabled(globalScheme, null);
    try {
      RainbowHighlighter.setRainbowEnabled(globalScheme, null, isRainbowOn);
      runnable.run();
    }
    finally {
      RainbowHighlighter.setRainbowEnabled(globalScheme, null, isRainbowOnInScheme);
    }
  }

  @Override
  public void testRainbow(@NotNull String fileName, @NotNull String text, boolean isRainbowOn, boolean withColor) {
    runWithRainbowEnabled(isRainbowOn, () -> {
      String RB_PREFIF = "TEMP::RAINBOW_TEMP_";
      configureByText(fileName, text.replaceAll("<" + RAINBOW + "(\\scolor='[^']*')?>", "").replace("</" + RAINBOW + ">", ""));

      List<HighlightInfo> highlighting = ContainerUtil.filter(doHighlighting(), info -> info.type == RainbowHighlighter.RAINBOW_ELEMENT);
      assertEquals(text, getTagsFromSegments(editor.getDocument().getText(), highlighting, RAINBOW, highlightInfo -> {
        if (!withColor) {
          return null;
        }

        TextAttributesKey rb_key = highlightInfo.forcedTextAttributesKey;
        if (rb_key != null) {
          String name = rb_key.getExternalName();
          if (name.startsWith(RB_PREFIF)) {
            // Temp-rainbow key approach (current)
            int color = 0xff000001 + Integer.parseInt(name.substring(RB_PREFIF.length()));
            return "color='" + Integer.toHexString(color) + "'";
          }
        }

        // Fg-attributes approach (obsolete, but alternative)
        TextAttributes attributes = highlightInfo.getTextAttributes(null, null);
        String color = attributes == null ? "null"
                                          : attributes.getForegroundColor() == null
                                            ? "null"
                                            : Integer.toHexString(attributes.getForegroundColor().getRGB());
        return "color='" + color + "'";
      }));
    });
  }

  @Override
  public void testInlays() {
    InlayHintsChecker checker = new InlayHintsChecker(this);
    try {
      checker.setUp();
      checker.checkParameterHints();
    }
    finally {
      checker.tearDown();
    }
  }

  @Override
  public void testInlays(@NotNull java.util.function.Function<? super Inlay<?>, String> inlayPresenter,
                         Predicate<? super Inlay<?>> inlayFilter) {
    InlayHintsChecker checker = new InlayHintsChecker(this);
    try {
      checker.setUp();
      checker.checkInlays(inlayPresenter::apply, inlayFilter::test);
    }
    finally {
      checker.tearDown();
    }
  }

  @Override
  public void checkResultWithInlays(String text) {
    Document checkDocument = new DocumentImpl(text);
    InlayHintsChecker checker = new InlayHintsChecker(this);
    CaretAndInlaysInfo inlaysAndCaretInfo = checker.extractInlaysAndCaretInfo(checkDocument);
    checkResult(checkDocument.getText());
    checker.verifyInlaysAndCaretInfo(inlaysAndCaretInfo, text);
  }

  @Override
  public void assertPreferredCompletionItems(int selected, String @NotNull ... expected) {
    getEditorTestFixture().assertPreferredCompletionItems(selected, expected);
  }

  @Override
  public void testStructureView(@NotNull Consumer<? super StructureViewComponent> consumer) {
    assertNotNull("configure first", myVirtualFile);

    FileEditor fileEditor = FileEditorManager.getInstance(getProject()).getSelectedEditor(myVirtualFile);
    assertNotNull("editor not opened for " + myVirtualFile, myVirtualFile);

    StructureViewBuilder builder = LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(getFile());
    assertNotNull("no builder for " + myVirtualFile, builder);

    StructureViewComponent component = null;
    try {
      component = (StructureViewComponent)builder.createStructureView(fileEditor, getProject());
      PlatformTestUtil.waitForPromise(component.rebuildAndUpdate());
      consumer.consume(component);
    }
    finally {
      if (component != null) Disposer.dispose(component);
    }
  }

  @Override
  public void setCaresAboutInjection(boolean caresAboutInjection) {
    this.caresAboutInjection = caresAboutInjection;
  }

  @Override
  public void setReadEditorMarkupModel(boolean readEditorMarkupModel) {
    myReadEditorMarkupModel = readEditorMarkupModel;
  }

  @Override
  public LookupImpl getLookup() {
    return getEditorTestFixture().getLookup();
  }

  @Override
  public @NotNull List<Object> getGotoClassResults(@NotNull String pattern,
                                                   boolean searchEverywhere,
                                                   @Nullable PsiElement contextForSorting) {
    SearchEverywhereContributor<Object> contributor = createMockClassSearchEverywhereContributor(searchEverywhere);
    ArrayList<Object> results = new ArrayList<>();
    contributor.fetchElements(pattern, new MockProgressIndicator(), new CommonProcessors.CollectProcessor<>(results));
    return results;
  }

  @Override
  public @NotNull List<Object> getGotoSymbolResults(@NotNull String pattern,
                                                    boolean searchEverywhere,
                                                    @Nullable PsiElement contextForSorting) {
    SearchEverywhereContributor<Object> contributor = createMockSymbolSearchEverywhereContributor(searchEverywhere);
    ArrayList<Object> results = new ArrayList<>();
    contributor.fetchElements(pattern, new MockProgressIndicator(), new CommonProcessors.CollectProcessor<>(results));
    return results;
  }

  @Override
  public @NotNull @Unmodifiable List<Crumb> getBreadcrumbsAtCaret() {
    return getEditorTestFixture().getBreadcrumbsAtCaret();
  }

  @Override
  public @Nullable String getParameterInfoAtCaret() {
    var disposable = Disposer.newDisposable();
    var hintFixture = new EditorHintFixture(disposable);
    try {
      IndexingTestUtil.waitUntilIndexesAreReady(getProject());
      performEditorAction(IdeActions.ACTION_EDITOR_SHOW_PARAMETER_INFO);
      for (int i = 0; i < 10; i++) {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      }
      var hintText = hintFixture.getCurrentHintText();
      if (hintText == null) return null;
      hintText = hintText
        .replaceAll("<style>[^<]*</style>\\s*", "")
        .replaceAll("</?span[^>]*>|</?html>", "")
        .replaceAll("&#32;|&nbsp;", " ");

      var lines = new ArrayList<>(StringUtil.split(hintText, "\n-\n"));
      lines.sort(Comparator.comparing(line -> {
        if (line.startsWith("[")) {
          return "!" + line;
        }
        else if (line.startsWith("<mismatched>")) {
          return "~" + line;
        }
        else {
          return line;
        }
      }));
      return StringUtil.join(lines, "\n-\n");
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  private SearchEverywhereContributor<Object> createMockClassSearchEverywhereContributor(boolean everywhere) {
    DataContext dataContext = SimpleDataContext.getProjectContext(getProject());
    AnActionEvent event = AnActionEvent.createFromDataContext(ActionPlaces.UNKNOWN, null, dataContext);
    ClassSearchEverywhereContributor contributor = ReadAction.computeBlocking(() -> new ClassSearchEverywhereContributor(event) {{
      myScopeDescriptor = new ScopeDescriptor(FindSymbolParameters.searchScopeFor(myProject, everywhere));
    }});
    Disposer.register(getProjectDisposable(), contributor);
    return contributor;
  }

  private SearchEverywhereContributor<Object> createMockSymbolSearchEverywhereContributor(boolean everywhere) {
    DataContext dataContext = SimpleDataContext.getProjectContext(getProject());
    AnActionEvent event = AnActionEvent.createFromDataContext(ActionPlaces.UNKNOWN, null, dataContext);
    SymbolSearchEverywhereContributor contributor = ReadAction.computeBlocking(() -> new SymbolSearchEverywhereContributor(event) {{
      myScopeDescriptor = new ScopeDescriptor(FindSymbolParameters.searchScopeFor(myProject, everywhere));
    }});
    Disposer.register(getProjectDisposable(), contributor);
    return contributor;
  }

  protected void bringRealEditorBack() {
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    if (editor instanceof EditorWindow) {
      Document document = ((DocumentWindow)editor.getDocument()).getDelegate();
      setFileAndEditor(FileDocumentManager.getInstance().getFile(document), ((EditorWindow)editor).getDelegate());
    }
  }

  /**
   * Assert that the intention {@code action} is available on currently configured file/editor and invoke it.
   */
  public static void invokeIntention(@NotNull IntentionAction action, @NotNull PsiFile file, @NotNull Editor editor) {
    // Test that action will automatically clear the read-only attribute if modification is necessary.
    // If your test fails due to this, make sure that your quick-fix/intention
    // overrides "getElementToMakeWritable" or has the following line:
    // if (!FileModificationService.getInstance().prepareFileForWrite(file)) return;
    Project project = file.getProject();
    VirtualFile vFile = requireNonNull(InjectedLanguageManager.getInstance(project).getTopLevelFile(file)).getVirtualFile();
    withReadOnlyFile(vFile, project, () -> {
      try {
        CompletableFuture<Void> barrier = new CompletableFuture<>();
        ApplicationManager.getApplication().invokeLater(() -> {
          try {
            //PsiFile may be invalidated by any WA executed in between -> needs to be re-resolved
            // (Resolve through the editor to preserve the language-specific PSI at the caret in template files)
            PsiFile currentFile = requireNonNull(PsiUtilBase.getPsiFileInEditor(editor, project));
            boolean executed = ShowIntentionActionsHandler.chooseActionAndInvoke(currentFile, editor, action, action.getText());
            if (!executed) {
              boolean available = action.isAvailable(project, editor, currentFile);
              fail("Quick fix '" + action.getText() + "' (" + action.getClass() + ")" +
                   " hasn't executed. isAvailable()=" + available);
            }
          }
          catch (StubTextInconsistencyException e) {
            PsiTestUtil.compareStubTexts(e);
          }
          finally {
            // FIFO barrier: completes after every runnable that the intention queued with Application.invokeLater. Relies on:
            // - NonBlockingFlushQueue runs runnables with the same metadata (modality state, write-intent flag) in scheduling order;
            // - Application.invokeLater on the EDT schedules with the current modality state and the write-intent flag.
            ApplicationManager.getApplication().invokeLater(() -> barrier.complete(null));
          }
        });
        PlatformTestUtil.waitForFuture(barrier);
        checkPsiTextConsistency(project, vFile);
      }
      catch (AssertionError e) {
        ExceptionUtil.rethrowUnchecked(ExceptionUtil.getRootCause(e));
        throw e;
      }
    });
  }

  /**
   * Make the given file read-only and execute the given action, afterwards make file writable again
   *
   * @return whether the action has made the file writable itself
   */
  public static boolean withReadOnlyFile(VirtualFile vFile, Project project, Runnable action) {
    if (PlatformUtils.isFleetBackend() && vFile.getFileSystem().isReadOnly()) {
      action.run();
      return false;
    }
    boolean writable;
    ReadonlyStatusHandlerImpl handler = (ReadonlyStatusHandlerImpl)ReadonlyStatusHandler.getInstance(project);
    setReadOnly(vFile, true);
    handler.setClearReadOnlyInTests(true);
    try {
      action.run();
    }
    finally {
      writable = vFile.isWritable();
      handler.setClearReadOnlyInTests(false);
      setReadOnly(vFile, false);
    }
    return writable;
  }

  private static void checkPsiTextConsistency(@NotNull Project project, @NotNull VirtualFile vFile) {
    PsiFile topLevelPsi = vFile.isValid() ? PsiManager.getInstance(project).findFile(vFile) : null;
    if (topLevelPsi != null) {
      if (Registry.is("ide.check.structural.psi.text.consistency.in.tests")) {
        PsiTestUtil.checkPsiStructureWithCommit(topLevelPsi, PsiTestUtil::checkPsiMatchesTextIgnoringNonCode);
      }
      else {
        PsiTestUtil.checkStubsMatchText(topLevelPsi);
      }
    }
  }

  private static void setReadOnly(VirtualFile vFile, boolean readOnlyStatus) {
    try {
      WriteAction.runAndWait(() -> ReadOnlyAttributeUtil.setReadOnlyAttribute(vFile, readOnlyStatus));
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public @NotNull String getUsageViewTreeTextRepresentation(@NotNull UsageViewImpl usageView) {
    Disposer.register(getTestRootDisposable(), usageView);
    Ref<String> ref = new Ref<>();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      usageView.expandAll();
      ref.set(TreeNodeTester.forNode(usageView.getRoot()).withPresenter(usageView::getNodeText).constructTextRepresentation());
    });
    return ref.get();
  }

  private static final class SelectionAndCaretMarkupLoader {
    private final String filePath;
    private final String newFileText;
    private final String newDocumentText;
    private final EditorCaretTestUtil.CaretAndSelectionState caretState;

    private SelectionAndCaretMarkupLoader(@NotNull String fileText, @NotNull String documentText, String filePath) {
      this.filePath = filePath;
      Document document = EditorFactory.getInstance().createDocument(documentText);

      caretState = EditorTestUtil.extractCaretAndSelectionMarkers(document);
      newDocumentText = document.getText();

      //It is a special hack because in notebooks text of document != fileText
      Document fileDocument = EditorFactory.getInstance().createDocument(fileText);
      EditorTestUtil.extractCaretAndSelectionMarkers(fileDocument);
      newFileText = fileDocument.getText();
    }

    private static @NotNull SelectionAndCaretMarkupLoader fromFile(@NotNull VirtualFile file) {
      try {
        String originText = VfsUtilCore.loadText(file);
        String fileText = StringUtil.convertLineSeparators(originText);
        String documentText = StringUtil.convertLineSeparators(TextPresentationTransformers.fromPersistent(originText, file).toString());
        return new SelectionAndCaretMarkupLoader(fileText, documentText, file.getPath());
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    }

    private static @NotNull SelectionAndCaretMarkupLoader fromText(@NotNull String text) {
      return new SelectionAndCaretMarkupLoader(text, text, null);
    }
  }

  @Override
  public @NotNull Disposable getProjectDisposable() {
    return myProjectFixture.getTestRootDisposable();
  }

  public enum SelectionAndCaretMarkupApplyPolicy {
    UPDATE_DOCUMENT_AND_LEAVE_IT_DIRTY,
    UPDATE_FILE_AND_KEEP_DOCUMENT_CLEAN
  }

  public void setSelectionAndCaretMarkupApplyPolicy(SelectionAndCaretMarkupApplyPolicy policy) {
    mySelectionAndCaretMarkupApplyPolicy = policy;
  }

  @Override
  public boolean isOpenedInMyEditor(@NotNull VirtualFile virtualFile) {
    return virtualFile.equals(myVirtualFile) ||
           myAllPsiFiles != null && ContainerUtil.exists(myAllPsiFiles, psiFile -> virtualFile.equals(PsiUtilCore.getVirtualFile(psiFile)));
  }

  /**
   * @param mustWait if true then {@link #checkHighlighting} methods will wait for the dumb mode to complete before starting highlighting
   */
  @TestOnly
  public static void mustWaitForSmartMode(boolean mustWait, @NotNull Disposable parent) {
    assert ApplicationManager.getApplication().isUnitTestMode();
    boolean old = mustWaitForSmartMode;
    mustWaitForSmartMode = mustWait;
    Disposer.register(parent, () -> mustWaitForSmartMode = old);
  }
}
