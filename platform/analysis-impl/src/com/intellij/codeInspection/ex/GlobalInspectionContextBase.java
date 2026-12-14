// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ex;

import com.intellij.analysis.AnalysisBundle;
import com.intellij.analysis.AnalysisScope;
import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator;
import com.intellij.codeInspection.CommonProblemDescriptor;
import com.intellij.codeInspection.GlobalInspectionContext;
import com.intellij.codeInspection.GlobalInspectionTool;
import com.intellij.codeInspection.InspectionEP;
import com.intellij.codeInspection.InspectionEngine;
import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.InspectionManagerBase;
import com.intellij.codeInspection.InspectionProfile;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemDescriptorBase;
import com.intellij.codeInspection.QuickFix;
import com.intellij.codeInspection.SuppressionUtil;
import com.intellij.codeInspection.lang.GlobalInspectionContextExtension;
import com.intellij.codeInspection.lang.InspectionExtensionsFactory;
import com.intellij.codeInspection.reference.RefElement;
import com.intellij.codeInspection.reference.RefElementImpl;
import com.intellij.codeInspection.reference.RefEntity;
import com.intellij.codeInspection.reference.RefManager;
import com.intellij.codeInspection.reference.RefManagerImpl;
import com.intellij.concurrency.ConcurrencyUtils;
import com.intellij.diagnostic.PluginException;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.modcommand.ModHighlight;
import com.intellij.modcommand.ModNavigate;
import com.intellij.modcommand.ModRegisterTabOut;
import com.intellij.modcommand.ModUpdateFileText;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.PerformInBackgroundOption;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.util.AbstractProgressIndicatorExBase;
import com.intellij.openapi.progress.util.ProgressIndicatorWithDelayedPresentation;
import com.intellij.openapi.progress.util.ProgressWrapper;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.Predicates;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ex.ProgressIndicatorEx;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.profile.codeInspection.InspectionProjectProfileManager;
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.scope.packageSet.NamedScope;
import com.intellij.util.ObjectUtils;
import com.intellij.util.PairProcessor;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashingStrategy;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public class GlobalInspectionContextBase extends UserDataHolderBase implements GlobalInspectionContext {
  private static final Logger LOG = Logger.getInstance(GlobalInspectionContextBase.class);
  private static final HashingStrategy<Tools> TOOLS_HASHING_STRATEGY = new HashingStrategy<>() {
    @Override
    public int hashCode(@Nullable Tools object) {
      return object == null ? 0 : object.getShortName().hashCode();
    }

    @Override
    public boolean equals(@Nullable Tools o1, @Nullable Tools o2) {
      return o1 == o2 || (o1 != null && o2 != null && o1.getShortName().equals(o2.getShortName()));
    }
  };

  private RefManager myRefManager;

  private AnalysisScope myCurrentScope;
  private final @NotNull Project myProject;
  private final List<JobDescriptor> myJobDescriptors = new ArrayList<>();

  private final StdJobDescriptors myStdJobDescriptors = new StdJobDescriptors();
  protected @NotNull ProgressIndicator myProgressIndicator = new EmptyProgressIndicator();

  private InspectionProfileImpl myExternalProfile;
  private @NotNull Runnable myRerunAction = EmptyRunnable.getInstance();

  protected final Map<Key<?>, GlobalInspectionContextExtension<?>> myExtensions = new HashMap<>();

  /** null means {@link #initializeTools(List, List, List)} wasn't called yet */
  private @Unmodifiable Map<String, Tools> myTools;

  /** Short names of the tools that failed to start in the current run */
  private final Set<String> myFailedTools = ConcurrentHashMap.newKeySet();

  public static final @NonNls String PROBLEMS_TAG_NAME = "problems";
  public static final @NonNls String LOCAL_TOOL_ATTRIBUTE = "is_local_tool";

  public GlobalInspectionContextBase(@NotNull Project project) {
    myProject = project;

    for (InspectionExtensionsFactory factory : InspectionExtensionsFactory.EP_NAME.getExtensionList()) {
      GlobalInspectionContextExtension<?> extension = factory.createGlobalInspectionContextExtension();
      myExtensions.put(extension.getID(), extension);
    }
  }

  public AnalysisScope getCurrentScope() {
    return myCurrentScope;
  }

  @Override
  public @NotNull Project getProject() {
    return myProject;
  }

  @Override
  public <T> T getExtension(@NotNull Key<T> key) {
    //noinspection unchecked
    return (T)myExtensions.get(key);
  }

  public @NotNull InspectionProfileImpl getCurrentProfile() {
    if (myExternalProfile != null) {
      return myExternalProfile;
    }

    String currentProfile = ((InspectionManagerBase)InspectionManager.getInstance(myProject)).getCurrentProfile();
    InspectionProfileImpl profile = ProjectInspectionProfileManager.getInstance(myProject).getProfile(currentProfile, false);
    return profile == null ? InspectionProfileManager.getInstance().getProfile(currentProfile) : profile;
  }

  @Override
  public boolean shouldCheck(@NotNull RefEntity entity, @NotNull GlobalInspectionTool tool) {
    return !(entity instanceof RefElementImpl refElement) || isToCheckMember(refElement, tool);
  }

  @Override
  public boolean isSuppressed(@NotNull PsiElement element, @NotNull String id) {
    RefManagerImpl refManager = (RefManagerImpl)getRefManager();
    if (refManager.isDeclarationsFound()) {
      RefElement refElement = refManager.getReference(element);
      return refElement instanceof RefElementImpl && refElement.isSuppressed(id);
    }
    return SuppressionUtil.isSuppressed(element, id);
  }


  void cleanupTools() {
    myProgressIndicator.cancel();
    resetTools();
  }

  void resetTools() {
    for (GlobalInspectionContextExtension<?> extension : myExtensions.values()) {
      extension.cleanup();
    }

    // allow to call cleanupTools() even when initializeTools() wasn't called: suspicious but this is how launchInspections() works - by calling cleanupTools() first
    if (myTools != null) {
      for (Tools tools : myTools.values()) {
        for (ScopeToolState state : tools.getTools()) {
          InspectionToolWrapper<?,?> toolWrapper = state.getTool();
          toolWrapper.cleanup(myProject);
        }
      }
      myTools = null;
    }
    myFailedTools.clear();

    EntryPointsManager entryPointsManager = getProject().isDisposed() ? null : EntryPointsManager.getInstance(getProject());
    if (entryPointsManager != null) {
      entryPointsManager.cleanup();
    }

    if (myRefManager != null) {
      ((RefManagerImpl)myRefManager).cleanup();
      myRefManager = null;
    }
    if (myCurrentScope != null) {
      myCurrentScope.invalidate();
      myCurrentScope = null;
    }
    myJobDescriptors.clear();
  }

  @VisibleForTesting
  @ApiStatus.Internal
  public boolean areToolsInitialized() {
    return myTools != null;
  }

  public void setCurrentScope(@NotNull AnalysisScope currentScope) {
    myCurrentScope = currentScope;
  }

  public void setRerunAction(@NotNull Runnable action) {
    myRerunAction = action;
  }

  public void doInspections(@NotNull AnalysisScope scope) {
    if (!GlobalInspectionContextUtil.canRunInspections(myProject, true, myRerunAction)) return;

    cleanup();

    ApplicationManager.getApplication().invokeLater(() -> {
      myCurrentScope = scope;
      launchInspections(scope);
    }, myProject.getDisposed());
  }


  @Override
  public @NotNull RefManager getRefManager() {
    RefManager refManager = myRefManager;
    if (refManager == null) {
      myRefManager = refManager = DumbService.getInstance(myProject).runReadActionInSmartMode(() -> new RefManagerImpl(myProject, myCurrentScope, this));
    }
    return refManager;
  }

  public boolean isToCheckMember(@NotNull RefElement owner, @NotNull InspectionProfileEntry tool) {
    return isToCheckFile(((RefElementImpl)owner).getContainingFile(), tool) &&
           !owner.isSuppressed(tool.getShortName(), tool.getAlternativeID());
  }

  public boolean isToCheckFile(@Nullable PsiFileSystemItem file, @NotNull InspectionProfileEntry tool) {
    Tools tools = getTools().get(tool.getShortName());
    if (tools != null && file != null) {
      for (ScopeToolState state : tools.getTools()) {
        NamedScope namedScope = state.getScope(file.getProject());
        if (namedScope == null || namedScope.getValue().contains(file, getCurrentProfile().getProfileManager().getScopesManager())) {
          return state.isEnabled() && state.getTool().getTool() == tool;
        }
      }
    }
    return false;
  }

  protected void launchInspections(@NotNull AnalysisScope scope) {
    ApplicationManager.getApplication().assertWriteIntentLockAcquired();
    PsiDocumentManager.getInstance(myProject).commitAllDocuments();

    LOG.info("Code inspection started");
    InspectionProfileImpl profile = getCurrentProfile();
    String title = profile.getSingleTool() == null
                   ? AnalysisBundle.message("inspection.progress.profile.title", profile.getName())
                   : AnalysisBundle.message("inspection.progress.single.inspection.title", profile.getName());
    boolean modalProgress =
      Registry.is("batch.inspections.modal.progress.when.building.global.reference.graph") && needsGlobalReferenceGraph();
    Task.Backgroundable task = new Task.Backgroundable(getProject(), title, true, createOption()) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        performInspectionsWithProgress(scope, false, false);
      }

      @Override
      public void onSuccess() {
        myProgressIndicator = new EmptyProgressIndicator();
        notifyInspectionsFinished(scope);
      }

      @Override
      public void onCancel() {
        // execute cleanup in EDT because of myTools
        cleanup();
      }
    };
    ProgressManager.getInstance().run(task.toModalIfNeeded(modalProgress));
  }

  private boolean needsGlobalReferenceGraph() {
    return ContainerUtil.exists(getUsedTools(), tool -> tool.getTool() instanceof GlobalInspectionToolWrapper globalWrapper &&
                                                        globalWrapper.getTool().isGraphNeeded());
  }

  protected @NotNull PerformInBackgroundOption createOption() {
    return PerformInBackgroundOption.ALWAYS_BACKGROUND;
  }

  protected void notifyInspectionsFinished(@NotNull AnalysisScope scope) {
  }

  @RequiresBackgroundThread
  public void performInspectionsWithProgress(@NotNull AnalysisScope scope, boolean runGlobalToolsOnly, boolean isOfflineInspections) {
    myProgressIndicator = ProgressManager.getInstance().getProgressIndicator();
    if (!(myProgressIndicator instanceof ProgressIndicatorEx indicatorEx) || !(myProgressIndicator instanceof ProgressIndicatorWithDelayedPresentation)) {
      throw new IllegalStateException("Inspections must be run under ProgressWindow but got: "+myProgressIndicator);
    }
    myProgressIndicator.setIndeterminate(false);
    indicatorEx.addStateDelegate(new AbstractProgressIndicatorExBase(){
      @Override
      public void cancel() {
        LOG.info("Cancelling inspection progress");
        super.cancel();
        canceled();
      }
    });
    PsiManager psiManager = PsiManager.getInstance(myProject);
    //init manager in read action
    while (true) {
      ProgressManager.checkCanceled();
      try {
        ((RefManagerImpl)getRefManager()).runInsideInspectionReadAction(() ->
          psiManager.runInBatchFilesMode(() -> {
            try {
              getStdJobDescriptors().BUILD_GRAPH.setTotalAmount(scope.getFileCount());
              getStdJobDescriptors().LOCAL_ANALYSIS.setTotalAmount(scope.getFileCount());
              getStdJobDescriptors().FIND_EXTERNAL_USAGES.setTotalAmount(0);

              runTools(scope, runGlobalToolsOnly, isOfflineInspections);
            }
            catch (IndexNotReadyException e) {
              throw e;
            }
            catch (Throwable e) {
              rethrowControlFlowException(e);
              LOG.error(e);
            }
            return null;
          })
        );
        return;
      }
      catch (ReadAction.CannotReadException | IndexNotReadyException e) {
        if (isOfflineInspections) throw e;
        ProgressManager.checkCanceled();
        ApplicationManager.getApplication().invokeAndWait(() -> {
          resetTools();
          myCurrentScope = scope;
          myProgressIndicator.setFraction(0);
        });
        ReadAction.nonBlocking(() -> null).withDocumentsCommitted(myProject).inSmartMode(myProject).executeSynchronously();
      }
    }
  }

  protected void canceled() {

  }

  @RequiresBackgroundThread
  protected void runTools(@NotNull AnalysisScope scope, boolean runGlobalToolsOnly, boolean isOfflineInspections) {
  }

  public void initializeTools(@NotNull List<Tools> outGlobalTools,
                              @NotNull List<Tools> outLocalTools,
                              @NotNull List<? super Tools> outGlobalSimpleTools) {
    List<Tools> usedTools = getUsedTools();
    for (GlobalInspectionContextExtension<?> extension : myExtensions.values()) {
      extension.performPreInitToolsActivities(usedTools, this);
    }
    Map<String, Tools> tools = new HashMap<>(usedTools.size());
    for (Tools currentTools : usedTools) {
      InspectionToolWrapper<?,?> toolWrapper = currentTools.getTool();
      JobDescriptor[] jobDescriptors;
      try {
        for (ScopeToolState state : currentTools.getTools()) {
          state.getTool().initialize(this);
        }
        jobDescriptors = toolWrapper.getJobDescriptors(this);
      }
      catch (Throwable e) {
        rethrowControlFlowException(e);
        reportFailedTool(toolWrapper, e);
        continue;
      }

      tools.put(currentTools.getShortName(), currentTools);
      classifyTool(outGlobalTools, outLocalTools, outGlobalSimpleTools, currentTools, toolWrapper);
      for (JobDescriptor jobDescriptor : jobDescriptors) {
        appendJobDescriptor(jobDescriptor);
      }
    }
    appendPairedInspectionsForUnfairTools(outGlobalTools, outGlobalSimpleTools, outLocalTools, tools);
    myTools = Collections.unmodifiableMap(tools);
    for (GlobalInspectionContextExtension<?> extension : myExtensions.values()) {
      extension.performPreRunActivities(outGlobalTools, outLocalTools, this);
    }
  }

  public @NotNull List<Tools> getUsedTools() {
    InspectionProfileImpl profile = getCurrentProfile();
    List<Tools> enabledTools = profile.getAllEnabledInspectionTools(myProject);
    List<Tools> tools = new ArrayList<>(enabledTools.size());
    Set<InspectionToolWrapper<?, ?>> dependentTools = new LinkedHashSet<>();
    for (Tools tool : enabledTools) {
      InspectionToolWrapper<?, ?> toolWrapper = tool.getTool();
      try {
        toolWrapper.getTool();
      }
      catch (Throwable e) {
        rethrowControlFlowException(e);
        reportFailedTool(toolWrapper, e);
        continue;
      }
      tools.add(tool);
      profile.collectDependentInspections(toolWrapper, dependentTools, getProject());
    }

    if (dependentTools.isEmpty()) {
      return tools;
    }
    Set<Tools> set = CollectionFactory.createCustomHashingStrategySet(TOOLS_HASHING_STRATEGY);
    set.addAll(tools);
    set.addAll(ContainerUtil.map(dependentTools,
                                toolWrapper -> new ToolsImpl(toolWrapper, toolWrapper.getDefaultLevel(), true, true, null)));
    return new ArrayList<>(set);
  }

  private void reportFailedTool(@NotNull InspectionToolWrapper<?, ?> toolWrapper, @NotNull Throwable e) {
    String shortName = toolWrapper.getShortName();
    if (!myFailedTools.add(shortName)) {
      return;
    }
    InspectionEP ep = toolWrapper.getExtension();
    PluginId pluginId = ep == null ? null : ep.getPluginDescriptor().getPluginId();
    LOG.error(new PluginException("Cannot start inspection '" + shortName + "'. The inspection run skips it.", e, pluginId));
  }

  private void appendPairedInspectionsForUnfairTools(@NotNull List<? super Tools> globalTools,
                                                     @NotNull List<? super Tools> globalSimpleTools,
                                                     @NotNull List<Tools> localTools,
                                                     @NotNull Map<String, Tools> toolsMap) {
    Tools[] lArray = localTools.toArray(new Tools[0]);
    for (Tools tool : lArray) {
      LocalInspectionToolWrapper toolWrapper = (LocalInspectionToolWrapper)tool.getTool();
      LocalInspectionTool localTool = toolWrapper.getTool();
      if (localTool instanceof PairedUnfairLocalInspectionTool unfair) {
        String batchShortName = unfair.getInspectionForBatchShortName();
        InspectionProfile currentProfile = getCurrentProfile();
        InspectionToolWrapper<?, ?> batchInspection;
        InspectionToolWrapper<?, ?> pairedWrapper = currentProfile.getInspectionTool(batchShortName, getProject());
        batchInspection = pairedWrapper != null ? pairedWrapper.createCopy() : null;
        if (batchInspection != null && !toolsMap.containsKey(batchShortName)) {
          // add to existing inspections to run
          InspectionProfileEntry batchTool = batchInspection.getTool();
          ScopeToolState defaultState = tool.getDefaultState();
          ToolsImpl newTool = new ToolsImpl(batchInspection, defaultState.getLevel(), true, defaultState.isEnabled(), null);
          for (ScopeToolState state : tool.getTools()) {
            NamedScope scope = state.getScope(getProject());
            if (scope != null) {
              newTool.addTool(scope, batchInspection, state.isEnabled(), state.getLevel());
            }
          }
          if (batchTool instanceof LocalInspectionTool) {
            localTools.add(newTool);
          }
          else if (batchTool instanceof GlobalInspectionTool globalTool) {
            if (globalTool.isGlobalSimpleInspectionTool()) {
              globalSimpleTools.add(newTool);
            }
            else {
              globalTools.add(newTool);
            }
          }
          else {
            throw new AssertionError(batchTool);
          }
          toolsMap.put(batchShortName, newTool);
          batchInspection.initialize(this);
        }
      }
    }
  }

  protected void classifyTool(@NotNull List<? super Tools> outGlobalTools,
                              @NotNull List<? super Tools> outLocalTools,
                              @NotNull List<? super Tools> outGlobalSimpleTools,
                              @NotNull Tools currentTools,
                              @NotNull InspectionToolWrapper<?,?> toolWrapper) {
    if (toolWrapper instanceof LocalInspectionToolWrapper) {
      outLocalTools.add(currentTools);
    }
    else if (toolWrapper instanceof GlobalInspectionToolWrapper globalToolWrapper) {
      if (globalToolWrapper.getTool().isGlobalSimpleInspectionTool()) {
        outGlobalSimpleTools.add(currentTools);
      }
      else {
        outGlobalTools.add(currentTools);
      }
    }
    else {
      throw new RuntimeException("unknown tool " + toolWrapper);
    }
  }

  public @NotNull Map<String, Tools> getTools() {
    Map<String, Tools> tools = myTools;
    if (tools == null) {
      throw new IllegalStateException("Tools are not initialized. Please call initializeTools() before use");
    }
    return tools;
  }

  protected void appendJobDescriptor(@NotNull JobDescriptor job) {
    if (!myJobDescriptors.contains(job)) {
      myJobDescriptors.add(job);
      job.setDoneAmount(0);
    }
  }

  public void codeCleanup(@NotNull AnalysisScope scope,
                          @NotNull InspectionProfile profile,
                          @Nullable String commandName,
                          @Nullable Runnable postRunnable,
                          boolean modal,
                          @NotNull Predicate<? super ProblemDescriptor> shouldApplyFix) {}

  public void codeCleanup(@NotNull AnalysisScope scope,
                          @NotNull InspectionProfile profile,
                          @Nullable String commandName,
                          @Nullable Runnable postRunnable,
                          boolean modal) {
    codeCleanup(scope, profile, commandName, postRunnable, modal, Predicates.alwaysTrue());
  }

  public static void cleanupElements(@NotNull Project project, @Nullable Runnable runnable, PsiElement @NotNull ... scope) {
    cleanupElements(project, runnable, Predicates.alwaysTrue(), scope);
  }

  /**
   * Runs code cleanup on the specified scope with the specified profile.
   *
   * @param project  project from which to use the inspection profile
   * @param runnable  will be run after completion of the cleanup
   * @param shouldApplyFix  predicate to filter out fixes
   * @param profile inspection profile to use
   * @param scope  the elements to clean up
   */
  public static void cleanupElements(@NotNull Project project,
                                     @Nullable Runnable runnable,
                                     @NotNull Predicate<? super ProblemDescriptor> shouldApplyFix,
                                     @Nullable InspectionProfile profile,
                                     PsiElement @NotNull ... scope) {
    final var activeProfile = profile == null ? InspectionProjectProfileManager.getInstance(project).getCurrentProfile() : profile;
    List<PsiElement> psiElements = Stream.of(scope).filter(e -> e != null && e.isPhysical()).toList();
    if (psiElements.isEmpty()) return;
    GlobalInspectionContextBase globalContext =
      (GlobalInspectionContextBase)InspectionManager.getInstance(project).createNewGlobalContext();
    AnalysisScope analysisScope = new AnalysisScope(new LocalSearchScope(psiElements.toArray(PsiElement.EMPTY_ARRAY)), project);
    globalContext.codeCleanup(analysisScope, activeProfile, null, runnable, false, shouldApplyFix);
  }

  /**
   * Runs code cleanup on the specified scope with the project current profile.
   *
   * @param project  project from which to use the inspection profile
   * @param runnable  will be run after completion of the cleanup
   * @param shouldApplyFix  predicate to filter out fixes
   * @param scope  the elements to clean up
   */
  public static void cleanupElements(@NotNull Project project,
                                     @Nullable Runnable runnable,
                                     @NotNull Predicate<? super ProblemDescriptor> shouldApplyFix,
                                     PsiElement @NotNull ... scope) {
    cleanupElements(project, runnable, shouldApplyFix, null, scope);
  }

  /**
   * Runs code cleanup on elements of a non-physical file copy with the project current profile, for example,
   * in the {@link com.intellij.modcommand.ModPsiUpdater} of a {@link com.intellij.modcommand.ModCommandAction}.
   * Unlike {@link #cleanupElements(Project, Runnable, PsiElement...)}, it changes the copy synchronously.
   * <p>
   * It applies only the {@link ModCommandQuickFix} fixes whose commands change the copy only. It skips the other fixes.
   * The scope of the inspections of the original file selects the inspections.
   * The cleanup can replace the PSI of the elements. Keep a {@link com.intellij.psi.SmartPsiElementPointer} to use an element after it.
   * <p>
   * It does not support injected fragments. It does not inspect the injected fragments inside the elements.
   * For elements inside an injected fragment, it does nothing.
   *
   * @param scope the elements to clean up. They must be in the same non-physical file that has a document.
   */
  @ApiStatus.Internal
  @RequiresReadLock
  public static void cleanupElementsInCopy(PsiElement @NotNull ... scope) {
    List<PsiElement> elements = ContainerUtil.filter(scope, e -> e != null && e.isValid());
    if (elements.isEmpty()) return;
    PsiFile file = elements.getFirst().getContainingFile();
    if (file.isPhysical()) {
      throw new IllegalArgumentException("The elements must be in a non-physical copy: " + file);
    }
    Document document = file.getViewProvider().getDocument();
    if (document == null) return;
    Project project = file.getProject();
    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(project);
    documentManager.doPostponedOperationsAndUnblockDocument(document);
    documentManager.commitDocument(document);
    List<TextRange> ranges = ContainerUtil.mapNotNull(elements, PsiElement::getTextRange);
    List<LocalInspectionToolWrapper> tools = getCleanupTools(project, file.getOriginalFile());
    if (ranges.isEmpty() || tools.isEmpty()) return;

    TextRange restrictRange = ranges.stream().reduce(TextRange::union).orElseThrow();
    Map<LocalInspectionToolWrapper, List<ProblemDescriptor>> map = ConcurrencyUtils.runWithIndicatorOrContextCancellation(
      _ -> InspectionEngine.inspectEx(tools, file, restrictRange, restrictRange, false, false, true, PairProcessor.alwaysTrue()));
    // The order of the code cleanup on a physical file: from the end of the file to its start, thus a fix does not move the problems
    // that are not fixed yet. At one element, the order of the description templates decides which fix comes first.
    List<ProblemDescriptorBase> descriptors = map.values().stream()
      .flatMap(List::stream)
      .map(descriptor -> ObjectUtils.tryCast(descriptor, ProblemDescriptorBase.class))
      .filter(descriptor -> {
        if (descriptor == null) return false;
        TextRange range = descriptor.getTextRange();
        return range != null && ContainerUtil.exists(ranges, r -> r.intersects(range));
      })
      .sorted(CommonProblemDescriptor.DESCRIPTOR_COMPARATOR)
      .toList();
    VirtualFile virtualFile = file.getOriginalFile().getVirtualFile();
    ModCommandExecutor executor = ModCommandExecutor.getInstance();
    for (ProblemDescriptorBase descriptor : descriptors) {
      if (descriptor.getStartElement() == null || descriptor.getEndElement() == null) continue;
      QuickFix<?>[] fixes = descriptor.getFixes();
      ModCommandQuickFix fix = fixes == null ? null : ContainerUtil.findInstance(fixes, ModCommandQuickFix.class);
      if (fix == null) continue;
      ModCommand command = fix.perform(project, descriptor);
      if (!changesOnlyFile(command, virtualFile)) continue;
      executor.executeForFileCopy(command, file);
    }
  }

  /**
   * @return true when {@link ModCommandExecutor#executeForFileCopy} can execute the command:
   * it changes only the file and needs no UI
   */
  private static boolean changesOnlyFile(@NotNull ModCommand command, @Nullable VirtualFile file) {
    return ContainerUtil.and(command.unpack(), c -> c instanceof ModUpdateFileText update ? update.file().equals(file) :
                                                    c instanceof ModNavigate || c instanceof ModHighlight || c instanceof ModRegisterTabOut);
  }

  /**
   * @return the enabled cleanup inspections of the project current profile for the file, with the inspections that they depend on
   */
  private static @NotNull List<LocalInspectionToolWrapper> getCleanupTools(@NotNull Project project, @NotNull PsiFile file) {
    InspectionProfileImpl profile = InspectionProjectProfileManager.getInstance(project).getCurrentProfile();
    Set<LocalInspectionToolWrapper> result = new LinkedHashSet<>();
    for (Tools tools : profile.getAllEnabledInspectionTools(project)) {
      if (!tools.getTool().isCleanupTool()) continue;
      InspectionToolWrapper<?, ?> tool = tools.getEnabledTool(file, false);
      if (tool == null) continue;
      Set<InspectionToolWrapper<?, ?>> dependent = new LinkedHashSet<>();
      profile.collectDependentInspections(tool, dependent, project);
      dependent.add(tool);
      for (InspectionToolWrapper<?, ?> wrapper : dependent) {
        LocalInspectionToolWrapper local = wrapper instanceof GlobalInspectionToolWrapper global ? global.getSharedLocalInspectionToolWrapper() :
                                           ObjectUtils.tryCast(wrapper, LocalInspectionToolWrapper.class);
        if (local != null) {
          result.add(local);
        }
      }
    }
    return new ArrayList<>(result);
  }

  public void close(boolean noSuspiciousCodeFound) {
    cleanup();
  }

  @Override
  public void cleanup() {
    cleanupTools();
  }

  @Override
  public void incrementJobDoneAmount(@NotNull JobDescriptor job, @NotNull @NlsContexts.ProgressText String message) {
    ProgressManager.checkCanceled();

    int old = job.getDoneAmount();
    job.setDoneAmount(old + 1);

    float totalProgress = getTotalProgress();

    myProgressIndicator.setFraction(totalProgress);
    myProgressIndicator.setText(job.getDisplayName() + " " + message);
  }

  private float getTotalProgress() {
    int totalDone = 0;
    int totalTotal = 0;
    for (JobDescriptor jobDescriptor : myJobDescriptors) {
      totalDone += jobDescriptor.getDoneAmount();
      totalTotal += jobDescriptor.getTotalAmount();
    }
    return totalTotal == 0 ? 1 : 1.0f * totalDone / totalTotal;
  }

  public void setExternalProfile(InspectionProfileImpl profile) {
    myExternalProfile = profile;
  }

  @Override
  public @NotNull StdJobDescriptors getStdJobDescriptors() {
    return myStdJobDescriptors;
  }

  public static @NotNull DaemonProgressIndicator assertUnderDaemonProgress() {
    ProgressIndicator indicator = ProgressIndicatorProvider.getGlobalProgressIndicator();
    ProgressIndicator original = indicator == null ? null : ProgressWrapper.unwrapAll(indicator);
    if (!(original instanceof DaemonProgressIndicator daemon)) {
      throw new IllegalStateException("must be run under DaemonProgressIndicator, but got: " + (original == null ? "null" : ": " +original.getClass()) + ": "+ original);
    }
    return daemon;
  }
}
