// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl;

import com.intellij.codeInsight.daemon.AnnotatorStatisticsCollector;
import com.intellij.concurrency.JobLauncher;
import com.intellij.diagnostic.PluginExceptionUtil;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageAnnotators;
import com.intellij.lang.annotation.Annotation;
import com.intellij.lang.annotation.AnnotationSession;
import com.intellij.lang.annotation.Annotator;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.TechnologyFilter;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ProperTextRange;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.tree.injected.InjectedFileViewProvider;
import com.intellij.util.Processor;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashingStrategy;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ApiStatus.Internal
final class AnnotatorRunner {
  private static final Logger LOG = Logger.getInstance(AnnotatorRunner.class);
  private final Project myProject;
  private final PsiFile myPsiFile;
  private final AnnotationSession myAnnotationSession;
  private final DumbService myDumbService;
  private final boolean myBatchMode;
  private final AnnotatorStatisticsCollector myAnnotatorStatisticsCollector = new AnnotatorStatisticsCollector();
  private final List<HighlightInfo> results = Collections.synchronizedList(new ArrayList<>());

  AnnotatorRunner(@NotNull AnnotationSession annotationSession, boolean batchMode) {
    myProject = annotationSession.getFile().getProject();
    myPsiFile = annotationSession.getFile();
    myAnnotationSession = annotationSession;
    myDumbService = DumbService.getInstance(myProject);
    myBatchMode = batchMode;
  }

  // run annotators on PSI elements inside/outside while running `runnable` in parallel
  @ApiStatus.Internal
  @RequiresBackgroundThread
  boolean runAnnotatorsAsync(@NotNull Document document,
                             @NotNull List<? extends PsiElement> inside,
                             @NotNull List<? extends PsiElement> outside,
                             @NotNull Runnable runnable,
                             @NotNull ResultSink resultSink) {
    ThreadingAssertions.assertBackgroundThread();

    // TODO move inside Divider to calc only once
    List<PsiElement> insideThenOutside = ContainerUtil.concat(inside, outside);
    Set<Language> languages = calcLanguages(insideThenOutside);
    Map<Annotator, Set<Language>> supportedLanguages = calcSupportedLanguages(languages, myProject, myBatchMode);
    removeAnnotationsOfNotApplicable(insideThenOutside, calcNotApplicableAnnotators(languages, supportedLanguages, myProject), resultSink);
    Processor<? super Annotator> processor = annotator ->
      ApplicationManagerEx.getApplicationEx().tryRunReadAction(() -> runAnnotator(document, annotator, insideThenOutside, supportedLanguages, resultSink));
    boolean result = JobLauncher.getInstance().processConcurrentlyAsync(new ArrayList<>(supportedLanguages.keySet()), processor, runnable);
    myAnnotatorStatisticsCollector.reportAnalysisFinished(myProject, myAnnotationSession, myPsiFile);
    return result;
  }

  private static @NotNull Set<Language> calcLanguages(@NotNull List<? extends PsiElement> elements) {
    Set<Language> languages = new HashSet<>();
    for (PsiElement element : elements) {
      Language language = element.getLanguage();
      addDialects(language, languages);
    }
    return languages;
  }

  private static @NotNull @Unmodifiable Map<Annotator, Set<Language>> calcSupportedLanguages(@NotNull Set<Language> languages,
                                                                                             @NotNull Project project,
                                                                                             boolean batchMode) {
    Map<Annotator, Set<Language>> map = CollectionFactory.createCustomHashingStrategyMap(new HashingStrategy<>() {
      @Override
      public int hashCode(Annotator object) {
        return object.getClass().hashCode();
      }

      @Override
      public boolean equals(Annotator o1, Annotator o2) {
        return o1 == null || o2 == null ? o1==o2 : o1.getClass().equals(o2.getClass());
      }
    });
    for (Language language : languages) {
      List<Annotator> templates = LanguageAnnotators.INSTANCE.allForLanguageOrAny(language, project);
      for (Annotator template : templates) {
        if (batchMode && !template.runInBatchMode()) continue;
        Set<Language> supportedLanguages = map.get(template);
        if (supportedLanguages == null) {
          supportedLanguages = new HashSet<>();
          map.put(cloneTemplate(template), supportedLanguages);
        }
        supportedLanguages.add(language);
      }
    }
    return map;
  }

  /**
   * The classes of the annotators that do not apply to the project, see {@link TechnologyFilter}, with the languages that they support.
   * A class that runs for a language is not in the result for this language.
   */
  private static @NotNull @Unmodifiable Map<Class<? extends Annotator>, Set<Language>> calcNotApplicableAnnotators(
    @NotNull Set<Language> languages,
    @NotNull @Unmodifiable Map<Annotator, Set<Language>> supportedLanguages,
    @NotNull Project project
  ) {
    if (TechnologyFilter.getInstance().isEveryModuleApplicable(project)) {
      return Map.of();
    }
    Map<Class<? extends Annotator>, Set<Language>> result = new HashMap<>();
    for (Language language : languages) {
      List<Annotator> applicable = LanguageAnnotators.INSTANCE.allForLanguageOrAny(language, project);
      for (Annotator template : LanguageAnnotators.INSTANCE.allForLanguageOrAny(language)) {
        if (ContainerUtil.containsIdentity(applicable, template)) continue;
        Set<Language> running = supportedLanguages.get(template);
        if (running == null || !running.contains(language)) {
          result.computeIfAbsent(template.getClass(), _ -> new HashSet<>()).add(language);
        }
      }
    }
    return result;
  }

  /**
   * Reports an empty result for each annotator that does not apply and each of its elements.
   * So the annotations from the time when the annotator did apply are removed.
   */
  private static void removeAnnotationsOfNotApplicable(@NotNull List<? extends PsiElement> elements,
                                                       @NotNull @Unmodifiable Map<Class<? extends Annotator>, Set<Language>> notApplicable,
                                                       @NotNull ResultSink result) {
    if (notApplicable.isEmpty()) {
      return;
    }
    for (PsiElement element : elements) {
      ProgressManager.checkCanceled();
      Language language = element.getLanguage();
      for (Map.Entry<Class<? extends Annotator>, Set<Language>> entry : notApplicable.entrySet()) {
        if (entry.getValue().contains(language)) {
          result.accept(entry.getKey(), element, List.of());
        }
      }
    }
  }

  private static void addDialects(@NotNull Language language, @NotNull Set<? super Language> outProcessedLanguages) {
    if (outProcessedLanguages.add(language)) {
      Collection<Language> dialects = language.getTransitiveDialects();
      outProcessedLanguages.addAll(dialects);
    }
  }

  private void runAnnotator(@NotNull Document document,
                            @NotNull Annotator annotator,
                            @NotNull @Unmodifiable List<? extends PsiElement> insideThenOutside,
                            @NotNull @Unmodifiable Map<Annotator, Set<Language>> supportedLanguages,
                            @NotNull ResultSink result) {
    Set<Language> supported = supportedLanguages.get(annotator);
    if (supported.isEmpty()) {
      return;
    }
    VirtualFile virtualFile = myPsiFile.getVirtualFile();
    boolean usable = myDumbService.isUsableInCurrentContext(annotator, virtualFile);
    if (!usable) {
      return;
    }
    // create AnnotationHolderImpl for each Annotator to make it immutable thread-safe converter to the corresponding HighlightInfo
    AnnotationSessionImpl.computeWithSession(myBatchMode, annotator, myAnnotationSession, annotationHolder -> {
      for (PsiElement psiElement : insideThenOutside) {
        if (!supported.contains(psiElement.getLanguage())) {
          continue;
        }
        ProgressManager.checkCanceled();
        int sizeBefore = annotationHolder.size();
        annotationHolder.runAnnotatorWithContext(psiElement);
        int sizeAfter = annotationHolder.size();

        List<HighlightInfo> newInfos;
        if (sizeBefore == sizeAfter) {
          newInfos = List.of();
        }
        else {
          newInfos = new ArrayList<>(sizeAfter - sizeBefore);
          // first compute quick fixes using injected document offsets, then convert them to the host offsets in addConvertedToHostInfo below
          boolean isFromInjection = myPsiFile.getViewProvider() instanceof InjectedFileViewProvider;
          for (int i = sizeBefore; i < sizeAfter; i++) {
            Annotation annotation = annotationHolder.get(i);
            HighlightInfo info = HighlightInfo.fromAnnotation(annotator.getClass(), annotation, myBatchMode, document);
            if (isFromInjection) {
              info.markFromInjection();
            }
            int sizeNewBefore = newInfos.size();
            addConvertedToHostInfo(info, newInfos);
            if (LOG.isDebugEnabled()) {
              LOG.debug("runAnnotator "+annotator+"; annotation="+annotation+" -> "+newInfos.subList(sizeNewBefore, newInfos.size()));
            }
            myAnnotatorStatisticsCollector.reportAnnotationProduced(annotator, annotation);
          }
          results.addAll(newInfos);
        }
        result.accept(annotator.getClass(), psiElement, newInfos);
      }
      return null;
    });
  }

  private static void addPatchedInfos(@NotNull HighlightInfo injectedInfo,
                                      @NotNull PsiFile injectedPsi,
                                      @NotNull DocumentWindow documentWindow,
                                      @NotNull Collection<? super @NotNull HighlightInfo> outHostInfos) {
    TextRange infoRange = TextRange.create(injectedInfo);
    InjectedLanguageManager injectedLanguageManager = InjectedLanguageManager.getInstance(injectedPsi.getProject());
    List<TextRange> editables = injectedLanguageManager.intersectWithAllEditableFragments(injectedPsi, infoRange);
    for (TextRange editable : editables) {
      TextRange hostRange = documentWindow.injectedToHost(editable);

      boolean isAfterEndOfLine = injectedInfo.isAfterEndOfLine();
      Document hostDocument = documentWindow.getDelegate();
      if (isAfterEndOfLine) {
        // convert injected afterEndOfLine to either host's afterEndOfLine or not-afterEndOfLine highlight of the injected fragment boundary
        int hostEndOffset = hostRange.getEndOffset();
        int lineNumber = hostDocument.getLineNumber(hostEndOffset);
        int hostLineEndOffset = hostDocument.getLineEndOffset(lineNumber);
        if (hostEndOffset < hostLineEndOffset) {
          // convert to non-afterEndOfLine
          isAfterEndOfLine = false;
          hostRange = new ProperTextRange(hostRange.getStartOffset(), hostEndOffset+1);
        }
      }

      // create manually to avoid extra call to HighlightInfoFilter.accept() in HighlightInfo.Builder.create()
      HighlightInfo.Builder builder = injectedInfo.copy(false).range(hostRange);
      if (isAfterEndOfLine) {
        builder.endOfLine();
      }
      HighlightInfo patched = builder.createUnconditionally();

      List<HighlightInfo.IntentionActionDescriptor> quickFixes = new ArrayList<>();
      injectedInfo.findRegisteredQuickFix((descriptor, quickfixTextRange) -> {
        List<TextRange> editableQF = injectedLanguageManager.intersectWithAllEditableFragments(injectedPsi, quickfixTextRange);
        for (TextRange editableRange : editableQF) {
          TextRange hostEditableRange = documentWindow.injectedToHost(editableRange);
          quickFixes.add(descriptor.withFixRange(hostEditableRange));
        }
        return null;
      });
      patched.registerFixes(quickFixes, hostDocument);
      patched.markFromInjection();
      outHostInfos.add(patched);
    }
  }

  private void addConvertedToHostInfo(@NotNull HighlightInfo info, @NotNull List<? super @NotNull HighlightInfo> newInfos) {
    if (HighlightInfoB.isAcceptedByFilters(info, myPsiFile)) {
      if (info.isFromInjection() && myPsiFile.getFileDocument() instanceof DocumentWindow window) {
        addPatchedInfos(info, myPsiFile, window, newInfos);
      }
      else {
        newInfos.add(info);
      }
    }
  }

  private static Annotator cloneTemplate(@NotNull Annotator template) {
    return PluginExceptionUtil.computeOrLogPluginException(template.getClass(), () -> ReflectionUtil.newInstance(template.getClass()));
  }
}