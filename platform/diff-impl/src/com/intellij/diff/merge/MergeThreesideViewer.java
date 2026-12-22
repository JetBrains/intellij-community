// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.merge;

import com.intellij.codeInsight.multiverse.EditorContextManager;
import com.intellij.diff.DiffContext;
import com.intellij.diff.actions.ProxyUndoRedoAction;
import com.intellij.diff.comparison.ComparisonPolicy;
import com.intellij.diff.fragments.MergeLineFragment;
import com.intellij.diff.requests.ContentDiffRequest;
import com.intellij.diff.statistics.MergeAction;
import com.intellij.diff.statistics.MergeFlow;
import com.intellij.diff.statistics.MergeResultSource;
import com.intellij.diff.statistics.MergeSide;
import com.intellij.diff.statistics.MergeStatisticsCollector;
import com.intellij.diff.statistics.SideAppliedFrom;
import com.intellij.diff.tools.holders.EditorHolderFactory;
import com.intellij.diff.tools.holders.TextEditorHolder;
import com.intellij.diff.tools.simple.ThreesideTextDiffViewerEx;
import com.intellij.diff.tools.util.FoldingModelSupport;
import com.intellij.diff.tools.util.KeyboardModifierListener;
import com.intellij.diff.tools.util.StatusPanel;
import com.intellij.diff.tools.util.base.HighlightPolicy;
import com.intellij.diff.tools.util.base.IgnorePolicy;
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder;
import com.intellij.diff.tools.util.text.MergeInnerDifferences;
import com.intellij.diff.tools.util.text.TextDiffProviderBase;
import com.intellij.diff.util.DiffBalloons;
import com.intellij.diff.util.DiffDividerDrawUtil;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.diff.util.DiffUtil;
import com.intellij.diff.util.LineRange;
import com.intellij.diff.util.Side;
import com.intellij.diff.util.ThreeSide;
import com.intellij.icons.AllIcons;
import com.intellij.idea.ActionsBundle;
import com.intellij.lang.Language;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.diff.DiffBundle;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.util.BackgroundTaskUtil;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vcs.ex.SimpleLineStatusTracker;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.ui.JBColor;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.ui.progress.ProgressUIUtil;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.Alarm;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.concurrency.annotations.RequiresWriteLock;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import com.intellij.xml.util.XmlStringUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.intellij.util.containers.ContainerUtil.ar;

@ApiStatus.Internal
public class MergeThreesideViewer extends ThreesideTextDiffViewerEx {
  protected final @NotNull ModifierProvider myModifierProvider;
  protected final @NotNull MyInnerDiffWorker myInnerDiffWorker;
  protected final @NotNull SimpleLineStatusTracker myLineStatusTracker;

  protected final @NotNull TextDiffProviderBase myTextDiffProvider;

  private final @NotNull MergeConflictModel model;

  private final @NotNull Map<TextMergeChange, ThreesideMergeHighlighters> myHighlighters = new HashMap<>();

  protected @NotNull IgnorePolicy myCurrentIgnorePolicy;

  protected boolean myInitialRediffStarted;
  protected boolean myInitialRediffFinished;
  protected boolean myResolveImportConflicts;
  protected boolean myResolveImportsPossible;

  private List<PsiFile> myPsiFiles = new ArrayList<>();

  private final Action myCancelResolveAction;
  private final Action myLeftResolveAction;
  private final Action myRightResolveAction;
  protected final Action myAcceptResolveAction;
  private MergeStatisticsAggregator myAggregator;
  private ChangeReferenceProcessor myChangeReferenceProcessor;

  protected final @NotNull MergeContext myMergeContext;
  protected final @NotNull TextMergeRequest myMergeRequest;
  protected final @NotNull TextMergeViewer myTextMergeViewer;

  private final @NotNull LangSpecificMergeConflictResolverWrapper myConflictResolver;

  public MergeThreesideViewer(
    @NotNull DiffContext context,
    @NotNull ContentDiffRequest request,
    @NotNull MergeContext mergeContext,
    @NotNull TextMergeRequest mergeRequest,
    @NotNull TextMergeViewer mergeViewer,
    @NotNull MergeConflictModel model
  ) {
    super(context, request);
    myMergeContext = mergeContext;
    myMergeRequest = mergeRequest;
    myTextMergeViewer = mergeViewer;

    this.model = model;
    this.model.addListener(this::onMergeEvent, this);

    myModifierProvider = new ModifierProvider();
    myInnerDiffWorker = new MyInnerDiffWorker();

    myLineStatusTracker = new SimpleLineStatusTracker(getProject(), getEditor().getDocument(), (tracker) -> {
      return new MergeThreesideLineStatusMarkerRenderer(tracker, this);
    });

    myTextDiffProvider = new TextDiffProviderBase(
      getTextSettings(),
      () -> {
        restartMergeResolveIfNeeded();
        myInnerDiffWorker.onSettingsChanged();
      },
      this,
      ar(IgnorePolicy.DEFAULT, IgnorePolicy.TRIM_WHITESPACES, IgnorePolicy.IGNORE_WHITESPACES),
      ar(HighlightPolicy.BY_LINE, HighlightPolicy.BY_WORD));

    getTextSettings().addListener(new TextDiffSettingsHolder.TextDiffSettings.Listener() {
      @Override
      public void resolveConflictsInImportsChanged() {
        restartMergeResolveIfNeeded();
      }
    }, this);
    myCurrentIgnorePolicy = myTextDiffProvider.getIgnorePolicy();
    myResolveImportConflicts = getTextSettings().isAutoResolveImportConflicts();
    myCancelResolveAction = getResolveAction(MergeResult.CANCEL);
    myLeftResolveAction = getResolveAction(MergeResult.LEFT);
    myRightResolveAction = getResolveAction(MergeResult.RIGHT);
    myAcceptResolveAction = getResolveAction(MergeResult.RESOLVED);

    DiffUtil.registerAction(new NavigateToChangeMarkerAction(this, false), myPanel);
    DiffUtil.registerAction(new NavigateToChangeMarkerAction(this, true), myPanel);

    ProxyUndoRedoAction.register(getProject(), getEditor(), myContentPanel);

    myConflictResolver = model.getConflictResolver();
  }

  @Override
  protected @NotNull StatusPanel createStatusPanel() {
    return new MyMergeStatusPanel();
  }

  @Override
  protected void onInit() {
    super.onInit();
    myModifierProvider.init();
  }

  @Override
  protected void onDispose() {
    myLineStatusTracker.release();
    myInnerDiffWorker.disable();
    super.onDispose();
  }

  @Override
  protected @NotNull List<TextEditorHolder> createEditorHolders(@NotNull EditorHolderFactory<TextEditorHolder> factory) {
    List<TextEditorHolder> holders = super.createEditorHolders(factory);
    ThreeSide.BASE.select(holders).getEditor().putUserData(DiffUserDataKeys.MERGE_EDITOR_FLAG, true);
    return holders;
  }


  @Override
  protected @NotNull List<AnAction> createToolbarActions() {
    List<AnAction> group = new ArrayList<>();

    DefaultActionGroup diffGroup = DefaultActionGroup.createPopupGroup(() -> ActionsBundle.message("group.compare.contents.text"));
    diffGroup.getTemplatePresentation().setIcon(AllIcons.Actions.Diff);
    diffGroup.add(Separator.create(ActionsBundle.message("group.compare.contents.text")));
    diffGroup.add(new TextShowPartialDiffAction(PartialDiffMode.LEFT_MIDDLE, true));
    diffGroup.add(new TextShowPartialDiffAction(PartialDiffMode.RIGHT_MIDDLE, true));
    diffGroup.add(new TextShowPartialDiffAction(PartialDiffMode.LEFT_RIGHT, true));
    diffGroup.add(new ShowDiffWithBaseAction(this, ThreeSide.LEFT));
    diffGroup.add(new ShowDiffWithBaseAction(this, ThreeSide.BASE));
    diffGroup.add(new ShowDiffWithBaseAction(this, ThreeSide.RIGHT));
    group.add(diffGroup);

    group.add(new Separator(DiffBundle.messagePointer("action.Anonymous.text.apply.non.conflicting.changes")));
    group.add(new ApplyNonConflictsAction(this, ThreeSide.LEFT, DiffBundle.message("action.merge.apply.non.conflicts.left.text")));
    group.add(new ApplyNonConflictsAction(this, ThreeSide.BASE, DiffBundle.message("action.merge.apply.non.conflicts.all.text")));
    group.add(new ApplyNonConflictsAction(this, ThreeSide.RIGHT, DiffBundle.message("action.merge.apply.non.conflicts.right.text")));
    group.add(Separator.getInstance());
    group.add(new MagicResolvedConflictsAction(this));
    group.add(new RevertConflictResolutionAction(this));

    AnAction additionalActions = ActionManager.getInstance().getAction("Diff.Conflicts.Additional.Actions");
    if (additionalActions instanceof ActionGroup) {
      group.add(additionalActions);
    }

    return group;
  }

  @Override
  protected @NotNull List<AnAction> createRightToolbarActions() {
    List<AnAction> diffActions = new ArrayList<>();
    diffActions.add(new MyToggleAutoScrollAction());
    diffActions.add(ActionManager.getInstance().getAction("Vcs.Diff.ResolveConflictsInImports"));
    myEditorSettingsAction.setSettingsActions(diffActions, myTextDiffProvider.getDiffSettingsActions());

    List<AnAction> group = new ArrayList<>(myTextDiffProvider.getToolbarActions());
    group.add(new MyToggleExpandByDefaultAction());
    group.add(myEditorSettingsAction);
    return group;
  }

  @Override
  protected @NotNull List<AnAction> createEditorPopupActions() {
    List<AnAction> group = new ArrayList<>();

    group.add(new ApplySelectedChangesAction(this, Side.LEFT));
    group.add(new ApplySelectedChangesAction(this, Side.RIGHT));
    group.add(new ResolveSelectedChangesAction(this, Side.LEFT));
    group.add(new ResolveSelectedChangesAction(this, Side.RIGHT));
    group.add(new IgnoreSelectedChangesSideAction(this, Side.LEFT));
    group.add(new IgnoreSelectedChangesSideAction(this, Side.RIGHT));
    group.add(new ResolveSelectedConflictsAction(this));
    group.add(new IgnoreSelectedChangesAction(this));
    group.add(new ResetResolvedChangeAction(this));

    group.add(Separator.getInstance());
    group.add(ActionManager.getInstance().getAction("Diff.Conflicts.Additional.Actions"));
    group.add(Separator.getInstance());
    group.add(ActionManager.getInstance().getAction(IdeActions.GROUP_DIFF_EDITOR_POPUP));
    group.add(Separator.getInstance());
    group.add(new MyToggleExpandByDefaultAction());
    group.add(new MyToggleAutoScrollAction());
    return group;
  }

  @Override
  protected @NotNull List<AnAction> createPopupActions() {
    List<AnAction> group = new ArrayList<>(myTextDiffProvider.getDiffSettingsActions());
    group.add(Separator.getInstance());
    group.add(new MyToggleAutoScrollAction());

    return group;
  }

  /** Which multi-file merge flow opened this viewer, or {@link MergeFlow#STANDALONE} when it was opened on its own. */
  @ApiStatus.Internal
  @NotNull MergeFlow getMergeFlow() {
    MergeFlow flow = myMergeRequest.getUserData(MergeStatisticsCollector.MERGE_FLOW_KEY);
    return flow != null ? flow : MergeFlow.STANDALONE;
  }

  private @NotNull Action getResolveAction(final @NotNull MergeResult result) {
    String caption = MergeUtil.getResolveActionTitle(result, myMergeRequest, myMergeContext);
    return new AbstractAction(caption) {
      @Override
      public void actionPerformed(ActionEvent e) {
        ResolveActionResult actionResult = handleResolveAction(result);
        logDialogButton(result, actionResult.confirmationShown, actionResult.shouldProceed, false);

        if (!actionResult.shouldProceed) {
          return;
        }

        if (result == MergeResult.LEFT || result == MergeResult.RIGHT) {
          MergeStatisticsCollector.logSideAppliedInViewer(myProject,
                                                          result == MergeResult.LEFT ? MergeSide.LEFT : MergeSide.RIGHT,
                                                          SideAppliedFrom.BUTTON,
                                                          getMergeFlow());
        }

        doFinishMerge(result, MergeResultSource.DIALOG_BUTTON);
      }
    };
  }

  private @NotNull ResolveActionResult handleResolveAction(@NotNull MergeResult result) {
    return switch (result) {
      case LEFT, RIGHT -> handleAcceptSide(result);
      case RESOLVED -> handleResolvedCase();
      case CANCEL -> handleCancelCase();
    };
  }

  private @NotNull ResolveActionResult handleAcceptSide(@NotNull MergeResult result) {
    String actionName = result == MergeResult.LEFT
                        ? DiffBundle.message("button.merge.resolve.accept.left")
                        : DiffBundle.message("button.merge.resolve.accept.right");
    var contentModified = model.getContentModified();
    boolean confirmed = MergeUtil.showConfirmDiscardChangesDialog(
      myPanel.getRootPane(),
      actionName,
      contentModified
    );

    if (!confirmed) {
      return new ResolveActionResult(contentModified, false);
    }

    executeMergeCommand(DiffBundle.message("merge.dialog.resolve.conflict.command"), true, getAllChanges(), () -> {
      model.resetAllChanges();
      replaceChanges(getAllChanges(), result == MergeResult.LEFT ? Side.LEFT : Side.RIGHT, true);
    });

    return new ResolveActionResult(contentModified, true);
  }

  private @NotNull ResolveActionResult handleResolvedCase() {
    int changesCount = getChangesCount();
    int conflictsCount = getConflictsCount();

    if (changesCount <= 0 && conflictsCount <= 0) {
      return new ResolveActionResult(false, true);
    }

    boolean confirmed;
    if (IterativeResolveSupport.hasIterativeData(myMergeRequest)) {
      confirmed = MessageDialogBuilder
        .yesNo(
          DiffBundle.message("apply.partially.resolved.iterative.merge.dialog.title"),
          DiffBundle.message("iterative.merge.dialog.apply.partially.resolved.changes.confirmation.message", conflictsCount, changesCount)
        )
        .yesText(DiffBundle.message("iterative.merge.dialog.apply.partially.resolved.changes.yes"))
        .noText(DiffBundle.message("iterative.merge.dialog.apply.partially.resolved.changes.no"))
        .icon(Messages.getWarningIcon())
        .ask(myPanel.getRootPane());
    }
    else {
      confirmed = MessageDialogBuilder
        .yesNo(
          DiffBundle.message("apply.partially.resolved.merge.dialog.title"),
          DiffBundle.message("merge.dialog.apply.partially.resolved.changes.confirmation.message",
                             changesCount, conflictsCount)
        )
        .yesText(DiffBundle.message("apply.changes.and.mark.resolved"))
        .noText(DiffBundle.message("continue.merge"))
        .ask(myPanel.getRootPane());
    }

    if (!confirmed) {
      return new ResolveActionResult(true, false);
    }

    executeMergeCommand(DiffBundle.message("merge.dialog.ignore.all.changes"), true, model.getUnresolvedChanges(), () -> {
      model.markAllChangesResolved();
    });

    return new ResolveActionResult(true, true);
  }

  private @NotNull ResolveActionResult handleCancelCase() {
    // do not show the exit confirmation dialog in case of iterative resolve
    if (IterativeResolveSupport.hasIterativeData(myMergeRequest)) {
      return new ResolveActionResult(false, true);
    }

    var contentModified = model.getContentModified();
    boolean confirmed = MergeUtil.showExitWithoutApplyingChangesDialog(
      myTextMergeViewer,
      myMergeRequest,
      myMergeContext,
      contentModified
    );

    return new ResolveActionResult(contentModified, confirmed);
  }

  private record ResolveActionResult(boolean confirmationShown, boolean shouldProceed) {
  }


  protected void doFinishMerge(final @NotNull MergeResult result, @NotNull MergeResultSource source) {
    logMergeResult(result, source);
    destroyChangedBlocks();
    myMergeContext.finishMerge(result);
  }

  private void onMergeEvent(MergeEvent event) {
    if (event instanceof MergeEvent.ChangeResolved changeResolved) {
      TextMergeChange change = changeResolved.getChange();
      if (myAggregator != null) {
        if (change.isResolvedWithAI()) {
          myAggregator.wasResolvedByAi(change.getIndex());
        }
      }
      applyForHighlighters(change, highlighters -> {
        if (change.isResolved()) highlighters.destroyInnerHighlighters();
      });
      onChangeResolved(change);
    }

    if (event instanceof MergeEvent.ChangeReset changeReset) {
      TextMergeChange change = changeReset.getChange();
      // If the change was resolved, it was previously removed from counters via onChangeRemoved.
      // Re-add it since it's being unresolved.
      if (change.isResolved()) {
        onChangeAdded(change);
      }

      if (myAggregator != null) {
        if (change.isResolvedWithAI()) {
          myAggregator.wasRolledBackAfterAI(change.getIndex());
        }
      }
    }

    if (event instanceof MergeEvent.ChangeSideResolved sideResolved) {
      TextMergeChange change = sideResolved.getChange();
      Side side = sideResolved.getSide();
      if (myAggregator != null) {
        if (change.isResolvedWithAI()) {
          myAggregator.wasResolvedByAi(change.getIndex());
        }
      }
      applyForHighlighters(change, highlighters -> {
        if (change.isResolved()) {
          highlighters.destroyInnerHighlighters();
        }
        else {
          var document = getEditor(side.select(ThreeSide.LEFT, ThreeSide.RIGHT)).getDocument();
          highlighters.destroyInnerHighlighters(document);
        }
      });
    }

    if (event instanceof MergeEvent.ChangeProcessed changeProcessed) {
      TextMergeChange change = changeProcessed.getChange();
      if (myAggregator != null) {
        myAggregator.wasEdited(change.getIndex());
        if (change.isResolvedWithAI()) {
          myAggregator.wasEditedAfterAi(change.getIndex());
        }
      }

      reinstallAllHighlighters(change);
      myInnerDiffWorker.scheduleRediff(change);
    }

    if (event instanceof MergeEvent.BulkProcessingFinished) {
      postInstallHighlighters();
    }
  }

  //
  // Diff
  //

  private void restartMergeResolveIfNeeded() {
    if (isDisposed()) return;
    IgnorePolicy newIgnorePolicy = myTextDiffProvider.getIgnorePolicy();
    boolean newShouldAutoResolveImports = getTextSettings().isAutoResolveImportConflicts();

    if (newIgnorePolicy.equals(myCurrentIgnorePolicy) && newShouldAutoResolveImports == myResolveImportConflicts) {
      return;
    }

    if (!myInitialRediffFinished) {
      ApplicationManager.getApplication().invokeLater(() -> restartMergeResolveIfNeeded());
      return;
    }

    if (model.getContentModified()) {
      if (Messages.showYesNoDialog(myProject,
                                   DiffBundle.message("changing.highlighting.requires.the.file.merge.restart"),
                                   DiffBundle.message("update.highlighting.settings"),
                                   DiffBundle.message("discard.changes.and.restart.merge"),
                                   DiffBundle.message("continue.merge"),
                                   Messages.getQuestionIcon()) != Messages.YES) {
        getTextSettings().setIgnorePolicy(myCurrentIgnorePolicy);
        getTextSettings().setAutoResolveImportConflicts(myResolveImportConflicts);
        return;
      }
    }

    myInitialRediffFinished = false;
    myCurrentIgnorePolicy = newIgnorePolicy;
    myResolveImportConflicts = newShouldAutoResolveImports;
    doRediff();
  }

  @Override
  @RequiresEdt
  public void rediff(boolean trySync) {
    if (myInitialRediffStarted) return;
    myInitialRediffStarted = true;
    assert myHighlighters.isEmpty();
    doRediff();
  }

  @Override
  protected @NotNull Runnable performRediff(@NotNull ProgressIndicator indicator) {
    throw new UnsupportedOperationException();
  }

  @RequiresEdt
  private void doRediff() {
    myStatusPanel.setBusy(true);
    myInnerDiffWorker.disable();

    // This is made to reduce unwanted modifications before rediff is finished.
    // It could happen between this init() EDT chunk and invokeLater().
    getEditor().setViewer(true);
    myLoadingPanel.startLoading();
    myAcceptResolveAction.setEnabled(false);

    BackgroundTaskUtil.executeAndTryWait(indicator -> BackgroundTaskUtil.runUnderDisposeAwareIndicator(this, () -> {
                                           try {
                                             return doPerformRediff();
                                           }
                                           catch (ProcessCanceledException e) {
                                             return () -> myMergeContext.finishMerge(MergeResult.CANCEL);
                                           }
                                           catch (Throwable e) {
                                             LOG.error(e);
                                             return () -> myMergeContext.finishMerge(MergeResult.CANCEL);
                                           }
                                         }), null, ProgressUIUtil.DEFAULT_PROGRESS_DELAY_MILLIS,
                                         false);
  }

  protected @NotNull Runnable doPerformRediff() {
    try {
      MergeRediffResult result = model.computeDiffDataBlocking(myCurrentIgnorePolicy, myResolveImportConflicts);
      if (!(result instanceof MergeRediffResult.Success success)) {
        return applyNotification(MergeRediffResultKt.createRediffFailureNotification((MergeRediffResult.Failure)result));
      }
      MergeDiffData mergeDiffData = success.getData();

      myPsiFiles = mergeDiffData.getPsiFiles();
      myResolveImportsPossible = mergeDiffData.isImportResolutionPossible();

      List<@NotNull MergeLineFragment> fragments = mergeDiffData.getFragmentsWithMetadata().getFragments();

      return () -> {
        // A slow rediff runs this later, and a Cancel in between restored the output already
        if (isDisposed()) return;
        if (model.applyDiffData(mergeDiffData) instanceof MergeRediffResult.Failure failure) {
          applyNotification(MergeRediffResultKt.createRediffFailureNotification(failure)).run();
          return;
        }
        // The folding counts the lines of the output, and the output holds the base only after the apply
        apply(myFoldingModel.createState(fragments, getFoldingModelSettings()));
      };
    }
    catch (ProcessCanceledException e) {
      throw e;
    }
    catch (Throwable e) {
      LOG.error(e);
      return () -> {
        clearDiffPresentation();
        myPanel.setErrorContent();
      };
    }
  }

  @ApiStatus.Internal
  public @NotNull TextMergeRequest getMergeRequest() {
    return myMergeRequest;
  }

  @RequiresEdt
  @ApiStatus.Internal
  @VisibleForTesting
  public boolean isInitialRediffFinished() {
    return myInitialRediffFinished;
  }

  @RequiresEdt
  private void apply(@Nullable FoldingModelSupport.Data foldingState) {
    if (isDisposed()) return;
    try {
      myFoldingModel.updateContext(myRequest, getFoldingModelSettings());
      clearDiffPresentation();
      resetChangeCounters();

      model.getAllChanges().forEach(change -> {
        ThreesideMergeHighlighters highlighters = new ThreesideMergeHighlighters(change, null, this);
        myHighlighters.put(change, highlighters);
      if (!change.isResolved()) {
        onChangeAdded(change);
      }
      });

      myFoldingModel.install(foldingState, myRequest, getFoldingModelSettings());

      myInitialScrollHelper.onRediff();

      myContentPanel.repaintDividers();
      myStatusPanel.update();
    }
    finally {
      getEditor().setViewer(false);
      myLoadingPanel.stopLoading();
      myAcceptResolveAction.setEnabled(true);
      myInitialRediffFinished = true;
    }

    myInnerDiffWorker.onEverythingChanged();

    Language language = null;
    if (myPsiFiles.size() == 3) {
      language = ThreeSide.BASE.select(myPsiFiles).getLanguage();
    }

    myAggregator = new MergeStatisticsAggregator(
      model.getAllChanges().size(),
      model.getAutoResolvableChanges().size(),
      model.getSemanticallyResolvableChanges().size(),
      getConflictsCount(),
      language
    );

    if (myResolveImportConflicts) {
      myChangeReferenceProcessor =
        new ChangeReferenceProcessor(myProject, getEditor(), myPsiFiles,
                                     ContainerUtil.map(myMergeRequest.getContents(), content -> content.getDocument()));
      List<TextMergeChange> importChanges = model.getImportChanges();
      if (importChanges.size() != model.getAllChanges().size()) {
        for (TextMergeChange importChange : importChanges) {
          model.markChangeResolved(importChange.getIndex());
        }
      }
    }
    if (getTextSettings().isAutoApplyNonConflictedChanges()) {
      if (model.hasNonConflictedChanges(ThreeSide.BASE)) {
        applyNonConflictedChanges(ThreeSide.BASE);
      }
    }
  }

  @Override
  @RequiresEdt
  protected void destroyChangedBlocks() {
    super.destroyChangedBlocks();
    myInnerDiffWorker.stop();

    myHighlighters.values().forEach(it -> it.destroy());
    myHighlighters.clear();
  }

  public Action getLoadedResolveAction(@NotNull MergeResult result) {
    return switch (result) {
      case CANCEL -> myCancelResolveAction;
      case LEFT -> myLeftResolveAction;
      case RIGHT -> myRightResolveAction;
      case RESOLVED -> myAcceptResolveAction;
    };
  }

  public boolean isContentModified() {
    return model.getContentModified();
  }

  //
  // By-word diff
  //

  protected class MyInnerDiffWorker {
    private final @NotNull Set<TextMergeChange> myScheduled = new HashSet<>();

    private final @NotNull Alarm myAlarm = new Alarm(MergeThreesideViewer.this);
    private @Nullable ProgressIndicator myProgress;

    private boolean myEnabled = false;

    @RequiresEdt
    public void scheduleRediff(@NotNull TextMergeChange change) {
      scheduleRediff(Collections.singletonList(change));
    }

    @RequiresEdt
    public void scheduleRediff(@NotNull Collection<TextMergeChange> changes) {
      if (!myEnabled) return;

      putChanges(changes);
      schedule();
    }

    @RequiresEdt
    public void onSettingsChanged() {
      boolean enabled = myTextDiffProvider.getHighlightPolicy() == HighlightPolicy.BY_WORD;
      if (myEnabled == enabled) return;
      myEnabled = enabled;

      rebuildEverything();
    }

    @RequiresEdt
    public void onEverythingChanged() {
      myEnabled = myTextDiffProvider.getHighlightPolicy() == HighlightPolicy.BY_WORD;

      rebuildEverything();
    }

    @RequiresEdt
    public void disable() {
      myEnabled = false;
      stop();
    }

    private void rebuildEverything() {
      if (myProgress != null) myProgress.cancel();
      myProgress = null;

      if (myEnabled) {
        putChanges(model.getAllChanges());
        launchRediff(true);
      }
      else {
        myStatusPanel.setBusy(false);
        myScheduled.clear();
        for (TextMergeChange change : model.getAllChanges()) {
          applyForHighlighters(change, highlighters -> {
            highlighters.setInnerFragments(null);
          });
        }
      }
    }

    @RequiresEdt
    public void stop() {
      if (myProgress != null) myProgress.cancel();
      myProgress = null;
      myScheduled.clear();
      myAlarm.cancelAllRequests();
    }

    @RequiresEdt
    private void putChanges(@NotNull Collection<TextMergeChange> changes) {
      for (TextMergeChange change : changes) {
        if (change.isResolved()) continue;
        myScheduled.add(change);
      }
    }

    @RequiresEdt
    private void schedule() {
      if (myProgress != null) return;
      if (myScheduled.isEmpty()) return;

      myAlarm.cancelAllRequests();
      myAlarm.addRequest(() -> launchRediff(false), ProgressUIUtil.DEFAULT_PROGRESS_DELAY_MILLIS);
    }

    @RequiresEdt
    private void launchRediff(boolean trySync) {
      myStatusPanel.setBusy(true);

      final List<TextMergeChange> scheduled = new ArrayList<>(myScheduled);
      myScheduled.clear();

      List<Document> documents = ThreeSide.map((side) -> getEditor(side).getDocument());
      final List<InnerChunkData> data = ContainerUtil.map(scheduled, change -> new InnerChunkData(change, documents));

      long waitMillis = trySync ? ProgressUIUtil.DEFAULT_PROGRESS_DELAY_MILLIS : 0;
      ProgressIndicator progress =
        BackgroundTaskUtil.executeAndTryWait(indicator -> performRediff(scheduled, data, indicator), null, waitMillis, false);

      if (progress.isRunning()) {
        myProgress = progress;
      }
    }

    @RequiresBackgroundThread
    private @NotNull Runnable performRediff(final @NotNull List<TextMergeChange> scheduled,
                                            final @NotNull List<? extends InnerChunkData> data,
                                            final @NotNull ProgressIndicator indicator) {
      ComparisonPolicy comparisonPolicy = myTextDiffProvider.getIgnorePolicy().getComparisonPolicy();
      final List<MergeInnerDifferences> result = new ArrayList<>(data.size());
      for (InnerChunkData chunkData : data) {
        result.add(DiffUtil.compareThreesideInner(chunkData.text, comparisonPolicy, indicator));
      }

      return () -> {
        if (!myEnabled || indicator.isCanceled()) return;
        myProgress = null;

        for (int i = 0; i < scheduled.size(); i++) {
          TextMergeChange change = scheduled.get(i);
          if (myScheduled.contains(change)) continue;
          int index = i;
          applyForHighlighters(change, highlighters -> {
            highlighters.setInnerFragments(result.get(index));
          });
        }

        myStatusPanel.setBusy(false);
        if (!myScheduled.isEmpty()) {
          launchRediff(false);
        }
      };
    }
  }

  //
  // Impl
  //

  @Override
  @RequiresEdt
  protected void onBeforeDocumentChange(@NotNull DocumentEvent e) {
    super.onBeforeDocumentChange(e);
    // When the editor gets reset for highlight / ignore policy, the whole text is replaced.
    model.setContentModified(!e.isWholeTextReplaced() && (e.getOldLength() != 0 || e.getNewLength() != 0));
  }

  public void repaintDividers() {
    myContentPanel.repaintDividers();
  }

  private void onChangeResolved(@NotNull TextMergeChange change) {
    if (change.isResolved()) {
      onChangeRemoved(change);
    }
    else {
      onChangeAdded(change);
    }
    if (getChangesCount() == 0 && getConflictsCount() == 0) {
      LOG.assertTrue(ContainerUtil.and(getAllChanges(), TextMergeChange::isResolved));
      ApplicationManager.getApplication().invokeLater(() -> {
        if (isDisposed()) return;

        JComponent component = getEditor().getComponent();
        RelativePoint point = new RelativePoint(component, new Point(component.getWidth() / 2, JBUIScale.scale(5)));

        String title = DiffBundle.message("merge.all.changes.processed.title.text");
        @NlsSafe String message = XmlStringUtil.wrapInHtmlTag(DiffBundle.message("merge.all.changes.processed.message.text"), "a");
        DiffBalloons.showSuccessPopup(title, message, point, this, () -> {
          if (isDisposed() || myLoadingPanel.isLoading()) return;
          doFinishMerge(MergeResult.RESOLVED, MergeResultSource.NOTIFICATION);
        });
      });
    }
  }

  //
  // Getters
  //

  public @NotNull MergeConflictModel getModel() {
    return model;
  }

  @Override
  public @NotNull List<TextMergeChange> getAllChanges() {
    return model.getAllChanges();
  }

  @Override
  public @NotNull @Unmodifiable List<TextMergeChange> getChanges() {
    return model.getUnresolvedChanges();
  }

  @Override
  protected @NotNull DiffDividerDrawUtil.DividerPaintable getDividerPaintable(@NotNull Side side) {
    return new MyDividerPaintable(side);
  }

  public @NotNull KeyboardModifierListener getModifierProvider() {
    return myModifierProvider;
  }

  public @NotNull EditorEx getEditor() {
    return getEditor(ThreeSide.BASE);
  }

  //
  // Modification operations
  //

  /*
   * affected changes should be sorted
   */
  public boolean executeMergeCommand(@Nullable @Nls String commandName,
                                     boolean underBulkUpdate,
                                     @Nullable List<TextMergeChange> affected,
                                     @NotNull Runnable task) {
    IntList affectedIndexes = null;
    if (affected != null) {
      affectedIndexes = new IntArrayList(affected.size());
      for (TextMergeChange change : affected) {
        affectedIndexes.add(change.getIndex());
      }
    }

    return model.executeMergeCommand(commandName, null, UndoConfirmationPolicy.DEFAULT, underBulkUpdate, affectedIndexes, task);
  }

  public boolean executeMergeCommand(@Nullable @Nls String commandName,
                                     @Nullable List<TextMergeChange> affected,
                                     @NotNull Runnable task) {
    return executeMergeCommand(commandName, false, affected, task);
  }

  @ApiStatus.Internal
  @RequiresEdt
  public void resolveChangeWithAiAnswer(@NotNull TextMergeChange change, @NotNull List<String> newContentLines) {
    processChangesAndTransferData(Collections.singletonList(change), ThreeSide.BASE, (c) -> {
      return model.replaceChangeWithAi(change.getIndex(), newContentLines);
    });
  }

  //
  // Actions
  //

  protected void postInstallHighlighters() {
    if (!Registry.is("semantic.merge.recompute.after.change", false) ||
        myProject == null ||
        myPsiFiles.size() != ThreeSide.getEntries().size() ||
        !myConflictResolver.isAvailable()) {
      return;
    }

    PsiFile editablePsiFile = EditorContextManager.getPsiFileForEditor(getEditor(), myProject);
    if (editablePsiFile == null) return;

    PsiDocumentManager.getInstance(myProject).commitDocument(editablePsiFile.getFileDocument());

    List<PsiFile> fileList = List.of(ThreeSide.LEFT.select(myPsiFiles), editablePsiFile, ThreeSide.RIGHT.select(myPsiFiles));

    myConflictResolver.updateHighlighting(fileList, model.getAllChanges(),
                                          myHighlighters,
                                          () -> myInnerDiffWorker.scheduleRediff(model.getAllChanges()));
  }

  protected void applyNonConflictedChanges(@NotNull ThreeSide side) {
    executeMergeCommand(DiffBundle.message("merge.dialog.apply.non.conflicted.changes.command"), true, null, () -> {
      resolveChangesAutomatically(ContainerUtil.filter(getAllChanges(), change -> !change.isConflict()), side);
    });

    TextMergeChange firstUnresolved = ContainerUtil.find(getAllChanges(), c -> !c.isResolved());
    if (firstUnresolved != null) doScrollToChange(firstUnresolved, true);
  }

  @ApiStatus.Internal
  public void applyResolvableConflictedChanges() {
    List<TextMergeChange> changes = getAllChanges();
    executeMergeCommand(DiffBundle.message("message.resolve.simple.conflicts.command"), true, null, () -> {
      resolveChangesAutomatically(changes, ThreeSide.BASE);
    });

    TextMergeChange firstUnresolved = ContainerUtil.find(changes, c -> !c.isResolved());
    if (firstUnresolved != null) doScrollToChange(firstUnresolved, true);
  }

  public void resolveChangesAutomatically(@NotNull List<TextMergeChange> changes,
                                          @NotNull ThreeSide threeSide) {
    processChangesAndTransferData(changes, threeSide, (change) -> resolveChangeAutomatically(change, threeSide));
  }

  public void resolveSingleChangeAutomatically(@NotNull TextMergeChange change,
                                               @NotNull ThreeSide side) {
    resolveChangesAutomatically(Collections.singletonList(change), side);
  }

  public void replaceChanges(@NotNull List<TextMergeChange> changes,
                             @NotNull Side side,
                             @NotNull Boolean resolveChanges) {
    processChangesAndTransferData(changes, side.select(ThreeSide.LEFT, ThreeSide.RIGHT),
                                  (change) -> model.replaceChange(change.getIndex(), side, resolveChanges));
  }

  public void replaceSingleChange(@NotNull TextMergeChange change,
                                  @NotNull Side side,
                                  boolean resolveChange) {
    replaceChanges(Collections.singletonList(change), side, resolveChange);
  }

  private void processChangesAndTransferData(@NotNull List<TextMergeChange> changes, @NotNull ThreeSide side,
                                             @NotNull Function<TextMergeChange, LineRange> processor) {
    ArrayList<LineRange> newRanges = new ArrayList<>();
    List<TextMergeChange> filteredChanges = new ArrayList<>();
    for (TextMergeChange change : changes) {
      if (change.isImportChange()) {
        continue;
      }
      LineRange newRange = processor.apply(change);
      if (newRange != null) {
        newRanges.add(newRange);
        filteredChanges.add(change);
      }
    }
    transferReferenceData(filteredChanges, side, newRanges);
  }

  private void transferReferenceData(@NotNull List<TextMergeChange> changes, @NotNull ThreeSide side, List<LineRange> newRanges) {
    if (myResolveImportConflicts && myPsiFiles.size() == 3) {
      Document document = getContent(ThreeSide.BASE).getDocument();
      List<RangeMarker> markers = ContainerUtil.map(newRanges, range ->
        document.createRangeMarker(DiffUtil.getLinesRange(document, range.start, range.end)));
      myChangeReferenceProcessor.process(side, changes, markers);
      markers.forEach(RangeMarker::dispose);
    }
  }

  @RequiresWriteLock
  @VisibleForTesting
  public LineRange resolveChangeAutomatically(@NotNull TextMergeChange change, @NotNull ThreeSide side) {
    return model.resolveChangeAutomatically(change.getIndex(), side);
  }

  @RequiresEdt
  public void resetChanges() {
    List<TextMergeChange> resolvedChanges = ContainerUtil.filter(getAllChanges(), c -> c.isResolved());
    executeMergeCommand(DiffBundle.message("message.revert.conflict.resolution.command"), true, resolvedChanges, () -> {
      for (TextMergeChange change : resolvedChanges) {
        model.resetResolvedChange(change.getIndex(), false);
      }
    });
  }


  private static final Key<Boolean> EXTERNAL_OPERATION_IN_PROGRESS = Key.create("external.resolve.operation");

  /**
   * Allows running external heavy operations and blocks the UI during execution.
   */
  @ApiStatus.Internal
  @RequiresEdt
  public <T> void runExternalResolver(CompletableFuture<? extends T> operation,
                                      Consumer<T> resultHandler,
                                      Consumer<? super Throwable> errorHandler) {
    runBeforeExternalOperation();

    operation.whenComplete((result, throwable) -> {

      Runnable runnable = () -> {
        if (isDisposed()) return;
        runAfterExternalOperation();

        if (throwable != null) {
          errorHandler.accept(throwable);
          return;
        }

        if (result != null) {
          resultHandler.accept(result);
        }
      };

      ApplicationManager.getApplication().invokeLater(runnable, ModalityState.stateForComponent(getComponent()));
    });
  }

  protected boolean isExternalOperationInProgress() {
    return Boolean.TRUE.equals(myMergeContext.getUserData(EXTERNAL_OPERATION_IN_PROGRESS));
  }

  @RequiresEdt
  private void runBeforeExternalOperation() {
    myMergeContext.putUserData(EXTERNAL_OPERATION_IN_PROGRESS, true);
    enableResolveActions(false);
    getEditor().setViewer(true);

    getAllChanges().forEach(this::reinstallAllHighlighters);
  }

  @RequiresEdt
  private void runAfterExternalOperation() {
    myMergeContext.putUserData(EXTERNAL_OPERATION_IN_PROGRESS, null);
    enableResolveActions(true);
    getEditor().setViewer(false);

    getAllChanges().forEach(this::reinstallAllHighlighters);
  }

  private void applyForHighlighters(@NotNull TextMergeChange change,
                                    @NotNull Consumer<@NotNull ThreesideMergeHighlighters> consumer) {
    ThreesideMergeHighlighters highlighters = myHighlighters.get(change);
    if (highlighters != null) {
      consumer.accept(highlighters);
    }
  }

  private void reinstallAllHighlighters(@NotNull TextMergeChange change) {
    applyForHighlighters(change, ThreesideMergeHighlighters::reinstallAll);
  }

  private void enableResolveActions(boolean enable) {
    myLeftResolveAction.setEnabled(enable);
    myRightResolveAction.setEnabled(enable);
    myAcceptResolveAction.setEnabled(enable);
  }

  @ApiStatus.Internal
  void logMergeCancelled(boolean withConfirmation, boolean discardChanges) {
    logDialogButton(MergeResult.CANCEL, withConfirmation, discardChanges, true);

    if (discardChanges) {
      logMergeResult(MergeResult.CANCEL, MergeResultSource.DIALOG_CLOSING);
    }
  }

  private void logDialogButton(@NotNull MergeResult result,
                               boolean confirmationShown,
                               boolean discardChanges,
                               boolean byEsc
  ) {
    MergeAction action = switch (result) {
      // In the iterative flow the CANCEL button is actually "Save and Close" and preserves the partial resolution.
      case CANCEL -> isSaveAndClose() ? MergeAction.SAVE_AND_CLOSE : MergeAction.CANCEL;
      case LEFT -> MergeAction.LEFT;
      case RIGHT -> MergeAction.RIGHT;
      case RESOLVED -> MergeAction.APPLY;
    };

    MergeStatisticsCollector.logMergeDialogEvent(myProject, action, confirmationShown, discardChanges, byEsc, getMergeFlow());
  }

  private boolean isSaveAndClose() {
    return IterativeResolveSupport.hasIterativeData(myMergeRequest);
  }

  private void logMergeResult(MergeResult mergeResult, MergeResultSource source) {
    MergeStatisticsCollector.MergeResult statsResult = switch (mergeResult) {
      case CANCEL -> isSaveAndClose() ? MergeStatisticsCollector.MergeResult.SAVED : MergeStatisticsCollector.MergeResult.CANCELED;
      case RESOLVED -> MergeStatisticsCollector.MergeResult.SUCCESS;
      case LEFT, RIGHT -> null;
    };
    if (statsResult == null) return;
    if (myAggregator != null) {
      myAggregator.setUnresolved(getChanges().size());
      MergeStatisticsCollector.logMergeFinished(myProject, statsResult, source, myAggregator, getMergeFlow());
    }
  }

  //
  // Helpers
  //

  private class MyDividerPaintable implements DiffDividerDrawUtil.DividerPaintable {
    private final @NotNull Side mySide;

    MyDividerPaintable(@NotNull Side side) {
      mySide = side;
    }

    @Override
    public void process(@NotNull Handler handler) {
      ThreeSide left = mySide.select(ThreeSide.LEFT, ThreeSide.BASE);
      ThreeSide right = mySide.select(ThreeSide.BASE, ThreeSide.RIGHT);
      for (TextMergeChange mergeChange : model.getAllChanges()) {
        if (!mergeChange.isChange(mySide)) continue;
        boolean isResolved = mergeChange.isResolved(mySide);
        if (!handler.processResolvable(mergeChange.getStartLine(left), mergeChange.getEndLine(left),
                                       mergeChange.getStartLine(right), mergeChange.getEndLine(right),
                                       mergeChange.getDiffType(), isResolved)) {
          return;
        }
      }
    }
  }

  public class ModifierProvider extends KeyboardModifierListener {
    public void init() {
      init(myPanel, myTextMergeViewer);
    }

    @Override
    public void onModifiersChanged() {
      for (TextMergeChange change : model.getAllChanges()) {
        applyForHighlighters(change, highlighters -> {
          highlighters.updateOperations(false);
        });
      }
    }
  }

  private static class InnerChunkData {
    public final @NotNull List<CharSequence> text;

    InnerChunkData(@NotNull TextMergeChange change, @NotNull List<? extends Document> documents) {
      text = getChunks(change, documents);
    }

    private static @NotNull List<CharSequence> getChunks(@NotNull TextMergeChange change,
                                                         @NotNull List<? extends Document> documents) {
      return ThreeSide.map(side -> {
        if (!change.isChange(side) || change.isResolved(side)) return null;

        int startLine = change.getStartLine(side);
        int endLine = change.getEndLine(side);
        if (startLine == endLine) return null;

        return DiffUtil.getLinesContent(side.select(documents), startLine, endLine);
      });
    }
  }

  private class MyMergeStatusPanel extends MyStatusPanel {
    /**
     * For classic UI.
     *
     * @see community/platform/icons/src/general/greenCheckmark.svg
     */
    private static final JBColor GREEN_CHECKMARK_DEFAULT_COLOR = new JBColor(0x368746, 0x50A661);
    private static final JBColor NO_CONFLICTS_FOREGROUND =
      JBColor.namedColor("VersionControl.Merge.Status.NoConflicts.foreground", GREEN_CHECKMARK_DEFAULT_COLOR);

    @Override
    protected @Nullable Icon getStatusIcon() {
      if (getChangesCount() == 0 && getConflictsCount() == 0) {
        return AllIcons.General.GreenCheckmark;
      }
      return null;
    }

    @Override
    protected @NotNull Color getStatusForeground() {
      if (getChangesCount() == 0 && getConflictsCount() == 0) {
        return NO_CONFLICTS_FOREGROUND;
      }
      return UIUtil.getLabelForeground();
    }
  }
}

